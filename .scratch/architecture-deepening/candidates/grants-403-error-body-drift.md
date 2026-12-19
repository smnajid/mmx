Status: needs-triage
Kind: tidiness
Found: 2026-12-18 in grant-client-picker (P1 spec, user decision Q2)

# Contract 006 documents a 403 body the runtime does not return

## Modules / files

- `contracts/006-delegated-institution-grants/openapi.yaml` (`components.responses.ForbiddenError` → `GrantErrorResponse{error: UNAUTHORIZED}`)
- `backend/mmx-adapter-in-rest/.../GlobalExceptionHandler.java` (`UnauthorizedUserException` → 002 `ErrorResponse{error: UNAUTHORIZED_TRADER}`)

## Problem

Every 403 on the grant surface (CRUD, `GET …/trading-clients`) returns the 002 shape
`{error: UNAUTHORIZED_TRADER}`, while contract 006 declares `GrantErrorResponse{UNAUTHORIZED}`.
Clients generated from 006 would mis-parse the body. Fix the contract or the handler in one change.
Related: `openapi.yaml` `info.description` says a ClientRepresentative gets 403 "on every operation
below", but `GET …/client` is ClientRepresentative-only (api-v1.md is correct) — review finding F3,
left unfixed in grant-client-picker because it is a contract edit.

## Comments
