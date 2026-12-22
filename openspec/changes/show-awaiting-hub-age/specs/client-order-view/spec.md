## ADDED Requirements

### Requirement: Awaiting-hub wait on a client-side order

The system SHALL make visible how long a **client-side order** has been awaiting its **TradingHub**, and SHALL mark that wait overdue once it passes a configured threshold, so that a stuck order is distinguishable from a fresh one.

A client-side order is **awaiting the hub** when it is a routed client-side record (it carries a routing id and no originating LegalEntity code) and its status is:

- `RECEIVED` — **Leg A** has not been confirmed by the hub; or
- `ROUTED` — **Leg B** has not yet delivered a terminal outcome.

For such an order, `GET /api/v1/orders/client` and `GET /api/v1/orders/{orderId}` SHALL carry:

- `awaitingHubSince` — the instant the wait began, which SHALL be the client-side order's creation time;
- `hubResponseOverdueAfter` — the ISO-8601 duration after which this wait is overdue, for that order's status.

Both fields SHALL be set together, and both SHALL be absent for any order that is not awaiting the hub — including every **hub-side order**, every native desk order, and any client-side order that has reached `EXECUTED`, `ACCOUNTED`, `REJECTED` or `CANCELLED`. Desk queue payloads SHALL therefore be unchanged.

The threshold SHALL be a deployment setting with a distinct value per awaiting status (`RECEIVED` awaits a synchronous call; `ROUTED` awaits a hub trader), and SHALL NOT be chosen by the client.

Marking a wait overdue SHALL NOT change the order: no status transition, no rejection, no cancellation, no retry, and no emitted event follow from it. **Silence remains never terminal** — an overdue wait is a presentation of silence, never a resolution of it.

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

---

### Requirement: Awaiting-hub wait in the client order view

The **client order view** at `/client/orders` SHALL show, for each row awaiting the hub, the elapsed wait as a human-readable duration, and SHALL mark the row overdue once that elapsed wait exceeds the row's `hubResponseOverdueAfter`. The order detail SHALL show the same wait to a **ClientRepresentative**, under the order's status.

- The displayed duration SHALL advance while the view is open, without the ClientRepresentative refreshing.
- Overdue SHALL be conveyed by a text marker and not by colour alone.
- A row that is not awaiting the hub SHALL show no wait.
- The order detail SHALL NOT show the wait to a **Trader**.

#### Scenario: A stuck order reads as overdue

- **WHEN** a ClientRepresentative opens `/client/orders` and a `ROUTED` order's elapsed wait exceeds its threshold
- **THEN** the row shows that elapsed duration and is marked overdue

#### Scenario: A fresh order reads as waiting, not overdue

- **WHEN** a client-side order was routed moments ago
- **THEN** the row shows a short elapsed duration and carries no overdue marker

#### Scenario: Settled orders show no wait

- **WHEN** the list contains `EXECUTED` and `REJECTED` client-side orders
- **THEN** their rows show no wait and no overdue marker

## MODIFIED Requirements

### Requirement: ClientRepresentative lists its TradingClient's client-side orders

The system SHALL expose `GET /api/v1/orders/client` (`contracts/002-trader-orders-views`) for a session whose active role is **ClientRepresentative**. It SHALL return a page (`OrderSummaryPage`) of the client-side orders whose LegalEntity is the **active** TradingClient, for one required `orderType` (`TERM` or `ON_CALL`), ordered by creation time, newest first.

- An optional, repeatable `status` filter SHALL restrict the page to those statuses. Without it, every status SHALL be listed: `RECEIVED`, `ROUTED`, `EXECUTED`, `ACCOUNTED`, `REJECTED` and `CANCELLED`.
- Paging SHALL follow the contract's `page` / `size` parameters, with a maximum `size` of 100.
- Each entry SHALL carry the existing `OrderSummary` fields, including `status`, `institutionCode` (the onboarded institution), `executedRate` and `rejectionReason` when set.
- An entry **awaiting the hub** SHALL additionally carry `awaitingHubSince` and `hubResponseOverdueAfter`, which SHALL be absent otherwise.
- The operation SHALL be read-only and SHALL NOT expose another LegalEntity's orders. A session whose active role is **Trader** SHALL be refused with 403.

#### Scenario: Routed order is listed for CGD

- **WHEN** the PM widget placed a Term order for CGD on the CGEG deployment, its client-side order is `ROUTED`, and a ClientRepresentative on CGD lists Term client orders
- **THEN** the page contains that order with status `ROUTED` and its onboarded institution code

#### Scenario: Leg-B convergence is visible

- **WHEN** LODH executes the hub-side order and the leg-B outcome moves the CGD client-side order to `EXECUTED`
- **THEN** the next client order list shows that order with status `EXECUTED` and its executed rate

#### Scenario: Status filter narrows the list

- **WHEN** CGD has one `ROUTED` and one `REJECTED` Term order, and the ClientRepresentative lists Term client orders with `status=REJECTED`
- **THEN** only the `REJECTED` order is returned, with its rejection reason

#### Scenario: Another client's orders are not visible

- **WHEN** a ClientRepresentative on `PAR` lists Term client orders on a deployment that also stores orders of another TradingClient
- **THEN** only `PAR`'s orders are returned

#### Scenario: Trader cannot use the client list

- **WHEN** a session with active role `Trader` requests `GET /api/v1/orders/client?orderType=TERM`
- **THEN** the system answers 403

#### Scenario: A routed entry carries its wait

- **WHEN** a ClientRepresentative on CGD lists Term client orders containing a `ROUTED` order
- **THEN** that entry carries `awaitingHubSince` and `hubResponseOverdueAfter`, while the `EXECUTED` entries carry neither
