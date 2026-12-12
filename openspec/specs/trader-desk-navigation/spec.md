# trader-desk-navigation Specification

## Purpose

Trader-facing desk navigation: two-tier tabs (**ON-CALL** / **Term** primary, **Received** / **Assigned** / **Executed** sub-tabs) in the main content area, with routing and highlight behaviour aligned to feature 002.

## Requirements

### Requirement: Two-tier desk tabs in main content

The trader application SHALL expose desk navigation as two visible tab tiers placed in the **main content area** below the application header (not in the header): (**1**) primary tabs **ON-CALL** and **Term**, and (**2**) sub-tabs **Received**, **Assigned**, and **Executed** scoped to the active primary tab. Primary tab labels SHALL NOT include the word “Workspace”. Routing SHALL continue to use paths `/oncall/{queue}` and `/term/{queue}` with `queue` ∈ {`received`, `assigned`, `executed`}. **Received** routes SHALL load the shared Received list shell (same structural pattern as Executed thin wrappers).

The application header (brand and trader identity row) SHALL contain **Desk** and **Settings** entries for navigation between desk queues and the settings area. Desk primary and sub-tabs SHALL remain in the main content area only and MUST NOT be moved into the header.

#### Scenario: Primary tabs use ON-CALL and Term labels

- **WHEN** the trader views any desk queue screen
- **THEN** the primary tab strip shows **ON-CALL** and **Term** and does not show “Workspace” in tab labels

#### Scenario: Sub-tabs visible under active primary

- **WHEN** the trader is on `/term/assigned`
- **THEN** **Term** is the active primary tab and **Assigned** is the active sub-tab, and **Received** and **Executed** sub-tabs remain visible

#### Scenario: Navigation sits below brand header

- **WHEN** the trader loads the application shell on a desk queue route
- **THEN** the top header contains brand, trader identity, and **Desk** / **Settings** navigation entries, and both desk tab tiers appear at the top of the main content region above the queue list

#### Scenario: Received routes use shared list shell

- **WHEN** the trader selects **Term** then **Received**
- **THEN** routing resolves to `/term/received` using the shared Received list component for the Term workspace (not a standalone duplicate Term-only list implementation)

---

### Requirement: Dual-tier active indication on all desk queues

On every desk queue screen (Received, Assigned, Executed for the active primary tab), the UI SHALL visually distinguish **both** the active primary tab (**ON-CALL** or **Term**) **and** the active sub-tab. This SHALL apply when the trader navigates directly to Assigned or Executed, not only from Received.

#### Scenario: Assigned shows both tiers active

- **WHEN** the trader opens `/oncall/assigned`
- **THEN** **ON-CALL** and **Assigned** appear as the selected tabs

#### Scenario: Executed on Term shows both tiers active

- **WHEN** the trader opens `/term/executed`
- **THEN** **Term** and **Executed** appear as the selected tabs

---

### Requirement: Order details preserve tab context

When the trader opens order details from a queue list via **View**, the same primary tab and sub-tab SHALL remain visually indicated as active. The back control SHALL return to that queue. When order details are opened without `ws` and `queue` query parameters, no queue-specific tab selection is required until the trader navigates; back MAY fall back to default desk entry (**ON-CALL** > **Received**).

#### Scenario: Details from Term Assigned keep highlight

- **WHEN** the trader opens order details from `/term/assigned` (including via **View** with `?ws=term&queue=assigned`)
- **THEN** **Term** and **Assigned** remain active in desk navigation and back returns to Term Assigned

#### Scenario: Details without context do not force selection

- **WHEN** the trader opens `/orders/{id}` without `ws` or `queue` query parameters
- **THEN** neither primary nor sub-tab is required to show as selected

---

### Requirement: Default primary tab ON-CALL per session

Each new authenticated session (or default application entry) SHALL open with **ON-CALL** as the active primary tab. Primary tab choice SHALL NOT persist across logout or session boundary. A full page reload SHALL return to the default route mapping (**ON-CALL** > **Received** unless the URL path specifies otherwise).

#### Scenario: Fresh session lands on ON-CALL Received

- **WHEN** the trader starts a new session and opens the application root
- **THEN** the active primary tab is **ON-CALL** and the default sub-tab is **Received**

