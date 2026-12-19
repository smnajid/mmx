## MODIFIED Requirements

### Requirement: TradingHub delegates an institution to a TradingClient per currency

A TradingHub SHALL delegate one of its native onboarded institutions to a connected TradingClient for a given currency by creating a **delegated institution grant** keyed by `(hubInstitutionCode, clientLegalEntityCode, currency)`. A grant SHALL carry an `enabledTenors` set (Term workspace) and an `enabledNoticePeriods` set (OnCall workspace). A grant SHALL be **independent of the hub's own intake enablement**: the hub MAY enable a tenor or notice period for a client while it is off for the hub's own desk, and MAY keep one on for its own desk while withholding it from a client. A grant SHALL reference a hub-native institution that is active; a grant SHALL NOT be created for an inactive or unknown hub institution. A grant's `clientLegalEntityCode` SHALL be one of the **TradingClients of the granting hub**: a LegalEntity with the TradingClient role whose connected hub is the active scope's LegalEntity, whatever its Organisation (a cross-Organisation TradingClient such as `CGD@CGEG` connected to `LOC@LODH` qualifies). Grant creation SHALL reject any other `clientLegalEntityCode` (an unknown code, a TradingHub, or a TradingClient of another hub) with `400` and error `VALIDATION_ERROR`, and SHALL persist nothing. The check applies to creation only: reading, updating, deactivating, and reactivating an existing grant SHALL NOT re-check the client, so grants created before this rule keep working unchanged. Only a user with the Trader role on the TradingHub SHALL create, update, or delete a grant.

#### Scenario: Hub grants an institution to a client for a currency

- **WHEN** a Trader on TradingHub `LOC` creates a grant for hub institution `BNP` to TradingClient `PAR` for `EUR` with `enabledTenors` `["1M","3M"]`
- **THEN** the grant is persisted keyed by `(BNP, PAR, EUR)` with those enabled tenors and an empty `enabledNoticePeriods`

#### Scenario: Hub grants an institution to a cross-Organisation client

- **WHEN** a Trader on TradingHub `LOC` (Organisation `LODH`) creates a grant for hub institution `BNP` to `CGD`, a TradingClient of Organisation `CGEG` connected to `LOC`, for `EUR`
- **THEN** the grant is persisted keyed by `(BNP, CGD, EUR)` and the response is `201`

#### Scenario: Grant for a code that is not a TradingClient of the hub rejected

- **WHEN** a Trader on TradingHub `LOC` creates a grant with `clientLegalEntityCode` `SIN`, which is not a LegalEntity connected to `LOC` as a TradingClient
- **THEN** the system responds `400` with error `VALIDATION_ERROR` and no grant is persisted

#### Scenario: Grant to the hub itself rejected

- **WHEN** a Trader on TradingHub `LOC` creates a grant with `clientLegalEntityCode` `LOC`
- **THEN** the system responds `400` with error `VALIDATION_ERROR` and no grant is persisted

#### Scenario: Grant to another hub's TradingClient rejected

- **WHEN** a Trader on TradingHub `LOC` creates a grant for a TradingClient whose connected hub is a different TradingHub
- **THEN** the system responds `400` with error `VALIDATION_ERROR` and no grant is persisted

#### Scenario: Existing grant for a former client stays manageable

- **WHEN** a grant `(BNP, XYZ, EUR)` exists and `XYZ` is not (or no longer) a TradingClient of `LOC`, and a Trader on `LOC` updates its enabled sets, deactivates it, or reactivates it
- **THEN** each operation succeeds as before and the client is not re-checked

#### Scenario: Grant is independent of hub intake enablement

- **WHEN** `LOC` has tenor `1M` disabled for its own desk on `EUR` but the grant to `PAR` includes `enabledTenors` `["1M"]`
- **THEN** the grant is accepted and `PAR` may intake `EUR`/`1M` orders routed to `LOC`

#### Scenario: Grant for an inactive hub institution rejected

- **WHEN** a Trader attempts to grant hub institution `OLD` that is inactive
- **THEN** the system rejects the grant creation and no grant is persisted

#### Scenario: Only a TradingHub Trader may manage grants

- **WHEN** a `ClientRepresentative` on `PAR` attempts to create or update a grant
- **THEN** the system rejects the request (authorisation error) and no grant is changed

## ADDED Requirements

### Requirement: Trader lists the hub's TradingClients

The system SHALL expose a read operation for a Trader on a TradingHub that lists the **TradingClients of the active scope's hub**: every LegalEntity with the TradingClient role whose connected hub is the active scope's LegalEntity. The list SHALL include TradingClients of other Organisations (hub-owned membership spans Organisations, per `legal-entity-tenancy`), and SHALL exclude TradingHubs and TradingClients connected to another hub. Each entry SHALL carry the client's `legalEntityCode` and `organisationCode`. Entries SHALL be ordered by `legalEntityCode` ascending. The list MAY be empty. It SHALL be the same set the grant-creation rule accepts as `clientLegalEntityCode`. Like hub grant CRUD, the operation SHALL be Trader-only: a `ClientRepresentative` SHALL receive `403`. The operation SHALL be defined contract-first as `GET /api/v1/settings/delegated-grants/trading-clients` in `contracts/006-delegated-institution-grants/openapi.yaml`, with its prose mirror in `api-v1.md`, before the controller and frontend change.

#### Scenario: Hub lists local and cross-Organisation TradingClients in code order

- **WHEN** on the LODH deployment, `PAR` (`LODH`) and `CGD` (`CGEG`) are TradingClients connected to `LOC`, and a Trader on `LOC` lists the hub's TradingClients
- **THEN** the response is `200` with exactly `[{legalEntityCode: CGD, organisationCode: CGEG}, {legalEntityCode: PAR, organisationCode: LODH}]`, in that order

#### Scenario: Hub itself and other hubs' clients are not listed

- **WHEN** a deployment holds TradingHub `LOC`, TradingClient `PAR` connected to `LOC`, and a TradingClient connected to a different TradingHub, and a Trader on `LOC` lists the hub's TradingClients
- **THEN** only `PAR` is listed; neither `LOC` nor the other hub's client appears

#### Scenario: ClientRepresentative cannot list the hub's TradingClients

- **WHEN** a `ClientRepresentative` on `PAR` calls the TradingClients list
- **THEN** the system responds `403` and returns no list

### Requirement: Grant creation form offers the hub's TradingClients

The Trader's Delegated grants **create** form SHALL offer as "Client legal entity" options exactly the entries returned by the hub's TradingClients list, in the order returned, each identified by its `legalEntityCode` and showing its `organisationCode`. The form SHALL NOT contain a hard-coded list of LegalEntity codes and SHALL NOT pre-select a client: the Trader SHALL choose one before the grant can be saved. The edit form for an existing grant is unchanged: it keeps showing the grant's key read-only and offers no client choice.

#### Scenario: Cross-Organisation client offered on the LODH hub

- **WHEN** a Trader on `LOC` opens the create-grant form and the TradingClients list returns `CGD` (`CGEG`) and `PAR` (`LODH`)
- **THEN** the "Client legal entity" options are `CGD` and `PAR`, each shown with its Organisation, and no other code is offered

#### Scenario: No client is pre-selected

- **WHEN** a Trader opens the create-grant form
- **THEN** no client legal entity is selected, and the grant cannot be saved until one is chosen

#### Scenario: Chosen client is sent on create

- **WHEN** the Trader selects `CGD`, a hub institution, a currency and at least one tenor or notice period, and saves
- **THEN** the create request carries `clientLegalEntityCode` `CGD`
