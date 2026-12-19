# Lessons learned

What changed in MMX and why, each turned into a general rule. Newest first. Add an entry
whenever a change teaches something another project could use (format in the
[adoption kit](adoption-kit.md#lessons-entry)). When a rule proves itself more than once, move it
into the practice files and keep the story here.

---

### 2026-12-19: Each guardrail was cut to the bug's shape, not to the bug's class

- **What happened.** Twice in a row, a guardrail built from one bug fitted that bug and little
  else. The grant-client-picker gate was a regex for arrays of three-letter codes. It missed the
  scalar `'PAR'` default nine lines further down the same form. The retro's replacement for hand
  mutations was a PIT script for the domain and application modules. A side agent pointed out
  that the one weak test the change actually had was a persistence test of a Spring Data derived
  query, which PIT cannot mutate at all.
- **Fix.** An ESLint rule that matches the class (a server-owned code used as data), checked
  against the old form: it flags both lines. The PIT script's scope is now written next to it,
  and outside that scope agents break the behaviour by hand.
- **Rule.** Before trusting a guardrail, run it against variants of the bug: other shapes of
  the same mistake, and the place where the bug really happened. Write the scope next to the
  guardrail, so nobody assumes it covers more than it does.
  ([engineering §6.4](engineering-practices.md#64-enforce-in-proportion-to-the-cost-of-failure),
  [§6.5](engineering-practices.md#65-fix-the-escape-not-just-the-bug))

### 2026-12-19: Every red was a compile error, so no test had been seen catching a bug

- **What happened.** In grant-client-picker, each new backend test was "red first", but only
  because the new method or constructor argument didn't exist yet. No assertion had ever failed.
  Agent reports and commit notes recorded this, and nobody flagged it until a side agent did.
  This mattered here because the escape being fixed was partly a weak test. A mutation check then
  broke each new behaviour on purpose: the create rule removed, the role filter dropped, ordering
  reversed, mapper fields swapped, the Trader check removed, and on the frontend the picker
  hard-coded and the default restored. One test had to be strengthened first: no seeded hub row
  had a connected hub, so dropping the role filter would have passed it unnoticed.
- **Fix.** The persistence test got a decoy hub row connected to the same hub. Then all nine
  mutations went red on assertions, were reverted, and the result went into the commit body.
- **Rule.** A compile failure is not "failing for the right reason". When the only red a test
  has shown is a compile error, break the behaviour it covers and watch an assertion fail before
  trusting it. Do this especially for the test that locks the fix of an escaped bug.
  ([engineering §4.1](engineering-practices.md#41-red-first-and-keep-the-evidence),
  [§6.5](engineering-practices.md#65-fix-the-escape-not-just-the-bug))

### 2026-12-19: A reset script treated the symptom for months; a tool's exit 0 hid a no-op

- **What happened.** The local Redpanda kept going unhealthy with `_schemas ... offset_out_of_range`,
  and `reset-redpanda.sh` blamed "disk-full log eviction". The disk was 70% full. The real cause:
  dev-container mode turns topic auto-create on, auto-create beats the Schema Registry to creating
  `_schemas`, so the topic got the default `delete` policy with 7-day retention, and the registry's
  records aged out a week after every reset. A first fix (`rpk topic alter-config ... compact`) was
  refused by Redpanda, which protects `_schemas`, yet `rpk` exited 0, so the `|| warn` guard would
  never have fired.
- **Fix.** Fresh volumes start with auto-create off, so the registry creates `_schemas` compacted;
  `scripts/enable-topic-auto-create.sh` switches it back on and reads the settings back. The cause was
  proven by comparing two throwaway containers, auto-create on vs off, before any script changed.
- **Rule.** When the same reset fixes the same failure again and again, find what recreates the
  failure before writing a better reset. Verify a change by reading back the resulting state, never
  by the tool's exit code. Prove the cause on a throwaway copy before changing shared setup.

### 2026-12-18: The UI hard-coded reference data the server owns, again

- **What happened.** The delegated-grants form offered a hard-coded `['PAR', 'SIN']`. The
  cross-org client `CGD` was never offered, and the backend accepted any three-letter code.
  This is the second escape of "the UI hard-codes reference data the server owns"; the first
  was the 2026-12-12 entry on hard-coded held scopes.
- **Fix.** One server-side query of the hub's TradingClients feeds both the picker and the
  create rule. Because the class repeated, a gate was added (now the ESLint rule behind `npm run lint`),
  run by `pretest` and so by CI's frontend job, plus a reviewer-checklist line.
- **Rule.** A picker over server-owned reference data reads its options from the server, and
  the server enforces the same set. When a class escapes twice, gate it.
  ([engineering §6.4](engineering-practices.md#64-enforce-in-proportion-to-the-cost-of-failure),
  [§6.5](engineering-practices.md#65-fix-the-escape-not-just-the-bug))

### 2026-12-17: A framework default contradicted the design assumption

- **What happened.** The transport change assumed a broken leg-B record "stalls the consumer
  indefinitely". Spring Kafka's default error handler does 10 zero-delay attempts, then logs
  and skips, so outcomes were silently lost. Separately, the hub accept path worked only
  because the client retried after an HTTP 500 (the outbox write ran outside a transaction).
  Both escaped because no test exercised the real framework wiring under failure. Both were
  found by re-reading the old spec against the code and by proof on a running stack.
- **Fix.** A dedicated consumer error handler with classified failures and a dead-letter topic,
  a transactional wrapper on the hub accept, and tests against the real wiring.
- **Rule.** When a design relies on what a framework does on failure, write a test against the
  real wiring that fails if the framework default applies. Read the running app's logs during
  proof, not only the assertions.

### 2026-12-15: AI delivery added a lot and removed little

- **What happened.** Since September the repo gained about 37,000 lines and lost about 3,800. The
  pipeline had an agent that updated docs but none that deleted anything. A generated
  1,037-line architecture blueprint had not been touched since before two major features, and
  rule files still pointed at skill copies from an old tool. Escaped bugs were fixed one at a
  time, with no record of what should have caught them.
- **Fix.** A deletion pass in the pipeline (fresh agent, touched files only). Living vs snapshot
  docs, with snapshots moved to `docs/archive/`. A CI check for dead paths in the files agents
  treat as instructions. The escaped-defect loop in `AGENTS.md`.
- **Rule.** Slop accumulates by default. Give removal an owner, give every doc a lifecycle, and
  learn from each escape.
  ([working-with-ai §1.6](working-with-ai.md#16-every-doc-is-living-or-a-snapshot),
  [§4.10](working-with-ai.md#410-give-one-agent-the-job-of-deleting),
  [engineering §6.5](engineering-practices.md#65-fix-the-escape-not-just-the-bug))

### 2026-12-14: "Plan in proportion to size" was followed but not written down

- **What happened.** Writing this playbook showed that the planning ladder (TDD → OpenSpec
  change → wayfinder map) was only habit. No rule file stated it, and nothing checked it. A CI
  gate was considered and rejected, because it would add friction to every small change.
- **Fix.** The ladder went into `AGENTS.md` as a prompt: agents suggest the heavier path, the user
  decides, and the default stays "TDD directly".
- **Rule.** Enforce in proportion to the cost of failure. Gate only what is cheap to check and
  expensive to break; prompt for judgment calls.
  ([engineering §6.4](engineering-practices.md#64-enforce-in-proportion-to-the-cost-of-failure))

### 2026-12-13: Agents ran at the session's reasoning level

- **What happened.** The role agents had no effort setting, so all of them ran at the session
  default (medium), including the spec author and the reviewer.
- **Fix.** An `effort:` per agent: xhigh for spec and review, high for backend TDD, medium for
  frontend, docs and proof.
- **Rule.** Spend reasoning where mistakes are costly. Set it per role, not per session.
  ([working-with-ai §4.2](working-with-ai.md#42-roles-with-their-own-model-effort-and-tools))

### 2026-12-13: The first dry run of the pipeline found three gaps

- **What happened.** A read-only `/orchestrate <change> --plan` on an existing change showed
  three problems. Tasks already done in the code would have been handed out again. Proof was
  planned for a backend-only change with nothing visible. Docs tasks had no owner.
- **Fix.** Compare existing tasks with the code first, and ask before ticking them. Run proof
  only when a main scenario can be observed. Give docs tasks to the docs agent.
- **Rule.** Dry-run a workflow before you trust it.
  ([working-with-ai §4.8](working-with-ai.md#48-check-what-is-already-done-and-dry-run-the-workflow))

### 2026-12-13: The guard hook could be bypassed, and blocked harmless commands

- **What happened.** The first role guard matched regular expressions against the whole command
  line. A PR review found two kinds of failure. Some commands slipped through:
  `mvn test -pl x -Dtest=X; mvn test` (the line as a whole contained the "narrow" flags),
  `bash -c 'mvn test'`, and Maven goals such as `surefire:test`. Others were blocked for no
  reason: `git commit -m 'run mvn test later'`.
- **Fix.** Split the line on shell operators, strip wrappers, and check each simple command by
  name. Check writes made through the shell too. Block when in doubt. Add a 70-case table test;
  30 of the cases failed against the old hook.
- **Rule.** Guardrails are code: parse properly, block when in doubt, test with a table.
  ([working-with-ai §5](working-with-ai.md#5-guardrails))

### 2026-12-12: CLAUDE.md had grown lines an agent could work out itself

- **Fix.** Removed the list of plain npm scripts, the package-root note, and a "local stacks"
  block that the `run-mmx` skill already covers.
- **Rule.** Entry files hold facts an agent can't derive, plus pointers.
  ([working-with-ai §1.2](working-with-ai.md#12-write-only-what-an-agent-cant-work-out-itself))

### 2026-12-12: The UI enforced a rule the server didn't

- **What happened.** While writing the client-scopes design, probing the client deployment showed
  that a ClientRepresentative got `200` from the desk queue endpoints. Only the Angular route
  guard hid the desk. The UI also hard-coded which scopes a user held.
- **Fix.** A role guard in the application layer, an endpoint that returns the held scopes, and a
  UI that shows what the server returns.
- **Rule.** Start the design from observed behavior. The server is the authority.
  ([engineering §2.6](engineering-practices.md#26-start-the-design-from-what-the-system-does-today),
  [§3.2](engineering-practices.md#32-thin-edges-the-server-is-the-authority))

### 2026-12-12: A stale running stack would have produced false proof

- **What happened.** Spring DevTools reloads only the bootstrap module's classes; the other
  modules run as installed jars. After a backend change, the running app mixed old and new code,
  and could crash on restart.
- **Fix.** After backend changes, restart the stack before proof (with the user's approval; the
  start script rebuilds). Never start it while another build is running.
- **Rule.** Know what your dev loop reloads.
  ([working-with-ai §7.2](working-with-ai.md#72-know-what-your-dev-loop-reloads))

### 2026-08-28: Slow tests, because rules were tested at the wrong layer

- **What happened.** REST integration tests asserted business rules that fast application tests
  already covered, and each integration class started its own database container (about 30 s per
  class). One stale test still expected a `403` that the spec had dropped.
- **Fix.** REST tests cut down to contract smoke tests (one class went from 22 tests to 4). One
  shared PostgreSQL and one shared Kafka container per JVM, with the schema reset for each class
  (1–2 s per class). One category tag per test class, enforced by a meta-test. `-Dgroups` loops,
  and a switch that skips codegen when the contracts have not changed.
- **Rule.** Test each rule once, at the narrowest layer, and keep the fast loop really fast.
  ([engineering §4](engineering-practices.md#4-testing))

### 2026-07-26: A "never stuck" claim didn't survive grilling

- **What happened.** In the cross-organisation routing map, an early decision claimed that no
  order would stay stuck in `Received`. Grilling it against network partitions showed it couldn't
  hold. The rule that survived says the opposite: silence is never terminal, and a transport
  failure is a signal for operations, not a business outcome.
- **Fix.** A dated amendment to the settled ticket, a new named invariant, and ADR-0006.
- **Rule.** Test every "never" and "always" against each failure case, and give a name to the
  rule that survives.
  ([engineering §1.3](engineering-practices.md#13-name-your-invariants))

### 2026-07-21: Grilling showed the written model was wrong, twice

- **What happened.** Settling the routing tickets showed that a global account is keyed by
  portfolio, not by currency, and that a TradingClient can be a member of another organisation's
  hub.
- **Fix.** CONTEXT.md corrected at once; the code drift became its own ticket.
- **Rule.** Write domain corrections back immediately.
  ([engineering §1.5](engineering-practices.md#15-write-domain-corrections-back-immediately))

### 2026-07-05: Duplication hid a missing validation

- **What happened.** An architecture pass found that routed-order intake re-implemented about 70%
  of normal intake, spread over two services and the controller. One lifecycle validation never
  ran on the routing path.
- **Fix.** One intake module, with routing as an internal seam.
- **Rule.** Duplicated logic hides gaps: deepen the module, and start from the hot spots.
  ([engineering §3.3](engineering-practices.md#33-deepen-modules-and-track-the-friction-you-dont-fix-now))

### 2026-07-03: A skills backlog sorted by popularity went unused

- **What happened.** Two curation documents list dozens of community skills ranked by install
  count. Almost none were adopted, and both documents were deleted on 2026-12-15. The skills in
  daily use came out of real tasks.
- **Rule.** Adopt skills by trying them on real work.
  ([working-with-ai §2.3](working-with-ai.md#23-adopt-skills-by-use-not-by-popularity))

### 2026-06-20: Two spec frameworks and one overloaded folder

- **What happened.** The project started with Spec Kit (a constitution, plus plans and tasks in
  `specs/NNN-*`) and later added OpenSpec. Spec Kit's `specs/` folder held both process documents
  and the API contracts that the build compiled from. Consolidating took seven phases: move the
  contracts to `contracts/` and repoint the builds; repoint live references; audit the old specs
  and add the missing requirements to a new capability spec; fold the constitution into
  `docs/governance.md`; delete Spec Kit; clean the docs; verify. The archive was deliberately
  left as it was.
- **Rule.** Choose one spec framework early. Keep build inputs in a neutral folder. Never
  rewrite history to fit a new tool.
  ([engineering §2.3](engineering-practices.md#23-living-specs-change-deltas-untouched-archive),
  [§2.7](engineering-practices.md#27-keep-build-inputs-out-of-process-folders))

### From 2026-05-21: Several agent tools, several copies of the same skills

- **What happened.** The repo moved from Cursor to Claude Code, then added opencode, pi and a
  shared `.agents/` folder. Some skills now exist in up to four places, and some live rules still
  point at old copies (`openspec/config.yaml` and `CLAUDE.md` reference `.cursor/skills/...`).
- **Rule.** Keep one canonical place for skills and rules. Other tools get generated mirrors or
  a pointer. Use one primary agent per branch.
  ([README: what not to copy blindly](README.md#what-not-to-copy-blindly))
