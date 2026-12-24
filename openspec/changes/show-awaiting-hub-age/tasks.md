# Tasks: show-awaiting-hub-age

## 1. Contract first

- [x] 1.1 **[contract]** Add `awaitingHubSince` (`date-time`, nullable, omit-null) and `hubResponseOverdueAfter` (`string`, nullable, omit-null) to `OrderSummaryResponse` and `OrderDetailsResponse` in `contracts/002-trader-orders-views/openapi.yaml`, with the client-side-only descriptions from `design.md`
- [x] 1.2 **[contract]** Mirror both fields, and the "client-side orders only, set and absent together" rule, in `contracts/002-trader-orders-views/api-v1.md`
- [x] 1.3 **[adapter-in-rest]** Regenerate and compile: `cd backend && mvn -q -pl mmx-adapter-in-rest -am compile -DskipTests`

## 2. Domain — when an order is awaiting the hub

- [x] 2.1 **[domain]** Write failing `MoneyMarketOrderAwaitingHubTest` in `mmx-domain`: `awaitingHubSince()` returns `createdAt` for a client-side order in `RECEIVED` (routing id assigned, leg A silent) and in `ROUTED`; empty for `EXECUTED`, `ACCOUNTED`, `REJECTED`, `CANCELLED`, for a hub-side order (`originatingLegalEntityCode` set) in `RECEIVED`, and for a native order with no routing id. Command: `mvn test -pl mmx-domain -Dtest=MoneyMarketOrderAwaitingHubTest`
- [x] 2.2 **[domain]** Add `Optional<Instant> awaitingHubSince()` to `MoneyMarketOrder`, derived from `isRoutedClientSide()` and `status`, taking no `Clock` and reading no configuration, until green

## 3. Application — the threshold

- [x] 3.1 **[application]** Write failing `HubResponsePolicyServiceTest` in `mmx-application`: `overdueAfter(RECEIVED)` and `overdueAfter(ROUTED)` return their configured durations; every other `OrderStatus` returns empty. Command: `mvn test -pl mmx-application -Dtest=HubResponsePolicyServiceTest`
- [x] 3.2 **[application]** Add `HubResponsePolicyQuery` to `port/in`, the `HubResponseThresholds(Duration received, Duration routed)` record, and `HubResponsePolicyService`, until green

## 4. REST adapter — populate the fields

- [x] 4.1 **[adapter-in-rest]** Write failing cases in `OrderRestMapperTest`: an awaiting client-side order maps both fields together (`awaitingHubSince` = `createdAt`, `hubResponseOverdueAfter` = the status threshold); a hub-side `RECEIVED` order and an `EXECUTED` client-side order map **both as null**. Command: `mvn test -pl mmx-adapter-in-rest -am -Dtest=OrderRestMapperTest -Dsurefire.failIfNoSpecifiedTests=false -DskipOpenApiGenerate=true` (`-am` is required: the `~/.m2` jars predate this change)
- [x] 4.2 **[adapter-in-rest]** Inject `HubResponsePolicyQuery` into `OrderRestMapper` and set both fields from `order.awaitingHubSince()` in `toSummary` and `toDetails`, until green — the mapper must depend only on `application.port.in`. `OrderRestMapper` has a no-arg constructor today, so the five other tests that call `new OrderRestMapper()` (`OrderUpdateControllerTest`, `OrderAssignmentControllerTest`, `OrderManagementControllerTest`, `OrderLifecycleControllerTest`, `OrderExecutionControllerTest`) must pass a fixed-threshold stub in the same step, or the module's test sources stop compiling

- [x] 4.3 **[adapter-in-rest]** _(added after the fact: this shipped without a task)_ Write a failing serialization test, then add `AwaitingHubJsonConfiguration` — a Jackson mix-in declaring `NON_NULL` on the two getters — because the contract's `x-field-extra-annotation` lands on the private field while the generator also puts `@JsonInclude(USE_DEFAULTS)` on the getter, which wins, so both fields serialized as explicit `null`. Scoped to these two properties only; every other nullable field keeps its `null`. Command: `mvn test -pl mmx-adapter-in-rest -am -Dtest=OrderResponseJsonInclusionTest -Dsurefire.failIfNoSpecifiedTests=false -DskipOpenApiGenerate=true`

