## ADDED Requirements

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
  2. emit an operational signal: an ERROR log and the dead-lettered counter;
  3. commit the offset, so the consumer advances past the record.
- **Malformed payload** (not valid JSON, a required field missing, or an unknown `outcomeType`). The consumer SHALL dead-letter the record on its first failure, without retry, emit the same signal, and commit the offset.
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
- **THEN** the record is published to the dead-letter topic, the dead-lettered counter increases, and the consumer offset advances past it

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

---

### Requirement: Stuck remote client-side orders are measured, not transitioned

A client deployment SHALL expose, separately for remote client-side orders in `RECEIVED` and in `ROUTED`:

- the number of such orders;
- the age of the oldest of them (time since its last status change), or zero when there is none.

These measurements make a silent route visible: a `RECEIVED` order whose leg A never completed, or a `ROUTED` order whose terminal outcome never arrived.

The measurements SHALL NOT transition any order, and the system SHALL NOT run a periodic sweep over these orders. Consistent with "silence is never terminal", resolving a stuck order is an operational or reconciliation act, not a domain transition. Staleness thresholds and alerting SHALL be owned by the platform, not by MMX.

#### Scenario: A stuck Received order is visible

- **WHEN** a remote client-side order stays `RECEIVED` after the leg-A gateway stopped retrying
- **THEN** the `RECEIVED` count includes it, the oldest `RECEIVED` age keeps growing, and the order remains `RECEIVED`

#### Scenario: A Routed order awaiting its outcome is measured without transition

- **WHEN** a remote client-side order has been `ROUTED` for some time without a terminal outcome
- **THEN** the `ROUTED` count includes it, the oldest `ROUTED` age is at least that time, and the order remains `ROUTED`

#### Scenario: An order that reaches terminal leaves the measurement

- **WHEN** a remote client-side order in `ROUTED` receives its terminal outcome
- **THEN** it is no longer counted in `ROUTED`, and when no order remains in that status the oldest age is zero
