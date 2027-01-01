# Proposal: oncall-currency-picker

## Why

The **Add rate** form on `/settings/oncall-rates` takes the currency as free text, prefilled with `EUR`. Managed currencies are reference data owned by the TradingHub, so a Trader can add a rate for a currency the hub does not manage, and `EUR` is offered even where it is not managed. This is the same class as the grant-client-picker escape: the UI hard-codes reference data the server owns. Source: `.scratch/architecture-deepening/candidates/oncall-currency-free-text.md`.

## What Changes

- **Currency becomes a picker.** It offers the hub's **active** managed currencies, in code order, read from the existing `GET /api/v1/settings/currencies`.
- **No default.** On entry nothing is selected, and **Add rate** stays unavailable until the Trader has a currency selected.
- **Opening a curve point still fills the form.** If its currency is not an active managed currency, the form shows that and **Add rate** stays unavailable. Today the same action submits that currency.
- **Loading, failure and an empty catalog are visible** in the Add rate area, and the rest of the page keeps working.
- **Lint exception removed.** The `eslint-disable-next-line no-restricted-syntax` on the `'EUR'` default goes with it.

Unchanged: the add request and its contract, the notice period choices, and what the form keeps after a successful add or an institution change (it keeps the Trader's values).

**Changed behaviour for Traders:** a rate can no longer be added from this screen for an inactive or unmanaged currency. See decision 1.

Stack and boundaries: Angular 21 standalone component in `frontend/` only. No change to the Spring Boot 4 backend, its hexagonal modules, Flyway, or any contract: contracts 002 and 003 already carry every field needed (design.md, *Contract check*). Strict TDD, tests first in Vitest.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `oncall-rate-settings-ui`:
  - New requirement: the Add rate form offers the active managed currencies, with none preselected.
  - New requirement: the Add rate form reports when currencies are loading, could not be loaded, or do not exist.
  - Modified requirement "Add rate form syncs to selected curve point": covers a curve point whose currency is not offered.

## Impact

- **Frontend:** `frontend/src/app/features/oncall-rate-settings/oncall-rate-settings.component.ts` and its spec. `CurrencySettingsApiService.list` is reused as it is.
- **Backend, contracts, data:** none.
- **Docs:** the candidate file is marked resolved. `CONTEXT.md`, `docs/agents/codebase-map.md` and the Serena memories do not describe this field and stay as they are.

## Assumptions

- The selected currency stays selected after a successful add and after an institution change, as today. Managed currencies belong to the hub LegalEntity, not to an institution, so the selection stays valid.
- A failed currency load is retried by reopening the page. No other settings screen has a retry control.

## Decisions at G1 (2027-01-01)

1. **Inactive managed currencies are not offered.** The delegated grants form and the PM order-creation options offer only active currencies, and every order operation on an inactive currency is already refused (`OrderAgainstCurrencyPolicy.java:50-57`). Accepted cost: a confirmed OnCall rate also refreshes in-life contracts, so to change the rate of a contract in a deactivated currency a Trader must first reactivate the currency, which also reopens intake for it.
2. **Server-side refusal of an unmanaged currency is a separate change**, filed as a candidate. Today `AddOnCallRateService` checks the institution, the value date and the pending rule, but not the currency. Enforcing it needs a contract 002 error, an `mmx-application` rule and a change to `oncall-rate-curve-management`.
3. **The reviewer checklist also flags a free-text field for a server-owned code**: one line in `.claude/agents/independent-reviewer.md`, in this change's PR.
