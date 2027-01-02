# Design: hub-remembers-refusals

Java paths are shortened: `…/service/X.java` is `backend/mmx-application/src/main/java/com/mmx/order/application/service/X.java`, and other files are named by module. Line numbers are those of `7916e23`.

## Context

The client deployment resends a Leg A request until the hub accepts or refuses it, or until Leg B closes the wait (`…/service/ResendLegAService.java:47-72`). Several requests for one routed order can therefore be in flight at once, and they can reach the hub in any order.

- **The hub remembers accepts only.** `…/service/AcceptRoutedHubOrderService.java:81-85` answers a repeat from the hub-side order. The refusals at `:92-103` leave nothing behind.
- **The loser of two simultaneous accepts gets no answer.** The service catches the unique-index violation (`:113-117`), but by then the transaction is rollback-only, as its own javadoc says (`:34-37`). The client gets a `500` and resends. The spec asks for "catch the violation … return the same accept", which the code cannot deliver this way.
- **The hub does not check the value date.** `createHubSideFromRouting(draft, today)` never uses `today` (`mmx-domain`, `MoneyMarketOrder.java:153-184`).
- **Leg B loads and saves in separate transactions.** `…/service/ApplyRemoteOrderOutcomeService.java:41` reads without a lock, and each branch saves later (`:56`, `:73`, `:85`, `:98`). The bean has no transaction wrapper (`mmx-bootstrap`, `CrossOrgRoutingModuleConfiguration.java:168-173`), and neither has the Kafka listener. Leg A already applies its answer under a row lock, in one transaction (`…/service/LegAHandshake.java:73-95`).

## Goals / Non-Goals

**Goals**

- For one routed order, the hub gives one answer, for good, even under concurrency.
- The hub creates no order whose value date has passed.
- Leg B never overwrites a Leg A answer.
- The first sign of a disagreement between the two sides is visible in the logs.

**Non-Goals**: those listed in `proposal.md`. In short: no client-side rejection on the value date, no repair of existing pairs, no `@Version` on orders, no change for local pairs.

## Overview

```
Leg A at the hub, in one transaction (the existing @Transactional wrapper)

  membership check ── fails ──────────────────────────────► 403, nothing stored
        │
  hub-side order exists? ── yes ──────────────────────────► 200
        │ no
  evaluate: value date → institution → grant                 (an accept or a refusal)
        │
  INSERT decision … ON CONFLICT DO NOTHING                   (waits for a concurrent request)
        │
        ├─ a decision already stands ─────────────────────► answer that decision
        ├─ recorded, refusal ── commit ───────────────────► 422
        └─ recorded, accept ── order + ACCEPTED event ── commit ─► 200
```

## Decisions

### 1. One table holds the decision, accept or refusal

`V30__routed_order_decision.sql`:

```sql
CREATE TABLE routed_order_decision (
    originating_legal_entity_code VARCHAR(3)   NOT NULL,
    routing_id                    UUID         NOT NULL,
    decision                      VARCHAR(20)  NOT NULL,
    reason                        VARCHAR(500),
    decided_at                    TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_routed_order_decision PRIMARY KEY (originating_legal_entity_code, routing_id),
    CONSTRAINT ck_routed_order_decision CHECK (decision IN ('ACCEPTED', 'REFUSED')),
    CONSTRAINT ck_routed_order_decision_reason CHECK ((decision = 'REFUSED') = (reason IS NOT NULL))
);
```

- **Accepts are stored too, and that is the point.** If the table held refusals only, an accept would be unique in `money_market_order` and a refusal unique in the new table. Two requests could then each commit in their own table. One primary key for both outcomes is what makes the database enforce one decision.
- **The reason is stored**, so a repeat gets the original text. The reason ends up on the client-side order, so the PM must read the cause that counted, not one that happens to be true later. Contract 007 allows 500 characters.
- **V30 is free.** No `V3x` migration exists on any branch or worktree checked while writing this; the task confirms it again. Flyway runs on every deployment, so a client deployment gets the table too and leaves it empty, as with the other routing tables.

### 2. What counts as a decision

| Hub response | Recorded? | Why |
|---|---|---|
| `200` accept | yes | |
| `422`: value date passed, unknown institution, closed to new business, missing hub counterparty account, grant violation | yes | These are the hub's business answers, and the client deployment closes the order on them |
| `403` membership, `401` credential | no | Not an answer: the order stays `RECEIVED` and is resent. Operations can fix it, and the order should then go through |
| `400` invalid request | no | Same. It is also decided in `mmx-adapter-in-rest`, before the use case runs |
| `5xx` | no | The transaction rolled back |

