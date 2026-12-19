# delegated-institution-grants Specification

## Purpose

Trader-managed delegation of a TradingHub's native onboarded institutions to connected TradingClients per currency. A **delegated institution grant** authorises a TradingClient to intake orders against a hub institution through a **thin-proxy institution**. Defines the grant lifecycle, the DelegatedGrantDirectory out-port, hub-owned reference-data read semantics, and the contract-first grant CRUD surface. Exposed via contract-first REST under `contracts/006-delegated-institution-grants/openapi.yaml`.

## Requirements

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

---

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

---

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

---

### Requirement: Grant enabled tenor and notice period subsets are bounded by the hub managed currency

A grant's `enabledTenors` SHALL be a subset of the hub's managed-currency `enabledTenors` for that currency, and the grant's `enabledNoticePeriods` SHALL be a subset of the hub's managed-currency `enabledNoticePeriods` for that currency. A grant SHALL NOT enable a tenor or notice period that the hub has not enabled on the managed currency. The configurable tenor codes SHALL be `1W`, `2W`, `1M`, `3M`, `6M`, `1Y`; the configurable notice period codes SHALL be `24H`, `48H`.

#### Scenario: Grant tenor outside the hub managed set rejected

- **WHEN** `LOC`'s managed `EUR` has `enabledTenors` `["1M","3M"]` and a grant to `PAR` is created with `enabledTenors` `["1M","6M"]`
- **THEN** the system rejects the grant and no grant is persisted

#### Scenario: Grant notice period subset accepted

- **WHEN** `LOC`'s managed `EUR` has `enabledNoticePeriods` `["24H","48H"]` and a grant to `PAR` is created with `enabledNoticePeriods` `["24H"]`
- **THEN** the grant is persisted with `enabledNoticePeriods` `["24H"]`

---

### Requirement: Grants are prospective and do not rewrite history

Creating, updating, or deleting a grant SHALL NOT retroactively change already-routed or executed orders. Historical orders keep the grant (enabled set and active state) in effect at the moment they were routed. Grant changes affect only subsequent intake.

#### Scenario: Disabling a tenor on a grant does not affect routed orders

- **WHEN** a grant to `PAR` is updated to remove `3M` from `enabledTenors` after a `PAR` order for `EUR`/`3M` was already routed
- **THEN** the already-routed order is unchanged; only subsequent `PAR` intake for `EUR`/`3M` is rejected

---

### Requirement: Grant deactivation blocks new client intake but leaves in-flight orders untouched

A grant SHALL be deactivatable (active false) without hard-deletion. A deactivated grant, or a tenor or notice period removed from a grant, SHALL make the affected `(hubInstitution, client, currency, tenor|noticePeriod)` **closed to new business**. The client's new **Subscription** and **Increase** intake for that scope SHALL be rejected. The client's **Decrease** and **Redemption** intake against an existing contract SHALL still be accepted and routed. Deactivation SHALL NOT cancel or alter already-`RECEIVED` or `ROUTED` client-side orders, nor the linked hub-side orders. Deactivation SHALL NOT offboard the client's onboarded institution.

#### Scenario: Deactivated grant blocks new intake

- **WHEN** the grant `(BNP, PAR, EUR)` is deactivated and Portfolio Management submits a new `PAR` Subscription for `BNP via LOC` in `EUR`
- **THEN** intake is rejected and no hub-side order is created

#### Scenario: Deactivated grant still accepts Redemption

- **WHEN** the grant `(BNP, PAR, EUR)` is deactivated and Portfolio Management submits a `PAR` OnCall Redemption for an existing `EUR` contract on `BNP via LOC`
- **THEN** the order is accepted and routed to `LOC`

#### Scenario: Deactivated grant leaves in-flight orders untouched

- **WHEN** the grant `(BNP, PAR, EUR)` is deactivated while a `PAR` order for `EUR`/`3M` is already `ROUTED`
- **THEN** that routed order and its linked hub-side order remain unchanged

#### Scenario: Deactivated grant keeps the onboarded institution

- **WHEN** every grant `(BNP, PAR, *)` is deactivated
- **THEN** `PAR`'s onboarded `BNP via LOC` still exists with its counterparty accounts and is not offboarded

---

### Requirement: DelegatedGrantDirectory out-port

