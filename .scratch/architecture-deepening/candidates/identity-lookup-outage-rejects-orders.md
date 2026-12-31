Status: needs-triage
Kind: risk
Found: 2026-12-31 in save-client-order-before-leg-a (P6 review)

# An unreachable account lookup rejects the client-side order

## Modules / files

- `backend/mmx-adapter-out-integration/.../ExternalIdentityGatewayAdapter.java`
- `docs/adr/0007-cross-org-trust-boundary.md` (Consequences)

## Problem

A timeout, a refused connection or a non-200 answer from the identity endpoint is reported as "account not found",
so the order is saved `REJECTED` for good. ADR 0007 says that case is a transport failure and the order stays
`Received`. Code and ADR disagree since before `save-client-order-before-leg-a`. Needs a product decision:
separate "unreachable" from "not found" and retry the lookup, or correct the ADR.
