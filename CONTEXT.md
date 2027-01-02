# Money Market Exchange (mmx)

Internal application for Money Market **order intake and trader workflow** (assign, update, execute, cancel, reject) plus **reference-data settings** (currencies, institutions, term rates, on-call rate curves). Market dealing happens outside the system; execution records the outcome.

Agents: use this file for **domain vocabulary**. For **where code lives**, read [docs/agents/codebase-map.md](docs/agents/codebase-map.md).

## Language

### Orders and lifecycle

**Money Market order** (aggregate **MoneyMarketOrder**):
A single order received from Portfolio Management and processed by traders through to execution (and optionally accounting handoff).
_Avoid_: deal, trade, transaction (ambiguous with market dealing).

**OrderType**:
Product mode — **Term** or **OnCall**. Term and OnCall orders MUST NOT appear mixed on the same desk queue surface.
_Avoid_: workspace (use for UI navigation only), product line.

**OrderOperation**:
What the order does — **Subscription**, **Increase**, **Decrease**, or **Redemption**. Allowed operations depend on OrderType (Term: Subscription only; OnCall: all four).
_Avoid_: action, event type.

**OrderStatus**:
Lifecycle state — **Received**, **Routed**, **Assigned**, **Executed**, **Cancelled**, **Rejected**, and (after back-office accounting) **Accounted**. `Routed` applies only to a **client-side order** that has been handed to a **TradingHub**; a hub-side order never uses `Routed`.
_Avoid_: stage, phase.

**Received**:
Order accepted from intake; not yet assigned to a trader. For a **routed** client-side order, also the state while the connected **TradingHub**'s creation of the hub-side order is unconfirmed — in V1 (same-Organisation, in-process routing) this window is momentary and unobservable (routing is atomic in the intake transaction); in cross-Organisation routing it is an observable wait-state whose outcome is not yet known: the order is saved `Received` before **Leg A** is sent and stays so while the request is in flight or being resent. Silence from the hub does not terminate this state (see *Routing outcome propagation*).

**Assigned**:
Order assigned to exactly one **Trader**; only that trader may update or execute.

**Executed**:
Trader recorded execution outcome (rate, institution/counterparty, system-generated references). Market dealing already happened externally.

**Cancelled** / **Rejected**:
`Cancelled` = withdrawn (from Received only). `Rejected` = a definitive non-accept answer (from Received or Assigned); requires a reason. A client-side `Rejected` has one of two **origins**, which MUST be distinguishable to Portfolio Management: a **trader rejection** (the hub desk — a Trader — refused the hub-side order) or a **routing failure** (intake/validation refused the order at routing time: grant invalid, unresolved global account, currency/tenor ineligible, **ValueDate** passed). A routing failure is final: the order stays `Rejected` even if the cause is corrected, and a new attempt needs a new `ExternalOrderReference`. The origin (`TRADER` | `ROUTING_FAILURE`) is persisted and readable as `rejectionOrigin` on the order summary and detail; it is `null` when the order is not rejected or was rejected before origin tracking. Transport unreachability is neither — silence from the hub never produces `Rejected` (see *Silence is never terminal*). In cross-org routing, the hub-side **AcceptRoutedHubOrderUseCase** validates the **ValueDate**, the institution (including its counterparty account) and the grant; it trusts the client-resolved global account from Leg A.

**MMXUser**:
Any human who logs into an MMX instance. Identified on requests by **`X-User-Id`** (umbrella identity, replacing the legacy `X-Trader-Id`). One MMXUser per human; a user holds **N allowed scopes**, each a **`(LegalEntity, role)`** pair (e.g. one person may be a ClientRepresentative on both `PAR` and `SIN`). Authorisation is driven by the user's **active scope** (see *Entity scope of a session*). Adding future human roles is a new role value, not a new identity header.
_Avoid_: user (alone — too generic), operator.

**Role** (of an MMXUser):
What an MMXUser may do on the LegalEntity they are scoped to. V1 roles: **Trader** or **ClientRepresentative**.

**Entity scope of a session**:
A session is bound to exactly **one active scope** `(LegalEntity, role)`, chosen at login from the user's allowed scopes. Every request is authorised and filtered against that one active scope — the server never accepts a free per-request entity choice. A session's **held scopes** are only those on this deployment's Organisation; scopes of another Organisation's LegalEntities are ignored (default = first held scope by legalEntityCode, role; a foreign-Organisation re-scope is refused 403). A user with multiple scopes may **switch** active scope within the session via a re-scope (the server re-validates the user holds the requested `(LegalEntity, role)` and rebinds the session); this is not a full re-authentication.

**Trader**:
Role for an MMXUser who operates the desk — assigns, updates, executes, cancels, rejects orders. Only meaningful on a **TradingHub**. Carried on requests as `X-User-Id` with role Trader. (Was the single user type in V0, identified by `X-Trader-Id`.)
_Avoid_: user, operator (too generic).

**ClientRepresentative**:
Role for an MMXUser who represents a **TradingClient**. Never sees the Desk; sees **Settings** and the **Client order view**. **Settings scope:** **onboard** institutions chosen from its **granted institutions** and maintain their **counterparty accounts**; enable/disable tenors/notice periods per `(onboarded institution, currency)`, within what the hub granted; read-only view of currencies (fetched from the connected hub) and of rates for its onboarded institutions. Cannot edit managed currencies, upload term rates, manage on-call curves, or onboard an institution the hub has not granted.
_Avoid_: client user, settings user, onboarding officer.

