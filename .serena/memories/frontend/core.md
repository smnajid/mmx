# Frontend core (Angular 21)

## Routes (`src/app/app.routes.ts`)
- `/oncall/{received|assigned|executed}` and `/term/{…}` — desk queues; default entry `/oncall/received`; guarded by `traderDeskGuard` (client rep → `/client/orders`). Features: `features/oncall-orders/`, `features/term-orders/`, shared `assigned-orders/`, `received-orders/`.
- `/client/orders` — `features/client-orders/client-order-list.component` (ClientRepresentative: tabs, status filter, paging, Refresh); `clientRepresentativeGuard` sends a Trader to the desk.
- `/orders/:id` — `features/order-details/` (optional `?ws=&queue=` for desk highlight/back; read-only for client rep, back link `/client/orders`).
- `/settings/*` — `features/settings/settings-shell` + children (`currency-settings`, `institution-settings`, `term-rate-settings`, `oncall-rate-settings`, `delegated-grants`, `global-accounts`); desk nav hidden on settings routes.
- `/dev/widget-playground` — dev-only widget harness (`isDevMode()`).

## App shell
`src/app/app.ts` — desk nav, session user picker, scope switcher (`SessionApiService` + `TraderContextService`). Header: Desk+Settings (Trader) vs Orders+Settings (client rep). `TraderContextService.loadScopes()` loads held scopes from `GET /api/v1/session/scopes` on shell start and user-id blur (failed load keeps last list; no hard-coded scopes; `mmx-active-scope` is only a cache, `mmx-held-scopes` key removed). An App effect redirects off the wrong surface when a stale cached scope is corrected.

## Layers
- `core/api/generated/*.ts` — OpenAPI-derived types (DO NOT hand-edit; `npm run generate:api` regenerates; `pre*` hooks run it automatically for start/build/test; a fresh worktree also needs `npm run generate:api:widget` before a single-spec `ng test`, else TS2307).
- `core/api/*-api.service.ts` — HTTP clients (orders, settings, session, delegated grants, global accounts, order-creation options); `core/api/user-api-headers.ts` = `X-User-Id` helper.
- `core/models/` — TS enums/models (`rejection-origin.ts` `rejectionOriginLabel` shared by client list + detail; `awaiting-hub.ts` `formatWait`/`isOverdue`/`TICK_MS`, the threshold always comes from the response, never the browser; generated types drop the contract `null` on `rejectionOrigin`/`handoffStatus`, restored by `WithAppOrderEnums` in `order.model.ts`); `core/trader/` — `TraderContextService`, `DeskReturnService`, `trader-desk.guard.ts`, `client-representative.guard.ts`, `received-view-mode.service.ts`.
- `shared/components/` — `order-table`, `status-badge`, `confirm-dialog`; `shared/amount-input/` — amount parsing directive (mirrored in widget project).

## Institution settings (`features/institution-settings/`)
- Role-split on `TraderContextService`: Trader = native institutions (Deactivate/Reactivate); ClientRepresentative = onboarded institutions (onboard from `listGrantedInstitutions`, Offboard/Re-onboard via the same deactivate/activate endpoints).
- Delegated-grants create form: the client select is fed by `GET /api/v1/settings/delegated-grants/trading-clients` (`listTradingClients`), with no default.
- Client-enablement toggles come from `InstitutionResponse.enablements[]` (single-institution GET only, not the list) — not from the grants API. Switching on needs grant + the OrderType's counterparty account; switching off is always allowed; "enabled, not granted" is flagged.

## PM order-creation widget (library)
`frontend/projects/order-creation-widget/` — ng-packagr; build `npm run build:widget` (pregenerates its own types); exercised via `/dev/widget-playground`.

## Tests
- Unit: `*.spec.ts` beside components (Vitest via `ng test`).
- Single spec: `npx ng test frontend --watch=false --include='src/app/…/x.spec.ts'` — the project name is required (two projects; without it: "No tests found"). A TS error in ANY spec fails the whole build, so regenerated contract types that add a required field break unrelated spec fixtures.
- `npm run lint` (ESLint, `eslint.config.mjs`; its rule is locked by `scripts/eslint-config.test.mjs`) fails on server-owned codes (`PAR`, `EUR`, `BI-01`) used as data in production TS: array elements, property values, field/variable initializers. Comparisons, call arguments and union types pass, so contract enum values like `'ALL'` are fine; `*.spec.ts` and `generated/` are skipped. A justified exception takes `// eslint-disable-next-line no-restricted-syntax -- <reason>`. It is prepended to `pretest`, so `npm test` and CI's frontend job run it. `npx ng test` alone skips it.
- Gotcha: `ng test --include` with a directory glob picks up non-spec files; pass the exact spec path.
- E2E: Cypress `frontend/cypress/e2e/trader-workflow.cy.ts` (requires running app).
- Typecheck: `npm run typecheck` (tsc --noEmit -p tsconfig.app.json).

## UI language rules (spec-enforced)
Trader-facing labels MUST NOT contain "Workspace"; primary tabs are `ON-CALL` / `Term`; URL uses `oncall`, Java/API enums `ON_CALL` — same concept. Term and OnCall orders never mixed on one desk surface.
