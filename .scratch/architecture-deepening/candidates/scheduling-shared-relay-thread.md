Status: resolved (in `save-client-order-before-leg-a`)
Kind: risk
Found: 2026-12-17 in cross-org-routing-hardening (P6 proof, broker paused ~7.5 min)

# One scheduler thread shared by all outbox relays

## Modules / files

- `backend/mmx-bootstrap/src/main/java/com/mmx/order/MmxApplication.java` (`@EnableScheduling`)
- `backend/mmx-adapter-out-messaging/.../BackOfficeOutboxRelay.java`
- `backend/mmx-adapter-out-messaging/.../OnCallRateHandoffRelay.java`
- `backend/mmx-adapter-out-messaging/.../InstitutionExportRelay.java`
- `backend/mmx-adapter-out-messaging/.../RoutingOutcomeRelay.java`

## Problem

All four relays poll via `@Scheduled`, and no configuration sets `spring.task.scheduling.pool.size`,
so they run on Spring's default single scheduler thread. While the broker is down, a relay blocked
on a Kafka send (default `delivery.timeout.ms` 120 s) holds that thread, so the other three relays
stall behind it. Routing outcomes (leg B) are delayed by back-office, on-call and institution-export
sends, and vice versa. Nothing is lost (outbox rows stay pending), but propagation latency during
and after an outage grows with every blocked send.

## Decision

Fix next, as its own small change (TDD directly, per AGENTS.md "Planning by size"):
1. Red: a test where one relay's send blocks and another relay must still poll within its interval.
2. Green: the smallest fix, e.g. a scheduler pool sized to the relays, or a dedicated executor per relay.
3. Consider whether the fix is Trader-visible or material; if not, no OpenSpec change.

Start after `fix/leg-a-resend-routing-id` is done, to avoid branch collisions in `backend/`.

## Comments

### 2026-12-31

Fixed in `save-client-order-before-leg-a` (`spring.task.scheduling.pool.size: 5`, one thread per relay, pinned by
`SchedulerPoolIntegrationTest`). Close this when that change is merged.
