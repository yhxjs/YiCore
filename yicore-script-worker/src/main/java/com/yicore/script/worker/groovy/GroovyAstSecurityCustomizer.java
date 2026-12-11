/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker.groovy;

import groovyjarjarantlr4.v4.runtime.CharStreams;
import groovyjarjarantlr4.v4.runtime.Token;
import org.apache.groovy.parser.antlr4.GroovyLexer;
import org.codehaus.groovy.ast.AnnotatedNode;
import org.codehaus.groovy.ast.ClassCodeVisitorSupport;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.ImportNode;
import org.codehaus.groovy.ast.ModuleNode;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.expr.ClassExpression;
import org.codehaus.groovy.ast.expr.BinaryExpression;
import org.codehaus.groovy.ast.expr.ArrayExpression;
import org.codehaus.groovy.ast.expr.CastExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstructorCallExpression;
import org.codehaus.groovy.ast.expr.DeclarationExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.LambdaExpression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.MethodPointerExpression;
import org.codehaus.groovy.ast.expr.MethodReferenceExpression;
import org.codehaus.groovy.ast.expr.PropertyExpression;
import org.codehaus.groovy.ast.expr.StaticMethodCallExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.CatchStatement;
import org.codehaus.groovy.ast.stmt.ForStatement;
import org.codehaus.groovy.classgen.GeneratorContext;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilePhase;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.control.customizers.CompilationCustomizer;
import org.codehaus.groovy.control.customizers.SecureASTCustomizer;
import org.codehaus.groovy.syntax.Types;

import java.io.IOException;
import java.io.Reader;
import java.util.List;
import java.util.Set;

/**
 * Groovy AST 沙箱禁止危险方法、属性、构造器、类表达式和静态调用。
 * 内建 receiver 名单会绕过自定义表达式检查；类型约束必须放在 ExpressionChecker 中。
 */
public final class GroovyAstSecurityCustomizer extends SecureASTCustomizer {
    static final String GRAB_TRANSFORM = "groovy.grape.GrabAnnotationTransformation";

    private static final Set<String> DISALLOWED_METHODS = Set.of(
            "defineClass",
            "exec",
            "execute",
            "evaluate",
            "forName",
            "getClass",
            "getClasses",
            "getClassLoader",
            "getBinding",
            "getDelegate",
            "getConstructor",
            "getConstructors",
            "getDeclaredClasses",
            "getDeclaredConstructor",
            "getDeclaredConstructors",
            "getDeclaredField",
            "getDeclaredFields",
            "getDeclaredMethod",
            "getDeclaredMethods",
            "getField",
            "getFields",
            "getMetaClass",
            // 元方法发现与调用可按字符串名称绕过其余方法黑名单。
            "respondsTo",
            "doMethodInvoke",
            "hasProperty",
            "getMetaMethod",
            "getStaticMetaMethod",
            "getMethod",
            "getMethods",
            "getOwner",
            "getProperty",
            "getAt",
            "getThisObject",
            "getProtectionDomain",
            "getSystemClassLoader",
            "invoke",
            "invokeMethod",
            "loadClass",
            "newInstance",
            "setAccessible",
            "setBinding",
            "setDelegate",
            "setMetaClass",
            "setProperty",
            "putAt",
            "start",
            "trySetAccessible",
            "run",
            // 已知 SecureASTCustomizer 黑名单绕过向量：
            // with/identity/tap 改变闭包委派；asType 触发隐式转换；
            // getRuntime/spawn/waitFor*/destroy 进程面；exit/halt/load JVM 面
            "with",
            "identity",
            "tap",
            "asType",
            "getRuntime",
            "spawn",
            "waitFor",
            "waitForOrKill",
            "destroy",
            "exit",
            "halt",
            "load",
            "loadLibrary",
            "getenv",
            "getProperties",
            "clearProperty",
            "newReader",
            "newWriter",
            "newInputStream",
            "newOutputStream",
            // 网络/文件/线程逃逸向量（DGM 入口）：构造器与类表达式虽已全禁，
            // 但字符串字面量 receiver 可经 DefaultGroovyMethods 组成
            // "file://...".toURL().text / "http://...".toURL() 之类的链路，
            // 因此这些方法名必须与上面的 JVM/进程向量同等级封禁。
            "toURL",
            "toURI",
            "openStream",
            "openConnection",
            "getText",
            "getBytes",
            "readLines",
            "readBytes",
            "eachLine",
            "splitEachLine",
            "eachByte",
            "withReader",
            "withWriter",
            "withWriterAppend",
            "withStream",
            "withInputStream",
            "withOutputStream",
            "withDataInputStream",
            "withDataOutputStream",
            "withObjectInputStream",
            "withObjectOutputStream",
            "newPrintWriter",
            "newObjectInputStream",
            "newObjectOutputStream",
            "newBufferedWriter",
            "sleep"
    );

