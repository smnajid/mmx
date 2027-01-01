Status: needs-triage
Kind: tidiness
Found: 2027-01-01 in oncall-currency-picker (spec stage, out of scope)

# The delegated grants spec contradicts itself on hub enablement

## Modules / files

- `openspec/specs/delegated-institution-grants/spec.md`

## Problem

"TradingHub delegates an institution to a TradingClient per currency" says a grant is independent of the hub's
own intake enablement: the hub may enable a tenor or notice period for a client while it is off for its own
desk. "Grant enabled tenor and notice period subsets are bounded by the hub managed currency" says a grant
SHALL NOT enable one the hub has not enabled. The code enforces the bound. Decide which one holds and fix the
other.
