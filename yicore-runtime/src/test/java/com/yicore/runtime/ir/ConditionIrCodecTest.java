/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.runtime.ir;

import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.compile.DefaultRuntimeCompiler;
import com.yicore.runtime.component.MutableComponentRegistry;
import com.yicore.runtime.condition.ComparisonOperator;
import com.yicore.runtime.condition.ConditionLogic;
import com.yicore.runtime.condition.SelectorKind;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConditionIrCodecTest {
    private final IrCodec codec = new IrCodec();

    @Test
    void roundTripsAndCompilesDocumentedEmbeddedConditionConfig() {
        String json = """
                {
                  "schemaVersion": "1.1",
                  "chain": {
                    "code": "conditions",
                    "name": "Conditions",
                    "version": "1",
                    "root": {
                      "id": "if",
                      "type": "IF",
                      "config": {
                        "conditionExpression": {
                          "logic": "AND",
                          "children": [
                            {"logic": "RULE", "rule": {
                              "leftPath": "$.input.amount", "operator": "GE", "rightLiteral": 10
                            }},
                            {"logic": "NOT", "children": [
                              {"logic": "RULE", "rule": {
                                "leftPath": "$.input.blocked", "operator": "EQ", "rightLiteral": true
                              }}
                            ]}
                          ]
                        }
                      },
                      "thenBranch": {"id": "then", "type": "THEN"}
                    },
                    "variables": []
                  },
                  "limits": {"timeoutMs":30000,"maxIterations":1000,"maxParallelism":16,"maxDepth":32,"maxNodeExecutions":10000,"maxContextBytes":10485760},
                  "ui": {"positions":{"if":{"x":0,"y":0},"then":{"x":1,"y":1}},"notes":{},"collapsedNodeIds":[],"viewport":{"x":0,"y":0,"zoom":1}}
                }
                """;

        IrDocument decoded = codec.decode(json);
        IrDocument roundTripped = codec.decode(codec.encode(decoded));
        CompiledChain compiled = new DefaultRuntimeCompiler(
                new MutableComponentRegistry(), (code, version) -> null).compile(roundTripped);

        assertEquals(decoded, roundTripped);
        assertEquals(ConditionLogic.AND, compiled.root().conditionExpression().logic());
        assertEquals(ComparisonOperator.GE,
                compiled.root().conditionExpression().children().getFirst().rule().operator());
    }

    @Test
    void roundTripsSwitchWhitespaceAndCaseExactly() {
        String json = """
                {
                  "schemaVersion": "1.1",
                  "chain": {
                    "code": "exact-selector",
                    "name": "Exact selector",
                    "version": "1",
                    "root": {
                      "id": "switch",
                      "type": "SWITCH",
                      "config": {"selector": {"kind": "LITERAL", "value": " A "}},
                      "cases": {
                        "A": {"id": "plain", "type": "THEN"},
                        " A ": {"id": "spaced", "type": "THEN"}
                      }
                    },
                    "variables": []
                  },
                  "limits": {"timeoutMs":30000,"maxIterations":1000,"maxParallelism":16,"maxDepth":32,"maxNodeExecutions":10000,"maxContextBytes":10485760},
                  "ui": {"positions":{"switch":{"x":0,"y":0},"plain":{"x":1,"y":1},"spaced":{"x":2,"y":2}},"notes":{},"collapsedNodeIds":[],"viewport":{"x":0,"y":0,"zoom":1}}
                }
                """;

        IrDocument roundTripped = codec.decode(codec.encode(codec.decode(json)));
        CompiledChain compiled = new DefaultRuntimeCompiler(
                new MutableComponentRegistry(), (code, version) -> null).compile(roundTripped);

        assertEquals(" A ", compiled.root().switchSelector().value());
        assertEquals(java.util.Set.of("A", " A "), compiled.root().cases().keySet());
    }

    @Test
    void preservesSwitchCaseOrderAndHashAcrossCodecRoundTripDeterministically() {
        String json = """
                {
                  "schemaVersion": "1.1",
                  "chain": {
                    "code": "ordered-selector",
                    "name": "Ordered selector",
                    "version": "1",
                    "root": {
                      "id": "switch",
                      "type": "SWITCH",
                      "config": {
                        "z": 2,
                        "a": 1,
                        "selector": {"kind": "LITERAL", "value": "B"}
                      },
                      "cases": {
                        "B": {"id": "b", "type": "THEN", "config": {"z": 2, "a": 1}},
                        "A": {"id": "a", "type": "THEN"},
                        " B ": {"id": "spaced", "type": "THEN"}
                      }
                    },
                    "variables": []
                  },
                  "limits": {"timeoutMs":30000,"maxIterations":1000,"maxParallelism":16,"maxDepth":32,"maxNodeExecutions":10000,"maxContextBytes":10485760},
                  "ui": {
                    "positions": {
                      "switch": {"x": 0, "y": 0},
                      "b": {"x": 1, "y": 1},
                      "a": {"x": 2, "y": 2},
                      "spaced": {"x": 3, "y": 3}
                    },
                    "notes": {},
                    "collapsedNodeIds": [],
                    "viewport": {"x": 0, "y": 0, "zoom": 1}
                  }
                }
                """;
        DefaultRuntimeCompiler compiler = new DefaultRuntimeCompiler(
                new MutableComponentRegistry(), (code, version) -> null);

        IrDocument decoded = codec.decode(json);
        CompiledChain before = compiler.compile(decoded);
        String firstEncoding = codec.encode(decoded);
        String secondEncoding = codec.encode(decoded);
        CompiledChain after = compiler.compile(codec.decode(firstEncoding));

        assertEquals(List.of("B", "A", " B "), List.copyOf(before.root().cases().keySet()));
        assertEquals(List.of("B", "A", " B "), List.copyOf(after.root().cases().keySet()));
        assertEquals(before.semanticHash(), after.semanticHash());
        assertEquals(firstEncoding, secondEncoding);
        assertTrue(firstEncoding.indexOf("\"B\"") < firstEncoding.indexOf("\"A\""));
        assertTrue(firstEncoding.indexOf("\"A\"") < firstEncoding.indexOf("\" B \""));
        assertTrue(firstEncoding.contains("\"config\":{\"a\":1,\"z\":2}"));
        assertTrue(firstEncoding.contains(
                "\"ui\":{\"annotations\":[],\"collapsedNodeIds\":[],\"notes\":{},\"positions\":"));
    }

    @Test
    void rejectsExactDuplicateSwitchCaseKeysDuringDecode() {
        String json = """
                {
                  "schemaVersion": "1.1",
                  "chain": {
                    "code": "duplicate-selector",
                    "version": "1",
                    "root": {
                      "id": "switch",
                      "type": "SWITCH",
                      "config": {"selector": {"kind": "LITERAL", "value": "A"}},
                      "cases": {
                        "A": {"id": "first", "type": "THEN"},
                        "A": {"id": "second", "type": "THEN"}
                      }
                    }
                  }
                }
                """;

        CompileException failure = assertThrows(CompileException.class, () -> codec.decode(json));
        assertEquals("YC-COMPILE-SCHEMA", failure.code());
    }

    @Test
    void roundTripsAndCompilesDocumentedSwitchSelectorConfig() {
        String json = """
                {
                  "schemaVersion": "1.1",
                  "chain": {
                    "code": "selector",
                    "name": "Selector",
                    "version": "1",
                    "root": {
                      "id": "switch",
                      "type": "SWITCH",
                      "config": {"selector": {"kind": "PATH", "value": "$.input.tier"}},
                      "cases": {"premium": {"id": "premium", "type": "THEN"}}
                    },
                    "variables": []
                  },
                  "limits": {"timeoutMs":30000,"maxIterations":1000,"maxParallelism":16,"maxDepth":32,"maxNodeExecutions":10000,"maxContextBytes":10485760},
                  "ui": {"positions":{"switch":{"x":0,"y":0},"premium":{"x":1,"y":1}},"notes":{},"collapsedNodeIds":[],"viewport":{"x":0,"y":0,"zoom":1}}
                }
                """;

        IrDocument decoded = codec.decode(json);
        CompiledChain compiled = new DefaultRuntimeCompiler(
                new MutableComponentRegistry(), (code, version) -> null)
                .compile(codec.decode(codec.encode(decoded)));

        assertEquals(SelectorKind.PATH, compiled.root().switchSelector().kind());
        assertEquals("$.input.tier", compiled.root().switchSelector().value());
        assertEquals(Map.of(), compiled.root().config());
    }
}
