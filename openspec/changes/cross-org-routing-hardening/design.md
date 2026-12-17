## Context

See proposal.md (*Why*, *Already in place*, *Non-goals / follow-ups*). This design was re-checked against main 53470e8 on 2026-12-16. Current state that shapes it:

- **Rejection origin.**
  - The domain is done (`RejectionOrigin`, `MoneyMarketOrder.reject` / `propagateRejectFromHub` / `rejectAsRoutingFailure`, `RejectionOriginTest`).
  - The routing-failure sites call `reject(new TraderId(IntakeService.AUDIT_ACTOR_SYSTEM), …)` and so record `TRADER`:
    - `RoutedOrderIntake.rejectAtIntake` (local intake);
    - `RemoteRoutedOrderIntake.rejectAtIntake` and its leg-A `RemoteRoutingResponse.Reject` branch.
  - Persistence has no column. `OrderPersistenceMapper` passes `null` to `reconstitute` (7120c12).
  - `OrderRestMapper` copies `rejectionReason` into `OrderSummaryResponse` and `OrderDetailsResponse` straight from the domain order. It has no origin field.
- **Leg-B consumer (client).**
  - `RoutingOutcomeKafkaListener` (`mmx-bootstrap`, `com.mmx.order.messaging`) is a thin shell over `RoutingOutcomeV1Consumer` (`mmx-adapter-out-messaging`), which calls `ApplyRemoteOrderOutcomeService`.
  - No `CommonErrorHandler` is configured. Spring Kafka 4.0.4's default `DefaultErrorHandler` (`FixedBackOff(0, 9)`) makes 10 attempts with no delay, then logs and **skips**.
  - A terminal the order cannot take (a terminal different from the one it holds, or `EXECUTED` on a `RECEIVED` order) surfaces as `InvalidStatusTransitionException`; only a missing or foreign client-side order raises `RoutedOrderPairIntegrityException`.
  - A malformed payload raises `IllegalStateException`.
- **Leg-B relay (hub).**
  - `RoutingOutcomeRelayWorker` always takes the oldest `PENDING` row.
  - On failure it increments `publish_attempts`. Because `drainPendingBatch` loops immediately, it exhausts `mmx.routing-outcome.outbox.max-publish-attempts` (5) within one poll, marks the row `FAILED`, and moves on to later rows. One blip can thus permanently drop an `ACCEPTED` and let a later `EXECUTED` overtake it.
  - It uses `Instant.now()`, not an injected clock.
  - It keys records by `originatingLegalEntityCode` only. This drifts from contract 007, which declares a composite `(originatingLegalEntityCode, routingId)` key, and is out of scope here.
- **Hexagonal constraint.** `ArchitectureRules.applicationFrameworkIsolation` forbids Spring in `mmx-application`.
- **Observability.**
  - `spring-boot-starter-actuator` is present (exposure `health,info`). Spring Boot's `KafkaMetricsAutoConfiguration` binds Kafka client metrics (e.g. consumer `records-lag-max`) to Micrometer for the auto-configured consumer and producer factories.
  - `micrometer-core` is only optional in `spring-kafka`, so `mmx-adapter-out-messaging` and `mmx-adapter-out-persistence` do not have it yet.
- **Config.** `application-cgeg.yml` has `mmx.cross-org.retry.*`, the **leg-A** gateway retry and circuit-breaker. The leg-B consumer settings must not reuse it.
- **Migrations.** Flyway lives in `mmx-bootstrap/src/main/resources/db/migration/` (latest V27). Persistence integration tests run H2 + Flyway from a **copy** in `mmx-adapter-out-persistence/src/test/resources/db/migration/`.

Architecture-deepening note: `.scratch/architecture-deepening/02-routed-outcome-propagation-architecture.md` shaped the local propagation this change must not regress. `PRD.md` candidate #8 (`OrderRepository` decomposition) is deferred, so this design adds **no** method to the fat `OrderRepository` port. The client-order gauges query the table from inside the persistence adapter instead of going through an application port.

## Goals / Non-Goals

**Goals:**

- Every reject records the right `RejectionOrigin`. The origin survives a reload and is readable on order summary and detail.
- No leg-B outcome is ever silently skipped or abandoned. On the client, deterministic failures are quarantined and transient failures are retried until they succeed. On the hub, the relay retries until it publishes, in creation order.
- The dead-letter channel and the new response field are declared contract-first.
- A stuck remote client-side order, an unpublished outcome, and a quarantined outcome are each visible as a metric.
- Complete ADR-0002's "detect + alert".

