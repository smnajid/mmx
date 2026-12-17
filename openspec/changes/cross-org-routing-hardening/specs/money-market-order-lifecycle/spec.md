## ADDED Requirements

### Requirement: Rejection origin is classified, persisted and readable

Every order that transitions to `REJECTED` SHALL carry a `RejectionOrigin` of `TRADER` or `ROUTING_FAILURE`, persisted alongside the existing free-text `rejectionReason`.

`ROUTING_FAILURE` SHALL denote a failure of the route itself: no hub-side order lifecycle exists, or the route never completed. It SHALL be set at every routing-failure reject (which origin each routing site records is governed by `order-routing`):

- a client-side check at intake:
  - the institution is not onboarded or is closed to new business;
  - the tenor or notice period is outside the client enablement;
  - the counterparty account is missing;
- a delegated-grant violation;
- an unresolved global account (local) or `ExternalIdentityGateway` account (remote);
- a hub-side check during local routing: the hub institution is missing, closed to new business, or lacks its counterparty account;
- a leg-A HTTP reject from the hub's `AcceptRoutedHubOrderUseCase` that closes a remote client-side order.

`TRADER` SHALL denote a desk decision rejecting an existing order. It SHALL be set at a trader `reject(...)` and at a propagated hub-trader reject, whether synchronous for a local pair or via a leg-B `REJECTED` event for a remote pair.

The system SHALL NOT introduce any additional `RejectionOrigin` value; an unclassified reject is a defect, not a category. A Flyway migration SHALL add a nullable `rejection_origin` column. Pre-existing rejected rows SHALL remain `null` (read as "pre-origin-tracking") and SHALL NOT be back-filled to a default value. Every newly-rejected order SHALL persist a non-null `RejectionOrigin`, and the origin SHALL survive a reload of the order.

The origin SHALL be readable as a nullable `rejectionOrigin` (`TRADER` | `ROUTING_FAILURE`) on the order summary and on the order detail (`contracts/002-trader-orders-views`: `OrderSummaryResponse`, `OrderDetailsResponse`), alongside `rejectionReason`. Like `rejectionReason`, the field SHALL always be present and SHALL be `null` for an order that is not rejected and for a historical reject.

#### Scenario: Routing failure at local intake records ROUTING_FAILURE

- **WHEN** Portfolio Management submits an order for a local TradingClient that fails routing at intake (institution not onboarded, tenor not in the client enablement, delegated-grant violation, or no global account)
- **THEN** the client-side order transitions to `REJECTED` with `rejectionOrigin = ROUTING_FAILURE` and a persisted reason

#### Scenario: Remote account unresolved records ROUTING_FAILURE

- **WHEN** the `ExternalIdentityGateway` cannot resolve an account for a remote routed order and the client deployment rejects client-side
- **THEN** the client-side order transitions to `REJECTED` with `rejectionOrigin = ROUTING_FAILURE` and no hub-side order is created

#### Scenario: Remote accept routing failure records ROUTING_FAILURE

- **WHEN** the hub's `AcceptRoutedHubOrderUseCase` rejects a leg-A request for a grant/currency/tenor violation and the client deployment closes the order from the HTTP reject
- **THEN** the client-side order transitions to `REJECTED` with `rejectionOrigin = ROUTING_FAILURE`

#### Scenario: Trader reject records TRADER

- **WHEN** a trader rejects an order from `RECEIVED` or `ASSIGNED` with a reason
- **THEN** the order transitions to `REJECTED` with `rejectionOrigin = TRADER`

#### Scenario: Propagated hub-trader reject records TRADER

- **WHEN** a hub-trader reject propagates to the client-side order (synchronously for a local pair, or via a leg-B `REJECTED` event for a remote pair)
- **THEN** the client-side order transitions to `REJECTED` with `rejectionOrigin = TRADER`

#### Scenario: Rejection origin survives a reload

- **WHEN** a rejected order is saved and read back
- **THEN** its `rejectionOrigin` equals the origin recorded at the reject

#### Scenario: Rejection origin is readable on order summary and detail

- **WHEN** a client-side order rejected for a routing failure is read through the order list and through the order detail
- **THEN** both responses carry `rejectionOrigin = ROUTING_FAILURE` alongside its `rejectionReason`

#### Scenario: Historical rejects remain unclassified

- **WHEN** a row rejected before this change is inspected or read through the order summary or detail
- **THEN** its `rejection_origin` is `null` (not a silent default), the responses carry `rejectionOrigin: null`, and it remains queryable by `rejectionReason`