## 5. Bootstrap — wiring and defaults

- [x] 5.1 **[bootstrap]** Add the `mmx.routing.awaiting-hub.received-overdue-after: PT5M` / `routed-overdue-after: PT4H` defaults to `application.yml`, a `@ConfigurationProperties` record binding them, and the `HubResponsePolicyQuery` bean in `OrderRoutingModuleConfiguration`; `OrderRestMapper` is `@Component`-scanned, so constructor injection picks the bean up
- [x] 5.2 **[bootstrap]** _(verified green in CI: RestClientOrdersIntegrationTest 6 tests, 0 failures)_ Extend `RestClientOrdersIntegrationTest` (`mmx-bootstrap` `rest/`, `rest-test` profile, PAR→LOC local routing): `GET /api/v1/orders/client` returns both fields on a `ROUTED` order and neither on an `EXECUTED` one, and a desk queue response carries neither. Tagged `integration` — **do not run it in a cloud session**; CI is the authority (`docs/agents/remote-delivery.md`)
- [x] 5.3 **[bootstrap]** Confirm the architecture rules still hold: `mvn test -pl mmx-bootstrap -am -Dtest=HexagonalArchitectureTest -Dsurefire.failIfNoSpecifiedTests=false`

## 6. Frontend — the wait, ticking

- [x] 6.1 **[frontend]** Regenerate the API types: `cd frontend && npm run generate:api` (never hand-edit `core/api/generated/`)
- [x] 6.2 **[frontend]** Write failing `core/models/awaiting-hub.spec.ts`: `formatWait` renders seconds, minutes and hours ("38s", "47m", "2h 14m"); `isOverdue` parses `PT5M` / `PT4H` and is false exactly at the boundary, true past it. Command: `npx ng test frontend --watch=false --include='src/app/core/models/awaiting-hub.spec.ts'`
- [x] 6.3 **[frontend]** Add `core/models/awaiting-hub.ts` with those two pure functions, until green
- [x] 6.4 **[frontend]** Write failing cases in `client-order-list.component.spec.ts`: a `ROUTED` row within threshold shows its elapsed wait and no overdue marker; past threshold it shows the marker; an `EXECUTED` row and a row without `awaitingHubSince` show no wait. Command: `npx ng test frontend --watch=false --include='src/app/features/client-orders/client-order-list.component.spec.ts'`
- [x] 6.5 **[frontend]** Add the **Awaiting hub** column to `client-order-list.component.ts` with one 30s `signal` ticker for the whole table, cleaned up on destroy, and a text overdue marker (not colour alone), until green
- [x] 6.6 **[frontend]** Write failing cases in `order-details.component.spec.ts`: a ClientRepresentative sees the "Awaiting hub" entry for a `ROUTED` order and not for an `EXECUTED` one; a Trader never sees it. Command: `npx ng test frontend --watch=false --include='src/app/features/order-details/order-details.component.spec.ts'`
- [x] 6.7 **[frontend]** Add the entry to `order-details.component.ts`, gated by `isClientRepresentative()`, until green

## 7. Docs

- [x] 7.1 **[docs]** Add an **Awaiting the hub** entry to `CONTEXT.md` under *Order routing*, defining the two awaiting statuses and stating that overdue is presentational only, and extend the **Client order view** entry with the wait column
- [x] 7.2 **[docs]** Note the two threshold properties in the relevant Serena memory (`mem:backend/core`) as a gotcha: the thresholds are deployment properties, not reference data

## 8. Final verification

- [x] 8.1 Run full `cd backend && mvn test` — all modules green
- [x] 8.2 Run `npm run test` in `frontend/` — green
- [x] 8.3 `npm run verify:contracts` and `openspec validate --all --strict` — green
