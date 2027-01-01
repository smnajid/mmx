# Proposal: hub-remembers-refusals

## Why

In cross-org routing, the client deployment resends an unanswered Leg A request without limit, and the two sides must end with matching statuses. Three gaps can still break that. (Below, "the hub" is the TradingHub's deployment and "the client deployment" is the TradingClient's.)

1. **The hub forgets a refusal.** A refused request leaves no record. If an earlier request for the same routed order is still in flight and the grant is corrected in between, the hub accepts it. The client-side order is then `REJECTED` while a live hub-side order exists.
2. **The hub accepts a request whose value date has passed.** After a long outage, a resend can create a hub-side order that can no longer settle on its date, and that the desk's default Received view hides.
3. **Leg B can overwrite a Leg A answer.** The client deployment loads the order and saves it in two separate transactions, without a lock. A refusal committed in between is lost, and the order goes back from `REJECTED` to `ROUTED`.

## What Changes

- **One durable decision per routed order.** The hub records its first decision, accept or refusal, for each `(originatingLegalEntityCode, routingId)`. The database enforces that there is only one. Every other request for the same routed order gets that decision, whether it comes later or at the same moment. A repeated refusal carries the original reason.
- **A passed value date is refused.** The hub refuses a request whose value date is before its current date, for every operation. A repeat of an order that the hub already accepted is still accepted after its value date.
- **Leg B applies an outcome under a row lock.** Load, check and save run in one transaction, as Leg A already does.
- **A refused order stays refused.** Leg B never brings a client-side order back to life after Leg A refused it. An `ACCEPTED` for such an order changes nothing and now logs a warning, because it is the first sign that the two sides disagree. `EXECUTED` and `CANCELLED` are still dead-lettered for a person to look at.

### What Portfolio Management sees

- **A refusal is final.** An order refused by the hub stays `REJECTED`, even if the grant or the institution is corrected afterwards. Today, a resend that arrives after the correction could still be accepted, but only if the first refusal was lost on the way.
- **To try again after a refusal, submit a new order under a new `externalOrderReference`.** Submitting the same reference again returns `200` with the `REJECTED` order and sends nothing to the hub. This is already how intake works; contract 002 will now say so.
- **An order that waited past its value date** ends as `REJECTED` with `rejectionOrigin = ROUTING_FAILURE` and a reason that names the date, once the hub can be reached again.

### Non-goals

- **The client deployment does not reject an order on its own because its value date has passed.** It keeps resending until the hub answers. Silence is still never terminal.
- **No repair of pairs that already disagree.** The hub knows nothing about refusals it gave before this change.
- **No optimistic locking on orders.** Desk writes keep their current behaviour.
- **Local (same-deployment) pairs are unchanged.** They commit both records in one transaction.
- **The account lookup outage and the outbound HTTP body timeout** are a separate change. See "Interactions" in `design.md`.
- **No frontend change.**

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `order-routing`: the hub keeps one decision per routed order; it refuses a passed value date; a repeated refusal gets the original reason; Leg B applies under a row lock and never revives an order that Leg A refused.

## Impact

- **Contracts (prose only, no schema change):** `contracts/007-cross-org-routing/` (`openapi.yaml`, `api-v1.md`, one sentence in `asyncapi-v1.md`) and `contracts/002-trader-orders-views/` (`openapi.yaml`, `api-v1.md`: what to do after `REJECTED`).
- **Backend:** `mmx-application` (hub accept service, Leg B service, one new out-port, one new method on `OrderRepository` and on `OperationalSignalPort`), `mmx-adapter-out-persistence` (decision table, locked read), `mmx-adapter-out-integration` (the warning), `mmx-bootstrap` (wiring, migration). `mmx-domain` and `mmx-adapter-in-rest` do not change.
- **Data:** one additive migration, `V30`, for the new table `routed_order_decision`.
- **Configuration:** none.
- **Docs:** ADR-0006, ADR-0007, `CONTEXT.md`, codebase map, engineering-practices playbook, Serena memory.

## Stack and delivery

Spring Boot 4 / Java 25 backend, hexagonal modules, dependencies pointing inward. The Angular SPA is not touched. The HTTP surface stays contract-first: the contract prose moves first, then codegen, then code. Strict TDD, red first at each layer.

## Decided by the user

1. A refusal is final; Portfolio Management submits a new order.
2. The hub refuses a request whose value date has passed, and a repeat of an accepted order is still accepted afterwards.
3. One durable decision per routed order, enforced by the database. The first commit wins, and every other request gets that answer.
4. Leg B never brings back an order that Leg A refused. `EXECUTED` and `CANCELLED` are dead-lettered as today, and `ACCEPTED` logs a warning.

## Open questions

The specs and tasks assume the recommended answer to each.

1. **Which clock decides that a value date has passed?** Recommendation: the UTC date that intake already uses for its "at least two calendar days ahead" rule, and "passed" means strictly before it, so a value date of today is still accepted. The desk's near-term view uses Europe/Paris instead. The two differ only between midnight and 01:00 or 02:00 in Paris; in that window the hub still accepts an order dated the day before in Paris. Using Paris time here would give the order rules two different "todays".
2. **Should the new warning stay silent when the hub trader rejected the order?** Recommendation: yes. Kafka can deliver the same `ACCEPTED` twice, including after the trader's `REJECTED` was applied. Both sides then agree, so a warning would be a false alarm. The warning therefore covers every `REJECTED` order except one with `rejectionOrigin = TRADER`.
