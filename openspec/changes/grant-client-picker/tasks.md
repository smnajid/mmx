# Tasks: grant-client-picker

Owners: **[contract]**, **[backend/application]**, **[backend/adapter-out-persistence]**, **[backend/adapter-in-rest]**, **[backend/bootstrap]**, **[frontend]**, **[docs]**.

Order:
- Group 1 comes first.
- Groups 2 → 3 → 4 are sequential (backend).
- Group 5 (frontend) depends only on group 1 and may run in parallel with 2–4.
- Group 6's docs tasks (6.1, 6.2, 6.4) may run at any time after group 1.
- Task 6.3 (the frontend gate) belongs to the frontend owner and must run red **before** 5.2: 6.3 red, then 5.1, then 5.2, then 6.3 green.

Each "Write failing …" task names its scoped command. The "Implement … until green" task after it re-runs that same command only.

## 1. Contract 006 (contract-first) — [contract]

- [x] 1.1 [contract] Edit `contracts/006-delegated-institution-grants/openapi.yaml` (design D1). Verify by reading the diff.
  - Add `GET /api/v1/settings/delegated-grants/trading-clients`:
    - `operationId: listHubTradingClients`, tag `DelegatedGrants`, `$ref UserIdHeader`;
    - `200` = array of `#/components/schemas/TradingClientResponse`;
    - `403` = `#/components/responses/ForbiddenError`;
    - description: TradingClients whose connected hub is the active scope's hub, cross-Organisation included, ordered by `legalEntityCode` ascending, may be empty, exactly the `clientLegalEntityCode` values `createDelegatedGrant` accepts; Trader-only, a ClientRepresentative gets `403`.
  - Add the schema `TradingClientResponse`, both fields required: `legalEntityCode` (`pattern: "^[A-Z]{3}$"`) and `organisationCode` (`minLength: 4`, `maxLength: 4`).
  - Widen the `POST /api/v1/settings/delegated-grants` description, `components.responses.ValidationError.description` and the `info.description` authorisation paragraph: `clientLegalEntityCode` MUST be a TradingClient of the active hub, else `400 VALIDATION_ERROR`; checked at create only.
- [x] 1.2 [contract] Mirror 1.1 in `contracts/006-delegated-institution-grants/api-v1.md`. Verify that every operation, field and status in 1.1 has its prose line.
  - Add an endpoint-table row for `GET …/trading-clients` (Trader only).
  - Add a `TradingClientResponse` section.
  - In "Authorisation & scope", state that the new operation is Trader-only (ClientRepresentative `403`).
  - Add a "Semantics" bullet: the grant's client must be one of the hub's TradingClients (cross-org included) at create; get/update/deactivate/reactivate do not re-check.
  - In "Error codes", add "client is not a TradingClient of the active hub" to `VALIDATION_ERROR`.
- [x] 1.3 [contract] Regenerate the code from the contract.
  - Backend: `cd backend && mvn -q -pl mmx-adapter-in-rest -am compile -DskipTests`. Verify `target/generated-sources/openapi-grants-spring/**/DelegatedGrantsApi.java` declares `listHubTradingClients` and `openapi-grants/**/TradingClientResponse.java` exists. A compile error in `DelegatedGrantsController` (missing `listHubTradingClients`, `skipDefaultInterface=true`) is expected until 4.2.
  - Frontend: `cd frontend && npm run generate:api`. Verify `src/app/core/api/generated/delegated-grants.ts` contains `TradingClientResponse` and the `/trading-clients` path. Never hand-edit it.

## 2. Hub TradingClients list and create rule — [backend/application]

