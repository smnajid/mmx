| Scenario | Proof | Result |
|---|---|---|
| Only active managed currencies are offered, in code order (CHF deactivated for the run: options are EUR, USD) | ![](01-currency-settings.png) ![](02b-options.png) (list drawn inline for the picture) | ✅ |
| No currency is preselected: Add rate stays disabled with a rate and a value date filled in | ![](02-no-preselection.png) | ✅ |
| Chosen currency is sent: a pending USD segment appears and the selection stays | ![](03-rate-added.png) [request and response](03-add-request.txt) | ✅ |
| Curve point in a deactivated currency shows "CHF — not active" and Add rate is disabled | ![](04-not-active.png) | ✅ |
| Picking an offered currency makes Add rate available again (not submitted) | ![](05-recovered.png) | ✅ |
| ClientRepresentative sees no Add rate form and the browser sends no currency request | ![](06-client-representative.png) [request list](06-client-representative-requests.txt) | ✅ |
