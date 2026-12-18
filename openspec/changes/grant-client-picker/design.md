# Design: grant-client-picker

## Context

See proposal.md (*Why*). The current state that shapes this design:

- **Frontend.** `features/delegated-grants/delegated-grants-form.component.ts` declares `const CLIENT_CODES = ['PAR', 'SIN']` and defaults the form's `clientLegalEntityCode` to `'PAR'`. `loadCreateForm()` `forkJoin`s the institutions and currencies reads. The spec `delegated-grants-form.component.spec.ts` patches `clientLegalEntityCode: 'PAR'` straight into the form, so it never looks at the select's options.
- **Data.** V18 seeds `LOC` (hub, `LODH`) and `PAR` (client of `LOC`, `LODH`). V26 seeds `CGD` (client of `LOC`, Organisation `CGEG`) on every deployment. **No migration ever creates `SIN`.**
- **Application.**
  - `ManageDelegatedGrantsService.createGrant` runs `requireTrader`, then the duplicate check, then `validated()`. `validated()` throws `InvalidDelegatedGrantException` for an unknown or inactive hub institution and for an unknown managed currency, and runs `DelegatedGrantSubsetPolicy`.
  - `GlobalExceptionHandler` maps `InvalidDelegatedGrantException` to **`400` `GrantErrorResponse{error: VALIDATION_ERROR}`**.
  - `validated()` is shared with `updateGrant`.
  - The service has no `LegalEntityRepository`, so it cannot know who the hub's clients are.
- **Ports.**
  - `LegalEntityRepository` (`application.port.out`) has `findByCode`, `findByOrganisationCode` and `belongsToOrganisation`. Its JPA adapter is `JpaLegalEntityRepository` over `SpringDataLegalEntityRepository`; `TenancyPersistenceMapper` maps the `TRADING_HUB` / `TRADING_CLIENT` role strings.
  - The only other "is X a client of this hub" check is `JpaCrossOrgMembershipAdapter` (leg-A accept). It compares against a **deployment-configured** hub code, not the session's.
- **Hub identity.** For a Trader, the hub is the active scope's LegalEntity (`ScopeContext.legalEntityCode()`). This matches `HubScopeResolver` for `Role.TRADER`. Membership spans Organisations (`legal-entity-tenancy`: "a TradingHub's client list may include LegalEntities from other Organisations"). Session-scope filtering by Organisation (`OrganisationScopes`) is about the *user's* scopes and must **not** be applied here.
- **Codegen.** Contract 006 generates `DelegatedGrantsApi` with `skipDefaultInterface=true` (`mmx-adapter-in-rest/pom.xml`). Adding an operation breaks the controller's compile until the controller implements it. The frontend `generate:api` already covers 006 (`core/api/generated/delegated-grants.ts`).
- **403 shape.** `UnauthorizedUserException` maps to the 002 `ErrorResponse{error: UNAUTHORIZED_TRADER}`, but 006 declares `GrantErrorResponse{error: UNAUTHORIZED}`. This is pre-existing drift and out of scope; see *Open Questions (resolved)*.
- **Frontend tooling.** The frontend has no ESLint: no dependency, no config, no lint step. CI's `frontend` job (`.github/workflows/ci.yml`) runs `npm run verify:contracts`, then `npm test -- --watch=false`, which runs the `pretest` script first.

