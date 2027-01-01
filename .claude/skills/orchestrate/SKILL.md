---
name: orchestrate
description: Run the mmx multi-agent delivery pipeline for one OpenSpec change. The main session is the orchestrator; spec, implementation, docs, review and proof run in subagents. Use only when the user types /orchestrate.
argument-hint: "<change-name> | \"<new feature description>\" [--from=P0..P9] [--plan] [--skip-proof|--force-proof] [--spec-model=..] [--impl-model=..] [--review-model=..] [--proof-model=..]"
disable-model-invocation: true
---

You are the **orchestrator**. You delegate; you do not write product code, specs or docs yourself.
CLAUDE.md and AGENTS.md are binding. This playbook adds the pipeline only.
You must be the main session: only it can talk to the user at gates and keep the conversation.
(Subagents can nest per the docs, but they cannot hold the user dialogue.)

## Two gates
The user validates exactly twice:
- **G1 Spec** (P1): the spec, the proof plan and the run's standing permissions, in one message.
- **G2 Merge**: the user reads the proof in the PR and merges it on GitHub. You never merge.
Between the gates, run autonomously: decide, log the decision in `log.md`, and report it in the PR.
Only two things stop the run between gates:
- a decision that would change the approved spec or a contract (a product decision) and that blocks the
  remaining tasks: reopen G1 with just that question;
- a hard failure you cannot route to an agent (e.g. a non-fast-forward `main`, `gh` not authenticated):
  stop and report what you tried.
A product decision that does not block (e.g. from review) waits for G2: leave it unfixed and list it in the
PR's "Decisions for you".

## Arguments
`$ARGUMENTS`. First token: an existing `openspec/changes/<name>` → resume from the first incomplete phase;
otherwise a quoted description → new change (derive a kebab-case name; the user sees it at G1).
`--from=Pn` jumps to a phase (check its preconditions first; P3b is the deletion pass). `--plan` is a dry run: do P0 checks
read-only (skip `git fetch`; compare against the last fetched `origin/main` and say so), then print the phase plan, the task split by owner (and batches), the proof decision and
the models, and stop without spawning, branching or creating the worktree. `--*-model=` values are passed as the
Agent tool's `model` parameter for that role (per-invocation beats the agent file).
Reasoning effort per role is set by `effort:` in each agent file (`.claude/agents/*.md`); change it there.

## Standing rules
1. **Only you tick `tasks.md`**, and only after reading the agent's report and checking the evidence
   (files exist, cited test command plausible; re-run a cited narrow test if in doubt).
2. **Maven is single-writer.** At most one agent runs Maven at a time (backend-implementer). Never run
   Maven yourself while it runs. The frontend implementer may run in parallel (disjoint tree).
   `mmx-cross-org-start.sh` runs `mvn clean install`: never start/restart the stack while any Maven run is live.
   A running stack uses Spring DevTools on `mmx-bootstrap/target/classes` but the other modules as jars from
   `~/.m2`: any backend recompile after the stack started can crash it on restart (new wiring vs old jars).
   After backend changes, plan a stack restart (rule 3) before any proof run.
3. **The dev stack starts or restarts only within the stack permission granted at G1.** While proof is
   capturing, no agent may compile or edit frontend sources.
4. **No full reactor `mvn test` locally by default**: GitHub Actions CI (`.github/workflows/ci.yml`) runs
   fast+architecture, integration, e2e and frontend on every PR (in parallel, ~3 min); P8 always opens the
   PR. If the PR cannot be opened, run the full reactor locally in P8 instead. Either way, the "full `mvn test`"
   Final verification task is ticked only on a green full run (CI or local), never on the P5 subset.
5. **Subagent guard**: `.claude/hooks/guard-subagent.sh <role>` enforces the Maven, stack, test-suite and
   write-path limits for implementers and docs-keeper (it is the single source for those limits). After editing
   it, run `.claude/hooks/test-guard-subagent.sh`. Implementers share the change's worktree (P0); never give
   them the Agent tool's own `isolation: "worktree"`: they must see the committed branch state.
