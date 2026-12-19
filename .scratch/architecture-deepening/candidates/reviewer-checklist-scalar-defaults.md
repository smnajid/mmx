Status: needs-triage
Kind: tidiness
Found: 2026-12-19 in grant-client-picker (P6 review, out of scope note)

# Existing scalar domain-code defaults now count as review findings

## Modules / files

- `.claude/agents/independent-reviewer.md` (new Contract parity line: hard-coded server-owned codes, "including scalar defaults")
- `frontend/src/app/core/trader/trader-context.service.ts:16` (`DEFAULT_ACTIVE_SCOPE` 'LOC')
- `frontend/src/app/features/widget-playground/widget-playground.component.ts:472` (dev playground defaults)

## Problem

The checklist line added by grant-client-picker will flag these pre-existing defaults in every later
review touching those files. Either read them from the server (session scope already has an endpoint)
or record them as accepted exceptions, so reviews don't keep re-raising them.

## Comments
