#!/usr/bin/env bash
# scripts/enable-topic-auto-create.sh — Run once Redpanda is healthy (dev only).
#
# docker-compose.yml starts a fresh Redpanda volume with topic auto-create OFF, so the Schema Registry
# creates _schemas itself with cleanup.policy=compact. This script switches auto-create back ON (MMX
# relies on it, e.g. one mmx.institution.{legalEntityCode} topic per LegalEntity) and checks that
# _schemas is compacted. rpk exits 0 even when Redpanda refuses a change, so the results are re-read.
set -euo pipefail

CONTAINER="${REDPANDA_CONTAINER:-mmx-redpanda}"

docker exec "$CONTAINER" rpk cluster config set auto_create_topics_enabled true > /dev/null
if [ "$(docker exec "$CONTAINER" rpk cluster config get auto_create_topics_enabled)" != "true" ]; then
  echo "[redpanda] ERROR: could not switch topic auto-create on." >&2
  exit 1
fi

policy="$(docker exec "$CONTAINER" rpk topic describe _schemas -c 2>/dev/null | awk '/^cleanup.policy/{print $2}')"
if [ "$policy" != "compact" ]; then
  echo "[redpanda] WARNING: _schemas has cleanup.policy=${policy:-unknown}, not compact (volume created before" >&2
  echo "[redpanda] the auto-create fix). The Schema Registry breaks once its records age out (7 days);" >&2
  echo "[redpanda] run ./scripts/reset-redpanda.sh to recreate the volume with a compacted _schemas." >&2
fi
