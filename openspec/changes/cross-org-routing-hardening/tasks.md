# Tasks

Re-baselined on 2026-12-16 against main 53470e8. **Already in place, no task:**

- `RejectionOrigin` and its recording in `MoneyMarketOrder` (`reject`, `propagateRejectFromHub`, `rejectAsRoutingFailure`, `reconstitute`), covered by `RejectionOriginTest` (`mmx-domain`, aff9e27).
- The client-side lookup by `(originatingLegalEntityCode, routingId)`: `OrderRepository.findRoutedClientOrderByRoutingId` plus the LegalEntity check in `ApplyRemoteOrderOutcomeService.loadClient`.
- The local throw-and-rollback regression is already covered by `RoutedOrderOutcomePropagationServiceTest` and `TransactionalOrderLifecyclePropagationFailureIntegrationTest`.

Owner tags: **[backend]**, **[frontend]**, **[docs]**. Out of scope (see proposal *Non-goals / follow-ups*): the routing-key accounted callback, re-sending leg A, a UI label for `rejectionOrigin`.

## 1. Contracts (contract-first; before any adapter, controller or frontend task)

- [x] 1.1 [backend] Write failing cases in `ContractSyncVerificationTest` (`mmx-bootstrap`, `integration`, no Spring context) against `contracts/007-cross-org-routing/asyncapi.yaml`:
  - a dead-letter channel with address `mmx.routed-order-outcome.{hubOrgCode}.dlq.{consumerOrgCode}`, declaring both parameters;
  - a consumer-owned `send` operation on it;
  - a message whose `headers` schema lists `mmx-dlq-failure-class` (enum `PAIR_INTEGRITY`, `MALFORMED_PAYLOAD`), `mmx-dlq-failure-reason`, `mmx-dlq-source-topic`, `mmx-dlq-source-partition`, `mmx-dlq-source-offset`, `mmx-dlq-attempts` and `mmx-dlq-detected-at`.

  `cd backend && mvn test -pl mmx-bootstrap -am -Dtest=ContractSyncVerificationTest -Dsurefire.failIfNoSpecifiedTests=false`
- [x] 1.2 [backend] Update `contracts/007-cross-org-routing/asyncapi.yaml` and its prose mirror `asyncapi-v1.md` until 1.1 is green.
  - Example: `mmx.routed-order-outcome.LODH.dlq.CGEG`.
  - Owned and produced by the consuming deployment; the hub holds no ACL.
  - The key and value are the original record verbatim (the value is opaque and may be malformed, so it is not registry-governed).
  - No automatic replay.
  - The existing `routedOrderOutcome` channel is unchanged.
- [x] 1.3 [backend] Write failing cases in `ContractSyncVerificationTest`, following the existing `openApiCodegen_handoffStatus_*` cases:
  - the generated `OrderSummaryResponse` and `OrderDetailsResponse` expose `getRejectionOrigin()`;
  - the generated `RejectionOrigin` enum declares exactly `TRADER` and `ROUTING_FAILURE`.

  `cd backend && mvn test -pl mmx-bootstrap -am -Dtest=ContractSyncVerificationTest -Dsurefire.failIfNoSpecifiedTests=false`
