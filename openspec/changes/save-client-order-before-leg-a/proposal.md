# Proposal: save-client-order-before-leg-a

## Why

In cross-org routing, the client deployment calls the TradingHub (Leg A) from inside the intake transaction and saves the client-side order only when the call is over. That call can last about 31 seconds (three attempts of up to 10 seconds, plus backoff). Until it ends, nobody else can see the order, and if the client deployment dies the order is lost. (Below, "the hub" is the TradingHub's deployment and "the client deployment" is the TradingClient's.) Four problems follow:

1. **Duplicate hub-side order on a repeat.** Portfolio Management submits the same external order reference again while the first call is still running. Intake finds no order, creates a new one with a new routing id, and the hub creates a second hub-side order.
2. **Hub-side order without a client-side order.** The client deployment stops after the hub accepted but before the save. A resubmission then creates a second hub-side order.
3. **Lost outcome.** A Leg B outcome that arrives during the call finds no client-side order and is dead-lettered. The two statuses can then differ for good: hub `REJECTED` with client `ROUTED`, or hub `EXECUTED` with client `RECEIVED`.
4. **Nothing resends Leg A.** After three unanswered attempts the order stays `RECEIVED` and no code tries again, although `order-routing` ("Silence is never terminal for a remote client-side order") requires indefinite retry.

Problems 1, 3 and 4 were reproduced against the real service classes. Problem 2 was found by a model of the protocol and has not been run in Java.

## What Changes

- **Save first.** For a remote TradingClient, intake commits the client-side order as `RECEIVED`, with its routing id, before it sends any Leg A request.
- **Resend until answered.** The same commit stores the Leg A request in a new outbox table. A relay on the client deployment resends it, with capped backoff and no attempt limit, until the hub accepts it, the hub refuses it, or a Leg B outcome closes the wait first.
- **The two ship together.** With save-first alone, a crash before the hub received the request would strand the order, and the duplicate check would then ignore the resubmission. That is worse than today.
- **A late Leg A answer never overwrites Leg B.** It is applied only while the client-side order is still `RECEIVED`.
- **No HTTP call runs inside a database transaction** during intake, for Leg A or for account resolution.
- **One owner of retry.** The outbox replaces the three in-call attempts. The gateway keeps only its circuit breaker and its operational signal.
- **Concurrent duplicates** of one external order reference are answered as duplicates (`200`), instead of failing on the unique index.

### Visible change for Portfolio Management

`POST /api/v1/orders` keeps its shape and still makes one Leg A attempt before it answers, so a reachable hub still gives `ROUTED` or `REJECTED` in the response. Two things differ:

- After a **short network failure**, the response is now `RECEIVED` and the order becomes `ROUTED` a few seconds later. Today the second or third in-call attempt often hides the failure and the response says `ROUTED`.
- With an **unreachable hub**, the response comes after about 10 seconds instead of about 31.

Contract 002 never said what `status` means for a remote TradingClient. This change writes it down. See open question 1.

### Non-goals

- **The hub does not remember a refusal.** If the hub refuses a retry and then processes a delayed earlier request, the client-side order is `REJECTED` while a live hub-side order exists. This exists today, and resending makes it somewhat more likely (see Risks in `design.md`).
- **Amount and value date are not added to Leg B outcomes.** If the hub trader changes them, the client-side order still shows the original terms.
- **Local (same-deployment) pairs are unchanged.** Both records commit in one transaction with no HTTP call, so they do not have these problems.
- **No new order status, and no scan of orders by status.**
- **No frontend change.** The widget and the client order view already handle `RECEIVED`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `order-routing`: remote intake saves before Leg A; who resends, what ends resending, and which answer wins when Leg A and Leg B cross.
- `money-market-order-lifecycle`: intake idempotency holds while Leg A is running and for concurrent submissions; what remote `RECEIVED` covers.
- `client-order-view`: a `RECEIVED` wait is now visible while Leg A is running and while it is being resent.

## Impact

- **Contracts (prose only, no schema change):** `contracts/002-trader-orders-views/` (meaning of the intake response for a remote TradingClient) and `contracts/007-cross-org-routing/` (a request may be resent at any later time; only `200` and `422` are answers), each in `openapi.yaml` and `api-v1.md`.
- **Backend:** `mmx-application` (remote intake, Leg A handshake, resend use case, two out-ports), `mmx-adapter-out-persistence` (locked read, duplicate detection), `mmx-adapter-out-messaging` (outbox adapter and relay), `mmx-adapter-out-integration` (classification of a `400`), `mmx-bootstrap` (wiring, properties, migration). `mmx-domain` gains one exception and no rule.
- **Data:** one additive migration, `V29`, for the new outbox table.
- **Configuration:** new `mmx.leg-a.outbox.*`; `mmx.cross-org.retry.*` becomes `mmx.cross-org.circuit.*` without the two attempt settings; `spring.jpa.open-in-view: false`; `spring.task.scheduling.pool.size: 5`.
- **Docs:** ADR-0002, ADR-0006, `CONTEXT.md`, codebase map, Serena memory.

## Stack and delivery

Spring Boot 4 / Java 25 backend, hexagonal modules, dependencies pointing inward. The HTTP surface stays contract-first: the contract prose moves first, then codegen, then code. Strict TDD, red first at each layer. The Angular SPA is not touched.

## Open questions

The specs and tasks assume the recommended answer to each.

1. **Is `RECEIVED` acceptable after a short network failure, where today's answer is often `ROUTED`?** Recommendation: yes. The order is safe, it is routed within seconds, and the caller waits less. The alternative, keeping quick in-call retries, gives retry two owners and brings back the 31-second call.
2. **What should happen when a resend reaches the hub after the value date has become too close or has passed?** The hub does not check the value date on Leg A, so after a long outage it would create a hub-side order that the desk's default `NEAR_TERM` Received view hides once the date has passed. Recommendation: accept this here, because the client order view already shows such an order as overdue, and add a hub-side refusal in the follow-up that also makes the hub remember refusals. Both change the same hub use case.
3. **Should orders already `RECEIVED` at rollout be resent automatically?** They have no stored request, and some have no routing id. Recommendation: no. Only development data is known to be affected; operators find them with the query in `design.md`.
4. **Should the shared scheduler thread be fixed here or in its own change first?** A slow Leg A resend would otherwise delay every other relay. Recommendation: here, as one property and one test, unless the separate fix lands first.