    private static final Set<String> VALUE_TYPES = Set.of(
            "boolean", "byte", "char", "short", "int", "long", "float", "double",
            "java.lang.Object", "java.lang.String", "java.lang.Boolean", "java.lang.Character",
            "java.lang.Number", "java.lang.Byte", "java.lang.Short", "java.lang.Integer",
            "java.lang.Long", "java.lang.Float", "java.lang.Double", "java.lang.Iterable",
            "java.math.BigDecimal", "java.math.BigInteger",
            "java.util.Collection", "java.util.List", "java.util.Map", "java.util.Set");


    private static final Set<String> DISALLOWED_PROPERTIES = Set.of(
            "binding",
            "class",
            // properties 会暴露底层 Map（getProperties 在方法黑名单，但属性表达式
            // 只查本清单）：input.properties['class'] 可绕过 getClass() 封禁拿到
            // Class 对象，是反射链的入口缝隙，必须与 class 同级封禁。
            "properties",
            "classLoader",
            "constructors",
            "declaredConstructors",
            "declaredFields",
            "declaredMethods",
            "delegate",
            "fields",
            "metaClass",
            "methods",
            "owner",
            "protectionDomain",
            "thisObject",
            "variables",
            "out",
            "err",
            "in",
            "securityManager"
    );

    public GroovyAstSecurityCustomizer() {
        setPackageAllowed(false);
        setMethodDefinitionAllowed(false);
        setClosuresAllowed(true);
        setAllowedImports(List.of());
        setAllowedStarImports(List.of());
        setAllowedStaticImports(List.of());
        setAllowedStaticStarImports(List.of());
        setDisallowedExpressions(List.of(
                ConstructorCallExpression.class,
                ClassExpression.class,
                StaticMethodCallExpression.class,
                MethodPointerExpression.class,
                MethodReferenceExpression.class
        ));
        addExpressionCheckers(GroovyAstSecurityCustomizer::isExpressionAllowed);
    }

    static CompilationCustomizer earlyRejection() {
        return new EarlyRejectionCustomizer();
    }

    private static boolean isExpressionAllowed(Expression expression) {
        if (expression instanceof ArrayExpression array) {
            return isValueType(array.getElementType());
        }
        if (expression instanceof CastExpression cast) {
            return isValueType(cast.getType());
        }
        if (expression instanceof BinaryExpression binary
                && binary.getOperation().getType() == Types.LEFT_SQUARE_BRACKET) {
            // Object.getAt(String) may dispatch to a bean property, including class/metaClass.
            // Computed keys cannot be checked here; Map/List.get remains available for data access.
            return binary.getRightExpression() instanceof ConstantExpression key
                    && (key.getValue() instanceof Number
                    || key.getValue() instanceof String name && isPropertyAllowed(name));
        }
        if (expression instanceof MethodCallExpression methodCall) {
            // spread 安全调用（*.）与 GString 动态方法名一律拒绝：
            // 两者都能让实际调用的方法名逃过静态名单检查。
            if (methodCall.isSpreadSafe()) {
                return false;
            }
            String method = methodCall.getMethodAsString();
            return method != null && !DISALLOWED_METHODS.contains(method);
        }
        if (expression instanceof PropertyExpression propertyExpression) {
            String property = propertyExpression.getPropertyAsString();
            return property != null && isPropertyAllowed(property);
        }
        if (expression instanceof VariableExpression variableExpression) {
            return isPropertyAllowed(variableExpression.getName())
                    && isValueType(variableExpression.getOriginType());
        }
        return true;
    }

    private static boolean isValueType(ClassNode type) {
        if (type.isArray()) {
            return isValueType(type.getComponentType());
        }
        String name = type.getName();
        return VALUE_TYPES.contains(name) || (name.indexOf('.') < 0
                && (VALUE_TYPES.contains("java.lang." + name)
                || VALUE_TYPES.contains("java.math." + name)
                || VALUE_TYPES.contains("java.util." + name)));
    }

    private static boolean isPropertyAllowed(String name) {
        // Groovy also exposes bean aliases such as MetaClass -> getMetaClass().
        return !DISALLOWED_PROPERTIES.contains(name) && (name.isEmpty()
                || !DISALLOWED_PROPERTIES.contains(Character.toLowerCase(name.charAt(0)) + name.substring(1)));
    }

