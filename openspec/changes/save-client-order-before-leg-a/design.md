# Design: save-client-order-before-leg-a

## Context

See `proposal.md` for the four problems. The code facts that shape the approach:

- `TransactionalIntakeUseCase` (`mmx-bootstrap`) puts one `@Transactional` around the whole intake. For a remote TradingClient, two HTTP calls run inside it: account resolution (up to 5 s) and Leg A (up to about 31 s).
- `ResilientRemoteRoutingGateway` retries inside the call (three attempts) and holds the circuit breaker. Its state fields are shared by request threads without synchronisation.
- `RemoteRoutingGatewayRestAdapter` maps `200` to accept, `422` to reject, and everything else to "transient failure", including `400`, `401` and `403`. Its request timeout is 10 s, but `HttpRequest.timeout` stops counting at the response headers, so a stalled body has no limit.
- The hub looks up `(originatingLegalEntityCode, routingId)` before it validates anything, so a repeated request returns the same accept whatever the hub-side order's status.
- There is **no optimistic locking**. `JpaOrderRepository.save` writes the full row and the last writer wins. The domain alone does not protect against a late answer either: `ROUTED → REJECTED` is a legal transition, so a late `422` would be applied to a `ROUTED` order.
- `spring.jpa.open-in-view` is not set, so Spring Boot's default (`true`) applies.
- `RoutingOutcomeOutboxAdapter`, `RoutingOutcomeRelay` and `RoutingOutcomeRelayWorker` are the existing outbox and relay for Leg B on the hub.

## Goals / Non-Goals

**Goals**

- At any moment, each client-side order is either answered or has a stored request that will be sent again.
- One place decides what a Leg A answer does to an order, used by both intake and the relay.
- Retry has one owner.

**Non-goals** (design level; product non-goals are in `proposal.md`)

- No general outbox framework. The table and relay follow the existing pattern and stay separate.
- No optimistic locking on orders. See decision 6.
- No change to `ApplyRemoteOrderOutcomeService` or to any hub code.

## Overview

```
POST /orders ─▶ IntakeService ─ duplicate? ─▶ 200, existing order
                    │ remote TradingClient
                    ▼
             RemoteRoutedOrderIntake
               refusals the client decides alone, account resolution (HTTP)   no transaction
               ┌ tx 1 ┐ save RECEIVED + routing id, store request             UnitOfWork
               └──────┘
             LegAHandshake.attempt
               RemoteRoutingGateway.route (HTTP)                              no transaction
               ┌ tx 2 ┐ lock order, apply only if RECEIVED, close request     UnitOfWork
               └──────┘
                    ▲
 LegAResendRelay ─▶ ResendLegAUseCase ─ claim next due request (own short tx)
                                      └ not sent, circuit open: release the claim (own short tx), end the batch
```

| Piece | Module | Role |
|---|---|---|
| `UnitOfWork` (`port/out`) | `mmx-application`; `TransactionTemplate` implementation in `mmx-bootstrap` | Runs a block in one transaction |
| `LegARequestOutbox` (`port/out`) | `mmx-application`; adapter in `mmx-adapter-out-messaging` | `schedule`, `claimNextDue`, `release`, `close` |
| `LegAHandshake` (service) | `mmx-application` | Sends one request and applies its answer; reports `ANSWERED`, `UNANSWERED` or `NOT_SENT` |
| `ResendLegAUseCase` (`port/in`) and its service | `mmx-application` | Resends due requests; releases a claim that was not sent |
| `LegAResendRelay` | `mmx-adapter-out-messaging` | `@Scheduled` tick that calls the use case |
| `findByIdForUpdate`, `saveNewClientOrder` on `OrderRepository` | port in `mmx-application`; `mmx-adapter-out-persistence` | Locked read; insert that reports a duplicate |

Dependencies keep pointing inward. An outbound adapter calling `application.port.in` has a precedent in `RoutingOutcomeV1Consumer`.