**Non-Goals:** see proposal.md *Non-goals / follow-ups*: the routing-key accounted callback, re-sending leg A, a UI label, re-queueing legacy `FAILED` rows, the metrics brand, thresholds and alerting, and auto-replay. Also out of scope:

- Generalising beyond CGD→LOC (V2).
- Fixing the relay's record-key drift from contract 007.

## Decisions

### D1: Rejection origin: fix the call sites, persist the field, expose it on order reads

`RejectionOrigin` stays two-valued; an unclassified reject is a defect, not a category.

- **Call sites (`mmx-application`).** Route every routing-failure reject through `MoneyMarketOrder.rejectAsRoutingFailure(reason, now)`:
  - `RoutedOrderIntake.rejectAtIntake` (local): institution not onboarded, client-side `OrderAgainstInstitutionPolicy` refusal, delegated-grant violation, client enablement, no global account, hub native institution missing or refused;
  - `RemoteRoutedOrderIntake.rejectAtIntake` (remote): institution not onboarded, client-side refusal, unresolved `ExternalIdentityGateway` account;
  - the leg-A `RemoteRoutingResponse.Reject` branch.

  Trader-reject sites already record `TRADER` and are only locked by characterization assertions.
- **Persistence.**
  - Add `V28__order_rejection_origin.sql`: a nullable `rejection_origin VARCHAR(20)` column with `CHECK (rejection_origin IN ('TRADER','ROUTING_FAILURE'))`. It goes in the bootstrap migrations and is copied verbatim to the persistence test migrations.
  - Add the `rejectionOrigin` field (enum as string) on `OrderEntity`, mapped both ways in `OrderPersistenceMapper`.
  - No backfill: a `TRADER` default would misclassify every historical routing failure, while `null` honestly reads "pre-origin-tracking".
- **HTTP (contract-first).**
  - `contracts/002-trader-orders-views/openapi.yaml` gains a `RejectionOrigin` enum schema (`TRADER`, `ROUTING_FAILURE`) and a nullable `rejectionOrigin` on `OrderSummaryResponse` and `OrderDetailsResponse`, mirrored in `api-v1.md`. Like `rejectionReason`, it is always present and `null` when the order is not rejected or was rejected before origin tracking.
  - Why `null` and not omit-null: openapi-generator 7.14 annotates every generated getter with `@JsonInclude(USE_DEFAULTS)`, which overrides a per-field `NON_NULL` (`x-field-extra-annotation` on the field), so a contract-level omit-null cannot take effect. The existing omit-null claims in 002 `api-v1.md` for `counterparty`, `institutionCode` and `handoffStatus` are therefore false today; correcting them is a follow-up, out of scope here.
  - The OpenAPI Generator in `mmx-adapter-in-rest` regenerates `OrderSummaryResponse`, `OrderDetailsResponse` and a `RejectionOrigin` model. `OrderRestMapper` sets the field from `MoneyMarketOrder.getRejectionOrigin()`; no controller changes.
  - The frontend regenerates types (`npm run verify:contracts`) and shows nothing new (UI label deferred).
  - Alternative rejected: deriving the origin from the reason text. It is fragile and is exactly the heuristic this change removes.

### D2: Leg-B consumer failure classification in the messaging adapter

| Failure class | Raised by | Handling |
|---|---|---|
| `PAIR_INTEGRITY`: missing client-side order, foreign LegalEntity, terminal the order cannot take (a terminal different from the one it holds, or `EXECUTED` while `RECEIVED`; `CANCELLED`/`REJECTED` on `RECEIVED` are legal closers) | `ApplyRemoteOrderOutcomeService` → `RoutedOrderPairIntegrityException` (`mmx-domain`) | Retry up to `mmx.cross-org.consumer-max-attempts` (default 3, fixed 1 s backoff). If it still fails, dead-letter and commit. |
| `MALFORMED_PAYLOAD`: bad JSON, missing required field, unknown `outcomeType` | `RoutingOutcomeV1Consumer` → `MalformedRoutingOutcomeException` (`mmx-adapter-out-messaging`) | Dead-letter on the first failure (no retry), then commit. |
| Transient (anything else, e.g. `DataAccessException`) | — | Exponential backoff from 1 s, multiplier 2, capped at 30 s (below `max.poll.interval.ms`), no attempt or elapsed-time limit. The partition waits. Never dead-lettered, never skipped. |

