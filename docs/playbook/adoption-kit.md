# Adoption kit

How to start another project with these practices, cheapest and highest payoff first. Copy the
skeletons below and edit them. Don't copy MMX's files wholesale: they carry MMX's paths,
commands and history.

## Stages

| Stage | When | Add | Rough cost |
|---|---|---|---|
| 0. Day one | The repo exists | `AGENTS.md` (TDD, when to ask and when to decide, reading order), a thin `CLAUDE.md`, `CONTEXT.md` with 5–10 terms | 1 hour |
| 1. First feature | Before the first API | `contracts/` with codegen on both sides; a spec folder; CI that runs the tests and validates the specs | Half a day to a day |
| 2. Layers appear | Second or third feature | Architecture tests (3–4 rules); test categories with a meta-test; the loop map in `AGENTS.md` | Half a day |
| 3. Work repeats | Several features a month | Skills (`tdd`, `grilling`, `domain-modeling`), codebase map, memories, ADRs when needed, PR template, local tracker | A day, then ongoing |
| 4. Changes often span layers | Multi-layer changes every week | Orchestrator skill, role agents with model and effort, guard hook with its table test, fresh-context reviewer, proof capture | 2–3 days, then tuning |

Don't jump to stage 4. Each stage relies on the ones before it: an orchestrator without a loop
map has no narrow commands to enforce, and a reviewer without specs has nothing to check against.

## "Agent-ready" checklist

- [ ] An agent finds the binding rules in one file and the vocabulary in another.
- [ ] Every test has one category, and each kind of change has one documented command.
- [ ] Breaking an architecture boundary fails the build.
- [ ] API types on both sides are generated from one contract, and CI fails on drift.
- [ ] Specs describe current behavior, changes are deltas, and CI validates both.
- [ ] "Material change" is defined, and spec parity is a blocking review item.
- [ ] One command runs the app, and another smoke-tests it.
- [ ] CI runs the full suite on every PR in minutes.
- [ ] Anything hard to undo (push, publish, restart a shared environment, merge) needs a human "yes".

## Skeletons

### AGENTS.md

```markdown
## Rules (binding)
- Spec–code parity: a material change updates its spec and contract in the same delivery.
  Material = <API paths and schemas, validation and lifecycle rules, DB columns,
  user-visible terms, acceptance criteria>. A missing spec update is a blocking defect.
- TDD: write a failing test, see it fail for the right reason, make the smallest change that
  passes, refactor. A test not seen red is a TDD waiver: say so in the commit message.
- Ask the user only for real decisions (scope, product choices, anything hard to undo).
  Decide the rest, and say what you decided.

## Before exploring
Read CONTEXT.md (vocabulary; respect the _Avoid_ lists), then docs/agents/codebase-map.md
(where things live).

## Test loop map
| Category     | Meaning                     | Command |
|--------------|-----------------------------|---------|
| fast         | no framework, no containers | <cmd>   |
| integration  | framework + database        | <cmd>   |
| e2e          | full stack                  | <cmd>   |
| architecture | boundary rules              | <cmd>   |

| Change in    | Run                                          |
|--------------|----------------------------------------------|
| domain       | <one narrow command for one test class>      |
| application  | <...>                                        |
| API contract | <contract test + the one matching integration test> |
| persistence  | <...>                                        |

Full suite: once, at the end (or in CI). Never in the middle of a change.
```

### CLAUDE.md (or your tool's entry file)

```markdown
@AGENTS.md
The rules above are binding. This file adds orientation only.

## What this is
<3–5 lines: the system, its users, the invariants that shape everything>

## Layout
<the 5–8 top-level folders that matter, one line each>

## Commands
<only commands an agent could not guess>

## Gotchas
<traps that cost someone an hour; add one each time an agent repeats a mistake>
```

### CONTEXT.md entry

```markdown
**Order**:
One request from <actor> to <do X>, processed until <end state>.
_Avoid_: deal, trade (they mean <something else> here).
```

Add these sections as the glossary grows: **Relationships**, **Example dialogue** (a developer
and a domain expert, two or three exchanges), **Flagged ambiguities**.

### ADR

