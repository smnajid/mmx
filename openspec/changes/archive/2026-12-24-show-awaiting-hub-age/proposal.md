# Proposal: show-awaiting-hub-age

## Why

A client-side order waiting on its TradingHub is indistinguishable from a fresh one. The client order view shows `RECEIVED` and `ROUTED` with no sense of how long that state has lasted, so a ClientRepresentative cannot tell a route placed thirty seconds ago from one stuck for six hours.

This is the direct cost of **silence is never terminal**. That invariant is right — a transport failure must never reject a routed order — but it means a failed Leg A leaves the client-side order in `RECEIVED` for ever, and nothing on the screen says so. The ops signal lives in the gateway's circuit breaker, where no client rep looks. The one person who would chase the hub desk is the one person who cannot see that there is anything to chase.

Nothing new has to be recorded to fix this. A client-side order already carries `createdAt`, and `RemoteRoutedOrderIntake` assigns the routing id **before** Leg A is sent, so `isRoutedClientSide()` is already true for an order still silent in `RECEIVED`.

## What Changes

- **Contract 002** (`OrderSummaryResponse`, `OrderDetailsResponse`): two nullable fields, omitted unless the order is awaiting the hub.
  - `awaitingHubSince` — when the wait began; `createdAt` of the client-side order.
  - `hubResponseOverdueAfter` — the threshold that applies to this order's status, as an ISO-8601 duration.
- **Awaiting the hub** means `isRoutedClientSide()` and status `RECEIVED` (Leg A unconfirmed) or `ROUTED` (Leg B pending). A hub-side order is never awaiting; desk queue payloads are unchanged.
- **Two thresholds**, as deployment properties: Leg A is a REST call, Leg B waits for a human trader.
  - `mmx.routing.awaiting-hub.received-overdue-after` (default `PT5M`)
  - `mmx.routing.awaiting-hub.routed-overdue-after` (default `PT4H`)
- **Client order view** (`/client/orders`): an "Awaiting hub" column showing a live elapsed duration ("2h 14m"), marked overdue once it passes the threshold. **Order detail**, ClientRepresentative only: the same, as a detail entry.
- The UI derives overdue from the two fields and ticks; the threshold itself is only ever decided server-side.

### Stated refinement

The agreed shape was `awaitingHubSince` plus a server-computed boolean `hubResponseOverdue`. A boolean is evaluated when the response is built and then goes stale while the page sits open — incoherent with a duration that ticks. Sending the threshold instead keeps one server-side source of truth for the rule and lets the UI stay correct without polling. Same rule, same ownership, no stale flag.

### Non-goals

- **No behaviour change.** Overdue is presentational. No status transition, no auto-reject, no alert, no email, no retry trigger. Silence stays non-terminal.
- **No new column and no Flyway migration.** `createdAt` is the clock.
- **No hub-side surface.** The hub is not waiting; its queues are untouched.
- **No per-LegalEntity thresholds.** Deployment properties, not reference data.
- **No sorting or filtering by age** — that needs new query parameters and is a separate change.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `client-order-view`: the list and detail requirements now cover the awaiting-hub wait and its overdue threshold.

## Impact

- **Contract:** `contracts/002-trader-orders-views/openapi.yaml` + `api-v1.md` mirror.
- **Backend:** `mmx-domain` (`MoneyMarketOrder.awaitingHubSince()`), `mmx-application` (`HubResponsePolicyQuery` in `port/in`, its service), `mmx-adapter-in-rest` (`OrderRestMapper`), `mmx-bootstrap` (properties + wiring).
- **Frontend:** `features/client-orders/`, `features/order-details/`, one duration-formatting helper, their specs.
- **Data:** none. No migration.

## Stack and delivery

Spring Boot 4 / Java 25 backend, Angular 21 SPA, contract-first: `openapi.yaml` and `api-v1.md` move first, then codegen, then controller, then application, then domain. Strict TDD (JUnit 5 and Vitest), red-first at every layer.
