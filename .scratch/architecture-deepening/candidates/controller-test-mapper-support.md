Status: needs-triage
Kind: tidiness
Found: 2026-12-22 in show-awaiting-hub-age (P3 batch 2 and P3b backend pass)

# Five controller tests each hand-build OrderRestMapper

## Modules / files

- `backend/mmx-adapter-in-rest/src/test/java/com/mmx/order/adapter/in/rest/OrderAssignmentControllerTest.java`
- `.../OrderExecutionControllerTest.java`, `.../OrderLifecycleControllerTest.java`
- `.../OrderManagementControllerTest.java`, `.../OrderUpdateControllerTest.java`
- `.../OrderControllerTestSupport.java` (the natural home)

## Problem

Five controller tests construct `OrderRestMapper` themselves. When `show-awaiting-hub-age` gave the mapper a
constructor dependency, all five stopped compiling and each needed the same stub added by hand — which is also
why task 4.1's first "red" would have been a module-wide compile error rather than an assertion failure, had
the implementer not worked around it deliberately.

`OrderControllerTestSupport` already exists and could supply a ready mapper, so the next dependency the mapper
acquires costs one edit instead of six.

## Decision

Move the mapper construction into `OrderControllerTestSupport`. Cheap, and it removes a predictable source of
friction from every future change to the mapper's collaborators.
