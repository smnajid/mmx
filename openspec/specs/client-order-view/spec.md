# client-order-view Specification

## Purpose

Read-only view for a **ClientRepresentative** of its active TradingClient's own client-side orders (list and detail), so a routed order can be followed from `ROUTED` to `EXECUTED` or `REJECTED`; exposed by `GET /api/v1/orders/client` (`contracts/002-trader-orders-views`) and the `/client/orders` UI.

## Requirements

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

### Requirement: ClientRepresentative reads its own order detail read-only

The order detail operation (`GET /api/v1/orders/{orderId}`) SHALL serve a ClientRepresentative the detail of an order of its **active** TradingClient. It SHALL answer not found for any other LegalEntity's order, as for every scope. No trader action (assign, unassign, update, execute, cancel, reject) SHALL be permitted to a ClientRepresentative.

#### Scenario: ClientRepresentative opens its routed order

- **WHEN** a ClientRepresentative on CGD requests the detail of CGD's routed order
- **THEN** the detail is returned, including status, institution, amount, value date and, once executed, the executed rate

#### Scenario: ClientRepresentative cannot execute

- **WHEN** a ClientRepresentative on CGD posts `/api/v1/orders/{orderId}/execute` for CGD's order
- **THEN** the system rejects the request and the order is unchanged

---

### Requirement: Client order view in the UI

The application SHALL provide a **client order view** at `/client/orders`, reachable only when the active role is **ClientRepresentative**:

- **ON-CALL** and **Term** tabs (ON-CALL first, matching the desk's default);
- a status filter whose options are All, Received, Routed, Executed, Rejected and Cancelled;
- rows showing reference, operation, currency, amount, value date, tenor or notice period, institution, status, and executed rate or rejection reason with its rejection origin;
- pagination.

Selecting a row SHALL open the order detail **read-only**: no assign, execute, cancel or reject controls. A **Refresh** control SHALL re-read the list, so a routed order's convergence can be followed without a full page reload.

For a `REJECTED` order, the list row and the order detail SHALL show the ClientRepresentative the order's `rejectionOrigin` (governed by `money-market-order-lifecycle`) alongside its rejection reason, worded as:

- `TRADER`: "Refused by hub trader";
- `ROUTING_FAILURE`: "Routing failed";
- `null` (rejected before origin tracking): "Origin not recorded".

An order that is not `REJECTED` SHALL show no rejection origin. The order detail SHALL NOT show the rejection origin to a **Trader**.

#### Scenario: CGEG client rep sees the widget order

- **WHEN** a ClientRepresentative on CGD opens `/client/orders`, selects Term, after a PM widget order for CGD returned 201
- **THEN** the order is listed with status `ROUTED`

#### Scenario: Detail opened from the client view is read-only

- **WHEN** the ClientRepresentative opens that order's detail from the client view
- **THEN** the detail shows the order and offers no trader action

#### Scenario: Trader cannot open the client view

- **WHEN** a Trader navigates to `/client/orders`
- **THEN** the application blocks the route and returns the Trader to the desk

#### Scenario: Hub trader refusal is identified

- **WHEN** a ClientRepresentative views, in the list or in the detail, a client-side order with status `REJECTED` and `rejectionOrigin = TRADER`
- **THEN** it shows "Refused by hub trader" and the rejection reason

#### Scenario: Routing failure is identified

- **WHEN** a ClientRepresentative views, in the list or in the detail, a client-side order with status `REJECTED` and `rejectionOrigin = ROUTING_FAILURE`
- **THEN** it shows "Routing failed" and the rejection reason

#### Scenario: Historical reject does not guess an origin

- **WHEN** a ClientRepresentative views, in the list or in the detail, a client-side order with status `REJECTED` and `rejectionOrigin = null`
- **THEN** it shows "Origin not recorded" and the rejection reason

#### Scenario: Order that is not rejected shows no origin

- **WHEN** a ClientRepresentative views, in the list or in the detail, a `ROUTED` order
- **THEN** no rejection origin is shown

#### Scenario: Trader detail is unchanged

- **WHEN** a Trader opens the detail of a `REJECTED` order
- **THEN** the detail shows the rejection reason and no rejection origin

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