**Client order view**:
Read-only list (and order detail) of the **client-side orders** of the active TradingClient scope, shown to a ClientRepresentative at `/client/orders` instead of the Desk; newest first, filterable by status, per OrderType. Shows how long each order has been **awaiting the hub**, marked when overdue (list column and detail). Shows the executed rate and rejection reason once the hub outcome is back; a rejected order also shows its **rejection origin** (list and detail): "Refused by hub trader" (`TRADER`), "Routing failed" (`ROUTING_FAILURE`), or "Origin not recorded" (rejected before origin tracking), so a client rep can tell the two apart. A Trader's order detail does not show it. A Trader scope is refused (403).
_Avoid_: client desk, client queue (the client has no desk).

**Assignment**:
Link between one Trader and one order. Cleared on unassign (returns to Received).

**ExternalOrderReference**:
Portfolio Management's idempotency key; duplicate intake MUST NOT create a second order.

**ContractNumber**:
Identifies an on-call contract for lifecycle operations. Subscription execution allocates a new number; Increase/Decrease/Redemption reuse intake **sourceContractNumber**.

**DealingReference**:
System-generated reference at execution.

**ExecutionDetails**:
ExecutedRate, counterparty (from selected institution at execute), ExecutionTime, DealingReference, and execution contract number rules per operation.

**MinimumRate**:
Optional PM floor at intake; when present, ExecutedRate MUST meet or exceed it. Traders MUST NOT change it after intake.

**Tenor** (Term only):
Fixed maturity bucket — 1W, 2W, 1M, 3M, 6M, 1Y — must be enabled for the order currency.

**NoticePeriod** (OnCall only):
Call notice — **24H** or **48H** — must be enabled for the order currency.
_Avoid_: notice (alone), call period.

**ValueDate**:
Settlement date; intake requires at least two calendar days in the future. In cross-org routing, the hub refuses a routed order whose ValueDate is before its current UTC date (a repeat of an order it already accepted is still accepted).

### Desk navigation (trader UI)

**Desk**:
Trader order queues (Term / OnCall × Received / Assigned / Executed), distinct from **Settings**.

**Primary tab**:
**ON-CALL** or **Term** — selects OrderType workspace. Labels MUST NOT include the word "Workspace".

**Sub-tab** / **queue**:
**Received**, **Assigned**, or **Executed** within the active primary tab.

**Settings**:
Reference-data area under `/settings/*` (currencies, institutions, term rates, on-call rates). Desk tabs are hidden on settings routes.

### Accounting handoff (executed orders)

**HandoffStatus** (on executed orders, separate from OrderStatus):
Outbound progress to back office — **PENDING**, **PUBLISHED**, **ACCOUNTED** (and related transitions in domain code).

**Accounted**:
OrderStatus after back office confirms portfolio impact; executed desk lists exclude Accounted rows (see feature 002). Semantically: the booking system (Transactions 2) has confirmed the booking that the back office sent after contract validation, so the order is now in the accounting position. Reaching `Accounted` is what lets MMX **remove the order from the PM-facing list of orders not yet added to the accounting position**. For a routed order, `Accounted` is reached separately on the hub-side and client-side orders (each side has its own contract, its own booking, its own Transactions 2 confirmation).

_Avoid_: synced, posted (unless quoting external systems).

### Order routing (TradingClient → TradingHub)

**Routed order**:
An order placed by a **TradingClient**'s Portfolio Management on a delegated Fiduciary institution, which MUST be executed at the connected **TradingHub**. **Every order a TradingClient's PM sends is routed** (a client has only delegated grants and no desk — it cannot place a non-routed order in V1). Routing comes in two flavours depending on whether the TradingClient's connected hub is in the same Organisation as the client:

- **Local routing** (hub is in the same Organisation — e.g. PAR→LOC within LODH): synchronous and atomic in the intake transaction. The use case validates the order against the client's delegated-grant enabled set, resolves the connected hub and the global account via **GlobalAccountDirectory**, creates the **client-side order** and the **hub-side order**, links them by the deterministic routing id, and flips the client-side order `Received → Routed` — all before intake returns. A grant/enabled-set violation or an unresolved global account → intake rejects (client-side `Rejected` with a reason, no hub-side order created).
- **Cross-org routing** (hub is in a different Organisation — e.g. CGD@CGEG → LOC@LODH): two asynchronous **legs** over a REST + Kafka transport (see *Leg A* / *Leg B*). The client deployment resolves the hub-side account via **ExternalIdentityGateway**, saves the client-side order as `Received`, then calls **RemoteRoutingGateway** to send the order to the hub deployment, and transitions it `Received → Routed` only when the hub accepts. Terminal hub outcomes (execute, reject, cancel) propagate back asynchronously via a **RoutingOutcomeV1** Kafka event (Leg B). **Silence is never terminal** — a transport failure or hub unreachability never produces `Rejected`; the request is resent until answered, the gateway's circuit-breaker owns the ops signal, and the client-side order stays `Received` until an explicit outcome arrives.

