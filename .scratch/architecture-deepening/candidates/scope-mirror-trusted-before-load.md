Status: needs-triage
Kind: tidiness
Found: 2027-01-01 in oncall-currency-picker (P6 review, finding 3)

# Pages act on the local scope mirror before the server has confirmed it

## Modules / files

- `frontend/src/app/core/trader/trader-context.service.ts` (`DEFAULT_ACTIVE_SCOPE`, `loadScopes`)
- `frontend/src/app/features/oncall-rate-settings/oncall-rate-settings.component.ts` (currency load effect)

## Problem

In a new tab the mirror falls back to a Trader scope until `loadScopes()` answers, and nothing tells a page
that the scope is unconfirmed. A ClientRepresentative who opens `/settings/oncall-rates` directly can therefore
trigger the managed currency request that the spec reserves for Traders. The result is discarded, so the harm
is one wasted read (a live hub call on a cross-Organisation client).

## Direction

Expose whether the scope is confirmed, including what a page does when `loadScopes()` fails. Gating this one
page on `heldScopes` would leave a Trader's picker loading forever after such a failure.
