## 1. Contract (contract-first)

- [x] 1.1 Add `GET /api/v1/session/scopes` (`listHeldScopes`, response `HeldScopesResponse { heldScopes[], activeScope }`, 403 for an unknown user, as the user-scope filter does on every session-scoped operation) and `GET /api/v1/orders/client` (`listClientOrders`; query: required `orderType`, repeatable `status`, `page`, `size`; returns `OrderSummaryPage`; 403 for a Trader) to `contracts/002-trader-orders-views/openapi.yaml`. Also document 403 on the desk queue and desk mutation operations (design D4).
- [x] 1.2 Mirror the new operations, the Organisation-scoped held scopes rule and the desk 403s in `contracts/002-trader-orders-views/api-v1.md`
- [x] 1.3 Regenerate the server stubs: `cd backend && mvn -q -pl mmx-adapter-in-rest -am compile -DskipTests` (a compile failure in the controllers is expected until groups 3–5)
- [x] 1.4 Regenerate the frontend types: `cd frontend && npm run generate:api`

## 2. Session scopes limited to the Organisation (application)

- [x] 2.1 Write failing `ResolveUserScopeServiceTest` and `ReScopeServiceTest` cases (in-memory `MmxUserRepository` / `LegalEntityRepository` fakes):
  - the default is the first in-Organisation scope;
  - a user with only foreign scopes is unauthorised;
  - re-scope to a held foreign-Organisation scope is rejected and the active scope is unchanged.

  Command: `cd backend && mvn test -pl mmx-application -Dtest='ResolveUserScopeServiceTest,ReScopeServiceTest'`
- [x] 2.2 Implement the shared Organisation scope filter and apply it in `ResolveUserScopeService` and `ReScopeService` (constructor takes the deployment `OrganisationCode` and `LegalEntityRepository`) until green
- [x] 2.3 Write failing `ListHeldScopesServiceTest` (CGEG lists only CGD·CLIENT_REPRESENTATIVE; LODH lists LOC·TRADER and PAR·CLIENT_REPRESENTATIVE in order; the active scope is resolved; unknown user is unauthorised). Command: `cd backend && mvn test -pl mmx-application -Dtest=ListHeldScopesServiceTest`
- [x] 2.4 Implement `ListHeldScopesUseCase` (`port/in`) and `ListHeldScopesService` until green

## 3. Client order list (application + persistence)

- [x] 3.1 Write failing `ClientOrderQueryServiceTest`:
  - a ClientRepresentative gets its own LegalEntity's orders of the given type;
  - the status filter is applied, and an empty filter means all statuses;
  - a Trader gets the forbidden exception.

  Command: `cd backend && mvn test -pl mmx-application -Dtest=ClientOrderQueryServiceTest`
- [x] 3.2 Implement the `ClientOrderQueries` port, `ClientOrderQueryService` and the `OrderRepository.findClientOrders` out-port method (plus the in-memory fake) until green
- [x] 3.3 Write a failing persistence test for `findClientOrders` (LegalEntity isolation, order type, status filter, `created_at` desc, paging). Command: `cd backend && mvn test -pl mmx-adapter-out-persistence -am -Dtest='JpaOrderRepository*Test'`
- [x] 3.4 Implement the Spring Data paged query in `mmx-adapter-out-persistence` until green

## 4. Server-side desk role enforcement (design D4; droppable as a group)

- [x] 4.1 Write failing application tests: `DeskOrderQueries` queue reads, and the assign/unassign/execute/cancel/reject use cases, reject a `CLIENT_REPRESENTATIVE` scope with the forbidden exception, while `getOrderDetails` stays allowed. Command: `cd backend && mvn test -pl mmx-application -Dtest='DeskOrderQueryServiceTest,*AssignmentServiceTest,*ExecuteOrderServiceTest'` (adjust to the actual service test class names found)
- [x] 4.2 Add the Trader-role guard to those services until green

## 5. REST (adapter-in-rest) and wiring (bootstrap)

