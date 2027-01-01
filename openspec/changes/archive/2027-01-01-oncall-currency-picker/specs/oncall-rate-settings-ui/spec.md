# Spec Delta: oncall-rate-settings-ui

## ADDED Requirements

### Requirement: Add rate form offers the active managed currencies

The **Add rate** form SHALL let the Trader choose the currency only from the hub's **active** managed currencies, as returned by `GET /api/v1/settings/currencies` (contract 003). Free text SHALL NOT be accepted. Each option SHALL be identified by its currency `code`, and options SHALL be ordered by `code` ascending. An active managed currency SHALL be offered whatever its enabled notice periods, because the hub's own enabled notice periods do not restrict a TradingClient's OnCall orders, which are priced from the same curves.

The form SHALL NOT contain a hard-coded currency or preselect one: on entry it SHALL show a placeholder, and **Add rate** SHALL be unavailable until one of the offered currencies is selected. The selected currency SHALL stay selected after a rate is added and after the Trader changes the institution.

The managed currencies SHALL be requested only for a Trader scope, including when the active scope becomes Trader while the page is open. The read-only view of a ClientRepresentative SHALL NOT request them.

#### Scenario: Only active managed currencies are offered, in code order

- **WHEN** a Trader opens `/settings/oncall-rates` and the managed currency list returns `USD` (active), `JPY` (inactive), `EUR` (active) and `CHF` (active, no enabled notice periods), in that order
- **THEN** the Currency options are exactly `CHF`, `EUR`, `USD`, in that order

#### Scenario: No currency is preselected

- **WHEN** a Trader opens the page, `EUR` is an active managed currency, and the Trader enters a rate and a value date but no currency
- **THEN** the Currency field shows its placeholder and **Add rate** is unavailable

#### Scenario: Chosen currency is sent

- **WHEN** the Trader selects `USD`, enters a rate and a value date, and submits
- **THEN** the add request carries `currency` `USD`

#### Scenario: Selection is kept after an add and an institution change

- **WHEN** the Trader has added a rate for `USD` and then selects another institution
- **THEN** the Currency field still shows `USD`

#### Scenario: ClientRepresentative view does not request currencies

- **WHEN** a ClientRepresentative opens `/settings/oncall-rates`
- **THEN** no Add rate form is shown and the managed currency list is not requested

#### Scenario: Scope becomes Trader while the page is open

- **WHEN** the page is open with a ClientRepresentative scope and the active scope becomes Trader
- **THEN** the managed currency list is requested and the Add rate form offers its active currencies

---

### Requirement: Add rate form reports currencies that cannot be offered

The Add rate area SHALL tell the Trader why no currency can be chosen:

- **Loading:** the Currency field SHALL be disabled and show that currencies are loading.
- **Failed:** the Currency field SHALL be disabled and the area SHALL show an error with the reason. The error SHALL stay visible when the Trader changes the institution.
- **None active:** when the list holds no active managed currency, the Currency field SHALL be disabled and the area SHALL say so and point to the Currencies settings.

In each of these states **Add rate** SHALL be unavailable. The institution selector, the curve review tree and the cancel of a pending segment SHALL keep working.

#### Scenario: Currencies still loading

- **WHEN** the rate segments have loaded and the managed currency list has not
- **THEN** the Currency field is disabled and shows that currencies are loading, **Add rate** is unavailable, and the review tree is shown

#### Scenario: Currencies fail to load

- **WHEN** the managed currency list request fails
- **THEN** the Add rate area shows an error and **Add rate** is unavailable, while the review tree is shown and a pending segment can still be canceled

#### Scenario: Load error survives an institution change

- **WHEN** the managed currency list request has failed and the Trader selects another institution
- **THEN** the currency error is still shown and the other institution's segments are loaded

#### Scenario: No active managed currency

- **WHEN** the managed currency list is empty, or holds only inactive currencies
- **THEN** the Add rate area says that there is no active managed currency and points to the Currencies settings, and **Add rate** is unavailable

## MODIFIED Requirements

### Requirement: Add rate form syncs to selected curve point

When the trader selects a curve-point node (by expanding or explicitly selecting its header), the **Add rate** form SHALL set **`currency`** and **`noticePeriod`** to match that curve point. The selected curve-point node SHALL be visually distinguished (e.g. selected highlight class). Submitting Add rate SHALL continue to use the existing `POST /api/v1/settings/institutions/{institutionCode}/oncall-rates` contract with those form values.

When the curve point's currency is not an active managed currency, the form SHALL show that currency as not active and **Add rate** SHALL be unavailable until the trader selects an offered currency. A currency selected earlier SHALL NOT remain selected, so that a rate is never added to a curve point other than the one shown. The curve point itself SHALL stay visible in the review tree, and its pending segment SHALL stay cancelable.

#### Scenario: Expanding curve point updates add form

- **WHEN** the trader expands the `EUR · 24H` curve-point node
- **THEN** the Add rate form shows `currency` `EUR` and `noticePeriod` `24H`

#### Scenario: Selected curve point highlighted

- **WHEN** the trader selects `USD · 48H`
- **THEN** that curve-point node carries a visible selected state distinct from unselected nodes

#### Scenario: Curve point in a currency that is not active

- **WHEN** the trader has selected `USD`, then expands `JPY · 24H`, and `JPY` is inactive or no longer in the managed currency list
- **THEN** the Add rate form shows `JPY` as not active, no longer shows `USD`, and **Add rate** is unavailable even with a rate and a value date entered

#### Scenario: Choosing an offered currency recovers the form

- **WHEN** the form shows `JPY` as not active and the trader selects `USD`
- **THEN** **Add rate** becomes available again and the add request carries `currency` `USD`

#### Scenario: Curve point opened before the currencies have loaded

- **WHEN** the trader expands `EUR · 24H` while the managed currency list is loading, and the list then returns `EUR` as active
- **THEN** the Add rate form shows `currency` `EUR` and `noticePeriod` `24H`
