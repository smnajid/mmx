Status: needs-triage
Kind: risk
Found: 2026-12-31 in save-client-order-before-leg-a (spec stage, re-checked in P8)

# Leg B applies an outcome to the client-side order without a lock

## Modules / files

- `backend/mmx-application/.../ApplyRemoteOrderOutcomeService.java`
- `backend/mmx-adapter-out-persistence/.../OrderEntity.java` (no `@Version`)

## Problem

The leg B service loads the order and saves it in separate transactions, and orders have no optimistic locking. A
write committed in between is overwritten. Leg A now takes a row lock (`findByIdForUpdate`), so it never overwrites
leg B, but leg B can still overwrite leg A. That is harmless when both agree. It matters only when leg A was refused
while a leg B outcome for the same order arrives (see `hub-forgets-refusals.md`). Loading with the same locked read
inside one `UnitOfWork` would close it.

## Comments

### 2027-01-02

Leg B fixed in `hub-remembers-refusals`: locked read, check and save in one unit of work. What remains: `OrderEntity`
still has no `@Version`, so trader desk writes (assign, update, execute, cancel, reject) can overwrite each other.
