# Backend core (Java / hexagonal)

## Modules (dependency inward-only, ArchUnit-enforced)
```
mmx-bootstrap → {adapter-in-rest, adapter-out-persistence, adapter-out-messaging, adapter-out-integration} → mmx-application → mmx-domain
```
- `mmx-domain` — entities, enums, policies, domain exceptions (`MoneyMarketOrder`, `Institution`, `ClientEnablement`/`EffectiveEnablement`, `OnCallRateSegment`, `TermRate`, `UserScope`, `DelegatedGrantKey`, `GlobalAccount`, `RoutedOrderLink`). No framework deps (Tier-1 rule).
- `mmx-application` — use cases `port/in`, ports `port/out`, services, commands. **Entry point for business logic — prefer over adapters.**
- `mmx-adapter-in-rest` — thin controllers implementing generated `*Api` interfaces; `GlobalExceptionHandler`; mappers. No business rules.
- `mmx-adapter-out-persistence` — JPA entities, Spring Data repos, `Jpa*Repository` adapters, `RequestScopeContextProvider`, Flyway-backed tables.
- `mmx-adapter-out-messaging` — outbox + handoff relay workers (back-office async publish, Kafka); institution export relay (`InstitutionExportRelayWorker` → `mmx.institution.{legalEntityCode}`).
- `mmx-adapter-out-integration` — `UuidReferenceGenerator`, external stubs.
- `mmx-bootstrap` — `*ModuleConfiguration` wiring, transactional use-case wrappers, `application.yml`, Flyway migrations.

Package root: `com.mmx.order` in ALL modules.

## Architecture tests (executable rules)
- Shared rule defs: `ArchitectureRules` in `mmx-domain/src/test/java/com/mmx/order/architecture/`.
- `DomainArchitectureTest` (mmx-domain, fast), `HexagonalArchitectureTest` (mmx-bootstrap, `@Tag("architecture")`).
- Tier 2: REST adapters must depend on `application.port.in` (not `.service`) and `application.exception` (not nested service exceptions). Generated `adapter.in.rest.generated` excluded from caller rules.

## Key controllers (`mmx-adapter-in-rest`)
`OrderIntakeController` (POST /api/v1/orders, PM intake with `legalEntityCode` in body), `OrderManagementController`, `SessionScopeController` (POST /api/v1/session/scope, GET /api/v1/session/scopes), `OrderCreationOptionsController`, `CurrencySettingsController` (003), `InstitutionSettingsController` (004), `TermRateSettingsController` (005), `DelegatedGrantsController` (006), `OnCallRateTraderController`, `GlobalAccountsController` (**no contract yet — POC surface**), `OnCallRateConfirmationCallbackController`, `BackOfficeAccountingCallbackController`. Contract folder 002 is primary for orders/session/on-call rates.

## Identity & tenancy
- `X-User-Id` header on trader/settings requests (MMXUser umbrella identity, replaced legacy `X-Trader-Id`).
- Active `(LegalEntity, role)` scope is session state: `ResolveUserScopeService`, `ReScopeService`, port `ScopeContextProvider`; `TraderContextService` on hub desk. Server never accepts free per-request entity choice.
- Scopes are Organisation-filtered via package-private `OrganisationScopes` (used by `ResolveUserScopeService`, `ReScopeService`, `ListHeldScopesService`): default = first in-Org scope by (legalEntityCode, role), none → unauthorised; re-scope to a foreign-Org scope → `UnauthorizedUserException` → 403. Unknown user on session endpoints → 403 (`UserScopeFilter`).
- Package-private `DeskRoleGuard` enforces Trader on desk queue reads + assign/unassign/execute/cancel/reject; mutation services read the active scope via `ScopeContextProvider` (last ctor arg). `getOrderDetails` open to both roles. Forbidden = `UnauthorizedUserException` → 403 `UNAUTHORIZED_TRADER`.
- Client rep order view: `GET /api/v1/orders/client` → `ClientOrderQueryService` (`ClientOrderQueries`), `OrderRepository.findClientOrders` (paged, created_at desc); `OrderSummaryResponse` has optional `executedRate`, `rejectionReason`.
- PM intake is the exception: `legalEntityCode` required in intake body (PM authenticated at org level).

