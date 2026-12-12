#!/usr/bin/env bash
# PreToolUse guard for /orchestrate subagents. Usage: guard-implementer.sh <backend|frontend|docs>
# - tasks.md is orchestrator-owned (all roles).
# - Nobody but the orchestrator starts/restarts the dev stack or runs the full frontend suite.
# - backend: Maven only as a narrow loop (-pl + -Dtest, or a -DskipTests compile); no `install`
#   (it overwrites the ~/.m2 jars a running stack loads).
# - frontend / docs: no Maven at all; frontend may not edit backend/, contracts/ or generated sources.
# Blocks by exiting 2 with a message on stderr.
set -euo pipefail
role="${1:-backend}"
input="$(cat)"
tool="$(jq -r '.tool_name' <<<"$input")"

block() { echo "$1" >&2; exit 2; }

case "$tool" in
  Edit|Write|MultiEdit)
    path="$(jq -r '.tool_input.file_path // empty' <<<"$input")"
    [[ "$path" == */openspec/changes/*/tasks.md ]] \
      && block "tasks.md is owned by the orchestrator. Report task status in your Agent Report instead."
    if [[ "$role" == frontend ]]; then
      case "$path" in
        */backend/*|*/contracts/*) block "frontend-implementer must not edit backend/ or contracts/. Report a spec/contract gap instead." ;;
        */src/app/core/api/generated/*|*/order-creation-widget/src/lib/generated/*)
          block "Generated types are never hand-edited. Run npm run generate:api." ;;
      esac
    fi ;;
  Bash)
    cmd="$(jq -r '.tool_input.command // empty' <<<"$input")"
    grep -Eq 'mmx-[a-z-]*start\.sh' <<<"$cmd" \
      && block "Starting or restarting the dev stack needs the orchestrator and explicit user approval."
    grep -Eq '(^|[;&| ])npm (run )?test\b' <<<"$cmd" \
      && block "The full frontend suite is reserved for the orchestrator. Use: npx ng test frontend --include='<spec>'."
    if grep -Eq '(^|[;&| ])(\./)?mvn(d|w)?( |$)' <<<"$cmd"; then
      [[ "$role" != backend ]] && block "Only backend-implementer may run Maven during /orchestrate."
      grep -Eq '(^|[ ])install\b' <<<"$cmd" \
        && block "mvn install is reserved for the orchestrator (it overwrites ~/.m2 jars used by a running stack). Use -pl <module> -am."
      if grep -Eq '(^|[ ])(test|verify)\b' <<<"$cmd" \
         && ! { grep -Eq -- '-pl ' <<<"$cmd" && grep -Eq -- '-Dtest=' <<<"$cmd"; }; then
        block "Full or multi-module Maven test runs are reserved for the orchestrator. Use a narrow loop from AGENTS.md (-pl <module> -Dtest=<Class>)."
      fi
    fi ;;
esac
exit 0
