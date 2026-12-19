#!/usr/bin/env bash
# PreToolUse guard for /orchestrate subagents. Usage: guard-subagent.sh <backend|frontend|docs>
# Blocks (exit 2, message on stderr); fails closed on an unknown role or unreadable input.
#
# All roles : no edits to openspec/changes/*/tasks.md (orchestrator-owned); no mmx-*start.sh;
#             no full frontend suite (npm test / ng test without --include).
# backend   : Maven only as a narrow loop: `test` needs one -pl module + -Dtest=; never
#             package/install/verify/deploy or surefire:/failsafe:/spring-boot:/exec: goals.
#             scripts/mutation-changed.py runs Maven too, so it is backend-only.
# frontend  : no Maven; no writes to backend/, contracts/, or generated API types.
# docs      : no Maven; writes only to CONTEXT.md, docs/, contracts/*/api-v1.md, .serena/memories/.
#
# Bash commands are split on ; && || | & and $( ); each simple command is checked on its own,
# after dropping quotes and wrappers (env, nohup, timeout, bash -c, ...). Bash-level path checks
# are best effort: they look at redirect targets and at the arguments of common writers
# (sed -i, perl -i, tee, cp, mv, rm, touch, truncate, ln). Tests: test-guard-subagent.sh.
set -uo pipefail
role="${1:-}"
block() { echo "guard-subagent ($role): $1" >&2; exit 2; }

case "$role" in backend|frontend|docs) ;; *) block "unknown role '$role'; expected backend|frontend|docs." ;; esac
command -v jq >/dev/null 2>&1 || block "jq is required."
input="$(cat)"
tool="$(jq -er '.tool_name' <<<"$input" 2>/dev/null)" || block "unreadable hook input."
root="${CLAUDE_PROJECT_DIR:-$(git rev-parse --show-toplevel 2>/dev/null || pwd)}"
root="$(realpath -m -- "$root")"
cwd="$(jq -r '.cwd // empty' <<<"$input")"; cwd="${cwd:-$root}"

# repo-relative path (absolute if outside any repo), resolved against directory $2. The repo is the
# path's own git toplevel, so a change's worktree (.claude/worktrees/<change>) gets the same limits.
relpath() {
  local p="$1" d top; [[ "$p" != /* ]] && p="$2/$p"
  p="$(realpath -m -- "$p")"
  d="$p"; while [[ ! -d "$d" && "$d" != / ]]; do d="$(dirname -- "$d")"; done
  top="$(git -C "$d" rev-parse --show-toplevel 2>/dev/null)" && top="$(realpath -m -- "$top")" || top="$root"
  if [[ "$p" == "$top" ]]; then echo .; elif [[ "$p" == "$top"/* ]]; then echo "${p#"$top"/}"; else echo "$p"; fi
}

# prints a reason if $role may not write repo-relative path $1
write_denied() {
  local r="$1"
  case "$r" in openspec/changes/*/tasks.md)
    echo "tasks.md is owned by the orchestrator. Report task status in your Agent Report instead."; return ;; esac
  case "$role" in
    frontend)
      case "$r" in
        backend|backend/*|contracts|contracts/*)
          echo "frontend-implementer must not write $r. Report a spec/contract gap instead." ;;
        frontend/src/app/core/api/generated/*|frontend/projects/order-creation-widget/src/lib/generated/*)
          echo "generated types are never hand-edited. Run npm run generate:api." ;;
      esac ;;
    docs)
      case "$r" in
        CONTEXT.md|docs/*|contracts/*/api-v1.md|.serena/memories/*) ;;
        *) echo "docs-keeper may only write CONTEXT.md, docs/, contracts/*/api-v1.md and .serena/memories/ (not $r)." ;;
      esac ;;
  esac
}

case "$tool" in
  Edit|Write|MultiEdit|NotebookEdit)
    path="$(jq -r '.tool_input.file_path // .tool_input.notebook_path // empty' <<<"$input")"
    [[ -n "$path" ]] || exit 0
    why="$(write_denied "$(relpath "$path" "$cwd")")"
    [[ -z "$why" ]] || block "$why"
    exit 0 ;;
  Bash) ;;
  *) exit 0 ;;
esac

cmd="$(jq -r '.tool_input.command // empty' <<<"$input")"
# drop quotes, then one simple command per line
segments="$(sed -E "s/['\"\`]/ /g; s/\\$\\(/\\n/g; s/[()]/\\n/g; s/(&&|\\|\\||[|;&])/\\n/g" <<<"$cmd")"
dir="$cwd"

check_maven() { # words after mvn
  [[ "$role" == backend ]] || block "only backend-implementer may run Maven during /orchestrate."
  local w prev="" pl="" dtest=0 test=0
  for w in "$@"; do
    case "$w" in
      package|install|deploy|verify|integration-test|site|spring-boot:*|surefire:*|failsafe:*|exec:*)
        block "mvn $w is reserved for the orchestrator. Use a narrow loop from AGENTS.md (-pl <module> -Dtest=<Class>)." ;;
      test) test=1 ;;
      -Dtest=*) dtest=1 ;;
      -pl=*|--projects=*) pl="${w#*=}" ;;
    esac
    [[ "$prev" == -pl || "$prev" == --projects ]] && pl="$w"
    prev="$w"
  done
  if (( test )) && { [[ -z "$pl" || "$pl" == *,* ]] || (( ! dtest )); }; then
    block "full or multi-module Maven test runs are reserved for the orchestrator. Use one module and one class: -pl <module> -Dtest=<Class>."
  fi
}