## Persistence
- Flyway: `mmx-bootstrap/src/main/resources/db/migration/V*.sql` (V1–V4 orders/audit, V7–V8 handoff+outbox, V9–V12 currency/institution/term_rate, V13–V14 on-call segments, V18 tenancy tables `organisation`/`legal_entity`/`mmx_user`, V20 delegated grants, V21 routing columns, V22 `global_account`, V25 routing-outcome outbox, V27 institution counterparty accounts/`version` + order account snapshots + `client_institution_enablement` + `institution_export_outbox` (drops the V20 hub-link FKs: a remote client holds no hub rows), V26 cross-org demo topology seed (CGD@CGEG → LOC@LODH, ON CONFLICT DO NOTHING — hub needs CGD registered for leg-A membership; client needs the LOC row for the connectedHub FK), V30 `routed_order_decision` (hub's accept/refusal per routed order).
- Adapters: `Jpa*Repository` implementing `port/out`.

## Test placement
- domain/application unit tests with in-memory fakes (`fast`); REST integration in `mmx-bootstrap/src/test/` (`*RestApiIntegrationTest`, `integration`); Kafka e2e under `mmx-bootstrap/src/test/java/com/mmx/order/e2e/`; ArchUnit `architecture`.

## Routing touchpoints
`IntakeService`, `RoutedOrderIntake` (local), `RemoteRoutedOrderIntake` (client side of leg A), `AcceptRoutedHubOrderService` (hub side), `RoutedOrderLink`, `HubLocalityResolver`, `AcceptRoutedHubOrderUseCase`, `ApplyRemoteOrderOutcomeUseCase`, ports `ExternalIdentityGateway`, `RemoteRoutingGateway` (`ResilientRemoteRoutingGateway` = circuit breaker + ops signal at each reopening, no retry), `GlobalAccountDirectory`. Invariants: silence is never terminal; routing id deterministic from client-side order id; hub dedupes on `(originatingLegalEntityCode, routingId)`.

## Institutions: onboarded, closed to new business, accounts
- One `Institution` aggregate: hub-native (no link) or client-onboarded (`HubInstitutionLink` to `(hubLE, hubCode)`, display name frozen "{hub name} via {hubLE}"). `ThinProxyInstitution` is gone; "proxy" must not reappear in code/UI/errors.
- Every deployment's `InstitutionRepository` is local JPA — the remote (cross-Org) client STORES its onboarded institutions. Only grants/currencies/rates stay live hub reads; hub display names come via `HubInstitutionCatalog` (remote on CGEG, in-process otherwise).
- `active=false` == **closed to new business** (hub: deactivated; client: offboarded). Operation-aware: `NewBusinessPolicy` refuses SUBSCRIPTION/INCREASE only; DECREASE/REDEMPTION pass even on a revoked grant (`DelegatedGrantDirectory.resolve*(…, op)` default methods). Single rule entry point: `OrderAgainstInstitutionPolicy.refusal(...)` / `validateExecute` — reuse it, don't re-implement at a call site.
- Counterparty account for the OrderType is required on every operation (client and hub side); snapshot stamped at execute (`counterparty_account`), client's copied to the hub-side order at routing (`client_counterparty_account`).
- Client enablement is stored per `(institution, currency)` and intersected with the grant at read time (never pruned). Remote client checks only its half; the hub's leg-A grant check is the other half.
- A propagated client-side execution keeps the client's own onboarded institution code (not the hub code) — lifecycle match depends on it.
- Settings mutations write the export outbox in the same tx (`Propagation.MANDATORY` adapter) — call through the `Transactional*UseCase` beans.

## Hub-pair locality dispatch (terminal transitions)
- `RoutedPairLocalityResolver` (port `application/port/out`; bean in `OrderModuleConfiguration` = originating LE's org == deployment org, unregistered LE → REMOTE).
- Hub-side execute/cancel/reject: REMOTE pair → `RoutingOutcomeOutbox.schedule*` leg-B row ONLY (no client-side lookup — spec `order-routing` §Remote outcome propagation); LOCAL pair → `RoutedOrderOutcomePropagationService` unchanged (throw-and-rollback on broken pair).
- Remote pair's `OrderExecutedV1` carries `routingId` + `originatingLegalEntityCode` only; client fields omitted (`OrderExecutedV1PayloadMapper` null-guards — schema marks them optional; BO correlates on the pair).

## Role-scoped deployment gotchas
- `role=hub` context needs `java.time.Clock` + `RoutingOutcomeOutbox` beans — both unconditional in `CrossOrgRoutingModuleConfiguration` (lifecycle services take the port on every deployment; `RoutingOutcomeRelayWorker` stays hub-only).
- `rest-test` profile seeders are hub-shaped `ApplicationRunner`s that run at context startup → client-role context tests must NOT activate `rest-test`; datasource from `SharedPostgresTestBase` dynamic props + disable `mmx.backoffice.outbox.relay-enabled` / `mmx.oncall.outbox.relay-enabled` / `mmx.institution.outbox.relay-enabled` / `mmx.leg-a.outbox.relay-enabled` (else relay polls race the Flyway clean+migrate).
- Default scope is deterministic (first in-Org scope by legalEntityCode, role; e.g. `demo-trader` → LOC·TRADER on LODH, CGD·CLIENT_REPRESENTATIVE on CGEG) — scripts/tests needing a different scope must still pin it via `POST /api/v1/session/scope`.

## Cross-org local dev stack
`./mmx-cross-org-start.sh` boots BOTH deployments: LODH hub :8080 (DB `mmx`, profile `application-lodh.yml`) + CGEG client :8082 (DB `mmx_cgeg`, profile `application-cgeg.yml`, `reference-data-remote: true` — grants/rates read live from the hub; onboarded institutions stored locally) + identity stub :8090 (`scripts/identity-stub.py`). `--frontend` adds LODH UI :4200 + CGEG UI :4201 (`proxy-cgeg.conf.json`). Verify with `./scripts/cross-org-smoke.sh` (idempotent; exercises grant + LOC accounts → CGD onboarding with accounts + client enablement → intake on the onboarded code/leg A → hub execute → leg B EXECUTED). Docker Hub may 429 on `redpandadata/console`; `docker compose up -d postgres redpanda` is enough for the backends. The CGEG order-creation widget (`http://localhost:4201/dev/widget-playground`, legal entity `CGD`) lists only what the hub has rates for: options come from the remote `RemoteTermRateRepository` / `RemoteOnCallRateRepository` over LODH's grant-scoped `/cross-org/reference/term-rates/latest` and `/oncall-segments`. An unreachable hub gives `503` (never an empty list); an empty currency list means LODH answered but CGD has no effective enablement with a hub rate. `CrossOrgOrderFlowE2ETest` (e2e) boots LODH + CGEG as two `SpringApplicationBuilder` contexts in one JVM; deployment properties must be passed as `--` command-line args (builder `.properties()` are defaults and lose to `application.yml`'s port 8080 / `mmx` DB), each on its own `CREATE DATABASE` in the shared Postgres container. Trader order summaries have no routing-correlation field, so match a routed hub order by portfolio + amount + value date. Generated cross-org enums (`TenorCode`, `NoticePeriodCode`) need String converters in `ApiEnumConverterConfiguration` when used as query params.

## Leg-B consumer error handling and hub relay (cross-org-routing-hardening)
- Client Leg-B listener has its own container factory with a `DefaultErrorHandler`: PAIR_INTEGRITY (dead-letter after `mmx.cross-org.consumer-max-attempts`, default 3), MALFORMED_PAYLOAD (first failure; includes null/tombstone), TRANSIENT (exp backoff 1 s to 30 s, unbounded, never skipped). DLQ `mmx.routed-order-outcome.{hubOrgCode}.dlq.{consumerOrgCode}` (`mmx.cross-org.dead-letter-topic`); one ERROR line, never payload/reason. Classes: `RoutingOutcomeFailureClassifier`, `RoutingOutcomeDeadLetterRecoverer`.
- Spring Kafka pitfall: without a custom factory the default is 10 zero-delay attempts then log-and-skip (the original bug). `FailedRecordTracker` decides "no retries" from the handler's constructor BackOff and then ignores the per-record back-off function, so the handler's default BackOff must be the transient (unbounded) one. Also call `setClassifications(Map.of(), true)` or Spring's built-in "fatal" exceptions are recovered immediately, bypassing the classifier.
- Hub routing-outcome relay never marks rows FAILED: capped backoff from `publish_attempts`/`last_attempt_at` (`mmx.routing-outcome.outbox.initial-backoff-ms` 1000, `max-backoff-ms` 60000; `max-publish-attempts` removed for this relay only), head-of-line ordering, WARN per failed publish. Back-office and on-call relays unchanged. Legacy FAILED rows are re-queued manually.
- `rejectionOrigin` (`TRADER` | `ROUTING_FAILURE`) is persisted (V28, nullable; historical rows null) and always present (null allowed) on 002 order summary/detail. The generator emits nulls, so don't rely on "omitted when null".
- New Flyway migrations must also be copied into `backend/mmx-adapter-out-persistence/src/test/resources/db/migration` (persistence tests run H2 on that copy). Tables proved only on PostgreSQL from bootstrap (e.g. V30) are not copied.
- Leg A is save-first: client order (RECEIVED + routingId) and request (`leg_a_request_outbox`, V29) commit together, then one synchronous send (`LegAHandshake`). `LegAResendRelay` → `ResendLegAUseCase` resends without limit after 15, 30, then 60 s. An answer applies only while the order is RECEIVED (locked read `findByIdForUpdate`), so leg B wins.
- Config: `mmx.leg-a.outbox.{relay-enabled=true,initial-backoff-ms=15000,max-backoff-ms=60000,poll-interval-ms=1000}`; `mmx.cross-org.circuit.{failure-threshold,recovery-duration-ms}` (replaced `mmx.cross-org.retry.*`; a client deployment without the `circuit` block does not start).
- `spring.jpa.open-in-view: false` is needed for correctness: with a request-wide session, a late accept overwrote a leg-B EXECUTED with ROUTED (and a pooled connection stayed held during the hub call).
- `spring.task.scheduling.pool.size: 5` = one thread per `@Scheduled` relay; raise it with a new relay.
- Application services open intake transactions through `UnitOfWork` (`TransactionTemplateUnitOfWork`; nested calls join), with no HTTP call inside the remote path's units; `TransactionalIntakeUseCase` is gone.
- A use case that calls a `Propagation.MANDATORY` outbox adapter without opening a `UnitOfWork` itself needs a `Transactional*UseCase` wrapper, even when it is built in a `@Bean` method (e.g. hub-only `CrossOrgRoutingModuleConfiguration`), not only under the `@Service @Primary` convention; `AcceptRoutedHubOrderUseCase` escaped this until `TransactionalAcceptRoutedHubOrderUseCase`.
- Hub leg A keeps one decision per routed order (`RoutedOrderDecisions` / `JpaRoutedOrderDecisions`, `MANDATORY`, hub only). An existing hub-side order answers accept first; otherwise the request is evaluated and `INSERT … ON CONFLICT DO NOTHING` decides, BEFORE the order is saved. Don't replace it with catching the unique violation: by then the transaction is rollback-only and the loser gets a 500. Only 200/422 are decisions. The order's unique index is a last safeguard; `DuplicateRoutedHubOrderException` is not caught.
- Leg B (`ApplyRemoteOrderOutcomeService`) reads, checks and saves in one `UnitOfWork` via `findRoutedClientOrderByRoutingIdForUpdate`. The locked read must be the FIRST read of the order in the transaction: after an unlocked find, Hibernate returns the entity it already holds, with the old status. `ACCEPTED` on an order refused by routing (origin not `TRADER`) only emits `OperationalSignalPort.emitAcceptedForRefusedOrder` (WARN).

## Awaiting-hub wait (client-side orders, show-awaiting-hub-age)
- `MoneyMarketOrder.awaitingHubSince()` (routed client-side + RECEIVED/ROUTED, = `createdAt`, no migration) + `HubResponsePolicyQuery.overdueAfter(status)` feed `awaitingHubSince` / `hubResponseOverdueAfter` on 002 summary/detail. Overdue is presentational only: nothing transitions, scans, retries or emits.
- Thresholds are deployment config, not reference data: `mmx.routing.awaiting-hub.{received,routed}-overdue-after` (PT5M / PT4H). Don't move them under `mmx.cross-org.*`: the wait exists for local same-Organisation routing too.
- Generator gotcha: `x-field-extra-annotation` with `@JsonInclude(NON_NULL)` does NOT omit a null field. It lands on the private field, but the generator also puts `@JsonInclude(USE_DEFAULTS)` on the getter, which wins. Use a Jackson mix-in on the getter (`mmx-adapter-in-rest/.../rest/config/AwaitingHubJsonConfiguration`).
- Only a test over serialized JSON catches this (`OrderResponseJsonInclusionTest`); a mapper test asserts on object fields and is blind to serialization.
- Known drift (don't "fix" the payloads; separate decision): `counterparty`, `institutionCode`, `handoffStatus` claim omit-null in 002 `openapi.yaml` / `api-v1.md` but serialize as `null`. `handoffStatus` has no annotation at all: its extension sits beside a `$ref`, so the generator drops it.