The rule is the one the client deployment already applies: only `200` and `422` are answers (`mmx-adapter-out-integration`, `RemoteRoutingGatewayRestAdapter.java:81-94`). On the hub, `422` comes from one place only, a `Reject` returned by the use case (`mmx-adapter-in-rest`, `RoutedOrderAcceptController.java:53-57`). No exception handler maps to `422`, so no refusal can escape the table.

### 3. The insert decides, not a read

A new out-port in `mmx-application` has one method:

```java
/** Records the decision, unless one already stands for this routed order; that one is then returned. */
Optional<RemoteRoutingResponse> recordUnlessDecided(
        LegalEntityCode originatingLegalEntityCode, RoutingId routingId,
        RemoteRoutingResponse decision, Instant decidedAt);
```

The adapter runs `INSERT … ON CONFLICT DO NOTHING`. When no row was inserted, it reads the standing decision. On PostgreSQL:

- an insert that meets an uncommitted row with the same key **waits** for that transaction;
- if the other transaction commits, nothing is inserted **and nothing is raised**, so our transaction stays usable. The read that follows is a new statement and sees the committed row, because isolation is the default, READ COMMITTED;
- if the other transaction rolls back, our insert succeeds and our decision counts.

So the first commit wins, and the loser gets a real answer instead of a `500`. A sequential repeat of a refusal takes the same path: it is evaluated again, the insert finds the standing row, and the original refusal is returned. One path means that the simple test and the concurrent test prove the same code. The repeated evaluation costs a few reads, at most once a minute for a waiting order.

**The row is recorded before the order is saved.** Otherwise two accepts would collide on the order's unique index first, which raises an exception and brings back the rollback-only problem. That index stays as a last safeguard. The catch block at `AcceptRoutedHubOrderService.java:113-117` is removed: a violation now means a defect, and becomes a `500` that the client deployment resends.

**The transactional wrapper does not change.** `TransactionalAcceptRoutedHubOrderUseCase` is a plain `@Transactional` method. A returned `Reject` is a normal return, so the refusal commits, and it commits before the controller writes the response. An exception rolls back both the decision and the order. The adapter requires an existing transaction (`Propagation.MANDATORY`), like the outbox adapters, so a missing wrapper fails at once.

**The existing order lookup stays first** (`:81-85`). It answers for orders accepted before V30, so no data migration is needed.

Alternatives considered:

- **Record refusals only.** Rejected: see decision 1.
- **Save a refused order as a `REJECTED` hub-side order.** One index would then cover both. Rejected: the spec says that a refusal creates no hub-side order, and the order would appear on the desk and in the accounting queries.
- **An advisory lock per routing id.** Rejected: it protects only code that remembers to take it. The user asked for the database to enforce the rule.
- **SERIALIZABLE isolation.** Rejected: it raises on conflict, so the loser gets a `500` again.
- **Two port methods, find and then insert.** Rejected: the find would be a second path that only saves a few reads.

### 4. "Passed" means strictly before the hub's UTC date

The check is one line in `AcceptRoutedHubOrderService`, `request.valueDate().isBefore(clock.today())`. It runs first in the evaluation and applies to every operation. The reason reads `Value date 2026-12-30 has passed`.

- **Strictly before.** An order with a value date of today can still be executed today. `OnCallRateCurvePolicy` uses the same comparison for backdated rates, and the desk's near-term view starts at today (`…/service/DeskOrderQueryService.java:66`), so the hub refuses what the desk would hide.
- **Not "today + 2".** That rule is for new orders at intake (`MoneyMarketOrder.java:126`). An order that met it at intake and waited one day must still go through.
- **`Clock.today()`, which is the UTC date** (`mmx-adapter-out-integration`, `SystemClock.java:17-18`). Intake, routing and the trader's update all use it for the value date rule. The desk view uses Europe/Paris (`DeskOrderQueryService.java:24`). They differ for one or two hours after midnight in Paris, and then the hub is the more lenient one. See open question 1 in the proposal.
- **Every operation**, because the intake rule also applies to every operation.
- **A repeat of an accepted order is not affected.** The order lookup answers it before the evaluation. A repeat of a refusal keeps its first reason, even once the value date has passed as well.
- **It belongs to the application layer**, next to the other accept rules. In the domain factory it would have to throw, and an `InvalidOrderException` maps to `400`, which is not an answer.

The client deployment gets no such check. Only the hub knows whether it already accepted the order, so a client-side rejection would create the very disagreement this change removes.

### 5. Leg B applies under the same lock as Leg A

