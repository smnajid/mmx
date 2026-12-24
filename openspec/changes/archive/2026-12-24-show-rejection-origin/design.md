# Design: show-rejection-origin

## Context

See proposal.md (*Why*). `money-market-order-lifecycle` and `order-routing` govern which origin each reject records; this change only displays it. Both screens already receive `rejectionOrigin` from contract 002 (`openapi.yaml`, `OrderSummaryResponse` and `OrderDetailsResponse`), through the generated types behind `OrderSummary` and `OrderDetails`.

A refusal by the hub **system** at leg A (grant, currency or tenor violation) is a `ROUTING_FAILURE`, not a trader refusal. "Refused by hub trader" is therefore only ever a desk decision.

## Goals / Non-Goals

**Goals:** a ClientRepresentative can tell the two origins apart in the list and in the detail, without parsing the reason text.

**Non-Goals:** see proposal.md.

## Decisions

### D1: One label helper, keyed by the generated enum

`core/models/rejection-origin.ts` exports `rejectionOriginLabel(origin)`. It maps through a `Record` over the generated `RejectionOrigin` type, so a new contract value fails the typecheck. Null or undefined returns "Origin not recorded".

Rejected: deriving the origin from the "Routing failure: " reason prefix. Several routing-failure reasons do not carry it.

### D2: The list reuses the "Rejection reason" column

The table already has eleven columns and scrolls sideways. The origin goes on its own line above the reason, on `REJECTED` rows only. Rejected: a twelfth column, and changing the shared status badge, which the trader desk also uses.

### D3: The detail shows the origin to a ClientRepresentative only

`/orders/:id` is shared with the desk. For a Trader, "Refused by hub trader" would describe their own desk. The entry is gated by the existing `isClientRepresentative()`.

### D4: An unknown origin is stated, not hidden

Historical rejects carry `null` and are never back-filled. Showing "Origin not recorded" keeps the ClientRepresentative from guessing.

### D5: Tests

| Behaviour | Test |
|---|---|
| Both origins and the unknown origin in the list; nothing on other rows | `client-order-list.component.spec.ts` |
| Origin in the detail for a ClientRepresentative; absent for a Trader | `order-details.component.spec.ts` |

## Related architecture candidates

None touches these components.

## Risks / Trade-offs

- "Routing failed" may sit next to a reason that starts "Routing failure: ". Accepted: stored reasons are audit data.