At a **TradingHub**, intake creates the order on the hub's own desk as today (`Received`, no routing).

**Client-side order** / **Hub-side order**:
A routed order becomes **two linked order records**, correlated by a **routing id**:
- **Client-side order** lives in the TradingClient's LegalEntity scope — keyed by the client PM's `portfolioNumber` and `ExternalOrderReference`; never executed (the client has no desk).
- **Hub-side order** lives in the TradingHub's LegalEntity scope — keyed by the client's **global account** at the hub (substituted portfolioNumber) and a hub-side reference; this is the record the hub desk assigns/executes.
The two are distinct domain objects with different identity and fields; they are never a single shared record. Each LegalEntity scope sees only its own record.

**Routed** (OrderStatus, client-side only):
The client-side order has been handed to the **TradingHub** and a hub-side order exists; awaiting the hub's terminal outcome. A client-side order's lifecycle is `Received → Routed → Executed → Accounted` (terminal alternatives `Rejected` / `Cancelled`) — it never enters `Assigned` (a TradingClient has no desk). `Executed` on the client-side is set by MMX, propagated synchronously from the **hub trader's execution** (see *Routing outcome propagation*), not by the back office. `Accounted` is reached separately on the client-side and hub-side orders (each side has its own contract, booking, and Transactions 2 confirmation). A hub-side order never uses `Routed`; it runs the normal `Received → Assigned → Executed → Accounted` lifecycle.

**Awaiting the hub**:
A routed **client-side order** whose **TradingHub** has not yet answered: status `Received` (**Leg A** unconfirmed) or `Routed` (**Leg B** pending). The wait runs from the client-side order's creation and is **overdue** past a per-status deployment threshold (not reference data). **Overdue is presentational only**: no status transition, rejection, cancellation, retry, event or scheduled scan follows from it, and the resending of **Leg A** neither starts nor stops at it (see *Silence is never terminal*). A **hub-side order** or native desk order is never awaiting the hub.
_Avoid_: pending order, stuck order (as a status), timed out, expired.

**Routing outcome propagation**:
The hub's internal `Assigned` state does NOT propagate to the client-side order. When the hub trader executes the hub-side order, the client-side order is set to **`Executed`**, copying `ExecutedRate`, `ExecutionTime`, `DealingReference` (and contract-number rules per operation); the client-side counterparty is rendered as the client's own delegated-institution display name ("BNP via LOC"), not the hub's native institution. Other terminal outcomes propagate likewise: hub-side **Rejected** → client-side **Rejected**; hub-side **Cancelled** → client-side **Cancelled**. A **routing failure** (e.g. global-account lookup fails, or the hub refuses the routed order) → client-side order becomes **Rejected** with a routing reason.

In **local routing** (same-Organisation), propagation is synchronous in the same transaction as the hub-side transition. In **cross-org routing**, propagation is asynchronous via a **RoutingOutcomeV1** Kafka event published by the hub (Leg B) and applied by the client's **ApplyRemoteOrderOutcomeUseCase**. The event carries only the `routingId` + outcome payload — no internal order UUID crosses the deployment boundary. "Contract validated" is a back-office (Deposits) contract milestone, NOT an MMX order status.

**Accounted on a routed order**:
`Accounted` is set by the back office calling the existing `POST /api/v1/back-office/orders/{orderId}/accounted` callback **twice** — once with the **hub-side orderId** (after the hub's Transactions 2 confirms the hub-side booking), once with the **client-side orderId** (after the client's Transactions 2 confirms the client-side booking). The two accounting flows are independent. `Accounted` removes the order from the PM-facing list of orders not yet in the accounting position.