`ApplyRemoteOrderOutcomeService` takes the `UnitOfWork` port, and `apply` runs in one unit: locked read, status check, save.

- **New method on `OrderRepository`: `findRoutedClientOrderByRoutingIdForUpdate`**, a `PESSIMISTIC_WRITE` query like `findByIdForUpdate` (`mmx-adapter-out-persistence`, `SpringDataOrderRepository.java:22-25`). The unlocked method stays for local pairs (`RoutedOrderOutcomePropagationService`).
- **The locked read must be the first read of the order in the transaction.** An unlocked find followed by `findByIdForUpdate` looks equivalent but is not: Hibernate would return the entity it already holds, with the old status.
- **`UnitOfWork`, not a `Transactional*UseCase` wrapper.** Both work. `UnitOfWork` is what Leg A uses, and in-memory tests can then check that the read, the check and the save share one unit.
- **No deadlock.** Leg B locks one row, the order. Leg A locks the order and then its request row (`LegAHandshake.java:78-94`). The resend's claim, close and release lock only the request row (`ResendLegAService.java:49`, `:63`, `:69`). Nothing takes the request row first and the order second.
- **Waits are short.** No HTTP call runs under the lock: Leg A sends outside its unit (`LegAHandshake.java:67`, `:73`).
- **Failures keep their handling.** `UnitOfWork` rethrows the same exception, so a broken pair is still dead-lettered after the configured attempts. A lock failure is classified transient and retried.

A second benefit: two simultaneous deliveries of one `EXECUTED` for a Subscription can no longer each generate a client contract number (`ApplyRemoteOrderOutcomeService.java:63-66`).

### 6. Leg B on an order that Leg A refused

Decided by the user: a refused order never comes back to life on its own.

| Leg B outcome | Order `REJECTED` by Leg A | Order `REJECTED` by the hub trader |
|---|---|---|
| `ACCEPTED` | unchanged, **WARN** (new) | unchanged, silent |
| `EXECUTED`, `CANCELLED` | broken pair, dead letter (as today) | broken pair, dead letter (as today) |
| `REJECTED` | no-op, reason and origin kept (as today) | no-op (as today) |

- **How the two columns are told apart.** `rejectionOrigin` is `TRADER` in the right column. Everything else counts as the left one, including `null` on orders rejected before V28: when the origin is unknown, a needless warning is better than a missed one.
- **Why the right column is silent.** Kafka delivers at least once, so `ACCEPTED` can be replayed after the trader's `REJECTED` was applied. Both sides agree then. This narrows the user's wording ("warn for the `REJECTED` case") to what it was meant for, an order rejected by Leg A. See open question 2.
- **How it is logged.** `mmx-application` has no logging dependency, and it reports through ports. `OperationalSignalPort` already exists for cross-org alerts on the client deployment, and its adapter logs at WARN (`LoggingOperationalSignalAdapter`). It gets a second method, `emitAcceptedForRefusedOrder(RemoteOrderOutcome.Accepted outcome)`. The line names the routing id, the LegalEntity and the time of the accept, never the payload. `RemoteRoutingGatewayCircuitTest` implements the port with a lambda, so it needs a small class instead.
- **When it can still happen.** Once both sides run this change, Leg A cannot produce it: the hub never accepts after a refusal. What remains is a refusal given before the upgrade, or a defect. That is why it is worth a warning.

### 7. Decisions are kept, and nothing is backfilled

- **No purge.** The client deployment resends without a time limit, so there is no age after which a refusal can safely be forgotten. The table grows by one small row per routed order, more slowly than `money_market_order`. If a purge is ever needed, the value date gives a safe bound: once it has passed, the hub refuses the request anyway.
- **No backfill.** Orders accepted before V30 are found by the order lookup. Refusals given before V30 are unknown, so a repeat is evaluated once more and then remembered.

### 8. Contracts change in wording only

Canonical files: `contracts/007-cross-org-routing/openapi.yaml` with its mirror `api-v1.md`, and `contracts/002-trader-orders-views/openapi.yaml` with its mirror `api-v1.md`. The generator builds `CrossOrgRoutingApi` and the DTOs in `mmx-adapter-in-rest` from them. Paths, fields and statuses stay the same, so `RoutedOrderAcceptController` does not change.

The wording must change because the behaviour does:

- **007** promises the same answer only for an accepted request. It must also cover a refused one, and list the passed value date. The `reason` description also mentions "non-membership", which contradicts the `422` text of the same file; it is corrected on the way.
- **002** tells the PM not to resubmit a `RECEIVED` order under a new reference, but not what to do after `REJECTED`. One sentence is added.

