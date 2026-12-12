#!/usr/bin/env bash
# PreToolUse guard for implementer subagents: tasks.md is orchestrator-owned;
# full-reactor `mvn test` is reserved for the orchestrator's final verification.
# Blocks by exiting 2 with a message on stderr.
set -euo pipefail
input="$(cat)"
tool="$(jq -r '.tool_name' <<<"$input")"
case "$tool" in
  Edit|Write|MultiEdit)
    path="$(jq -r '.tool_input.file_path // empty' <<<"$input")"
    if [[ "$path" == */openspec/changes/*/tasks.md ]]; then
      echo "tasks.md is owned by the orchestrator. Report task status in your Agent Report instead." >&2
      exit 2
    fi ;;
  Bash)
    cmd="$(jq -r '.tool_input.command // empty' <<<"$input")"
    if grep -Eq '(^|[;&| ])mvnd? ([^;&|]* )?(test|verify|install)\b' <<<"$cmd" \
       && ! grep -Eq -- '(-pl |-Dtest=|-DskipTests)' <<<"$cmd"; then
      echo "Full-reactor Maven runs are reserved for the orchestrator. Use a narrow loop from AGENTS.md (-pl <module> -Dtest=<Class>)." >&2
      exit 2
    fi ;;
esac
exit 0
