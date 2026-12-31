Run on the local cross-org stack (client CGD on :8082, hub LOC on :8080), rebuilt from the latest commit, demo data, times in UTC. Hub and client orders are joined by routing id.

| Scenario | Proof | Result |
|---|---|---|
| Normal order: `201 ROUTED`, one hub order, executed by the hub trader, `EXECUTED` on both sides, outbox row `CLOSED` after 1 attempt | [transcript](01-normal-order.txt) | ✅ |
| Hub stopped, 6 orders: all answered `RECEIVED`; 5 unanswered in a row open the circuit and log the signal; while it is open, attempt counts of due requests do not move and nothing is sent; all 6 `ROUTED` by themselves 27.5 s after the hub was healthy, one hub order each | [timeline and client log](02-hub-down.txt) | ✅ |
| Same reference submitted again while the first call was held: `200`, same `orderId`, `RECEIVED`; first call then `201 ROUTED`; one client order, one hub order | [transcript](03-duplicate-during-slow-call.txt) | ✅ |
| Client killed (`kill -9`) mid-call, before the request reached the hub: order already stored `RECEIVED`, hub has none; after restart the resend creates the one hub order and the order is `ROUTED` | [timeline](04-client-killed.txt) | ✅ |

In the last scenario the hub was stopped and a silent local listener held the client's request, so the hub never saw the first attempt. API, database and log evidence only; no UI screenshots were taken.
