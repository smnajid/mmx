---
name: run-mmx
description: Launch, health-check, smoke-test and stop the local MMX stack, either single LODH hub (mmx-start.sh) or cross-org LODH hub + CGEG client (mmx-cross-org-start.sh). Use when asked to run, start, restart or screenshot the app, or to confirm a change works in the real app.
---

## Prerequisites
Docker running; JDK 25; Node via nvm from repo-root `.nvmrc` (the scripts activate it).

## Topologies
| Stack | Command | URLs |
|---|---|---|
| Single (hub) | `./mmx-start.sh` | API :8080, UI :4200 |
| Cross-org | `./mmx-cross-org-start.sh --frontend` | LODH API :8080 / UI :4200 · CGEG API :8082 / UI :4201 · identity stub :8090 |

Pick cross-org whenever the change touches routing, client role, or CGEG/TradingClient behaviour.

## Is it already up?
    curl -sf localhost:8080/actuator/health && curl -sf localhost:8082/actuator/health
    curl -sf -o /dev/null localhost:4200 && curl -sf -o /dev/null localhost:4201
A running stack started **before** the change's last commit is stale for backend changes (the Angular
dev server hot-reloads; Spring Boot does not). Restarting always needs explicit user approval.

## Launch (background, logged)
Run with Bash `run_in_background`, logging to `.scratch/run/<stack>.log`; wait on the health URLs.
- The start scripts run `mvn clean install -DskipTests` (unless `--skip-build`). **Never launch while
  another Maven run in `backend/` is live**, because it wipes `target/`. Use `--skip-build` only if
  nothing changed since the last install.
- Docker services stay up after stop; that is expected.
- **Launch fails with `container mmx-redpanda is unhealthy`** and `docker logs mmx-redpanda` shows
  `_schemas ... offset_out_of_range`: run `./scripts/reset-redpanda.sh` (dev only; wipes Kafka topics,
  messages and schemas, keeps Postgres), then launch again. Don't try `rpk topic delete` or
  `alter-config` on `_schemas`: Redpanda protects it, and `rpk` still exits 0 when it refuses. Cause: if
  auto-create is on when a volume first starts, `_schemas` gets the default `delete` policy (7-day
  retention) instead of `compact`. `docker-compose.yml` now starts fresh volumes with auto-create off, and
  `scripts/enable-topic-auto-create.sh` (run by the start and reset scripts) switches it back on and warns
  when `_schemas` isn't compacted. Only volumes created before that fix still need this reset.

## Scope and identity
Identity is the `X-User-Id` header (default `demo-trader`). The active (LegalEntity, role) is session
state, so always pin it with `POST /api/v1/session/scope` for API calls, and use the UI's scope selector
in the browser. Never rely on default scope resolution.

## Smoke test
Cross-org end-to-end: `./scripts/cross-org-smoke.sh` (idempotent; env LODH_URL, CGEG_URL, USER_ID).

## Stop
Ctrl-C / kill the PID of the start script you launched (its trap stops the children). Do not kill
processes you did not start.
