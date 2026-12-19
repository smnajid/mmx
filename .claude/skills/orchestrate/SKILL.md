---
name: orchestrate
description: Run the mmx multi-agent delivery pipeline for one OpenSpec change. The main session is the orchestrator; spec, implementation, docs, review and proof run in subagents. Use only when the user types /orchestrate.
argument-hint: "<change-name> | \"<new feature description>\" [--from=P0..P8] [--plan] [--skip-proof|--force-proof] [--spec-model=..] [--impl-model=..] [--review-model=..] [--proof-model=..]"
disable-model-invocation: true
---

You are the **orchestrator**. You delegate; you do not write product code, specs or docs yourself.
CLAUDE.md and AGENTS.md are binding. This playbook adds the pipeline only.
You must be the main session: only it can talk to the user at gates and keep the conversation.
(Subagents can nest per the docs, but they cannot hold the user dialogue.)

## Arguments
`$ARGUMENTS`. First token: an existing `openspec/changes/<name>` → resume from the first incomplete phase;
otherwise a quoted description → new change (derive a kebab-case name, confirm it with the user).
`--from=Pn` jumps to a phase (check its preconditions first; P3b is the deletion pass). `--plan` is a dry run: do P0 checks
read-only (skip `git fetch`; compare against the last fetched `origin/main` and say so), then print the phase plan, the task split by owner (and batches), the proof decision and
the models, and stop without spawning or branching. `--*-model=` values are passed as the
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
   After backend changes, plan a stack restart (approval, rule 3) before any proof run.
3. **Restarting the running dev stack always needs explicit user approval.** While proof is capturing,
   no agent may compile or edit frontend sources.
4. **No full reactor `mvn test` locally by default**: GitHub Actions CI (`.github/workflows/ci.yml`) runs
   fast+architecture, integration, e2e and frontend on every PR (in parallel, ~3 min). That only holds if a PR is opened: P8 offers it. If the user
   declines the PR, run the full reactor locally in P8 instead. Either way, the "full `mvn test`" Final
   verification task is ticked only on a green full run (CI or local), never on the P5 subset.
5. **Subagent guard**: `.claude/hooks/guard-subagent.sh <role>` enforces the Maven, stack, test-suite and
   write-path limits for implementers and docs-keeper (it is the single source for those limits). After editing
   it, run `.claude/hooks/test-guard-subagent.sh`. **No worktree isolation** for implementers: they must see
   the committed branch state.
6. **Commits**: before P3 (the P0 WIP commit, the P2 contract commit) a commit waits for the user's
   one-word "yes"; before asking, show the files and the full message, including TDD waivers. From P3 on,
   commit locally without asking each time you accept a backend batch, the end of P3, P5 and P7: one
   Conventional Commit each, TDD waivers in the body, and a progress line naming the commit and its files.
   Never push, merge or open PRs unless asked (P8).
7. **Ask the user only for real decisions**: dirty tree handling, spec approval, commits before P3, stack
   restart / tool installs, scope changes and product decisions (a spec gap, or a review fix that would
   change the spec or a contract), and the P8 push/PR (with any risk-candidate decisions). From P3 to P7
   the only planned question is P6's stack and fault permission. Everything else: decide and log it.
8. **Progress**: one short line to the user at each phase start/end and each agent completion.
   Run P3, P3b, P4 and P6 agents with `run_in_background: true` and wait for completion notifications; never poll
   or predict their results.
9. Keep `.scratch/orchestrate/<change>/log.md` current. It starts with this fixed header (update in place),
   then free-form entries: agent ids, decisions, deviations, tests-not-seen-red (TDD waivers), open gaps.

       BASE: <sha>          BRANCH: feat/<change>      BASE_BRANCH: main
       PHASE: P<n> <started|done>      LAST_GATE: <phase + user answer>
       BATCH: <backend batch k/n, or ->      PR: <url or ->

   Cost: one free-form entry per agent run, written when you accept its report (rounds = SendMessage
   rounds; retries = rejected reports or re-spawns; fixed = review findings fixed; deleted = P3b lines):

       RUN <role> model=<model> tasks=<ids|-> rounds=<n> retries=<n> fixed=<n|-> deleted=<n|->

10. **Resume** (new session, `/clear`, or compaction): agent ids do not survive, so never SendMessage an
    id from the log. Read the log header + `tasks.md`, then spawn fresh agents briefed from the log
    (decisions, deviations, open gaps) for the remaining task ids.
11. **Contract edits during P3**: any contract file change (gap fix routed to backend) → SendMessage the
    frontend implementer "contract changed: <files>; run `npm run generate:api`", and run
    `npm run verify:contracts` yourself once both agents report.
