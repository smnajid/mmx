# Spec Delta

## ADDED Requirements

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

## MODIFIED Requirements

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
