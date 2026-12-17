| Scenario | Proof | Result |
|---|---|---|
| Routing failure at intake is classified: `rejectionOrigin: "ROUTING_FAILURE"` on order detail and summary, and `null` on non-rejected orders (money-market-order-lifecycle: "Rejection origin is classified, persisted and readable") | [HTTP transcript + DB row](01-routing-failure.txt) | ✅ |
| Hub routing-outcome relay never gives up: broker paused, the leg-B row stays `PENDING` with `publish_attempts` 0→3 (never `FAILED`), then is published after restore and the client order goes `ROUTED`→`EXECUTED` (back-office-outbound-messaging: "Routing-outcome relay retries until published, in creation order") | [DB rows, WARN log lines, client state](02-relay-broker-paused.txt) | ✅ |
| Malformed leg-B record is dead-lettered with original key/value and `mmx-dlq-*` headers (`MALFORMED_PAYLOAD`, attempts=1), one ERROR line without payload, and the next valid outcome is still applied (order-routing: dead-letter/quarantine requirement) | [DLQ record, log line, follow-up order](03-dead-letter.txt) | ✅ |
| `scripts/provision-topics.sh` creates `mmx.routed-order-outcome.LODH.dlq.CGEG` (1 partition, retention -1, cleanup delete, CGEG write+describe ACL, no LODH ACL) (task 8.3) | [script output + describe](04-provision-topics.txt) | ✅ |

**Injected and restored.** Fault: `docker pause mmx-redpanda` for about 7.5 minutes during scenario 2 (the script unpauses in an `EXIT` trap; the broker was healthy and both APIs reported `UP` afterwards). Scenario 3 published one deliberately malformed (non-JSON) record, plus 26 more malformed test records to flush the buffered stack log, so the DLQ topic holds 27 test records. A first, shorter pause (about 200 s) showed `publish_attempts=0`: the single scheduler thread was still blocked in the back-office relay's 120 s send timeouts. It is kept as `run2-first-attempt-short-pause.txt`.

**Other things seen**
- `LODH` logged `IllegalTransactionStateException: No existing transaction found for transaction marked with propagation 'mandatory'`, raised from `RoutingOutcomeOutboxAdapter.scheduleAccepted` called by `AcceptRoutedHubOrderService.accept:102`. It appeared three times, at the leg-A accepts for 18:25:50, 18:26:34 and 18:40:23. Client intake still returned `ROUTED`, the hub order and its outbox row existed, and the outcome reached the client, so the effect is unclear. It needs a look.
- With the broker down, the single scheduler thread is shared with the back-office relay, so the routing-outcome relay's first recorded failure came about 5 minutes after the pause.
- `provision-topics.sh` names the client principal `User:CGED`, not `CGEG`. The dev broker accepted the ACLs, so they exist now.

| Hub leg-A accept commits the hub order and its leg-B `ACCEPTED` outbox row together; no HTTP 500 (escaped defect fixed in this change) | [smoke run + hub outbox rows](05-hub-accept-after-fix.txt) | ✅ |
