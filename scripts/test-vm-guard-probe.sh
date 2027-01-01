#!/usr/bin/env bash
# Tests the idle guard's activity probe: what counts as work, and what does not.
#
# The regression that matters: the Claude remote agent (~/.claude/remote/srv/…)
# starts at boot and never exits. While a bare `claude` match counted as work,
# the guard reported "busy" forever on an idle machine and never deallocated.
#
# Runs the real script against fixture process lists, with `who`, `curl` and
# `gh` stubbed, so nothing here touches Azure or GitHub.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GUARD="${SCRIPT_DIR}/vm-idle-guard.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

mkdir -p "$WORK/bin"
cat >"$WORK/bin/who"  <<'STUB'
#!/usr/bin/env bash
exit 0
STUB
cat >"$WORK/bin/curl" <<'STUB'
#!/usr/bin/env bash
exit 1
STUB
cat >"$WORK/bin/gh" <<'STUB'
#!/usr/bin/env bash
[[ "${1:-}" == "auth" ]] && exit 0
printf '%s\n' "$*" >> "$GH_CALLS"
exit 0
STUB
chmod +x "$WORK/bin/"*
export PATH="$WORK/bin:$PATH"

fail=0
pass() { printf 'ok   — %s\n' "$1"; }
bad()  { printf 'FAIL — %s\n' "$1"; fail=1; }

# run <name> <fixture-content> <expect: dispatch|hold> [minutes since the last
# Claude transcript write; "none" = no transcript directory; default 0]
run_case() {
  local name="$1" fixture="$2" expect="$3" age="${4:-0}" state out
  state="$WORK/state-$RANDOM"
  mkdir -p "$state"
  printf '%s' "$fixture" > "$state/procs"
  if [[ "$age" != none ]]; then
    mkdir -p "$state/projects/repo/session/subagents"
    touch -d "$age minutes ago" "$state/projects/repo/session/subagents/a.jsonl"
  fi
  export GH_CALLS="$state/gh-calls"
  : > "$GH_CALLS"

  local scan_file="$state/procs"
  [[ -z "${LIVE_SCAN:-}" ]] || scan_file=""

  out="$(MMX_STATE_DIR="$state" \
         MMX_PROC_SCAN_FILE="$scan_file" \
         MMX_CLAUDE_PROJECTS_DIR="$state/projects" \
         MMX_CLAUDE_IDLE_MIN=30 \
         STUB_TOOL_SHELL="${STUB_TOOL_SHELL:-}" \
         MMX_IDLE_TICKS=1 \
         bash "$GUARD" 2>&1)"

  if [[ "$expect" == dispatch ]]; then
    if grep -q "action=deallocate" "$GH_CALLS" 2>/dev/null; then pass "$name"; else
      bad "$name — expected a deallocate request, got: ${out//$'\n'/ | }"; fi
  else
    if [[ -s "$GH_CALLS" ]]; then
      bad "$name — expected no dispatch, but the workflow was called"
    elif grep -q "busy" <<<"$out"; then pass "$name"; else
      bad "$name — expected 'busy', got: ${out//$'\n'/ | }"; fi
  fi
}

# The regression: only the always-on remote agent is running.
run_case "remote agent alone is not work" \
"1726 /home/azureuser/.claude/remote/srv/b1ed95ffed62/server --serve --socket /home/azureuser/.claude/remote/run/s
1824 /home/azureuser/.claude/remote/srv/b1ed95ffed62/server --bridge --socket /home/azureuser/.claude/remote/run/s
" dispatch

run_case "a maven build is work" \
"2001 /usr/lib/jvm/temurin-25-jdk/bin/java -classpath /usr/share/maven/boot/plexus-classworlds.jar mvn test
" hold

run_case "a claude CLI session is work" \
"3001 node /home/azureuser/.local/share/claude/cli.js --print
" hold

# A session next to the daemon must still count.
run_case "work alongside the remote agent is work" \
"1726 /home/azureuser/.claude/remote/srv/b1ed95ffed62/server --serve --socket /home/azureuser/.claude/remote/run/s
3001 node /home/azureuser/.local/share/claude/cli.js
" hold

# A forgotten session (closed laptop, tmux) must not hold the VM up. Its MCP
# helper matches the scan too, through "--context claude-code".
FORGOTTEN="4644 claude
4690 /home/azureuser/.local/share/uv/tools/serena-agent/bin/python /home/azureuser/.local/bin/serena start-mcp-server --context claude-code
"
run_case "a recently active session is work"        "$FORGOTTEN" hold 20
run_case "a forgotten session is not work"          "$FORGOTTEN" dispatch 40
run_case "a forgotten session with flags is not work" "4644 /home/azureuser/.local/bin/claude --resume
" dispatch 40
run_case "a session with no transcripts to read is work" "$FORGOTTEN" hold none

# A long tool command writes nothing to the transcript while it runs. It shows
# up only as a shell child of the session, and its command line does not match
# the work pattern, so this case goes through the live scan with pgrep stubbed.
cat >"$WORK/bin/pgrep" <<'STUB'
#!/usr/bin/env bash
case "$*" in
  "-x claude") echo 4644 ;;
  *"-P 4644"*) [[ -n "${STUB_TOOL_SHELL:-}" ]] && echo "$STUB_TOOL_SHELL" ;;
  -af*)        echo "4644 claude" ;;
esac
STUB
chmod +x "$WORK/bin/pgrep"
LIVE_SCAN=1 STUB_TOOL_SHELL='4700 /bin/bash -c \eval "npm run e2e"' \
  run_case "a quiet session running a command is work" "" hold 40
LIVE_SCAN=1 \
  run_case "a quiet session running nothing is not work" "" dispatch 40

run_case "a build next to a forgotten session is work" \
"${FORGOTTEN}2001 /usr/lib/jvm/temurin-25-jdk/bin/java -classpath /usr/share/maven/boot/plexus-classworlds.jar mvn test
" hold 40

run_case "an idle box with nothing running is not work" "" dispatch

exit "$fail"