    private static final class EarlyRejectionCustomizer extends CompilationCustomizer {
        private EarlyRejectionCustomizer() {
            super(CompilePhase.CONVERSION);
        }

        @Override
        public void call(SourceUnit source, GeneratorContext context, ClassNode classNode)
                throws CompilationFailedException {
            ModuleNode module = source.getAST();
            if (module == null) {
                return;
            }
            if (module.getClasses().isEmpty() || classNode != module.getClasses().getFirst()) {
                return;
            }
            rejectAtTokens(source, module);
            if (module.hasPackageName()) {
                source.addFatalError("Package declarations are not allowed", module.getPackage());
            }
            rejectImports(source, module);
            if (!module.getMethods().isEmpty()) {
                source.addFatalError("Method definitions are not allowed", module.getMethods().getFirst());
            }
            for (ClassNode candidate : module.getClasses()) {
                if (!candidate.isScript()) {
                    source.addFatalError("Class definitions are not allowed", candidate);
                }
                rejectAnnotations(source, candidate);
                new AnnotationRejectingVisitor(source).visitClass(candidate);
            }
        }

        private static void rejectAtTokens(SourceUnit source, ModuleNode module) {
            try (Reader reader = source.getSource().getReader()) {
                GroovyLexer lexer = new GroovyLexer(CharStreams.fromReader(reader));
                Token token;
                do {
                    token = lexer.nextToken();
                    if (token.getType() == GroovyLexer.AT) {
                        source.addFatalError("Annotations and direct field access are not allowed", module);
                        return;
                    }
                } while (token.getType() != Token.EOF);
            } catch (IOException exception) {
                source.addFatalError("Unable to validate source annotations", module);
            }
        }

        private static void rejectImports(SourceUnit source, ModuleNode module)
                throws CompilationFailedException {
            if (!module.getImports().isEmpty()) {
                source.addFatalError("Imports are not allowed", module.getImports().getFirst());
            }
            if (!module.getStarImports().isEmpty()) {
                source.addFatalError("Imports are not allowed", module.getStarImports().getFirst());
            }
            if (!module.getStaticImports().isEmpty()) {
                ImportNode importNode = module.getStaticImports().values().iterator().next();
                source.addFatalError("Imports are not allowed", importNode);
            }
            if (!module.getStaticStarImports().isEmpty()) {
                ImportNode importNode = module.getStaticStarImports().values().iterator().next();
                source.addFatalError("Imports are not allowed", importNode);
            }
        }

        private static void rejectAnnotations(SourceUnit source, AnnotatedNode node) {
            for (var annotation : node.getAnnotations()) {
                if (annotation.getLineNumber() > 0) {
                    source.addFatalError("Annotations are not allowed", annotation);
                }
            }
        }

        private static final class AnnotationRejectingVisitor extends ClassCodeVisitorSupport {
            private final SourceUnit source;

            private AnnotationRejectingVisitor(SourceUnit source) {
                this.source = source;
            }

            @Override
            protected SourceUnit getSourceUnit() {
                return source;
            }

            @Override
            public void visitAnnotations(AnnotatedNode node) {
                rejectAnnotations(source, node);
                super.visitAnnotations(node);
            }

            @Override
            public void visitDeclarationExpression(DeclarationExpression expression) {
                rejectAnnotations(source, expression);
                super.visitDeclarationExpression(expression);
            }

            @Override
            public void visitClosureExpression(ClosureExpression expression) {
                rejectParameters(source, expression.getParameters());
                super.visitClosureExpression(expression);
            }

            @Override
            public void visitLambdaExpression(LambdaExpression expression) {
                rejectParameters(source, expression.getParameters());
                super.visitLambdaExpression(expression);
            }

            @Override
            public void visitCatchStatement(CatchStatement statement) {
                rejectAnnotations(source, statement.getVariable());
                super.visitCatchStatement(statement);
            }

            @Override
            public void visitForLoop(ForStatement statement) {
                if (!isValueType(statement.getVariable().getType())) {
                    source.addFatalError("Only value types are allowed for loop variables", statement);
                }
                super.visitForLoop(statement);
            }

            private static void rejectParameters(SourceUnit source, Parameter[] parameters) {
                if (parameters == null) {
                    return;
                }
                for (Parameter parameter : parameters) {
                    rejectAnnotations(source, parameter);
                    if (!isValueType(parameter.getType())) {
                        source.addFatalError("Only value types are allowed for closure parameters", parameter);
                    }
                }
            }
        }
    }
}
