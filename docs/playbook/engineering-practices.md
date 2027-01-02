# Engineering practices

How the project itself is built. The rules don't depend on the stack. MMX (Java/Spring Boot,
Angular, PostgreSQL, Kafka) is the worked example.

1. [Domain knowledge](#1-domain-knowledge)
2. [Specs and contracts](#2-specs-and-contracts)
3. [Architecture](#3-architecture)
4. [Testing](#4-testing)
5. [Integration patterns for business systems](#5-integration-patterns-for-business-systems)
6. [CI and delivery](#6-ci-and-delivery)

---

## 1. Domain knowledge

### 1.1 One glossary, with the words to avoid

- **Rule.** Keep one glossary file (`CONTEXT.md`). For each domain term, give a short definition
  and an `_Avoid_:` line that lists the synonyms not to use.
- **Why.** People and agents drift to near-synonyms (deal, trade or transaction for an order).
  Each synonym splits the model: two names turn into two classes, two columns and, in the end,
  two meanings. With an explicit avoid list, anyone can check the vocabulary.
- **In MMX.** `CONTEXT.md` has 21 `_Avoid_` lists. It also has a "Relationships" section, an
  example dialogue between a developer and a domain expert, and "Flagged ambiguities". The PR
  template and the reviewer agent both say: use CONTEXT.md terms and respect `_Avoid_`.
- **Adapt.** Start with 5–10 terms on day one. Add a term whenever a word causes an argument.
  Keep the glossary to vocabulary. Where code lives belongs in a separate map
  ([working-with-ai §1.4](working-with-ai.md#14-a-codebase-map-separate-from-the-glossary)).

### 1.2 Write down tolerated drift, so nobody "fixes" it

- **Rule.** When one concept is spelled differently in different layers for a good reason, record
  it as a known ambiguity.
- **Why.** An agent that sees `oncall`, `ON-CALL` and `ON_CALL` will helpfully unify them and
  break URLs, UI labels or enum serialization.
- **In MMX.** "Flagged ambiguities" in `CONTEXT.md`; the CLAUDE.md gotcha "Don't 'fix' the drift."
- **Adapt.** Each time you reject an agent's "cleanup", add one line.

### 1.3 Name your invariants

- **Rule.** Give each critical rule a short name you can quote, and use that name everywhere.
- **Why.** A named rule is easy to repeat, search for and check. A rule without a name lives in
  one person's head.
- **In MMX.** "Silence is never terminal" (a transport failure never rejects an order) appears
  in the glossary, ADR-0006, CLAUDE.md, the reviewer's checklist, the fault-injection rules for
  proof, and test names. Other examples: "a routed order is two linked records", "one deployment
  per organisation", "scope is session state, never a per-request choice".
- **Adapt.** When a design discussion produces a rule that would be costly to break, name it in
  five words or fewer. Put it in the glossary and link the ADR.

### 1.4 Short ADRs, only for decisions that need one

- **Rule.** Write an Architecture Decision Record when a decision is (1) hard to reverse,
  (2) surprising without context, and (3) the result of a real trade-off. One paragraph is
  enough. Add "Considered options" and "Consequences" only when they carry information.
- **Why.** ADRs stop every newcomer, human or agent, from reopening the same decision. An ADR
  for every decision turns them into noise.
- **In MMX.** `docs/adr/` holds seven ADRs on tenancy, routing, identity, trust boundary and the
  back-office boundary. Agents must flag a conflict rather than override it silently
  ("Contradicts ADR-0007, but worth reopening because…"). The docs agent may only propose
  "ADR candidate: …"; a human decides.
- **Adapt.** Create the folder when the first ADR is needed. Give the ADR the decision as its
  title ("Silence is never terminal"), not the topic ("Error handling").

### 1.5 Write domain corrections back immediately

- **Rule.** When design work shows that the written model is wrong, fix the glossary in the same
  session, and open a separate ticket for the code fix.
- **Why.** Otherwise the model in people's heads and the written one drift apart without anyone
  noticing, and the next agent builds on the written one.
- **In MMX.** Grilling the cross-organisation routing design showed two errors: a global account
  is keyed by portfolio, not by currency, and a TradingClient can be a member of another
  organisation's hub. CONTEXT.md was corrected at once. The code drift became its own ticket
  (`.scratch/cross-org-order-routing/issues/09-*`).
- **Adapt.** Make "update the glossary" a step of the planning skill, not a follow-up.

---

## 2. Specs and contracts

### 2.1 Contract first, generated on both sides

- **Rule.** The API document is the source: OpenAPI for HTTP, AsyncAPI plus JSON Schema for
  events. Server interfaces and client types are generated from it, and controllers implement the
  generated interfaces. Nobody edits generated code.
- **Why.** Front end, back end and tests can no longer disagree about a field: drift becomes a
  compile error. For agents, this removes a whole class of invented API shapes.
- **In MMX.** `contracts/00N-<feature>/openapi.yaml`. The backend generates interfaces in
  `mmx-adapter-in-rest` (output in `target/`, not committed). The frontend runs
  `npm run generate:api` (openapi-typescript). `npm run verify:contracts` (regenerate +
  typecheck) runs in CI. The order of work is fixed: contract → regenerate → controller → use
  case → domain.
- **Adapt.** Any stack with a generator works ([adoption-kit.md](adoption-kit.md#tool-equivalents-for-other-stacks)).
  Keep generated output out of git, or at least out of review. Add a switch that skips
  generation when the contract has not changed (MMX: `-DskipOpenApiGenerate=true`), so the
  inner loop stays fast.

### 2.2 Test the contract files themselves

- **Rule.** Add tests that check the contracts are consistent: every schema reference resolves,
  enums only grow, and generated code exposes the fields the spec promises.
- **Why.** Contracts are code. A broken `$ref` or a removed enum value breaks consumers you
  don't run.
- **In MMX.** `ContractSyncVerificationTest`: checks references to the canonical event schemas,
  required fields, and backward-compatible enums.
- **Adapt.** Start with "every `$ref` resolves" and "no enum value removed". Add schema-registry
  compatibility checks once events leave your team.

### 2.3 Living specs, change deltas, untouched archive

- **Rule.** Keep three things apart. Capability specs describe current behavior. Change folders
  describe a proposed delta (proposal, design, delta specs, tasks). The archive of finished
  changes is never edited.
- **Why.** To answer "how does it work today?", a reader or agent reads one place. A change is
  reviewed as a delta. History stays without polluting the current truth.
- **In MMX.** OpenSpec: `openspec/specs/` (32 capabilities), `openspec/changes/<change>/`,
  `openspec/changes/archive/` (41 finished changes). CI runs `openspec validate --all --strict`
  with a pinned CLI version.
- **Adapt.** OpenSpec is one option. A plain `specs/` folder of Given/When/Then scenarios with a
  small lint script also works. The separation is what matters.

### 2.4 Spec–code parity blocks the change, and "material" has a definition

- **Rule.** A change that alters observable behavior updates its spec and contract in the same
  delivery. Write down what "material" means.
- **Why.** "We'll update the docs later" never happens, and an agent reading a stale spec
  confidently builds the wrong thing.
- **In MMX.** `docs/governance.md`, principle VI. Material means: REST paths, headers and
  schemas; validation or lifecycle rules; database columns; domain terms in the UI or in errors;
  list and detail fields; acceptance criteria. Internal refactors are exempt. "When in doubt,
  update the spec."
- **Adapt.** Copy the list and edit it for your domain. Make it an explicit item on the review
  checklist.

### 2.5 Map every scenario to the contract before coding

- **Rule.** While writing the spec, build a matrix: requirement → contract path, schema and field
  → OK / GAP / NEW. Every GAP or NEW becomes a contract task, ordered before any controller or UI
  task.
- **Why.** A common failure: a field exists on the detail schema but is missing from the list or
  summary schema. It shows up halfway through implementation, and the agent invents a shape.
- **In MMX.** Step 2 of `.claude/agents/spec-author.md`.
- **Adapt.** Even without agents, put this matrix in the design document of any API change.

### 2.6 Start the design from what the system does today

- **Rule.** The design document opens with "Observed today": facts from reading the code and
  probing the running system, including any spec–code gaps found.
- **Why.** A design written from the spec alone hides gaps. Probing finds them while they are
  still cheap to fix.
- **In MMX.** The client-scopes design probed the client deployment. A ClientRepresentative got
  `200` from the desk queue endpoints because only the Angular route guard hid the desk, and the
  UI hard-coded the list of scopes. Both became goals of the change
  (`openspec/changes/archive/2026-12-12-client-scopes-and-order-view/design.md`).
- **Adapt.** Ask for real `curl` transcripts or query results in the design, not assumptions.

### 2.7 Keep build inputs out of process folders

- **Rule.** Files that the build reads (contracts, schemas) live in a neutral top-level folder,
  not inside a process tool's folder.
- **Why.** When a spec tool owns the folder that codegen reads, you can't change or remove the
  tool without breaking the build.
- **In MMX.** Contracts used to sit under Spec Kit's `specs/NNN-*/contracts/`. Leaving Spec Kit
  meant moving them to `contracts/` and repointing builds, tests and scripts
  ([lessons-learned.md](lessons-learned.md)).
- **Adapt.** Decide at project start: `contracts/` (build inputs), `specs/` (behavior), `docs/`
  (prose).

---

## 3. Architecture

### 3.1 Boundaries as build modules, checked by tests

- **Rule.** Split domain, application (use cases and ports), adapters and wiring into modules
  whose dependencies point inward. Add architecture tests that fail when a dependency points the
  wrong way.
- **Why.** Agents take the shortest path: a controller calling a repository directly compiles
  fine, and only a failing build reliably stops it. As a bonus, the domain stays testable
  without frameworks.
- **In MMX.** Maven modules `mmx-bootstrap` → `mmx-adapter-*` → `mmx-application` → `mmx-domain`
  (the arrow means "depends on"). `ArchitectureRules` (ArchUnit) enforces: no framework in domain or application, outbound
  adapters don't depend on inbound ones, controllers depend only on `port.in` and
  `application.exception`.
- **Adapt.** Separate build modules are the strongest fence; lint rules are the next best
  ([tools per language](adoption-kit.md#tool-equivalents-for-other-stacks)). Start with three or
  four rules, not thirty.

### 3.2 Thin edges; the server is the authority

- **Rule.** Controllers map and delegate; business rules live in the application layer. Checks
  in the UI exist for user experience only, and the server enforces every rule.
- **Why.** A rule that lives in a controller or in the UI gets duplicated, and the next entry
  point skips it.
- **In MMX.** The desk role check moved from "Angular route guard only" to `DeskRoleGuard` in the
  application layer. The active scope is server-held session state; the client never picks the
  entity per request.
- **Adapt.** For each rule in the spec, ask: "Which layer refuses this if someone calls the API
  directly?" The answer must never be "the UI".

### 3.3 Deepen modules, and track the friction you don't fix now

- **Rule.** Look for shallow or smeared modules: one concept spread over many small pieces, or
  an interface nearly as complex as its implementation. Apply the deletion test: would deleting
  this module concentrate complexity, or just move it somewhere else? Keep a backlog of
  candidates, and don't fix them inside an unrelated change.
- **Why.** Duplicated logic hides gaps. A deep module gives you one place to test and one place
  to fix.
- **In MMX.** `.scratch/architecture-deepening/PRD.md`: routed intake re-implemented about 70% of
  normal intake across two services and a controller, and one lifecycle validation never ran on
  the routing path. That was a real bug hidden by the duplication. During delivery, the
  orchestrator logs out-of-scope friction as an architecture candidate, tagged risk or tidiness.
  At the end it files each candidate in `.scratch/architecture-deepening/candidates/`. The
  next change's spec author lists the candidates on the modules it touches, so you see them at
  spec approval. Risk candidates get a decision at once: fix next, later, or accept with a reason.
- **Why a backlog needs a reader.** A list nobody reads is a slower way to lose it. Have the
  backlog read automatically where it matters (the next change to those modules), and don't let
  risks wait in it: decide them when they are found.
- **Adapt.** Point the architecture pass at hot spots in `git log`, not at the whole codebase.

---

## 4. Testing

### 4.1 Red first, and keep the evidence

- **Rule.** For new behavior and bug fixes: write a failing test, see it fail for the right
  reason, make the smallest change that passes, then refactor. Keep the failure message. If a
  test was never seen failing, say so in the commit message ("TDD waiver").
- **Why.** A test you never saw fail may pass for the wrong reason. Visible waivers keep the rule
  honest without making it rigid.
- **In MMX.** TDD rules in `AGENTS.md`. The `tdd` skill covers seams and anti-patterns
  (implementation-coupled, tautological, writing all tests before any code). Agent reports carry
  "Red evidence", and commit bodies say "TDD waiver: …".
- **Adapt.** Allow waivers for mechanical changes (renames, config, docs), and always write them
  down.

### 4.2 One category per test, enforced

- **Rule.** Every test class has exactly one category: `fast` (no framework context, no
  containers), `integration` (framework + database), `e2e` (full stack with the broker) or
  `architecture`. A meta-test fails the build otherwise.
- **Why.** Without categories you can't run only the fast tests, so agents run everything (slow)
  or nothing (blind).
- **In MMX.** JUnit `@Tag`, `TestCategoryTaggingTest`, `mvn test -Dgroups=fast`,
  `-Dgroups='fast|integration'`.
- **Adapt.** pytest markers, Vitest projects, Go build tags, xUnit traits. The meta-test is a
  short file scan.

### 4.3 A loop map: one narrow command per kind of change

- **Rule.** Write a table of which command to run for each place a change lands. Run the full
  suite once at the end, or leave it to CI.
- **Why.** "Run the tests" is vague for an agent; a concrete command per layer is not. Running
  the full suite in the middle of a change wastes minutes on every loop.
- **In MMX.** "Loop per change location" in `AGENTS.md`. A domain change runs
  `mvn test -pl mmx-domain -Dtest=<Class>`. A REST change runs the controller test plus the one
  matching integration class. The task-generation rules forbid "run all tests" steps in the
  middle of a plan.
- **Adapt.** Write the table before the second feature, and keep it in the tool-agnostic agent
  file.

### 4.4 Test each rule once, at the narrowest layer

- **Rule.** Test business rules in fast tests against in-memory fakes of the ports. Integration
  tests check wiring only: the route is reachable, status codes, JSON shape, error mapping. Each
  async capability gets one end-to-end test; other assertions go on the outbox row and the relay
  unit.
- **Why.** The same rule asserted at three layers triples the cost of every change and piles up
  slow tests.
- **In MMX.** The `test-feedback-loop` spec. REST integration tests were trimmed from 22 to 4 in
  one class because application tests already covered their rules. All integration tests share
  one PostgreSQL and one Kafka container per JVM, with the schema reset for each class: about
  30 s per class became 1–2 s.
- **Adapt.** When an integration test fails for a business reason, ask why no fast test caught it.

### 4.5 Plans as test/implement pairs with exact commands

- **Rule.** In a task list, each unit of work is a pair: "Write failing `<TestClass>`, command:
  `<exact narrow command>`", then "Implement until green". Exactly one "Final verification"
  section runs the full suites.
- **Why.** An agent that follows such a plan does TDD by construction, with the right loop.
- **In MMX.** `rules.tasks` in `openspec/config.yaml`, applied to every generated plan. See any
  `openspec/changes/archive/*/tasks.md`.
- **Adapt.** Put these rules into whatever generates plans (spec tool config, skill, template)
  instead of reminding people each time.

---

## 5. Integration patterns for business systems

These came out of routing orders between two deployments. They hold for any system that talks
to other systems.

| Pattern | Rule | Why | In MMX |
|---|---|---|---|
| Idempotent intake | Every inbound request carries the caller's key; a duplicate returns the first result and never creates a second record. | Callers retry, and networks duplicate. | `ExternalOrderReference` |
| Constraint, not read-check | Enforce "exactly one" with a unique (or partial unique) index. Let the insert decide (`ON CONFLICT DO NOTHING`), then read and return what already stands. | Read-then-insert races under retries, and catching the violation can leave the transaction rollback-only. | Primary key of `routed_order_decision`; partial unique index on the order as a last safeguard |
| Deterministic ids | Derive correlation ids from stable inputs (name-based UUID), so a retry produces the same id. | Retries become safe without coordination. | `RoutingId` derived from the client-side order id |
| Transactional outbox | Write the event in the same database transaction as the state change, and let a relay publish it. | No lost or phantom events when the broker or the app fails. | Back-office handoff; routing outcomes (leg B) |
| Idempotent consumers | Check the current state before applying an event; if it is already applied, acknowledge and do nothing. | At-least-once delivery brings duplicates and late events. | `ApplyRemoteOrderOutcomeUseCase` |
| Silence is never terminal | A missing response or event never changes business state. Retries, circuit breakers and alerts are signals for operations. | A network blip must not permanently reject a valid order. | ADR-0006 |
| Own your data | Other systems use your events and callbacks, never your database. | Shared tables freeze your schema and blur ownership. | ADR-0003 (back office) |
| Server-held scope | Who the user acts for is session state that the server validates, never a free choice per request. | A per-request choice is an authorization bug waiting to happen. | ADR-0004; `POST /api/v1/session/scope` |
| Trust boundary | Trust the caller's proven identity, its intent and its authoritative lookups. Validate only what you own. | Re-checking data you don't own copies another system's job, and you can't do it correctly. | ADR-0007 |
| Exact values | Money and rates are exact decimals. Value objects are immutable and validate in their constructor. Closed sets are enums in the domain. | Floating point loses cents, and invalid objects should not exist. | Governance principle II; Java `record`, `BigDecimal` |

---

## 6. CI and delivery

### 6.1 CI mirrors the test categories

- **Rule.** Run one CI job per test category in parallel, plus spec validation and contract type
  generation. Pin tool versions.
- **Why.** The full suite runs on every PR in minutes, so neither people nor agents need to run
  it locally. The gates are mechanical, not "remember to".
- **In MMX.** `.github/workflows/ci.yml` has four jobs: fast + architecture + `openspec validate
  --all --strict` (pinned version); integration; e2e; frontend (`verify:contracts` + unit tests).
  About three minutes in total.
- **Adapt.** Start with two jobs (fast, and everything else) and split them when CI gets slow.

### 6.2 One command to run the system, one to smoke-test it

- **Rule.** A single script starts the whole local system (databases, broker, backend, frontend),
  and a separate idempotent script runs a smoke test across it.
- **Why.** Humans and agents need to check a change in the real app without remembering ten
  steps. Idempotent means it can run again and again without cleanup.
- **In MMX.** `mmx-start.sh` (one hub), `mmx-cross-org-start.sh` (two deployments plus an
  identity stub), `scripts/cross-org-smoke.sh`. The `run-mmx` skill tells agents which one to
  use, how to check health, and how to stop only what they started.

### 6.3 Commits that explain themselves

- **Rule.** Use Conventional Commits. Mention task ids for changes that span several steps, and
  list TDD waivers and deviations in the commit body.
- **Why.** The history becomes searchable for "what changed here, and why". Most of
  [lessons-learned.md](lessons-learned.md) was rebuilt from commit messages.
- **In MMX.** `feat(institutions): … (tasks 6.1-7.4)`, `fix(claude): close guard-hook bypasses
  and false blocks from PR review`, `TDD waiver: agent configuration only.`

### 6.4 Enforce in proportion to the cost of failure

- **Rule.** Make a rule fail the build only when breaking it is expensive and checking it is cheap
  and reliable. For judgment calls, use a prompt (an agent suggests, a human decides). Keep the
  cheap path the default, so a small change pays nothing extra.
- **Why.** A rule that taxes every small change gets bypassed, or people stop making small
  changes. Both are worse than having no rule. Gates with false alarms teach everyone to ignore
  gates.
- **In MMX.** Hard gates: architecture boundaries, test categories, contract drift, spec format,
  agent role limits. These are cheap to check and costly to get wrong. Prompt only: "plan in
  proportion to size" (the table in `AGENTS.md`). Whether a change is big or unclear is a human
  call, and the history shows that judgment working.
- **Adapt.** Start every new rule as a prompt. Promote it to a gate only after you see it broken
  in practice, and give the gate an escape hatch with a stated reason (for example `no-spec:
  <reason>`).

### 6.5 Fix the escape, not just the bug

- **Rule.** When a bug is found after merge, reproduce it with a failing test at the narrowest
  layer and fix it. Then name the line of defence that missed it: spec gap, test gap, weak test,
  review miss, missing gate, environment difference, or agent-instruction gap. Apply the cheapest
  remedy that stops that whole class.
- **Why.** A fix stops one bug; a remedy for the class stops the next bug of the same kind. After
  a few months, counting the classes tells you where the process is really weak (many "weak
  test" escapes point to mutation testing, many "instruction gap" escapes to more gotchas).
  Because it applies only to escaped bugs, every other change stays free.
- **In MMX.** The "Escaped defects" section in `AGENTS.md`. The PR carries one line,
  `Escape class: … → remedy: …`, prompted by a hidden comment in the PR template. A lessons
  entry is added when the lesson is general. A new gate comes only once a class repeats (§6.4).
- **Adapt.** Keep the list of classes short and stable so you can count repeats. The past
  lessons in [lessons-learned.md](lessons-learned.md) all fit one class each, which is a good way
  to test your list.
