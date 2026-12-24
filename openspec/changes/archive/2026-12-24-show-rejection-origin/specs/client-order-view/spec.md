## MODIFIED Requirements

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