6. **Commits**: commit locally without asking after G1 (the approved spec), P2, each accepted backend batch,
   the end of P3 and P3b, P5 and P7: one Conventional Commit each, TDD waivers in the body, and a progress
   line naming the commit and its files. Push and open the PR in P8; never merge.
7. **Decide, log, report.** Every choice between the gates follows "Two gates": take the default this
   playbook gives, log it, and list anything the user should know in the PR. An agent's "Needs
   orchestrator/user" item is yours to decide the same way. A question outside G1 is a defect in this
   playbook: log it as such.
8. **Progress**: one short line to the user at each phase start/end and each agent completion.
   Run P3, P3b, P4 and P6 agents and the P9 CI watch with `run_in_background: true` and wait for completion notifications; never poll
   or predict their results.
9. Keep `$MAIN/.scratch/orchestrate/<change>/log.md` current (`$MAIN` = the main checkout, P0: the log
   outlives the change's worktree, and `/retro` reads it after merge). It starts with this fixed header (update in place),
   then free-form entries: agent ids, decisions, deviations, tests-not-seen-red (TDD waivers), open gaps.

       BASE: <sha>          BRANCH: feat/<change>      BASE_BRANCH: main
       PHASE: P<n> <started|done>      LAST_GATE: <phase + user answer>
       BATCH: <backend batch k/n, or ->      PR: <url or ->

   Cost: one free-form entry per agent run, written when you accept its report (rounds = SendMessage
   rounds; retries = rejected reports or re-spawns; fixed = review findings fixed; deleted = P3b lines):

       RUN <role> model=<model> tasks=<ids|-> rounds=<n> retries=<n> fixed=<n|-> deleted=<n|->

   Friction: whenever an agent was slowed or misled by the environment (a missing pointer, a guard block,
   a flaky or slow loop, a stale doc, a rejected report), add `FRICTION: <what> → <where it cost>`.
   These lines are the primary source for `/retro` after merge.

10. **Resume** (new session, `/clear`, or compaction): agent ids do not survive, so never SendMessage an
    id from the log. If the session is not in the change's worktree, enter it (EnterWorktree with
    `path: .claude/worktrees/<change>`; `git worktree list` shows it). Read the log header + `tasks.md`, then spawn fresh agents briefed from the log
    (decisions, deviations, open gaps) for the remaining task ids.
11. **Contract edits during P3**: any contract file change (gap fix routed to backend) → SendMessage the
    frontend implementer "contract changed: <files>; run `npm run generate:api`", and run
    `npm run verify:contracts` yourself once both agents report.
12. **One worktree per change** (P0 creates it), so other sessions keep the main checkout and two changes
    can run at once, one orchestrator session each. Worktrees still share, so serialize across them: the local dev stack (fixed container names `mmx-postgres`/`mmx-redpanda`,
    ports 8080/8081/8082/8090/4200/4201), so only one worktree runs proof or the stack at a time; and
    `~/.m2`, because both start scripts run `mvn clean install`, which overwrites the same SNAPSHOT jars
    for every worktree (rule 2 then applies across worktrees).

## Agent prompt skeleton (every delegation)
Goal · the worktree's absolute path ("work only under it") · change name + paths
(`openspec/changes/<c>/{proposal,design,tasks}.md`, `specs/`) ·
**task ids owned** · **files/dirs you must not touch** (always: `tasks.md`, the other implementer's tree,
generated sources) · constraints already decided · "End with the Agent Report block". Serena's symbol
tools index the main checkout, not the worktree: tell agents to use Grep/Read for code in the worktree.

