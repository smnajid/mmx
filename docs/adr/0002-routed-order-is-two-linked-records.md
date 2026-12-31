# A routed order is two linked records, not one shared record

**Status:** accepted

When a TradingClient places an order that routes to its TradingHub for execution, MMX creates **two linked order records** — a **client-side order** (in the client's LegalEntity scope, keyed by the client PM's portfolioNumber and ExternalOrderReference) and a **hub-side order** (in the hub's LegalEntity scope, keyed by the client's global account at the hub and a hub-side reference) — correlated by a deterministic **routing id**. We rejected a single shared record handed off between entities, because each LegalEntity has a different accounting reality and identity, and the per-LegalEntity scope rule (a session sees only its own entity's data) forbids one record carrying both entities' fields. The two-record model mirrors front-to-back trade mirroring and keeps each record cleanly within its entity scope.

## Cross-org relaxation (ADR 0006 / 0007)

In **same-Organisation** routing (local), the two records are created atomically in the intake transaction — pair-integrity is **prevented** by throwing + rolling back if either write fails. The client-side order never exists without its hub-side counterpart.

In **cross-Organisation** routing (Leg A / Leg B), the two records live in **separate databases** across deployments. Atomic cross-database transactions are not possible. Pair-integrity is therefore **relaxed** from "prevent" to "detect + alert":

- The client-side order is committed, with its routing id and its Leg A request, **before** Leg A is sent. It may therefore exist in `Received` without a hub-side order (Leg A in flight or hub unreachable); the request is resent until answered (ADR 0006). This is expected — **silence is never terminal**.
- The hub-side order is created in the hub's `AcceptRoutedHubOrderUseCase` transaction, which also commits a Leg B `ACCEPTED` outbox row. If the HTTP response is lost (network failure after commit), the hub-side order exists but the client does not yet know — the Leg B `ACCEPTED` event reconciles this, and so does the next resend.
- A **routing-outcome relay** (`RoutingOutcomeRelay`) drains the outbox and publishes Leg B events. The pair is eventually consistent, not atomically guaranteed.
  - **Hub relay:** it retries until published, in creation order (head-of-line), with capped backoff; it never marks a row `FAILED`. Rows left `FAILED` by the old relay are re-queued manually (runbook: after operations have reviewed them, since outcomes may be old, run on `routing_outcome_outbox` (V25): set `status = 'PENDING'`, `publish_attempts = 0`, `last_attempt_at = NULL` where `status = 'FAILED'`).
  - **Consumer:** the client's Leg B listener has its own error handler. A broken pair (missing client-side order, foreign LegalEntity, impossible terminal) gets bounded retry (`mmx.cross-org.consumer-max-attempts`, default 3), then is dead-lettered to the consumer-owned topic `mmx.routed-order-outcome.{hubOrgCode}.dlq.{consumerOrgCode}` with one ERROR log line (never the payload or reason text). A malformed record (including a null value or tombstone) is dead-lettered at once. A transient failure is retried with capped backoff and never skipped or dead-lettered. There is no automatic replay of the dead-letter topic.
  - **Detection:** a stuck outbox row now surfaces as the relay's WARN log per failed publish; a dead-lettered outcome surfaces as the consumer's ERROR line. Alerting on both is platform-owned.
  - **Closed gap:** a Leg A timeout once left the client-side order `Received` without a persisted routing id, so a later Leg B outcome for it was dead-lettered as a broken pair. The routing id is now committed before Leg A is sent. Outcomes already dead-lettered are not replayed, and orders left `Received` from before have no stored request, so they are not resent.
  - **Known gap (fixed in this change):** the hub's Leg A accept ran without a transaction, so the outbox write failed with HTTP 500 after the hub-side order was committed and the client retry hid it; it is now wrapped in a transaction (retries resolve by a read-first lookup).
- The hub dedupes on `(originatingLegalEntityCode, routingId)` so a Leg A retry after a network blip resolves to the same hub-side order — no duplicate.

This relaxation does not change the two-record model — it changes only the consistency guarantee from atomic to eventual. The routing id remains the sole correlation key across deployments.

## Considered options

- **One record handed off between entities** — rejected: violates per-LegalEntity scope, forces one record to carry foreign portfolio/counterparty data, and breaks idempotency (the client PM's ExternalOrderReference cannot serve as the hub's intake key).
- **Two linked records (chosen).**

## Consequences

- Status must be synchronised: in local routing, hub trader execution synchronously sets the client-side order `Executed` in the same transaction; in cross-org routing, terminal outcomes propagate asynchronously via Leg B Kafka events (ADR 0006). Terminal outcomes propagate; hub-internal `Assigned` does not.
- Two idempotency keys: the client PM's `ExternalOrderReference` (client-side) and the deterministic routing id (hub-side). In cross-org routing, the hub additionally keys on `(originatingLegalEntityCode, routingId)` to reject cross-deployment replays.
- `Accounted` is reached independently on each side via separate accounted callbacks.
- In cross-org routing, pair-integrity is eventual (detect + alert), not atomic (prevent). The outbox relay is the consistency mechanism; a stuck outbox row (relay WARN) or a dead-lettered outcome (consumer ERROR) is the alert signal.

