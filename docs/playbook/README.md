# Playbook: practices worth taking to other projects

MMX is a learning project. Its code is about money-market orders. How it is built, and how the
work is shared with AI agents, applies to other projects. This folder keeps that second part. It
is written to make sense on its own after the MMX code is gone.

Every practice has the same four parts:

- **Rule**: what to do, in one line.
- **Why**: the problem it prevents.
- **In MMX**: where you can see it working (a pointer for study while the code exists; the
  practice must not depend on it).
- **Adapt**: how to use it in another project, and when to skip it.

## Files

| File | Read it for |
|---|---|
| [engineering-practices.md](engineering-practices.md) | How the project itself is built: domain language, decisions, contracts, specs, architecture, tests, integration patterns, CI. |
| [working-with-ai.md](working-with-ai.md) | How the work is set up for AI agents: context files, memory, skills, planning, multi-agent delivery, guardrails, evidence, review. |
| [adoption-kit.md](adoption-kit.md) | How to start a new project with these practices, cheapest first, with skeletons to copy and equivalent tools for other stacks. |
| [lessons-learned.md](lessons-learned.md) | What went wrong or changed in MMX, the fix, and the general rule. Add new entries here. |

## The core ideas (one screen)

If you keep nothing else, keep these twelve.

1. **Write the vocabulary down, including the words to avoid.** One glossary. Each term has a
   definition and an `_Avoid_` list. Code, UI, specs, tests, tickets and PRs use the same words,
   and a reviewer (human or agent) can check them.
2. **Name your invariants.** A critical rule with a short name ("silence is never terminal") gets
   repeated in the glossary, an ADR, the reviewer's checklist, test names and proof scenarios.
   People and agents check a named rule. A rule nobody wrote down gets broken.
3. **Make the contract the source, and generate both sides from it.** Server interfaces and
   client types are generated from the API document. Nobody edits generated code. CI regenerates
   and typechecks, so front end/back end drift becomes a compile error.
4. **Keep specs alive, and make spec–code parity blocking.** Current behavior lives in capability
   specs. A change is a delta that gets merged in when it is done. The archive is history. A
   behavior change without its spec update is a defect, and a written list says what counts as
   "material".
5. **If a rule matters, make it fail the build.** Layer boundaries, test tagging, contract sync
   and spec validity are tests or CI gates. Agents take the path of least resistance, and rules
   that live only in prose drift. But gate only what is cheap to check and costly to break; for
   judgment calls, let an agent suggest and a human decide, so small changes stay cheap.
6. **Give every test one category, and every kind of change one narrow command.** A meta-test
   enforces the categories. A loop map says which command to run for which change. The full
   suite runs once, in CI. Agent TDD only works when feedback is fast and honest.
7. **Test each rule once, at the narrowest layer.** Business rules go in fast tests with
   in-memory fakes. Integration tests check only wiring and contract shape. Each async capability
   gets one end-to-end test.
8. **Layer the agent's context, and write only what it cannot work out itself.** Tool-agnostic
   rules, then a thin entry file, a glossary, a codebase map and memories, read in a fixed order.
   The "gotchas" are the most valuable lines.
9. **Plan in proportion to size.** Small work: TDD directly. Medium: a grilling interview, then a
   spec change. Large and unclear: a map of decision tickets, settled one at a time. Plan first;
   build later.
10. **The orchestrator delegates, checks, and is the only one who ticks tasks.** Role agents have
    their own model and effort. Each shared resource has one writer. Reports follow a fixed
    format and include red-test evidence. A log file makes it possible to resume.
11. **Guardrails are code, and that code is tested.** Hooks enforce what each role may run and
    write, block when in doubt, and come with a table of allowed and blocked commands.
12. **Show evidence, not claims.** Each test comes with red evidence. A reviewer with fresh
    context sees only the diff and the spec. The main scenarios are proven on the running app,
    with an automatic check deciding pass or fail. The PR body can be read in five minutes.

## What not to copy blindly

- **The whole pipeline at once.** The multi-agent flow (orchestrator, six roles, hooks, proof)
  pays off when changes are frequent and touch several layers. On a small project, start with
  the glossary, TDD with a loop map, and one fresh-context reviewer. See the stages in
  [adoption-kit.md](adoption-kit.md).
- **A prose copy of the API.** MMX keeps `api-v1.md` next to each `openapi.yaml`. It helps
  readers, but it doubles the maintenance and needs an agent to keep it aligned. Keep one only if
  people read it more than the YAML.
- **Several agent-tool folders.** MMX has `.claude/`, `.cursor/`, `.opencode/`, `.pi/` and
  `.agents/`. Each copy can drift ([lessons-learned.md](lessons-learned.md)). Pick one primary
  tool.
- **The specific tools.** ArchUnit, JUnit tags, Maven `-Dgroups`, OpenSpec and Serena are MMX's
  choices. The ideas carry over; the adoption kit lists equivalents.
- **Heavy process on a throwaway spike.** ADRs and parity rules are for code that must last. A
  spike can skip them, as long as it really is thrown away.

## Keeping this alive

- After a change, ask: did we learn something that would help another project? If yes, add a
  dated entry to [lessons-learned.md](lessons-learned.md): what happened, the fix, the general rule.
- When a lesson has proved itself more than once, move its rule into the right practice file and
  link back to the story.
- Keep MMX pointers as examples only. Each practice must still make sense without opening MMX.
