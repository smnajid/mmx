# user-identity-and-scoping Specification

## Purpose

Umbrella **MMXUser** identity resolved from the `X-User-Id` header (replacing legacy `X-Trader-Id`), multi-scope `(LegalEntityCode, Role)` bindings, single active session scope with re-scope, and role-based access gating desk vs settings.

## Requirements

### Requirement: Umbrella MMXUser identity with X-User-Id

Every human who logs into MMX SHALL be an **MMXUser** identified on trader/settings requests by the **`X-User-Id`** header (replacing the legacy `X-Trader-Id`). The system SHALL NOT accept `X-Trader-Id` as the identity header on trader/settings endpoints after this change.

#### Scenario: Request authenticated by X-User-Id

- **WHEN** a trader/settings request arrives with header `X-User-Id` identifying a known MMXUser
- **THEN** the system resolves the user and proceeds with authorisation

#### Scenario: Legacy X-Trader-Id rejected

- **WHEN** a trader/settings request arrives with `X-Trader-Id` and no `X-User-Id`
- **THEN** the system rejects the request as unauthenticated

---

### Requirement: MMXUser holds multiple (LegalEntity, role) scopes

An MMXUser SHALL hold zero or more allowed **scopes**, each a `(LegalEntityCode, Role)` pair. One human MAY hold scopes on more than one LegalEntity (e.g. a ClientRepresentative on both `PAR` and `SIN`). V1 roles SHALL be **Trader** and **ClientRepresentative**.

#### Scenario: User with multiple entity scopes

- **WHEN** an MMXUser holds scopes `(PAR, ClientRepresentative)` and `(SIN, ClientRepresentative)`
- **THEN** both scopes are persisted and available for session binding

#### Scenario: User with no scopes cannot act

- **WHEN** an MMXUser with no allowed scopes attempts any trader/settings operation
- **THEN** the system rejects the request as unauthorised

---

### Requirement: Session bound to one active scope, switchable by re-scope

A session SHALL be bound to exactly one **active scope** `(LegalEntityCode, Role)`. It is chosen at login from the user's allowed scopes **on this deployment's Organisation**. The server SHALL NOT accept a free per-request entity choice on trader/settings endpoints. A user with multiple scopes MAY switch the active scope via a re-scope operation. The system SHALL re-validate that the user holds the requested `(LegalEntityCode, Role)` **and that its LegalEntity belongs to this deployment's Organisation**, then rebind the session. Re-scope is not a full re-authentication.

When a session has no active scope, the default SHALL be the first held scope on this Organisation, ordered by LegalEntityCode then role. A scope on another Organisation's LegalEntity SHALL never become the default. If the user holds no scope on this Organisation, scoped operations SHALL be rejected as unauthorised.

#### Scenario: Login binds the chosen scope

- **WHEN** an MMXUser with scopes `(PAR, ClientRepresentative)` and `(SIN, ClientRepresentative)` logs in and selects `PAR`
- **THEN** the session's active scope is `(PAR, ClientRepresentative)`

#### Scenario: Free per-request entity choice rejected

- **WHEN** a trader/settings request attempts to specify a LegalEntity via a request field other than the session
- **THEN** the system rejects the request

#### Scenario: Re-scope to a held scope succeeds

- **WHEN** the active scope is `(PAR, ClientRepresentative)` and the user re-scopes to `(SIN, ClientRepresentative)`, which they hold
- **THEN** the session's active scope becomes `(SIN, ClientRepresentative)`

#### Scenario: Re-scope to an unheld scope rejected

- **WHEN** the user re-scopes to `(LOC, Trader)`, which they do not hold
- **THEN** the system rejects the re-scope and the active scope is unchanged

#### Scenario: Re-scope to another Organisation's scope rejected

- **WHEN** on the CGEG deployment the user, who holds `(LOC, Trader)`, re-scopes to `(LOC, Trader)` (LOC belongs to Organisation LODH)
- **THEN** the system rejects the re-scope with 403 and the active scope is unchanged

#### Scenario: Default scope stays within the Organisation

- **WHEN** a user holding `(CGD, ClientRepresentative)` and `(LOC, Trader)` makes a first scoped request on the CGEG deployment, with no active scope
- **THEN** the active scope defaults to `(CGD, ClientRepresentative)`

---

### Requirement: Role-based access — desk for Traders, settings for ClientRepresentatives

A session whose active role is **Trader** (only meaningful on a TradingHub) MAY access Desk operations. A session whose active role is **ClientRepresentative** (a TradingClient) SHALL access Settings and its **client order view** (`client-order-view`): a read-only list and detail of its own TradingClient's client-side orders. It SHALL NOT access any Desk route, desk queue read or mutating desk operation (assign, unassign, update, execute, cancel, reject). The client order list SHALL be refused to a Trader.

#### Scenario: Trader accesses desk

- **WHEN** a session with active role `Trader` on a TradingHub requests a desk queue
- **THEN** the system serves the desk queue

#### Scenario: ClientRepresentative blocked from desk

- **WHEN** a session with active role `ClientRepresentative` requests a desk route or desk mutation
- **THEN** the system rejects the request

#### Scenario: ClientRepresentative reads its own orders

- **WHEN** a session with active role `ClientRepresentative` on CGD requests the client order list or the detail of one of CGD's orders
- **THEN** the system serves them read-only

#### Scenario: Trader refused the client order list

- **WHEN** a session with active role `Trader` on LOC requests the client order list
- **THEN** the system rejects the request with 403

---

### Requirement: Portfolio Management intake is not session-scoped

Portfolio Management is a system caller scoped per Organisation, not an MMXUser session. The order's `LegalEntityCode` SHALL be supplied as a required field on the intake request, not derived from a session. (Modelled in `money-market-order-lifecycle`.)

#### Scenario: Intake uses body field, not session

- **WHEN** PM submits an order to `POST /api/v1/orders`
- **THEN** the order's LegalEntity is taken from the request's `legalEntityCode` field, not from a trader/settings session

---

### Requirement: Held scopes are readable for the session's Organisation

The system SHALL expose an authenticated operation, `GET /api/v1/session/scopes` (`contracts/002-trader-orders-views`), that returns the calling MMXUser's **held scopes on this deployment's Organisation**, together with the session's **active scope**. These are the `(LegalEntityCode, Role)` pairs whose LegalEntity belongs to the deployment's Organisation. Held scopes on LegalEntities of other Organisations SHALL NOT be listed. The list SHALL be ordered by LegalEntityCode, then role. The operation SHALL NOT change the active scope, except to bind the default scope when the session had none, as any scoped request does.

#### Scenario: CGEG lists only the CGD client scope

- **WHEN** `demo-trader` holds `(LOC, Trader)`, `(PAR, ClientRepresentative)` and `(CGD, ClientRepresentative)`, and requests held scopes on the CGEG deployment (Organisation CGEG, whose LegalEntity is CGD)
- **THEN** the response lists exactly `(CGD, ClientRepresentative)` and the active scope is `(CGD, ClientRepresentative)`

#### Scenario: LODH lists its hub and same-Organisation client scopes

- **WHEN** the same user requests held scopes on the LODH deployment (Organisation LODH, whose LegalEntities are LOC and PAR)
- **THEN** the response lists `(LOC, Trader)` and `(PAR, ClientRepresentative)` and does not list `(CGD, ClientRepresentative)`

#### Scenario: Unknown user cannot list scopes

- **WHEN** an `X-User-Id` that is not a known MMXUser requests held scopes
- **THEN** the system rejects the request as unauthorised
