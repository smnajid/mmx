| Scenario | Spec ref | Proof | Result |
|---|---|---|---|
| Grant form offers the hub's TradingClients: CGD (CGEG) and PAR (LODH), no SIN, nothing preselected | Grant creation form offers the hub's TradingClients | ![](01-form-options.png) ([options](01-options.txt)) | ✅ |
| Trader lists the hub's TradingClients: 200 `[CGD/CGEG, PAR/LODH]`; PAR ClientRepresentative gets 403 | Trader lists the hub's TradingClients | [HTTP 200 / 403](02-trading-clients.txt) | ✅ |
| Grant for a non-client (SIN) is refused with 400 `VALIDATION_ERROR` and nothing is stored (GET 404) | TradingHub delegates an institution to a TradingClient per currency (modified) | [HTTP 400 / 404](03-sin-rejected.txt) | ✅ |
| Grant for CGD (BL-01 / EUR / 3M) created through the form: 201, appears in the list | same requirement | ![](04-grant-created.png) ([transcript](04-create-cgd-grant.txt)) | ✅ |

Side effect: the live LODH database now holds an active BL-01 / CGD / EUR grant.
