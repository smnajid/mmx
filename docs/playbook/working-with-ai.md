# Working with AI agents

How the work is set up so that agents produce reliable results. The rules don't depend on a
particular tool. The examples use Claude Code (skills, subagents, hooks) because MMX does.

1. [Context: what the agent reads](#1-context-what-the-agent-reads)
2. [Skills: reusable workflows](#2-skills-reusable-workflows)
3. [Planning in proportion to size](#3-planning-in-proportion-to-size)
4. [Multi-agent delivery](#4-multi-agent-delivery)
5. [Guardrails](#5-guardrails)
6. [Evidence, review and the PR](#6-evidence-review-and-the-pr)
7. [Environment](#7-environment)

---

## 1. Context: what the agent reads

### 1.1 Two instruction files: binding rules, and orientation

- **Rule.** Put binding, tool-agnostic rules in `AGENTS.md`: spec parity, TDD, the test loop map,
  how to explore. Make the tool's own entry file (`CLAUDE.md`) import it, and add only
  orientation: what the system is, the big-picture layout, commands, gotchas.
- **Why.** Several tools read `AGENTS.md`, so the rules exist only once. The entry file stays
  short enough to be read in full in every session.
- **In MMX.** `CLAUDE.md` starts with `@AGENTS.md` and "The rules in AGENTS.md above are binding.
  This file adds orientation only."
- **Adapt.** Keep the split even with a single tool: the rules change rarely, the orientation
  changes often.

### 1.2 Write only what an agent can't work out itself

- **Rule.** Every line in the entry file must save the agent real work or prevent a real mistake.
  Delete lines it could rebuild by reading the code (plain script lists, package roots). Keep a
  "Gotchas" section for traps.
- **Why.** Context is attention. A long file gets skimmed, and the important rule gets lost.
- **In MMX.** Commit "trim derivable lines from CLAUDE.md". Example gotchas: client-role Spring
  tests must not activate the `rest-test` profile; in those tests, disable the outbox relays or
  they race the database reset; "don't fix the `oncall`/`ON_CALL` drift".
- **Adapt.** When an agent makes the same mistake twice, add a gotcha. When a line has prevented
  nothing for months, cut it.

### 1.3 A required reading order

- **Rule.** Tell agents what to read before exploring: glossary, codebase map, memories, then
  contracts, specs and ADRs as needed.
- **Why.** Without it, every session explores the tree from scratch, uses up context, and
  rediscovers (or misses) the same facts.
- **In MMX.** AGENTS.md: "Agents MUST read CONTEXT.md and codebase-map.md before broad codebase
  exploration." `docs/agents/codebase-map.md` opens with a numbered reading order.

### 1.4 A codebase map separate from the glossary

- **Rule.** One file says what words mean (the glossary). Another says where things live:
  modules, controllers, migrations, routes, contract folders, generated output.
- **Why.** If you mix them, both go stale. The map changes with refactors; the glossary changes
  with the business.
- **In MMX.** `docs/agents/codebase-map.md`. It also records known gaps, such as an endpoint that
  has no contract yet.

### 1.5 Memories as a small graph

- **Rule.** Agent memories start from one root note that points to topic notes, and each pointer
  says when to read the note. Store only stable, non-obvious facts that are costly to rediscover.
  Don't store one-off task notes, general framework knowledge, or facts likely to change soon.
- **Why.** A memory dump never gets read. A memory with a root and a bar for entry does.
- **In MMX.** `.serena/memories/`: `core` points to `backend/core`, `frontend/core`,
  `conventions`, `task_completion` and others. The rules are in `memory_maintenance.md`.
  AGENTS.md requires a memory update whenever a non-obvious gotcha is resolved.
- **Adapt.** This works with any memory system; plain files in the repo travel best. Review the
  memories when you review the entry file.

### 1.6 Every doc is living or a snapshot

- **Rule.** A living doc changes in the same commit as the code that would make it wrong. A
  snapshot (a generated overview, a finished plan) is dated, moved to `docs/archive/`, and starts
  with one line saying it is not maintained and where the current truth lives.
- **Why.** Agents trust what they read. A confident, detailed doc that was last touched before
  the last big feature is slop: it misleads more than an empty folder. Patching it rarely works;
  archiving it is honest.
- **In MMX.** A 1,037-line generated architecture blueprint and a completed migration plan moved
  to `docs/archive/`. The convention is written in the "Docs lifecycle" note of
  `docs/agents/codebase-map.md`.
- **Adapt.** Before trusting a doc, compare its last commit date with the commits for the area it
  describes (`git log -1 -- <doc>` against `git log -- <code path>`).

### 1.7 Check that instruction files name only paths that exist

- **Rule.** A small CI step checks every repo path named in the files agents treat as
  instructions (agent files, rule files, glossary, maps, memories) against git, not the local disk.
  Intentional historical mentions carry an explicit opt-out marker.
- **Why.** A dead path in an instruction file sends every later agent the wrong way, and checking
  is cheap and mechanical, so it passes the "gate only what is cheap to check" test
  ([engineering §6.4](engineering-practices.md#64-enforce-in-proportion-to-the-cost-of-failure)).
  Keep it quiet: only check tokens that clearly look like paths, because a noisy gate gets ignored.
- **In MMX.** `scripts/check-doc-refs.sh` with its table test `scripts/test-check-doc-refs.sh`,
  run in the `fast` CI job; `<!-- refcheck:ignore -->` marks historical lines.
- **Adapt.** An existence check can't see staleness. Duplicate copies left after a tool migration
  pass it, so pick one canonical location and delete the rest. (MMX had drifted copies of the `tdd`
  skill under `.cursor/` and `.agents/`; the `.cursor/` one was deleted on 2026-12-15, and
  `.claude/skills/tdd` is a symlink to `.agents/skills/tdd`.)

### 1.8 Symbol-aware tools for large codebases (optional)

- **Rule.** Give agents language-server tools (find symbol, find references) for "where is X
  used?" questions.
- **Why.** Grep on common names returns noise; references are exact.
- **In MMX.** The Serena MCP server (`.mcp.json`).
- **Adapt.** Worth it in a typed language once you have a few hundred files.

---

## 2. Skills: reusable workflows

### 2.1 Workflows as versioned skills in the repo

- **Rule.** Write recurring workflows as skills checked into the repo: TDD, grilling, domain
  modeling, spec changes, running the app, review. Pin external skills by source and content hash.
- **Why.** A skill is a prompt you improve once and reuse. In git, it is reviewed and versioned
  like code.
- **In MMX.** `.claude/skills/`: the OpenSpec skills, `tdd`, `grilling`, `domain-modeling`,
  `wayfinder`, `to-spec`, `to-tickets`, `code-review`, `improve-codebase-architecture`,
  `orchestrate`, `run-mmx`. `skills-lock.json` pins the external ones with hashes.

### 2.2 Project skills for local know-how, global skills for the rest

- **Rule.** A skill that names repo paths, scripts or ports belongs to the project. A generic
  skill (TDD, debugging) belongs to your personal set.
- **In MMX.** `run-mmx` says which stack to start for which change and which health URLs to
  check. It also warns that a stack started before the last backend commit is stale, to never
  launch while Maven is running, and to stop only what you started.

### 2.3 Adopt skills by use, not by popularity

- **Rule.** Try a skill on a real task before you install it for good.
- **Why.** A long list of untried skills is noise, and overlapping skills give conflicting
  instructions.
- **In MMX.** Two curation backlogs listed dozens of community skills ranked by install count;
  nearly all stayed unchecked, and both were deleted on 2026-12-15. The skills in daily use came
  out of real tasks.

### 2.4 The human starts the heavy workflows

- **Rule.** Mark expensive or multi-agent skills so the model can't start them on its own.
- **In MMX.** `disable-model-invocation: true` on `orchestrate`, `wayfinder`, `to-spec`,
  `to-tickets` and `improve-codebase-architecture`.

---

## 3. Planning in proportion to size

| Size of the work | Tool | Output |
|---|---|---|
| A bug or a small behavior | TDD directly (`tdd`) | A test and a fix in one commit |
| A feature you can describe | Grill the idea (`grilling`, `grill-with-docs`), then a spec change (`/opsx:propose`) | Proposal, design, delta specs, tasks |
| An idea too big or too unclear for one session | A wayfinder map of decision tickets | Locked decisions and ADRs, then spec changes |
| A structural problem | An architecture pass (`improve-codebase-architecture`) | Ranked deepening candidates, grilled one at a time |

- **Enforcement.** A prompt, not a gate. In MMX the table is in `AGENTS.md`, so agents suggest
  the heavier path when a change looks big, and the user decides. Nothing blocks a change that
  skipped planning: the default stays "just do it with TDD", so small changes cost nothing extra.
  Add a gate (for example a CI check that fails when contracts or migrations change without a spec
  change) only if material changes actually start slipping through. See
  [engineering §6.4](engineering-practices.md#64-enforce-in-proportion-to-the-cost-of-failure).

### 3.1 Grilling: an interview that walks the decision tree

- **Rule.** Before building, let the agent interview you. It maps the decisions as a tree. In
  each round it asks, numbered, every question whose prerequisites are settled, with its
  recommended answer for each. It finds facts itself (reads the code, runs searches) instead of
  asking you. You make the decisions.
- **Why.** Most rework comes from questions nobody asked. With recommended answers, a round goes
  fast: you only correct.
- **In MMX.** The `grilling` skill. `grill-with-docs` also writes glossary terms and ADRs as
  answers settle.

### 3.2 Wayfinding for unclear efforts: plan first, build later

- **Rule.** For work too big for one session, write a map with five parts: the destination (what
  "done planning" looks like), framing givens (locked constraints), decisions so far (one line
  each, linking to the ticket that holds the detail), what is not yet specified, and what is out
  of scope. Settle one decision ticket per session.
- **Why.** It keeps a design that takes weeks coherent across sessions and agents, and it holds
  back the urge to code before the way is clear.
- **In MMX.** `.scratch/cross-org-order-routing/map.md` has eight decision tickets: transport,
  correlation and idempotency, account ownership, outcome propagation, back-office events, trust
  boundary, consistency model, and remote reference data. The map produced ADR-0006, ADR-0007
  and the OpenSpec changes, and it uncovered two domain corrections.
- **Adapt.** A decision lives in exactly one place, its ticket; the map only links to it. When a
  settled decision changes, add a dated amendment to its ticket instead of rewriting it.

### 3.3 Slices: vertical by default, expand–contract for wide refactors

- **Rule.** Cut work into thin end-to-end slices (schema, API, UI, tests). Each slice fits in one
  fresh agent context and can be shown on its own. For a mechanical change that touches a huge
  number of places, expand (add the new form next to the old), migrate in batches, then contract
  (delete the old form).
- **In MMX.** The `to-tickets` skill.

### 3.4 A local markdown tracker

- **Rule.** Keep PRDs, tickets and maps as markdown files in the repo. Each has a status line
  near the top, and comments are added at the bottom. One file maps the skills' label names to
  yours.
- **Why.** Agents can read and write them without credentials or APIs, and the history is in git.
- **In MMX.** `.scratch/<feature>/PRD.md`, `.scratch/<feature>/issues/NN-*.md`,
  `docs/agents/issue-tracker.md`, `docs/agents/triage-labels.md`.
- **Adapt.** Move to a real tracker once several people need it, and keep the label-mapping file.

---

## 4. Multi-agent delivery

In MMX this is `/orchestrate` (`.claude/skills/orchestrate/SKILL.md`). One spec change goes
through phases P0–P8: preflight, spec, contract, implementation, docs, verification, review and
proof, triage, ship.

### 4.1 The main session orchestrates; it doesn't build

- **Rule.** The main session hands spec, code, docs, review and proof to subagents. It keeps the
  conversation with the user, and asks only for real decisions: a dirty working tree, spec
  approval, environment restarts, scope and product decisions, and the push. It decides
  everything else itself (from implementation on, that includes local commits and which review
  findings to fix, by a written policy) and writes the decision in the log.
- **Why.** Only the main session can talk to the user between phases. Keeping file dumps out of
  its context leaves room for judgment.

### 4.2 Roles with their own model, effort and tools

| Role | Model / effort | Tools | Why this level |
|---|---|---|---|
| spec-author | opus / xhigh | read, write specs | Spec mistakes are the most expensive. |
| backend-implementer | sonnet / high | edit, narrow Maven runs only | TDD across several layers. |
| frontend-implementer | sonnet / medium | edit, single test files only | Narrower surface. |
| docs-keeper | sonnet / medium | write to doc paths only | Mechanical alignment. |
| independent-reviewer | opus / xhigh | read-only, no shell | Finding bugs needs depth and an unbiased view. |
| proof-capturer | sonnet / medium | shell, no repo edits | Scripted evidence. |

- **Why.** Without per-role settings every agent runs at the session's level: too much reasoning
  on mechanical work, too little where mistakes are costly.
- **In MMX.** Frontmatter of `.claude/agents/*.md` (`model`, `effort`, `tools`, `skills`, `hooks`).

### 4.3 Brief agents like colleagues

- **Rule.** Every delegation states: the goal, the change and its paths, the task ids the agent
  owns, the files it must not touch, the decisions already made, and the report format.
- **Why.** A subagent knows only its prompt. Missing "do not touch" lines are how two agents end
  up editing the same file.
- **In MMX.** "Agent prompt skeleton" in the orchestrate skill
  ([copy it from the adoption kit](adoption-kit.md#agent-prompt-and-report)).

### 4.4 Fixed reports with evidence; only the orchestrator ticks tasks

- **Rule.** Every agent ends with the same report: tasks done or blocked, files changed, exact
  test commands, red evidence (one or two lines of the failure message per test class), tests
  not seen red, decisions not in the design, deviations, spec or contract gaps, and what it needs
  from the orchestrator. The orchestrator checks the evidence (the files exist, the failure
  messages make sense, and it re-runs a narrow test when in doubt). Only then does it tick the
  checklist, and it is the only one who may.
- **Why.** Agents report success confidently. A required format makes missing evidence visible,
  and a single owner of the checklist prevents agents from approving their own work.
- **In MMX.** The "Agent Report" block. A hook blocks subagents from editing `tasks.md`.

### 4.5 One writer per shared resource

- **Rule.** List the resources that two agents can corrupt by running at the same time (build
  output, local stack, database), and allow one writer at a time. Run agents in parallel only on
  separate parts of the tree.
- **Why.** Two Maven runs in one project wipe each other's `target/`. A stack restart in the
  middle of a build breaks both.
- **In MMX.** Only the backend implementer runs Maven. The frontend implementer works in
  `frontend/` at the same time. Nothing compiles while proof is being captured. Restarting the
  stack needs the user's approval. Implementers get no worktree isolation, because they must see
  the committed branch.

### 4.6 Batches for big changes

- **Rule.** When one side owns many tasks (in MMX, more than about 12, or more than three
  layers), split them by layer and run the batches one after the other. Each batch gets a fresh
  agent, briefed with a summary of the previous batch. Commit each accepted batch locally.
- **Why.** One agent context can't hold a large change well. Fresh contexts plus a summary can.

### 4.7 A log file for resuming

- **Rule.** Keep a log file per change with a fixed header (base commit, branch, phase, last gate
  and its answer, current batch, PR link) and free entries for decisions, deviations and
  waivers. To resume, read the log and the checklist, then brief fresh agents from them.
- **Why.** Agent ids and conversation context are lost in a new session or after compaction;
  files are not.
- **In MMX.** `.scratch/orchestrate/<change>/log.md`.

### 4.8 Check what is already done, and dry-run the workflow

- **Rule.** Before implementing an existing plan, check which tasks already look done in the
  code, and confirm with the user before ticking them. Before trusting a new workflow, run it in
  a read-only `--plan` mode.
- **In MMX.** The first `--plan` dry run found three gaps in the playbook
  ([lessons-learned.md](lessons-learned.md)).

### 4.9 Announce contract changes during a run

- **Rule.** When one agent changes a shared contract, tell every agent that uses it to
  regenerate, then run the contract check once after all of them report.
- **In MMX.** Rule 11 of the orchestrate skill: `npm run generate:api` for the frontend agent,
  then `npm run verify:contracts`.

### 4.10 Give one agent the job of deleting

- **Rule.** After implementation, a fresh-context agent (not the author) removes dead code,
  duplicated helpers, comments that restate the code, and guards for cases that cannot happen,
  in the touched files only. No behavior change, and the narrow tests stay green. It reports the
  lines deleted, and the orchestrator checks the number against the diff. Doubtful code stays and
  is listed. Obsolete docs and tasks are reported, not deleted by this agent.
- **Why.** Agents add code by default, and the agent that wrote the code is biased to keep it.
  Without an explicit deleter, a repo grows about ten lines for every one it loses (MMX, since
  September).
- **In MMX.** Phase P3b of the orchestrate skill: a fresh implementer spawn with a deletion-only
  brief, skipped for small changes (under about 200 inserted lines). P3 work is committed first,
  so the deletion diff can be reviewed and reverted on its own.

### 4.11 Read the risky spots yourself before approving

- **Rule.** Before the push question, the orchestrator lists 2–4 places to read yourself (a
  `file:line` or a design decision, each with one line of reason), chosen from the review fixes
  made without asking, review findings left unfixed, design deviations and TDD waivers.
- **Why.** Green checks build trust you haven't earned. If you couldn't explain the change in two
  minutes without the PR body, you have comprehension debt, and it grows with every change.
- **In MMX.** "Read these first" in phase P8. It is a list, not an extra gate.

### 4.12 Log the cost of each agent run

- **Rule.** One line per agent run in the change log (role, model, tasks, rounds, retries,
  findings fixed, lines deleted), and one summary line at the end.
- **Why.** After a few changes you can see where the effort went, and which role needs a better
  brief or a cheaper model. Without numbers, tuning roles is guesswork.
- **In MMX.** `RUN …` and `COST …` lines in `.scratch/orchestrate/<change>/log.md`, kept outside
  the fixed header so resuming is unaffected.

### 4.13 Each change gets its own worktree, and shared things stay serialized

- **Rule.** Run every agent-driven change in its own git worktree, created from the remote base,
  and keep the main checkout for everything else. Still serialize what the worktrees share. Any
  guardrail that checks paths must resolve them against the worktree, not the main checkout.
- **Why.** In one change, other sessions edited the shared checkout mid-run and changed git's
  configuration, which ended a PR watch early. Separate worktrees have separate files and build
  outputs, but they share the machine's ports and containers, and the local artifact cache.
- **In MMX.** P0 of the orchestrate skill creates `.claude/worktrees/<change>`; the run's log
  stays in the main checkout so it outlives the worktree. Rule 12: the dev stack's fixed ports and
  containers (`mmx-postgres`, `mmx-redpanda`) and `~/.m2` (the start scripts run
  `mvn clean install`) are used by one worktree at a time. The subagent guard resolves each path
  against its own git toplevel; before that, writes inside a worktree escaped its limits.

---

## 5. Guardrails

### 5.1 Enforce role limits with hooks, not prose

- **Rule.** A hook runs before every command and file write of a subagent and checks it against
  the agent's role: which build commands are allowed (narrow loops only), which paths it may
  write, and that it never restarts shared environments. When in doubt it blocks (unknown role,
  unreadable input, missing dependency), and its message says what to do instead.
- **Why.** A prompt is a suggestion. Under pressure, an agent runs the full suite or edits the
  checklist anyway. A hook makes the rule a wall, and its message teaches the right alternative.
- **In MMX.** `.claude/hooks/guard-subagent.sh` (roles: backend, frontend, docs), attached in the
  frontmatter of each agent file.

### 5.2 Test the guard

- **Rule.** Keep a table of commands and file writes, with the expected "allow" or "block" for
  each role. Run it after every change to the hook.
- **Why.** Shell commands are hard to parse. Chained commands (`a && b`), wrappers (`bash -c`,
  `nohup`, `env`) and redirects slip past naive checks. Over-eager checks block harmless commands
  such as `grep 'mvn test' AGENTS.md`.
- **In MMX.** `.claude/hooks/test-guard-subagent.sh` has 70 cases, and 30 of them failed against
  the first version of the hook. A PR review found the problem.

### 5.3 A human approves anything hard to undo, once, up front

- **Rule.** Approval scales with how hard an action is to undo, but it need not happen at the moment
  of the action. Ask once, at the spec gate, for everything the run will do on its own: restart the
  shared environment, push, open the PR, publish the evidence; show exactly what will happen and let
  the human change the defaults in the same answer. The second and last gate is the merge, which
  stays human. Between the gates the agent decides, logs each decision, and reports it in the PR.
  It stops early only for a product decision that blocks the work, or a failure it cannot route.
  Agents stop only processes they started themselves.
- **Why.** A gate on every step trains the human to answer "yes" without reading, and that habit
  then reaches the gates that matter. Two gates, each with everything needed to decide, get read.
- **In MMX.** The orchestrate skill's "Two gates" section: G1 (spec, proof plan, standing
  permissions) and G2 (the human reads the proof in the PR and merges). P8 opens the PR and P9 watches
  CI without asking.

---

## 6. Evidence, review and the PR

### 6.1 A reviewer with fresh context

- **Rule.** After verification, a read-only reviewer receives only the diff, the change's spec
  folder and the base commit. It never sees the implementer reports, the log, or the
  orchestrator's opinion. It reviews in priority order (spec conformance, correctness, contract
  parity, architecture, tests, docs) and skips style. Its output is a verdict, a findings table
  with evidence and confidence, and a table of spec coverage.
- **Why.** A reviewer who has heard the author's story tends to confirm it. Fresh eyes on the
  diff, held against the spec, find what the builders got used to.
- **In MMX.** `.claude/agents/independent-reviewer.md`.

### 6.2 Check the findings, then fix them by policy

- **Rule.** For every finding, the orchestrator reads the cited code and spec and marks it as
  verified, false positive (with the reason), or unclear. Then a written policy decides, with no
  question: blockers and majors are fixed (an unclear one only after a failing test reproduces
  it); minors are fixed only when the fix is small (one or two files, about 20 lines, no
  contract, migration or spec change); false positives are logged. One fix round, no second
  review. Only a fix that would change the spec or a contract goes to the human. Every fix made
  and every finding left goes into the "read these first" list and the PR.
- **Why.** Reviewers produce false positives too, so nothing is fixed unchecked. Asking "which
  ones?" about findings a policy can settle spends the human's attention on the easy calls; a
  failing test is cheaper proof than a debate; one round stops review and fix from looping.
- **Adapt.** Write the policy against your reviewer's own severity scale, and keep a "small fix"
  limit you could check from the diff.

### 6.3 Prove the main scenarios on the running app

- **Rule.** Pick the 3–6 scenarios that carry the purpose of the change. For each, capture the
  lightest evidence that convinces, chosen by type of change: a UI screenshot with a DOM check,
  an HTTP transcript, a broker message, a database row, a metric, or a pointer to an integration
  test that already proves it. An automatic check decides pass or fail; the screenshot only
  illustrates. A scenario about failure handling may inject a fault (pause the broker), but only
  with permission, and the fault is always undone.
- **Why.** Tests prove the code; proof shows the reviewer the behavior. "Check first, then
  capture" stops an agent from looking at a screenshot and calling it a success.
- **In MMX.** `.claude/agents/proof-capturer.md`. The evidence goes to a `proof` branch that is
  never merged (`publish-proof.sh`), so the PR can embed it without bloating `main`.
- **Adapt.** Skip proof for refactors, docs and test-only changes, and say why.

### 6.4 The PR is a five-minute briefing

- **Rule.** The PR body has five parts: what and why (2–3 lines and a link to the spec); how it
  works (4–7 bullets, at most one small diagram); main scenarios proven (the proof table); not
  proven or watch out (gaps, behavior that changes for existing users, TDD waivers, findings not
  fixed); and the details, collapsed. Above the details, use domain terms only, no class names.
- **Why.** Reviewers read the top and decide whether to trust the rest. An honest "not proven"
  section earns that trust.
- **In MMX.** `.github/pull_request_template.md`.

### 6.5 Agents never merge

- **Rule.** Agents may push and open a PR when asked. Merging stays with a human, and CI decides
  whether the full suite is green.
- **In MMX.** Phase P8: "Never merge." The full-suite task is ticked only when CI is green.

---

## 7. Environment

### 7.1 Set up cloud agent sessions automatically

- **Rule.** A session-start hook that runs only in remote (cloud) sessions installs the
  toolchain, starts Docker for test containers, and downloads dependencies in advance.
- **Why.** A cloud agent that spends its first ten minutes fighting the environment produces
  worse work, or none.
- **In MMX.** `.claude/hooks/session-start.sh`: JDK 25, Docker, npm and Maven dependencies, and
  Cypress when the network allows it.

### 7.2 Know what your dev loop reloads

- **Rule.** Write down which parts of the running app reload on a change and which don't, and
  when a restart is needed before you can trust what you see.
- **Why.** A stale running app produces false proof.
- **In MMX.** Spring DevTools reloads only `mmx-bootstrap/target/classes`. The other modules run
  as installed jars, so after a backend change the stack must restart before proof (rule 2 of
  the orchestrate skill; the `run-mmx` skill).