- **Mismatched terminal becomes a pair-integrity violation.** `ApplyRemoteOrderOutcomeService` translates the `InvalidStatusTransitionException` from a terminal apply into `RoutedOrderPairIntegrityException`, keeping the no-save behaviour (wayfinder ticket 05 decision 4). Classifying `InvalidStatusTransitionException` itself was rejected: it is generic and would quarantine unrelated transition bugs.
- **Placement.**
  - `mmx-adapter-out-messaging` (has `spring-kafka`):
    - a pure `RoutingOutcomeFailureClassifier`, which walks the cause chain because of `ListenerExecutionFailedException`;
    - a `DefaultErrorHandler` factory with one back-off function per class;
    - the dead-letter recoverer: a `DeadLetterPublishingRecoverer` with a destination resolver and a headers function.

    All are `fast` tests with no broker.
  - `mmx-bootstrap` (client role): a dedicated listener container factory for `RoutingOutcomeKafkaListener`, built on Spring Boot's auto-configured `ConsumerFactory` so the Kafka client metrics binding is kept, and used via the `containerFactory` attribute so the policy does not leak to other listeners.
  - `mmx-application`: changes only the translation above.
- **Dead-letter record.**
  - Topic `mmx.routed-order-outcome.{hubOrgCode}.dlq.{consumerOrgCode}`. It is consumer-owned: the producing hub is unaware of it and has no ACL. The suffix is the owner's org code, following the "one owner per topic" rule, so each client Organisation gets its own topic. Configured as `mmx.cross-org.dead-letter-topic`, e.g. `mmx.routed-order-outcome.LODH.dlq.CGEG` in `application-cgeg.yml`.
  - Key and value are copied **verbatim**. The value is opaque, may be malformed, and is not registry-governed.
  - Diagnostics travel as UTF-8 string headers, which are the contract: `mmx-dlq-failure-class` (`PAIR_INTEGRITY` | `MALFORMED_PAYLOAD`), `mmx-dlq-failure-reason`, `mmx-dlq-source-topic`, `mmx-dlq-source-partition`, `mmx-dlq-source-offset`, `mmx-dlq-attempts`, and `mmx-dlq-detected-at` (ISO-8601).
  - Spring Kafka's own `kafka_dlt-*` headers may also be present but are not part of the contract.
- **Signal.** The recoverer logs at ERROR with the source coordinates, plus `(originatingLegalEntityCode, routingId)` when decodable. It increments `mmx.routing.outcome.dead.lettered{failureClass}`. Both tags are registered at startup, so the counter is listed before the first quarantine. The application `OperationalSignalPort` is not used, because the quarantine decision is taken in the adapter.
- **Local path unchanged.** The in-process `RoutedOrderOutcomePropagationService` throw inside the hub execute transaction still rolls back the hub terminal.

### D3: The routing-outcome relay retries until published, in creation order

- **Behaviour.** `RoutingOutcomeRelayWorker` keeps a failed row `PENDING`. It records `publish_attempts` and `last_attempt_at` (both columns exist since V25, so no migration is needed) from an injected `java.time.Clock`. It never sets `FAILED`.
- **Backoff.** The oldest `PENDING` row is due when `now ≥ last_attempt_at + min(initial × 2^(attempts−1), max)`. Properties: `mmx.routing-outcome.outbox.initial-backoff-ms` (1000) and `max-backoff-ms` (60000), replacing the routing-outcome `max-publish-attempts`. The back-office and on-call relays keep their own rules.
- **Ordering.** The relay only ever looks at the oldest `PENDING` row. While that row is not due, the batch ends without publishing anything, so a later outcome (e.g. `EXECUTED`) can never overtake an earlier one (`ACCEPTED`). Publish failures are broker-wide, so this head-of-line wait costs nothing in practice.
- **Legacy `FAILED` rows** left by the old relay are not re-queued automatically. They count in the outbox-age gauge, and re-queueing them (`status = 'PENDING'`) is a runbook step. An automatic data migration was rejected: it would replay outcomes of unknown age before operations have reviewed them.

### D4: Operational signals: three meter families, platform alerts

