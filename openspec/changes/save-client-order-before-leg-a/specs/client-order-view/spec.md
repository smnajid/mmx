# Spec Delta

## MODIFIED Requirements

### Requirement: Awaiting-hub wait on a client-side order

The system SHALL make visible how long a **client-side order** has been awaiting its **TradingHub**, and SHALL mark that wait overdue once it passes a configured threshold, so that a stuck order is distinguishable from a fresh one.

A client-side order is **awaiting the hub** when it is a routed client-side record (it carries a routing id and no originating LegalEntity code) and its status is:

- `RECEIVED` — **Leg A** has not been confirmed by the hub: the first request is still running, or it went unanswered and is being resent; or
- `ROUTED` — **Leg B** has not yet delivered a terminal outcome.

For such an order, `GET /api/v1/orders/client` and `GET /api/v1/orders/{orderId}` SHALL carry:

- `awaitingHubSince` — the instant the wait began, which SHALL be the client-side order's creation time;
- `hubResponseOverdueAfter` — the ISO-8601 duration after which this wait is overdue, for that order's status.

Both fields SHALL be set together, and both SHALL be absent for any order that is not awaiting the hub — including every **hub-side order**, every native desk order, and any client-side order that has reached `EXECUTED`, `ACCOUNTED`, `REJECTED` or `CANCELLED`. Desk queue payloads SHALL therefore be unchanged.

The threshold SHALL be a deployment setting with a distinct value per awaiting status (`RECEIVED` awaits the hub's answer to Leg A; `ROUTED` awaits a hub trader), and SHALL NOT be chosen by the client.

Marking a wait overdue SHALL NOT change the order: no status transition, no rejection, no cancellation, no retry, and no emitted event follow from it. Resending Leg A (governed by `order-routing`) runs independently of this threshold: it neither starts nor stops when a wait becomes overdue. **Silence remains never terminal** — an overdue wait is a presentation of silence, never a resolution of it.

#### Scenario: A routed order exposes its wait

- **WHEN** a ClientRepresentative lists client orders and one is `ROUTED`
- **THEN** that entry carries `awaitingHubSince` equal to the order's creation time, and `hubResponseOverdueAfter` holding the `ROUTED` threshold

#### Scenario: A silent leg A is still visibly waiting

- **WHEN** Leg A failed with a transport error, so the client-side order carries its routing id but remains `RECEIVED`
- **THEN** the entry carries `awaitingHubSince` and the `RECEIVED` threshold, and the order's status is still `RECEIVED`

#### Scenario: The wait ends with the outcome

- **WHEN** Leg B moves that client-side order to `EXECUTED`
- **THEN** neither `awaitingHubSince` nor `hubResponseOverdueAfter` is present on it

#### Scenario: A hub-side order is never awaiting

- **WHEN** a Trader reads the hub desk's Received queue, whose orders include a hub-side record of a routed order
- **THEN** no entry carries `awaitingHubSince` or `hubResponseOverdueAfter`

#### Scenario: Overdue changes nothing

- **WHEN** a client-side order has been `ROUTED` for longer than the `ROUTED` threshold
- **THEN** its status is still `ROUTED`, no rejection or cancellation has occurred, and the only difference is that the wait is presented as overdue

#### Scenario: An order is visible while its first Leg A request runs

- **WHEN** a ClientRepresentative lists client orders while the TradingHub has not yet answered the first Leg A request of a new order
- **THEN** the order is listed as `RECEIVED` with `awaitingHubSince` equal to its creation time, and the wait is not overdue

#### Scenario: A resend does not restart the wait

- **WHEN** Leg A has been resent several times and the TradingHub then accepts it
- **THEN** the entry is `ROUTED` and `awaitingHubSince` is still the client-side order's creation time

---