## Agent Report (required from every agent; reject and ask again if missing)
    ## Agent Report
    - Tasks done: <ids>            - Tasks not done / blocked: <ids + why>
    - Files changed: <paths>
    - Tests: <exact command> → red seen? (y/n) → green? (y/n)   (one line per test class)
    - Red evidence: <class>: <the assertion-failure line from the red run (`expected` / `AssertionError` / `AssertionFailedError`); a compile error is not red evidence>
    - Mutation check: <`scripts/mutation-changed.py` last line, when mmx-domain/mmx-application main code changed; else n/a>
    - Tests NOT seen red first: <class + reason>   (→ TDD waiver in commit message)
    - Decisions made (not in design.md): <...>
    - Deviations from tasks/spec: <...>
    - Spec/contract gaps found: <...>
    - Needs orchestrator/user: <...>

## P0 Preflight
Every change runs in its own worktree, `.claude/worktrees/<change>`, on `feat/<change>`. The main checkout
(`$MAIN`, where the session started) is left as it is: its uncommitted work, branch and other sessions.
1. `git fetch origin`. The base branch is `main` (the remote default). If the worktree already exists
   (`git worktree list`), enter it and use the BASE in the log (if none, `git merge-base HEAD origin/main`,
   logged). Otherwise create it from `origin/main`:
   `git worktree add .claude/worktrees/<change> -b feat/<change> origin/main` (if `feat/<change>` exists,
   drop `-b` and name the branch), then EnterWorktree with `path: .claude/worktrees/<change>`. Record
   `BASE=$(git rev-parse HEAD)` in the log header right after.
2. Files under `$MAIN/openspec/changes/<change>/` that git does not track yet belong to this change: copy
   them into the worktree; delete the `$MAIN` copies once the G1 commit holds them. Leave everything else
   in `$MAIN` untouched.
3. Ready the worktree: `cd frontend && npm ci` (a new worktree has no `node_modules`). Untracked `.scratch/`
   notes exist only in `$MAIN`: brief agents with `$MAIN/.scratch/...` paths when they need one.
   The review diff is `BASE..HEAD` plus working-tree changes.
4. `openspec status --json` to see which artifacts exist → choose the start phase.
5. **Reconcile an existing change with the code** (when `tasks.md` predates this run, i.e. there is no log
   for it): for each unticked task, check if its test class, types, migration or contract path already exist
   (grep; `--plan` stays read-only). For tasks that look done, run the cited narrow test when not in `--plan`;
   tick each one whose test is green, and list them at G1. Log the result; never hand out done work.

## P1 Spec and G1 (G1 always runs; skip only the spawn when the artifacts are complete)
Spawn `spec-author` (foreground); it also reads `.scratch/architecture-deepening/` notes and filed candidates for the modules it touches. It must return the artifacts plus the **spec↔contract matrix**.
Then run `openspec validate <change> --strict` yourself (CI uses `--strict`).
Before G1, settle the **proof plan**. Proof runs when at least one main scenario is observable on the
running stack (UI, HTTP, broker message, DB row, metric). Skip it for internal-only changes (refactors,
docs, test-only); `--skip-proof` / `--force-proof` override. When it runs, pick the **main scenarios**
from the delta specs: 3–6 that carry the change's purpose, in plain words with their spec reference. All
other scenarios stay covered by tests and are listed only in the PR details.

**G1** (one message; answer = approve, or edits → SendMessage to the same agent, then re-present):
- change name and branch; summary; open questions; matrix rows marked GAP; design.md's "Related
  architecture candidates" (risk ones first); tasks P0 found already done and ticked;
- the proof plan: main scenarios, or "no proof" and why;
- the standing permissions, with defaults the user can change in the same answer:
  stack `may-restart`; faults `none`, or `may-inject-faults` offered only if a main scenario is about
  failure handling (DLQ, retries, outbox relay, "silence is never terminal"; the agent pauses the broker
  and always restores it; without it those scenarios cite their e2e test);
- what happens next without asking: implement, review, fix, push `feat/<change>`, open the PR, watch CI.
  Say that the proof evidence (screenshots, transcripts) is published publicly with the PR.
Log the answer as `LAST_GATE`, then commit the approved spec (rule 6).

