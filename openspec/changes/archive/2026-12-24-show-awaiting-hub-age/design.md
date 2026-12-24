# Design: show-awaiting-hub-age

## Context

`GET /api/v1/orders/client` already returns the client-side orders of the active TradingClient. Its payload (`OrderSummaryResponse`) says *what* state an order is in but not *how long* it has been there, and the desk queues share the same schema — so whatever is added must be invisible to a hub-side order.

Two facts in the existing code make this cheap:

1. `MoneyMarketOrder.isRoutedClientSide()` (`routingId != null && originatingLegalEntityCode == null`) already separates a client-side order from a hub-side one.
2. `RemoteRoutedOrderIntake` calls `assignRoutingId(routingId)` **before** `remoteRoutingGateway.route(...)`, precisely so a silent Leg A can still be found by routing id later. So a client-side order sitting in `RECEIVED` after a failed Leg A already satisfies `isRoutedClientSide()`. No new discriminator is needed, and no new column.

## Goals / Non-Goals

**Goals.** Make the length of a client-side order's wait on its TradingHub readable in the client order
view, and mark that wait overdue against a server-owned threshold, without touching the lifecycle.

**Non-Goals.** As listed under *Non-goals* in `proposal.md`: no behaviour change, no new column or
migration, no hub-side surface, no per-LegalEntity thresholds, no sorting or filtering by age.

## Decisions

### D1 — Awaiting the hub is a derived domain query, with no clock

`MoneyMarketOrder` gains:

```java
public Optional<Instant> awaitingHubSince()
```

returning `createdAt` when `isRoutedClientSide()` and `status` is `RECEIVED` or `ROUTED`, and `Optional.empty()` otherwise.

It takes no `Clock` and reads no configuration: it is pure derivation over state the aggregate already holds, so it tests in `mmx-domain` with no fakes. Local (same-Organisation) routing is atomic in the intake transaction, so a locally-routed order is `ROUTED` on the first read and its wait reads as near zero — honest, and not a special case.

*Rejected:* a stored `routed_at` / `awaiting_hub_since` column. `createdAt` is the whole wait the client rep cares about, `updatedAt` moves on any write and cannot be used, and a new column would need a migration and a backfill decision for no added truth.

### D2 — The threshold reaches the adapter through an inbound port

The applicable threshold depends on status and on configuration, which the domain must not read. A new inbound port:

```java
// mmx-application/port/in
public interface HubResponsePolicyQuery {
    Optional<Duration> overdueAfter(OrderStatus status);
}
```

`HubResponsePolicyService` implements it over a `HubResponseThresholds(Duration received, Duration routed)` record, returning the matching duration for `RECEIVED` / `ROUTED` and empty for every other status. `mmx-bootstrap` builds it from properties and wires it into `OrderRestMapper`.

This keeps `mmx-adapter-in-rest` dependent only on `application.port.in` — the rule stays in the application layer and the mapper only asks for a value. `OrderRestMapper` sets both fields from `order.awaitingHubSince()`: when it is empty, both stay null and the JSON is byte-identical to today for every desk queue and every hub-side order.

*Rejected:* injecting `Clock` plus a threshold record straight into the mapper and emitting a boolean. It puts the comparison in the adapter, and the boolean is stale as soon as the page sits open (see D3).

*Rejected:* changing `ClientOrderQueries.listClientOrders` to return a richer `ClientOrderPage`. `toSummaryPage` and `toDetails` are shared by ten endpoints; a new return type ripples through all of them for one read-model field.

### D3 — The server sends the threshold, the browser derives overdue

The response carries `awaitingHubSince` and `hubResponseOverdueAfter`; the UI computes `now - awaitingHubSince` on a ticking signal and compares. The threshold is never decided in the browser — it arrives from the server on every response — but the *comparison* happens where the clock is live.

A server-side boolean would be correct only at the instant the response was built. The column shows a duration that ticks, so an order would read "4h 02m" and still be styled as on-time until the next refresh. One source of truth for the rule, no staleness.

### D4 — Two thresholds, because the two waits are different

| Status | Waiting on | Default |
|---|---|---|
| `RECEIVED` | Leg A — a synchronous REST call | `PT5M` |
| `ROUTED` | Leg B — a human trader at the hub desk | `PT4H` |

A single threshold would either cry wolf over every ordinary `ROUTED` order or hide a Leg A that died in seconds. Both are `java.time.Duration` properties on the deployment, so operators retune without a release.

### D5 — Presentational only

Nothing transitions on overdue. No scheduled job scans for overdue orders, no event is emitted, no retry is triggered. **Silence is never terminal** holds exactly as before; this change only stops silence from being *invisible*. Overdue is a rendering decision over two fields the response already carries.

## Contract

`contracts/002-trader-orders-views/openapi.yaml`, on both `OrderSummaryResponse` and `OrderDetailsResponse`:

```yaml
awaitingHubSince:
  type: string
  format: date-time
  nullable: true
  description: |
    When this client-side order began awaiting its TradingHub: its creation time, while the status is
    RECEIVED (leg A unconfirmed) or ROUTED (leg B pending). Omitted for a hub-side order, for a native
    desk order, and once a terminal outcome has arrived (omit-null serialization).
  x-field-extra-annotation: "@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)"
hubResponseOverdueAfter:
  type: string
  nullable: true
  description: |
    ISO-8601 duration after which this wait is overdue, for this order's status. Set whenever
    awaitingHubSince is set, and omitted whenever it is not. The client compares it against the elapsed
    time; the threshold itself is a deployment setting and is never chosen client-side.
  x-field-extra-annotation: "@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)"
```

