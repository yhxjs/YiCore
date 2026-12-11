/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker.javascript;

import com.yicore.script.worker.LanguageExecutor;
import com.yicore.script.worker.WorkerScriptFailure;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;

import java.io.OutputStream;
import java.util.Map;
import java.util.Objects;

public final class GraalJsScriptExecutor implements LanguageExecutor {
    private static final Engine ENGINE = Engine.create();

    /**
     * Source 对象不可变且跨 Context 复用（Engine 共享解析缓存），
     * 按 (脚本文本→Source) LRU 缓存避免高频重复 parse。
     */
    private static final int SOURCE_CACHE_CAPACITY = 64;
    private static final Map<String, Source> SOURCE_CACHE =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<>(64, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<String, Source> eldest) {
                            return size() > SOURCE_CACHE_CAPACITY;
                        }
                    });

    private Source userScriptSource(String script) {
        synchronized (SOURCE_CACHE) {
            Source cached = SOURCE_CACHE.get(script);
            if (cached != null) {
                return cached;
            }
        }
        Source created = Source.create("js", functionBody(script));
        synchronized (SOURCE_CACHE) {
            SOURCE_CACHE.put(script, created);
        }
        return created;
    }
    private static final String HOST_ACCESS_GUARDS = "Object.defineProperties(globalThis, {"
            + " Java: { get() { throw new Error('Host access is disabled'); }, configurable: false },"
            + " Packages: { get() { throw new Error('Host access is disabled'); }, configurable: false },"
            + " Polyglot: { get() { throw new Error('Host access is disabled'); }, configurable: false }"
            + "});";

    private final OutputStream diagnostics;

    public GraalJsScriptExecutor(OutputStream diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    @Override
    public void validate(String script) throws WorkerScriptFailure {
        Objects.requireNonNull(script, "script");
        Context context = null;
        WorkerScriptFailure failure = null;
        try {
            context = newContext();
            context.parse("js", functionBody(script));
        } catch (RuntimeException exception) {
            failure = WorkerScriptFailure.compile(exception);
        } finally {
            if (context != null) {
                try {
                    context.close();
                } catch (RuntimeException exception) {
                    if (failure == null) {
                        failure = WorkerScriptFailure.compile(exception);
                    }
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public Object execute(String script, Map<String, Object> input) throws WorkerScriptFailure {
        Objects.requireNonNull(script, "script");
        String inputJson = GraalJsJsonBridge.serializeInput(input);
        Context context = null;
        WorkerScriptFailure failure = null;
        Object output = null;
        boolean compilingUserScript = false;
        try {
            context = newContext();

            context.eval("js", HOST_ACCESS_GUARDS);
            Value outputNormalizer = context.eval("js", GraalJsJsonBridge.outputNormalizer());
            Value guestInput = context.eval("js", GraalJsJsonBridge.inputExpression(inputJson));
            compilingUserScript = true;
            Value function = context.eval(userScriptSource(script));
            compilingUserScript = false;
            Value guestOutput = function.execute(guestInput);
            Value normalized = outputNormalizer.execute(guestOutput);
            output = GraalJsJsonBridge.parseOutput(normalized.asString());
        } catch (PolyglotException exception) {
            failure = compilingUserScript && exception.isSyntaxError()
                    ? WorkerScriptFailure.compile(exception)
                    : WorkerScriptFailure.runtime(exception);
        } catch (RuntimeException exception) {
            failure = WorkerScriptFailure.runtime(exception);
        } finally {
            if (context != null) {
                try {
                    context.close();
                } catch (RuntimeException exception) {
                    if (failure == null) {
                        failure = WorkerScriptFailure.runtime(exception);
                    }
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
        return output;
    }

    private Context newContext() {
        return Context.newBuilder("js")
                .engine(ENGINE)
                .allowAllAccess(false)
                .allowHostAccess(HostAccess.NONE)
                .allowHostClassLookup(name -> false)
                .allowCreateThread(false)
                .allowNativeAccess(false)
                .allowIO(IOAccess.NONE)
                .out(diagnostics)
                .err(diagnostics)
                .build();
    }

    private static String functionBody(String script) {
        return "(function(input) { 'use strict';\n" + script + "\n})";
    }
}
