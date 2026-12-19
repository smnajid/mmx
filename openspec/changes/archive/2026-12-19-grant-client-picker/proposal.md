# Proposal: grant-client-picker

## Why

On the LODH hub deployment, a Trader on `LOC` cannot pick `CGD` when creating a delegated institution grant. `CGD` is the cross-Organisation TradingClient (`CGEG`) connected to `LOC`. The Delegated grants form hard-codes its "Client legal entity" options to `PAR` and `SIN` (`delegated-grants-form.component.ts:22`). `SIN` is not a LegalEntity on any deployment, while `CGD` (registered by `V26`) never appears.

The backend has no list of a hub's TradingClients to offer. It also does not check the client on create: any `^[A-Z]{3}$` code is accepted, so a grant can be created for a code that can never place an order. This is an escaped defect. design.md names the escape class and the remedy.

## What Changes

- **New read operation (contract-first, `contracts/006-delegated-institution-grants`).** `GET /api/v1/settings/delegated-grants/trading-clients` lists the TradingClients of the active scope's TradingHub, ordered by `legalEntityCode`. The list includes TradingClients of another Organisation (`CGD@CGEG` on `LOC`). Each entry has `legalEntityCode` and `organisationCode`. The operation is Trader-only, like hub grant CRUD: a ClientRepresentative gets `403`. `openapi.yaml` and the `api-v1.md` mirror are updated before any controller or frontend work.
- **New create rule.** `POST /api/v1/settings/delegated-grants` rejects a `clientLegalEntityCode` that is not one of the active hub's TradingClients. The response is `400 VALIDATION_ERROR`, the same status and code the service already returns for an unknown or inactive hub institution and an unknown managed currency. Nothing is persisted. Clients that are not TradingClients of the hub include unknown codes, the hub itself, and another hub's clients. The status code and error enum already exist in contract 006; only the documented meaning of `400` widens. **BREAKING** for callers that created grants for codes outside the hub's TradingClient list. No such caller exists in the repo: every fixture and script uses `PAR` or `CGD`.
- **Existing grants are untouched.** Get, update, deactivate and reactivate do not re-check the client, so a grant for a client that is no longer a TradingClient still works as before.
- **Frontend.** The Delegated grants create form loads its "Client legal entity" options from the new operation. The hard-coded `['PAR','SIN']` list and the pre-selected `PAR` default are removed. The Trader must pick a client, as already happens for the hub institution and the currency.
- **Escaped-defect remedy: gate, checklist and lesson.** This is the second escape of "the UI hard-codes reference data the server owns"; the first is the 2026-12-12 lessons-learned entry. Because the class repeated, the remedy adds three things:
  - a gate: `npm run check:hardcoded-codes`, run by `pretest`, so CI's frontend job fails on any array literal of three-letter uppercase codes in production TypeScript;
  - a reviewer-checklist line;
  - a lessons-learned entry that says the class repeated and names the gate.

  See design.md, D6 and *Escape class*.

Stack and boundaries:
- Spring Boot 4 hexagonal backend. The rule and the list live in `mmx-application` (`ManageDelegatedGrantsService`), behind the existing `LegalEntityRepository` out-port, which gains one query that `mmx-adapter-out-persistence` implements.
- `mmx-adapter-in-rest` stays thin: it implements the regenerated `DelegatedGrantsApi` and maps the result.
- No Flyway migration.
- Angular 21 standalone component and service in `frontend/`, using the regenerated TypeScript types.

Strict TDD: every behaviour lands red-first at the narrowest layer (tasks.md names each failing test and its scoped command).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `delegated-institution-grants`:
  - The requirement "TradingHub delegates an institution to a TradingClient per currency" now states where the grant's client comes from: one of the hub's TradingClients, cross-org included. Create rejects any other code; existing grants are unaffected.
  - New requirement: Trader-only listing of the hub's TradingClients (contract-first in 006).
  - New requirement: the grant create form offers exactly that list (no hard-coded codes).

## Impact

- **Contract:** `contracts/006-delegated-institution-grants/openapi.yaml` gets the new path and the `TradingClientResponse` schema, and the `400` and `POST` descriptions are widened. `api-v1.md` mirrors both.
- **Backend:**
  - `mmx-application`: `ManageDelegatedGrantsUseCase`, `ManageDelegatedGrantsService` and the `LegalEntityRepository` port, plus test fakes `InMemoryLegalEntityRepository` and the private fake in `ReferenceDataOwnershipGuardTest`.
  - `mmx-adapter-out-persistence`: `JpaLegalEntityRepository` and `SpringDataLegalEntityRepository`.
  - `mmx-adapter-in-rest`: `DelegatedGrantsController` and `DelegatedGrantsRestMapper`.
  - `mmx-bootstrap`: the `DelegatedGrantsModuleConfiguration` wiring.
- **Frontend:**
  - `core/api/delegated-grants-api.service.ts`, `features/delegated-grants/delegated-grants-form.component.ts` and its spec. Generated types are regenerated, never hand-edited.
  - The gate: `frontend/package.json` gets the `check:hardcoded-codes` script, prepended to `pretest`. `frontend/scripts/` gets `check-hardcoded-codes.mjs` and its `node:test` self-test, `check-hardcoded-codes.test.mjs`.
- **Docs:** `docs/agents/codebase-map.md` (controller row), Serena `mem:backend/core` / `mem:frontend/core` where they list endpoints or gotchas, `.claude/agents/independent-reviewer.md`, and `docs/playbook/lessons-learned.md`.
- **Data:** none. Existing `delegated_institution_grant` rows, including any for `SIN` on a long-lived local stack, stay as they are.

## Resolved questions

Resolved by the user on 2026-12-18.

1. **Q1, membership re-check on an existing grant. Resolved: create only.** Update and reactivate (and deactivate) do not re-check the client, so a Trader can still manage a grant for a LegalEntity that is no longer a TradingClient of the hub.
2. **Q2, 403 body shape on grant operations** (pre-existing drift, not introduced here). **Resolved: out of scope, filed as a tidiness architecture candidate.** Contract 006 declares `GrantErrorResponse{error: UNAUTHORIZED}` for `403`, but the runtime returns the 002 shape `{error: UNAUTHORIZED_TRADER}`. The new operation inherits this drift.
