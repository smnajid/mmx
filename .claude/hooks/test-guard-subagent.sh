#!/usr/bin/env bash
# Table test for guard-subagent.sh. Run: .claude/hooks/test-guard-subagent.sh
# Each case: <expect allow|block> <role> <tool Bash|Edit> <command or file_path>
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
hook="${HOOK:-$here/guard-subagent.sh}"
root="$(cd "$here/../.." && pwd)"
pass=0; fail=0

run() { # role tool arg -> exit code
  local json
  local cwd="${CWD:-$root}"
  if [[ "$2" == Bash ]]; then json="$(jq -n --arg c "$3" --arg d "$cwd" '{tool_name:"Bash",tool_input:{command:$c},cwd:$d}')"
  else json="$(jq -n --arg p "$3" --arg d "$cwd" '{tool_name:"'"$2"'",tool_input:{file_path:$p},cwd:$d}')"; fi
  CLAUDE_PROJECT_DIR="$root" "$hook" $1 <<<"$json" >/dev/null 2>&1; echo $?
}
check() { # expect role tool arg
  local code want got; code="$(run "$2" "$3" "$4")"
  want="$1"; [[ "$code" == 0 ]] && got=allow || { [[ "$code" == 2 ]] && got=block || got="exit$code"; }
  if [[ "$got" == "$want" ]]; then pass=$((pass+1)); else fail=$((fail+1)); printf 'FAIL want=%s got=%s [%s %s] %s\n' "$want" "$got" "$2" "$3" "$4"; fi
}