Architecture notes read: `.scratch/architecture-deepening/PRD.md` (candidates #1, #6, #7 and the smaller-items list, which names this exact hard-coded list: *"should be a hub-connected TradingClient query"*) and `01-unified-intake-architecture.md` (its target form keeps `LegalEntityRepository` out of REST controllers). This design follows those target forms where it touches them (D2, D3) and does not take on their refactors.

## Goals / Non-Goals

**Goals:**
- One server-side answer to "who may this hub grant to". Both the picker and the create rule use it, so they cannot disagree.
- Cross-org clients (`CGD@CGEG`) are first-class in that answer.
- Contract-first: 006 `openapi.yaml` + `api-v1.md` before controller or frontend.

**Non-Goals:**
- Re-checking membership on update, deactivate or reactivate (decided scope; see proposal *Open question 1*).
- Hub-scoping `listGrants` (`findAll()` today; PRD #7).
- Unifying `JpaCrossOrgMembershipAdapter` with the new query.
- Fixing the 403 body drift.
- An empty-state message when a hub has no TradingClients: the select then shows only the placeholder and Save stays disabled.
- A client picker for the global-accounts form, which has no contract yet.

## Decisions

### D1: The operation lives in contract 006 as `GET /api/v1/settings/delegated-grants/trading-clients`

- **operationId** `listHubTradingClients`, tag `DelegatedGrants`, header `X-User-Id`.
- **`200`** returns an array of `TradingClientResponse { legalEntityCode (^[A-Z]{3}$), organisationCode (4 chars) }`, both required, ordered by `legalEntityCode` asc. The array may be empty.
- **`403`** uses the existing `ForbiddenError` component.

**Why 006:**
- The list exists to choose a grant's client, and its documented meaning is "the `clientLegalEntityCode` values `createDelegatedGrant` accepts".
- It has the same authorisation as hub grant CRUD: Trader-only on the hub, `403` for a ClientRepresentative.
- It generates into the existing `DelegatedGrantsApi` and the existing frontend `delegated-grants.ts`. No new codegen executions, no new controller, no new `generate:api` entry.

**Path:** under the grants namespace. `trading-clients` uses the glossary term and cannot be confused with the existing ClientRepresentative path `/delegated-grants/client` or with the three-segment key paths.

**Fields:** `organisationCode` is included because it is how a Trader sees that `CGD` is a cross-org client, which is the case that escaped. Nothing else is included (minimal).

**Alternatives rejected:**
- **Contract 002** (session and tenancy). 002 is the primary orders/session contract and describes the *user's* scopes. Hub membership is grant reference data, and putting it there widens the primary contract for a settings-only reader.
- **A new contract 008 for legal entities.** One operation does not justify a new folder, two more pom codegen executions and another `generate:api` entry. If the global-accounts form later needs the same list, moving the operation is a contract-first change of its own.

### D2: The list and the rule sit in `ManageDelegatedGrantsService` behind `ManageDelegatedGrantsUseCase`

- Add `List<LegalEntity> listTradingClients(ScopeContext scope)` to `ManageDelegatedGrantsUseCase` (`port/in`). Pass `LegalEntityRepository` to the service constructor.
- `listTradingClients`: `requireTrader(scope)`, then `legalEntityRepository.findTradingClientsOfHub(scope.legalEntityCode())`.
- `createGrant` only: after `requireTrader` and before the duplicate check, throw `InvalidDelegatedGrantException("Client legal entity <code> is not a TradingClient of hub <hub>")` unless the client is in **that same list**.
- `validated()` stays as it is, so update is unaffected. Deactivate, reactivate and get never call it.

**Why here:**
- The rule is a domain-validation rule of grant creation, and its siblings (unknown/inactive hub institution, unknown currency) already live here with the same exception, which maps to the same `400 VALIDATION_ERROR`. No new exception, handler or error code.
- Using one query for both the picker and the rule enforces the goal by construction.
- The controller depends only on the use case (`port.in`), never on `LegalEntityRepository`. This is the form `01-unified-intake-architecture.md` asks for.
- The new operation uses the service's existing `requireTrader`, so it adds no third authorisation style (PRD smaller item "two authorization styles").

**Alternatives rejected:**
- **A separate `ListHubTradingClientsUseCase` and service.** A one-line relay (PRD flags shallow list services) that would also split the list from the rule it must match.
- **A domain method `LegalEntity.isTradingClientOf(hub)`.** It is the deeper form, but `JpaCrossOrgMembershipAdapter` would then also want it. Left for a later deepening; this change keeps one query.
- **`CrossOrgMembershipPort`.** It is wired for leg A, answers a boolean, and keys on a deployment-configured hub rather than the active scope.

### D3: One new out-port query, ordered by code, with no Organisation filter

- Add `List<LegalEntity> findTradingClientsOfHub(LegalEntityCode hubCode)` to `LegalEntityRepository`.
- **JPA:** a Spring Data derived query `findByRoleAndConnectedHubCodeOrderByCodeAsc(String role, String connectedHubCode)` on `SpringDataLegalEntityRepository`, called with `"TRADING_CLIENT"`. The role literal already lives in the persistence adapter (`TenancyPersistenceMapper`). `JpaLegalEntityRepository` maps the rows with `TenancyPersistenceMapper`.
- Ordering is done in the query, so the contract's order guarantee does not rely on callers.
- **Fakes:** `InMemoryLegalEntityRepository` (application test support) filters `TradingClientRole.connectedHubCode()` and sorts by code. The private `FakeLegalEntityRepository` in `ReferenceDataOwnershipGuardTest` gets a trivial implementation. No `default` method on the port, which would hide a missing adapter implementation.

### D4: Frontend reads the list on create only

- `DelegatedGrantsApiService.listTradingClients(userId)` GETs `${BASE}/trading-clients` with `userHeaders`. It uses `export type TradingClient = Schemas['TradingClientResponse']`, the generated type, never hand-written.
- `DelegatedGrantsFormComponent`:
  - delete `CLIENT_CODES`;
  - change the form default to `clientLegalEntityCode: ['', Validators.required]`;
  - add a `tradingClients` signal, filled by the existing `loadCreateForm()` `forkJoin`;
  - render `<option value="" disabled>Select…</option>`, then one option per entry: value `legalEntityCode`, label `{{ legalEntityCode }} — {{ organisationCode }}`. This matches the hub-institution select's `code — name` style.
- Edit mode is unchanged and makes no new request.
- Server `400` messages already reach the user through the existing `fail()`.

### D5: Where the tests live

| Behaviour | Test (category) | Layer |
|---|---|---|
| List contents, order, cross-org, exclusions; ClientRep forbidden; create rule (CGD accepted; SIN / LOC / other hub's client rejected, nothing persisted); update/deactivate/reactivate of a former client's grant still work | `ManageDelegatedGrantsServiceTest` (fast) | `mmx-application`, in-memory fakes |
| Derived query: role filter, hub filter, cross-org row, code order | new `JpaLegalEntityRepositoryIntegrationTest` (integration) | `mmx-adapter-out-persistence`. The test inserts its own `organisation` / `legal_entity` rows, because persistence test migrations stop before V26 |
| HTTP mapping: `200` body shape and order, `403`, `400 VALIDATION_ERROR` on create | new `DelegatedGrantsControllerTest` (fast, standalone MockMvc and `GlobalExceptionHandler`) | `mmx-adapter-in-rest` |
| Wiring and contract on the real seed: LOC lists exactly `[CGD, PAR]`; PAR rep `403`; create `SIN` → `400`; create `CGD` → `201` | `DelegatedGrantsRestApiIntegrationTest` (integration, `rest-test`) | `mmx-bootstrap` |
| Options come from the API (no `SIN`), nothing pre-selected, chosen `CGD` is posted | `delegated-grants-form.component.spec.ts` (Vitest) | `frontend` |
| Gate: no array literal of three-letter uppercase codes in production TS (D6) | `check-hardcoded-codes.test.mjs` (`node:test`) + the scan, via `npm run check:hardcoded-codes` in `pretest` | `frontend/scripts` |

The existing form spec's two tests must also flush the new request (`HttpTestingController.verify()` would fail them otherwise). The "creates a grant" test must stop relying on the `'PAR'` default.

The gate in D6 has its own `node:test` self-test and runs on every `npm test`.

### D6: Gate for hard-coded code lists — a Node script in `pretest`

**Mechanism.**
- **ESLint `no-restricted-syntax`: rejected.** The frontend has no ESLint, so this would mean a new dependency, a TypeScript parser, a config and a CI step. That is not the cheapest option.
- **Chosen:** a dependency-free Node script, `frontend/scripts/check-hardcoded-codes.mjs`, exposed as the npm script `check:hardcoded-codes` and prepended to `pretest`. CI's `frontend` job already runs `npm test -- --watch=false`, and npm runs `pretest` before it, so the gate runs in CI with no workflow edit. Final verification's `npm run test` runs it locally the same way.
- **`verify:contracts` as the hook: rejected.** It also runs in CI, but it is about generated contract types, and mixing the two concerns would hide what failed.

**Rule.** The script fails when it finds an array literal whose elements are all quoted strings of exactly three uppercase letters, such as `['PAR', 'SIN']` or `['EUR', 'USD']`. The array may have one or more elements, whitespace, newlines and a trailing comma.
- **Scanned:** `*.ts` under `frontend/src/app` and `frontend/projects`.
- **Skipped:** `*.spec.ts`, so test fixtures stay allowed, and any `generated/` directory.
- **On failure:** prints `file:line` per match and exits 1.

The script does not flag:
- scalar defaults (`legalEntityCode = 'LOC'`, `currency: 'EUR'`);
- mixed arrays (`['PAR', Validators.required]`);
- tenor and notice codes (`'3M'`, `'24H'`).

Telling a legitimate scalar from a leaked code is a judgment call, so the reviewer-checklist line covers those cases (engineering-practices §6.4: gate what is cheap and reliable, prompt for judgment).

**Self-test.** `frontend/scripts/check-hardcoded-codes.test.mjs` runs on Node's built-in `node:test`, inside the same npm script, before the scan. Its inline cases:
- flagged: a single-line list and a multi-line list;
- not flagged: the same list in a `*.spec.ts` path, in a `generated/` path, a tenor array, and a mixed array.

Without it, nothing would show the gate still detects anything once 5.2 removes the only real match. That would repeat the weak-test half of this escape.

**Red/green.** On 2026-12-18 the only production match is `features/delegated-grants/delegated-grants-form.component.ts:22` (`CLIENT_CODES`), checked by grep. The gate is red on today's code, so its red run must come before task 5.2. It turns green once 5.2 deletes the constant.

**Escape hatch.** None. No legitimate match exists today. If one ever appears, that change adds an inline allow marker with a stated reason, as §6.4 asks.

## Escape class

AGENTS.md "Escaped defects": this was found after merge, on the running LODH stack, by a user.

- **Escape class: spec gap, plus a weak test.**
  - The spec gap: `delegated-institution-grants` said a hub delegates "to a connected TradingClient", but no scenario said where the client choices come from or that a non-client is refused. So no test was owed at any layer, demo codes (`PAR`, `SIN`) shipped as product data, and nothing failed when V26 added `CGD`.
  - The weak test: the form spec patches `clientLegalEntityCode` directly, so it passes whatever the select offers.
- **The class repeated.** This is the second escape of the class **"the UI hard-codes reference data the server owns"**. The first is the 2026-12-12 `docs/playbook/lessons-learned.md` entry "The UI enforced a rule the server didn't" ("The UI also hard-coded which scopes a user held"). Its remedy fixed that instance and stated the rule "the server is the authority", but nothing enforced the rule, and the same shape escaped again.
- **Remedy.** Because the class repeated, engineering-practices §6.4 now calls for a gate:
  1. **Gate (D6):** `npm run check:hardcoded-codes`, run by `pretest`, so CI's `frontend` job fails on any array literal of three-letter uppercase codes in production TypeScript.
  2. **Reviewer-checklist line** in `.claude/agents/independent-reviewer.md` (approved by the user) for what the gate cannot judge: product code that hard-codes domain codes the server owns (LegalEntity, institution or currency values, including scalar defaults) instead of reading them through the contract is a finding.
  3. **Lessons-learned entry** (dated, What happened / Fix / Rule). It says the class repeated and names the gate.
  4. **Instance fix:** the spec scenarios in this change pin the source of the options and the server rule, the picker and the rule share one query (D2), and every layer has a test (D5).
- **PR line** ("Not proven / watch out"): `Escape class: spec gap (+ weak form test); 2nd escape of "UI hard-codes reference data the server owns" (1st: 2026-12-12) → remedy: gate check:hardcoded-codes in pretest (CI frontend job), reviewer checklist line, lessons-learned entry; instance fixed by the grant-client scenarios and one shared query.`

## Spec ↔ contract matrix

The contract is `contracts/006-delegated-institution-grants/openapi.yaml` (OA) and its mirror `api-v1.md` (MD). No Kafka or AsyncAPI surface is involved.

| Requirement / scenario | Contract path#schema.field | Status |
|---|---|---|
| Create for a hub TradingClient (`PAR`) → `201` | OA `POST /api/v1/settings/delegated-grants` → `CreateDelegatedGrantRequest.clientLegalEntityCode` (`^[A-Z]{3}$`), `201` `DelegatedGrantResponse` | OK |
| Create for cross-org `CGD` → `201` | same as above (`DelegatedGrantResponse.clientLegalEntityCode`) | OK |
| Non-member (`SIN`), the hub itself (`LOC`), another hub's client → `400` | OA `POST` `responses.400` → `components.responses.ValidationError` → `GrantErrorResponse.error` = `GrantErrorCode.VALIDATION_ERROR` (enum exists) | OK (status + enum) |
| same: documented meaning of `400` | OA `components.responses.ValidationError.description` and `POST` `description` (list only hub institution / subset / invalid codes); MD "Authorisation & scope", "Error codes" | GAP → task 1.1 / 1.2 |
| Existing grant for a former client stays manageable (no re-check) | OA `PATCH`/`deactivate`/`reactivate` on `/{hubInstitutionCode}/{clientLegalEntityCode}/{currency}` (unchanged); MD "Semantics" has no line saying membership is checked at create only | OK (operations) / GAP (MD semantics line) → task 1.2 |
| Inactive hub institution rejected; grant independent of intake enablement; ClientRep `403` on CRUD | existing OA operations, `ValidationError`, `ForbiddenError` | OK (unchanged) |
| Trader lists the hub's TradingClients: operation | OA `GET /api/v1/settings/delegated-grants/trading-clients` `operationId: listHubTradingClients` | NEW → task 1.1 |
| list: header | OA `components.parameters.UserIdHeader` (reused) | OK |
| list: `200` body | OA `200` array of `#/components/schemas/TradingClientResponse` | NEW → task 1.1 |
| list: entry code | OA `TradingClientResponse.legalEntityCode` (`^[A-Z]{3}$`, required) | NEW → task 1.1 |
| list: entry Organisation | OA `TradingClientResponse.organisationCode` (4 chars, required) | NEW → task 1.1 |
| list: cross-org included, ordered by code, may be empty, same set create accepts | OA operation `description` | NEW → task 1.1 |
| list: ClientRep → `403` | OA `403` → `components.responses.ForbiddenError` → `GrantErrorResponse` (reused) | NEW (reuses component) → task 1.1. Runtime body is 002 `ErrorResponse{UNAUTHORIZED_TRADER}`: pre-existing drift, not fixed (proposal *Open question 2*) |
| list: prose mirror | MD endpoint table row, `TradingClientResponse` section, authorisation paragraph | NEW → task 1.2 |
| Form offers the hub's TradingClients | frontend `core/api/generated/delegated-grants.ts` `components['schemas']['TradingClientResponse']` + `paths['/api/v1/settings/delegated-grants/trading-clients']` (generated from OA) | NEW (regenerated) → task 1.3 |
| Form posts the chosen client | OA `CreateDelegatedGrantRequest.clientLegalEntityCode` | OK |

## Risks / Trade-offs

- **[Breaking for unknown callers]** A grant create for a code outside the hub's TradingClients now gets `400`. → Every fixture and script in the repo (`RoutedClientFixture`, `InstitutionExportKafkaIntegrationTest`, `RoleScopedSettingsRestApiIntegrationTest`, `CrossOrgOrderFlowE2ETest`, `scripts/cross-org-smoke.sh`) uses `PAR` or `CGD`, both seeded clients of `LOC`. The final full run confirms it.
- **[Shared integration DB]** A `CGD` grant created by `DelegatedGrantsRestApiIntegrationTest` may collide with other classes on the shared Postgres. → Use a key no other test creates (check `RestTestInstitutions` and the fixtures above), or treat a prior `409` as an implementer defect to fix by choosing another key. Never loosen the assertion.
- **[Compile break window]** After the contract edit, `mmx-adapter-in-rest` does not compile until the controller implements `listHubTradingClients` (`skipDefaultInterface=true`). After the constructor change, `mmx-bootstrap` does not compile until the wiring is done. → tasks.md orders contract → application → persistence → REST/wiring, and uses `-am` for the controller loop so the new use-case method is on the classpath rather than a stale sibling jar.
- **[Two membership checks]** `JpaCrossOrgMembershipAdapter` and `findTradingClientsOfHub` both encode "TradingClient whose connected hub is H". → Accepted for now; listed under *Related architecture candidates* as a follow-up deepening, not done here.
- **[403 body drift]** The new operation's `403` body will not match its declared schema, like every other grant operation. → Out of scope; the orchestrator files it as a tidiness architecture candidate. The status codes do match.
- **[Gate false positive]** A future production file may legitimately need an array of three-letter codes. → No such file exists today (D6). If one appears, that change adds an inline allow marker with a stated reason (§6.4) instead of weakening the rule.
- **[Gate red window]** Once 6.3 wires the gate into `pretest`, `npm test` fails until 5.2 removes `CLIENT_CODES`. → The frontend implementer runs 6.3's red run, then 5.1 → 5.2 (whose loop is `npx ng test`, which skips `pretest`), then 6.3's green run, all before handing back.

## Migration Plan

- No Flyway migration and no data change.
- Deploy backend and frontend together. An old frontend against a new backend still works for `PAR`, and a `SIN` attempt now gets a clear `400`.
- Rollback is a plain revert: no persisted state depends on the change.

## Related architecture candidates

Open candidates on the touched modules (`ManageDelegatedGrantsService`, `LegalEntityRepository`, `DelegatedGrantsController`, the delegated-grants form):

- `.scratch/architecture-deepening/candidates/` — None. The only file, `scheduling-shared-relay-thread.md` (risk), concerns the messaging relays, which this change does not touch.
- `.scratch/architecture-deepening/PRD.md` #7, *Hub-scoped reference-data reads*: `ManageDelegatedGrantsService.listGrants` uses unscoped `findAll()` — **not addressed**. The new list and rule are hub-scoped from the active scope, which is the target form.
- `.scratch/architecture-deepening/PRD.md` #6, *Delegated client entitlements module*: entitlement rules are smeared across grant admin, routing and creation options — **not addressed**.
- `.scratch/architecture-deepening/PRD.md` #1, *Unified order intake*: the target form keeps `LegalEntityRepository` out of REST controllers — **not addressed**. This design adds no controller dependency on the port.
- `.scratch/architecture-deepening/PRD.md` smaller item: hard-coded `CLIENT_CODES = ['PAR','SIN']` should be a hub-connected TradingClient query — **addressed**.
- `.scratch/architecture-deepening/PRD.md` smaller item: two authorization styles (`ReferenceDataMutationGuard.ensureTrader` vs `requireTrader`) — **not addressed**. No third style is added.
- `.scratch/architecture-deepening/PRD.md` smaller item: the global-accounts form uses a free-text client code — **not addressed**. It could reuse this list once global accounts have a contract.

## Open Questions

None open. The user resolved the two questions from proposal.md *Open questions (product)* on 2026-12-18.

**Resolved:**
- **Q1, re-check on update/reactivate:** create only. Update, deactivate and reactivate do not re-check the client. This was already the scope (D2, spec scenario "Existing grant for a former client stays manageable").
- **Q2, 403 body drift:** out of scope for this change. The orchestrator files it as a tidiness architecture candidate. No task here touches the `UnauthorizedUserException` handler or the 006 `ForbiddenError` schema.