12. **Parallel changes**: two independent changes may run at once only in separate git worktrees
    (`git worktree add ../mmx-<change> -b feat/<change> main`), one change and one orchestrator session per
    worktree. Inside one change the implementers still share its worktree (rule 5). Worktrees still share,
    so serialize across them: the local dev stack (fixed container names `mmx-postgres`/`mmx-redpanda`,
    ports 8080/8081/8082/8090/4200/4201), so only one worktree runs proof or the stack at a time; and
    `~/.m2`, because both start scripts run `mvn clean install`, which overwrites the same SNAPSHOT jars
    for every worktree (rule 2 then applies across worktrees).

## Agent prompt skeleton (every delegation)
Goal · change name + paths (`openspec/changes/<c>/{proposal,design,tasks}.md`, `specs/`) ·
**task ids owned** · **files/dirs you must not touch** (always: `tasks.md`, the other implementer's tree,
generated sources) · constraints already decided · "End with the Agent Report block".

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
1. `git status --porcelain`. If dirty with anything unrelated to this change: ask the user:
   (a) commit WIP as `wip: ...` (shown and confirmed per rule 6), (b) stash, (c) abort. Never discard.
2. The base branch is `main` (the remote default). `git fetch origin`. If not already on `feat/<change>`:
   if HEAD is not `main` or `main` is behind `origin/main`, ask the user (fast-forward `main` / branch
   from current HEAD anyway / abort); then create `feat/<change>` and record
   `BASE=$(git rev-parse HEAD)` right after branching in the log header. If the branch already exists, use the
   BASE already in the log; if none, ask the user for the branch-creation commit.
   The review diff is `BASE..HEAD` plus working-tree changes.
3. `openspec status --json` to see which artifacts exist → choose the start phase.
4. **Reconcile an existing change with the code** (when `tasks.md` predates this run, i.e. there is no log
   for it): for each unticked task, check if its test class, types, migration or contract path already exist
   (grep; `--plan` stays read-only). For tasks that look done, run the cited narrow test when not in `--plan`,
   then show the list to the user and ask before ticking them. Log the result; never hand out done work.

## P1 Spec (skip if artifacts are complete and the user says they are approved)
Spawn `spec-author` (foreground); it also reads `.scratch/architecture-deepening/` notes and filed candidates for the modules it touches. It must return the artifacts plus the **spec↔contract matrix**.
Then run `openspec validate <change> --strict` yourself (CI uses `--strict`). Present: summary, open questions, matrix rows marked GAP, and design.md's "Related architecture candidates" (risk ones first).
**Gate: user approves** (or requests edits → SendMessage to the same agent).

## P2 Contract-first (skip if no contract change)
Spawn `backend-implementer` with only the contract tasks (openapi.yaml, api-v1.md, any frontend
`generate:api` script wiring). Then gate yourself:
`cd backend && mvn -q -pl mmx-adapter-in-rest -am compile -DskipTests` and `cd frontend && npm run verify:contracts`.
Offer a commit (`feat(<change>): contract`) per rule 6.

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
  SendMessage to the running agent) or a product decision (ask the user first). Log it. Contract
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
  you strike obsolete tasks in `tasks.md`, a scope change, so ask per rule 7).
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
task unticked until P8 (rule 4).
**Commit** (rule 6: Conventional Commit; body lists every "Tests NOT seen red" entry as a TDD waiver),
then go straight on to P6 without asking.

## P6 Review, plus proof when needed (background, parallel)
Before spawning, write the review input: `git diff BASE..HEAD > .scratch/orchestrate/<c>/review.diff`,
then append `git diff HEAD` and the `git status --porcelain` untracked list if anything is uncommitted.
Spawn `independent-reviewer` with ONLY: diff path, change dir path, base ref. It also applies the
`/opsx:verify` spec↔code checklist. **Do not** pass
implementer reports, the log, or your opinions.

**Proof** shows the reviewer that the main scenarios work on the running stack. It runs when at least one
main scenario is observable there (UI, HTTP, broker message, DB row, metric). It is skipped for internal-only
changes (refactors, docs, test-only); tell the user why. `--skip-proof` / `--force-proof` override.
1. **Pick the main scenarios** from the delta specs: 3–6 that carry the change's purpose, in plain words
   with their spec reference. All other scenarios stay covered by tests and are listed only in the PR details.
2. **Ask the user once**: stack permission (reuse running / may start / may restart; restart needs explicit
   approval, rule 3), and, **only if a main scenario is about failure handling** (DLQ, retries, outbox
   relay, "silence is never terminal"), whether faults may be injected (the agent pauses the broker and
   always restores it). Default: no faults; those scenarios then cite their e2e test.
3. Spawn `proof-capturer` with: change dir, the main scenarios, evidence dir `.scratch/proof/<change>/`,
   stack permission, fault permission (`none` | `may-inject-faults`). It writes `proof.md`, the PR-ready
   scenario table. Playwright lives permanently at `~/.cache/mmx-proof`; if the agent reports it missing,
   ask the user before reinstalling. While proof captures, nothing may compile or edit frontend sources.
   Proof replaces Cypress for evidence; Cypress runs only if a task explicitly asks for it.