**HTTP.** No schema changes. The canonical files are `contracts/002-trader-orders-views/openapi.yaml` and `contracts/007-cross-org-routing/openapi.yaml`, with their `api-v1.md` mirrors. Descriptions feed the generated `*Api` interfaces in `mmx-adapter-in-rest`, so codegen runs after the edit, but no controller changes.

## Decisions

### 1. The first request is sent synchronously, once, after the commit

Intake sends one Leg A request after transaction 1 and returns the status the order then holds. If the hub is silent, it returns `RECEIVED` and the relay takes over.

*Rejected: relay only.* Intake would always return `RECEIVED`. Callers would lose the immediate `ROUTED` or refusal they get today, in the normal case and not only on failures.
*Rejected: synchronous with the three in-call attempts.* See decision 8.

This changes what a caller sees after a short network failure (proposal, open question 1).

### 2. The resolved request is stored, not rebuilt

The outbox row holds the complete `RemoteRoutingRequest`: resolved hub-side portfolio number, hub institution code, counterparty account snapshot and order terms. Decimals are stored exactly.

*Rejected: rebuild from the order when sending.* It would call the external identity endpoint again. That adapter fails closed, so an outage would reject an order the hub may already hold. Account and institution data could also have changed since, so two requests with one routing id could carry different terms.

### 3. One new table, written in the same transaction as the order

`V29__leg_a_request_outbox.sql` (V28 is the latest today; check again before merging):

| Column | Notes |
|---|---|
| `routing_id` | primary key, so one request per client-side order |
| `client_order_id` | foreign key to `money_market_order` |
| `payload` | the stored request, as JSON |
| `status` | `PENDING` or `CLOSED` |
| `attempts`, `last_attempt_at`, `next_attempt_at` | resend timing |
| `created_at` | |

with an index on `(status, next_attempt_at)`.

`schedule` requires an existing transaction, like the Leg B outbox adapter. It records the synchronous request as attempt 1 and sets `next_attempt_at` to now plus the initial backoff. If the client deployment dies at any later point, the row is already due for the relay. A refusal the client decides alone writes no row.

*Rejected: extra columns on `money_market_order`.* That puts transport metadata on the domain record, which ticket 08 rules out, and every full-row save elsewhere would overwrite it.

### 4. The relay claims a request before sending it

`claimNextDue` runs in its own short transaction. It takes the row that has been due the longest with `FOR UPDATE SKIP LOCKED`, increments `attempts`, moves `next_attempt_at` forward and commits. It returns a `Claim`: order id, request, attempt number and previous due time. Only then is the request sent.

- Backoff is `min(initial × 2^(attempts − 1), max)`, with 15 s initial and 60 s maximum. The initial value is above the 10 s limit on one exchange (decision 8), so the relay does not normally repeat a request that is still running. Correctness does not depend on that; it only avoids useless calls.
- The relay polls every second and handles at most 20 requests per tick. Orders are independent, so a waiting request never blocks another. This differs from the Leg B relay, which must keep order.
- **Nothing sent, because the circuit is open (`NOT_SENT`):** the relay calls `release(claim)` in its own short transaction and ends the batch. The request gets back its due time and attempt count, unless it was closed or claimed again since. So the longest-due request is the relay's next probe. Without this, an order that keeps failing with something other than `400` could take every probe and starve the others.
- While the circuit is open, the relay therefore claims and hands back one due row about every second. `last_attempt_at` is not restored, so it then shows the time of the claim, not of a request.
- **Several instances:** `SKIP LOCKED` gives a due request to one instance. If two requests for one order still overlap, the hub answers both with the same accept, and decision 6 applies the answer once.
- A payload that cannot be read is logged at ERROR with its routing id, never its content. It has already been rescheduled, so it does not block other rows.

*Rejected: hold the row lock while sending,* as the Leg B relay does. That is an HTTP call inside a transaction.

### 5. What ends resending

