Status: needs-triage
Kind: tidiness
Found: 2026-12-22 in show-awaiting-hub-age (P3b backend deletion pass)

# RoutedClientFixture has no hub-side lookup or assign-and-execute step

## Modules / files

- `backend/mmx-bootstrap/src/test/java/com/mmx/order/rest/` (`RoutedClientFixture` and its users)
- `.../RestClientOrdersIntegrationTest.java`, `.../OrderRoutingIntakeIntegrationTest.java`

## Problem

`RoutedClientFixture` can produce a routed client-side order, but offers no way to find the matching hub-side
order or to drive it through assign-and-execute. Both integration classes that need to reach an `EXECUTED`
client-side order therefore write that sequence themselves.

`show-awaiting-hub-age` needed exactly that (its scenario "the wait ends with the outcome" asserts both fields
disappear once the order is `EXECUTED`), so it paid the cost again.

## Decision

Add a hub-side lookup by routing id and an assign-and-execute helper to the fixture. Any change that asserts
on a propagated client-side outcome will want them.
