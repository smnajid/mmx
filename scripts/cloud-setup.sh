#!/usr/bin/env bash
# Setup script for the Claude Code cloud environment (claude.ai/code).
#
# Paste this into the environment's "Setup script" box, or point it at this
# path. It runs as root before the session starts, and its result is cached
# when it finishes fast enough, so keep it lean.
#
# Goal: make `-Dgroups=fast` and the frontend suite work in a cloud session
# without downloading the world every time. Heavy verification belongs to CI.
set -euxo pipefail

JDK_VERSION=25
REPO_DIR="${CLAUDE_PROJECT_DIR:-$PWD}"

# --- JDK 25 -------------------------------------------------------------------
if ! java -version 2>&1 | grep -q "\"$JDK_VERSION"; then
  apt-get update -qq
  apt-get install -y -qq wget apt-transport-https gnupg
  wget -qO- https://packages.adoptium.net/artifactory/api/gpg/key/public \
    | gpg --dearmor > /usr/share/keyrings/adoptium.gpg
  echo "deb [signed-by=/usr/share/keyrings/adoptium.gpg] https://packages.adoptium.net/artifactory/deb $(awk -F= '/^VERSION_CODENAME/{print$2}' /etc/os-release) main" \
    > /etc/apt/sources.list.d/adoptium.list
  apt-get update -qq
  apt-get install -y -qq "temurin-${JDK_VERSION}-jdk"
fi
JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
export JAVA_HOME
echo "JAVA_HOME=$JAVA_HOME" >> /etc/environment

# --- Warm the Maven cache -----------------------------------------------------
# go-offline pulls the plugin and dependency tree once, so the first real test
# loop in the session does not spend its budget downloading.
cd "$REPO_DIR/backend"
mvn -B -ntp -q dependency:go-offline -DskipTests || echo "WARN: go-offline incomplete, continuing"

# --- Warm the npm cache -------------------------------------------------------
cd "$REPO_DIR/frontend"
export CYPRESS_INSTALL_BINARY=0   # Cypress needs a running stack; never in cloud
npm ci --no-audit --no-fund

echo "cloud setup done: $(java -version 2>&1 | head -1), node $(node --version)"