- [x] 2.1 [backend/application] Write failing cases in `ManageDelegatedGrantsServiceTest` (`@Tag("fast")`). Build the service with an `InMemoryLegalEntityRepository` seeded in `setUp` with:
  - hub `LOC`/`LODH`;
  - `PAR`/`LODH` → `LOC`;
  - `CGD`/`CGEG` → `LOC`;
  - a second hub `ZRH` and its client `GVA` → `ZRH`.

  Seeding `PAR` keeps the existing cases valid. The cases:
  - a Trader on `LOC` lists exactly `CGD` (`CGEG`) then `PAR` (`LODH`), with no `LOC`, `ZRH` or `GVA`;
  - a ClientRepresentative scope listing throws `UnauthorizedUserException`;
  - creating a grant for `CGD` succeeds;
  - creating for `SIN` (unregistered), `LOC` (the hub) or `GVA` (another hub's client) throws `InvalidDelegatedGrantException`, and the grant repository stays empty;
  - with a grant `(BNP, XYZ, EUR)` pre-seeded in the fake grant repository (`XYZ` unregistered), `updateGrant`, `deactivateGrant` and `reactivateGrant` all succeed.

  Red is a compile failure or assertion failure. Command: `cd backend && mvn test -pl mmx-application -Dtest=ManageDelegatedGrantsServiceTest`
- [x] 2.2 [backend/application] Implement until green (design D2/D3):
  - add `List<LegalEntity> findTradingClientsOfHub(LegalEntityCode hubCode)` to `port/out/LegalEntityRepository`: ordered by code, no Organisation filter;
  - implement it in `support/InMemoryLegalEntityRepository` (filter on `TradingClientRole.connectedHubCode()`, sort by code) and in the private fake in `ReferenceDataOwnershipGuardTest`;
  - add `List<LegalEntity> listTradingClients(ScopeContext)` to `port/in/ManageDelegatedGrantsUseCase`;
  - in `ManageDelegatedGrantsService`: take `LegalEntityRepository` in the constructor; `listTradingClients` = `requireTrader`, then the port query on `scope.legalEntityCode()`; `createGrant` only, after `requireTrader` and before the duplicate check, throws `InvalidDelegatedGrantException` when the client is not in that same list. `validated()` is unchanged.

## 3. Persistence query — [backend/adapter-out-persistence]

- [ ] 3.1 [backend/adapter-out-persistence] Write failing `JpaLegalEntityRepositoryIntegrationTest` (`@Tag("integration")`, `@SpringBootTest` + `@ActiveProfiles("test")`, following `grant/JpaDelegatedGrantDirectoryIntegrationTest`).
  - Insert, through `JdbcTemplate`, organisation `CGEG` and a second organisation, `CGD` → `LOC`, hub `ZRH` and its client `GVA` → `ZRH`. Persistence test migrations stop before V26, so the test owns these rows and deletes them afterwards.
  - Assert that `findTradingClientsOfHub(LOC)` returns exactly `CGD` (`CGEG`) then `PAR` (`LODH`).

  Command: `cd backend && mvn test -pl mmx-adapter-out-persistence -am -Dtest=JpaLegalEntityRepositoryIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`
- [ ] 3.2 [backend/adapter-out-persistence] Implement until green:
  - add `List<LegalEntityEntity> findByRoleAndConnectedHubCodeOrderByCodeAsc(String role, String connectedHubCode)` to `SpringDataLegalEntityRepository`;
  - implement `JpaLegalEntityRepository.findTradingClientsOfHub` with `"TRADING_CLIENT"`, mapping through `TenancyPersistenceMapper`.

## 4. REST operation and wiring — [backend/adapter-in-rest], [backend/bootstrap]

- [ ] 4.1 [backend/adapter-in-rest] Write failing `DelegatedGrantsControllerTest` (new, `@Tag("fast")`, standalone MockMvc with `.setControllerAdvice(new GlobalExceptionHandler())`, mocked `ManageDelegatedGrantsUseCase` and `ScopeContextProvider`, as in `CurrencySettingsControllerTest`):
  - `GET /api/v1/settings/delegated-grants/trading-clients` → `200`, body `[{legalEntityCode:"CGD",organisationCode:"CGEG"},{legalEntityCode:"PAR",organisationCode:"LODH"}]` in the use case's order;
  - the use case throwing `UnauthorizedUserException` → `403`;
  - `POST /api/v1/settings/delegated-grants` with the use case throwing `InvalidDelegatedGrantException` → `400` and `$.error == "VALIDATION_ERROR"`.

  Command: `cd backend && mvn test -pl mmx-adapter-in-rest -am -Dtest=DelegatedGrantsControllerTest -Dsurefire.failIfNoSpecifiedTests=false`. `-am` puts group 2's new use-case method on the classpath instead of a stale sibling jar.
- [ ] 4.2 [backend/adapter-in-rest] Implement `listHubTradingClients` in `DelegatedGrantsController` until green: `scopeContextProvider.requireActiveScope()`, then `listTradingClients(scope)`, then map each entry with a new `DelegatedGrantsRestMapper.toTradingClientResponse(LegalEntity)`. No logic beyond mapping.
- [ ] 4.3 [backend/bootstrap] Write failing cases in `DelegatedGrantsRestApiIntegrationTest` (`rest-test` profile, real Flyway V18 + V26):
  - a `LOC` Trader's `GET …/trading-clients` → `200` with exactly `[CGD/CGEG, PAR/LODH]`;
  - a `PAR` ClientRepresentative → `403`;
  - a `LOC` Trader's create with `clientLegalEntityCode` `SIN` → `400` with `error` `VALIDATION_ERROR`, and a `GET` on that key → `404`;
  - a `LOC` Trader's create for `CGD` → `201`. Use an `(institution, currency)` key no other class creates on the shared DB (check `RoutedClientFixture`, `RoleScopedSettingsRestApiIntegrationTest`, `InstitutionExportKafkaIntegrationTest`).

  Command: `cd backend && mvn test -pl mmx-bootstrap -am -Dtest=DelegatedGrantsRestApiIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`. It stays red (bootstrap does not compile) until 4.4 wires the new constructor argument.
- [ ] 4.4 [backend/bootstrap] Pass `LegalEntityRepository` to `ManageDelegatedGrantsService` in `DelegatedGrantsModuleConfiguration` until 4.3 is green. Compile gate first: `cd backend && mvn -q -pl mmx-bootstrap -am compile -DskipTests`.
- [ ] 4.5 [docs] Update the `DelegatedGrantsController` row in `docs/agents/codebase-map.md` to show `/api/v1/settings/delegated-grants` including `GET …/trading-clients` (hub TradingClients, Trader-only). Update Serena `mem:backend/core` only if it lists grant endpoints. Verify by reading the row.

## 5. Delegated grants form — [frontend]

- [ ] 5.1 [frontend] Write failing cases in `src/app/features/delegated-grants/delegated-grants-form.component.spec.ts`:
  - on create, the component requests `GET /api/v1/settings/delegated-grants/trading-clients` alongside institutions and currencies;
  - after flushing `[{legalEntityCode:'CGD',organisationCode:'CGEG'},{legalEntityCode:'PAR',organisationCode:'LODH'}]`, the client `<select>` holds the disabled "Select…" placeholder plus exactly `CGD` and `PAR`, each label showing its Organisation, and no `SIN`;
  - `form.value.clientLegalEntityCode` starts as `''`, and the form is invalid until a client is chosen;
  - choosing `CGD` and saving POSTs `clientLegalEntityCode: 'CGD'`.

  Update the two existing tests to flush the new request, and stop relying on a `'PAR'` default. Command: `cd frontend && npx ng test frontend --watch=false --include='src/app/features/delegated-grants/delegated-grants-form.component.spec.ts'`
- [ ] 5.2 [frontend] Precondition: 6.3's red run is recorded. Implement until green (design D4):
  - in `core/api/delegated-grants-api.service.ts`: `export type TradingClient = Schemas['TradingClientResponse']` and `listTradingClients(userId)` (GET `${BASE}/trading-clients`, `userHeaders`);
  - in `delegated-grants-form.component.ts`: delete `CLIENT_CODES` and the `'PAR'` default (`clientLegalEntityCode: ['', Validators.required]`), add a `tradingClients` signal filled by `loadCreateForm()`'s `forkJoin`, and render the placeholder plus one `{{ legalEntityCode }} — {{ organisationCode }}` option per entry.

  Then `cd frontend && npm run typecheck`.
- [ ] 5.3 [docs] Update Serena `mem:frontend/core` only if it describes the delegated-grants form's client choices. Verify by reading the entry, or note "no change needed" in the task log.

## 6. Escaped-defect remedy (gate + checklist + lesson) — [docs], [frontend]

- [ ] 6.1 [docs] Add one line to the "Correctness" or "Contract parity" item of `.claude/agents/independent-reviewer.md` (the user approved this edit): product code that hard-codes domain codes the server owns (LegalEntity, institution or currency values, including scalar defaults) instead of reading them through the contract is a finding. Verify the line is present and the file's structure is unchanged.
- [ ] 6.2 [docs] Add a dated entry (2026-12-18, newest first) to `docs/playbook/lessons-learned.md`. Use the What happened / Fix / Rule format from the adoption kit, and link engineering §6.4 and §6.5. Verify the format matches the neighbouring entries.
  - What happened: demo codes (`PAR`, `SIN`) in the grant form; the cross-org `CGD` was never offered; the backend accepted any code. This is the **second** escape of "the UI hard-codes reference data the server owns"; the first was the 2026-12-12 entry "The UI enforced a rule the server didn't" (hard-coded held scopes).
  - Fix: one server-side query feeds both the picker and the create rule. Because the class repeated, a gate was added: `npm run check:hardcoded-codes`, run by `pretest` in CI's frontend job, plus the reviewer-checklist line.
  - Rule: a picker over server-owned reference data reads its options from the server, and the server enforces the same set. When a class escapes twice, gate it.
- [ ] 6.3 [frontend] Add the gate (design D6). Red run before 5.2, green run after it.
  - **Write first:** `frontend/scripts/check-hardcoded-codes.test.mjs` (`node:test`, inline cases).
    - Flagged: `['PAR', 'SIN']`, and a multi-line `['EUR',\n  'USD',\n]`.
    - Not flagged: the same list under a `*.spec.ts` path, the same list under a `generated/` path, `['1M', '3M']`, and `['PAR', Validators.required]`.
  - **Then the script:** `frontend/scripts/check-hardcoded-codes.mjs`, no dependencies. It scans `*.ts` under `src/app` and `projects`, skips `*.spec.ts` and `generated/` dirs, prints `file:line` per match and exits 1 on any match. No allow-list.
  - **Wiring:** add `"check:hardcoded-codes": "node --test scripts/check-hardcoded-codes.test.mjs && node scripts/check-hardcoded-codes.mjs"` to `frontend/package.json` and prepend `npm run check:hardcoded-codes && ` to `pretest`, so CI's frontend job (`npm test -- --watch=false`) runs it.
  - **Red (before 5.2):** `cd frontend && npm run check:hardcoded-codes`. The self-test passes, then the scan exits 1 naming `src/app/features/delegated-grants/delegated-grants-form.component.ts:22`, and only that file.
  - **Green (after 5.2):** the same command exits 0.
  - **Docs:** add one line about the gate to Serena `mem:frontend/core` (test workflow change).
- [ ] 6.4 [docs] Put the escape line from design.md *Escape class* under "Not proven / watch out" in the PR body: `Escape class: spec gap (+ weak form test); 2nd escape of "UI hard-codes reference data the server owns" (1st: 2026-12-12) → remedy: gate check:hardcoded-codes in pretest (CI frontend job), reviewer checklist line, lessons-learned entry; …`.

## 7. Final verification

- [ ] 7.1 Run full `cd backend && mvn test` — all modules green
- [ ] 7.2 Run `npm run test` in `frontend/` — green
- [ ] 7.3 Run `cd frontend && npm run verify:contracts` and `openspec validate --all --strict` — both green. Re-read `openapi.yaml` against `api-v1.md` for contract 006.
- [ ] 7.4 Manual check on the running LODH stack (`./mmx-cross-org-start.sh --frontend`, or the `run-mmx` skill):
  - As `demo-trader` scoped to `LOC`·Trader, `http://localhost:4200/settings/delegated-grants/new` offers "Client legal entity" `CGD — CGEG` and `PAR — LODH`, with nothing pre-selected and no `SIN`.
  - Creating a grant for `CGD` succeeds.
  - `curl -H 'X-User-Id: demo-trader' http://localhost:8080/api/v1/settings/delegated-grants/trading-clients` returns those two entries.
  - A `POST` with `clientLegalEntityCode` `SIN` returns `400` with `VALIDATION_ERROR`.
  - `./scripts/cross-org-smoke.sh` still passes.
