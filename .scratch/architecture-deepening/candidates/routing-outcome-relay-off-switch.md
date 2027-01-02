Status: needs-triage
Kind: tidiness
Found: 2027-01-02 in hub-remembers-refusals (P3 batch 2)

# The leg-B relay has no off switch

## Modules / files

- `backend/mmx-adapter-out-messaging/.../RoutingOutcomeRelay.java`

## Problem

The other outbox relays have a `relay-enabled` property; this one does not. Hub-role integration tests have to stretch
`mmx.routing-outcome.outbox.poll-interval-ms` instead, and the first poll can still race Flyway's clean and migrate
(`relation "routing_outcome_outbox" does not exist` in the log, no test failure seen).