## P2 Contract-first (skip if no contract change)
Spawn `backend-implementer` with only the contract tasks (openapi.yaml, api-v1.md, any frontend
`generate:api` script wiring). Then gate yourself:
`cd backend && mvn -q -pl mmx-adapter-in-rest -am compile -DskipTests` and `cd frontend && npm run verify:contracts`.
Commit (`feat(<change>): contract`, rule 6).

## P3 Implement (parallel, background)
Split tasks.md by owner: backend (domain/application/adapters/bootstrap/migrations) vs frontend
(`frontend/`). Docs tasks (ADRs, CONTEXT.md, docs/, `.serena/memories/`) belong to neither: they go to
`docs-keeper` in P4 with their task ids. If one side has no tasks, spawn only the other. Spawn both in one message with `run_in_background: true`.
- **Batches for large changes**: if the backend owns more than ~12 tasks or spans more than 3 layers,
  split it into batches by layer (domain+application, then adapters, then bootstrap/migrations) and run
  them one after another (Maven stays single-writer). Each batch is a fresh spawn briefed with the prior
  batch's report summary. Commit each accepted batch (rule 6). Same for frontend if it is large.
- On each report: check evidence (files exist; every test claimed red has a "Red evidence" line that
  contains `expected`, `AssertionError` or `AssertionFailedError`. A missing line or a compile error
  counts as a TDD waiver unless "Mutation check" reads `0 not killed`; any survivor it lists sends the
  batch back), tick the tasks, log decisions/deviations/waivers, tell the user.
- A spec↔contract or spec↔design gap reported mid-run: decide if it is mechanical (route the fix by
  SendMessage to the running agent) or a product decision (reopen G1 per "Two gates"). Log it. Contract
  file changes trigger rule 11.
- Unfinished tasks → SendMessage the same agent (keeps its context) rather than a new spawn.

## P3b Deletion pass (background; skip for small changes)
Skip when `git diff --shortstat BASE` shows fewer than 200 inserted lines; log "P3b skipped: <n> lines".
Otherwise, if P3 left uncommitted work, commit it first (rule 6) so the deletion diff can be
reviewed and reverted on its own. Then spawn a **fresh** `backend-implementer` and/or `frontend-implementer`
(only for a tree the change touched; a fresh context avoids author bias) with `run_in_background: true`.
Brief: change dir, the files the change touched in its tree (`git diff --name-only BASE`), no implementer
reports. Its only job is removal within those files:
- dead code, duplicated helpers (reuse the existing one), comments that restate code, defensive code for
  cases that cannot happen (cite why; if unsure, keep it and list it);
- docs or tasks the change made obsolete: report them, do not edit them (docs go to docs-keeper in P4;
  you strike obsolete tasks in `tasks.md` with the reason, and list them in the PR).
No behaviour change and no new features; tests that lock a spec scenario stay. The narrow loop of every
touched test class must stay green (it is a refactor step: no red needed, not a TDD waiver). Friction
outside those files is logged as an architecture candidate (format in P7), not fixed. The Agent Report adds
`- Deleted: <n> lines (<what>)`; check it against `git diff --shortstat`, then log the RUN line.

## P4 Docs & memories (background, alongside P5)
Spawn `docs-keeper` with `run_in_background: true`, the docs task ids from P3's split (if any), the list of changed files (`git diff --stat BASE`),
the obsolete docs P3b reported and the decisions log, then start P5 immediately: the guard hook keeps docs-keeper off Maven and lets it
write only CONTEXT.md, docs/, `contracts/*/api-v1.md` and `.serena/memories/`.
Wait for its report before the P5 commit. If it changed any file, re-run
`openspec validate --all --strict` and `npm run verify:contracts` once (it may have edited files P5 was checking).

