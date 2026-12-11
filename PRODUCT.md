# Product

## Users

YiCore serves platform developers who prepare data operations and reusable components, business configurators who compose those capabilities into executable rules, and operations engineers who publish and troubleshoot them. Platform administrators manage tenants, users, shared menus, resource ownership and access across tenants. Tenant administrators manage users, roles and resources within their own tenant; all tenant users are isolated from other tenants and cannot change resource tenancy. Business users work with named fields, explicit conditions, and public component inputs and outputs; developers can inspect implementation details when authorized.

## Product Purpose

YiCore is a visual rule and component orchestration platform for real-time business requests and bounded small-batch processing. Users retrieve data from different sources, clean and map fields, route by conditions, and reuse encapsulated workflow fragments. The business canvas exposes single steps, forward jumps and conditions with two destinations. Both canvases use the custom JSON 2.0 protocol. New nodes are placed independently and connected manually; moving or deleting nodes never invents connections. Developers author component-owned graphs with a searchable capability palette and consistent visual styles, including dynamically registered Java actions, runtime plugins, HTTP, scripts, typed cleaning and bounded loops with nested canvases. Components own drafts and releases; external business flows consume their public contracts. Success means a developer can publish a component and a business configurator can use its public contract without writing code or seeing its private implementation. Typed contracts, server-side authorization, immutable releases, and execution evidence make these changes verifiable.

## Brand Personality

Restrained, pragmatic, precise. The product should communicate expert confidence through clear structure, dependable feedback, and consistent operational language rather than decoration or novelty.

## Anti-references

YiCore must not resemble a marketing landing page, an illustration-led consumer app, or a decorative card gallery. Avoid oversized promotional headings, ornamental gradients, glass effects, excessive rounding, playful motion, low-density layouts, and visual treatments that obscure state, identity, or comparison.

## Design Principles

1. Put the operational task first: controls, state, evidence, and consequences should remain visible at the point of action.
2. Show the semantics needed for the current task: field types, conditions, versions, validation failures, and consequences are explicit; internal IR and implementation details belong in authorized developer views.
3. Prefer dense clarity over decorative whitespace: support scanning, comparison, repeated editing, and keyboard-driven workflows.
4. Preserve familiar product conventions: reuse established controls and interaction patterns unless a domain-specific behavior requires a clearer alternative.
5. Treat failure and recovery as first-class states: loading, empty, invalid, conflicting, unavailable, and recoverable states must be understandable without guesswork.

## Accessibility & Inclusion

Meet WCAG 2.1 AA contrast and interaction requirements. All authoring workflows must be keyboard operable with visible focus states, must not rely on color alone, and must provide clear field-level errors. Motion must convey state only and respect `prefers-reduced-motion`; dense layouts must remain readable without text overlap at supported desktop and mobile viewports.