#### Scenario: Prior session Term not restored

- **WHEN** the trader used **Term** in a prior session and starts a new session
- **THEN** the desk opens on **ON-CALL** (not **Term**)

---

### Requirement: Responsive desk tabs on narrow viewports

On viewports where horizontal space is insufficient to show all tabs on one line, each tab tier SHALL remain visible and usable via **horizontal scrolling** within its row. Sub-tabs SHALL NOT be collapsed behind a menu or hidden until a primary tab is chosen. Tab controls SHALL meet a minimum touch-friendly height (approximately 44 CSS pixels).

#### Scenario: Narrow viewport keeps both tab rows

- **WHEN** the viewport width is 320px and the trader is on `/oncall/executed`
- **THEN** both primary and sub-tab rows are present and **Executed** can be reached without losing the sub-tab row

#### Scenario: Sub-tabs not hidden on mobile

- **WHEN** the viewport is below the desktop breakpoint
- **THEN** Received, Assigned, and Executed sub-tabs remain visible (not moved exclusively into an overflow menu)

---

### Requirement: Header provides Desk and Settings navigation

The application header SHALL expose role-appropriate navigation entries, all with consistent header styling (typography, colour, hover, active state) aligned with the MMx shell:

- For a **Trader** (the active LegalEntity is a TradingHub): one entry that returns to the **desk** (order queues) and one that opens **settings**.
- For a **ClientRepresentative** (a TradingClient): an **Orders** entry that opens the client order view (`/client/orders`) and a **Settings** entry. The header SHALL NOT show the **Desk** entry.

On any route under `/settings`, the **Settings** entry SHALL appear active. On desk queue routes, the **Desk** entry SHALL appear active. On `/client/orders` routes and on an order detail opened from there, the **Orders** entry SHALL appear active. The header MUST NOT show a separate **Currencies** link (currencies are reached via the Settings hub).

#### Scenario: Desk link visible on settings

- **WHEN** a Trader (TradingHub) is on `/settings/institutions` or `/settings/currencies`
- **THEN** a **Desk** header entry is visible and navigates away from settings

#### Scenario: Settings link active on settings routes

- **WHEN** the user is on any `/settings` route (including `/settings/currencies` or `/settings/institutions`)
- **THEN** the **Settings** header entry is visually indicated as active

#### Scenario: Desk link active on queue routes

- **WHEN** a Trader is on `/term/received`
- **THEN** the **Desk** header entry is visually indicated as active and **Settings** is not active

#### Scenario: Desk entry hidden for ClientRepresentative

- **WHEN** the active role is `ClientRepresentative` (a TradingClient)
- **THEN** the header shows **Orders** and **Settings** and does not show a **Desk** entry

#### Scenario: Orders link active on the client order view

- **WHEN** a ClientRepresentative is on `/client/orders`
- **THEN** the **Orders** header entry is visually indicated as active and **Settings** is not active

### Requirement: Role-gated desk route access

The application SHALL gate desk queue routes (`/oncall/{queue}` and `/term/{queue}`) to sessions whose active role is **Trader** on a TradingHub. A session whose active role is **ClientRepresentative** SHALL be blocked from desk routes and redirected to its client order view (`/client/orders`). Desk queue tab strips SHALL not render for a ClientRepresentative. The client order view routes (`/client/orders`) SHALL be gated to **ClientRepresentative** sessions. A Trader SHALL be redirected from them to the desk.

#### Scenario: ClientRepresentative redirected from desk

- **WHEN** a ClientRepresentative navigates to `/oncall/received`
- **THEN** the application blocks the route and redirects to `/client/orders`

#### Scenario: Trader reaches desk queue

- **WHEN** a Trader on a TradingHub navigates to `/term/assigned`
- **THEN** the desk queue renders with the two-tier tabs as specified

#### Scenario: Trader redirected from the client order view

- **WHEN** a Trader navigates to `/client/orders`
- **THEN** the application blocks the route and redirects to the desk

---

### Requirement: Return from settings restores desk context

When the trader navigates from a desk queue screen to settings, the application SHALL remember that desk URL. Activating the **Desk** header entry or an explicit **Back to desk** control on a settings list SHALL navigate to the remembered URL. If no desk URL was remembered, navigation SHALL fall back to `/oncall/received`.

