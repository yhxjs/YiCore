/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.flow;

import com.yicore.runtime.component.ComponentContract;
import com.yicore.runtime.component.ComponentKind;
import com.yicore.runtime.component.ComponentRequest;
import com.yicore.runtime.component.ComponentResult;
import com.yicore.runtime.component.RuntimeComponent;
import com.yicore.runtime.component.ValueResult;
import com.yicore.runtime.contract.FieldSchema;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Executes a decision-table definition embedded in its immutable component version. */
@Component
public final class DecisionTableRuntimeComponent implements RuntimeComponent {
    private static final ComponentContract CONTRACT = new ComponentContract(Set.of("input", "vars"), Set.of(),
            Map.of("required", List.of("decisionTable"), "properties", Map.of("decisionTable", "object")));

    @Override public String code() { return "decisionTable"; }
    @Override public ComponentKind kind() { return ComponentKind.ACTION; }
    @Override public ComponentContract contract() { return CONTRACT; }

    @Override
    public ComponentResult execute(ComponentRequest request) {
        request.cancellation().throwIfCancelled(request.nodeId());
        request.deadline().throwIfExpired(request.nodeId());
        var definition = DecisionTableRules.parse(request.config().get("decisionTable"));
        var input = new LinkedHashMap<String, Object>();
        for (var column : definition.inputColumns()) input.put(column.key(), request.input().get("input." + column.key()));
        request.traceData().input(new FieldSchema(DecisionTableRules.inputSchema(definition)), input);
        List<DecisionTableRules.Rule> matched = definition.rules().stream()
                .filter(rule -> DecisionTableRules.matches(rule, input, definition.inputColumns())).toList();
        if ("UNIQUE".equals(definition.hitPolicy()) && matched.size() > 1)
            throw new IllegalStateException("唯一命中决策表在运行时匹配了多条规则");
        List<DecisionTableRules.Rule> selected = switch (definition.hitPolicy()) {
            case "FIRST_MATCH" -> matched.isEmpty() ? List.of() : List.of(matched.getFirst());
            case "UNIQUE" -> matched;
            case "ALL_COLLECT" -> matched;
            default -> throw new IllegalStateException("Unsupported decision-table hit policy");
        };
        var selectedIds = selected.stream().map(DecisionTableRules.Rule::id).collect(java.util.stream.Collectors.toSet());
        var summary = new LinkedHashMap<String, Object>();
        summary.put("decisionEvaluationSummary", true);
        summary.put("decisionEvaluationStart", true);
        summary.put("decisionHitPolicy", definition.hitPolicy());
        summary.put("decisionRuleHit", !selected.isEmpty());
        summary.put("decisionRuleSelected", true);
        summary.put("decisionRuleIds", selected.isEmpty() ? List.of("DEFAULT") : selected.stream().map(DecisionTableRules.Rule::id).toList());
        summary.put("decisionRuleId", selected.isEmpty() ? "DEFAULT" : selected.getFirst().id());
        summary.put("decisionResultCodes", selected.isEmpty() ? List.of("DEFAULT") : selected.stream()
                .map(rule -> rule.resultCode().isBlank() ? "UNSPECIFIED" : rule.resultCode()).toList());
        String reasons = selected.isEmpty() ? "未命中规则，返回默认结果" : selected.stream().map(DecisionTableRules.Rule::reason)
                .filter(reason -> !reason.isBlank()).distinct().collect(java.util.stream.Collectors.joining("；"));
        if (!reasons.isBlank()) summary.put("decisionRuleReason", reasons);
        request.traceData().decision(summary);
        for (var rule : definition.rules()) {
            request.cancellation().throwIfCancelled(request.nodeId());
            request.deadline().throwIfExpired(request.nodeId());
            boolean hit = matched.contains(rule);
            boolean chosen = selectedIds.contains(rule.id());
            var detail = new LinkedHashMap<String, Object>();
            detail.put("decisionRuleId", rule.id());
            detail.put("decisionRuleHit", hit);
            detail.put("decisionRuleSelected", chosen);
            detail.put("decisionHitPolicy", definition.hitPolicy());
            detail.put("decisionResultCode", rule.resultCode().isBlank() ? "UNSPECIFIED" : rule.resultCode());
            if (chosen) {
                if (!rule.reason().isBlank()) detail.put("decisionRuleReason", rule.reason());
            }
            request.traceData().decision(detail);
        }
        Object value;
        if ("ALL_COLLECT".equals(definition.hitPolicy())) {
            value = selected.stream().map(DecisionTableRules.Rule::outputs).toList();
        } else {
            value = selected.isEmpty() ? definition.defaultOutputs() : selected.getFirst().outputs();
        }
        var output = new LinkedHashMap<String, Object>(); output.put("result", value);
        request.traceData().output(new FieldSchema(DecisionTableRules.componentOutputSchema(definition)), output);
        return new ValueResult(output);
    }
}
