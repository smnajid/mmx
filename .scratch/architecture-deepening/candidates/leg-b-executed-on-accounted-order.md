Status: needs-triage
Kind: correctness
Found: 2027-01-02 in hub-remembers-refusals (spec stage; from reading the code, not reproduced)

# A redelivered EXECUTED is dead-lettered once the client-side order is ACCOUNTED

## Modules / files

- `backend/mmx-application/.../ApplyRemoteOrderOutcomeService.java` (`applyExecuted`)

## Problem

`applyExecuted` treats the outcome as already applied only when the status is `EXECUTED`. Kafka delivers at least
once, so the same event can arrive again after accounting moved the order to `ACCOUNTED`. It is then reported as a broken
pair and dead-lettered, although both sides agree. No data is changed; the cost is a false alarm.