#### Scenario: Return to Term Assigned after visiting settings

- **WHEN** the trader was on `/term/assigned`, opened **Settings** from the header, then activates **Desk**
- **THEN** the application navigates to `/term/assigned`

#### Scenario: Default desk when no prior queue

- **WHEN** the trader opens Settings directly (no prior desk route in the session)
- **THEN** activating **Desk** navigates to `/oncall/received`

#### Scenario: Institution list offers back to desk

- **WHEN** the trader views the institution settings list
- **THEN** a visible **Back to desk** control (and/or **Desk** header) returns to the desk without requiring browser back

---

### Requirement: Settings routes hide desk queue tabs

When the trader is on any settings route (`/settings` and children, including currencies and institutions), the application SHALL hide the two-tier desk queue tab strip. Opening settings MUST NOT change ON-CALL or Term primary tab routing on desk routes.

#### Scenario: Desk tabs hidden on institution settings

- **WHEN** the trader is on the institution settings list or onboard screen
- **THEN** ON-CALL and Term desk queue tabs are not shown

#### Scenario: Desk tabs hidden on currency settings

- **WHEN** the trader is on the currency settings list or edit screen
- **THEN** ON-CALL and Term desk queue tabs are not shown

#### Scenario: Desk queue routes retain two-tier tabs

- **WHEN** the trader navigates to `/oncall/received` or `/term/assigned`
- **THEN** the two-tier desk tab model behaves as on desk queue screens

---

### Requirement: Settings hub sub-navigation for catalog areas

Within settings, the application SHALL expose sub-navigation for reference-data and rate areas: **Currencies**, **Institutions**, **Term rates**, and **OnCall rates**. Selecting a section SHALL route to `/settings/currencies`, `/settings/institutions`, `/settings/term-rates`, or `/settings/oncall-rates` respectively without leaving the settings shell.

#### Scenario: Sub-nav visible on institution list

- **WHEN** the trader is on `/settings/institutions`
- **THEN** settings sub-navigation shows **Currencies**, **Institutions**, **Term rates**, and **OnCall rates** with **Institutions** indicated as active

#### Scenario: Navigate from currencies to institutions

- **WHEN** the trader is on `/settings/currencies` and selects **Institutions** in sub-nav
- **THEN** routing navigates to `/settings/institutions`

#### Scenario: Navigate to term rates from settings sub-nav

- **WHEN** the trader is on any settings route and selects **Term rates** in sub-nav
- **THEN** routing navigates to `/settings/term-rates`

#### Scenario: Navigate to oncall rates from settings sub-nav

- **WHEN** the trader is on any settings route and selects **OnCall rates** in sub-nav
- **THEN** routing navigates to `/settings/oncall-rates`

#### Scenario: Default settings entry opens currencies

- **WHEN** the trader activates **Settings** from the header without a prior settings path
- **THEN** the application navigates to `/settings` or `/settings/currencies` per product default (documented in quickstart)

---

### Requirement: Scope switcher lists the server-held scopes

The application shell's scope switcher SHALL list the scopes returned by `GET /api/v1/session/scopes`, which are the user's held scopes on this deployment's Organisation. It SHALL show the server's active scope as selected. It SHALL NOT use a hard-coded scope list. The switcher SHALL load the scopes when the shell starts and again when the user identity changes. If the read fails, the switcher SHALL keep the last known list and not invent scopes. Selecting a scope SHALL re-scope the session as today. When the new role is ClientRepresentative, the application SHALL navigate to the client order view.

#### Scenario: CGEG switcher offers CGD

- **WHEN** the shell starts on the CGEG deployment for `demo-trader`
- **THEN** the switcher offers `CGD · Client rep` as selected and does not offer `LOC · Trader` or `PAR · Client rep`

#### Scenario: LODH switcher offers LOC and PAR

- **WHEN** the shell starts on the LODH deployment for `demo-trader`
- **THEN** the switcher offers `LOC · Trader` and `PAR · Client rep`

#### Scenario: Switching to a client scope opens the client orders

- **WHEN** on LODH the user switches from `LOC · Trader` to `PAR · Client rep`
- **THEN** the session is re-scoped and the application shows `/client/orders`