**Execution event for a routed order** (single event with routing context):
For a routed trade, MMX emits **one** `OrderExecutedV1` from the **hub-side order** (not one per order). It carries the hub-side booking facts (`portfolioNumber` = global account, `counterparty` = the hub's native institution, the hub's **counterparty account snapshot**) **plus a routing-context block**: `routingId`, `originatingLegalEntityCode` (the client), `clientOrderId`, `clientPortfolioNumber` (the client PM's portfolio), `clientCounterparty` (the client's "via" display name), `clientCounterpartyAccount` (the client's **counterparty account snapshot**, captured at routing). The **client-side order's `Executed` transition does NOT emit its own back-office event** — it is MMX-internal (PM-facing status only); this is a deliberate, scoped exception to the "one outbox row per EXECUTED order" rule, applying only to routed client-side orders. The back office creates the hub (LOC) contract from the event, then broadcasts to the client (PAR) back-office instance using the routing context. For native (non-routed) orders the routing context is absent and the existing single-event behaviour is unchanged. Rationale: contract creation and contract reversal/replace then follow the **same** LOC→PAR broadcast pattern.

**Contract reversal / replace** (back-office-internal):
Reversal and replace are back-office **contract**-lifecycle events that originate in the hub (LOC) back office and are broadcast to the client (PAR) back office following the same LOC→PAR pattern as contract creation, correlated by **`routingId`** (captured by the back office on both contracts at creation, from the MMX event). They are **back-office-internal**: MMX order status is NOT affected, `Accounted` remains terminal, and there are no new inbound MMX callbacks for reversal/replace.

**Global account**:
The account reference under which a client **LegalEntity** is known on its hub **LegalEntity's** books — used as the hub-side order's `portfolioNumber` in place of the client's internal portfolio number. The true key is **`(client LegalEntity, client portfolioNumber, hub LegalEntity)`**: one client can hold several accounts at the same hub, discriminated by the originating client portfolio. An account is **multi-currency with a single reference currency** — currency is *not* part of the key (it comes from the order at booking). Resolved at routing time. If it cannot be resolved, routing fails and the client-side order becomes **Rejected** with a routing reason.

> **Known drift (2026-07-20):** the current implementation (`GlobalAccount`, `GlobalAccountDirectory`) still keys on `(client, hub, currency)` — a V1 simplification predating this correction. Unification onto the portfolio key is tracked as a defect (see `.scratch/cross-org-order-routing/issues/09-unify-global-account-keying.md`) and is out of scope for the cross-org routing effort.

**Routing field mapping** (client-side → hub-side order):
- `portfolioNumber` → **global account** for `(client, hub, currency)`.
- Institution/counterparty → the hub's **native institution** (the client's onboarded "BNP via LOC" resolves to LOC's own BNP institution).
- The client's **counterparty account** for the order's OrderType → carried read-only on the hub-side order as the client's **counterparty account snapshot** (captured at routing, since the hub never holds the client's accounts).
- `currency`, `amount`, `valueDate`, `OrderType`, `OrderOperation`, `Tenor`/`NoticePeriod`, `MinimumRate` → preserved unchanged. (The tenor/noticePeriod is guaranteed valid at the hub because the client could only enable a subset of what the hub delegated.)
- `ExternalOrderReference` → NOT reused as the hub-side idempotency key. Stored read-only on the hub-side as **`originatingExternalOrderReference`** + **`originatingLegalEntityCode`** for traceability.

**Routing id** (correlation between client-side and hub-side order):
Generated **deterministically from the client-side order id**, so a routing retry resolves to the same hub-side order id and the hub dedupes on it (re-routing the same client-side order MUST NOT create a second hub-side order). The hub-side order's own intake idempotency key is this routing id, not the client's `ExternalOrderReference`. In cross-org routing, the hub also dedupes on `(originatingLegalEntityCode, routingId)` to reject a replay from a different client deployment. For each such pair the hub keeps one durable decision, accept or refusal with its reason: every other request for the pair gets that decision.

**HubLocality** (LOCAL vs REMOTE):
Derived — never stored — by comparing the TradingClient's connected hub's **OrganisationCode** to the deployment's own OrganisationCode. **LOCAL** = same Organisation → synchronous in-process routing. **REMOTE** = different Organisation → cross-org routing via REST + Kafka. Computed at intake time by **HubLocalityResolver** (V1: deployment-role-based — a hub deployment always resolves LOCAL; a client deployment always resolves REMOTE).

**Leg A** (client→hub, outbound routing request):
The client deployment's outbound half of cross-org routing. Steps: (1) **ExternalIdentityGateway** resolves the hub-side portfolio number for `(client, clientPortfolio, hub)`; (2) the client-side order (`Received`, with its routing id) and the `RemoteRoutingRequest` — resolved account + hub-native institution code + the client's counterparty account snapshot + routing id — are committed together; (3) **RemoteRoutingGateway** sends that request once, synchronously within intake, to the hub deployment's REST endpoint; (4) the hub's **AcceptRoutedHubOrderUseCase** validates the request and commits its decision before it answers: an accept together with the hub-side order and a Leg-B `ACCEPTED` outbox row, a refusal with neither; (5) the HTTP response (accept/reject) transitions the client-side order, only while it is still `Received` (**Leg B** takes precedence). Without an answer (timeout, 5xx, circuit-open) the order stays `Received` — **silence is never terminal** — and the stored request is resent, without limit, until the hub accepts or refuses it or a Leg B outcome closes the wait.

**Leg B** (hub→client, asynchronous outcome propagation):
The hub deployment's outbound propagation of terminal hub-side outcomes. When the hub trader executes/rejects/cancels the hub-side order, MMX commits a **RoutingOutcomeV1** Kafka message to the **routing-outcome** topic in the same transaction as the hub-side transition. The client deployment's **RoutingOutcomeKafkaListener** consumes it and applies the outcome via **ApplyRemoteOrderOutcomeUseCase**, transitioning the client-side order. Leg B is the authoritative lifecycle mirror — the hub-side order is the source of truth, and the client-side order converges to it. The outcome is applied under a row lock, to the status committed last. Leg B never revives an order that Leg A refused: an `ACCEPTED` for it only logs a warning, while `EXECUTED` or `CANCELLED` is quarantined.

**Leg-B dead-letter quarantine**:
The client deployment's consumer-owned topic `mmx.routed-order-outcome.{hubOrgCode}.dlq.{consumerOrgCode}` (property `mmx.cross-org.dead-letter-topic`). A Leg B record that cannot be applied — a broken pair (after bounded retry) or a malformed payload (at once) — is parked there with its original key/value and `mmx-dlq-*` headers, with one ERROR log line, instead of being skipped. Transient failures are retried and never quarantined. No automatic replay.

