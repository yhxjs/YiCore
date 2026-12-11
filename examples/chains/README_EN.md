# Sample Chain: Hello

[简体中文](README.md) · **English**

This example creates a minimal FlowDocument 2.0 business flow in the canvas and verifies the complete author, validate, publish, execute, and inspect-trace workflow.

## Prerequisites

1. Start the Server and UI by following the [Quick Start](../../docs/quickstart_EN.md).
2. Initialize the administrator and sign in.
3. This example does not require an external data source or gateway.

## Create the Flow

1. Open Business Flows and create a flow named `Hello`.
2. Declare a text field `greeting` under Flow Input and a text field `message` under Flow Output.
3. Keep the `START` to `END` connection and bind the `END` node's `message` to the flow input `greeting`.
4. Save the draft, validate it, and publish the validated version.
5. Select the flow on the Debug page and run it with `{"greeting":"hello"}`.
6. On the Execution Trace page, verify the flow version, `traceId`, completeness status, event order, and output `message`.

Flow structure:

```text
START --> END
  message <- INPUT.greeting
```

## Data Notes

Flow drafts use FlowDocument 2.0. Validation compiles them into immutable execution versions stored across tables including `yc_chain_draft`, `yc_chain`, and `yc_chain_version`. Nodes, field bindings, and layout remain in the versioned document, so separate node rows are unnecessary.

Direct database writes are not recommended. Automate authoring through the business-flow API using FlowDocument 2.0; the server generates execution IR and pins versioned dependencies when publishing.

## Extending the Example

You can add field mappings, conditional branches, and published business components. Components can encapsulate gateways, scripts, data operations, and loops. Validate and publish after every change, then compare versions and event differences in traces.