- [x] 5.1 Write failing `SessionScopeControllerTest` (`GET /session/scopes` maps held and active scopes) and `OrderManagementController` client-list tests (query mapping including repeated `status`; 403 mapping for a Trader). Command: `cd backend && mvn test -pl mmx-adapter-in-rest -Dtest='SessionScopeControllerTest,OrderManagementControllerTest'`
- [x] 5.2 Implement `listHeldScopes` and `listClientOrders` in the controllers until green
- [x] 5.3 Wire `ListHeldScopesService` and `ClientOrderQueryService` (and the new constructor arguments from 2.2) in the `mmx-bootstrap` module configurations; compile gate: `cd backend && mvn -q -pl mmx-bootstrap -am compile -DskipTests`
- [x] 5.4 Write failing `RestSessionScopesIntegrationTest`:
  - the LODH context lists LOC·TRADER and PAR·CLIENT_REPRESENTATIVE;
  - re-scoping to CGD on LODH gets 403.

  Command: `cd backend && mvn test -pl mmx-bootstrap -am -Dtest=RestSessionScopesIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`. Then make it green.
- [x] 5.5 Write failing `RestClientOrdersIntegrationTest`:
  - a PAR client rep lists PAR's routed Term order;
  - the status filter works;
  - a LOC Trader gets 403;
  - a PAR client rep gets 403 on `/orders/term/received` and on `/orders/{id}/execute`, but 200 on `/orders/{id}` for its own order.

  Command: `cd backend && mvn test -pl mmx-bootstrap -am -Dtest=RestClientOrdersIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`. Then make it green.
- [x] 5.6 Extend `CrossOrgClientDeploymentIntegrationTest`: the CGEG context's `GET /session/scopes` lists only CGD·CLIENT_REPRESENTATIVE. Command: `cd backend && mvn test -pl mmx-bootstrap -am -Dtest=CrossOrgClientDeploymentIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`
- [x] 5.7 Extend `CrossOrgOrderFlowE2ETest`: CGEG's `GET /api/v1/orders/client?orderType=TERM` shows the order `ROUTED` after intake and `EXECUTED` after leg B. Command: `cd backend && mvn test -pl mmx-bootstrap -am -Dtest=CrossOrgOrderFlowE2ETest -Dsurefire.failIfNoSpecifiedTests=false`

## 6. Frontend (`frontend/`)

- [x] 6.1 Write a failing `session-api.service.spec.ts` case for `listScopes()`. Then implement `SessionApiService.listScopes()` with the generated types.
- [x] 6.2 Write failing `trader-context.service.spec.ts` cases:
  - no hard-coded defaults;
  - `loadScopes()` sets `heldScopes` and `activeScope` from the server;
  - a failed load keeps the last list.

  Then implement them in `TraderContextService` (remove `DEFAULT_HELD_SCOPES`).
- [x] 6.3 Write failing guard specs:
  - `traderDeskGuard` redirects a client rep to `/client/orders`;
  - a new `clientRepresentativeGuard` redirects a Trader to the desk.

  Then implement them, and add the `/client/orders` route in `app.routes.ts`.
- [x] 6.4 Write failing `app.spec.ts` header and switcher cases:
  - a client rep sees Orders and Settings, and no Desk;
  - the switcher lists the loaded scopes;
  - switching to a client scope navigates to `/client/orders`.

  Then implement them in `app.ts` / `app.html` (load scopes on start and on user change).
- [x] 6.5 Write a failing `client-order-list.component.spec.ts`:
  - ON-CALL / Term tabs;
  - the status filter is passed to the API;
  - rows render status, executed rate and rejection reason;
  - Refresh re-reads;
  - a row opens `/orders/:id`.

  Then implement `features/client-orders/client-order-list.component` and `OrderApiService.listClientOrders`.
- [x] 6.6 Write a failing `order-details.component.spec.ts` case: a client rep sees no trader actions, and the back link goes to `/client/orders`. Then implement the read-only mode.
- [x] 6.7 `cd frontend && npm run typecheck`

## 7. Docs and memories (SDD parity)

- [x] 7.1 Update `CONTEXT.md` if new terms are introduced (client order view), `docs/agents/codebase-map.md` (new endpoints, `features/client-orders`, guards), and remove the "Desk/settings default scope depends on resolution order" gotcha from `CLAUDE.md` if D2 resolves it
- [x] 7.2 Update the Serena memories `mem:backend/core` (Organisation-scoped session scopes, desk role guard) and `mem:frontend/core` (server-loaded scope switcher, client order view)

## 8. Final verification

- [x] 8.1 Run full `cd backend && mvn test` — all modules green
- [x] 8.2 Run `npm run test` in `frontend/` — green
- [x] 8.3 Run `openspec validate client-scopes-and-order-view` and `cd frontend && npm run verify:contracts`
- [x] 8.4 Manual check on the cross-org stack: the CGEG UI (`:4201`) offers only `CGD · Client rep`; its Orders page lists the widget order as `ROUTED`, then `EXECUTED` after LODH executes it on `:4200`
