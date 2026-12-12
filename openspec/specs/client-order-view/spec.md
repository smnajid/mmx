# client-order-view Specification

## Purpose

Read-only view for a **ClientRepresentative** of its active TradingClient's own client-side orders (list and detail), so a routed order can be followed from `ROUTED` to `EXECUTED` or `REJECTED`; exposed by `GET /api/v1/orders/client` (`contracts/002-trader-orders-views`) and the `/client/orders` UI.

## Requirements

### Requirement: ClientRepresentative lists its TradingClient's client-side orders

The system SHALL expose `GET /api/v1/orders/client` (`contracts/002-trader-orders-views`) for a session whose active role is **ClientRepresentative**. It SHALL return a page (`OrderSummaryPage`) of the client-side orders whose LegalEntity is the **active** TradingClient, for one required `orderType` (`TERM` or `ON_CALL`), ordered by creation time, newest first.

- An optional, repeatable `status` filter SHALL restrict the page to those statuses. Without it, every status SHALL be listed: `RECEIVED`, `ROUTED`, `EXECUTED`, `ACCOUNTED`, `REJECTED` and `CANCELLED`.
- Paging SHALL follow the contract's `page` / `size` parameters, with a maximum `size` of 100.
- Each entry SHALL carry the existing `OrderSummary` fields, including `status`, `institutionCode` (the onboarded institution), `executedRate` and `rejectionReason` when set.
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

---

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
- rows showing reference, operation, currency, amount, value date, tenor or notice period, institution, status, and executed rate or rejection reason;
- pagination.

Selecting a row SHALL open the order detail **read-only**: no assign, execute, cancel or reject controls. A **Refresh** control SHALL re-read the list, so a routed order's convergence can be followed without a full page reload.

#### Scenario: CGEG client rep sees the widget order

- **WHEN** a ClientRepresentative on CGD opens `/client/orders`, selects Term, after a PM widget order for CGD returned 201
- **THEN** the order is listed with status `ROUTED`

#### Scenario: Detail opened from the client view is read-only

- **WHEN** the ClientRepresentative opens that order's detail from the client view
- **THEN** the detail shows the order and offers no trader action

#### Scenario: Trader cannot open the client view

- **WHEN** a Trader navigates to `/client/orders`
- **THEN** the application blocks the route and returns the Trader to the desk
