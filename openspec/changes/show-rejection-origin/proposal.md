# Proposal: show-rejection-origin

## Why

A ClientRepresentative who sees a `REJECTED` client-side order cannot tell whether the hub desk refused it or the route failed. The two call for different follow-up: talk to the TradingHub's desk, or fix the setup (grant, client enablement, account).

The system already knows the answer. `rejectionOrigin` (`TRADER` | `ROUTING_FAILURE`) is recorded at every reject, persisted, and returned on the order summary and detail (`contracts/002-trader-orders-views`). The client order view and the order detail show only the free-text `rejectionReason`.

## What Changes

- **Client order view** (`/client/orders`): a rejected row shows its origin above the rejection reason, in the existing "Rejection reason" column.
- **Order detail** (`/orders/:id`), ClientRepresentative only: a "Rejection origin" entry above "Rejection reason".
- **Wording:** `TRADER` → "Refused by hub trader"; `ROUTING_FAILURE` → "Routing failed"; `null` on a rejected order (rejected before origin tracking) → "Origin not recorded".

No contract, backend or Flyway change. Angular 21 only, on the types generated from contract 002. Strict TDD (Vitest).

### Non-goals

- Filtering the client order view by origin (needs a contract change).
- Showing the origin to a Trader: the desk's own detail is unchanged.
- Rewording stored rejection reasons. Some already start with "Routing failure: ", so the detail can read "Routing failed" followed by "Routing failure: …".

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `client-order-view`: the UI requirement now covers the rejection origin, in the list and in the detail.

## Impact

- **Frontend:** `features/client-orders/client-order-list.component.ts`, `features/order-details/order-details.component.ts`, their specs, and one new label helper in `core/models/`.
- **Contract, backend, data:** none.