- [x] 1.4 [backend] Update `contracts/002-trader-orders-views/openapi.yaml` and `api-v1.md` until 1.3 is green:
  - add a `RejectionOrigin` schema (enum `TRADER`, `ROUTING_FAILURE`);
  - add a nullable `rejectionOrigin` to `OrderSummaryResponse` and `OrderDetailsResponse`, always present like `rejectionReason` (no `NON_NULL` annotation: the generator's getter-level `USE_DEFAULTS` would override it, see design D1);
  - in `api-v1.md`, add the field to the summary and detail JSON shapes and say when it is set: rejected orders only, `null` otherwise and for historical rejects.

  All existing fields stay unchanged (additive, BACKWARD-compatible).
- [x] 1.5 [backend] Codegen gate: `cd backend && mvn -q -pl mmx-adapter-in-rest -am compile -DskipTests` succeeds.
- [x] 1.6 [frontend] Regenerate and typecheck the API types: `cd frontend && npm run verify:contracts` is green. Never hand-edit `src/app/core/api/generated/`. This change makes no UI change.

## 2. adapter-out-persistence + bootstrap: nullable `rejection_origin` column (red-first)

- [x] 2.1 [backend] Write failing cases in `OrderPersistenceMapperTest` (`fast`):
  - an order rejected with each `RejectionOrigin` maps to an `OrderEntity` carrying that origin, and back;
  - a `null` entity origin reconstitutes as `null`.

  `cd backend && mvn test -pl mmx-adapter-out-persistence -am -Dtest=OrderPersistenceMapperTest -Dsurefire.failIfNoSpecifiedTests=false`
- [x] 2.2 [backend] Add the `rejectionOrigin` column mapping (enum as string) to `OrderEntity` and map it both ways in `OrderPersistenceMapper`, replacing the `null` passed to `reconstitute` since 7120c12, until green.
- [x] 2.3 [backend] Write a failing case in `JpaOrderRepositoryTest` (`integration`, H2 + Flyway):
  - a `ROUTING_FAILURE`-rejected order and a `TRADER`-rejected order round-trip their origin;
  - a row whose `rejection_origin` is `NULL` reads back `null`.

  `cd backend && mvn test -pl mmx-adapter-out-persistence -am -Dtest=JpaOrderRepositoryTest -Dsurefire.failIfNoSpecifiedTests=false`
- [x] 2.4 [backend] Add `V28__order_rejection_origin.sql` (next free version) until 2.3 is green.
  - Content: nullable `rejection_origin VARCHAR(20)` with `CHECK (rejection_origin IN ('TRADER','ROUTING_FAILURE'))`, no backfill.
  - Put it in `backend/mmx-bootstrap/src/main/resources/db/migration/` and copy it verbatim to `backend/mmx-adapter-out-persistence/src/test/resources/db/migration/`.

## 3. application: `ROUTING_FAILURE` at every routing-failure site (red-first; fixes the current `TRADER` misclassification)

- [x] 3.1 [backend] Write failing cases in `IntakeServiceTest`: every local intake routing failure records `ROUTING_FAILURE`. Today each records `TRADER`, because `RoutedOrderIntake.rejectAtIntake` calls `MoneyMarketOrder.reject(new TraderId(AUDIT_ACTOR_SYSTEM), …)`. The failures are:
  - institution not onboarded;
  - client-side `OrderAgainstInstitutionPolicy` refusal;
  - delegated-grant violation;
  - client enablement;
  - no global account;
  - hub native institution missing or refused.

  `cd backend && mvn test -pl mmx-application -Dtest=IntakeServiceTest`
- [x] 3.2 [backend] Route `RoutedOrderIntake.rejectAtIntake` through `MoneyMarketOrder.rejectAsRoutingFailure` until green.
- [x] 3.3 [backend] Write failing cases in `RemoteRoutedOrderIntakeTest`: each of the following records `ROUTING_FAILURE`:
  - institution not onboarded;
  - a client-side refusal (incl. client enablement);
  - an unresolved `ExternalIdentityGateway` account;
  - a leg-A `RemoteRoutingResponse.Reject`.

  `cd backend && mvn test -pl mmx-application -Dtest=RemoteRoutedOrderIntakeTest`
- [x] 3.4 [backend] Route `RemoteRoutedOrderIntake.rejectAtIntake` and its leg-A reject branch through `rejectAsRoutingFailure` until green.
- [x] 3.5 [backend] Lock `TRADER` at the trader-reject sites. These are characterization assertions, expected green on the first run; report them as "not seen red". Add them to:
  - `OrderLifecycleServiceTest` (desk reject);
  - `RoutedOrderOutcomePropagationServiceTest` (local propagated reject);
  - `ApplyRemoteOrderOutcomeUseCaseTest` (leg-B `REJECTED`).

  `cd backend && mvn test -pl mmx-application -Dtest='OrderLifecycleServiceTest,RoutedOrderOutcomePropagationServiceTest,ApplyRemoteOrderOutcomeUseCaseTest'`

## 4. application: every broken pair is a `RoutedOrderPairIntegrityException` (red-first)

- [x] 4.1 [backend] Write failing cases in `ApplyRemoteOrderOutcomeUseCaseTest`:
  - flip `executed_onCancelled_throwsMismatchedTerminal_doesNotSave` to expect `RoutedOrderPairIntegrityException` (today `InvalidStatusTransitionException`);
  - add `EXECUTED` on a `RECEIVED` client-side order → `RoutedOrderPairIntegrityException`, no save;
  - add `CANCELLED` on a `RECEIVED` order still applies and saves. This is a characterization case and is not seen red.
  - Keep the idempotent no-op cases unchanged.

  `cd backend && mvn test -pl mmx-application -Dtest=ApplyRemoteOrderOutcomeUseCaseTest`
- [x] 4.2 [backend] In `ApplyRemoteOrderOutcomeService`, translate the `InvalidStatusTransitionException` of a terminal apply into `RoutedOrderPairIntegrityException` (no save) until green.

## 5. adapter-in-rest: `rejectionOrigin` on order summary and detail (red-first; needs 1.4, 2.x, 3.x)

- [x] 5.1 [backend] Write failing cases in `OrderRestMapperTest` (`fast`):
  - `toSummary` and `toDetails` carry `rejectionOrigin` for a `ROUTING_FAILURE`-rejected order and for a `TRADER`-rejected order;
  - both leave it `null` for a non-rejected order and for a rejected order whose origin is `null`.

  `cd backend && mvn test -pl mmx-adapter-in-rest -Dtest=OrderRestMapperTest`
- [x] 5.2 [backend] Write a failing case in `OrderRoutingIntakeIntegrationTest` (`integration`, hub deployment with a local TradingClient). After `missingHubCounterpartyAccount_isARoutingFailure_withNoHubSideOrder`:
  - `GET /api/v1/orders/{orderId}` and `GET /api/v1/orders/client?orderType=TERM` return the client-side order with `rejectionOrigin = ROUTING_FAILURE`;
  - a `ROUTED` order's JSON carries `rejectionOrigin: null`.

  `cd backend && mvn test -pl mmx-bootstrap -am -Dtest=OrderRoutingIntakeIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`
- [x] 5.3 [backend] Map `MoneyMarketOrder.getRejectionOrigin()` to the generated `RejectionOrigin` in `OrderRestMapper` (summary and detail) until 5.1 and 5.2 are green.

## 6. adapter-out-messaging: leg-B failure classification and dead-letter recoverer (red-first, no broker)

- [ ] 6.1 [backend] Write failing cases in `RoutingOutcomeConsumerTest`:
  - malformed JSON, a missing required field, or an unknown `outcomeType` throws `MalformedRoutingOutcomeException` (today `IllegalStateException`);
  - a non-matching `originatingLegalEntityCode` is still skipped.

  `cd backend && mvn test -pl mmx-adapter-out-messaging -Dtest=RoutingOutcomeConsumerTest`
- [ ] 6.2 [backend] Add `MalformedRoutingOutcomeException` and throw it from `RoutingOutcomeV1Consumer`'s decode path until green.
- [ ] 6.3 [backend] Write a failing `RoutingOutcomeFailureClassifierTest` (`fast`). The classifier walks the cause chain (e.g. through a `ListenerExecutionFailedException` wrapper), and the handler factory's back-off is checked per class:
  - `RoutedOrderPairIntegrityException` → `PAIR_INTEGRITY`, fixed 1 s back-off, recovered after `consumer-max-attempts` (default 3);
  - `MalformedRoutingOutcomeException` → `MALFORMED_PAYLOAD`, recovered on the first failure with no retry;
  - any other exception (e.g. `DataAccessResourceFailureException`) → exponential back-off from 1 s with multiplier 2, capped at 30 s, which never returns `STOP` and is never recovered.

  `cd backend && mvn test -pl mmx-adapter-out-messaging -Dtest=RoutingOutcomeFailureClassifierTest`
- [ ] 6.4 [backend] Implement `RoutingOutcomeFailureClassifier` and the `DefaultErrorHandler` factory (one back-off function per class) in `mmx-adapter-out-messaging` until green.
- [ ] 6.5 [backend] Write a failing `RoutingOutcomeDeadLetterRecovererTest` (`fast`, mocked `KafkaOperations`, `SimpleMeterRegistry`). Given a failed `ConsumerRecord` and its exception, the recoverer:
  - publishes to the configured topic (e.g. `mmx.routed-order-outcome.LODH.dlq.CGEG`), with the partition chosen by the key rather than copied from the source;
  - keeps the original key and value bytes;
  - adds the diagnostic headers declared in 1.2;
  - logs at ERROR with the source coordinates;
  - increments `mmx.routing.outcome.dead.lettered{failureClass}`.

  Both `failureClass` tags read 0 right after construction.

  `cd backend && mvn test -pl mmx-adapter-out-messaging -Dtest=RoutingOutcomeDeadLetterRecovererTest`
- [ ] 6.6 [backend] Implement the dead-letter recoverer (`DeadLetterPublishingRecoverer` with a destination resolver and a headers function) and its counter until green. Add `io.micrometer:micrometer-core` (Boot-managed version) to `mmx-adapter-out-messaging/pom.xml`.

## 7. adapter-out-messaging + bootstrap: the routing-outcome relay never gives up (red-first)

- [ ] 7.1 [backend] Write failing cases in `RoutingOutcomeRelayWorkerTest` (`fast`, fixed `java.time.Clock`):
  - flip `publish_failure_at_max_attempts_marks_row_failed` into `publish_failure_never_marks_row_failed`: after many more failures than the old limit of 5, the row is `PENDING`, attempts are incremented, and `last_attempt_at` equals the clock's now;
  - a row whose backoff has not elapsed is not published, and no later `PENDING` row is published in that batch;
  - after the backoff elapses, the row is published;
  - the delay is `initial × 2^(attempts−1)`, capped at the maximum.

  `cd backend && mvn test -pl mmx-adapter-out-messaging -Dtest=RoutingOutcomeRelayWorkerTest`
- [ ] 7.2 [backend] Change `RoutingOutcomeRelayWorker` until green:
  - inject `java.time.Clock` (the existing bootstrap `systemUTCClock` bean);
  - replace `max-publish-attempts` with `mmx.routing-outcome.outbox.initial-backoff-ms` (1000) and `max-backoff-ms` (60000);
  - end the batch when the oldest `PENDING` row is not yet due;
  - never set `FAILED`.

  Update the `mmx.routing-outcome.outbox` block in `mmx-bootstrap/src/main/resources/application.yml` to match. Leave the back-office and on-call relays unchanged.

## 8. adapter-out-messaging + adapter-out-persistence: gauges (red-first)

- [ ] 8.1 [backend] Write a failing `RoutingOutcomeOutboxAgeGaugeTest` (`fast`, mocked `SpringDataRoutingOutcomeOutboxRepository`, fixed `Clock`, `SimpleMeterRegistry`). `mmx.routing.outcome.outbox.oldest.unpublished.age` reads:
  - the age of the oldest `PENDING` or `FAILED` row;
  - zero when there is none;
  - and ignores `PUBLISHED` rows.

  `cd backend && mvn test -pl mmx-adapter-out-messaging -Dtest=RoutingOutcomeOutboxAgeGaugeTest`
- [ ] 8.2 [backend] Implement `RoutingOutcomeOutboxAgeGauge` (a Micrometer `MeterBinder`) and `SpringDataRoutingOutcomeOutboxRepository.findFirstByStatusInOrderByCreatedAtAsc` until green.
- [ ] 8.3 [backend] Write a failing `RemoteClientOrderGaugesTest` (`mmx-adapter-out-persistence`, `integration`, H2 + Flyway like `JpaOrderRepositoryTest`, fixed `Clock`, `SimpleMeterRegistry`). Seed client-side orders of the configured own LegalEntities in `RECEIVED`, `ROUTED` and `EXECUTED`, then check:
  - `mmx.routed.client.orders{status}` counts only `RECEIVED` and `ROUTED`;
  - `mmx.routed.client.orders.oldest.age{status}` is `now − min(updated_at)` per status;
  - with no orders, both read zero.

  `cd backend && mvn test -pl mmx-adapter-out-persistence -am -Dtest=RemoteClientOrderGaugesTest -Dsurefire.failIfNoSpecifiedTests=false`
- [ ] 8.4 [backend] Implement `RemoteClientOrderGauges` (a `MeterBinder`) with its own aggregate Spring Data query inside `mmx-adapter-out-persistence` until green. Do not add a method to the `OrderRepository` port (deepening candidate #8). Add `io.micrometer:micrometer-core` to `mmx-adapter-out-persistence/pom.xml`.

## 9. bootstrap: wiring per role, actuator `metrics`, dead-letter e2e, topic provisioning

- [ ] 9.1 [backend] Write a failing case in `CrossOrgHubDeploymentIntegrationTest` (`integration`): `GET /actuator/metrics/mmx.routing.outcome.outbox.oldest.unpublished.age` returns `200`. `cd backend && mvn test -pl mmx-bootstrap -am -Dtest=CrossOrgHubDeploymentIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`
- [ ] 9.2 [backend] Write a failing case in `CrossOrgClientDeploymentIntegrationTest` (`integration`, client role): `GET /actuator/metrics/` returns `200` for:
  - `mmx.routed.client.orders?tag=status:RECEIVED`;
  - `mmx.routed.client.orders.oldest.age?tag=status:ROUTED`;
  - `mmx.routing.outcome.dead.lettered?tag=failureClass:PAIR_INTEGRITY`.

  The test keeps `mmx.cross-org.consumer-enabled=false`, so no Kafka client metric is expected here (see 9.3).

  `cd backend && mvn test -pl mmx-bootstrap -am -Dtest=CrossOrgClientDeploymentIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`
- [ ] 9.3 [backend] Write a failing `RoutingOutcomeDeadLetterE2ETest` (`mmx-bootstrap`, `e2e`, client-role context with Testcontainers Kafka and Postgres). Do not activate `rest-test`, and disable the outbox relays (CLAUDE.md gotcha). Cases:
  - an `EXECUTED` outcome for an unknown `routingId` lands on `mmx.routed-order-outcome.LODH.dlq.CGEG` after 3 attempts, with failure class `PAIR_INTEGRITY` and the diagnostic headers;
  - an undecodable value lands there after 1 attempt with `MALFORMED_PAYLOAD`;
  - a later valid `ACCEPTED` for a seeded `RECEIVED` client-side order is applied, so the consumer advanced;
  - the dead-lettered counter reads 1 per class;
  - the Kafka consumer client metric `kafka.consumer.fetch.manager.records.lag.max` is registered for the routed-order-outcome listener, so the dedicated factory kept Spring Boot's Kafka metrics binding.

  `cd backend && mvn test -pl mmx-bootstrap -am -Dgroups=e2e -Dtest=RoutingOutcomeDeadLetterE2ETest -Dsurefire.failIfNoSpecifiedTests=false`
- [ ] 9.4 [backend] Wire in `CrossOrgRoutingModuleConfiguration` until 9.1–9.3 are green.
  - **Client role:**
    - a dedicated listener container factory for `RoutingOutcomeKafkaListener` (`containerFactory`), built on Spring Boot's auto-configured `ConsumerFactory` so the Kafka client metrics stay bound, using the 6.4 handler and the 6.6 recoverer;
    - the `RemoteClientOrderGauges` bean over `own-legal-entity-codes`;
    - new `CrossOrgRoutingProperties` entries `mmx.cross-org.consumer-max-attempts` (default 3) and `mmx.cross-org.dead-letter-topic`, set in `application-cgeg.yml` (`mmx.routed-order-outcome.LODH.dlq.CGEG`) and kept separate from the leg-A `mmx.cross-org.retry.*` block.
  - **Hub role:** the `RoutingOutcomeOutboxAgeGauge` bean.
  - **Both roles:** set `management.endpoints.web.exposure.include` to `health,info,metrics` in `application.yml`.
- [ ] 9.5 [backend] Provision `mmx.routed-order-outcome.LODH.dlq.CGEG` in `scripts/provision-topics.sh`: consumer-owned, with a CGEG produce + describe ACL and no LODH ACL. Verify by running the script against the dev stack and checking the topic with `rpk topic describe`.

## 10. Docs (ADR, CONTEXT, Serena memory)

- [ ] 10.1 [docs] Extend the existing *Cross-org relaxation* section of `docs/adr/0002-routed-order-is-two-linked-records.md`; do not rewrite it. Add:
  - **Consumer:** a broken pair (missing client, foreign LegalEntity, impossible terminal) gets bounded retry, then a dead-letter to the consumer-owned topic and the counter. A malformed record is dead-lettered at once, and a transient failure is retried and never skipped.
  - **Hub relay:** it retries until published, in creation order. Rows left `FAILED` by the old relay are re-queued manually.
  - **Signals:** they replace "a stuck outbox row triggers an ops alert", and alerting is platform-owned.

  Verify with `scripts/check-doc-refs.sh`.
- [ ] 10.2 [docs] Update `CONTEXT.md`, then run `scripts/check-doc-refs.sh`:
  - under *Cancelled / Rejected*, say the rejection origin is persisted and readable on order summary and detail;
  - add the leg-B dead-letter quarantine (consumer-owned `mmx.routed-order-outcome.{hubOrgCode}.dlq.{consumerOrgCode}`) to the routing terms;
  - fix *RoutingOutcomeV1*: it is published to `mmx.routed-order-outcome.{hubOrgCode}`, and `mmx.cross-org.outcome-topic` is the property name.

  Respect the `_Avoid_` terms.
- [ ] 10.3 [docs] Update the Serena memory `.serena/memories/backend/core.md`, then verify with `scripts/check-doc-refs.sh`. Record:
  - the leg-B listener's own container factory, failure classes and dead-letter topic;
  - that without that factory, Spring Kafka's default skips after 10 zero-delay attempts;
  - that the routing-outcome relay has no `FAILED` state;
  - the meter names;
  - that new Flyway migrations must be copied to the persistence test migrations.

## 11. Final verification (single gate)

- [ ] 11.1 Run full `cd backend && mvn test` — all modules green
- [ ] 11.2 Check spec–code parity and finish:
  - `openspec validate cross-org-routing-hardening --strict` passes;
  - parity is confirmed for:
    - the rejection origin at every reject site, persisted and returned by the 002 summary and detail;
    - consumer failure classes with no silent skip;
    - the relay never marking `FAILED`;
    - the three meter families;
    - contracts 007 and 002 matching the code and `npm run verify:contracts`;
    - the docs;
    - no local-routing regression.