| Event | Order | Request |
|---|---|---|
| `200` | `RECEIVED → ROUTED` | closed |
| `422` | `RECEIVED → REJECTED`, `ROUTING_FAILURE` | closed |
| Order no longer `RECEIVED` (Leg B came first) | unchanged | closed at the next claim, without sending |
| Anything else, for any length of time | stays `RECEIVED` | stays `PENDING` |

Attempts, age and the overdue threshold never end it. The Leg B service does not know the outbox exists; the resend use case checks the order before it sends.

*Rejected: close the request from the Leg B service.* It adds a second writer for no gain. The claim check is needed anyway, because an outcome can arrive between the two.

### 6. A Leg A answer is applied under a row lock, and only to a `RECEIVED` order

`LegAHandshake` applies an answer in transaction 2: read the client-side order with a pessimistic row lock, apply the answer only if the status is `RECEIVED`, close the request, write the audit entry. Otherwise it only closes the request.

Concurrent Leg B outcome for the same order:

- **Leg B commits first:** Leg A waits for the lock, sees the new status and changes nothing.
- **Leg A commits first:** Leg B then writes its own status over it. That is the intended precedence. An `EXECUTED` that was read against `RECEIVED` is a broken pair on that attempt only, and the consumer's next attempt succeeds.

The audit entries `ORDER_ROUTED` and `ORDER_ROUTING_REJECTED` move from `IntakeService` to this step for remote orders, so an order routed by a resend is audited too, once.

*Rejected: optimistic locking (`@Version`).* It would have to travel through the `MoneyMarketOrder` aggregate and every desk operation. It is worth having, but as its own change (see Related architecture candidates).
*Rejected: `UPDATE … WHERE status = 'RECEIVED'`.* It copies the domain transition into SQL.

### 7. Transactions are opened by the application service, through a port

`IntakeService` runs native and local intake in one `UnitOfWork`, exactly as today. For a remote TradingClient, `RemoteRoutedOrderIntake` and `LegAHandshake` open the two short transactions shown above, and nothing wraps the calls between them. `TransactionalIntakeUseCase` is removed.

This narrows decision 3 of `.scratch/architecture-deepening/01-unified-intake-architecture.md` ("one `TransactionalIntakeUseCase` wrapper"). That decision was made for the local two-record write, which stays atomic. Its aim of keeping `@Transactional` out of `mmx-application` is kept. Its decision 4 (concrete collaborators, no speculative port) is why `LegAHandshake` is a plain class.

`spring.jpa.open-in-view` is set to `false`. With the default, the web request keeps one persistence session, and with it a pooled connection, until the response is written. A 10 s hub call would then hold one of 10 connections although no transaction is open, and transaction 2 could read the order from the session cache instead of the database. The only lazy association in the code base is `MmxUserScopeEntity.user`, and the full integration suite runs with the new setting.

*Rejected: more `Transactional*UseCase` wrappers around partial steps.* It needs two extra ports that exist only to carry an annotation.

### 8. The outbox is the only owner of retry

The in-call loop, `Sleeper`, `ThreadSleeper` and the settings `max-attempts` and `initial-backoff-ms` are removed. `ResilientRemoteRoutingGateway` keeps the circuit breaker and the operational signal. `RemoteRoutingRetryPolicy` becomes `RemoteRoutingCircuitPolicy(failureThreshold, recoveryDuration)`, and `mmx.cross-org.retry.*` becomes `mmx.cross-org.circuit.*`.

- The breaker state becomes safe for concurrent use, because the relay now shares it with request threads. While half open, exactly one request is let through.
- When the circuit is open, nothing is sent: intake returns `RECEIVED` at once, and the relay releases its claim and ends its batch (decision 4). `RemoteRoutingCircuitOpenException` means only this. The request that trips the circuit or fails the probe was sent, so it throws its own transient failure and keeps its backoff. After recovery a request waits at most the maximum backoff.
- `400` does not count toward opening the circuit. The hub is up, and the problem lies in one request. Without this rule, an order the hub can never parse would now reopen the circuit again and again and hold up every other order. `401` and `403` still count, because they affect every request from this deployment. All of them leave the order `RECEIVED` and log a warning.
- One exchange ends within 10 s, response body included. The adapter uses `sendAsync` with a deadline and cancels the exchange at the limit or when its thread is interrupted. With `HttpRequest.timeout` alone, a stalled body could block the relay, or leave the breaker half-open for good. A timeout or lost connection logs one WARN with the routing id and the failure class, never the message.

