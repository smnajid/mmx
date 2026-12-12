## Context

**Observed today:**

- **Scope switcher:** `frontend/src/app/core/trader/trader-context.service.ts` hard-codes the held scopes `[LOC·TRADER, PAR·CLIENT_REPRESENTATIVE]`. Nothing writes the `mmx-held-scopes` session key. The contract (`002-trader-orders-views`) has only `POST /api/v1/session/scope` (re-scope); no read of the held scopes exists.
- **Users and scopes:** both deployments' databases carry the same Flyway-seeded users and scopes. `demo-trader` holds LOC·TRADER, PAR·CLIENT_REPRESENTATIVE and CGD·CLIENT_REPRESENTATIVE. `legal_entity.organisation_code` says who owns each entity: LOC and PAR belong to LODH, CGD to CGEG. Each deployment knows its own Organisation: `TenancyModuleConfiguration` exposes an `OrganisationCode` bean from `mmx.organisation.code`, and `LegalEntityRepository.belongsToOrganisation` exists.
- **Default scope:** `ResolveUserScopeService` falls back to `user.getScopes().iterator().next()`, which can be a foreign-Organisation scope, such as LOC·TRADER on CGEG. `ReScopeService` accepts any held scope.
- **Desk reads:** `DeskOrderQueries` covers Trader queues (received, assigned, executed) and `getOrderDetails`, all filtered by the active LegalEntity. Nothing lists a TradingClient's own client-side orders across statuses.
- **Spec–code gap:** the server does **not** enforce "ClientRepresentative blocked from desk" (`user-identity-and-scoping`). Probing CGEG as CGD·CLIENT_REPRESENTATIVE gave:
  - `GET /api/v1/orders/term/received` → **200**;
  - `/term/executed` → **200**;
  - `POST /orders/{id}/assign` → **409** (refused by order state, not by role).

  Only the Angular `traderDeskGuard` gates the desk.

## Goals / Non-Goals

**Goals:**
- The UI offers exactly the scopes the server would accept on this deployment. On CGEG that means CGD·Client rep.
- A ClientRepresentative can list and open its TradingClient's client-side orders read-only, and follow `ROUTED` → `EXECUTED` / `REJECTED`.
- The server is the authority for both: the held-scopes read, and role checks on the client list, desk queues and desk mutations.

**Non-Goals:**
- Real authentication or login (`X-User-Id` stays the identity).
- Push or live updates: the client view refreshes on demand. No SSE or websocket.
- Showing the hub-side order or leg-A/leg-B transport state on the client view. The client-side status is the signal.
- Client-side order actions (cancel or amend from the client view).

## Decisions

### D1: `GET /api/v1/session/scopes` returns held scopes on this Organisation plus the active one

The response is `HeldScopesResponse { heldScopes: [ {legalEntityCode, role} ], activeScope: {legalEntityCode, role} }`, reusing the existing `UserRole` enum and the `ReScopeResponse` shape for each item. A new `ListHeldScopesUseCase` (application) reads `MmxUserRepository`, then filters with `LegalEntityRepository.belongsToOrganisation(code, deploymentOrganisation)`, and resolves the active scope through `ResolveUserScopeUseCase`.

*Alternative:* return all held scopes and let the UI hide foreign ones. Rejected: the server would still accept or default to them, so the UI and server would disagree.

### D2: Session scopes are limited to this deployment's Organisation (resolve, default, re-scope)

A single application helper, an `organisationScopes(user)` filter, feeds three things:

- `ResolveUserScopeService`: the default is the first in-Organisation scope by `(legalEntityCode, role)`; none means unauthorised.
- `ReScopeService`: a foreign-Organisation scope gets the same 403 as an unheld scope (`ScopeNotHeld`).
- `ListHeldScopesUseCase`.

This also removes the "default scope depends on resolution order" gotcha for cross-org deployments.

*Alternative:* filter only the list. Rejected, for the same disagreement reason as D1.

### D3: The client order list is a new query port, not another desk queue

`ClientOrderQueries.listClientOrders(ScopeContext, OrderType, Set<OrderStatus>, page, size)` lives in `mmx-application` `port/in`, implemented by `ClientOrderQueryService`. It:

- requires `scope.role() == CLIENT_REPRESENTATIVE`, otherwise it throws the existing forbidden exception, mapped to 403;
- delegates to a new `OrderRepository.findClientOrders(legalEntityCode, orderType, statuses, page, size)`, which orders by `created_at` desc and is implemented in `mmx-adapter-out-persistence` with a Spring Data paged query.

Results map to the existing `OrderSummaryPage`, so no new summary schema is needed. Endpoint: `GET /api/v1/orders/client?orderType=TERM|ON_CALL&status=…&page&size`, implemented on the existing generated orders API in `mmx-adapter-in-rest`.