check_npm() { # words after npm
  local w skip=0 pos=()
  for w in "$@"; do
    if (( skip )); then skip=0; continue; fi
    case "$w" in --prefix|-C|--workspace|-w) skip=1 ;; -*) ;; *) pos+=("$w") ;; esac
  done
  case "${pos[0]:-}" in
    test|t|tst) block "the full frontend suite is reserved for the orchestrator. Use: npx ng test frontend --include='<spec>'." ;;
    run|run-script) [[ "${pos[1]:-}" == test ]] && block "the full frontend suite is reserved for the orchestrator. Use: npx ng test frontend --include='<spec>'." ;;
    exec) check_ng "${pos[@]:1}" ;;
  esac
}

check_ng() { # words that may contain: ng test ...
  local w ng=0 test=0 inc=0
  for w in "$@"; do
    case "$w" in ng) ng=1 ;; test|t) (( ng )) && test=1 ;; --include|--include=*) inc=1 ;; esac
  done
  (( ng && test && ! inc )) && block "the full frontend suite is reserved for the orchestrator. Use: npx ng test frontend --include='<spec>'."
  return 0
}

check_writes() { # words of one simple command (wrappers already stripped)
  [[ "$role" == backend ]] && { [[ "$*" == *tasks.md* ]] || return 0; }
  local name="${1##*/}" w i last="" targets=() args=() script_seen=0 has_e=0
  local -a words=("$@")
  for ((i = 1; i < ${#words[@]}; i++)); do
    w="${words[i]}"
    case "$w" in
      '>'|'>>'|'>|'|[0-9]'>'|[0-9]'>>') targets+=("${words[i+1]:-}"); i=$((i+1)) ;;
      '>'*|'>>'*|[0-9]'>'*) w="${w#[0-9]}"; targets+=("${w#"${w%%[!>|]*}"}") ;;
      -e|-f|--expression|--file) has_e=1; args+=("$w") ;;
      *) args+=("$w") ;;
    esac
  done
  case "$name" in
    sed|perl)
      [[ " ${args[*]:-} " == *" -i"* || " ${args[*]:-} " == *" --in-place"* || " ${args[*]:-} " == *" -pi"* ]] || args=()
      for w in "${args[@]}"; do
        [[ "$w" == -* ]] && continue
        if (( ! has_e && ! script_seen )); then script_seen=1; continue; fi
        targets+=("$w")
      done ;;
    tee|rm|mv|touch|truncate)
      for w in "${args[@]}"; do [[ "$w" == -* ]] || targets+=("$w"); done ;;
    cp|ln|install)
      for w in "${args[@]}"; do [[ "$w" == -* ]] || last="$w"; done
      [[ -n "$last" ]] && targets+=("$last") ;;
  esac
  for w in "${targets[@]}"; do
    [[ -n "$w" && "$w" != /dev/* ]] || continue
    why="$(write_denied "$(relpath "$w" "$dir")")"
    [[ -z "$why" ]] || block "$why"
  done
}

while IFS= read -r seg; do
  read -ra words <<<"$seg"
  # strip wrappers: VAR=val env nohup time nice exec sudo xargs command, timeout N, bash/sh -c
  while (( ${#words[@]} )); do
    case "${words[0]}" in
      *=*|env|nohup|time|nice|exec|sudo|xargs|command) words=("${words[@]:1}") ;;
      timeout) words=("${words[@]:2}") ;;
      bash|sh|zsh) if [[ "${words[1]:-}" == -c ]]; then words=("${words[@]:2}"); else words=("${words[@]:1}"); fi ;;
      *) break ;;
    esac
  done
  (( ${#words[@]} )) || continue
  name="${words[0]##*/}"
  case "$name" in
    cd) dir="$(realpath -m -- "$( [[ "${words[1]:-}" == /* ]] && echo "${words[1]}" || echo "$dir/${words[1]:-.}")")" ;;
    mmx-*start.sh) block "starting or restarting the dev stack needs the orchestrator and explicit user approval." ;;
    mvn|mvnd|mvnw) check_maven "${words[@]:1}" ;;
    mutation-changed.py) check_maven ;;  # runs PIT through Maven
    python|python3) for w in "${words[@]:1}"; do [[ "${w##*/}" == mutation-changed.py ]] && check_maven; done ;;
    npm) check_npm "${words[@]:1}" ;;
    npx|ng) check_ng "${words[@]}" ;;
  esac
  check_writes "${words[@]}"
done <<<"$segments"
exit 0
