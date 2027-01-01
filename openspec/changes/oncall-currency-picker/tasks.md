# Tasks: oncall-currency-picker

Sections 1 to 3 belong to **frontend**, section 4 to **docs** (4.2 to the orchestrator). There is no backend or contract task (design.md, *Contract check*).

All frontend work is in `frontend/src/app/features/oncall-rate-settings/oncall-rate-settings.component.ts` and its `.spec.ts`. The scoped loop, run from `frontend/` and called **the component spec** below:

`npx ng test frontend --watch=false --include='src/app/features/oncall-rate-settings/oncall-rate-settings.component.spec.ts'`

A new worktree has no generated types: run `npm run generate:api` once first. Work through the sections in order; each is one red-green slice. Drive the tests through the rendered select and button, not by writing to `addForm`.

## 1. Picker with no default (frontend)

- [x] 1.1 **[frontend]** Write failing cases in `OnCallRateSettingsComponent` (component spec), and flush `GET /api/v1/settings/currencies` in the Trader `beforeEach` with `http.match(…)`, as the other helpers do, so that a missing request does not fail every test. With the list `USD` (active), `JPY` (inactive), `EUR` (active), `CHF` (active, `enabledNoticePeriods: []`), in that order:
  - the enabled options are exactly `CHF`, `EUR`, `USD`, and there is no text input named `currency`;
  - on entry the placeholder is selected, and **Add rate** is disabled with a rate and a value date entered;
  - selecting `USD` enables it, and the POST body carries `currency: 'USD'` (rewrite the existing "adds a rate via API" case this way);
  - after the add succeeds, and again after `onInstitutionChange('CITI-01')`, the field still shows `USD`;
  - a ClientRepresentative causes no currency request; when a signal-backed `isTrader` turns true on the open page, the request is made and its active currencies are offered.

  Red is an assertion failure, not a compile error. Only the ClientRepresentative half of the last case passes from the start; it guards 1.3. Command: the component spec
- [x] 1.2 **[frontend]** Remove the `eslint-disable-next-line no-restricted-syntax` comment from the component, leaving `'EUR'` in place, and run `npx eslint src/app/features/oncall-rate-settings`. It must fail on that line: this shows the lint rule guards the fix
- [x] 1.3 **[frontend]** Implement until green (design D1, D2, D5): inject `CurrencySettingsApiService`, load through an effect on the Trader role, keep the active entries sorted by `code`, replace the text input with a `settings-select` and a disabled "Select…" placeholder, and start `addForm.currency` at `''`. Also done when the command in 1.2 passes and `grep -n eslint-disable` finds nothing in the component

## 2. Curve point whose currency is not offered (frontend)

- [x] 2.1 **[frontend]** Write failing cases in the component spec, with `JPY` first inactive and then absent from the list:
  - `USD` selected, then `JPY · 24H` expanded: the field shows `JPY` as not active, no longer shows `USD`, **Add rate** is disabled with a rate and a value date entered, and submitting the form sends no POST;
  - selecting `USD` afterwards enables **Add rate** and posts `USD`;
  - `EUR · 24H` expanded before the currency list is flushed: once flushed, the field shows `EUR` and the notice period `24H`.

  The last case may already pass after 1.3; then show that it can fail by breaking the sync by hand. Keep the existing sync and highlight case, and extend it to assert the rendered field. Command: the component spec
- [x] 2.2 **[frontend]** Implement until green (design D3): `canSubmitAdd()` requires an offered currency, and the select renders the disabled "not active" option for a loaded list that lacks the form's currency. Leave `onCurvePointToggle` as it is

## 3. Loading, failure and empty list (frontend)

- [x] 3.1 **[frontend]** Write failing cases in the component spec. In each, **Add rate** is disabled and the review tree is shown:
  - list not flushed: the field is disabled and shows that currencies are loading;
  - list fails with `503` and `{error: 'HUB_REFERENCE_DATA_UNAVAILABLE', message: 'Hub unavailable'}`: the Add rate card shows an alert with `Hub unavailable`, a pending segment can still be canceled, and after an institution change the alert is still there and the new segments are loaded;
  - list is `[]`, and list holds only an inactive currency: the card says there is no active managed currency and links to `/settings/currencies`.

  Command: the component spec
- [x] 3.2 **[frontend]** Implement until green (design D4): a list signal that is `null` until loaded, a separate `currencyError` signal, and the loading, failure and empty texts shown beside the field. Use the existing `settings-state` and `settings-error` classes

## 4. Candidate (docs)

- [ ] 4.1 **[docs]** In `.scratch/architecture-deepening/candidates/oncall-currency-free-text.md`, set `` Status: resolved (in `oncall-currency-picker`) `` and add a dated `## Comments` entry: fixed by the picker, while the server still accepts an unmanaged currency. `docs/agents/issue-tracker.md` defines no closing step, so this follows `scheduling-shared-relay-thread.md`. Verify with `grep -n '^Status:'` on the file
- [x] 4.2 **[orchestrator]** Add one line to the checklist in `.claude/agents/independent-reviewer.md`: flag a free-text input for a code the server owns (approved at G1)

## 5. Final verification

- [ ] 5.1 Run full `cd backend && mvn test` — all modules green (run by CI; no backend file changes)
- [ ] 5.2 Run `npm run test` in `frontend/` — green (includes lint)
- [ ] 5.3 `npm run verify:contracts` and `openspec validate --all --strict` — green, with no change under `contracts/` or `backend/` in the diff
- [ ] 5.4 On the running LODH stack, as a Trader on `LOC` at `/settings/oncall-rates`: nothing is preselected, the options match the active entries on `/settings/currencies`, a rate can be added with a chosen currency, and after deactivating a currency its curve point shows it as not active (reactivate it afterwards)
