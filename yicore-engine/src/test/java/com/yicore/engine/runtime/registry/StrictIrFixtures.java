/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

final class StrictIrFixtures {
    private StrictIrFixtures() {
    }

    static String ir(String code, String version) {
        return """
                {
                  "schemaVersion":"1.1",
                  "chain":{
                    "code":"%s",
                    "name":"%s",
                    "version":"%s",
                    "root":{"id":"root","type":"HALT","haltStatus":"SUCCESS","extensions":{}},
                    "variables":[]
                  },
                  "limits":{
                    "timeoutMs":30000,
                    "maxIterations":1000,
                    "maxParallelism":16,
                    "maxDepth":32,
                    "maxNodeExecutions":10000,
                    "maxContextBytes":10485760
                  },
                  "ui":{
                    "positions":{"root":{"x":0,"y":0}},
                    "notes":{},
                    "collapsedNodeIds":[],
                    "viewport":{"x":0,"y":0,"zoom":1}
                  }
                }
                """.formatted(code, code, version);
    }
}
