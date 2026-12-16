## Why

The `cross-org-routing-transport` change (archived 2026-08-28) shipped the remote routing path (leg A over REST, leg B over Kafka) with basic safety only. Re-checked against main on 2026-12-16 (53470e8), three gaps remain:

- **Routing-failure rejects are tagged with the wrong origin, and the origin is never stored or shown.** `RejectionOrigin` exists in the domain, but every routing-failure site still calls the desk `reject(...)`, so it records `TRADER`. There is no column, and no response carries the origin, although CONTEXT.md requires the two origins to be distinguishable.
- **Leg B loses outcomes silently, on both sides.**
  - On the client, no Kafka error handler is configured. Spring Kafka's default makes 10 attempts with no delay, then logs and skips, so a broken pair is lost and so is a live outcome during a short database outage.
  - On the hub, the routing-outcome relay marks a row `FAILED` after 5 publish attempts and never retries it. A broker outage of a few seconds strands an outcome permanently.
- **"Silence is never terminal" cannot be operated.** A stuck `Received`/`Routed` order is invisible except for a one-time circuit-open log.

## What Changes

- **Rejection origin is recorded at every reject site, persisted, and readable.**
  - The domain part is already in place (see *Already in place*).
  - Every routing-failure reject site SHALL record `ROUTING_FAILURE` instead of `TRADER`. That covers local and remote intake: client-side checks, grant, global account, `ExternalIdentityGateway` account, hub-side checks in local routing, and the leg-A HTTP reject.
  - A Flyway migration adds a nullable `rejection_origin` column. Existing rows stay `null` (no backfill), and the origin is mapped on save and reload.
  - `contracts/002-trader-orders-views` gains an optional `rejectionOrigin` (`TRADER` | `ROUTING_FAILURE`) on `OrderSummaryResponse` and `OrderDetailsResponse` (+ `api-v1.md`), mapped by the REST adapter. The frontend only regenerates its types.
- **Leg-B consumer failures are classified and never skipped.**
  - `ApplyRemoteOrderOutcomeUseCase` SHALL report every broken pair as a `RoutedOrderPairIntegrityException`: a missing client-side order, one of another LegalEntity, or a terminal outcome the order cannot take. Today a mismatched terminal surfaces as `InvalidStatusTransitionException`.
  - A broken pair that recurs over a bounded number of attempts (default 3) is published to a consumer-owned dead-letter topic `mmx.routed-order-outcome.{hubOrgCode}.dlq.{consumerOrgCode}` (e.g. `mmx.routed-order-outcome.LODH.dlq.CGEG`). Then the failure is logged at ERROR, a dead-lettered counter increases, and the offset advances.
  - A malformed payload is dead-lettered on its first failure.
  - Any other (transient) failure is retried with capped exponential backoff and no attempt limit. The partition waits, and the record is never dead-lettered and never skipped.
  - The dead-letter channel is declared contract-first in `contracts/007-cross-org-routing/asyncapi.yaml` (+ `asyncapi-v1.md`). The local throw-and-rollback on a missing local client-side order is **unchanged**.
- **The hub's routing-outcome relay never gives up.** On a publish failure the row stays `PENDING` and is retried with capped exponential backoff. Rows are published in creation order, so a later outcome never overtakes an earlier one.
- **Operational signals, with alerting owned by the platform.** MMX emits exactly three meter families, exposed through the actuator `metrics` endpoint:
  - (a) on the hub, the age of the oldest unpublished routing-outcome outbox row, counting `PENDING` and legacy `FAILED` rows;
  - (b) on the client, a dead-lettered counter by failure class;
  - (c) on the client, the count and oldest age of remote client-side orders in `RECEIVED` and in `ROUTED`. This replaces the stale-`Routed` sweep: no application sweep and no state transition.

  Consumer lag and broker health come from the Kafka client metrics that Spring Boot already binds to Micrometer; MMX adds no code for them. Alert thresholds and alerting live in the platform.
- **ADR-0002 completion.** ADR-0002 already records the cross-org "detect + alert" relaxation (transport task 12.4). This change adds the apply-time half (broken pair, then bounded retry, then dead-letter) and names the signals that replace "a stuck outbox row triggers an ops alert".

### Already in place (verified on main 53470e8, not re-done by this change)

- `RejectionOrigin` (`TRADER` | `ROUTING_FAILURE`, `mmx-domain/.../domain/model/RejectionOrigin.java`).
- `MoneyMarketOrder` records the origin: `reject(...)` → `TRADER`, `propagateRejectFromHub` → `TRADER`, `rejectAsRoutingFailure` → `ROUTING_FAILURE`, and `reconstitute(..., RejectionOrigin, ...)`. Covered by `RejectionOriginTest` (6 tests, commit aff9e27).
- `OrderPersistenceMapper` passes `null` origin to `reconstitute` (7120c12): compile fix only, nothing persisted.
- `spring-boot-starter-actuator` (exposure `health,info` only) and Spring Boot's `KafkaMetricsAutoConfiguration`, which binds Kafka client metrics to Micrometer.

