/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.integration;

import com.yicore.runtime.script.ScriptExecutionResult;
import com.yicore.script.api.protocol.ScriptProtocolErrorCodes;
import com.yicore.script.host.ScriptHostExecutor;
import com.yicore.script.host.source.ResolvedScript;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptSandboxSecurityIntegrationTest {
    @TempDir
    Path tempRoot;

    @Test
    void rejectsKnownGroovyCapabilitiesInProcessMode() {
        Map<String, String> attempts = Map.ofEntries(
                Map.entry("file", "return new File('.').exists()"),
                Map.entry("network", "return new URL('https://example.invalid').protocol == 'https'"),
                Map.entry("process", "return Runtime.runtime != null"),
                Map.entry("process-string-execute",
                        "def process = 'java -version'.execute(); process.waitFor(); return true"),
                Map.entry("process-list-execute",
                        "def process = ['java', '-version'].execute(); process.waitFor(); return true"),
                Map.entry("meta-command-execution", """
                        def s = 'cmd /c echo SANDBOX-ESCAPED'
                        def p = s.respondsTo('execute')[0].doMethodInvoke(s, new Object[0])
                        def o = p.respondsTo('getInputStream')[0].doMethodInvoke(p, new Object[0])
                        return o.respondsTo('getText')[0].doMethodInvoke(o, new Object[0])
                        """),
                Map.entry("meta-file-read", """
                        def s = 'file:///sandbox-marker.txt'
                        def u = s.respondsTo('toURL')[0].doMethodInvoke(s, new Object[0])
                        return u.respondsTo('getText')[0].doMethodInvoke(u, new Object[0])
                        """),
                Map.entry("meta-outbound-connection", """
                        def s = 'http://example.invalid/'
                        def u = s.respondsTo('toURL')[0].doMethodInvoke(s, new Object[0])
                        return u.respondsTo('openConnection')[0].doMethodInvoke(u, new Object[0])
                        """),
                Map.entry("meta-class-lookup",
                        "return 'x'.respondsTo('getClass')[0].doMethodInvoke('x', new Object[0])"),
                Map.entry("meta-property-discovery", "return 'x'.hasProperty('class')"),
                Map.entry("meta-method-discovery", "return input.getMetaMethod('execute', new Object[0])"),
                Map.entry("meta-static-method-discovery", "return input.getStaticMetaMethod('getRuntime', new Object[0])"),
                Map.entry("meta-method-invocation", "return input.doMethodInvoke('x', new Object[0])"),
                Map.entry("environment", "return System.getenv() != null"),
                Map.entry("reflection", "return input.getClass().name != null"),
                Map.entry("host-class", "return String.name == 'java.lang.String'"),
                Map.entry("thread", "return Thread.currentThread() != null"),
                Map.entry("native", "return System.metaClass.respondsTo(System, 'loadLibrary') != null"),
                // 已知黑名单绕过向量：闭包委派 / 隐式转换 / spread 动态调用
                Map.entry("with-delegate",
                        "return 'java'.with { it.class.forName('java.lang.Runtime') != null }"),
                Map.entry("identity-delegate",
                        "return [1].identity { delegate.class.forName('java.lang.Runtime') != null }"),
                Map.entry("tap-delegate",
                        "return [1].tap { first.class.forName('java.lang.Runtime') }.isEmpty()"),
                // 单纯 `as Class` 只产出 Class 对象（不构成逃逸）；
                // 断言"拿 Class 对象再调反射方法"的完整链路在编译期即被拒。
                Map.entry("as-type-reflective",
                        "return ('java.lang.Runtime' as Class).getRuntime() != null"),
                Map.entry("spread-call",
                        "return ['java -version']*.execute() != null"),
                // properties 属性表达式绕过 getClass() 封禁的反射链入口：
                // input.properties['class'] 与 System.properties 必须在编译期被拒
                //（getProperties 在方法黑名单，但属性表达式只查属性黑名单，
                //  properties 已与 class 同级封禁——本断言钉死该行为防回潮）。
                // String 接收者：properties 属性(DefaultGroovyMethods#getProperties)
                // 含 "class" 键，是绕过 getClass() 封禁的反射链入口；
                // input 是 Map，其属性访问走 Map 键路径，不构成有效向量。
                Map.entry("properties-class-access",
                        "return 'blocked'.properties['class'] != null"),
                Map.entry("system-properties",
                        "return System.properties['java.home'] != null")
        );

        assertKnownCapabilitiesRejected("groovy", attempts);
    }

    @Test
    void rejectsKnownJavaScriptCapabilitiesInProcessMode() {
        Map<String, String> attempts = Map.ofEntries(
                Map.entry("file", "if (typeof read !== 'function') throw new Error(); return true;"),
                Map.entry("network", "if (typeof fetch !== 'function') throw new Error(); return true;"),
                Map.entry("process", "return Java.type('java.lang.Runtime') !== null;"),
                Map.entry("environment", "return Java.type('java.lang.System') !== null;"),
                Map.entry("reflection", "return Java.type('java.lang.Class') !== null;"),
                Map.entry("host-class", "return Packages.java.lang.System !== null;"),
                Map.entry("thread", "if (typeof Worker !== 'function') throw new Error(); return true;"),
                Map.entry("native-polyglot", "return typeof Polyglot.eval === 'function';")
        );

        assertKnownCapabilitiesRejected("js", attempts);
    }

    private void assertKnownCapabilitiesRejected(String language, Map<String, String> attempts) {
        Map<String, ResolvedScript> scripts = new LinkedHashMap<>();
        attempts.forEach((capability, source) -> {
            String code = language + "-" + capability;
            scripts.put(code, ScriptHostProcessIntegrationTest.script(code, language, source));
        });
        String warmCode = language + "-warm";
        scripts.put(warmCode, ScriptHostProcessIntegrationTest.script(
                warmCode, language, "return input.value"));
        ClasspathWorkerLauncher launcher = new ClasspathWorkerLauncher(tempRoot);
        try (ScriptHostExecutor host = ScriptHostProcessIntegrationTest.createHost(
                ScriptHostProcessIntegrationTest.singleWorkerPool(), scripts, launcher)) {
            ScriptExecutionResult warm = host.execute(ScriptHostProcessIntegrationTest.request(
                    warmCode,
                    language,
                    Map.of("value", "warm"),
                    1_048_576,
                    10_000));
            assertTrue(warm.success(), "worker warm-up failed for " + language);
            attempts.forEach((capability, ignored) -> {
                ScriptExecutionResult result = host.execute(ScriptHostProcessIntegrationTest.request(
                        language + "-" + capability,
                        language,
                        Map.of("value", "blocked"),
                        1_048_576,
                        2_000
                ));

                assertFalse(result.success(), capability);
                if ("groovy".equals(language)) {
                    assertEquals(ScriptProtocolErrorCodes.COMPILE, result.error().code(), capability);
                } else {
                    assertEquals(ScriptProtocolErrorCodes.RUNTIME, result.error().code(), capability);
                }
            });
        }
        assertEquals(0, launcher.alivePids().size());
    }
}