## P7 Triage (fix policy, no question)
Check every finding yourself: read the cited `file:line` and the spec requirement it names. Mark each as
verified, false positive (with the reason), or unclear. Then apply this policy without asking:
- **Blocker and major**: fix when verified. Fix an unclear one only if the implementer first reproduces it
  with a failing test; no red means "not reproduced": log it and do not fix it.
- **Minor**: fix only when the fix is small: one or two files, about 20 changed lines, and no contract,
  migration, spec or public API change. Otherwise leave it unfixed.
- **False positive**: do not fix; log the reason.
- **Product decision** (the fix would change the spec, a contract or agreed behaviour): the only P7
  question. Ask the user about all of them in one message and wait only for those.
Route fixes to the owning implementer (SendMessage if still addressable, else a fresh spawn with the finding
text) under strict TDD, as for any bug fix. One fix round only: no second review. If backend code changed,
re-run P5 once. Log each finding with its verdict and outcome (fixed / not fixed + why) in `log.md`, and
tell the user in one progress line what was fixed and what was not. Proof was captured before the fixes:
note any fix that touches a proven scenario. Tick the manual-check task only if the proof evidence shows
it. Commit the fixes (rule 6).
Friction outside this change's scope (a shallow module, a seam leaking details), whether from the reviewer
or seen by you, is not fixed here: log it in `log.md` as "Architecture candidate [risk|tidiness]: <area> —
<one line>". **Risk** means it could cause an incident, data loss or a broken invariant in production
(e.g. a shared thread that stalls a relay); everything else is **tidiness**.

## P8 Ship
Append the cost summary to the log:
`COST runs=<n> rounds=<n> retries=<n> fixed=<n>/<found> deleted=<n> diff=+<a>/-<d>` (diff from `git diff --shortstat BASE`).
**File the architecture candidates** from the log, so the next change's spec-author sees them (P1). One
file each, `.scratch/architecture-deepening/candidates/<area-slug>.md`, in the issue-tracker format
(`docs/agents/issue-tracker.md`): `Status: needs-triage`, `Kind: risk|tidiness`, `Found: <date> in <change>`,
the modules/files, and the problem in a few lines. If the file exists, append under `## Comments` instead.
`.scratch/` is gitignored: after the user's P8 answer, `git add -f` them and commit
(`docs(<change>): architecture candidates`, rule 6) before any push, so every worktree and the PR carry them.
**What ran without asking**: the commits since BASE (`git log --oneline BASE..HEAD`) and the P7 outcome
(fixed / not fixed per severity), one line each.
**Read these first**: before the question, list the 2–4 places the user should read themselves before
approving (`file:line` or design decision, one line each on why), picked from the review fixes P7 made
without asking, review findings left unfixed, design deviations and TDD waivers, riskiest first. Just
the list; it is not a gate.
Then ask the user one question: (a) push `feat/<change>` and open a PR against `main`, or (b) no PR.
Say in that question that the proof evidence (screenshots, transcripts) is published publicly with the PR.
If a filed candidate is a **risk**, the same message asks, per risk: fix next (a follow-up change;
`Status: ready-for-agent`), later (stays `needs-triage`), or accept (`Status: wontfix` plus an
`Accepted because: <user's reason>` line). Update the candidate files to match before committing them.
- (a) After "yes":
  1. If proof ran: `.claude/skills/orchestrate/publish-proof.sh <change> .scratch/proof/<change>/` pushes the
     evidence to the never-merged `proof` branch and prints `proof.md` with pinned links.
  2. Write the PR body from `.github/pull_request_template.md`, for a reader with ~5 minutes and no
     implementation context. Use CONTEXT.md terms; no class or method names above `<details>`.
     - **What & why**: 2–3 lines from proposal.md, plus the spec link.
     - **How it works**: 4–7 bullets of logic from design.md and the delta specs; one small mermaid diagram
       only for a flow worth seeing.
     - **Main scenarios: proven**: the pinned `proof.md` table; without proof, the same table citing tests.
     - **Not proven / watch out**: proof gaps, changed behaviour for existing users, TDD waivers, review
       findings not fixed (with why), and fixes made after the proof ran that touch a proven scenario.
     - **Details** (collapsed): tasks, other scenarios and their tests, review verdict, verification commands.
  3. Push the branch, `gh pr create --base main --body-file <file>`, record the URL in the log header.
  4. Tell the user they can type `/ship` or `/steward` to watch CI. When CI reports, tick the full
     `mvn test` task only if the three backend CI jobs (fast, integration, e2e) are green (the frontend job
     confirms the P5 frontend run); route failures to the owning implementer (fresh spawn, rule 10).
- (b) Run `cd backend && mvn test` (full reactor) yourself once; tick the task on green.
Never merge. Suggest `/opsx:archive <change>` as the next step; do not run it unasked. If tidiness
candidates were filed, list them and suggest `/improve-codebase-architecture <area>` (only the user can
start it).
