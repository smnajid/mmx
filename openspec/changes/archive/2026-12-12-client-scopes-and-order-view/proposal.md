## Why

On the CGEG deployment, an order placed through the PM widget for CGD (201, client-side `ROUTED`) is invisible in the MMX UI, for two reasons:

1. **The scope switcher is hard-coded.** `TraderContextService` always offers LOC · Trader and PAR · Client rep, a demo list for the LODH deployment. CGEG's UI therefore can't select CGD, even though the CGEG database grants `demo-trader` the scope (CGD, ClientRepresentative). No API exposes a user's held scopes.
2. **A ClientRepresentative has no order view.** By spec (`user-identity-and-scoping`, `trader-desk-navigation`) a ClientRepresentative is Settings-only, and the desk queues are Trader-only. A TradingClient therefore can't see its own client-side orders, or follow a routed order's leg-B convergence (`ROUTED` → `EXECUTED` / `REJECTED`).

Related: the server's default scope (when none is active) is the user's first held scope. That can be a LegalEntity of another Organisation, such as LOC · Trader on CGEG. This is the "default scope depends on resolution order" gotcha.

## What Changes

- **Held-scopes read (contract-first, `contracts/002-trader-orders-views`):** add `GET /api/v1/session/scopes`, which returns the user's **held scopes on this deployment's Organisation** and the **active scope**.
- **Session scopes limited to this Organisation:** only scopes on a LegalEntity of this deployment's Organisation can be listed, defaulted to, or re-scoped to. On CGEG the user then holds CGD · Client rep only; on LODH, LOC · Trader and PAR · Client rep.
  - Re-scoping to a held scope of another Organisation is rejected (403), like an unheld scope.
  - **BREAKING** (behavioural): a client that re-scoped a deployment to a foreign-Organisation scope now gets 403. No shipped UI or script does this.
- **Client order view (new, read-only):** add `GET /api/v1/orders/client?orderType=TERM|ON_CALL[&status=…][&page&size]`. For an active **ClientRepresentative** scope, it lists the active TradingClient's own client-side orders, newest first, with an optional status filter. A Trader is refused (403).
  - Order detail (`GET /api/v1/orders/{orderId}`, already entity-scoped) is explicitly readable by a ClientRepresentative for its own orders, read-only. Mutations (assign, unassign, update, execute, cancel, reject) stay Trader-only.
- **UI (`frontend/`):**
  - The shell switcher loads held scopes and the active scope from the server instead of the hard-coded list.
  - A ClientRepresentative gets an **Orders** header entry beside Settings, and lands on it after selecting a client scope. The Orders page has ON-CALL / Term tabs and a status filter. Rows open a read-only order detail.
  - The desk (queues, Desk header entry, trader actions) stays Trader-only.

## Capabilities

### New Capabilities

- `client-order-view`: a ClientRepresentative's read-only list and detail of its TradingClient's client-side orders, at the API and in the UI.

### Modified Capabilities

- `user-identity-and-scoping`:
  - adds the held-scopes read;
  - limits session scopes (listing, default, re-scope) to this deployment's Organisation;
  - changes role-based access, so a ClientRepresentative reaches Settings **and** its read-only client order view, but still no desk.
- `trader-desk-navigation`:
  - the header gains an **Orders** entry for a ClientRepresentative;
  - role-gated routes allow `/client/orders` for a ClientRepresentative only;
  - the scope switcher lists the server-held scopes.

## Impact

- **Contracts:** `contracts/002-trader-orders-views/openapi.yaml` + `api-v1.md` get two GET operations and `HeldScopesResponse`.
- **Backend (hexagonal, Spring Boot 4):**
  - `mmx-application`: a `ListHeldScopesUseCase`, and an Organisation filter in `ResolveUserScopeService` / `ReScopeService` using `LegalEntityRepository.belongsToOrganisation` and the deployment `OrganisationCode`. A `ClientOrderQueries` port and service support the client list.
  - `mmx-adapter-out-persistence`: a paged query by LegalEntity, OrderType and statuses.
  - `mmx-adapter-in-rest`: controller methods on the regenerated APIs.
  - `mmx-bootstrap`: wiring.
  - No `mmx-domain` changes. No Flyway migration (existing tables and indexes).
- **Frontend (Angular 21):**
  - `SessionApiService.listScopes`, and `TraderContextService` hydration;
  - `app.ts` / `app.html` header, plus a client-order route and guard;
  - a new `features/client-orders` list;
  - a read-only mode for `order-details`;
  - regenerated API types.
- **Tests (strict TDD):**
  - red-first `fast` unit tests for the application services and controllers;
  - one `integration` class per new endpoint;
  - Vitest specs for the context service, guard, header and list.
  - The existing `CrossOrgOrderFlowE2ETest` can additionally assert the client view shows `EXECUTED`.
- **Ops / scripts:** scripts and tests that pin a scope with `POST /api/v1/session/scope` still work for same-Organisation scopes. The cross-org scripts already pin CGD on CGEG and LOC on LODH.
