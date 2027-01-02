Status: resolved (in `hub-remembers-refusals`)
Kind: risk
Found: 2026-12-31 in save-client-order-before-leg-a (design, routing model)

# The hub does not remember that it refused a routed order

## Modules / files

- `backend/mmx-application/.../AcceptRoutedHubOrderService.java`

## Problem

A leg A refusal leaves no record at the hub. If an older request for the same routing id is still in flight, and
the grant or institution changes in between, the hub can accept it after refusing a later one: the client-side
order is `REJECTED` while a hub-side order is live. Resending until answered makes this somewhat more likely.
Remembering refused routing ids closes it. The same change could refuse a request whose value date has passed,
which the hub accepts today after a long outage.

## Comments

### 2027-01-02

Fixed in `hub-remembers-refusals`: one durable decision per routed order (`routed_order_decision`, V30), and a passed
value date is refused. Close this when that change is merged.
