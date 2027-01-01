Status: needs-triage
Kind: tidiness
Found: 2027-01-01 in oncall-currency-picker (spec stage, existing behaviour)

# Expand all changes the currency in the on-call Add rate form

## Modules / files

- `frontend/src/app/features/oncall-rate-settings/oncall-rate-settings.component.ts` (`expandAllReview`, `onCurvePointToggle`)

## Problem

**Expand all** opens every curve point, each one fires `toggle`, and `onCurvePointToggle` copies its currency
and notice period into the form. The form ends on the last curve point, replacing what the Trader had chosen.
From reading the code, not reproduced. Only an explicit selection of one curve point should fill the form.
