/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.condition;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import com.yicore.runtime.context.ContextSnapshot;
import com.yicore.runtime.context.ReadOnlyContext;
import com.yicore.runtime.context.SafeContextPath;
import com.yicore.runtime.error.ErrorCategory;
import com.yicore.runtime.error.ErrorCodes;
import com.yicore.runtime.error.ExecutionError;
import com.yicore.runtime.error.RuntimeFailure;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

public final class ConditionEvaluator {
    private static final String FAILURE_MESSAGE = "Condition evaluation failed";
    private static final int MAX_EXPRESSION_DEPTH = 128;
    private static final int MAX_REGEX_LENGTH = 1_024;
    private static final int MAX_REGEX_INPUT_LENGTH = 65_536;

    private final Function<ConditionRule, Boolean> ruleOverride;

    public ConditionEvaluator() {
        this(null);
    }

    ConditionEvaluator(Function<ConditionRule, Boolean> ruleOverride) {
        this.ruleOverride = ruleOverride;
    }

    public boolean evaluate(ConditionExpression expression, ReadOnlyContext context) {
        return evaluate(expression, context, snapshotValues(context));
    }

    public boolean evaluate(
            ConditionExpression expression,
            ReadOnlyContext context,
            Map<String, Object> plainSnapshot
    ) {
        return evaluate(expression, context, plainSnapshot, false);
    }

    public boolean evaluateRuntime(
            ConditionExpression expression,
            ReadOnlyContext context,
            Map<String, Object> plainSnapshot
    ) {
        return evaluate(expression, context, plainSnapshot, true);
    }

    private boolean evaluate(
            ConditionExpression expression,
            ReadOnlyContext context,
            Map<String, Object> plainSnapshot,
            boolean requireDynamicMatchPattern
    ) {
        Objects.requireNonNull(expression, "expression");
        Objects.requireNonNull(context, "context");
        try {
            return evaluate(expression, context, plainSnapshot, 0, requireDynamicMatchPattern);
        } catch (RuntimeFailure failure) {
            throw failure;
        } catch (Throwable failure) {
            rethrowIfFatal(failure);
            throw conditionFailure(failure);
        }
    }

    private boolean evaluate(
            ConditionExpression expression,
            ReadOnlyContext context,
            Map<String, Object> snapshot,
            int depth,
            boolean requireDynamicMatchPattern
    ) {
        if (depth >= MAX_EXPRESSION_DEPTH) {
            throw conditionFailure(null);
        }
        return switch (expression.logic()) {
            case RULE -> evaluateRule(expression.rule(), context, snapshot, requireDynamicMatchPattern);
            case AND -> evaluateAnd(expression.children(), context, snapshot, depth + 1, requireDynamicMatchPattern);
            case OR -> evaluateOr(expression.children(), context, snapshot, depth + 1, requireDynamicMatchPattern);
            case NOT -> !evaluate(expression.children().getFirst(), context, snapshot, depth + 1,
                    requireDynamicMatchPattern);
        };
    }

    private boolean evaluateAnd(
            List<ConditionExpression> children,
            ReadOnlyContext context,
            Map<String, Object> snapshot,
            int depth,
            boolean requireDynamicMatchPattern
    ) {
        for (ConditionExpression child : children) {
            if (!evaluate(child, context, snapshot, depth, requireDynamicMatchPattern)) {
                return false;
            }
        }
        return true;
    }

    private boolean evaluateOr(
            List<ConditionExpression> children,
            ReadOnlyContext context,
            Map<String, Object> snapshot,
            int depth,
            boolean requireDynamicMatchPattern
    ) {
        for (ConditionExpression child : children) {
            if (evaluate(child, context, snapshot, depth, requireDynamicMatchPattern)) {
                return true;
            }
        }
        return false;
    }

    private boolean evaluateRule(ConditionRule rule, ReadOnlyContext context, Map<String, Object> snapshot,
                                 boolean requireDynamicMatchPattern) {
        if (ruleOverride != null) {
            return Boolean.TRUE.equals(ruleOverride.apply(rule));
        }
        Object left = resolve(rule.leftPath(), context, snapshot);
        Object right = rule.rightPath() == null
                ? rule.rightLiteral()
                : resolve(rule.rightPath(), context, snapshot);
        return switch (rule.operator()) {
            case EQ -> equalValues(left, right);
            case NE -> !equalValues(left, right);
            case GT -> greaterThan(left, right);
            case GE -> greaterThanOrEqual(left, right);
            case LT -> lessThan(left, right);
            case LE -> lessThanOrEqual(left, right);
            case IN -> requiredOperandsPresent(left, right) && in(left, right);
            case NOT_IN -> requiredOperandsPresent(left, right) && !in(left, right);
            case CONTAINS -> requiredOperandsPresent(left, right) && contains(left, right);
            case STARTS_WITH -> requiredOperandsPresent(left, right) && startsWith(left, right);
            case ENDS_WITH -> requiredOperandsPresent(left, right) && endsWith(left, right);
            case IS_NULL -> left == null;
            case NOT_NULL -> left != null;
            case EMPTY -> empty(left);
            case NOT_EMPTY -> !empty(left);
            case MATCHES -> matches(rule, left, right, requireDynamicMatchPattern);
        };
    }

    private static boolean matches(ConditionRule rule, Object left, Object right,
                                   boolean requireDynamicMatchPattern) {
        if (requireDynamicMatchPattern && rule.rightPath() != null && !(right instanceof String)) {
            throw conditionFailure(null);
        }
        return requiredOperandsPresent(left, right) && matches(left, right);
    }

    private static boolean requiredOperandsPresent(Object left, Object right) {
        return left != null && right != null;
    }

