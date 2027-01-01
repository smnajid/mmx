# Design: oncall-currency-picker

## Context

See proposal.md, *Why*. What the code and contracts say today:

- **Form.** `oncall-rate-settings.component.ts` keeps the add form in a plain `addForm` object bound with `ngModel` (lines 288-294). `canSubmitAdd()` only checks that the currency is not blank (line 324). `onCurvePointToggle` copies the curve point's currency and notice period into the form (lines 400-401).
- **Which currencies, in what order.** `GET /api/v1/settings/currencies` returns active **and** inactive entries, told apart by `active` (`managed-currency-settings`, "Deactivated currency remains in list"). The backend sorts by code (`SpringDataManagedCurrencyRepository.findByLegalEntityCodeOrderByCodeAsc`), but contract 003 does not promise an order.
- **Who may call it.** Any active scope. The controller resolves the hub and applies no role check on the list (`CurrencySettingsController.java:48-55`); only the mutations call `ensureTrader`. A Trader reads their own hub's catalog locally. A ClientRepresentative reads the connected hub's, which is a live remote call on a cross-Organisation client.
- **What the server checks on add.** The institution exists, the value date is not in the past, and no pending segment exists (`AddOnCallRateService.java:39-46`). The currency only has to be non-blank (contract `minLength: 1`, `OnCallCurveKey`). The column is `VARCHAR(3)` (`V13`) and no exception handler covers a database error, so a longer string should end in a `500`. That last point comes from reading the code, not from a run.
- **Nearest existing pattern.** `delegated-grants-form.component.ts` offers active currencies in a `<select>` with a disabled "Select…" placeholder.
- **Shared error banner.** The page's `error` signal is cleared by every add, cancel and institution change.

## Goals / Non-Goals

**Goals:** one source of truth for what can be submitted (the loaded list), and no state in which the field shows one currency while another is sent.

**Non-Goals:** server-side enforcement (proposal, decision 2); limiting notice periods to those enabled for the currency; validating the institution; changing what **Expand all** does to the form; moving the form to reactive forms.

## Decisions

### D1. Reuse the service and the select pattern, not the grants form's loading

The component injects `CurrencySettingsApiService`, keeps the entries with `active: true`, and renders them as in the grants form. The currencies load on their own, next to the institutions request.

*Rejected: `forkJoin` with the institutions, as the grants form does.* One failed currency read would then take the whole page down, and the curves must stay usable.
*Rejected: a shared picker component.* Two small selects with different form styles do not justify one yet.

The component sorts by `code` itself, because the contract does not promise an order. The review tree already sorts its nodes the same way. This avoids a contract edit for one line.

### D2. Load when the scope is Trader, not once at startup

The load runs in an `effect` on a `computed` of `trader.isTrader()`. The scope in `TraderContextService` is a local mirror that can become Trader after the page has opened: on the scope switcher, on a change of user id, or when a stale cached scope is corrected (`app.ts` uses an effect for the same reason). A check in `ngOnInit` would then show the Add rate form with a picker that never fills. The `computed` keeps a re-bound but unchanged role from requesting the list again.

*Rejected: always load.* It is one line shorter, but on a cross-Organisation client every ClientRepresentative visit would make a live hub call whose result is never shown.

### D3. `addForm.currency` stays the only state; "offered" is derived

`addForm.currency` starts as `''`. `canSubmitAdd()` requires it to be one of the offered codes instead of non-blank. `onCurvePointToggle` is unchanged: it still copies the curve point's currency. When the list has loaded and the form's currency is not in it, the select renders one extra **disabled, selected** option such as `JPY — not active`.

This covers the curve point opened before the list arrives without extra code, since the check runs again when the list changes. It also removes a trap: an Angular `<select>` bound to a value with no matching option renders blank while the model keeps the value, so the old non-blank check would submit a currency the Trader cannot see.

*Rejected: clear the currency and keep a separate "not offered" message.* That is a second state to reset on every path.
*Rejected: keep the earlier selection.* The highlighted curve point and the form would then disagree, and the rate would go to the wrong curve.

### D4. Currency load errors have their own signal

A `currencyError` signal is shown inside the Add rate card (`role="alert"`, `settings-error`), with the message taken as elsewhere: `err?.error?.message ?? err?.message ?? 'Failed to load currencies'`. The shared `error` banner would lose it at the next institution change. The list signal is `null` until loaded, which separates "loading" from "empty". The empty state links to `/settings/currencies`.

