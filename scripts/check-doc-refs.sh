#!/usr/bin/env bash
# Fails when an agent-instruction file names a repo path that does not exist.
# Usage: scripts/check-doc-refs.sh [repo-root]   Test: scripts/test-check-doc-refs.sh
# Candidates: markdown link targets, and `backticked` tokens that look like a
# file (a/b.md) or a multi-segment dir (a/b/). Fenced code blocks are skipped.
# Existence is judged against git (tracked + untracked-not-ignored files and
# their directories), so a local-only or gitignored file never counts.
# Opt out for an intentional historical mention: put <!-- refcheck:ignore -->
# (or "# refcheck:ignore" in YAML) on the same line.
set -uo pipefail
shopt -s nullglob globstar
root="${1:-$(git rev-parse --show-toplevel)}"
cd "$root" || exit 2

scan=(AGENTS.md CLAUDE.md CONTEXT.md docs/governance.md docs/adr/*.md docs/agents/*.md
      docs/playbook/*.md .claude/agents/*.md .claude/skills/orchestrate/SKILL.md
      .claude/skills/run-mmx/SKILL.md openspec/config.yaml .github/pull_request_template.md
      .serena/memories/**/*.md)

declare -A known
while IFS= read -r f; do
  [[ -e "$f" ]] || continue
  known["$f"]=1
  while [[ "$f" == */* ]]; do f="${f%/*}"; known["$f"]=1; done
done < <(git ls-files -co --exclude-standard)

exists() { [[ -n "${known[${1%/}]:-}" ]]; }
all=$'\n'"$(printf '%s\n' "${!known[@]}")"$'\n'
ext='md|mdc|ya?ml|json|java|ts|js|mjs|html|s?css|sql|sh|py|xml|txt|csv|png|properties|toml'

normalize() { # collapse a/./b and a/x/../b
  local out=() part
  IFS=/ read -ra parts <<<"$1"
  for part in "${parts[@]}"; do
    case "$part" in
      ''|.) ;;
      ..) [[ ${#out[@]} -gt 0 ]] && unset 'out[${#out[@]}-1]' || return 1 ;;
      *) out+=("$part") ;;
    esac
  done
  local IFS=/; echo "${out[*]}"
}

resolve() { # file candidate -> 0 if it names something in the repo
  local dir p n; dir="$(dirname "$1")"; p="$2"
  for n in "$p" "$dir/$p" "backend/$p" "frontend/$p" "contracts/$p" "frontend/src/app/$p"; do
    n="$(normalize "$n")" && [[ -n "$n" ]] && exists "$n" && return 0
  done
  # a path not rooted at a top-level entry may be a contextual tail (schemas/X.json)
  ! exists "${p%%/*}" && [[ "$all" == *"/${p%/}"$'\n'* ]]
}

dead=(); checked=0
for file in "${scan[@]}"; do
  exists "$file" || continue
  while IFS= read -r raw; do
    if [[ "$raw" == '`'* ]]; then
      p="${raw//\`/}"   # backticks: only multi-segment dirs (a/b/) or files with a known extension
      [[ "$p" =~ /.+/$ || "$p" =~ /.*\.($ext)(:[0-9]+)?$ ]] || continue
    else
      p="${raw#](}"; p="${p%)}"; p="${p%% *}"; p="${p%%#*}"
    fi
    p="${p%:[0-9]*}"                                 # Foo.java:42
    [[ -z "$p" || "$p" == *://* || "$p" == mailto:* ]] && continue
    [[ "$p" == [~/]* ]] && continue                  # home / absolute
    [[ "$p" =~ ^[A-Za-z0-9._@/-]+$ ]] || continue    # spaces, globs, <...>, {...}, $VAR
    [[ "$p" == *...* || "$p" =~ (^|[/-])(N+|0+N)([/.-]|$) ]] && continue  # placeholders
    [[ "$p" =~ (^|/)(target|node_modules|generated)/ ]] && continue
    checked=$((checked+1))
    resolve "$file" "$p" && continue
    git check-ignore -q --no-index "$p" 2>/dev/null && continue
    dead+=("$file: $p")
  done < <(awk '/^ *```/{f=!f; next} !f && !/refcheck:ignore/' "$file" | grep -oE '`[^`]+`|\]\([^)]+\)')
done

if [[ ${#dead[@]} -gt 0 ]]; then
  echo "Dead path references in agent-instruction files (fix the path, or mark an"
  echo "intentional historical mention with <!-- refcheck:ignore --> / # refcheck:ignore):"
  printf '  %s\n' "${dead[@]}" | sort -u
  exit 1
fi
echo "check-doc-refs: OK, $checked path references resolved in ${#scan[@]} files"
