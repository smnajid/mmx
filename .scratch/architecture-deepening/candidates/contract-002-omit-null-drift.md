Status: needs-triage
Kind: risk
Found: 2026-12-22 in show-awaiting-hub-age (P3 batch 3, confirmed by probe and by the generated sources)

# Contract 002 promises omit-null serialization that the generator never delivers

## Modules / files

- `contracts/002-trader-orders-views/openapi.yaml` (`OrderSummaryResponse.counterparty`, `.institutionCode`,
  `.handoffStatus`; the `LiveContract` omit-null notes around lines 1737-1748)
- `contracts/002-trader-orders-views/api-v1.md` (lines ~56, ~58, ~277, ~808-811)
- `backend/mmx-adapter-in-rest/src/main/java/com/mmx/order/adapter/in/rest/config/AwaitingHubJsonConfiguration.java`
  (the workaround, scoped to two fields)

## Problem

Several fields carry `x-field-extra-annotation` with `@JsonInclude(NON_NULL)` and prose saying "Omit from
JSON when null (omit-null serialization)". The annotation has no effect: the OpenAPI generator puts it on the
private field but **also** emits `@JsonInclude(value = USE_DEFAULTS)` on the getter, which wins. Every one of
those fields serializes as an explicit `null`.

`handoffStatus` is worse: its extension sits beside a `$ref`, which the generator drops entirely, so the field
carries no inclusion annotation at all.

So the canonical contract misdescribes the wire format for at least three fields of the primary orders API. An
integrator writing a client from `openapi.yaml` would expect those keys to be absent and find them present.

Nothing caught this because no test at any layer asserts on serialized JSON: the mapper tests assert on object
fields and are structurally blind to inclusion. `show-awaiting-hub-age` added
`OrderResponseJsonInclusionTest`, the first such test, which is how it surfaced.

## Decision

Two ways out, and the choice is a product decision, not a refactor:

1. **Fix the payloads** — extend the mix-in (or override the generator's `jackson_annotations.mustache`) so the
   keys are genuinely omitted. This changes the wire shape of three fields across the eight list operations and
   the detail operation, so every consumer is affected.
2. **Fix the prose** — drop the omit-null claims from `openapi.yaml` and `api-v1.md` and accept present-as-null
   as the contract, as `rejectionOrigin` already does deliberately.

Note the two files do not even agree with each other today: `openapi.yaml` makes no omit-null claim for
`counterparty`/`institutionCode` on `OrderDetailsResponse`, while `api-v1.md` words its note for "JSON
responses" generally. Whoever takes this should settle the detail response too.

`show-awaiting-hub-age` deliberately did not widen into this: it fixed only its own two fields and recorded
the drift in `mem:backend/core`. Escape class: test gap (nothing asserted on serialized JSON) — remedied for
the two new fields only.
