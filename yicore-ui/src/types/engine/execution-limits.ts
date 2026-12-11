/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
export interface ExecutionLimits {
  readonly timeoutMs: number
  readonly maxIterations: number
  readonly maxParallelism: number
  readonly maxDepth: number
  readonly maxNodeExecutions: number
  readonly maxContextBytes: number
}
