/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker.groovy;

import com.yicore.script.api.protocol.ProtocolJsonValues;
import com.yicore.script.worker.LanguageExecutor;
import com.yicore.script.worker.WorkerScriptFailure;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import groovy.lang.Binding;
import groovy.lang.GroovyClassLoader;
import groovy.lang.GroovyShell;
import groovy.lang.MissingPropertyException;
import groovy.lang.Script;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilerConfiguration;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class GroovyScriptExecutor implements LanguageExecutor {
    private static final ObjectMapper JSON_MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    /**
     * 编译产物按脚本文本 LRU 缓存：Groovy parse 单次几十毫秒 CPU，
     * 同一脚本高频执行时重复编译是纯浪费。缓存持有各自的 GroovyClassLoader
     * （关闭 loader 会使类失效），容量有界 + worker 生命周期回收防类泄漏。
     */
    private static final int COMPILE_CACHE_CAPACITY = 64;
    private final Map<String, CompiledScript> compileCache =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<>(64, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(
                                Map.Entry<String, CompiledScript> eldest) {
                            if (size() > COMPILE_CACHE_CAPACITY) {
                                eldest.getValue().closeQuietly();
                                return true;
                            }
                            return false;
                        }
                    });

    private final OutputStream diagnostics;

    public GroovyScriptExecutor(OutputStream diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    private record CompiledScript(GroovyClassLoader loader, Class<? extends Script> clazz) {

        void closeQuietly() {
            try {
                loader.close();
            } catch (IOException ignored) {
                // 缓存淘汰时的清理失败不影响执行路径
            }
        }
    }

    @Override
    public void validate(String script) throws WorkerScriptFailure {
        Objects.requireNonNull(script, "script");
        PrintWriter diagnosticWriter = diagnosticWriter();
        CompilerConfiguration configuration = compilerConfiguration(diagnosticWriter);
        try (GroovyClassLoader classLoader = new GroovyClassLoader(
                GroovyScriptExecutor.class.getClassLoader(), configuration)) {
            GroovyShell shell = new GroovyShell(classLoader, new Binding(), configuration);
            shell.parse(script, "Script.groovy");
            diagnosticWriter.flush();
        } catch (Exception exception) {
            throw WorkerScriptFailure.compile(exception);
        }
    }

    @Override
    public Object execute(String script, Map<String, Object> input) throws WorkerScriptFailure {
        Map<String, Object> immutableInput;
        try {
            Objects.requireNonNull(script, "script");
            Map<String, Object> validatedInput = ProtocolJsonValues.immutableMapCopy(input);
            String json = JSON_MAPPER.writeValueAsString(validatedInput);
            Map<String, Object> roundTripped = JSON_MAPPER.readValue(
                    json,
                    new TypeReference<Map<String, Object>>() { }
            );
            immutableInput = ProtocolJsonValues.immutableMapCopy(roundTripped);
        } catch (JsonProcessingException | RuntimeException exception) {
            throw WorkerScriptFailure.runtime(exception);
        }

        PrintWriter diagnosticWriter = diagnosticWriter();
        CompilerConfiguration configuration = compilerConfiguration(diagnosticWriter);

        Binding binding = new Binding(Map.of("input", immutableInput));
        WorkerScriptFailure failure = null;
        Object output = null;
        try {
            Script parsed;
            try {
                parsed = newScriptInstance(script, configuration, diagnosticWriter, binding);
            } catch (CompilationFailedException | SecurityException exception) {
                failure = WorkerScriptFailure.compile(exception);
                parsed = null;
            }
            if (failure == null) {
                DiagnosticScript.setDiagnosticWriter(diagnosticWriter);
                try {
                    output = ProtocolJsonValues.immutableCopy(parsed.run());
                } catch (Exception exception) {
                    failure = WorkerScriptFailure.runtime(exception);
                } finally {
                    DiagnosticScript.clearDiagnosticWriter();
                }
            }
            diagnosticWriter.flush();
        } catch (WorkerScriptFailure scriptFailure) {
            failure = scriptFailure;
        } catch (Exception exception) {
            failure = WorkerScriptFailure.runtime(exception);
        }
        if (failure != null) {
            throw failure;
        }
        return output;
    }

    /** 缓存命中直接实例化新 Script；未命中才 parse，并把编译产物连同其 loader 一并缓存。 */
    private Script newScriptInstance(
            String script,
            CompilerConfiguration configuration,
            PrintWriter diagnosticWriter,
            Binding binding) throws CompilationFailedException, WorkerScriptFailure {
        CompiledScript cached;
        synchronized (compileCache) {
            cached = compileCache.get(script);
        }
        if (cached != null) {
            try {
                return cached.clazz().getConstructor(Binding.class).newInstance(binding);
            } catch (ReflectiveOperationException exception) {
                // 实例化失败则视为缓存损坏，丢弃后重新编译
                synchronized (compileCache) {
                    compileCache.remove(script);
                }
            }
        }
        GroovyClassLoader classLoader = new GroovyClassLoader(
                GroovyScriptExecutor.class.getClassLoader(),
                configuration
        );
        try {
            GroovyShell shell = new GroovyShell(classLoader, new Binding(), configuration);
            @SuppressWarnings("unchecked")
            Class<? extends Script> clazz = (Class<? extends Script>) shell.parse(
                    script, "Script.groovy").getClass();
            CompiledScript compiled = new CompiledScript(classLoader, clazz);
            synchronized (compileCache) {
                compileCache.put(script, compiled);
            }
            diagnosticWriter.flush();
            return clazz.getConstructor(Binding.class).newInstance(binding);
        } catch (CompilationFailedException | SecurityException exception) {
            closeQuietly(classLoader);
            throw exception;
        } catch (ReflectiveOperationException exception) {
            closeQuietly(classLoader);
            throw WorkerScriptFailure.runtime(exception);
        }
    }

    private static void closeQuietly(GroovyClassLoader classLoader) {
        try {
            classLoader.close();
        } catch (IOException ignored) {
            // 编译失败路径的清理，不影响原始异常
        }
    }

    private PrintWriter diagnosticWriter() {
        return new PrintWriter(
                new OutputStreamWriter(diagnostics, StandardCharsets.UTF_8),
                true
        );
    }

    private static CompilerConfiguration compilerConfiguration(PrintWriter diagnosticWriter) {
        CompilerConfiguration configuration = new CompilerConfiguration();
        configuration.setOutput(diagnosticWriter);
        configuration.setScriptBaseClass(DiagnosticScript.class.getName());
        configuration.setDisabledGlobalASTTransformations(Set.of(
                GroovyAstSecurityCustomizer.GRAB_TRANSFORM
        ));
        configuration.addCompilationCustomizers(
                GroovyAstSecurityCustomizer.earlyRejection(),
                new GroovyAstSecurityCustomizer()
        );
        return configuration;
    }

    public abstract static class DiagnosticScript extends Script {
        private static final ThreadLocal<PrintWriter> DIAGNOSTIC_WRITER = new ThreadLocal<>();

        public DiagnosticScript() {
        }

        public DiagnosticScript(Binding binding) {
            super(binding);
        }

        static void setDiagnosticWriter(PrintWriter writer) {
            DIAGNOSTIC_WRITER.set(writer);
        }

        static void clearDiagnosticWriter() {
            DIAGNOSTIC_WRITER.remove();
        }

        @Override
        public void print(Object value) {
            writer().print(value);
        }

        @Override
        public void println() {
            writer().println();
        }

        @Override
        public void println(Object value) {
            writer().println(value);
        }

        @Override
        public void printf(String format, Object argument) {
            writer().printf(format, argument);
        }

        @Override
        public void printf(String format, Object... arguments) {
            writer().printf(format, arguments);
        }

        @Override
        public Object getProperty(String property) {
            if ("input".equals(property)) {
                return super.getProperty(property);
            }
            throw new MissingPropertyException(property, getClass());
        }

        @Override
        public void setProperty(String property, Object newValue) {
            throw new UnsupportedOperationException("Script properties are immutable");
        }

        private static PrintWriter writer() {
            PrintWriter writer = DIAGNOSTIC_WRITER.get();
            if (writer == null) {
                throw new IllegalStateException("Diagnostic writer is not available");
            }
            return writer;
        }
    }
}