## Where code and tests live

Dependencies keep pointing inward: `mmx-application` owns the ports, and the adapters implement them.

| Piece | Module | Tests |
|---|---|---|
| Evaluation, value date, use of the decision | `mmx-application`, `AcceptRoutedHubOrderService` | `AcceptRoutedHubOrderUseCaseTest`, `AcceptRoutedHubOrderIdempotencyTest` (`fast`) |
| `RoutedOrderDecisions` out-port | `mmx-application`, `port/out` | in-memory fake in `support/` |
| `JpaRoutedOrderDecisions`, entity, Spring Data repository | `mmx-adapter-out-persistence` | `RoutedOrderDecisionIntegrationTest` in `mmx-bootstrap` (`integration`, PostgreSQL) |
| Locked read by routing id | `mmx-adapter-out-persistence`, `JpaOrderRepository` | `JpaOrderRepositoryClientOrderTest` (`integration`, H2) |
| Leg B unit of work and warning rule | `mmx-application`, `ApplyRemoteOrderOutcomeService` | `ApplyRemoteOrderOutcomeUseCaseTest` (`fast`) |
| The WARN line | `mmx-adapter-out-integration`, `LoggingOperationalSignalAdapter` | `LoggingOperationalSignalAdapterTest` (`fast`) |
| V30, wiring | `mmx-bootstrap`, `CrossOrgRoutingModuleConfiguration` | `RoutedOrderDecisionIntegrationTest`, `RemoteIntakeLegAIntegrationTest` (`integration`) |

The decision table is proved on PostgreSQL, not on the persistence module's H2. The waiting behaviour of `ON CONFLICT` is the thing to prove, and H2 would prove something else.

## Interactions with the separate change

The account lookup outage and the outbound HTTP body timeout are handled later.

- **Account lookup.** When the lookup fails, the client deployment rejects the order itself and sends no Leg A, so the hub records nothing. If that change later retries the lookup, the first Leg A may leave long after intake. The value date check of this change then protects the hub.
- **Body timeout.** No interaction. Leg A already has a deadline over the whole exchange.

## Risks / Trade-offs

- **[A refusal caused by a short-lived mistake is now permanent for that order]** → Intended, and decided by the user. The PM submits a new order; the spec and contract 002 say how.
- **[A `422` that the hub did not produce, for example from a proxy, closes the client-side order while the hub knows nothing]** → Exists today, because the client deployment trusts any `422`. Not changed here. If the hub accepted another request for that order, its `ACCEPTED` event now triggers the warning.
- **[A request waits for a concurrent one on the same key]** → Only for the same routed order, and only as long as one short transaction. Requests for other orders are not affected.
- **[Pairs that disagree since before the upgrade]** → Not repaired. The warning and the dead letters show them when their next Leg B event arrives.
- **[The warning is repeated if Kafka redelivers the record]** → Accepted. It is rare, and the line names the order.

## Migration Plan

1. Deploy the hub first or the client deployment first: the order does not matter, because the wire format is the same.
2. Flyway creates an empty table. No existing row changes.
3. Each Organisation runs one deployment that is stopped and started. If old and new hub versions ever ran together, the old one would ignore stored refusals for that time.
4. **Rollback:** the previous version ignores the table. Refusals recorded in the meantime are forgotten again, which is today's behaviour. The table can stay.

## Related architecture candidates

Notes read: `.scratch/architecture-deepening/01-unified-intake-architecture.md` and `02-routed-outcome-propagation-architecture.md`. Both concern local intake and the hub's own propagation, and neither module changes here. Decision 4 of note 01 (concrete collaborators, no speculative port) is respected: the one new port stands in front of a database table.

- `hub-forgets-refusals.md` — the hub keeps no record of a refusal, and accepts a passed value date — addressed
- `client-order-write-concurrency.md` — Leg B applies an outcome without a lock — addressed for Leg B; `OrderEntity` still has no `@Version`, so desk writes are not covered
- `identity-lookup-outage-rejects-orders.md` — an unreachable account lookup rejects the client-side order — not addressed by this design
- `outbound-http-body-timeout.md` — outbound calls have no limit once the headers arrive — not addressed by this design
- `contract-002-omit-null-drift.md` — contract 002 promises omitted nulls that are sent — not addressed by this design (002 gets one sentence elsewhere)
- `routed-client-fixture-gaps.md` — the fixture has no hub-side lookup or execute step — not addressed by this design
- `cross-org-start-script-cleanup.md` — the cross-org start script does not clean up well, which matters for the proof run only — not addressed by this design
