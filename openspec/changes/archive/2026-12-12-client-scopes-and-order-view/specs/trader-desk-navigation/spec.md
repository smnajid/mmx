## ADDED Requirements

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

## MODIFIED Requirements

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