### Non-goals / follow-ups

- **Accounted callback by routing key (follow-up change).** A client deployment's back office can only hold `(originatingLegalEntityCode, routingId)` for a remote client-side order: the remote-pair `OrderExecutedV1` has no `clientOrderId`, and a client-side `EXECUTED` emits no handoff. A routing-key-addressed `accounted` operation is therefore needed eventually. It has no caller until the Deposits programme provides a back office on the client deployment, so it becomes its own small change tied to that work. Until then the canonical per-side accounting text (client-side `orderId`) is unchanged.
- **Known escaped defect: leg A is never re-sent.** `ResilientRemoteRoutingGateway` retries at most `mmx.cross-org.retry.max-attempts` (3) inside the intake call. After that bounded retry, nothing re-sends the request, so the order stays `RECEIVED` forever. This contradicts the canonical *Silence is never terminal* requirement (indefinite retry that resumes when the circuit closes). It is to be fixed in its own TDD change; this change only makes such orders visible through the `RECEIVED` gauge.
- A UI label for `rejectionOrigin` in the client order view or order detail: the contract field ships now, and the label comes later.
- Automatic re-queue of routing-outcome rows already left `FAILED` by the old relay. They stay visible in the outbox-age gauge, and re-queueing them is a manual runbook step.
- Metrics export brand, alert thresholds and alerting rules (platform), and auto-replay of dead-lettered records (manual reconciliation).

## Capabilities

### New Capabilities

(none)

### Modified Capabilities

- `money-market-order-lifecycle`: every reject carries a `RejectionOrigin` (`TRADER` | `ROUTING_FAILURE`). The origin is persisted, survives reload, and is readable on order summary and detail; historical rows read `null`.
- `order-routing`:
  - which origin each routing reject site records;
  - leg-B consumer failure handling (broken pair → bounded retry then dead-letter; malformed → dead-letter at once; transient → retried, never skipped);
  - gauges for remote client-side orders in `RECEIVED` and `ROUTED`, with no state transition.
- `back-office-outbound-messaging`:
  - the consumer-owned dead-letter channel;
  - the routing-outcome relay retries until published, in creation order;
  - the operational signals MMX emits for the routed-order-outcome channel.

## Impact

- **Backend (hexagonal, Spring Boot 4, strict TDD, red-first):**
  - `mmx-application`:
    - `RoutedOrderIntake` and `RemoteRoutedOrderIntake` record `ROUTING_FAILURE` via `rejectAsRoutingFailure`;
    - `ApplyRemoteOrderOutcomeService` reports an impossible terminal as `RoutedOrderPairIntegrityException`;
    - no sweep and no new port.
  - `mmx-adapter-out-persistence`:
    - `OrderEntity` and `OrderPersistenceMapper` map `rejectionOrigin`;
    - a remote client-side order gauge binder with its aggregate query (adapter-only; no `OrderRepository` port method).
  - `mmx-adapter-out-messaging`:
    - `MalformedRoutingOutcomeException` in `RoutingOutcomeV1Consumer`;
    - the leg-B failure classifier, the `DefaultErrorHandler` factory, and the dead-letter recoverer with its counter;
    - `RoutingOutcomeRelayWorker` with capped backoff, no `FAILED`, and an injected `Clock`;
    - the outbox-age gauge;
    - `micrometer-core` dependency (Boot-managed).
  - `mmx-adapter-in-rest`: `OrderRestMapper` maps `rejectionOrigin`.
  - `mmx-bootstrap`:
    - Flyway `V28__order_rejection_origin.sql` (mirrored in the persistence test migrations);
    - a dedicated listener container factory for `RoutingOutcomeKafkaListener`;
    - gauge wiring per role;
    - properties `mmx.cross-org.consumer-max-attempts` and `mmx.cross-org.dead-letter-topic` (distinct from the leg-A `mmx.cross-org.retry.*`), plus `mmx.routing-outcome.outbox.initial-backoff-ms` and `max-backoff-ms` (replacing the routing-outcome `max-publish-attempts`);
    - actuator exposure `metrics`.
  - `scripts/provision-topics.sh`: the dead-letter topic and its ACL.
- **Contracts (BACKWARD-compatible, additive):**
  - `contracts/007-cross-org-routing/asyncapi.yaml` + `asyncapi-v1.md`: the dead-letter channel, operation and headers;
  - `contracts/002-trader-orders-views/openapi.yaml` + `api-v1.md`: the `RejectionOrigin` enum and optional `rejectionOrigin` on the two responses.
- **Frontend:** type regeneration only (`npm run verify:contracts`); no UI change.
- **Docs:** extend ADR-0002's existing cross-org section, update CONTEXT.md, and update the Serena memory `mem:backend/core`.
- **Depends on:** `cross-org-routing-transport` (archived). Local routing's synchronous/atomic guarantees are unchanged.
