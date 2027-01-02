# Spec Delta

## ADDED Requirements

### Requirement: The hub keeps one decision per routed order

For each `(originatingLegalEntityCode, routingId)`, the hub deployment SHALL keep at most one **decision** on the leg-A request: an accept, or a refusal with its reason. A unique key in the database SHALL enforce this.

- The first decision to commit SHALL be final. Every other request for the same key SHALL get that decision, whether it arrives later or at the same moment, and whatever has changed in the hub's reference data since.
- A repeated refusal SHALL carry the reason of the original refusal.
- An accept SHALL commit in the same transaction as the hub-side order and its leg-B `ACCEPTED` event. A refusal SHALL commit with no hub-side order and no leg-B event.
- The hub SHALL answer only after the decision is committed.
- Decisions SHALL be kept without a time limit, because the client deployment resends without one.

Only an accept (`200`) and a routing-failure reject (`422`) are decisions. A request that ends in any other way (an invalid request, an unknown credential, a failed membership check, or an internal error) SHALL leave no decision, and a later request for the same key SHALL be evaluated afresh.

A routed order that the hub accepted before it kept decisions SHALL still be answered with an accept.

#### Scenario: A refusal stands after the grant is corrected

- **WHEN** LODH refuses a leg-A request for a grant violation, the grant is then corrected, and the same request arrives again
- **THEN** LODH returns `422` with the original reason, and no hub-side order and no leg-B event exist for that routing id

#### Scenario: Two requests that would be decided differently arrive at the same moment

- **WHEN** one request for a routing id is being refused and has not committed yet, and a second request for the same routing id, which would be accepted, arrives
- **THEN** the second request waits, and once the refusal is committed it gets the same refusal; no hub-side order exists

#### Scenario: A decision that does not commit is not a decision

- **WHEN** one request for a routing id is being refused, a second one is waiting for it, and the first one is rolled back
- **THEN** the second request is decided on its own merits, and that decision is the one the hub keeps

#### Scenario: Two accepts at the same moment create one order

- **WHEN** two valid requests for the same routing id arrive at the same moment
- **THEN** both get `200`, and exactly one hub-side order and one leg-B `ACCEPTED` event exist

#### Scenario: A failed membership check is not remembered

- **WHEN** a request is answered `403` because the client is not a member of LODH's TradingClient list, the membership is then corrected, and the same request arrives again
- **THEN** LODH evaluates it and accepts it if it is valid

#### Scenario: An order accepted before decisions were kept

- **WHEN** a request is repeated for a hub-side order that was created before the hub kept decisions
- **THEN** LODH returns an accept, the hub-side order is unchanged, and no second hub-side order is created

## MODIFIED Requirements

### Requirement: Cross-boundary correlation and idempotency for remote routing

For a remote routed order, the hub deployment SHALL trust the client-minted `routingId` as its hub-side idempotency key. The hub-side idempotency key SHALL be the composite `(originatingLegalEntityCode, routingId)`, enforced by a **partial unique index** on `(originating_legal_entity_code, routing_id) WHERE originating_legal_entity_code IS NOT NULL` (routed hub-side orders only; local desk orders with null `originating_legal_entity_code` are untouched). A repeated request SHALL be answered with the hub's first decision, as governed by "The hub keeps one decision per routed order". The index remains as a last safeguard: a request that violates it SHALL fail without an answer, so the client deployment resends it.

Every resend for one client-side order SHALL carry the same routing id and the same order terms, account and institution as the first request, whatever has changed in the client deployment's reference data since. The hub SHALL answer a repeat of an accepted request with the same accept at any later time, whatever status the hub-side order has reached and even after its value date has passed, and SHALL NOT change that order. One client-side order SHALL therefore lead to at most one hub-side order, however many times leg A is sent and however many client instances send it.

No internal order UUID SHALL cross the organisation boundary; the cross-boundary correlation key on both the leg-B message and the back-office broadcast SHALL be `(originatingLegalEntityCode, routingId)` only.

#### Scenario: A retry resolves to the existing hub-side order

- **WHEN** CGEG retries a leg-A request for the same client-side order and the hub-side order already exists
- **THEN** LODH returns an accept, and no duplicate is created

#### Scenario: A resend after the hub-side order is terminal is still an accept

- **WHEN** CGEG resends a leg-A request whose hub-side order the hub trader has already executed or rejected
- **THEN** LODH returns the same accept response, the hub-side order is unchanged, and no second hub-side order is created

#### Scenario: A resend after the value date is still an accept

- **WHEN** CGEG resends a leg-A request that LODH accepted before the order's value date, and that date has since passed
- **THEN** LODH returns the same accept response, and the hub-side order is unchanged

#### Scenario: A resend repeats the original terms

- **WHEN** CGD's counterparty account for the institution changes between the first leg-A request and a resend
- **THEN** the resend carries the counterparty account captured at intake

#### Scenario: The partial unique index does not affect local desk orders