The system SHALL expose a `DelegatedGrantDirectory` out-port. For a `(clientLegalEntityCode, onboardedInstitutionCode, currency)`, a proposed tenor or notice period, and an OrderOperation, it SHALL resolve whether the order is permitted. For **Subscription** and **Increase**, an active grant SHALL exist and the proposed tenor or notice period SHALL be within its enabled set. For **Decrease** and **Redemption**, the order SHALL be permitted regardless of the grant's current state. In V1 the port SHALL be backed by the `delegated_institution_grant` reference data for a local client, and by a live read of the hub's grants for a remote client. The port SHALL be the single seam consumed by TradingClient intake validation and order routing.

#### Scenario: Directory confirms a granted tenor

- **WHEN** the directory is queried for `(PAR, BNP-via-LOC, EUR)` Subscription with tenor `3M` and the grant `(BNP, PAR, EUR)` is active with `enabledTenors` including `3M`
- **THEN** the directory reports the order as permitted

#### Scenario: Directory rejects a tenor outside the grant

- **WHEN** the directory is queried for `(PAR, BNP-via-LOC, EUR)` Subscription with tenor `6M` and the grant's `enabledTenors` is `["1M","3M"]`
- **THEN** the directory reports the order as not permitted

#### Scenario: Directory rejects when no active grant exists

- **WHEN** the directory is queried for `(PAR, BNP-via-LOC, USD)` Subscription and no active grant `(BNP, PAR, USD)` exists
- **THEN** the directory reports no grant

#### Scenario: Directory permits Redemption on a revoked grant

- **WHEN** the directory is queried for `(PAR, BNP-via-LOC, EUR)` OnCall Redemption with notice `24H` and the grant `(BNP, PAR, EUR)` is inactive
- **THEN** the directory reports the order as permitted

---

### Requirement: Reference data is hub-owned and client-read-only

Managed currencies, term rates, and OnCall rate curves SHALL be owned and managed by the TradingHub LegalEntity. A TradingClient SHALL read its connected hub's reference data in-process (same deployment, ADR-0001) and SHALL NOT create, update, deactivate, or delete currencies, term rate uploads, or OnCall rate segments. A TradingClient's intake currency and rate validation SHALL use the connected hub's reference data.

#### Scenario: TradingClient reads the hub's currencies

- **WHEN** a `ClientRepresentative` on `PAR` requests the managed currency list
- **THEN** the system returns `LOC`'s managed currency catalog (read-only)

#### Scenario: TradingClient cannot mutate currencies

- **WHEN** a `ClientRepresentative` on `PAR` attempts to onboard or update a managed currency
- **THEN** the system rejects the request with an authorisation error and no currency is changed

#### Scenario: TradingClient cannot upload term rates or add OnCall rates

- **WHEN** a `ClientRepresentative` on `PAR` attempts a term rate upload or an OnCall rate add/cancel
- **THEN** the system rejects the request with an authorisation error and no rate data is changed

---

### Requirement: Grant CRUD is contract-first OpenAPI

The grant create, read, update, and deactivate surface SHALL be defined first in `contracts/006-delegated-institution-grants/openapi.yaml` with a prose mirror in `api-v1.md`, before controllers and generated interfaces are changed. Runtime request and response shapes SHALL match the published contract in the same delivery as behavioural changes. Grant CRUD SHALL be Trader-only (TradingHub).

#### Scenario: Grant endpoints documented in OpenAPI

- **WHEN** the grant CRUD contract is reviewed for this delivery
- **THEN** the operations, schemas, and error codes are declared in `contracts/006-delegated-institution-grants/openapi.yaml` and described in `api-v1.md`

#### Scenario: Implementation follows OpenAPI

- **WHEN** a TradingHub Trader calls the documented grant endpoints with valid payloads
- **THEN** server behaviour and response schemas match the canonical OpenAPI document

---

### Requirement: A grant makes an institution granted, and onboarding makes it usable