    private static Object resolve(String path, ReadOnlyContext context, Map<String, Object> snapshot) {
        try {
            SafeContextPath safePath = SafeContextPath.parse(path);
            return snapshot == null ? safePath.read(context) : safePath.read(snapshot);
        } catch (RuntimeException failure) {
            throw conditionFailure(failure);
        }
    }

    private static boolean equalValues(Object left, Object right) {
        if (left instanceof Number leftNumber && right instanceof Number rightNumber) {
            return decimal(leftNumber).compareTo(decimal(rightNumber)) == 0;
        }
        return Objects.equals(left, right);
    }

    private static boolean greaterThan(Object left, Object right) {
        Integer compared = compareNumbers(left, right);
        return compared != null && compared > 0;
    }

    private static boolean greaterThanOrEqual(Object left, Object right) {
        Integer compared = compareNumbers(left, right);
        return compared != null && compared >= 0;
    }

    private static boolean lessThan(Object left, Object right) {
        Integer compared = compareNumbers(left, right);
        return compared != null && compared < 0;
    }

    private static boolean lessThanOrEqual(Object left, Object right) {
        Integer compared = compareNumbers(left, right);
        return compared != null && compared <= 0;
    }

    private static Integer compareNumbers(Object left, Object right) {
        if (left == null || right == null) {
            return null;
        }
        if (!(left instanceof Number leftNumber) || !(right instanceof Number rightNumber)) {
            throw conditionFailure(null);
        }
        return decimal(leftNumber).compareTo(decimal(rightNumber));
    }

    private static BigDecimal decimal(Number value) {
        // "NaN"/"Infinity"/"-Infinity" 无法被 BigDecimal 解析，构造时即抛
        // NumberFormatException 并由下方 catch 统一转为条件求值失败；
        // 因此无需（也不能）在此之后再检查 Double.isFinite——该分支不可达。
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException failure) {
            throw conditionFailure(failure);
        }
    }

    private static boolean in(Object left, Object right) {
        if (!(right instanceof Collection<?> collection)) {
            throw conditionFailure(null);
        }
        for (Object candidate : collection) {
            if (equalValues(left, candidate)) {
                return true;
            }
        }
        return false;
    }

    private static boolean contains(Object left, Object right) {
        if (left == null) {
            return false;
        }
        if (left instanceof String string) {
            if (!(right instanceof String fragment)) {
                throw conditionFailure(null);
            }
            return string.contains(fragment);
        }
        if (left instanceof Collection<?> collection) {
            for (Object candidate : collection) {
                if (equalValues(candidate, right)) {
                    return true;
                }
            }
            return false;
        }
        if (left instanceof Map<?, ?> map) {
            if (!(right instanceof String key)) {
                throw conditionFailure(null);
            }
            return map.containsKey(key);
        }
        throw conditionFailure(null);
    }

    private static boolean startsWith(Object left, Object right) {
        String[] operands = stringOperands(left, right);
        return operands != null && operands[0].startsWith(operands[1]);
    }

    private static boolean endsWith(Object left, Object right) {
        String[] operands = stringOperands(left, right);
        return operands != null && operands[0].endsWith(operands[1]);
    }

    private static String[] stringOperands(Object left, Object right) {
        if (left == null || right == null) {
            return null;
        }
        if (!(left instanceof String leftString) || !(right instanceof String rightString)) {
            throw conditionFailure(null);
        }
        return new String[]{leftString, rightString};
    }

    private static boolean empty(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof String string) {
            return string.isEmpty();
        }
        if (value instanceof Collection<?> collection) {
            return collection.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return map.isEmpty();
        }
        throw conditionFailure(null);
    }

    /**
     * re2j Pattern 编译与模式长度成正比，MATCHES 在 WHEN 循环中逐迭代求值，
     * 必须缓存编译产物（容量有界，淘汰策略为 LRU）。
     */
    private static final int REGEX_CACHE_CAPACITY = 256;
    private static final java.util.Map<String, Pattern> REGEX_CACHE =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Pattern> eldest) {
                    return size() > REGEX_CACHE_CAPACITY;
                }
            });

    private static boolean matches(Object left, Object right) {
        if (left == null || right == null) {
            return false;
        }
        if (!(left instanceof String value) || !(right instanceof String regex)) {
            throw conditionFailure(null);
        }
        if (regex.length() > MAX_REGEX_LENGTH || value.length() > MAX_REGEX_INPUT_LENGTH) {
            throw conditionFailure(null);
        }
        Pattern pattern = REGEX_CACHE.computeIfAbsent(regex, ConditionEvaluator::compileRegex);
        return pattern.matcher(value).matches();
    }

    private static Pattern compileRegex(String regex) {
        try {
            return Pattern.compile(regex);
        } catch (PatternSyntaxException failure) {
            throw conditionFailure(failure);
        }
    }

    private static Map<String, Object> snapshotValues(ReadOnlyContext context) {
        return context instanceof ContextSnapshot snapshot ? snapshot.values() : null;
    }

    private static RuntimeFailure conditionFailure(Throwable cause) {
        ExecutionError error = new ExecutionError(
                ErrorCodes.RUNTIME_CONDITION,
                FAILURE_MESSAGE,
                null,
                null,
                ErrorCategory.CONDITION,
                false,
                Map.of(),
                List.of()
        );
        return cause == null ? new RuntimeFailure(error) : new RuntimeFailure(error, cause);
    }

    private static void rethrowIfFatal(Throwable failure) {
        if (failure instanceof OutOfMemoryError
                || failure instanceof StackOverflowError
                || failure instanceof ThreadDeath
                || failure instanceof LinkageError) {
            throw (Error) failure;
        }
    }
}