# --- backend: sanctioned loops (AGENTS.md map, CLAUDE.md) ---
check allow backend Bash "cd backend && mvn test -pl mmx-domain -Dtest=FooTest"
check allow backend Bash "cd backend && mvn test -pl mmx-application -Dtest=Foo"
check allow backend Bash "cd backend && mvn test -pl mmx-adapter-in-rest -Dtest=FooControllerTest -DskipOpenApiGenerate=true"
check allow backend Bash "cd backend && mvn test -pl mmx-bootstrap -am -Dtest=RestFooIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false"
check allow backend Bash "cd backend && mvn test -pl mmx-adapter-out-persistence -am -Dtest='JpaFooTest'"
check allow backend Bash "cd backend && mvn --projects mmx-domain test -Dtest=Foo"
check allow backend Bash "cd backend && mvn -q -pl mmx-adapter-in-rest -am compile -DskipTests"
check allow backend Bash "cd backend && mvn test -pl mmx-domain -Dtest=Foo && npm install"
# mutation-changed.py runs Maven (PIT) itself: backend-only, like mvn
check allow backend Bash "scripts/mutation-changed.py"
check allow backend Bash "python3 scripts/mutation-changed.py origin/main"
check block frontend Bash "scripts/mutation-changed.py"
check block docs Bash "python3 -I scripts/mutation-changed.py"
check block frontend Bash "cd scripts && ./mutation-changed.py"
check allow frontend Bash "python3 scripts/test-mutation-changed.py"
check allow backend Bash "git commit -m 'run mvn test later'"
check allow backend Bash "grep -rn 'mvn test' AGENTS.md"
check allow backend Bash "mvn -v"
# --- backend: forbidden ---
check block backend Bash "cd backend && mvn test"
check block backend Bash "cd backend && mvn test -Dtest=FooTest"
check block backend Bash "cd backend && mvn test -Dgroups=fast"
check block backend Bash "cd backend && mvn package"
check block backend Bash "cd backend && mvn clean install -DskipTests"
check block backend Bash "cd backend && mvn verify -pl mmx-domain -Dtest=Foo"
check block backend Bash "cd backend && mvn surefire:test"
check block backend Bash "cd backend && mvn spring-boot:run -pl mmx-bootstrap"
check block backend Bash "mvn test -pl x -Dtest=X;mvn test"
check block backend Bash "mvn test -pl x -Dtest=X | tee log && mvn test"
check block backend Bash "bash -c 'mvn test'"
check block backend Bash "../backend/mvnw test"
check block backend Bash "mvn test -Dtest=Foo -pl mmx-domain,mmx-application"
check block backend Bash "./mmx-cross-org-start.sh"
check block backend Bash "bash scripts/mmx-start.sh"
check block backend Bash "nohup ./mmx-start.sh &"
# --- frontend ---
check allow frontend Bash "cd frontend && npx ng test frontend --include='src/app/a.spec.ts'"
check allow frontend Bash "cd frontend && npm run generate:api"
check allow frontend Bash "cd frontend && npm run verify:contracts"
check allow frontend Bash "cat scripts/mmx-start.sh"
check allow frontend Bash "sed -i 's/a/b/' frontend/src/app/x.ts"
check block frontend Bash "cd frontend && npm test"
check block frontend Bash "cd frontend && npm  test"
check block frontend Bash "npm --prefix frontend test"
check block frontend Bash "cd frontend && npm run test"
check block frontend Bash "cd frontend && npx ng test frontend"
check block frontend Bash "cd frontend && npx ng test"
check block frontend Bash "cd backend && mvn -q -pl mmx-domain compile"
check block frontend Bash "sed -i 's/a/b/' backend/x.java"
check block frontend Bash "echo x > contracts/002/openapi.yaml"
check allow frontend Edit "$root/frontend/src/app/x.ts"
check allow frontend Edit "$root/frontend/src/app/backend/x.ts"
check block frontend Edit "$root/backend/x.java"
check block frontend Edit "backend/x.java"
check block frontend Edit "$root/contracts/002/openapi.yaml"
check block frontend Edit "$root/frontend/src/app/core/api/generated/a.ts"
check block frontend Edit "$root/frontend/projects/order-creation-widget/src/lib/generated/a.ts"
# --- docs ---
check allow docs Bash "grep -rn mmx-start.sh docs"
check allow docs Bash "grep -rn mvn docs/agents/codebase-map.md"
check allow docs Bash "git diff --stat HEAD~1"
check block docs Bash "cd backend && mvn test -pl x -Dtest=Y"
check block docs Bash "sed -i 's/a/b/' contracts/002/openapi.yaml"
check allow docs Edit "$root/CONTEXT.md"
check allow docs Edit "$root/docs/agents/codebase-map.md"
check allow docs Edit "$root/contracts/002-trader-orders-views/api-v1.md"
check allow docs Edit "$root/.serena/memories/backend/core.md"
check block docs Edit "$root/contracts/002-trader-orders-views/openapi.yaml"
check block docs Edit "$root/backend/mmx-domain/src/main/java/X.java"
check block docs Edit "$root/openspec/specs/x/spec.md"
check block frontend Bash "cd backend && echo x 2>err.log"
check block frontend Bash "cd frontend && cp x.ts ../backend/x.java"
check allow frontend Bash "cd frontend && npx ng test frontend --include='a.spec.ts' 2>&1 | tail -5"
# --- all roles ---
check block backend Bash "sed -i 's/- \\[ \\]/- [x]/' openspec/changes/c/tasks.md"
check allow backend Bash "cat openspec/changes/c/tasks.md"
check block backend Edit "$root/openspec/changes/c/tasks.md"
check block docs Edit "$root/openspec/changes/c/tasks.md"
check block "" Bash "ls"
check block bogus Bash "ls"
# malformed input fails closed
# --- a change's worktree (/orchestrate P0): paths resolve against the worktree, not the main checkout ---
mkdir -p "$root/.claude/worktrees"
wt="$(mktemp -d -p "$root/.claude/worktrees" hooktest.XXXXXX)"; trap 'rm -rf "$wt"' EXIT
git -C "$wt" init -q
check block frontend Edit "$wt/backend/mmx-domain/src/main/java/Foo.java"
check block frontend Bash "echo x > $wt/contracts/006/openapi.yaml"
check block backend Edit "$wt/openspec/changes/c/tasks.md"
check block docs Write "$wt/frontend/src/app/x.ts"
check allow frontend Edit "$wt/frontend/src/app/x.ts"
check allow docs Edit "$wt/docs/agents/codebase-map.md"
CWD="$wt" check block frontend Edit "backend/Foo.java"
CWD="$wt/frontend" check block frontend Bash "cp a.ts ../backend/b.ts"
CWD="$wt" check allow frontend Edit "frontend/src/app/x.ts"

code="$(CLAUDE_PROJECT_DIR="$root" "$hook" backend <<<'not json' >/dev/null 2>&1; echo $?)"
if [[ "$code" == 2 ]]; then pass=$((pass+1)); else fail=$((fail+1)); echo "FAIL malformed input -> exit $code"; fi

echo "guard-subagent: $pass passed, $fail failed"
[[ "$fail" == 0 ]]