- **WHEN** a native (non-routed) hub-side order is created with null `originating_legal_entity_code`
- **THEN** the partial unique index does not constrain it

#### Scenario: No internal order UUID crosses the boundary

- **WHEN** the leg-B outcome message and the back-office routing context are inspected
- **THEN** they carry `(originatingLegalEntityCode, routingId)` and do not carry any deployment-internal order UUID across the organisation boundary

### Requirement: Remote routed order intake at the hub

The hub deployment SHALL handle an inbound remote routed order via a dedicated `AcceptRoutedHubOrderUseCase`, distinct from the PM `IntakeUseCase`. The reason is that a routed inbound order's authority is the **grant**, not the hub's own intake enablement. The use case SHALL:

1. receive the transport-proven `originatingLegalEntityCode` and the `clientCounterpartyAccount` in the payload;
2. if a decision already exists for the request's `(originatingLegalEntityCode, routingId)`, return that decision, whatever the checks below would now conclude (governed by "The hub keeps one decision per routed order");
3. for every operation, reject if `valueDate` has passed, meaning that it is strictly before the hub's current date. The current date SHALL be the UTC date that PM intake uses for its own `valueDate` rule. A `valueDate` equal to the current date has not passed;
4. for a **Subscription** or **Increase**, validate `(institution, currency, tenor|noticePeriod)` against the originating client's active grant using the hub's own reference data, and reject if the hub institution is closed to new business. For a **Decrease** or **Redemption**, skip the grant's active state and enabled set and the closed-to-new-business check, but reject when no grant `(institution, client, currency)` exists in any state (the institution was never granted to the client). For every operation, the institution SHALL be one of the hub's own native institutions;
5. for every operation, reject if the hub's native institution has no counterparty account for the order's OrderType;
6. on success:
   - create the hub-side order in `RECEIVED` (hub scope), storing `clientCounterpartyAccount` read-only;
   - emit a leg-B `ACCEPTED` event in the same transaction (the outbox row is committed with the hub-side order creation);
   - record the accept as the decision, in that same transaction;
   - return an accept response synchronously;
7. on any validation failure, record the refusal and its reason as the decision, create no hub-side order, and return a reject response synchronously.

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

#### Scenario: Passed value date rejects at the hub

- **WHEN** LODH receives an otherwise valid leg-A request whose `valueDate` is the day before its current date
- **THEN** a reject response whose reason names the value date is returned, no hub-side order is created, and no leg-B outbox row is committed

#### Scenario: Value date of today is not passed

- **WHEN** LODH receives an otherwise valid leg-A request whose `valueDate` is its current date
- **THEN** the request is accepted and a hub-side order is created

#### Scenario: Passed value date rejects a Redemption too

- **WHEN** LODH receives an otherwise valid leg-A OnCall Redemption whose `valueDate` has passed
- **THEN** a reject response is returned and no hub-side order is created

#### Scenario: ACCEPTED event is committed with hub-side order creation

- **WHEN** a remote order is accepted at LODH
- **THEN** the `ACCEPTED` outbox row and the hub-side order row are committed in the same transaction, so the accept signal is exactly as durable as the hub-side order

### Requirement: Remote outcome propagation to the client-side order

For a remote pair (where `originatingLegalEntityCode`'s Organisation ≠ the hub's Organisation), the hub deployment SHALL **bypass** its synchronous client-side propagation: the hub execute/cancel/reject transaction SHALL persist only the hub-side terminal transition and schedule the leg-B outbox row, and SHALL NOT look up or transition the client-side order. The client deployment SHALL apply outcomes via a dedicated `ApplyRemoteOrderOutcomeUseCase` that owns: load-by-`(originatingLegalEntityCode=self, routingId)`, the idempotency check, broken-pair detection, and the apply. The Kafka consumer adapter SHALL be a thin decode-and-call shell. The apply SHALL be **idempotent**: a client order already in the event's expected terminal or non-terminal state → no-op ack (offset advances); a mismatched terminal → error. The existing hub-side `RoutedOrderOutcomePropagationService` SHALL NOT be reused for remote pairs. Local pairs SHALL keep the existing synchronous in-process propagation unchanged.

A leg-B outcome SHALL be applicable from the moment the first leg-A request is sent, including while that request is still running. A status set by leg B SHALL take precedence over leg A: a leg-A answer SHALL change the client-side order only while the order is still `RECEIVED`, and otherwise SHALL be a no-op. This SHALL hold when both arrive at the same time. To that end, the client deployment SHALL load the client-side order under a row lock, and check and save it in the same transaction, so that an outcome is always applied to the status committed last.

Leg B SHALL NOT bring back a client-side order that leg A refused. For an order that is `REJECTED` with a `rejectionOrigin` other than `TRADER`:

