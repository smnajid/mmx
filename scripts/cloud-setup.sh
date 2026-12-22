#!/usr/bin/env bash
# Setup script for the Claude Code cloud environment (claude.ai/code).
#
# Paste this into the environment's "Setup script" box. It runs as root before
# the session starts, and its result is cached when it finishes fast enough, so
# keep it lean.
#
# Goal: make `-Dgroups=fast` and the frontend suite work in a cloud session
# without downloading the world every time. Heavy verification belongs to CI.
#
# Hardened after both scheduled sweeps died here — "Setup script failed with
# exit code 1", turns=0, the agent never started — and the log was thousands of
# lines of apt output that truncated before the failing command. Hence:
#   * announce each step, and name the command that fails (ERR trap);
#   * resolve the checkout instead of trusting $PWD (the environment may clone
#     the repo more than once, and setup does not always start inside it);
#   * never let a warm-cache step be fatal — a cold cache is slow, not broken;
#   * keep apt quiet unless it breaks, so the tail of the log is the error.
set -euo pipefail

JDK_VERSION="${MMX_JDK_VERSION:-25}"
APT_LOG="${MMX_SETUP_APT_LOG:-/tmp/cloud-setup-apt.log}"

step()  { echo "== cloud-setup: $*"; }
warn()  { echo "WARN cloud-setup: $*" >&2; }
fatal() { echo "FATAL cloud-setup: $*" >&2; exit 1; }
trap 'echo "FATAL cloud-setup: failed at line ${LINENO}: ${BASH_COMMAND}" >&2' ERR

# --- Locate the checkout ------------------------------------------------------
is_repo() { [[ -f "$1/backend/pom.xml" && -f "$1/frontend/package.json" ]]; }

resolve_repo_dir() {
  local c
  for c in "${CLAUDE_PROJECT_DIR:-}" "$PWD" /workspace/mmx /workspace /repo /src/mmx "${HOME:-/root}/mmx"; do
    [[ -n "$c" ]] || continue
    if is_repo "$c"; then printf '%s\n' "$c"; return 0; fi
  done
  while IFS= read -r c; do
    if is_repo "$c"; then printf '%s\n' "$c"; return 0; fi
  done < <(find ${MMX_SETUP_SEARCH_ROOTS:-/home /workspace /src /repo} -maxdepth 3 -type d -name mmx 2>/dev/null)
  return 1
}

step "locating the checkout (CLAUDE_PROJECT_DIR='${CLAUDE_PROJECT_DIR:-unset}', PWD='$PWD')"
REPO_DIR="$(resolve_repo_dir)" || fatal "no checkout with backend/pom.xml and frontend/package.json found; set CLAUDE_PROJECT_DIR"
step "using REPO_DIR=$REPO_DIR"

# --- JDK ----------------------------------------------------------------------
if [[ "${MMX_SETUP_SKIP_JDK:-0}" == "1" ]]; then
  step "skipping the JDK step (MMX_SETUP_SKIP_JDK=1)"
elif java -version 2>&1 | grep -q "\"$JDK_VERSION"; then
  step "JDK $JDK_VERSION already present"
else
  step "installing Temurin $JDK_VERSION (apt output in $APT_LOG, shown only on failure)"
  install_jdk() {
    apt-get update -qq
    apt-get install -y -qq wget apt-transport-https gnupg
    wget -qO- https://packages.adoptium.net/artifactory/api/gpg/key/public \
      | gpg --dearmor > /usr/share/keyrings/adoptium.gpg
    echo "deb [signed-by=/usr/share/keyrings/adoptium.gpg] https://packages.adoptium.net/artifactory/deb $(awk -F= '/^VERSION_CODENAME/{print$2}' /etc/os-release) main" \
      > /etc/apt/sources.list.d/adoptium.list
    apt-get update -qq
    apt-get install -y -qq "temurin-${JDK_VERSION}-jdk"
  }
  if ! install_jdk >"$APT_LOG" 2>&1; then
    warn "JDK install failed; last 30 lines of $APT_LOG:"
    tail -n 30 "$APT_LOG" >&2 || true
    fatal "could not install Temurin $JDK_VERSION"
  fi
fi

if command -v java >/dev/null 2>&1; then
  JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
  export JAVA_HOME
  echo "JAVA_HOME=$JAVA_HOME" >> /etc/environment 2>/dev/null \
    || warn "could not write JAVA_HOME to /etc/environment (not root?)"
  step "JAVA_HOME=$JAVA_HOME"
else
  warn "java not on PATH after the JDK step; Maven loops will fail in this session"
fi

# --- Warm the Maven cache (never fatal) ---------------------------------------
# go-offline pulls the plugin and dependency tree once, so the first real test
# loop in the session does not spend its budget downloading.
if command -v mvn >/dev/null 2>&1; then
  step "warming the Maven cache"
  (cd "$REPO_DIR/backend" && mvn -B -ntp -q dependency:go-offline -DskipTests) \
    || warn "go-offline incomplete; the first Maven loop will download"
else
  warn "mvn not found; skipping the Maven warm-up"
fi

# --- Warm the npm cache (never fatal) -----------------------------------------
if command -v npm >/dev/null 2>&1; then
  step "warming the npm cache"
  # Cypress needs a running stack; never in cloud.
  (cd "$REPO_DIR/frontend" && CYPRESS_INSTALL_BINARY=0 npm ci --no-audit --no-fund) \
    || warn "npm ci failed; the frontend suite will install on first use"
else
  warn "npm not found; skipping the npm warm-up"
fi

trap - ERR
step "done: $(java -version 2>&1 | head -1 || echo 'java missing'), node $(node --version 2>/dev/null || echo 'missing')"
