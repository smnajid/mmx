#!/usr/bin/env bash
# Table test for check-doc-refs.sh. Run: scripts/test-check-doc-refs.sh
# Each case: <expect pass|fail> <doc file in fixture repo> <doc line>
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
checker="${CHECKER:-$here/check-doc-refs.sh}"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
pass=0; fail=0; n=0

check() { # expect docfile line
  local repo="$tmp/r$((n+=1))" code got
  mkdir -p "$repo/backend/mmx-domain" "$repo/docs/agents" "$repo/.scratch"
  touch "$repo/backend/pom.xml" "$repo/backend/mmx-domain/pom.xml" "$repo/docs/agents/sibling.md" "$repo/.scratch/x.md"
  echo ".scratch/" > "$repo/.gitignore"
  mkdir -p "$(dirname "$repo/$2")"; printf '%s\n' "$3" > "$repo/$2"
  git -C "$repo" init -q && git -C "$repo" add -A
  "$checker" "$repo" >/dev/null 2>&1; code=$?
  [[ "$code" == 0 ]] && got=pass || got=fail
  if [[ "$got" == "$1" ]]; then pass=$((pass+1)); else fail=$((fail+1)); printf 'FAIL want=%s got=%s [%s] %s\n' "$1" "$got" "$2" "$3"; fi
}

check pass AGENTS.md 'Build with `backend/pom.xml`.'
check pass AGENTS.md 'See [map](docs/agents/sibling.md).'
check pass AGENTS.md 'Domain lives in `mmx-domain/pom.xml`.'                 # implicit backend/ prefix
check pass AGENTS.md 'Directory `backend/mmx-domain/` is fine.'
check fail AGENTS.md 'Build with `backend/missing.xml`.'
check fail AGENTS.md 'See [gone](docs/agents/gone.md).'
check fail CLAUDE.md 'Follow `.cursor/skills/frontend-design/SKILL.md`.'
check pass AGENTS.md 'Contracts in `contracts/00N-<feature>/openapi.yaml`.'
check pass AGENTS.md 'Migrations `backend/**/V*.sql` and `docs/adr/NNNN-x.md`.'
check pass AGENTS.md 'Use `frontend/src/app/.../foo.ts` or `{a,b}/x.md`.'
check pass AGENTS.md 'Docs at <https://example.com/a/b> and [x](https://example.com/c/d).'
check pass AGENTS.md 'Home `~/.agents/skills/test-loop/` and `/usr/bin/env`.'
check pass AGENTS.md 'Jump to [top](#section).'
check pass AGENTS.md 'Output in `backend/x/target/classes/a.txt` and `src/app/core/api/generated/a.ts`.'
check pass AGENTS.md 'Issues in `.scratch/x.md` and `.scratch/missing.md`.'   # gitignored dir
check pass AGENTS.md 'Run `mvn test -pl mmx-domain` with `a b/c`.'           # has spaces: not a path
check pass docs/agents/x.md 'Sibling: [s](sibling.md) and `./sibling.md`.'   # relative to file
check fail docs/agents/x.md 'Sibling: [s](nope.md).'
check pass AGENTS.md 'Old `.specify/memory/constitution.md` <!-- refcheck:ignore -->'
check pass openspec/config.yaml '  - Read `.cursor/skills/tdd/SKILL.md`  # refcheck:ignore'
check fail openspec/config.yaml '  - Read `.cursor/skills/tdd/SKILL.md`'
check pass AGENTS.md 'Contextual tail `agents/sibling.md`.'                # matches .../agents/sibling.md
check fail AGENTS.md 'Rooted at a top-level dir `backend/sibling.md`.'      # no tail fallback
check pass AGENTS.md $'```\nexample [x](out.txt)\n```'                      # fenced block skipped
check pass docs/archive/old.md 'Not scanned: `backend/missing.xml`.'

echo "check-doc-refs: $pass passed, $fail failed"
[[ "$fail" == 0 ]]
