#!/usr/bin/env bash
# Deallocate this Azure dev VM after sustained inactivity, so it stops billing.
#
# Why this exists: the only automatic stop today is Automation Account
# `azure-vm1-autostop` (every 2h, anchored on a startTime that dev-vm-start
# pushes to now+2h). So an abandoned session keeps the VM allocated — and
# billed — until that fire, up to two hours of waste. This reclaims it in ~15
# minutes instead.
#
# How it stops the VM: it asks GitHub Actions to do it (.github/workflows/vm.yml),
# which holds the Azure credentials via OIDC. The VM itself has NO managed
# identity and NO Azure rights, and this script deliberately keeps it that way:
# `gh` on this box is enough, and the blast radius stays at "can trigger a
# workflow" rather than "can act on Azure".
#
# Runs as the user that owns the gh login (azureuser), not root.
set -euo pipefail

IDLE_TICKS_BEFORE_STOP="${MMX_IDLE_TICKS:-3}"     # ticks of sustained idle; timer is 5 min → 15 min
STATE_DIR="${MMX_STATE_DIR:-/var/lib/mmx-vm}"
LEASE_FILE="${MMX_LEASE_FILE:-$STATE_DIR/lease}"
STATE_FILE="${MMX_GUARD_STATE:-$STATE_DIR/guard.ticks}"
REPO="${MMX_REPO:-smnajid/mmx}"

log() { echo "[vm-idle-guard] $*"; }

mkdir -p "$STATE_DIR"

# --- A live lease always wins -------------------------------------------------
if [[ -f "$LEASE_FILE" ]] && (( $(date +%s) < $(cat "$LEASE_FILE" 2>/dev/null || echo 0) )); then
  log "lease active → keep running"
  echo 0 > "$STATE_FILE"
  exit 0
fi

# --- Activity probes ----------------------------------------------------------
busy_reason=""

if who 2>/dev/null | grep -q .; then busy_reason="interactive login"; fi

if [[ -z "$busy_reason" ]] && pgrep -af 'claude|[m]vn |maven|mmx-start|mmx-cross-org-start' >/dev/null 2>&1; then
  busy_reason="build or agent process"
fi

if [[ -z "$busy_reason" ]]; then
  for port in 8080 8082 4200 4201; do
    if curl -sf -o /dev/null --max-time 2 "http://localhost:$port" 2>/dev/null; then
      busy_reason="dev stack on :$port"; break
    fi
  done
fi

# --- Decide -------------------------------------------------------------------
if [[ -n "$busy_reason" ]]; then
  log "busy ($busy_reason) → reset idle counter"
  echo 0 > "$STATE_FILE"
  exit 0
fi

ticks=$(( $(cat "$STATE_FILE" 2>/dev/null || echo 0) + 1 ))
echo "$ticks" > "$STATE_FILE"
log "idle tick $ticks/$IDLE_TICKS_BEFORE_STOP"

(( ticks >= IDLE_TICKS_BEFORE_STOP )) || exit 0

# --- Hand the deallocate to GitHub Actions -------------------------------------
if ! command -v gh >/dev/null 2>&1; then
  log "ERROR: gh not installed; cannot request a deallocate"
  exit 1
fi
if ! gh auth status >/dev/null 2>&1; then
  log "ERROR: gh not authenticated as $(id -un); cannot request a deallocate"
  exit 1
fi

log "sustained idle → asking $REPO to deallocate"
gh workflow run vm.yml -R "$REPO" \
   -f action=deallocate \
   -f reason="idle guard: ${IDLE_TICKS_BEFORE_STOP} ticks with no login, build or stack"

echo 0 > "$STATE_FILE"
log "deallocate requested; the workflow does the rest"
