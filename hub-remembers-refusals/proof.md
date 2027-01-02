Run on a local cross-org stack (LODH hub, CGEG client), 2027-01-02. Rows 1, 2 and 5 were captured on `c3c73a7`; rows 3, 4 and 6 on `de8c60f`.

| Scenario | Proof | Result | Commit |
|---|---|---|---|
| A refusal stands after the grant is corrected: same routing id gets `422` with the same reason; one `REFUSED` row, no hub order, no outbox row. A new routing id gets `200` | [transcript and rows](01-refusal-final.txt) | ✅ | `c3c73a7` |
| Value date of yesterday (2027-01-01) gets `422` naming the date; today (2027-01-02) gets `200` | [transcript and rows](02-value-date.txt) | ✅ | `c3c73a7` |
| An accepted request sent again twice, 2.5 s apart, gets `200`; both repeats carry the same `acceptedAt`, equal to the hub order's `created_at`. One hub order, one `ACCEPTED` outbox row, one decision | [instants and rows](03-repeat-accept.txt) | ✅ | `de8c60f` |
| 8 simultaneous calls with one routing id all get `200`: one hub order, one `ACCEPTED` outbox row (2 rounds) | [timings and rows](04-concurrent.txt) | ✅ | `de8c60f` |
| Order refused by the hub, submitted again through CGEG: same order id, `REJECTED`, nothing new at the hub. A new reference gets `ROUTED` | [both sides](05-refused-resubmit.txt) | ✅ | `c3c73a7` |
| Normal flow from intake to `EXECUTED` on both sides | [smoke run and rows](06-smoke.txt) | ✅ | `de8c60f` |

Limits:
- A repeat that arrives while the first request is still committing gets the decision's `decided_at` as `acceptedAt`, not the order's `created_at` (here 16 ms and 24 ms apart). Seen in 13 of the 14 non-winning calls of the [simultaneous rounds](04-concurrent.txt).
- A simultaneous refusal and accept for one routing id was not run live, and no lost Leg A response was provoked (no fault injection).
- Rows 1 to 4 call Leg A directly, so the accepted orders have no client order and CGEG dead-letters their `ACCEPTED` events (`PAIR_INTEGRITY`), which is expected for that setup: 8 in the `c3c73a7` run (scenarios 1 to 4), 3 in the `de8c60f` run (scenarios 3 and 4).
- The smoke script was run with `INSTITUTION_CODE=BP-01`, because `BBVA-01` has no EUR/3M term rate.
