Status: resolved (in `oncall-currency-picker`)
Kind: correctness
Found: 2026-12-19 in chore/agent-guardrails (the new `no-restricted-syntax` lint rule flagged it)

# On-call rate form takes the currency as free text, prefilled with 'EUR'

## Modules / files

- `frontend/src/app/features/oncall-rate-settings/oncall-rate-settings.component.ts` (`addForm.currency: 'EUR'`, `<input type="text" name="currency">`)

## Problem

Currencies are server-owned reference data (managed currency settings, contract 003). The on-call
add form neither offers the managed currencies nor reads its default from them: a Trader can type
any string, and the hard-coded `'EUR'` default assumes EUR is managed on every deployment. Same
class as the grant-client-picker escape ("the UI hard-codes reference data the server owns").

## Direction

Offer the managed currencies as a picker, with no hard-coded default. Trader-visible UX change:
needs an OpenSpec change. Remove the `eslint-disable-next-line` on the `'EUR'` line when fixed.

## Comments

- 2027-01-01 (`oncall-currency-picker`): fixed. The Add rate form offers the hub's active managed
  currencies with none preselected, and the `eslint-disable` line is gone. The server still accepts an
  unmanaged currency on add: see `oncall-rate-server-currency-check.md`.