*Rejected: keep quick in-call retries as well.* There would be two owners of retry, and intake would again block for about 31 s.

### 9. A concurrent duplicate is answered as a duplicate

Account resolution still runs before the save, so two submissions can both pass the duplicate check. The unique index on `(legal_entity_code, external_order_reference)` then rejects the second insert. `saveNewClientOrder` flushes and reports exactly that violation as `DuplicateClientOrderException` (`mmx-domain`, next to `DuplicateRoutedHubOrderException`). `IntakeService` then answers `200` with the existing order and sends nothing.

`save` keeps its behaviour for every other path, which an existing test pins. Native and local intake can hit the same race; there it creates no second order and ends in a `500`, as today.

*Rejected: save before resolving the account.* The order would be visible without a sendable request, which is the stranded state this change removes.

### 10. The scheduler gets one thread per relay

All `@Scheduled` relays share Spring's single default thread. A resend can take 10 s, so without a change a silent hub would delay the back-office, on-call and institution relays. `spring.task.scheduling.pool.size: 5` gives each of the five relays a thread. Each relay still runs one tick at a time.

This addresses the candidate `scheduling-shared-relay-thread.md`. If that fix lands separately first, this change only raises the number.

*Rejected: a dedicated scheduler bean for this relay.* Spring Boot stops creating its own scheduler once another one is defined, so the other relays could move onto the new bean unnoticed.

### 11. Orders already `RECEIVED` at rollout are not resent

They have no stored request, SQL cannot resolve the hub-side account, and older rows have no routing id. See Migration Plan for the query that finds them.

*Rejected: a one-time backfill at startup.* It is a scan of orders by status, and it risks a second hub-side order where the hub accepted under a routing id the client never saved.
*Rejected: resend when Portfolio Management repeats the submission.* It makes a duplicate request do work.

### 12. No domain-level sweep

Ticket 08 of `cross-org-order-routing` rules out a periodic domain sweep and domain state for retry. Both hold: the relay reads only its own rows, attempts and timing never reach the domain or the API, and there is no new status.

### 13. The awaiting-hub wait needs no code

`awaitingHubSince` is the creation time and stays so through any number of resends. A `RECEIVED` order is now listed during the first request with a wait of seconds, and is marked overdue only after `PT5M`. Resending neither starts nor stops at that threshold. Only comments that call Leg A "a synchronous call" change: in `application.yml`, `HubResponseThresholds` and `AwaitingHubProperties`.

### 14. Local pairs are left alone

Local routing makes no HTTP call and commits both records in one transaction, so none of the four problems can occur.

## Where tests live

| Behaviour | Test | Category |
|---|---|---|
| Save, then send, then apply; no HTTP inside a transaction; crash after the commit | `RemoteRoutedOrderIntakeTest`, `LegAHandshakeTest`, `ResendLegAServiceTest` (`mmx-application`, in-memory fakes) | `fast` |
| Circuit breaker only, thread safety, `400`, time limit including the body | `RemoteRoutingGatewayCircuitTest` (`mmx-application`), `RemoteRoutingGatewayRestAdapterTest` (`mmx-adapter-out-integration`) | `fast` |
| Stored request round trip, backoff, release | `LegARequestOutboxAdapterTest` (`mmx-adapter-out-messaging`) | `fast` |
| One failing order does not starve the others through the circuit | `ResendLegAServiceTest` (`mmx-application`) | `fast` |
| Row lock, duplicate detection | `JpaOrderRepositoryClientOrderTest` (`mmx-adapter-out-persistence`) | `integration` |
| Claim with `SKIP LOCKED` and release on PostgreSQL | `LegARequestOutboxIntegrationTest` (`mmx-bootstrap`) | `integration` |
| Whole flow against a programmable stub hub | `RemoteIntakeLegAIntegrationTest` (`mmx-bootstrap`, client role) | `integration` |

