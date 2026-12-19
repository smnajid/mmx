Status: needs-triage
Kind: tidiness
Found: 2026-12-19 in grant-client-picker (P3b deletion pass)

# The persisted LegalEntity role string is known in more than one place

## Modules / files

- `backend/mmx-adapter-out-persistence/.../JpaLegalEntityRepository.java` (`findTradingClientsOfHub` passes the literal `"TRADING_CLIENT"`)
- `backend/mmx-adapter-out-persistence/.../TenancyPersistenceMapper.java` (maps the persisted role to the domain)

## Problem

The query filters on the string literal `"TRADING_CLIENT"`, a second place that knows how the role
is persisted besides the mapper. A rename of the persisted value would silently empty the
trading-clients list (and so block every grant create). One constant or mapper-owned value would
remove the drift.

## Comments