MMX emits exactly these meters (Micrometer, adapter-level, exposed through actuator `metrics`; export registry is a platform choice):

| Meter | Deployment | Source |
|---|---|---|
| `mmx.routing.outcome.outbox.oldest.unpublished.age` (time gauge; 0 when none) | hub | `mmx-adapter-out-messaging`: `now − created_at` of the oldest `routing_outcome_outbox` row in `PENDING` or `FAILED` (`SpringDataRoutingOutcomeOutboxRepository.findFirstByStatusInOrderByCreatedAtAsc`) |
| `mmx.routing.outcome.dead.lettered{failureClass}` (counter) | client | dead-letter recoverer (D2) |
| `mmx.routed.client.orders{status}` (gauge) and `mmx.routed.client.orders.oldest.age{status}` (time gauge), `status ∈ {RECEIVED, ROUTED}` | client | `mmx-adapter-out-persistence`: aggregate count and `min(updated_at)` over orders of `mmx.cross-org.own-legal-entity-codes` in that status. On a client deployment every order is a remote client-side order (V1). |

- Consumer lag and broker health are **not** MMX code. They come from the Kafka client metrics bound by `KafkaMetricsAutoConfiguration` and from the platform's broker monitoring.
- Thresholds, alert rules, and the "stale" definition belong to the platform.
- No gauge transitions an order, and there is no application sweep. That honours wayfinder ticket 08 (thread 2: stale-`Routed` is a dashboard signal, not a mechanism) and "silence is never terminal".
- Including `RECEIVED` makes visible the orders left there by the known leg-A defect (proposal *Non-goals*).
- `micrometer-core` (Boot-managed version) is added to the two adapter modules.

### D5: ADR-0002: add the apply-time half and the signals

Extend ADR-0002's existing *Cross-org relaxation* section without rewriting it:

- `ApplyRemoteOrderOutcomeUseCase` detects a broken pair, then bounded retry, then dead-letter plus counter.
- Malformed outcomes are dead-lettered at once.
- Transient failures are retried and never skipped.
- The hub relay retries until published, in order.
- "A stuck outbox row triggers an ops alert" becomes: the oldest-unpublished-age gauge is the signal, and alerting is platform-owned.
- Local pairs keep atomic throw-and-rollback.

## Risks / Trade-offs

- **[Risk] A dead-lettered record later becomes recoverable** (e.g. a delayed client-side commit). → 3 attempts with a 1 s backoff before dead-lettering. The record is kept verbatim with diagnostics, and the runbook covers re-injection.
- **[Risk] A transient failure blocks a consumer partition, or a broker outage blocks the hub relay, indefinitely.** → By design: skipping or abandoning is data loss. Consumer lag and the outbox-age gauge surface it. Backoff caps (30 s / 60 s) keep recovery quick, and the consumer cap stays below `max.poll.interval.ms`.
- **[Risk] A routing-failure site added later forgets the origin.** → `rejectAsRoutingFailure` is the only system-originated reject, tests cover every site, and historical `null` is honest.
- **[Risk] The persistence test migration copy drifts.** → V28 is added to both locations, and `JpaOrderRepositoryTest` fails without it.
- **[Risk] The client-order gauges query the order table on every scrape.** → One aggregate query per status over a small client deployment. If it grows, cache it with a short TTL.
- **[Trade-off]** Nullable `rejection_origin`: origin-filtered queries exclude history, and `rejectionOrigin` is `null` on historical rows.
- **[Trade-off]** Head-of-line relay ordering: one stuck row blocks all later rows, which is acceptable because failures are broker-wide.

## Migration Plan

1. Contracts (additive): the 007 AsyncAPI dead-letter channel, and the 002 `RejectionOrigin` plus `rejectionOrigin` fields.
2. Flyway V28 (additive, nullable, no backfill) plus the persistence test copy.
3. Application: origin at every reject site, and the impossible-terminal translation.
4. Adapters: REST mapping, consumer classification and dead-letter, relay backoff, meters.
5. Bootstrap wiring per role, actuator `metrics` exposure, and topic provisioning (`scripts/provision-topics.sh`).
6. Rollback:
   - the column is nullable and the contract fields are optional, so revert the code;
   - without the error handler, the listener falls back to Spring Kafka's default (log and skip);
   - the old relay would again mark `FAILED` after 5 attempts;
   - the dead-letter topic simply stops receiving.