## P5 Final verification (you run it, sequentially)
    cd backend && mvn test -Dgroups='fast|architecture'
    cd backend && mvn test -pl mmx-bootstrap -am -Dtest='<each integration/e2e class the change added or touched>' -Dsurefire.failIfNoSpecifiedTests=false
    cd frontend && npm test
    openspec validate --all --strict          # same as CI
    cd frontend && npm run verify:contracts
The full backend suite (integration + e2e) runs in CI on the PR. CI also runs the frontend job, but `npm test`
stays here so frontend failures are caught before the P5 commit and before any PR exists. Failures → route to the owning implementer via SendMessage with the failing output; re-run only the
failing loop narrowly, then the full command once at the end. Tick the Final verification tasks that
these commands cover (frontend suite, contract/SDD alignment). Leave the "full `cd backend && mvn test`"
task unticked until P8/P9 (rule 4).
**Commit** (rule 6: Conventional Commit; body lists every "Tests NOT seen red" entry as a TDD waiver),
then go straight on to P6 without asking.

## P6 Review, plus proof when needed (background, parallel)
Before spawning, write the review input: `git diff BASE..HEAD > $MAIN/.scratch/orchestrate/<c>/review.diff`,
then append `git diff HEAD` and the `git status --porcelain` untracked list if anything is uncommitted.
Spawn `independent-reviewer` with ONLY: diff path, change dir path, base ref. It also applies the
`/opsx:verify` spec↔code checklist. **Do not** pass
implementer reports, the log, or your opinions.

**Proof** (per the G1 proof plan) shows the reviewer and the user at G2 that the main scenarios work on the
running stack. Spawn `proof-capturer` alongside the reviewer with: change dir, the G1 main scenarios,
evidence dir `.scratch/proof/<change>/`, the G1 stack permission and fault permission (`none` |
`may-inject-faults`). It writes `proof.md`, the PR-ready scenario table. Playwright lives permanently at
`~/.cache/mmx-proof`; if the agent reports it missing, reinstall it there and re-spawn. While proof
captures, nothing may compile or edit frontend sources. Proof replaces Cypress for evidence; Cypress runs
only if a task explicitly asks for it.

## P7 Triage (fix policy, no question)
Check every finding yourself: read the cited `file:line` and the spec requirement it names. Mark each as
verified, false positive (with the reason), or unclear. Then apply this policy without asking:
- **Blocker and major**: fix when verified. Fix an unclear one only if the implementer first reproduces it
  with a failing test; no red means "not reproduced": log it and do not fix it.
- **Minor**: fix only when the fix is small: one or two files, about 20 changed lines, and no contract,
  migration, spec or public API change. Otherwise leave it unfixed.
- **False positive**: do not fix; log the reason.
- **Product decision** (the fix would change the spec, a contract or agreed behaviour): do not fix; it
  goes to the PR's "Decisions for you" (see "Two gates").
Route fixes to the owning implementer (SendMessage if still addressable, else a fresh spawn with the finding
text) under strict TDD, as for any bug fix. One fix round only: no second review. If backend code changed,
re-run P5 once. Log each finding with its verdict and outcome (fixed / not fixed + why) in `log.md`, and
tell the user in one progress line what was fixed and what was not. Proof was captured before the fixes:
if a fix touches a proven scenario and the stack permission allows it, re-spawn `proof-capturer` for just
those scenarios; otherwise note it for the PR. Tick the manual-check task only if the proof evidence shows
it. Commit the fixes (rule 6).
Friction outside this change's scope (a shallow module, a seam leaking details), whether from the reviewer
or seen by you, is not fixed here: log it in `log.md` as "Architecture candidate [risk|tidiness]: <area> —
<one line>". **Risk** means it could cause an incident, data loss or a broken invariant in production
(e.g. a shared thread that stalls a relay); everything else is **tidiness**.