An active delegated grant SHALL make the hub institution a **granted institution** for the client: eligible for **institution onboarding** (per `institution-onboarding`) but not usable at intake. A TradingClient SHALL trade a granted institution only through an **onboarded institution**. That record SHALL be owned by the client LegalEntity, permanently linked to the hub's native institution (`hubLegalEntityCode` + `hubInstitutionCode`), and SHALL carry a derived, non-editable `displayName` **"{hub institution displayName} via {hubLegalEntityCode}"** (e.g. `BNP via LOC`). It SHALL carry its own generated `institutionCode` and its own counterparty accounts (per `institution-counterparty-accounts`). It SHALL NOT hold its own term or OnCall rate curves: its rates SHALL be the hub's rates for the linked native institution.

#### Scenario: Granted but not onboarded is not usable

- **WHEN** grant `(BNP, PAR, EUR)` is active, `PAR` has not onboarded `BNP`, and Portfolio Management submits a `PAR` order on `BNP` in `EUR`
- **THEN** intake is rejected with a clear institution error

#### Scenario: Onboarded display name is derived

- **WHEN** `PAR` onboards hub institution `BNP` (displayName `BNP`) whose hub is `LOC`
- **THEN** the onboarded institution's `displayName` is `BNP via LOC` and it links to `(LOC, BNP)`

#### Scenario: Onboarded institution carries no own rate curves

- **WHEN** the term and OnCall rates for `PAR`'s `BNP via LOC` are queried
- **THEN** they equal the hub `LOC`'s rates for native institution `BNP` for the granted currencies

---

### Requirement: Client enablement is a client-controlled subset of the grant

A `ClientRepresentative` SHALL control the **client enablement** of each onboarded institution per `(onboarded institution, currency)`: the tenors (Term) and notice periods (OnCall) the client switches on for new business. The rules are:

- **Opt-in:** client enablement SHALL be empty right after onboarding.
- **Bounded by the grant:** a tenor or notice period SHALL be switched on only if the active grant for that currency enables it. A value already enabled MAY be kept in a replacement after the grant stops enabling it (it shows as "enabled, not granted" and is capped out of the effective enablement).
- **Kept when the grant shrinks:** a grant reduction or revocation SHALL NOT erase client enablement. The **effective enablement** used for new business SHALL always be *grant ∩ client enablement*, so restoring a grant restores the client's earlier choice.
- **Never widened by the grant:** a grant expansion SHALL NOT switch anything on.
- **Switching off:** switching off a tenor or notice period SHALL make that scope closed to new business (Subscription/Increase refused, Decrease/Redemption accepted).
- **Client-owned:** client enablement SHALL be stored in the client's own deployment (also for a remote client) and SHALL NOT be sent to the hub. The hub keeps validating only the grant.
- **Contract-first:** the operation SHALL be defined in `contracts/004-institution-settings/openapi.yaml`.

#### Scenario: Nothing is enabled after onboarding

- **WHEN** `PAR` onboards `BNP` while the grant `(BNP, PAR, EUR)` enables `["1M","3M"]`
- **THEN** `PAR`'s client enablement for `(BNP via LOC, EUR)` is empty, and a `PAR` Subscription for `EUR`/`1M` is rejected

#### Scenario: Enabling outside the grant is rejected

- **WHEN** the grant `(BNP, PAR, EUR)` enables `["1M","3M"]` and the ClientRepresentative enables `6M`
- **THEN** the request is rejected and client enablement is unchanged

#### Scenario: Grant reduction caps, grant restoration restores

- **WHEN** `PAR` has client-enabled `EUR`/`3M`, `LOC` removes `3M` from the grant, and later adds it back
- **THEN** a `PAR` `EUR`/`3M` Subscription is rejected while `3M` is not granted and accepted again once it is restored, without any client action

#### Scenario: Grant expansion does not enable anything

- **WHEN** `LOC` adds `6M` to the grant `(BNP, PAR, EUR)`
- **THEN** `PAR`'s client enablement is unchanged and a `PAR` `EUR`/`6M` Subscription is rejected until the ClientRepresentative enables `6M`

#### Scenario: Remote client enablement stays in the client deployment

- **WHEN** a ClientRepresentative on remote client `CGD` enables `EUR`/`3M` on `BNP via LOC`
- **THEN** the enablement is persisted in `CGD`'s deployment and no request is sent to the hub

#### Scenario: Trader cannot change client enablement

- **WHEN** a Trader on `LOC` attempts to change `PAR`'s client enablement
- **THEN** the system rejects the request with an authorisation error