*Alternative:* reuse the Trader queue endpoints for client reps. Rejected: they are cohort- and assignment-shaped (near-term window, assigned trader), and the spec keeps them Trader-only.

### D4: Enforce roles server-side on desk queues and desk mutations

This closes the observed gap, because this change rewrites the very requirement that demands it. The rules:

- Desk queue reads (`/orders/{term|oncall}/{received|assigned|executed}`, `/orders/assigned`) and desk mutations (`assign`, `unassign`, `update`, `execute`, `cancel`, `reject`) require `Role.TRADER`; otherwise 403.
- `GET /orders/{orderId}` stays open to both roles and remains entity-scoped.

The check goes in the application layer: `DeskOrderQueries` and the mutation use cases receive `ScopeContext` already, so it is one guard in each service. PM intake (`POST /orders`) is untouched: it isn't session-scoped.

*Alternative:* leave it frontend-only. Rejected: it's a spec violation, and the new client view would otherwise be the only role-checked read.

*Scope note:* if this enforcement is unwanted in this delivery, the tasks in group 4 can be dropped without affecting the rest. The spec scenario "ClientRepresentative blocked from desk" would then remain unenforced, as today.

### D5: Frontend

- **Session scopes:**
  - `SessionApiService.listScopes()` uses generated types.
  - `TraderContextService` drops `DEFAULT_HELD_SCOPES` and gets a `loadScopes()` that sets `heldScopes` and `activeScope` from the server. The `app.ts` shell calls it on start and when the user ID changes (on blur).
  - The existing `mmx-active-scope` mirror stays as a cache, until the first load.
- **Routing:** a `clientRepresentativeGuard` protects `/client/orders`, and a Trader is redirected to the desk. `traderDeskGuard` redirects a client rep to `/client/orders` instead of `/settings`. After a re-scope to CLIENT_REPRESENTATIVE, the app navigates to `/client/orders`.
- **`features/client-orders/client-order-list.component`:**
  - standalone, with signals;
  - ON-CALL / Term tabs and a status `<select>`;
  - reuses the existing order-summary row formatting from the received/executed lists where possible;
  - pagination and a Refresh button;
  - `OrderApiService.listClientOrders`.
- **Order detail:** `order-details` gets a read-only mode when `trader.isClientRepresentative()` that hides every action. The route `/orders/:id` is reachable by both roles, with the back link pointing to `/client/orders` for a client rep.
- **Header:** `app.html` shows `Orders` and `Settings` for a client rep, and `Desk` and `Settings` for a Trader.

### Tests (where they live)

- **`fast`:**
  - `ListHeldScopesServiceTest`, `ResolveUserScopeServiceTest` and `ReScopeServiceTest`, with Organisation-filter cases (`mmx-application`);
  - `ClientOrderQueryServiceTest`;
  - desk role-guard cases in the existing desk service tests;
  - `SessionScopeControllerTest` and `OrderManagementController` client-list tests (`mmx-adapter-in-rest`).
- **`integration`:**
  - `RestSessionScopesIntegrationTest` (LODH profile lists LOC and PAR; a CGEG-style client context lists CGD only);
  - `RestClientOrdersIntegrationTest`: PAR client rep lists PAR's routed order, Trader gets 403, desk queue as client rep gets 403.
- **Persistence:** `JpaOrderRepository` client-orders query test.
- **`e2e`:** extend `CrossOrgOrderFlowE2ETest` to assert that CGEG's `GET /api/v1/orders/client?orderType=TERM` shows `ROUTED`, then `EXECUTED`.
- **Frontend Vitest:** `trader-context.service.spec`, the guard spec, `client-order-list.component.spec`, the order-details read-only spec, and the header spec in `app.spec`.

## Risks / Trade-offs

- [D4 breaks a test or script that reads desk queues under a client scope] → Grep the tests and `scripts/` during apply. Known scripts pin LOC·TRADER on LODH for desk calls.
- [D2 rejects re-scoping to foreign scopes that some test relies on] → `CrossOrgClientDeploymentIntegrationTest` pins CGD on CGEG, and the LODH tests pin LOC and PAR. Integration runs catch stragglers.
- [The client list without an index could be slow] → `money_market_order` is POC-sized. Add an index `(legal_entity_code, order_type, created_at)` only if the persistence test shows a need (no migration is planned).
- [Seeds give every user scopes on both Organisations] → D1/D2 make that harmless. Cleaning the seeds is out of scope.

## Migration Plan

There is no data migration. Deploy the backend first: the new endpoints are additive, while D2 and D4 tighten behaviour. Then deploy the frontend. To roll back, redeploy the previous backend and frontend together.

## Open Questions

- Keep D4 (server-side desk role enforcement) in this delivery? It's included by default; the tasks for it are grouped so they can be dropped.