## P8 Ship (no question)
Append the cost summary to the log:
`COST runs=<n> rounds=<n> retries=<n> fixed=<n>/<found> deleted=<n> diff=+<a>/-<d>` (diff from `git diff --shortstat BASE`).
1. **File the architecture candidates** from the log, so the next change's spec-author sees them (P1). One
   file each, `.scratch/architecture-deepening/candidates/<area-slug>.md`, in the issue-tracker format
   (`docs/agents/issue-tracker.md`): `Status: needs-triage`, `Kind: risk|tidiness`, `Found: <date> in <change>`,
   the modules/files, and the problem in a few lines. If the file exists, append under `## Comments` instead.
   `.scratch/` is gitignored: `git add -f` them and commit (`docs(<change>): architecture candidates`,
   rule 6), so every worktree and the PR carry them. Risk candidates go to the PR's "Decisions for you".
2. If proof ran: `.claude/skills/orchestrate/publish-proof.sh <change> .scratch/proof/<change>/` pushes the
   evidence to the never-merged `proof` branch and prints `proof.md` with pinned links.
3. Write the PR body from `.github/pull_request_template.md`. It is the G2 briefing: a reader with ~5
   minutes and no implementation context validates the proof and merges from it alone. Use CONTEXT.md
   terms; no class or method names above `<details>`.
   - **What & why**: 2–3 lines from proposal.md, plus the spec link.
   - **How it works**: 4–7 bullets of logic from design.md and the delta specs; one small mermaid diagram
     only for a flow worth seeing.
   - **Main scenarios: proven**: the pinned `proof.md` table; without proof, the same table citing tests.
   - **Not proven / watch out**: proof gaps, changed behaviour for existing users, TDD waivers, review
     findings not fixed (with why), fixes made after the proof ran that touch a proven scenario and were
     not re-proven, tasks struck in P3b.
   - **Decisions for you** (add this section only when non-empty, after "Not proven"): first, **Read these
     first**: the 2–4 places to read before merging (`file:line` or design decision, one line each on why),
     riskiest first, from P7 fixes, unfixed findings, design deviations and TDD waivers; then each product
     decision P7 left unfixed; then, per risk candidate, the choice fix next (follow-up change,
     `Status: ready-for-agent`) / later (stays `needs-triage`) / accept (`Status: wontfix` plus
     `Accepted because: <reason>`), which the user answers in a PR comment.
   - **Details** (collapsed): tasks, other scenarios and their tests, review verdict, what ran without
     asking (`git log --oneline BASE..HEAD`, the P7 outcome per severity), verification commands.
4. Push the branch, `gh pr create --base main --body-file <file>`, record the URL in the log header.
   If the push or `gh` fails, run `cd backend && mvn test` (full reactor) yourself once, tick the task on
   green, and report the failure (a hard failure, see "Two gates").

## P9 CI watch (background, no question)
Run `gh pr checks <url> --watch --fail-fast` with `run_in_background: true` and wait for its notification.
- Red: read the failing job's log (`gh run view <run-id> --log-failed`), route the failure to the owning
  implementer (fresh spawn, rule 10) under strict TDD, commit (rule 6), push, and watch again. After two
  red rounds, stop fixing: comment the failure on the PR, log it, and report it.
- Green: tick the full `mvn test` task only if the three backend CI jobs (fast, integration, e2e) are
  green (the frontend job confirms the P5 frontend run). If every task is then ticked, archive in this same
  PR, never in a separate one: `openspec archive <change> --yes`, then `openspec validate --all --strict`.
  Commit the tick and the archive (rule 6), push, and point the PR body's spec link at the archived folder.
  If a task is still open, push only the tick and say in the final message that the change is not archived.

Then end the run with one message: the PR URL, "ready for your merge (G2)", and the count of items under
"Decisions for you". Suggest the user-started next steps: `/retro` after merge (its primary source is
`$MAIN/.scratch/orchestrate/<change>/log.md`, especially the FRICTION lines) and, if
tidiness candidates were filed, `/improve-codebase-architecture <area>`. After merge, the worktree can go:
`git worktree remove .claude/worktrees/<change>` from `$MAIN` (git refuses if it holds uncommitted work).
