Status: needs-triage
Kind: correctness
Found: 2027-01-01 in oncall-currency-picker (P6 proof, existing behaviour on main)

# A ClientRepresentative never sees the on-call rate curves

## Modules / files

- `frontend/src/app/features/oncall-rate-settings/oncall-rate-settings.component.ts` (the curve tree sits inside the `trader.isTrader()` block)

## Problem

On `/settings/oncall-rates` a ClientRepresentative reads "Read-only view of hub OnCall rate curves for your
onboarded institutions" and can select an institution. The page requests its segments, but shows nothing:
the whole curve tree is rendered for a Trader only. `oncall-rate-curve-management` says a ClientRepresentative
reads the hub's curves, and the server answers the request.

## Direction

Show the curve tree, without cancel, to a ClientRepresentative. Specify it in `oncall-rate-settings-ui`.