The crash scenario is proven at two levels: a gateway fake that throws an `Error` after the commit, and an integration test that commits the order and its request without sending. Killing a real process belongs to the running-stack proof.

## Risks / Trade-offs

- **[A refused retry followed by an accepted older request becomes somewhat more likely]** The hub remembers nothing about a refusal. If an old request is still queued at the hub when a later one is refused, and the grant or institution changes in between, the old one can be accepted afterwards. Today there are at most three requests in about 31 s; now there can be many over a long outage. The client-side order is then `REJECTED` with a live hub-side order. Leg B `ACCEPTED` on a `REJECTED` order is silently ignored, so the first visible sign is a dead-lettered `EXECUTED`. → Resends wait longer than the 10 s limit on one exchange, so requests rarely overlap, and a refusal ends resending. The real fix is a hub that remembers refusals; recommended as the next change.
- **[A resend can reach the hub with a stale value date]** The hub does not check it, and the desk's default `NEAR_TERM` view hides a past value date. → The client order view shows the order as overdue. Proposal, open question 2.
- **[Intake answers `RECEIVED` more often]** → Documented in contract 002. Proposal, open question 1.
- **[Turning off `open-in-view` affects every endpoint]** → One lazy association exists. The full suite covers the rest, and the setting can be reverted on its own.
- **[The stored request repeats order data in a second table]** → Same database and access as the order. The content is never logged.
- **[Closed rows accumulate]** → Same as the existing outbox tables. No purge exists for any of them.
- **[A crash during account resolution loses the submission]** → Nothing has been saved or sent, so repeating it is safe.
- **[The protocol model does not prove the code]** In the model, save-first with resending gives one hub-side order per submission and no stranded order. → The integration scenarios and the running-stack proof cover the code itself.

## Migration Plan

1. Deploy the client deployment. The hub needs no change and no particular order.
2. `V29` only adds a table.
3. Rename any environment override of `mmx.cross-org.retry.failure-threshold` or `recovery-duration-ms` to `mmx.cross-org.circuit.*`. Spring ignores the old names without a warning.
4. On the client deployment, list orders that will not be resent:

   ```sql
   SELECT id, legal_entity_code, external_order_reference, routing_id, created_at
   FROM money_market_order o
   WHERE o.status = 'RECEIVED'
     AND o.originating_legal_entity_code IS NULL
     AND NOT EXISTS (SELECT 1 FROM leg_a_request_outbox r WHERE r.client_order_id = o.id);
   ```

   For each, check on the hub whether a hub-side order with that external reference exists. If not, Portfolio Management submits it again under a new reference. MMX has no action that closes the old order.
5. **Rollback:** the previous build ignores the table. Requests still `PENDING` are not resent until this version runs again.

## Related architecture candidates

- `scheduling-shared-relay-thread.md` — all relays share one scheduler thread — addressed (decision 10)
- `routed-client-fixture-gaps.md` — gaps in the shared routed-client test fixtures — not addressed by this design
- `contract-002-omit-null-drift.md` — contract 002 claims omit-null for fields that serialize as `null` — not addressed; this change edits other prose in the same files

Not filed yet, for the orchestrator to consider:

- `money_market_order` has no optimistic locking, so concurrent desk operations on one order overwrite each other (decision 6).
- `ApplyRemoteOrderOutcomeService` loads and saves in two separate transactions.

Notes read: `01-unified-intake-architecture.md` (narrowed, decision 7), `02-routed-outcome-propagation-architecture.md` (hub-side propagation, not touched).
