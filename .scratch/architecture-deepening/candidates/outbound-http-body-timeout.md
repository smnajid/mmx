Status: needs-triage
Kind: risk
Found: 2026-12-31 in save-client-order-before-leg-a (P6 review)

# Outbound HTTP calls have no limit once the response headers arrive

## Modules / files

- `backend/mmx-adapter-out-integration/`: `ExternalIdentityGatewayAdapter`, `PositionApiOpenPositionAdapter`, `RemoteReferenceDataHttp`

## Problem

These adapters use `HttpRequest.timeout` with a blocking `send`. On JDK 25 that timeout stops at the response
headers (checked with a standalone test), so a service that starts a reply and then stalls blocks the calling
thread for good. The account lookup runs on the intake request thread. `save-client-order-before-leg-a` fixed the
same weakness in `RemoteRoutingGatewayRestAdapter` with `sendAsync` and a deadline over the whole exchange; that
helper could be shared.