The loading, failure and empty texts are rendered beside the field, not as options: a curve point opened in the meantime changes the selected value, and an option would then no longer be shown.

### D5. Notice periods do not filter the currencies

A currency with no enabled notice period on the hub is still offered. `pm-order-creation-options` says the hub's own enabled notice periods SHALL NOT restrict a TradingClient, and its OnCall orders need an open segment on the hub's curve. Hiding such a currency would stop the Trader from maintaining a rate that clients still use.

### Placement and tests

Everything is in `frontend/src/app/features/oncall-rate-settings/`. No backend module, port or dependency direction changes, and no code generation input changes. Tests are component tests in `oncall-rate-settings.component.spec.ts`, driven through the rendered select and button rather than by writing to `addForm`. No Cypress test: the one e2e spec does not visit this page, and no scenario needs a real server.

## Contract check

No contract change is needed. `contracts/003-managed-currency-settings/openapi.yaml` and `contracts/002-trader-orders-views/openapi.yaml`, with their `api-v1.md` mirrors, already carry every field.

| Requirement / scenario | Contract path and field | Status |
|---|---|---|
| Options are the managed currencies | 003 `GET /api/v1/settings/currencies` → `200` `ManagedCurrencyResponse[].code` | OK |
| Only active ones are offered | 003 `ManagedCurrencyResponse.active` (required) | OK |
| Code order | 003 promises no order; sorted in the component (D1) | OK |
| Trader scope may read the list | 003 `api-v1.md`, "Role-scoped semantics" | OK |
| Loading fails | 003 `503` `SettingsErrorResponse.message`; any other failure uses the same fallback text | OK |
| No active managed currency | 003 `200`, "Catalog entries (may be empty)" | OK |
| Chosen currency is sent | 002 `POST …/oncall-rates`, `AddOnCallRateRequest.currency` (string, `minLength: 1`) | OK |
| Curve point sets currency and notice period | 002 `OnCallRateSegmentResponse.currency`, `.noticePeriod` | OK |
| Cancel still works | 002 `POST …/oncall-rates/{segmentId}/cancel` | OK |

No Kafka message is touched.

## Risks / Trade-offs

- [A Trader can no longer change the rate of a deactivated currency that still has in-life contracts] → reactivate the currency first. This is the main product choice; see proposal, decision 1.
- [The API still accepts an unmanaged currency] → separate change; see proposal, decision 2. Until then, the project rule "a picker reads its options from the server, and the server enforces the same set" is only half met.
- [Curve points already stored under an unmanaged currency] → they stay visible and cancelable, and the form shows the currency as not active.
- [**Expand all** fills the form with a currency] → existing behaviour: each opened node fires `toggle`, so the form ends on the last curve point. The value is visible and is a real curve point, so it is left alone here and reported as a follow-up.
- [Switching from one hub's Trader scope to another's with the page open keeps the old list] → the institutions on this page have the same limit today. Each deployment has one hub.

## Migration Plan

Frontend only, no data change. Rollback is reverting the commit.

## Escape class

The defect was found after merge by the lint rule added in `chore/agent-guardrails`. For the PR:

`Escape class: missing gate, same class as grant-client-picker ("the UI hard-codes reference data the server owns") → remedy: the no-restricted-syntax lint rule and the reviewer checklist line already cover it; this change removes the last exception that hid a real defect.`

Neither catches a free-text input for such a code; see proposal, decision 3.

## Related architecture candidates

- `outbound-http-body-timeout.md` (risk) — a stalled reply can block a thread in outbound calls, including `RemoteReferenceDataHttp`, which serves currency reads on a cross-Organisation client — not addressed by this design; D2 keeps the ClientRepresentative view from adding such a call
- `oncall-currency-free-text.md` (correctness) — free-text currency prefilled with `'EUR'` — addressed by this design
- `reviewer-checklist-scalar-defaults.md` (tidiness) — other hard-coded code defaults, including the one in `TraderContextService` — not addressed by this design

From the backlog in `.scratch/architecture-deepening/PRD.md`:

- 5, *OnCall rate curve aggregate* — curve rules are spread over four layers, including this page's grouping helper — not addressed; the change adds no curve rule to the frontend
- 7, *Hub-scoped reference-data reads* — some services read all hubs' currencies — not addressed; the list this design uses is already scoped to the hub
- Smaller items: `CurrencySettingsController` lists currencies without the application layer, and `global-accounts-form.component.ts` takes a client code as free text — not addressed

`01-unified-intake-architecture.md` and `02-routed-outcome-propagation-architecture.md` do not cover these modules.
