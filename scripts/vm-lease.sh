#!/usr/bin/env bash
# Hold the dev VM open for a while. The idle guard never deallocates under a live lease.
#
#   scripts/vm-lease.sh take 45     # keep alive 45 more minutes
#   scripts/vm-lease.sh release     # drop it (guard may deallocate at its next tick)
#   scripts/vm-lease.sh show
#
# Agents: take a lease before a proof run or a stack launch, release it after.
set -euo pipefail

STATE_DIR="${MMX_STATE_DIR:-/var/lib/mmx-vm}"
LEASE_FILE="${MMX_LEASE_FILE:-$STATE_DIR/lease}"

usage() { echo "usage: $0 {take <minutes>|release|show}" >&2; exit 2; }

case "${1:-}" in
  take)
    mins="${2:-30}"
    [[ "$mins" =~ ^[0-9]+$ ]] || usage
    # A lease only holds off the in-guest idle guard. It cannot veto the
    # Azure-side scheduled deallocate, so refuse to promise time we do not have.
    if [[ "${3:-}" != "--force" ]]; then
      if ! "$(dirname "${BASH_SOURCE[0]}")/vm-window.py" --need "$mins" >/dev/null; then
        echo "refusing the lease: split the work, wait for the next window, or pass --force" >&2
        exit 1
      fi
    fi
    deadline=$(( $(date +%s) + mins * 60 ))
    echo "$deadline" > "$LEASE_FILE"
    echo "lease until $(date -d "@$deadline" '+%F %T %Z') (${mins}m)"
    ;;
  release)
    rm -f "$LEASE_FILE"
    echo "lease released"
    ;;
  show)
    if [[ -f "$LEASE_FILE" ]]; then
      deadline=$(cat "$LEASE_FILE")
      now=$(date +%s)
      if (( now < deadline )); then
        echo "active, $(( (deadline - now + 59) / 60 ))m left"
      else
        echo "expired"
      fi
    else
      echo "none"
    fi
    ;;
  *) usage ;;
esac
