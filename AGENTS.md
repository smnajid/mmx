## Spec-Driven Development (SDD)

Agents MUST keep **specifications and code aligned** for any material change (API, domain behavior, persistence, Trader-facing UX). Governance: `docs/governance.md` Principle VI (Spec–code parity). Treat missing spec updates as a **blocking** defect, not a follow-up.


## Test-driven development (TDD)

For **new behavior** and **bug fixes**, the default workflow is **strict TDD**: write a **failing** automated test first (red), implement the **smallest** change that makes it pass (green), then refactor without changing behavior (refactor). Only then extend specs/contracts if the change is material per SDD above.

**Stack**: prefer **JUnit 5** (backend), **Angular unit tests** (`ng test` / Vitest) for components and services, and **Cypress** where an end-to-end assertion locks acceptance. Choose the narrowest level that can fail for the wrong reason (unit vs integration vs e2e).

**Waivers**: skipping red-first TDD is allowed only when the user explicitly agrees or when the change is purely mechanical (e.g. rename, comment-only). If TDD was skipped, note it briefly in the PR or commit message.

Agents SHOULD read the `tdd` skill ([`.agents/skills/tdd/SKILL.md`](.agents/skills/tdd/SKILL.md)) when the user asks for TDD, red-green-refactor, or test-first delivery.

## Escaped defects

A bug **escaped** if it was found after merge: on main's CI, on the running stack, by a user, or during a later change. Its fix must also improve the system, not just the code. Other changes skip this section.

1. **Reproduce** with a failing test at the narrowest layer (TDD above), then **fix**.
2. **Name the escape class**: the line of defence that should have caught it — spec gap (no scenario), test gap (missing case or wrong layer), weak test (passes whatever the code does), review miss, missing gate, environment difference (e.g. stale running stack), or agent-instruction gap (a gotcha nobody wrote down).
3. **Remedy the class, not the instance**, cheapest first: a gotcha line, a reviewer checklist item, a property-based test. Add a new gate only if the class repeats (`docs/playbook/engineering-practices.md` §6.4). A lessons-learned entry (step 4) records the escape but is never the remedy: agents do not read it while working.
4. Write `Escape class: … → remedy: …` in the PR under "Not proven / watch out". If the lesson is general, add a dated entry to `docs/playbook/lessons-learned.md` (What happened / Fix / Rule).

## Test feedback loop

Every backend test class carries **exactly one** JUnit 5 category tag — `fast`, `integration`, `e2e`, or `architecture` — enforced by the `TestCategoryTaggingTest` meta-test (fails the build on a missing/duplicated category).

Agents SHOULD read the `test-loop` skill (global, `~/.agents/skills/test-loop/`) for the loop-selection decision procedure. This section is this repo's **test loop map**; the commands below are the only sanctioned loops. Full reactor runs exactly once, at final verification — never mid-change.

| Category | Meaning | Where the tests live |
|----------|---------|----------------------|
| `fast` | Pure JVM: no Spring context, no containers, no broker (in-memory fakes allowed) | `mmx-domain`, `mmx-application`, pure adapter units |
| `integration` | Spring context + relational Testcontainer; HTTP/persistence-surface assertions | `mmx-bootstrap` `rest/`/`config/`/`migration`/`contract`, persistence integration tests |
| `e2e` | Full stack incl. Kafka broker / full workflow | `mmx-bootstrap` `e2e/*` |
| `architecture` | ArchUnit / taxonomy rule enforcement | `DomainArchitectureTest`, `HexagonalArchitectureTest`, `TestCategoryTaggingTest` |

Not every loop can run everywhere: in a cloud session or on the resource-limited laptop, only the
container-free loops are allowed. See [docs/agents/remote-delivery.md](docs/agents/remote-delivery.md).

**Selection is opt-in** (`mvn test` with no `-Dgroups` still runs everything):

```bash
cd backend && mvn test -Dgroups=fast                      # unit loop, no containers (all modules)
cd backend && mvn test -pl mmx-domain -Dtest=<Class>      # one domain test class
cd backend && mvn test -pl mmx-application -Dtest=<Class> # one application test class
cd backend && mvn test -pl mmx-adapter-in-rest -Dtest=<Class> # pure REST-controller unit
cd backend && mvn test -Dgroups='fast|integration'        # compose categories
cd backend && mvn test -Dgroups=integration               # includes PostgreSQL integration
cd backend && mvn test -Dgroups=e2e                       # Kafka / full-workflow acceptance
```

**Loop per change location:**

