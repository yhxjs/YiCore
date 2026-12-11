# YiCore IR Model

[Simplified Chinese](ir-model.md) · **English**

FlowDocument is the sole authoring model. YiCore IR is its server-generated execution artifact. Only schema version `1.1` is accepted.

## Document Structure

```json
{
  "schemaVersion": "1.1",
  "chain": {
    "code": "order-check",
    "name": "Order check",
    "version": "1",
    "root": { "id": "root", "type": "THEN", "children": [], "extensions": {} },
    "variables": []
  },
  "limits": {
    "timeoutMs": 30000,
    "maxIterations": 1000,
    "maxParallelism": 16,
    "maxDepth": 32,
    "maxNodeExecutions": 10000,
    "maxContextBytes": 10485760
  },
  "ui": {
    "positions": {},
    "notes": {},
    "collapsedNodeIds": [],
    "viewport": { "x": 0, "y": 0, "zoom": 1 },
    "annotations": [
      {
        "id": "annotation:review",
        "text": "Review this branch",
        "position": { "x": 320, "y": 180 },
        "scopeOwnerNodeId": null
      }
    ]
  }
}
```

Every node `id` must be unique within the document. Runtime semantics are determined by `chain` and `limits`. The `ui` section stores only positions, viewport state, collapsed state, and notes, and is excluded from the semantic hash.


`ui.annotations` is an optional collection of presentation-only text annotations. Each annotation has a stable `id` distinct from node IDs, `text` of at most 255 characters, a finite `position`, and a nullable `scopeOwnerNodeId`; a non-null owner must reference a `FOR`, `WHILE`, or `ITERATOR` node. Annotations do not affect execution, publishing gates, or the semantic hash.

## Node Types

| Type | Semantics |
| --- | --- |
| `COMPONENT` | Invokes a registered Runtime component with structured configuration |
| `THEN` | Executes child nodes sequentially |
| `WHEN` | Executes branches in parallel and joins them with `ALL`, `ANY`, or `FIRST_COMPLETED` |
| `IF` | Evaluates a condition and selects a then or else branch |
| `SWITCH` | Selects among conditional named cases and an optional default branch |
| `FOR` | Repeats for a fixed number of iterations |
| `WHILE` | Repeats while a condition remains true |
| `ITERATOR` | Iterates over a collection path in the context |
| `PRE` | Executes prerequisite child nodes before the main body |
| `TRY` | Executes a body, matching error catches, and an optional finally branch |
| `BREAK` | Exits the current loop or a specified loop |
| `SCRIPT` | Invokes an exact script code, version, and function-library version |
| `COMPONENT_REF` | Invokes an exact child-chain code and version |
| `HALT` | Terminates chain execution with an explicit status |

Nodes may declare resilience policies, error handlers, and `extensions`. The compiler rejects fields that do not apply to the node type, missing relations, duplicate IDs, invalid references, and unreachable structures.

Each `WHEN` branch reads an independent snapshot of its parent context. `ALL` waits for every branch to succeed and merges them in IR branch order; `ANY` selects the first successful completion; `FIRST_COMPLETED` selects the first completion, including a failure. Selection cancels the remaining branches, and `ANY` and `FIRST_COMPLETED` merge only the winning branch's context changes. `ALL` with `FAIL_FAST` cancels the remaining branches on the first failure.

Nested `WHEN` nodes preserve the same completion policies. A waiting parent branch suspends its parallel permits, its children compete for slots on independent virtual threads, and the parent reacquires its permits before normal continuation. Nested branches can therefore run even when parent branches occupy every thread in a caller-provided fixed executor. Top-level branches still use that executor, and Runtime does not close it. Permit acquisition, restoration, and branch waits honor cancellation and deadlines. After cancellation or timeout, `TRY.finally` must also restore suspended permits under an independent bounded cleanup deadline. If slots remain unavailable, cleanup fails rather than bypassing the parallelism limit.

Invocation mappings use relative field names: `inputMap` keys name callee input fields and values name caller context paths; `outputMap` keys name relative result paths and values name caller write paths. `SCRIPT` and atomic `COMPONENT` use `value` for the entire result. `COMPONENT_REF` uses `output` for the complete public output and public field names for individual values. Mapping keys do not include `input.`, `output.`, or `result.` namespace prefixes.

## Variables and Context

A variable declaration contains:

- `path`: a declared path under `input.*`, `vars.*`, or `output.*`.
- `type`: `string`, `number`, `boolean`, `json`, or `list`.
- `direction`: `INPUT`, `LOCAL`, or `OUTPUT`.
- `required`: only input variables can require a caller-provided value.
- `defaultValue`: must match the variable type.
- `mergePolicy`: the policy for resolving concurrent write conflicts.
- `customStrategy`: the stable registered name used by a `CUSTOM` policy.

Expressions read from the `$.input`, `$.vars`, and `$.output` namespaces. Parallel joins support `REJECT`, `FIRST`, `LAST`, `LIST`, `SUM`, `MIN`, `MAX`, and `CUSTOM`. An unknown custom strategy, a write across variable directions, or a mismatched default value blocks publishing.

## Execution Limits

| Limit | Default | Hard Maximum |
| --- | ---: | ---: |
| `timeoutMs` | 30,000 | 600,000 |
| `maxIterations` | 1,000 | 100,000 |
| `maxParallelism` | 16 | 128 |
| `maxDepth` | 32 | 128 |
| `maxNodeExecutions` | 10,000 | 1,000,000 |
| `maxContextBytes` | 10 MiB | 100 MiB |

Authoring policies may set lower optional limits, but they cannot exceed the Runtime hard maximums.

`maxParallelism` limits branches that are actively executing; parents waiting for nested branches do not occupy slots. Branches queue when slots are unavailable, so the winners of `ANY` and `FIRST_COMPLETED` depend on actual scheduling and completion order rather than a guaranteed branch index.

## Versions, Hashes, and Publishing

Saving updates only the business document draft. During validation, successful compilation creates an immutable executable version, which must also pass platform validation before publishing. The semantic hash covers executable IR and excludes presentation-only UI metadata. Publishing must pin exact versions for every `SCRIPT` and `COMPONENT_REF` and verify that the reference closure is complete, acyclic, and available.

Execution records store the chain version and compiled hash, so draft changes cannot alter completed or running snapshots. Publishing a new version or rolling back affects only newly acquired Registry snapshots.

A complete valid example is available at `yicore-runtime/src/test/resources/ir/all-nodes.json`. Invalid UI cases are in `invalid-ui-cases.json` in the same directory.
