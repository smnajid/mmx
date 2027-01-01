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

# --- What counts as work ------------------------------------------------------
# A build, a test run or an ACTIVE Claude CLI session means work in flight.
#
# A session is active while its transcript is being written, or while it runs a
# command (a long one writes nothing until it ends). A session left open in tmux
# or behind a closed laptop is neither, and must not hold the VM up. If there is
# no transcript to read, assume active: keeping the VM is the safe mistake.
#
# The Claude remote agent does NOT: `~/.claude/remote/srv/<hash>/server --serve`
# and `--bridge` are started at boot and never exit, so a bare `claude` match
# reports "busy" on an idle, login-free machine, pins the idle counter at zero,
# and this guard never deallocates anything — the one layer that was meant to
# reclaim an abandoned session. Match the work, skip the daemon.
WORK_PATTERN="${MMX_WORK_PATTERN:-claude|[m]vn |maven|mmx-start|mmx-cross-org-start}"
CLAUDE_IDLE_MIN="${MMX_CLAUDE_IDLE_MIN:-30}"      # minutes without a transcript write
CLAUDE_PROJECTS_DIR="${MMX_CLAUDE_PROJECTS_DIR:-$HOME/.claude/projects}"

# Override with a fixture file (one "<pid> <args>" per line) to test the filter.
proc_scan() {
  if [[ -n "${MMX_PROC_SCAN_FILE:-}" ]]; then
    cat "$MMX_PROC_SCAN_FILE"
  else
    pgrep -af "$WORK_PATTERN" 2>/dev/null || true
    # Commands a session is running: shells that are its direct children. Their
    # command line need not match WORK_PATTERN.
    local sessions
    sessions="$(pgrep -x claude 2>/dev/null | paste -sd, - || true)"
    if [[ -n "$sessions" ]]; then
      pgrep -ax -P "$sessions" 'bash|zsh|sh|dash' 2>/dev/null || true
    fi
  fi
}

claude_sessions_quiet() {
  local newest
  newest="$(find "$CLAUDE_PROJECTS_DIR" -name '*.jsonl' -printf '%T@\n' 2>/dev/null \
            | sort -n | tail -1 || true)"
  [[ -n "$newest" ]] || return 1
  (( $(date +%s) - ${newest%.*} >= CLAUDE_IDLE_MIN * 60 ))
}

# Prints the first process that means real work, or returns 1 when there is none.
# The ignore list is matched with a shell `case`, not a pipe into grep: a grep
# holding this pattern would itself carry "claude" on its command line and show
# up in the very scan it filters.
busy_process() {
  local line quiet=""
  if claude_sessions_quiet; then quiet=1; fi
  while read -r line; do
    [[ -n "$line" ]] || continue
    case "$line" in
      */.claude/remote/*) continue ;;
    esac
    # The session itself, or its MCP helper (`--context claude-code`).
    if [[ -n "$quiet" ]]; then
      case "${line#* }" in
        claude|claude\ *|*/claude|*/claude\ *|*/claude/cli.js*|*"serena start-mcp-server"*) continue ;;
      esac
    fi
    printf '%s\n' "$line"
    return 0
  done < <(proc_scan)
  return 1
}

# --- Activity probes ----------------------------------------------------------
busy_reason=""

if who 2>/dev/null | grep -q .; then busy_reason="interactive login"; fi

if [[ -z "$busy_reason" ]]; then
  if busy_line="$(busy_process)"; then
    busy_reason="build or agent process (${busy_line:0:80})"
  fi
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