**ExternalIdentityGateway**:
Client-deployment port that resolves a TradingClient's hub-side portfolio number (global account) for a `(client LegalEntity, clientPortfolioNumber, hub LegalEntityCode)` triple. Called before Leg A send to ensure the hub receives a hub-native account reference. Backed by an HTTP call to the hub deployment's identity endpoint in V1.

**RemoteRoutingGateway**:
Client-deployment port that sends the routing request to the hub deployment's REST endpoint. Wrapped by a **ResilientRemoteRoutingGateway** that adds a circuit-breaker and the ops signal; it does not resend. Throws `RemoteRoutingCircuitOpenException` or `RemoteRoutingTransientFailureException` when there is no answer — the client-side order then stays `Received` (silence is never terminal).

**Silence is never terminal** (cross-org routing principle):
A transport failure, timeout, or hub unreachability during Leg A or Leg B never produces a terminal status (`Rejected` / `Cancelled`) on the client-side order. An unanswered Leg A request is resent without limit and the gateway's circuit-breaker owns the ops signal; the client-side order stays in `Received` (Leg A) or its pre-outcome status (Leg B) until an explicit accept, reject, execute, or cancel outcome arrives from the hub. Only an explicit hub-side outcome (or a routing-failure reject returned synchronously in Leg A) can terminate the client-side order.

**RoutingOutcomeV1** (Kafka event schema):
The wire contract for Leg B. Keyed by `routingId`, it carries `originatingLegalEntityCode`, `outcome` (`ACCEPTED` / `EXECUTED` / `REJECTED` / `CANCELLED`), and outcome-specific payload (rate, dealing reference, reason). Published by the hub to the `mmx.routed-order-outcome.{hubOrgCode}` topic (the topic name comes from the `mmx.cross-org.outcome-topic` property); consumed by the client. No internal order UUID crosses the deployment boundary.

### Environments and legal entities

**Organisation**:
A bank considered globally (e.g. HSBC, Lombard Odier). Identified by a 4-character **OrganisationCode** (e.g. `LODH`, `HSBC`). Owns one or more **LegalEntities**.
_Avoid_: environment (collides with dev/staging/prod), bank (collides with **Institution**), group, tenant.

**LegalEntity**:
A bank operating in one jurisdiction (e.g. HSBC London, HSBC Paris, Lombard Odier Geneva). Identified by a globally-unique 3-character **LegalEntityCode** (e.g. `LON`, `PAR`, `LOC`), unique across all organisations — no two legal entities share a code even in different organisations. Each LegalEntity belongs to exactly one **Organisation**.
_Avoid_: entity (collides with JPA / DDD entity), branch, office, site.

**MMX deployment boundary**:
MMX is deployed **one instance per Organisation** (e.g. one deployment for `LODH`, a separate one for `HSBC`), for fault isolation between organisations. All LegalEntities of an Organisation share that single deployment. A user connects to a specific LegalEntity within the deployment and sees only that LegalEntity's settings. Order routing between LegalEntities of the same Organisation is in-process (local routing). **Cross-Organisation routing** (e.g. CGD@CGEG → LOC@LODH) is supported via REST (Leg A) + Kafka (Leg B), where the client deployment calls the hub deployment's REST endpoint and consumes outcome events asynchronously. Each deployment sees only its own order records; the routing id is the sole correlation key across deployments.

**TradingHub**:
A **LegalEntity** that operates its own trading desk and executes orders — its own, and those routed to it by its **TradingClients**. Exposes the Desk menu to its users. A TradingHub is the originator of institution onboarding delegations to its clients.

**TradingClient**:
A **LegalEntity** without its own trading desk. Its orders MUST be routed to its connected TradingHub for execution. A TradingClient is connected to exactly one TradingHub (V1). The connected hub MAY be in a different **Organisation** (cross-org) — in that case, the TradingClient's deployment does not store the hub's LegalEntity; it resolves the connection via cross-org configuration and routes over **Leg A / Leg B**. Its users see Settings only — never the Desk. A LegalEntity is either a TradingHub or a TradingClient, never both (V1).
_Avoid_: client (alone — overloaded with API clients), hub (alone — use TradingHub).

**Role and connection mutability**:
A LegalEntity's TradingHub/TradingClient role is configurable reference data. In V1 the hub connection of a TradingClient may be reassigned to another TradingHub in the same Organisation; flipping a hub into a client (or vice versa) is deferred to V2. Changes do not retroactively rewrite already-routed or executed orders — historical orders keep the routing decision in effect when they were routed.

### Products

**ProductType**:
What kind of money market product an order is. V1 values: **Fiduciary** | **Deposits**. V1 implements **Fiduciary only**; Deposits is deferred and recorded here as a scope boundary, not a silent omission.

**Fiduciary**:
Product where the client signs a contract with an *external* institution (e.g. BNP). The counterparty is an onboarded **Institution**. This is the existing product. Fiduciary institutions on a **TradingClient** are **onboarded** by the client from its **granted institutions** (see *Reference data*); a client never onboards an institution its **TradingHub** has not granted.

**Deposits**:
Product where the **LegalEntity** keeps the money on its *own* balance sheet; the counterparty is the LegalEntity itself. A **TradingClient** may onboard its own LegalEntity as a Deposits counterparty. Deferred — not implemented in V1.

### Reference data

