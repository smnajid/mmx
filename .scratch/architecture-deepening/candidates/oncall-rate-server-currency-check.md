Status: needs-triage
Kind: risk
Found: 2027-01-01 in oncall-currency-picker (spec stage; separate change agreed at G1)

# The server accepts an on-call rate for a currency the hub does not manage

## Modules / files

- `backend/mmx-application/.../AddOnCallRateService.java` (`add`)
- `contracts/002-trader-orders-views/openapi.yaml` (`AddOnCallRateRequest.currency`, only `minLength: 1`)

## Problem

`add` checks the institution, the value date and the pending rule, but not the currency. The UI now offers
only active managed currencies, but any other API caller can still add a rate for an unmanaged or inactive
one, and that rate is handed off to the back office. From reading the code (not run): a currency longer than
3 characters should reach the `VARCHAR(3)` column and end in a `500`.

## Direction

Refuse a currency that is not an active managed currency of the hub. Needs a contract 002 error, an
`mmx-application` rule and a change to the `oncall-rate-curve-management` spec.
