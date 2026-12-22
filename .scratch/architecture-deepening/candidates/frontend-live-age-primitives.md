Status: needs-triage
Kind: tidiness
Found: 2026-12-22 in show-awaiting-hub-age (P3b frontend deletion pass)

# No shared ticking-clock or text-badge primitive in the SPA

## Modules / files

- `frontend/src/app/features/client-orders/client-order-list.component.ts`
- `frontend/src/app/features/order-details/order-details.component.ts`
- `frontend/src/app/core/models/awaiting-hub.ts`

## Problem

Both components that show the awaiting-hub wait implement the same mechanics independently: a `now` signal, a
30s `setInterval`, cleanup on destroy, a reset when a response arrives, and a near-identical `.overdue` badge
style (the two differ only in margin). The deletion pass collapsed the duplicated constant and predicate into
`core/models/awaiting-hub.ts`, but stopped at the ticker and the CSS, because sharing those means introducing
new structure rather than removing some.

Any future view that shows a live age or a status badge will copy the same two things again.

## Decision

A small `shared/` ticking-clock (a signal that emits on an interval, cleaned up on destroy) and a badge
component or CSS class would absorb both. Worth doing when a third view needs a live age — not before.