**Managed currency**:
Catalog entry controlling which currencies and tenors/notice periods are valid for intake and trader updates. **Owned by the TradingHub**; a TradingClient has no currency catalog of its own and obtains currencies read-only from its connected TradingHub (an in-process read within the shared deployment, resolving the client's hub connection).

**Institution**:
Onboarded financial institution (code, display name, suffix rules) usable as a **Fiduciary** counterparty. At execute, trader selects **institutionCode**; response **counterparty** is derived from institution display name (not free text). A TradingHub onboards institutions natively; a TradingClient onboards only from its **granted institutions** (see *Institution onboarding*). Either way the institution belongs to one **LegalEntity** — BNP at LOC and BNP at PAR are distinct records.
_Avoid_: counterparty (for execute request body — legacy free-text is removed).

**Delegated institution grant** (Fiduciary, TradingClient side):
A TradingHub grants a TradingClient the right to use one of its onboarded institutions. The grant is keyed by **`(institution, client LegalEntity, currency)`** and specifies the set of **Tenors** / **NoticePeriods** the client may activate. A grant alone does not make the institution usable at the client: it makes it a **granted institution**, eligible for **institution onboarding**. Once onboarded, the client controls its own **client enablement** within the grant. Intake at the client validates the order against the **effective enablement** (grant ∩ client enablement); of the two, the hub validates only the grant (it never sees the client enablement). Routing of an order placed on a delegated institution is implicit — it always routes to the granting TradingHub. In V1 a TradingClient holds only delegated Fiduciary grants (no native Fiduciary onboarding).

**Granted institution** (TradingClient side):
A hub institution for which the TradingClient holds at least one active **delegated institution grant** but which the client has not yet onboarded. Eligible for onboarding; not usable for intake.

**Institution onboarding** (TradingClient side):
The **ClientRepresentative**'s decision to adopt a **granted institution**, which creates an **onboarded institution** owned by the client LegalEntity. Onboarding is per institution (not per currency); nothing is enabled right after onboarding; the ClientRepresentative then opts in through **client enablement**.
_Avoid_: activation, subscription (to an institution), import.

**Onboarded institution** (TradingClient side):
An **Institution** owned by a TradingClient LegalEntity, created by **institution onboarding** and permanently linked to the hub institution it was granted from — routing maps it to that hub-native institution. Only onboarded institutions are usable at client intake. If the hub revokes every grant for it, the onboarded institution (and its counterparty accounts) remains but is **closed to new business** for the revoked scope — revocation never offboards it. It carries the client's own **counterparty accounts**, with a **derived display name** `"{hub institution display name} via {hub LegalEntityCode}"` (e.g. `BNP via LOC`) that is not editable.
_Avoid_: proxy, thin proxy (retired), delegated institution (for the onboarded record — "delegated" qualifies the grant).

**Institution offboarding** (TradingClient side):
The **ClientRepresentative**'s decision to stop new business with an **onboarded institution**. The institution becomes **closed to new business**; it is never removed, because existing contracts must still be wound down against it. Reversible: onboarding it again reopens the same record, with the same counterparty accounts, to new business.
_Avoid_: delete, remove, deactivate (for the client action).

**Closed to new business**:
The state in which an order may no longer **add** exposure to an institution — **Subscription** and **Increase** are refused — while **Decrease** and **Redemption** against an existing contract are still accepted, routed, and booked. Reached by **institution offboarding** (client), **grant revocation** (for the revoked scope), the client switching off a tenor/notice period in its **client enablement** (for that scope), or deactivation of the hub's institution. Term needs no exception: Term is Subscription-only and its contracts close at maturity.
_Avoid_: blocked, frozen, inactive (all suggest reducing orders are refused too).

**Client enablement** (TradingClient side):
The tenors (Term) and notice periods (OnCall) a **ClientRepresentative** has switched on for an **onboarded institution**, per `(onboarded institution, currency)`. Opt-in (empty at onboarding), bounded by the grant, and client-owned — the hub never sees it. A grant reduction does not erase it: the **effective enablement** is always *grant ∩ client enablement*, so a restored grant brings the client's earlier choice back; a grant expansion never switches anything on.
_Avoid_: activation, client grant (the grant is the hub's), subset.

**Effective enablement**:
What a client order may actually use for new business: the grant's enabled set intersected with the **client enablement**. Recomputed at every intake; never stored.

**Counterparty account**:
An account in a **LegalEntity**'s own books, held for an **Institution**, whose funds belong to that institution (the counterparty). Each `(LegalEntity, Institution)` has one **Term counterparty account** and one **OnCall counterparty account**, with no currency dimension; BNP's accounts at LOC differ from BNP's accounts at PAR. Applies to hub-native and client-onboarded institutions alike. Maintained by the **Trader** on a TradingHub and by the **ClientRepresentative** on a TradingClient. The Deposits back office uses them when booking. Both are optional at onboarding, but a client cannot enable a tenor/notice period of an OrderType without that OrderType's account (nor clear the account while any is enabled), and no order of an OrderType is accepted on an institution lacking that OrderType's counterparty account — for a routed order, at both the client and the hub LegalEntity (a missing account is a **routing failure**).
_Avoid_: global account (the client's account on the hub's books — a different thing), nostro, institution account.

**Grant vs hub own-intake enablement**:
The client grant set is **independent** of the hub's own intake enablement (**Managed currency** / institution settings): the hub may enable a tenor/notice period for a client that it does NOT enable for its own PM. The hub's own intake enablement gates only what the hub's PM may place via intake; it does not bound the grant. The hub-side order arrives via routing (not via the hub's intake), so the hub's intake enablement does not apply to it — the **grant itself is the authority** for the routed tenor, and the hub desk executes it. The only constraint on the grant is that the institution is onboarded (active) at the hub. Likewise, what a TradingClient's Portfolio Management is offered when creating an order (currencies, tenors, notice periods, counterparties) is bounded by **effective enablement** on its onboarded institutions open to new business and by the hub's current rates for them — never by the hub's own intake enablement.

**Grant lifecycle (prospective only)**:
A hub may revoke, reduce, expand, or fully revoke a grant at any time; all changes are **prospective**. Revoking or reducing a grant makes the affected `(institution, client, currency, tenor|noticePeriod)` **closed to new business**: new Subscription/Increase intake and routing are refused, while Decrease/Redemption against existing contracts are still accepted. Changes do NOT retroactively cancel client-side orders already in `Received` or `Routed`, and do NOT touch hub-side orders already on the desk. Deactivating the hub's underlying institution likewise closes it to new business for all clients and the hub's own PM; in-flight orders still complete. To stop an in-flight order, the hub must cancel the hub-side order explicitly (which propagates `Cancelled` to the client-side order).

**Term rate**:
Daily uploaded rate row keyed by institution, currency, tenor, and trading date. **Managed by the TradingHub** (the desk that deals); a TradingClient has read-only visibility of term rates for its delegated institutions and never uploads/manages them.

**OnCall rate curve point**:
Identified by **(institution, currency, noticePeriod)**. Holds ordered **rate segments**. **Managed by the TradingHub**; a TradingClient has read-only visibility for its delegated institutions.

**Rate segment** (**OnCallRateSegment**):
Portion of a curve with `segmentId`, `rate`, inclusive `valueDate`, inclusive end date, and segment **status**.

**Open segment**:
Current segment ending on sentinel date **2999-12-31** (no-end).

**PENDING_CONFIRMATION** (segment status):
New rate added by trader; prices new orders immediately; awaits back-office confirmation.

**VALID** / **CANCELED** (segment status):
Confirmed by back office vs trader/system cancel before confirmation.

### Integration boundaries

**Portfolio Management** (intake):
External source of orders via REST intake; only source in V1. **Scoped per Organisation** — one PM serves all the LegalEntities of the organisation, so the order's **`legalEntityCode`** is a required field in the intake request; PM is authenticated at the organisation level and the `legalEntityCode` must identify a LegalEntity of that organisation. (Contrast with trader/settings endpoints, which derive the LegalEntity from the **MMXUser session scope** — no body field.)

**Back office** (legacy application **"Deposits"**, still in use):
Downstream consumer of execution and on-call rate handoff messages (outbox / callbacks); confirms accounting and rate segments. In the clean target it consumes MMX's `OrderExecutedV1` events and calls the `accounted` callback; it **never reads or writes the MMX order DB** (replacing the legacy FiduTrader DB polling/cross-DB writes). It owns contracts, fees/taxes, booking to **Transactions 2**, and the LOC→PAR contract broadcast (creation, reversal, replace) correlated by **`routingId`**. Distinct from the **Deposits** ProductType and the **PositionApi** port below.

**Institution export** (MMX → back office):
MMX publishes each LegalEntity's institutions, with their **counterparty accounts**, to that LegalEntity's own back-office instance (LOC's BNP to LOC's back office, PAR's BNP to PAR's). Published on onboarding (and re-onboarding), on every counterparty-account change, and whenever an institution becomes or stops being **closed to new business** through offboarding or hub-institution deactivation/reactivation (so the back office opens no new contracts but keeps servicing existing ones), through the same outbox pattern as `OrderExecutedV1`. It is reference data for the back office; booking itself uses the account carried on the execution event (see *Counterparty account snapshot*).
_Avoid_: sync, replication (MMX pushes; the back office never reads MMX).

**Counterparty account snapshot** (on the execution event):
The counterparty account of the executed order's OrderType, as it stood at execution, carried on `OrderExecutedV1`. The back office books against this snapshot, not against its latest exported copy, so a later account change never rewrites a booked order.

**Transactions 2**:
External booking system. The back office sends booking transactions after contract validation; Transactions 2 confirms them, which the back office relays to MMX via the `accounted` callback → order becomes `Accounted` (removed from the PM-facing not-yet-accounted list).

**FiduTrader**:
Legacy two-tier predecessor of MMX (UI + database, no backend). Order state lived in its DB, which the Deposits back office polled/wrote directly. MMX replaces FiduTrader and takes ownership of order state, routing, and the `Executed`/`Accounted` transitions.

**PositionApi** (was `Deposits` / `PositionApi`):
Modeled port for contract balance checks (e.g. Decrease validation); not full product scope in V1. Renamed so that bare **"Deposits"** in the glossary refers only to the **ProductType**; the back-office application is always qualified ("Deposits back-office application" / "Deposits BO").

**GlobalAccountDirectory**:
Integration port that resolves the **global account** reference for a `(client LegalEntity, hub LegalEntity, currency)` triple at order-routing time. In V1 it is backed by MMX-managed reference data (the port is the seam; a future implementation may point at an external account-management system).

## Relationships

- An **Organisation** owns one or more **LegalEntities**; each **LegalEntity** belongs to exactly one **Organisation**.
- MMX is deployed one instance per **Organisation**; all its **LegalEntities** share that deployment. Order routing between LegalEntities of the same Organisation is in-process; routing between Organisations is cross-org (see **Routed order**).
- A **LegalEntity** is either a **TradingHub** or a **TradingClient**, never both (V1). A **TradingClient** is connected to exactly one **TradingHub** (V1), which MAY be in a different **Organisation** (cross-org routing via Leg A / Leg B).
- An **MMXUser** holds N allowed `(LegalEntity, role)` scopes; a session is bound to one active scope, switchable by re-scope; the server never accepts a free per-request entity choice.
- A **routed order** is two linked records — a **client-side order** (TradingClient scope) and a **hub-side order** (TradingHub scope) — correlated by a deterministic **routing id**; never one shared record.
- A **delegated institution grant** links a hub's onboarded **Institution** to a **TradingClient** for a specific `currency`, with a granted set of **Tenor**/**NoticePeriod**; it makes the institution a **granted institution** for that client.
- **Institution offboarding**, **grant revocation**, and hub-institution deactivation all make an institution **closed to new business**: Subscription/Increase refused, Decrease/Redemption on existing contracts still allowed.
- **Institution onboarding** turns a **granted institution** into an **onboarded institution** owned by the TradingClient, linked to exactly one hub institution; the client's display name is derived ("`{name} via {hubLegalEntityCode}`").
- Each `(LegalEntity, Institution)` has exactly one **Term counterparty account** and one **OnCall counterparty account**, for hub-native and client-onboarded institutions alike.
- **Institution export** sends a LegalEntity's institutions and counterparty accounts only to that LegalEntity's back-office instance; `OrderExecutedV1` carries the **counterparty account snapshot** the back office books against.
- **Managed currency**, **Term rate**, and **OnCall rate curve** are owned/managed by the **TradingHub**; a **TradingClient** reads them from its connected hub (currencies) or has read-only visibility (rates for granted institutions).
- The back office (Deposits application) consumes MMX's `OrderExecutedV1` and calls the `accounted` callback; it never reads or writes the MMX order DB. Contract creation, reversal, and replace are broadcast hub→client within the back office, correlated by **`routingId`**.
- A **Money Market order** has one **OrderType**, one **OrderOperation**, and one **OrderStatus** at a time.
- **Assignment** exists only while status is **Assigned**.
- **Term** orders use **Tenor**; **OnCall** orders use **NoticePeriod** — never both on the same order.
- **Managed currency** constrains which **Tenor** / **NoticePeriod** values are allowed per currency.
- **Institution** is required at **execute**; display name becomes **counterparty** on the order.
- An **OnCall rate curve point** has many **rate segments** over time; at most one **PENDING_CONFIRMATION** segment per curve point.
- **HandoffStatus** applies after **Executed** for back-office messaging; **Accounted** is a terminal **OrderStatus**.

## Example dialogue

> **Dev:** "Can a trader execute an OnCall **Decrease** without picking an institution?"
> **Domain expert:** "No — execute requires an active **institutionCode**. **Counterparty** on the response comes from that institution's display name."
>
> **Dev:** "We added a new on-call rate but back office hasn't confirmed — can we add another for the same currency?"
> **Domain expert:** "Not while a **PENDING_CONFIRMATION** segment exists on that **curve point** `(institution, currency, noticePeriod)`. Wait until it becomes **VALID** or **CANCELED**."

## Flagged ambiguities

- **OnCall** vs **ON_CALL**: UI routes and labels use `oncall` / **ON-CALL**; Java enums and API enums often use `ON_CALL`. Same concept.
- **Workspace**: acceptable in developer docs for "Term vs OnCall area"; trader-facing UI MUST NOT use "Workspace" in tab labels (feature 002).
- **Counterparty**: at execution, means the institution's display name on the order record, not a separate free-text field.

## Further reading

- Core order lifecycle (intake, assign, execute, cancel/reject): [openspec/specs/money-market-order-lifecycle/spec.md](openspec/specs/money-market-order-lifecycle/spec.md)
- Desk queues and accounting: [openspec/specs/desk-order-queries/spec.md](openspec/specs/desk-order-queries/spec.md), [openspec/specs/trader-executed-queue/spec.md](openspec/specs/trader-executed-queue/spec.md), [openspec/specs/back-office-accounting-handoff/spec.md](openspec/specs/back-office-accounting-handoff/spec.md)
- HTTP contracts: [contracts/001-mm-order-processing/api-v1.md](contracts/001-mm-order-processing/api-v1.md), [contracts/002-trader-orders-views/api-v1.md](contracts/002-trader-orders-views/api-v1.md)
- On-call curve rules: [openspec/specs/oncall-rate-curve-management/spec.md](openspec/specs/oncall-rate-curve-management/spec.md)
- ADRs (when present): [docs/adr/](docs/adr/)