```markdown
# <The decision, as a short claim>

<1–3 sentences: the context, what we decided, and why.>

## Considered options   <- only if the rejected options are worth remembering
## Consequences         <- only if they are not obvious
```

Write one only if the decision is hard to reverse, surprising without context, and the result of
a real trade-off.

### Task pair in a plan

```markdown
- [ ] 2.1 Write failing `ScopeServiceTest`: the default scope is the first in-organisation
      scope; a foreign scope is refused.
      Command: `<narrow test command for that one class>`
- [ ] 2.2 Implement the organisation filter in `ScopeService` until green

## Final verification
- [ ] N.1 Full backend suite green
- [ ] N.2 Full frontend suite green
```

### Agent prompt and report

```text
Goal: <one line>
Change: <paths to the spec folder>
Tasks you own: <ids>
Do not touch: <the checklist file, the other agent's tree, generated code, ...>
Already decided: <constraints>
End with the Agent Report block.
```

```markdown
## Agent Report
- Tasks done: <ids>            - Not done / blocked: <ids + why>
- Files changed: <paths>
- Tests: <exact command> → red seen? (y/n) → green? (y/n)   (one line per test class)
- Red evidence: <class>: <1–2 line failure message from the red run>
- Tests NOT seen red first: <class + reason>
- Decisions made (not in the design): <...>
- Deviations from tasks/spec: <...>
- Spec/contract gaps found: <...>
- Needs orchestrator/user: <...>
```

### PR body

```markdown
## What & why
<2–3 lines + link to the spec>

## How it works
<4–7 bullets; one small diagram only if a flow is worth seeing>

## Main scenarios: proven
| Scenario | Proof | Result |
|---|---|---|

## Not proven / watch out
<gaps, behavior that changes for existing users, TDD waivers, findings not fixed, or "Nothing">

<details><summary>Details</summary>
Tasks, the other scenarios and their tests, review verdict, commands run.
</details>
```

### Guard hook (outline)

```text
input: tool name + command or file path; role passed as argument
block when in doubt: unknown role, unreadable input, missing dependency → block
Edit/Write: resolve the path against the repo root; check the role's allowed/denied paths
Bash:   split on ; && || | & $( ; strip quotes and wrappers (env, nohup, timeout, bash -c, ...)
        for each simple command, check:
          - build tool: only the narrow loops for this role
          - environment start scripts: blocked
          - writers (sed -i, tee, >, cp, mv, rm, ...): their targets against the path rules
block = exit code 2 + a message that says what to do instead
```

Ship it with a table test, one line per case: `<allow|block> <role> <tool> <command or path>`.
Include the bypasses (chaining, wrappers, redirects) and the harmless look-alikes (`grep 'mvn
test'`, a commit message that mentions a blocked command).

### Lessons entry

```markdown
### YYYY-MM-DD: <short title>
- **What happened.** <the situation, with numbers if you have them>
- **Fix.** <what changed>
- **Rule.** <the general lesson, linked to the practice if it became one>
```

## Tool equivalents for other stacks

| Idea | MMX (Java / TypeScript) | Python | TypeScript / Node | Go | .NET |
|---|---|---|---|---|---|
| Architecture rules | ArchUnit | import-linter | dependency-cruiser, eslint-plugin-boundaries | depguard, go-arch-lint | ArchUnitNET, NetArchTest |
| Test categories | JUnit `@Tag` + Maven `-Dgroups` | pytest markers + `-m` | Vitest projects, or file-name conventions | build tags, `-short`, `-run` | xUnit traits, NUnit categories + `dotnet test --filter` |
| Server code from OpenAPI | OpenAPI Generator (server interfaces) | fastapi-code-generator, datamodel-code-generator | openapi-typescript types + express-openapi-validator | oapi-codegen | NSwag |
| Client types from OpenAPI | openapi-typescript | openapi-python-client | openapi-typescript, orval | oapi-codegen | NSwag, Kiota |
| Spec framework | OpenSpec | OpenSpec, or a plain `specs/` folder with a lint script (any stack) | same | same | same |

The agent-side practices (instruction files, skills, subagents, hooks, memory) don't depend on
the language. They depend on the agent tool. Most current tools read `AGENTS.md`; skills, role
agents and hooks map to each tool's own extension points.
