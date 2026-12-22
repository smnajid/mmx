#!/usr/bin/env bash
# Tests the cloud environment setup script's failure behaviour.
#
# Both scheduled sweeps once died with "Setup script failed with exit code 1"
# and turns=0, and the log truncated before the failing command. These cases
# pin down what must never happen again: a silent failure, and a cold cache
# treated as a broken environment.
#
# Each case runs with a sealed PATH (stubs + coreutils) from a neutral working
# directory, so the machine running the suite cannot answer for the sandbox.
# The JDK step is skipped: it needs apt and root.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SETUP="${SCRIPT_DIR}/cloud-setup.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

REPO="$WORK/checkout"                 # looks like the real checkout
mkdir -p "$REPO/backend" "$REPO/frontend" "$WORK/neutral" "$WORK/bin"
: > "$REPO/backend/pom.xml"
: > "$REPO/frontend/package.json"

stub() { printf '#!/usr/bin/env bash\nexit %s\n' "${2:-0}" > "$WORK/bin/$1"; chmod +x "$WORK/bin/$1"; }
# `java` is stubbed too: on a machine with no JDK, a bare `java -version` can
# block on an OS "install a runtime?" prompt and hang the suite.
printf '#!/usr/bin/env bash\necho %s >&2\n' '"openjdk version \"25.0.1\""' > "$WORK/bin/java"
chmod +x "$WORK/bin/java"
stub node 0
stub mvn 0
stub npm 0

fail=0
pass() { printf 'ok   — %s\n' "$1"; }
bad()  { printf 'FAIL — %s\n' "$1"; fail=1; }

CASE_CWD="$WORK/neutral"

# run_case <name> <expected-exit> <grep -E pattern> [env assignments…]
run_case() {
  local name="$1" want="$2" pattern="$3"; shift 3
  local out rc
  set +e
  out="$(cd "$CASE_CWD" && env -i PATH="$WORK/bin:/usr/bin:/bin" HOME="$WORK/home" \
          MMX_SETUP_SKIP_JDK=1 MMX_SETUP_SEARCH_ROOTS="$WORK/nowhere" \
          "$@" bash "$SETUP" 2>&1)"
  rc=$?
  set -e
  if [[ "$rc" != "$want" ]]; then
    bad "$name — expected exit $want, got $rc: ${out//$'\n'/ | }"
  elif ! grep -qE "$pattern" <<<"$out"; then
    bad "$name — no match for /$pattern/: ${out//$'\n'/ | }"
  else
    pass "$name"
  fi
}

run_case "resolves the checkout from CLAUDE_PROJECT_DIR" 0 \
  "using REPO_DIR=$REPO" CLAUDE_PROJECT_DIR="$REPO"

CASE_CWD="$REPO"
# Loose match: macOS resolves /var/folders through /private, so the path the
# script prints is not textually the one this suite created.
run_case "falls back to the working directory" 0 \
  "using REPO_DIR=.*/checkout" CLAUDE_PROJECT_DIR="$WORK/not-a-repo"
CASE_CWD="$WORK/neutral"

run_case "no checkout anywhere is FATAL, and says what it looked at" 1 \
  "FATAL cloud-setup: no checkout" CLAUDE_PROJECT_DIR="$WORK/not-a-repo"

stub npm 1
run_case "a failing npm ci is a warning, not a failure" 0 \
  "WARN cloud-setup: npm ci failed" CLAUDE_PROJECT_DIR="$REPO"
stub npm 0

stub mvn 1
run_case "a failing Maven warm-up is a warning, not a failure" 0 \
  "WARN cloud-setup: go-offline incomplete" CLAUDE_PROJECT_DIR="$REPO"
stub mvn 0

rm -f "$WORK/bin/mvn" "$WORK/bin/npm"
run_case "missing mvn and npm are reported, not fatal" 0 \
  "WARN cloud-setup: (mvn|npm) not found" CLAUDE_PROJECT_DIR="$REPO"

exit "$fail"