`hubResponseOverdueAfter` is a plain string (ISO-8601, e.g. `PT4H`), not `format: duration` — the generator has no portable duration type and the UI parses it itself.

**The annotation alone does not achieve omission.** The generator puts `x-field-extra-annotation` on the
private field but also puts `@JsonInclude(USE_DEFAULTS)` on the getter, which wins, so both fields would
serialize as explicit `null`. `AwaitingHubJsonConfiguration` (in `mmx-adapter-in-rest`) registers a Jackson
mix-in declaring `NON_NULL` on the two getters, scoped to those two properties alone. Every other nullable
field keeps its explicit `null` — in particular `rejectionOrigin`, whose always-present-and-null key is
deliberate and pinned by an existing integration test. `OrderResponseJsonInclusionTest` asserts on serialized
JSON, because a mapper test over object fields is structurally blind to this.

`api-v1.md` gains the same two rows and a sentence that both are client-side-only.

## Configuration

`mmx-bootstrap/src/main/resources/application.yml`:

```yaml
mmx:
  routing:
    awaiting-hub:
      received-overdue-after: PT5M
      routed-overdue-after: PT4H
```

Bound by a `@ConfigurationProperties` record in `mmx-bootstrap`, which constructs the `HubResponseThresholds` the application service takes. The application module stays free of Spring binding.

## Frontend

- `core/models/awaiting-hub.ts`: `formatWait(ms): string` → `"2h 14m"`, `"47m"`, `"38s"`; and `isOverdue(since, threshold, now)` parsing the ISO-8601 duration. Pure functions, unit-tested directly.
- `features/client-orders/client-order-list.component.ts`: an **Awaiting hub** column, populated only on rows carrying `awaitingHubSince`, with an overdue modifier class and a text marker (not colour alone, so it survives a monochrome print and a colour-vision difference).
- A single `signal`-driven ticker in the component updates every 30s — one timer for the table, cleaned up on destroy, not one per row.
- `features/order-details/order-details.component.ts`: an "Awaiting hub" entry under status, on the same rule, ClientRepresentative only.
- Generated types come from `npm run generate:api`; they are never hand-edited.

## Tests

| Layer | Where | What |
|---|---|---|
| domain (`fast`) | `mmx-domain` `MoneyMarketOrderAwaitingHubTest` | `awaitingHubSince()` over the status × side matrix, including a `RECEIVED` client-side order with a routing id and a silent Leg A |
| application (`fast`) | `mmx-application` `HubResponsePolicyServiceTest` | threshold per status; empty for `EXECUTED` / `REJECTED` / `CANCELLED` / `ACCOUNTED` |
| adapter (`fast`) | `mmx-adapter-in-rest` `OrderRestMapperTest` | both fields set together for an awaiting order; **both null for a hub-side `RECEIVED` order** — the desk-queue regression guard |
| bootstrap (`integration`) | `mmx-bootstrap` the existing client-order REST integration class | the two fields on a real `GET /api/v1/orders/client` response, and absent on a desk queue response |
| frontend (Vitest) | `client-order-list.component.spec.ts`, `order-details.component.spec.ts`, `awaiting-hub.spec.ts` | formatting, the overdue boundary, and no column content for a row without the field |

The `integration` and full-reactor runs are CI's job: a cloud session may not run them (`docs/agents/remote-delivery.md`).

## Related architecture candidates

From `.scratch/architecture-deepening/candidates/`, on components this change touches:

- `scheduling-shared-relay-thread.md` (risk, ready-for-agent) — one `@EnableScheduling` thread shared by
  every outbox relay in `mmx-bootstrap` — **not addressed**, and deliberately not worsened: per D5 nothing
  scans for overdue orders, so the server needs no new timer.
- `reviewer-checklist-scalar-defaults.md` (tidiness, needs-triage) — product code that hard-codes values
  the server owns, scalar defaults included — **addressed by D3**: both thresholds are deployment
  properties carried on every response; the browser compares, it never chooses.

`grants-403-error-body-drift.md`, `oncall-currency-free-text.md` and `persisted-role-string-literal.md`
name files this change does not touch (contract 006 and the exception handler, on-call rate settings,
persistence mapping).

The deepening notes `01-unified-intake-architecture.md` and `02-routed-outcome-propagation-architecture.md`
were read. Both reshape the intake and hub→client propagation *services*, which this change does not
enter: `awaitingHubSince()` is a read-only derivation on the aggregate and survives either target shape.

## Risks

- **Threshold defaults are a guess.** `PT4H` for a human desk is plausible, not measured. They are properties precisely so the first week of use can retune them; nothing in the code depends on the value.
- **Clock skew between server and browser** shifts the displayed duration. Irrelevant at a five-minute granularity, and the alternative (server-computed boolean) is worse per D3.
- **Shared schema.** The one real hazard is leaking the fields onto hub-side rows. The adapter test above is the guard, and it asserts absence, not just presence.
