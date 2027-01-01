# order-routing Specification

## Purpose

Client→hub order routing for TradingClient LegalEntities: two linked order records correlated by a routing id, synchronous routing at intake, `GlobalAccountDirectory` resolution, field mapping to hub-side desk intake, synchronous outcome propagation, a single routed `OrderExecutedV1` from the hub-side order, and per-side accounting callbacks.

## Requirements

### Requirement: A routed order is two linked records correlated by a routing id

When a TradingClient's order is routed to its TradingHub, the system SHALL create **two linked order records**: a **client-side order** owned by the TradingClient's `LegalEntityCode` (keyed by the client PM's `portfolioNumber` and `externalOrderReference`) and a **hub-side order** owned by the TradingHub's `LegalEntityCode` (keyed by the client's **global account** at the hub as `portfolioNumber` and the hub-native institution). The two records SHALL be correlated by a **routing id** generated **deterministically from the client-side order id**, persisted on both records. The hub-side order SHALL be idempotent on the routing id: a repeated routing attempt for the same client-side order SHALL resolve to the same hub-side order and SHALL NOT create a duplicate. The system SHALL NOT model a routed order as a single shared record.

#### Scenario: Routing creates two linked records

- **WHEN** a TradingClient `PAR` order is routed to its TradingHub `LOC`
- **THEN** a client-side order owned by `PAR` and a hub-side order owned by `LOC` are persisted, both carrying the same `routingId` derived from the client-side order id

#### Scenario: Repeated routing does not duplicate the hub-side order

- **WHEN** routing is attempted twice for the same client-side order
- **THEN** the second attempt resolves to the existing hub-side order and no second hub-side order is created

#### Scenario: A routed order is never a single shared record

- **WHEN** the persisted state of a routed trade is inspected
- **THEN** two distinct order rows exist, each scoped to its own `LegalEntityCode`; no single row carries both entities' portfolio or counterparty data

---

### Requirement: Intake at a TradingClient routes synchronously to its TradingHub

When Portfolio Management intake targets a LegalEntity whose role is TradingClient **whose connected TradingHub is in the same Organisation and deployment (local routing)**, the system SHALL route the order **synchronously inside the intake transaction**. All of the following SHALL happen before intake returns:

1. create the client-side order in `RECEIVED`;
2. resolve the connected TradingHub;
3. resolve the global account via the `GlobalAccountDirectory`;
4. snapshot the client's counterparty account for the order's OrderType;
5. create the linked hub-side order in `RECEIVED` (hub scope);
6. link the two records by the routing id;
7. transition the client-side order `RECEIVED → ROUTED`.

At a TradingHub, intake SHALL behave as native desk intake (`RECEIVED`, no routing). Any of the following SHALL abort routing and transition the client-side order to `REJECTED`, with no hub-side order created:

- a delegated-grant or enabled-set violation (for Subscription/Increase);
- an institution that is not onboarded, is closed to new business, or whose tenor/notice period is outside the client's **effective enablement** (for Subscription/Increase);
- a missing counterparty account for the order's OrderType, at either the client's onboarded institution or the hub's native institution;
- an unresolved global account.

When the connected TradingHub is in a **different Organisation and deployment (remote routing)**, the system SHALL follow the cross-org routing requirements below.

#### Scenario: TradingClient intake routes and returns Routed

- **WHEN** Portfolio Management submits a valid order for TradingClient `PAR` connected to hub `LOC` in the same deployment
- **THEN** intake returns success, the client-side order is `ROUTED`, and a linked hub-side order in `RECEIVED` exists on the `LOC` desk in the same transaction

#### Scenario: TradingHub intake is not routed

- **WHEN** Portfolio Management submits a valid order for TradingHub `LOC`
- **THEN** a single native order is persisted in `RECEIVED` owned by `LOC` and no routing link is created

#### Scenario: Unresolved global account rejects at intake

- **WHEN** Portfolio Management submits an order for TradingClient `PAR` and no global account exists for `(PAR, LOC, currency)`
- **THEN** intake rejects, the client-side order is `REJECTED`, and no hub-side order is created

#### Scenario: Grant violation rejects at intake

- **WHEN** Portfolio Management submits a Subscription for TradingClient `PAR` whose institution/tenor is not enabled by the delegated grant from `LOC`
- **THEN** intake rejects, the client-side order is `REJECTED`, and no hub-side order is created

#### Scenario: Missing hub counterparty account rejects at intake

- **WHEN** Portfolio Management submits a Term order for `PAR` on `BNP via LOC` and `LOC`'s native `BNP` has no Term counterparty account
- **THEN** intake rejects, the client-side order is `REJECTED` with a routing-failure reason, and no hub-side order is created

---

### Requirement: GlobalAccountDirectory resolves the client's global account

The system SHALL provide a `GlobalAccountDirectory` **out-port** that resolves the global account reference for a tuple `(client LegalEntityCode, hub LegalEntityCode, currency)`. In V1 the port SHALL be backed by MMX-managed reference data keyed by that tuple. The resolved account SHALL be used as the hub-side order's `portfolioNumber`. If no account is resolvable for the tuple, the port SHALL signal a routing failure.

#### Scenario: Global account resolved per client, hub, and currency

- **WHEN** routing resolves the global account for `(PAR, LOC, EUR)`
- **THEN** the hub-side order's `portfolioNumber` is the resolved account reference for that tuple

#### Scenario: Missing account signals routing failure

- **WHEN** the `GlobalAccountDirectory` is queried for a tuple with no configured account
- **THEN** it signals a routing failure and no hub-side order is created

---

### Requirement: Global account reference data is managed by the TradingHub

A TradingHub SHALL manage the global-account reference data that backs the `GlobalAccountDirectory` for its connected TradingClients: one account reference per `(client LegalEntityCode, hub LegalEntityCode, currency)`. Adding, changing, or removing an entry SHALL NOT retroactively rewrite already-routed or executed orders — historical orders keep the account in effect when they were routed.

#### Scenario: Hub configures a global account for a client and currency

- **WHEN** TradingHub `LOC` configures global account `PAR-EUR-001` for `(PAR, LOC, EUR)`
- **THEN** subsequent routing for `(PAR, LOC, EUR)` resolves to `PAR-EUR-001`

#### Scenario: Reference-data change does not rewrite history

- **WHEN** the global account for `(PAR, LOC, EUR)` is changed from `PAR-EUR-001` to `PAR-EUR-002`
- **THEN** orders already routed or executed with `PAR-EUR-001` are unchanged; only subsequently routed orders use `PAR-EUR-002`

---

### Requirement: Routing field mapping from client-side to hub-side order

When creating the hub-side order, the system SHALL map the client-side order's fields as follows:

| Client-side field | Hub-side field |
|---|---|
| `portfolioNumber` | the resolved global account |
| counterparty (institution) | the TradingHub's **native** institution linked to the client's onboarded institution |
| `currency`, `amount`, `valueDate`, `orderType`, `orderOperation`, `tenor` or `noticePeriod`, `minimumRate` | preserved unchanged |

The following client-side values SHALL be stored read-only on the hub-side order as a trace:

- `externalOrderReference`, as `originatingExternalOrderReference`;
- `LegalEntityCode`, as `originatingLegalEntityCode`;
- the client's counterparty account for the order's OrderType, taken at routing, as `clientCounterpartyAccount`.

These values SHALL NOT serve as the hub-side order's intake idempotency key; the routing id is the hub-side idempotency key. A later change to the client's counterparty account SHALL NOT alter `clientCounterpartyAccount` on an existing hub-side order.

#### Scenario: Counterparty maps to the hub's native institution

- **WHEN** a client-side order for `PAR` names the onboarded institution "BNP via LOC"
- **THEN** the hub-side order's counterparty is `LOC`'s native institution `BNP`

#### Scenario: PortfolioNumber maps to the global account

- **WHEN** a client-side order carries `portfolioNumber` `PAR-PM-77`
- **THEN** the hub-side order carries the resolved global account (e.g. `PAR-EUR-001`) as its `portfolioNumber`, not `PAR-PM-77`

#### Scenario: Originating reference is a trace, not the hub idempotency key

- **WHEN** the hub-side order is inspected
- **THEN** it carries `originatingExternalOrderReference` and `originatingLegalEntityCode` from the client-side order, and its intake idempotency key is the `routingId`

#### Scenario: Client counterparty account is snapshotted at routing

- **WHEN** a `PAR` OnCall order on `BNP via LOC` is routed while `PAR`'s OnCall counterparty account for it is `PAR-BNP-OC`, and the account is later changed to `PAR-BNP-OC2`
- **THEN** the hub-side order keeps `clientCounterpartyAccount` `PAR-BNP-OC`

---

### Requirement: Routing outcome propagation to the client-side order

When the hub trader executes the hub-side order, the system SHALL **synchronously, in the same transaction** transition the linked client-side order `ROUTED → EXECUTED`, copying `executedRate`, `executionTime`, and `dealingReference` from the hub-side order. The client-side order's counterparty SHALL render as the client's delegated-institution display name (e.g. "BNP via LOC"). The hub-side `ASSIGNED` transition SHALL NOT propagate to the client-side order. A hub-side `REJECTED` or `CANCELLED` SHALL propagate to the client-side order as `REJECTED` or `CANCELLED` respectively, **synchronously in the same transaction** as the hub-side terminal transition. A routing failure SHALL transition the client-side order to `REJECTED`.

The hub-side terminal transition and the propagated client-side transition SHALL commit atomically in one transaction across all three outcomes (execute, cancel, reject). If the propagated client-side transition cannot be applied, the hub-side terminal transition SHALL NOT commit.

If the hub-side order is a routed link (`routingId` present and `originatingLegalEntityCode` present) and reaches a terminal outcome, the system SHALL locate the linked client-side order by `routingId`. If no linked client-side order exists, this is a **routed-pair integrity violation** (a breach of the two-linked-records invariant); the system SHALL reject the terminal transition with a `RoutedOrderPairIntegrityException` and SHALL NOT leave the hub-side order in a terminal state while the client-side order remains in a non-terminal state. The system SHALL NOT silently complete a hub-side terminal transition when the linked client-side order is missing.

#### Scenario: Hub execute propagates Executed to the client-side order

- **WHEN** the hub trader executes the hub-side order at rate `2.5`
- **THEN** the client-side order transitions to `EXECUTED` with `executedRate = 2.5`, the same `executionTime` and `dealingReference`, in the same transaction as the hub-side execute

#### Scenario: Hub Assigned does not propagate

- **WHEN** the hub trader assigns the hub-side order (`RECEIVED → ASSIGNED`)
- **THEN** the client-side order remains `ROUTED`

#### Scenario: Hub reject propagates to the client-side order

- **WHEN** the hub trader rejects the hub-side order with a reason
- **THEN** the client-side order transitions to `REJECTED` in the same transaction as the hub-side reject

#### Scenario: Hub cancel propagates to the client-side order

- **WHEN** the hub trader cancels the hub-side order
- **THEN** the client-side order transitions to `CANCELLED` in the same transaction as the hub-side cancel

#### Scenario: Hub terminal transition and client propagation commit atomically

- **WHEN** the hub-side order reaches a terminal outcome (execute, cancel, or reject) for a routed link
- **THEN** the hub-side terminal transition and the propagated client-side transition commit in one transaction, and a failure to apply the client-side transition rolls back the hub-side terminal transition

#### Scenario: Missing client-side order on hub execute is an integrity violation

- **WHEN** the hub trader executes a routed hub-side order and no linked client-side order is found by `routingId`
- **THEN** the system rejects the terminal transition with a `RoutedOrderPairIntegrityException` and does not leave the hub-side order `EXECUTED` while the client-side order is missing

#### Scenario: Missing client-side order on hub cancel is an integrity violation

- **WHEN** the hub trader cancels a routed hub-side order and no linked client-side order is found by `routingId`
- **THEN** the system rejects the terminal transition with a `RoutedOrderPairIntegrityException` and does not leave the hub-side order `CANCELLED` while the client-side order remains `ROUTED`

#### Scenario: Missing client-side order on hub reject is an integrity violation

- **WHEN** the hub trader rejects a routed hub-side order and no linked client-side order is found by `routingId`
- **THEN** the system rejects the terminal transition with a `RoutedOrderPairIntegrityException` and does not leave the hub-side order `REJECTED` while the client-side order remains `ROUTED`

#### Scenario: The system does not silently desync a broken pair

- **WHEN** a routed hub-side order reaches a terminal outcome and its linked client-side order is missing
- **THEN** the system surfaces the integrity violation rather than completing the hub-side terminal transition with the client-side order left in a non-terminal state

---

### Requirement: A routed trade emits a single execution event from the hub-side order

For a routed trade, the system SHALL emit **exactly one** `OrderExecutedV1`, from the **hub-side order**. It SHALL carry the hub-side booking facts, including the hub's counterparty account snapshot. It SHALL also carry a routing-context block: `routingId`, `originatingLegalEntityCode`, `clientOrderId`, `clientPortfolioNumber`, `clientCounterparty`, `clientCounterpartyAccount`. With these, the back office can build both the hub-side and the originating client-side contracts, each against its own LegalEntity's counterparty account, without reading any MMX routing table. The client-side order's `EXECUTED` transition SHALL NOT emit its own back-office event. For a native (non-routed) order, the routing-context block SHALL be absent and behaviour is unchanged.

#### Scenario: One routed event carries routing context

- **WHEN** the hub trader executes a routed hub-side order
- **THEN** exactly one `OrderExecutedV1` is emitted from the hub-side order and its body includes the routing-context block matching the link, including `clientCounterpartyAccount` from the hub-side order

#### Scenario: Client-side Executed emits no back-office event

- **WHEN** the client-side order transitions to `EXECUTED` via propagation
- **THEN** no `OrderExecutedV1` is emitted for the client-side order

---

### Requirement: Per-side accounting for a routed order

A routed trade SHALL be accounted by **two independent** `accounted` callbacks — one for the hub-side `orderId` and one for the client-side `orderId` — each transitioning its own order `EXECUTED → ACCOUNTED` after the corresponding Transactions 2 booking is confirmed. The client-side order SHALL reach `ACCOUNTED` from `EXECUTED` and SHALL never pass through `ASSIGNED`. Accounting one side SHALL NOT require the other side to be accounted.

#### Scenario: Both sides accounted independently

- **WHEN** the back office posts the accounted callback for the hub-side orderId and later for the client-side orderId
- **THEN** each order transitions to `ACCOUNTED` independently of the other

#### Scenario: Client-side order never Assigned

- **WHEN** the lifecycle of a routed client-side order is inspected
- **THEN** it passes `RECEIVED → ROUTED → EXECUTED → ACCOUNTED` and never enters `ASSIGNED`

---

### Requirement: Contract reversal and replace are back-office-internal and do not affect MMX order status

Contract reversal and replace are back-office-internal lifecycle events of the Deposits back office, correlated by the `routingId` captured at contract creation, and broadcast by the back office between the hub and client sides. MMX order status SHALL NOT be affected by reversal or replace; `ACCOUNTED` SHALL remain terminal. MMX SHALL NOT expose a reversal or replace operation on its orders in V1.

#### Scenario: Reversal does not change MMX order status

- **WHEN** the back office reverses a routed contract correlated by `routingId`
- **THEN** the MMX hub-side and client-side orders remain `ACCOUNTED` and no MMX status transition occurs

#### Scenario: MMX exposes no reversal operation

- **WHEN** the MMX Trader and back-office HTTP contracts are inspected
- **THEN** no order reversal or replace operation is present

---

### Requirement: Cross-org routing transport backbone

When a TradingClient's connected TradingHub is in a different Organisation and deployment (remote routing), the system SHALL exchange routing traffic over a **hybrid transport**: **leg A** (the routing request, client-deployment → hub-deployment) SHALL be a **synchronous REST handshake**, in which each request ends within a bounded time with an accept, a reject, or no answer; **leg B** (the outcome return, hub-deployment → client-deployment) SHALL be **asynchronous Kafka** via the existing transactional-outbox + relay. An unanswered leg-A request SHALL be resent as governed by "Silence is never terminal for a remote client-side order". The leg-B topic SHALL be **owned by the hub deployment** and **suffixed with the hub's `OrganisationCode`** (e.g. `mmx.routed-order-outcome.LODH`), and the client deployment SHALL hold a **consume-only ACL** on it. Addressing SHALL **invert**: the hub publishes to its own topic without knowledge of which clients are listening; the client's consumer is pre-subscribed and filters by `originatingLegalEntityCode` matching its own LegalEntities before applying. Local (same-deployment) routing SHALL NOT use either leg; it stays synchronous and in-process.

#### Scenario: Leg A is a synchronous REST handshake

- **WHEN** CGD (Organisation `CGEG`) routes an order to LOC (Organisation `LODH`)
- **THEN** CGEG's `RemoteRoutingGateway` makes a synchronous REST call to a LODH inbound endpoint and receives an accept or reject response before the client-side order leaves `RECEIVED` through leg A

#### Scenario: Leg B is asynchronous Kafka on an org-suffixed topic

- **WHEN** LODH emits a routed-order outcome for a CGD order
- **THEN** the outcome is published to the LODH-owned topic `mmx.routed-order-outcome.LODH` via the transactional outbox, and CGEG consumes it under a consume-only ACL

#### Scenario: The hub producer is blind to consumers

- **WHEN** LODH publishes a leg-B outcome
- **THEN** LODH does not address a specific client deployment; CGEG's consumer filters `originatingLegalEntityCode` to select its own orders

#### Scenario: Local routing uses neither leg

- **WHEN** PAR (Organisation `LODH`) routes to LOC (same Organisation, same deployment)
- **THEN** routing is synchronous and in-process; no REST call, no Kafka topic, no stored leg-A request, and no outbox row on `mmx.routed-order-outcome.LODH` is produced for the routing handshake

---

### Requirement: Remote account resolution via ExternalIdentityGateway

For a remote routed order, the client deployment SHALL resolve the hub-side `portfolioNumber` **before** sending the leg-A request, via an `ExternalIdentityGateway` **out-port** that maps `(client LegalEntityCode, client portfolioNumber, hub LegalEntityCode) → hub-side portfolioNumber`. The resolved account SHALL travel **in the leg-A payload**. The account SHALL be resolved **once per order**, at intake: a resend SHALL carry the account resolved at intake and SHALL NOT resolve it again. The hub deployment SHALL NOT revalidate the supplied account — it is trusted as the authoritative resolution for the cross-org path, by the same principle local routing trusts its own `GlobalAccountDirectory`. If the `ExternalIdentityGateway` cannot resolve an account, the client deployment SHALL transition the client-side order to `REJECTED` directly (no round-trip to the hub), with no hub-side order created. The hub deployment SHALL need no account-validation port for the remote path.

#### Scenario: Resolved account travels in the leg-A payload

- **WHEN** CGD resolves account `CGD-LOC-001` via `ExternalIdentityGateway` for a route to LOC
- **THEN** the leg-A request carries `portfolioNumber = CGD-LOC-001` and LODH persists it as the hub-side order's `portfolioNumber` without querying any directory

#### Scenario: Unresolved account rejects client-side directly

- **WHEN** the `ExternalIdentityGateway` cannot resolve an account for `(CGD, CGD-PM-77, LOC)`
- **THEN** the client-side order transitions to `REJECTED`, no leg-A request is sent, and no hub-side order is created

#### Scenario: The hub does not revalidate the supplied account

- **WHEN** LODH receives a leg-A request with a resolved `portfolioNumber`
- **THEN** LODH persists the hub-side order with that `portfolioNumber` and performs no account-existence or account-ownership check

#### Scenario: A resend does not depend on account resolution

- **WHEN** a leg-A request is resent while the external identity endpoint is unavailable
- **THEN** the request carries the account resolved at intake, and the client-side order is not rejected because of the unavailable endpoint

---

### Requirement: Thin remote client reads hub reference data live

For a remote TradingClient, the client deployment SHALL store **no hub-owned reference data**: no managed currencies, no delegated grants, and no term/on-call rates. It SHALL read currencies, rates, and grants **live from the hub deployment** per request, via remote-backed adapters over the existing read ports, selected when the connected hub is remote. The client deployment SHALL store its own **onboarded institutions** and their counterparty accounts (ADR 0008), each linked to a hub-native institution code. These are client-owned facts, not copied hub data. Delegated grants for a remote client SHALL be mastered and stored in the hub deployment, keyed by the client's `LegalEntityCode`.

- **At the client:** the client SHALL validate what it owns before sending leg A: that the institution is onboarded, open to new business, and the tenor/notice period is within its **client enablement** (for Subscription/Increase), and that its counterparty account for the order's OrderType exists. A failure SHALL reject synchronously as a routing failure. For Increase, Decrease and Redemption the client SHALL also apply the lifecycle rule (the institution matches the source contract's onboarded institution), because the hub cannot check it.
- **At the hub:** the hub deployment's in-process grant check at leg-A accept SHALL remain the **one true validation** of the grant.
- **On the wire:** the leg-A request SHALL carry the hub-native institution code linked to the onboarded institution.

The hub deployment SHALL serve, to a transport-proven client, the rate reads order creation needs: the **latest Term rate per institution** for a `(currency, tenor)`, the **open OnCall segments** (`VALID` or `PENDING_CONFIRMATION`) for a `(currency, noticePeriod)`, and the **OnCall segments covering a `valueDate`** for a `(currency, noticePeriod)`. Every cross-org rate read — these and the Term rate sheet for a trading date — SHALL return only rows whose `(institution, currency)` is covered by an active delegated grant to the proven client. Rate definitions SHALL be the hub's own (latest uploaded Term rate; OnCall segment status `VALID` or `PENDING_CONFIRMATION`).

A failed remote read (hub unreachable, timeout, credential rejected, or any non-success response) SHALL be reported by the client deployment as unavailable (`503 Service Unavailable` on its own API), never as an empty result.

#### Scenario: A remote client reads reference data live from the hub

- **WHEN** a CGD Portfolio Manager opens the order-creation form
- **THEN** currencies, rates, and grants are read live from LODH, and counterparties are CGD's own onboarded institutions filtered by those live grants

#### Scenario: The hub validates the grant at leg-A accept

- **WHEN** `AcceptRoutedHubOrderUseCase` at LODH receives a leg-A Subscription request for CGD
- **THEN** it validates `(institution, currency, tenor|noticePeriod)` against CGD's grant using LODH's own reference data, and a grant violation rejects the request

#### Scenario: Hub-native institution code crosses the boundary

- **WHEN** a CGD order is placed on onboarded "BNP via LOC"
- **THEN** the leg-A request carries LOC's hub-native institution code `BNP`

#### Scenario: Remote client refuses an order on a non-onboarded institution

- **WHEN** CGD holds a grant for `SG` at `LOC` but has not onboarded `SG`, and Portfolio Management submits a CGD order on `SG`
- **THEN** the client-side order is `REJECTED` with a routing-failure reason and no leg-A request is sent

#### Scenario: Hub rate reads are scoped to the proven client's grants

- **WHEN** LODH has EUR/3M Term rates for BNP and SGFR and CGD holds an active grant only for `(BNP, EUR)`
- **THEN** a cross-org latest-Term-rate read for EUR/3M authenticated as CGD returns BNP's rate only

#### Scenario: Term rate sheet is scoped to the proven client's grants

- **WHEN** LODH's rate sheet for 2026-10-02 holds rows for BNP and SGFR in EUR and CGD holds an active grant only for `(BNP, EUR)`
- **THEN** `GET /api/v1/cross-org/reference/term-rates?tradingDate=2026-10-02` authenticated as CGD returns only the BNP EUR rows

#### Scenario: Hub OnCall segments are served to the remote client

- **WHEN** LODH's BNP has a PENDING_CONFIRMATION open segment for EUR/24H and CGD holds an active grant for `(BNP, EUR)`
- **THEN** the cross-org open-OnCall-segments read for EUR/24H authenticated as CGD returns that segment

#### Scenario: Unreachable hub is not an empty answer

- **WHEN** CGEG's read of LODH's currencies, institutions, grants or rates times out
- **THEN** the CGEG endpoint that needed it returns `503 Service Unavailable` instead of `200` with an empty list

---

### Requirement: Cross-boundary correlation and idempotency for remote routing

For a remote routed order, the hub deployment SHALL trust the client-minted `routingId` as its hub-side idempotency key. The hub-side idempotency key SHALL be the composite `(originatingLegalEntityCode, routingId)`, enforced by a **partial unique index** on `(originating_legal_entity_code, routing_id) WHERE originating_legal_entity_code IS NOT NULL` (routed hub-side orders only; local desk orders with null `originating_legal_entity_code` are untouched). When a leg-A retry triggers a unique-index violation, `AcceptRoutedHubOrderUseCase` SHALL catch the violation, resolve to the already-persisted hub-side order, and return the same accept outcome — idempotently.

Every resend for one client-side order SHALL carry the same routing id and the same order terms, account and institution as the first request, whatever has changed in the client deployment's reference data since. The hub SHALL answer a repeated request with the same accept at any later time, whatever status the hub-side order has reached, and SHALL NOT change that order. One client-side order SHALL therefore lead to at most one hub-side order, however many times leg A is sent and however many client instances send it.

No internal order UUID SHALL cross the organisation boundary; the cross-boundary correlation key on both the leg-B message and the back-office broadcast SHALL be `(originatingLegalEntityCode, routingId)` only.

#### Scenario: A retry resolves to the existing hub-side order

- **WHEN** CGEG retries a leg-A request for the same client-side order and the hub-side order already exists
- **THEN** the unique-index violation is caught, the existing hub-side order is returned, and no duplicate is created

#### Scenario: A resend after the hub-side order is terminal is still an accept

- **WHEN** CGEG resends a leg-A request whose hub-side order the hub trader has already executed or rejected
- **THEN** LODH returns the same accept response, the hub-side order is unchanged, and no second hub-side order is created

#### Scenario: A resend repeats the original terms

- **WHEN** CGD's counterparty account for the institution changes between the first leg-A request and a resend
- **THEN** the resend carries the counterparty account captured at intake

#### Scenario: The partial unique index does not affect local desk orders

- **WHEN** a native (non-routed) hub-side order is created with null `originating_legal_entity_code`
- **THEN** the partial unique index does not constrain it

#### Scenario: No internal order UUID crosses the boundary

- **WHEN** the leg-B outcome message and the back-office routing context are inspected
- **THEN** they carry `(originatingLegalEntityCode, routingId)` and do not carry any deployment-internal order UUID across the organisation boundary

---

### Requirement: Remote routed order intake at the hub

The hub deployment SHALL handle an inbound remote routed order via a dedicated `AcceptRoutedHubOrderUseCase`, distinct from the PM `IntakeUseCase`. The reason is that a routed inbound order's authority is the **grant**, not the hub's own intake enablement. The use case SHALL:

1. receive the transport-proven `originatingLegalEntityCode` and the `clientCounterpartyAccount` in the payload;
2. for a **Subscription** or **Increase**, validate `(institution, currency, tenor|noticePeriod)` against the originating client's active grant using the hub's own reference data, and reject if the hub institution is closed to new business. For a **Decrease** or **Redemption**, skip the grant's active state and enabled set and the closed-to-new-business check, but reject when no grant `(institution, client, currency)` exists in any state (the institution was never granted to the client). For every operation, the institution SHALL be one of the hub's own native institutions;
3. for every operation, reject if the hub's native institution has no counterparty account for the order's OrderType;
4. on success:
   - create the hub-side order in `RECEIVED` (hub scope), storing `clientCounterpartyAccount` read-only;
   - emit a leg-B `ACCEPTED` event in the same transaction (the outbox row is committed with the hub-side order creation);
   - return an accept response synchronously;
5. on any validation failure, return a reject response synchronously and create no hub-side order.

The use case SHALL NOT resolve the global account (it travels in the payload), SHALL NOT revalidate the supplied `portfolioNumber`, and SHALL NOT validate `clientCounterpartyAccount` beyond its presence.

#### Scenario: Valid remote order is accepted and creates a hub-side order

- **WHEN** LODH's `AcceptRoutedHubOrderUseCase` receives a valid leg-A request for CGD
- **THEN** a hub-side order owned by `LOC` is created in `RECEIVED` with the supplied `clientCounterpartyAccount`, a leg-B `ACCEPTED` event is committed in the same transaction, and an accept response is returned

#### Scenario: Grant violation rejects at the hub

- **WHEN** LODH's `AcceptRoutedHubOrderUseCase` receives a leg-A Subscription request whose `(institution, currency, tenor)` is not granted to CGD
- **THEN** a reject response is returned, no hub-side order is created, and no leg-B outbox row is committed

#### Scenario: Redemption on a revoked grant is accepted at the hub

- **WHEN** CGD's grant `(BNP, CGD, EUR)` is inactive and LODH receives a leg-A OnCall Redemption for an existing `EUR` contract on `BNP`
- **THEN** the request is accepted and a hub-side order is created

#### Scenario: Missing hub counterparty account rejects at the hub

- **WHEN** LODH receives a valid leg-A Term request for CGD on `BNP` and `LOC`'s `BNP` has no Term counterparty account
- **THEN** a reject response is returned and no hub-side order is created

#### Scenario: ACCEPTED event is committed with hub-side order creation

- **WHEN** a remote order is accepted at LODH
- **THEN** the `ACCEPTED` outbox row and the hub-side order row are committed in the same transaction, so the accept signal is exactly as durable as the hub-side order

---

### Requirement: Remote outcome propagation to the client-side order

For a remote pair (where `originatingLegalEntityCode`'s Organisation ≠ the hub's Organisation), the hub deployment SHALL **bypass** its synchronous client-side propagation: the hub execute/cancel/reject transaction SHALL persist only the hub-side terminal transition and schedule the leg-B outbox row, and SHALL NOT look up or transition the client-side order. The client deployment SHALL apply outcomes via a dedicated `ApplyRemoteOrderOutcomeUseCase` that owns: load-by-`(originatingLegalEntityCode=self, routingId)`, the idempotency check, broken-pair detection, and the apply. The Kafka consumer adapter SHALL be a thin decode-and-call shell. The apply SHALL be **idempotent**: a client order already in the event's expected terminal or non-terminal state → no-op ack (offset advances); a mismatched terminal → error. The existing hub-side `RoutedOrderOutcomePropagationService` SHALL NOT be reused for remote pairs. Local pairs SHALL keep the existing synchronous in-process propagation unchanged.

A leg-B outcome SHALL be applicable from the moment the first leg-A request is sent, including while that request is still running. A status set by leg B SHALL take precedence over leg A: a leg-A answer SHALL change the client-side order only while the order is still `RECEIVED`, and otherwise SHALL be a no-op. This SHALL hold when both arrive at the same time.

#### Scenario: Hub-side propagation is bypassed for remote pairs

- **WHEN** the hub trader executes a remote hub-side order (originating org ≠ hub org)
- **THEN** the hub transaction persists only the hub-side `EXECUTED` transition and schedules the leg-B outbox row; it does not look up the client-side order

#### Scenario: Local pairs keep synchronous propagation

- **WHEN** the hub trader executes a local hub-side order (originating org = hub org)
- **THEN** the existing synchronous in-process propagation runs unchanged, setting the client-side order `EXECUTED` in the same transaction

#### Scenario: Duplicate leg-B delivery is a no-op

- **WHEN** a leg-B `EXECUTED` event is redelivered for a client-side order already `EXECUTED`
- **THEN** the apply is a no-op ack and the offset advances without error

#### Scenario: An outcome arriving during the leg-A call is applied

- **WHEN** leg-B `ACCEPTED` and then `REJECTED` arrive for a client-side order whose first leg-A request is still running
- **THEN** both are applied without a broken pair, the order is `REJECTED` with `rejectionOrigin = TRADER`, and nothing is dead-lettered

#### Scenario: A late leg-A accept does not overwrite a leg-B outcome

- **WHEN** a leg-A accept arrives after leg B has set the client-side order to `EXECUTED`, `CANCELLED` or `REJECTED`
- **THEN** the order keeps the status, rejection reason and rejection origin that leg B set, and no error is raised

#### Scenario: A late leg-A reject does not overwrite a leg-B accept

- **WHEN** a leg-A reject arrives after leg-B `ACCEPTED` has set the client-side order to `ROUTED`
- **THEN** the order stays `ROUTED`

---

### Requirement: Silence is never terminal for a remote client-side order

A remote client-side order in `Received` SHALL **never** be auto-terminalized on transport silence. The only closers for `Received` SHALL be: (a) a confirmed accept signal (leg-A response or leg-B `ACCEPTED`) → `Routed`; (b) a confirmed reject (leg-A HTTP reject, or leg-B `REJECTED`) → `Rejected`; (c) a confirmed hub cancel (leg-B `CANCELLED`) → `Cancelled`. Transport silence (lost response, partition, circuit-open) SHALL leave the order in `Received`; the bidirectional-partition residual SHALL be a disaster-recovery / out-of-band-reconciliation concern, not a state transition. The leg-B `ACCEPTED` event SHALL close `Received → Routed` idempotently (no-op if leg A already delivered).

Only an accept or a routing-failure reject is an **answer** to leg A. Anything else (timeout, lost connection, 5xx, or any other HTTP status) SHALL count as no answer.

The client deployment SHALL resend an unanswered leg-A request with capped backoff, and with **no limit on attempts or elapsed time**, until one of these ends it:

- the hub accepts the request;
- the hub refuses the request;
- the client-side order is no longer `RECEIVED`, because a leg-B outcome arrived first. No further request SHALL then be sent.

The obligation to resend SHALL be durable: it SHALL survive a stop or crash of the client deployment at any point after the client-side order is committed. Several instances of the client deployment MAY run the resend at once without harming correctness. One request that keeps going unanswered SHALL NOT prevent the requests of other orders from being resent. An order routed or refused through a resend SHALL be audited exactly once, with the same event as at intake.

A circuit breaker SHALL suspend sending while the hub is unreachable for a sustained period. Opening it SHALL emit an operational signal (alert), never a state transition; when the circuit re-closes, resending resumes automatically. An intake during that time SHALL return `RECEIVED` without waiting for the hub. An HTTP `400` concerns a single request, so it SHALL NOT count toward opening the circuit.

Resending SHALL be driven by the stored requests, not by a scan of orders by status or age. It is transport metadata: no new `OrderStatus` value SHALL be introduced; `Received` covers all pre-confirmed-signal conditions.

#### Scenario: A lost leg-A response is closed by leg-B ACCEPTED

- **WHEN** CGEG sends a leg-A request, LODH accepts and creates the hub-side order, but the HTTP response is lost
- **THEN** the client-side order stays `Received` until either the leg-B `ACCEPTED` event or the accept of a resend arrives and transitions it to `Routed`

#### Scenario: Leg-B ACCEPTED no-ops when leg A already delivered

- **WHEN** leg A delivered accept (client-side order is `Routed`) and the leg-B `ACCEPTED` event later arrives
- **THEN** the apply is a no-op ack and the order remains `Routed`

#### Scenario: Leg-A transient failure retries without state change

- **WHEN** the leg-A REST call times out and LODH is reachable on a resend
- **THEN** the order stays `Received` until the resend is answered, and the answer transitions it to `Routed` or `Rejected`

#### Scenario: Sustained circuit-open emits an ops signal, not a state transition

- **WHEN** LODH is unreachable for a sustained period past the circuit-breaker threshold
- **THEN** sending is suspended, the order stays `Received`, an operational alert is emitted, and no order status transition occurs

#### Scenario: A long outage ends without manual action

- **WHEN** LODH is unreachable for hours while several `CGD` orders are submitted, and then becomes reachable
- **THEN** every one of those orders is resent and leaves `Received`, with exactly one hub-side order for each accepted one, and nobody had to resubmit

#### Scenario: A crash after the commit is recovered

- **WHEN** the client deployment stops after the client-side order was committed and before any leg-A answer was applied, and then starts again
- **THEN** the leg-A request is resent and its answer is applied; if the hub accepts, the order is `Routed` and exactly one hub-side order exists, whether or not the hub had received the first request

#### Scenario: A leg-B outcome ends resending

- **WHEN** a leg-B outcome moves the client-side order out of `Received` before the next resend is due
- **THEN** no further leg-A request is sent for it

#### Scenario: One unanswerable request does not hold up the others

- **WHEN** the hub answers `400` to every request for one order while requests for other orders are waiting to be resent
- **THEN** the other orders are resent and routed, the circuit stays closed, and the first order stays `Received` and keeps being resent

---

### Requirement: Remote routing-failure reject is HTTP-only

A remote routing-failure reject (grant/currency/tenor invalid at the hub's `AcceptRoutedHubOrderUseCase`) creates **no hub-side order** and SHALL ride **no leg-B event** — the accept was refused, so there is no hub-side lifecycle to mirror. The client deployment SHALL transition the client-side order to `Rejected` when it receives the leg-A HTTP reject response, whether that response answers the first request or a resend. If the HTTP reject response is lost, the client deployment SHALL resend the request (leg-A idempotency ensures a safe retry); while no response arrives the order stays `Received`, consistent with "silence is never terminal". A trader-reject (the hub trader rejects an **existing** hub-side order) SHALL ride leg-B `REJECTED` — it is always a hub-side order transitioning to terminal, which leg B genuinely mirrors.

#### Scenario: Routing-failure reject closes via HTTP only

- **WHEN** LODH's `AcceptRoutedHubOrderUseCase` rejects a leg-A request for a grant violation
- **THEN** CGEG transitions the client-side order to `Rejected` from the HTTP reject response, and no leg-B event is emitted for this reject

#### Scenario: Trader-reject rides leg B

- **WHEN** the hub trader rejects an existing remote hub-side order
- **THEN** a leg-B `REJECTED` event is emitted and CGEG applies it to transition the client-side order to `Rejected`

#### Scenario: Lost routing-failure reject response retries

- **WHEN** LODH rejects a leg-A request but the HTTP reject response is lost
- **THEN** the client deployment resends the leg-A request; LODH's idempotent `AcceptRoutedHubOrderUseCase` re-evaluates and re-rejects; the order stays `Received` until a response arrives

#### Scenario: The hub refuses a resend

- **WHEN** the first leg-A request got no answer and LODH refuses a resend for a grant violation
- **THEN** the client-side order becomes `REJECTED` with the hub's reason and `rejectionOrigin = ROUTING_FAILURE`, no hub-side order exists, and the request is not sent again

---

### Requirement: Transport-proven identity for cross-org routing

For a leg-A remote routing request, the transport credential SHALL bind to exactly one remote `LegalEntityCode`. The hub's inbound gateway SHALL map credential → `originatingLegalEntityCode` and hand `AcceptRoutedHubOrderUseCase` a **proven** principal; the use case SHALL never trust a payload-claimed identity. The allow-list SHALL be the TradingClient membership (the hub's client list), checked against the proven `originatingLegalEntityCode`. The gateway SHALL early-reject unknown credentials; the use case SHALL re-check membership as a domain rule. For leg B, the broker consume-only ACL SHALL be the authorisation (the client deployment may consume only the hub's org-suffixed topic).

#### Scenario: Credential binds to one legal entity

- **WHEN** CGEG's `RemoteRoutingGateway` calls LODH's inbound endpoint
- **THEN** LODH's gateway derives `originatingLegalEntityCode = CGD` from the transport credential, not from the request payload

#### Scenario: Unknown credential is rejected at the gateway

- **WHEN** a leg-A request arrives with a credential that does not map to a known remote LegalEntity
- **THEN** the gateway rejects the request before it reaches `AcceptRoutedHubOrderUseCase`

#### Scenario: Non-member legal entity is rejected at the use case

- **WHEN** `AcceptRoutedHubOrderUseCase` receives a proven `originatingLegalEntityCode` that is not in LOC's TradingClient list
- **THEN** the use case rejects the request as a domain rule violation

### Requirement: Rejection origin classification at routing reject sites

At every routing-related reject site, the system SHALL set the `RejectionOrigin` (governed by `money-market-order-lifecycle`) as follows:

- **Local intake routing failure → `ROUTING_FAILURE`:**
  - the institution is not onboarded;
  - a client-side institution refusal (closed to new business, or the counterparty account is missing);
  - a delegated-grant violation;
  - client enablement;
  - an unresolved `GlobalAccountDirectory` account;
  - the hub native institution is missing or refused.
- **Remote client-side routing failure → `ROUTING_FAILURE`** (no round-trip):
  - the institution is not onboarded;
  - a client-side institution refusal or client enablement;
  - an unresolved `ExternalIdentityGateway` account.
- **Remote accept routing failure → `ROUTING_FAILURE`:** the hub's `AcceptRoutedHubOrderUseCase` refuses the request (grant/currency/tenor violation, or missing hub counterparty account), and the leg-A HTTP reject closes the client-side order.
- **Hub-trader reject of an existing hub-side order → `TRADER`:** the reject propagates to the client-side order, whether synchronously for a local pair or via a leg-B `REJECTED` event for a remote pair.

A routing-failure reject that is HTTP-only (no hub-side order created) SHALL still record `ROUTING_FAILURE` on the client-side order. A system-originated routing-failure reject SHALL NOT record `TRADER`. This requirement governs which origin each routing reject site records; the origin value itself and its persistence are governed by `money-market-order-lifecycle`.

#### Scenario: Local routing failure is ROUTING_FAILURE

- **WHEN** a local TradingClient's intake fails routing at the client deployment
- **THEN** the client-side order carries `rejectionOrigin = ROUTING_FAILURE`

#### Scenario: Remote routing failure at the client is ROUTING_FAILURE

- **WHEN** a remote TradingClient's intake fails at the client deployment (unresolved account, a client-side refusal, or a leg-A HTTP reject for a grant violation)
- **THEN** the client-side order carries `rejectionOrigin = ROUTING_FAILURE`

#### Scenario: Hub-trader reject propagated is TRADER

- **WHEN** the hub trader rejects an existing routed hub-side order and the reject propagates to the client-side order
- **THEN** the client-side order carries `rejectionOrigin = TRADER`

---

### Requirement: Leg-B outcome failures are classified, quarantined or retried

For a remote pair, `ApplyRemoteOrderOutcomeUseCase` SHALL report every broken pair as a `RoutedOrderPairIntegrityException`:

- the client-side order for `(originatingLegalEntityCode=self, routingId)` is missing;
- the client-side order found for that `routingId` belongs to another LegalEntity;
- the outcome is a terminal the client-side order cannot take: a terminal different from the terminal it already holds, or `EXECUTED` while the order is still `RECEIVED`. (`CANCELLED` and `REJECTED` on a `RECEIVED` order remain legal closers.)

The client deployment's leg-B consumer SHALL handle a failed record by its failure class:

- **Broken pair.** When the same record yields `RoutedOrderPairIntegrityException` on a bounded number of consecutive attempts (configurable, default 3), the consumer SHALL:
  1. publish the original record to the consumer-owned dead-letter topic (governed by `back-office-outbound-messaging`);
  2. log one ERROR line identifying the record (failure class, source topic, partition and offset, attempt count), never the payload;
  3. commit the offset, so the consumer advances past the record.
- **Malformed payload** (not valid JSON, a required field missing, or an unknown `outcomeType`). The consumer SHALL dead-letter the record on its first failure, without retry, log the same ERROR line, and commit the offset.
- **Any other failure** (transient; e.g. the consumer's database is unavailable). The consumer SHALL retry the record with capped exponential backoff and no attempt limit until it succeeds. Later records on the same partition SHALL wait. The record SHALL NOT be dead-lettered and SHALL NOT be skipped.

A dead-lettered record SHALL NOT change any order.

The dead-letter record SHALL carry the original key and value unchanged, plus diagnostics so operations can reconcile manually:

- failure class (`PAIR_INTEGRITY` or `MALFORMED_PAYLOAD`) and failure reason;
- source topic, partition and offset;
- attempt count;
- detected-at timestamp.

The local hub-side throw-and-rollback on a missing local client-side order (the in-process, transactional path) SHALL remain unchanged. It is not a Kafka consumer path and is not subject to this quarantine.

#### Scenario: Deterministic broken pair is dead-lettered after bounded retries

- **WHEN** a leg-B outcome for a remote pair repeatedly yields `RoutedOrderPairIntegrityException` because the client-side order is missing, up to the configured attempt count
- **THEN** the record is published to the dead-letter topic, one ERROR line identifies it without its payload, and the consumer offset advances past it

#### Scenario: Mismatched terminal is a broken pair

- **WHEN** a leg-B `EXECUTED` outcome arrives for a client-side order that is already `CANCELLED`
- **THEN** the apply reports a `RoutedOrderPairIntegrityException`, the order stays `CANCELLED`, and the record is dead-lettered after the configured attempt count

#### Scenario: Malformed outcome is dead-lettered on its first failure

- **WHEN** a leg-B record on the routed-order-outcome topic is not valid JSON, lacks a required field, or carries an unknown `outcomeType`
- **THEN** after a single attempt it is published to the dead-letter topic with failure class `MALFORMED_PAYLOAD`, no order changes, and the consumer offset advances past it

#### Scenario: Transient failure is retried, never dead-lettered or skipped

- **WHEN** a leg-B outcome fails to apply because the consumer's database is unavailable for longer than the broken-pair attempt count would last
- **THEN** the record is retried with capped backoff until the database is back and is then applied; it is never written to the dead-letter topic and the offset does not advance past it unapplied

#### Scenario: Local hub-side throw is unchanged

- **WHEN** the hub trader executes a local routed hub-side order whose linked local client-side order is missing
- **THEN** the in-process `RoutedOrderPairIntegrityException` rolls back the hub-side terminal transition as before, and no dead-letter topic is involved

#### Scenario: Dead-letter record carries diagnostics

- **WHEN** a record is published to the dead-letter topic
- **THEN** it carries the original key and value unchanged plus the failure class and reason, source topic, partition and offset, attempt count, and detected-at timestamp

### Requirement: Remote intake commits the client-side order before Leg A

When Portfolio Management intake targets a TradingClient whose TradingHub is in a different deployment, the client deployment SHALL proceed in this order:

1. Apply the refusals it can decide alone: the institution is not onboarded, the institution is closed to new business, the client enablement does not include the tenor or notice period, the client's counterparty account is missing, or the hub-side account is not resolved. A refused order SHALL be saved as `REJECTED` with `rejectionOrigin = ROUTING_FAILURE`. No Leg A request SHALL be sent for it, then or later.
2. Commit the client-side order as `RECEIVED`, with its routing id, **together with** the Leg A request to send. The two SHALL commit or fail as one.
3. Send the Leg A request once.
4. Apply the answer, if there is one, and return the status the client-side order then holds.

Neither the account resolution call nor a Leg A request SHALL run inside a database transaction or hold a database connection.

The intake response SHALL carry `ROUTED` or `REJECTED` when the hub answered the first request, and `RECEIVED` when it did not. If a Leg B outcome was applied during the call, the response SHALL carry the status that outcome set.

#### Scenario: A reachable hub answers within the intake response

- **WHEN** Portfolio Management submits a valid order for `CGD` and LODH accepts the first Leg A request
- **THEN** intake returns `201` with status `ROUTED`, and exactly one Leg A request was sent

#### Scenario: The order is visible while the first request is running

- **WHEN** LODH has received the first Leg A request for a `CGD` order and has not answered yet
- **THEN** a separate read finds the client-side order in `RECEIVED` with its routing id, and the client deployment holds no database connection for that intake

#### Scenario: A silent hub leaves the order Received and returns after one request

- **WHEN** Portfolio Management submits a valid order for `CGD` and the first Leg A request gets no answer
- **THEN** intake returns `201` with status `RECEIVED` after that single request, and the order remains to be resent

#### Scenario: A client-side refusal never leads to a Leg A request

- **WHEN** Portfolio Management submits an order for `CGD` on an institution `CGD` has not onboarded
- **THEN** intake returns `201` with status `REJECTED`, `rejectionOrigin` is `ROUTING_FAILURE`, and no Leg A request is sent, neither at intake nor by a later resend

#### Scenario: The order and its request commit together

- **WHEN** storing the Leg A request fails during intake
- **THEN** no client-side order is persisted and no Leg A request is sent

---