- **`mmx-domain` change** → `mvn test -pl mmx-domain -Dtest=<Class>` (fast; frequently `-Dtest=DomainArchitectureTest`).
- **`mmx-application` change** → `mvn test -pl mmx-application -Dtest=<Class>` (fast; assert against in-memory `port/out` fakes).
- **REST contract change** → `mvn test -pl mmx-adapter-in-rest -Dtest=<ControllerTest>` plus the single matching `integration` class in `mmx-bootstrap` (`mvn test -pl mmx-bootstrap -am -Dtest=<Rest...IntegrationTest>`).
- **REST-controller/unit iteration (no contract change)** → `mvn test -pl mmx-adapter-in-rest -Dtest=<ControllerTest> -DskipOpenApiGenerate=true` — skips the 12 OpenAPI-generator executions; safe because generated sources persist in `target/generated-sources/`.
- **Persistence change** → `mvn test -pl mmx-adapter-out-persistence -am -Dtest='<Jpa...Test>'` (`integration`).
- **Mutation check** (`mmx-domain` / `mmx-application`) → `scripts/mutation-changed.py [BASE]` (default `origin/main`): PIT on the changed classes only; fails when a mutant on a changed line survives. Run it when a test's only red was a compile error. Other modules (persistence, REST, messaging): break the behaviour by hand (`tdd` skill).
- **`e2e`** → on demand only: `mvn test -pl mmx-bootstrap -am -Dgroups=e2e`.
- **Final verification** → the **single** full-reactor run `cd backend && mvn test` (all categories).

## OpenSpec changes

Use OpenSpec for spec-driven work: propose a change (`/opsx:propose` or `/opsx:new`), implement from `tasks.md` (`/opsx:apply`), and merge into `openspec/specs/` (`/opsx:archive`). CLI: `openspec validate`, `openspec status --json`. Project context and task-generation rules live in `openspec/config.yaml`.

**Never open a PR just to archive a change.** Archive it in the change's own PR, as the last commit once every task is ticked and CI is green. If that PR is already merged, put the archive commit in the next PR that goes out.

## Planning by size

Pick the lightest path that fits. The default is the first row. When a request looks like a heavier row, **suggest** that path to the user and go with their answer; never start a heavier path unasked.

| The change… | Path |
|-------------|------|
| is a bug fix, a small behaviour, or not material (refactor, docs, tooling) | TDD directly (`tdd` skill); no spec change |
| is material (touches a contract, a Flyway migration, domain rules, or Trader-visible UX) and you can describe it | grill it if open questions remain (`grilling` / `grill-with-docs`), then an OpenSpec change (`/opsx:propose`); `/orchestrate` if it spans backend and frontend |
| is too big or too unclear for one session | suggest a wayfinder map (`/wayfinder`, user-started) |
| is structural friction, not a feature | log it as an architecture candidate; suggest `/improve-codebase-architecture` (user-started) |

## Agent skills

### Triage labels

This repo uses the default canonical triage labels. See `docs/agents/triage-labels.md`.

### Domain docs and navigation

| File | Purpose |
|------|---------|
| [CONTEXT.md](CONTEXT.md) | Domain glossary and relationships (ubiquitous language) |
| [docs/agents/codebase-map.md](docs/agents/codebase-map.md) | Where modules, routes, contracts, and tests live |
| [docs/agents/domain.md](docs/agents/domain.md) | How skills consume CONTEXT and ADRs |
| [docs/adr/](docs/adr/) | Architecture decision records (when present) |
| [docs/agents/remote-delivery.md](docs/agents/remote-delivery.md) | Cloud sessions, CI and the Azure dev VM: which loop runs where, VM start/stop |

Agents MUST read **CONTEXT.md** and **codebase-map.md** before broad codebase exploration. These are the codebase map — do not re-explore the directory tree from scratch each session.

## Serena (semantic code tools)

The Serena MCP server (`.mcp.json`) provides symbolic code tools and project memories (`.serena/memories/`).

- Agents MUST activate project `mmx` and read `mem:core` (following its references as relevant) before broad backend/frontend code exploration — same tier as reading CONTEXT.md and codebase-map.md. Do not re-derive what a memory already records.
- Agents MUST update the relevant memory (e.g. `mem:backend/core`, `mem:frontend/core`) when moving/renaming key modules, changing build/test workflows, or resolving a non-obvious gotcha future agents would otherwise rediscover.
- Agents SHOULD prefer Serena symbol tools (`find_symbol`, `find_referencing_symbols`) for "where is X defined/used" questions in Java/TS; grep remains fine for configs, SQL, scripts, and prose.