- `ACCEPTED` SHALL leave the order unchanged and SHALL log one WARN line that identifies the order by its routing id and LegalEntity, because the hub holds an order that the client deployment believes refused. The offset advances;
- `EXECUTED` and `CANCELLED` SHALL be broken pairs, governed by "Leg-B outcome failures are classified, quarantined or retried";
- `REJECTED` SHALL be a no-op that keeps the recorded reason and origin.

`ACCEPTED` for an order that has left `RECEIVED` in any other way (`ROUTED`, `EXECUTED`, `CANCELLED`, or rejected by the hub trader) is an ordinary redelivery and SHALL be a no-op without a warning.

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

#### Scenario: A leg-B outcome waits for a leg-A refusal being applied

- **WHEN** leg-B `ACCEPTED` arrives while the client deployment is applying a leg-A refusal to the same order and has not committed it yet
- **THEN** the apply waits for that commit, and the order stays `REJECTED` with the leg-A reason and `rejectionOrigin = ROUTING_FAILURE`

#### Scenario: ACCEPTED for a refused order logs a warning

- **WHEN** leg-B `ACCEPTED` arrives for a client-side order that is `REJECTED` with `rejectionOrigin = ROUTING_FAILURE`
- **THEN** the order is unchanged, one WARN line names its routing id, and the offset advances

#### Scenario: ACCEPTED redelivered after a trader reject is silent

- **WHEN** leg-B `ACCEPTED` is redelivered for a client-side order that is `REJECTED` with `rejectionOrigin = TRADER`
- **THEN** the order is unchanged, no warning is logged, and the offset advances

#### Scenario: EXECUTED for a refused order is a broken pair

- **WHEN** leg-B `EXECUTED` or `CANCELLED` arrives for a client-side order that is `REJECTED` with `rejectionOrigin = ROUTING_FAILURE`
- **THEN** the apply reports a `RoutedOrderPairIntegrityException`, the order stays `REJECTED`, and the record is dead-lettered after the configured attempt count

### Requirement: Remote routing-failure reject is HTTP-only

A remote routing-failure reject (a refusal by the hub's `AcceptRoutedHubOrderUseCase`: the value date has passed, the institution is unknown or closed to new business, the grant does not cover the order, or the hub counterparty account is missing) creates **no hub-side order** and SHALL ride **no leg-B event** — the accept was refused, so there is no hub-side lifecycle to mirror. The client deployment SHALL transition the client-side order to `Rejected` when it receives the leg-A HTTP reject response, whether that response answers the first request or a resend. If the HTTP reject response is lost, the client deployment SHALL resend the request and the hub SHALL answer with the same refusal; while no response arrives the order stays `Received`, consistent with "silence is never terminal". A trader-reject (the hub trader rejects an **existing** hub-side order) SHALL ride leg-B `REJECTED` — it is always a hub-side order transitioning to terminal, which leg B genuinely mirrors.

A routing-failure reject SHALL be final for that client-side order, even if its cause is corrected afterwards. To try again, Portfolio Management SHALL submit a new order under a new `externalOrderReference`. That order has its own routing id, so the hub evaluates it afresh.

#### Scenario: Routing-failure reject closes via HTTP only

- **WHEN** LODH's `AcceptRoutedHubOrderUseCase` rejects a leg-A request for a grant violation
- **THEN** CGEG transitions the client-side order to `Rejected` from the HTTP reject response, and no leg-B event is emitted for this reject

#### Scenario: Trader-reject rides leg B

- **WHEN** the hub trader rejects an existing remote hub-side order
- **THEN** a leg-B `REJECTED` event is emitted and CGEG applies it to transition the client-side order to `Rejected`

#### Scenario: Lost routing-failure reject response retries

- **WHEN** LODH rejects a leg-A request but the HTTP reject response is lost
- **THEN** the client deployment resends the leg-A request; LODH returns the same reject with the original reason, even if the grant was corrected in between; the order stays `Received` until a response arrives

#### Scenario: The hub refuses a resend

- **WHEN** the first leg-A request got no answer and LODH refuses a resend for a grant violation
- **THEN** the client-side order becomes `REJECTED` with the hub's reason and `rejectionOrigin = ROUTING_FAILURE`, no hub-side order exists, and the request is not sent again

#### Scenario: A refused order is submitted again

- **WHEN** LODH refused a `CGD` order, the cause is corrected, and Portfolio Management submits the same `externalOrderReference` again
- **THEN** intake returns `200` with the existing order id and status `REJECTED`, and no leg-A request is sent

#### Scenario: A new order after a refusal is evaluated afresh

- **WHEN** LODH refused a `CGD` order, the cause is corrected, and Portfolio Management submits the same terms under a new `externalOrderReference`
- **THEN** a new client-side order with a new routing id is sent to LODH, which accepts it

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
- **Remote accept routing failure → `ROUTING_FAILURE`:** the hub's `AcceptRoutedHubOrderUseCase` refuses the request (passed value date, unknown institution, institution closed to new business, grant/currency/tenor violation, or missing hub counterparty account), and the leg-A HTTP reject closes the client-side order.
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
