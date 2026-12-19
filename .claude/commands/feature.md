---
description: Mobile-friendly entry point - grill a feature idea, spec it, then run the pipeline to a PR
argument-hint: "<what you want to build, in your own words>"
---

Mobile entry point. The user is on a phone: **minimise round trips and keep every
message short enough to read on one screen.** No tables wider than three columns,
no long code blocks.

Read `docs/agents/remote-delivery.md` first: it says which test loops you may run
here, how `gh` is limited in a cloud session, and the dev VM rules.

`$ARGUMENTS` is the raw feature idea.

## Step 1 — Grill, once

Read `CONTEXT.md` and the relevant contract under `contracts/` before asking anything,
so you do not ask what the repo already answers.

Then send **exactly one message** with the open questions that actually change the
design, numbered, at most five, each answerable in a few words. Include your own
recommended answer for each, so "ok" is a valid reply. State the ubiquitous-language
terms you will use (hub vs client, routed order, leg A / leg B).

If the idea has no real open questions, say so and skip straight to step 2.

## Step 2 — Spec

Run the OpenSpec proposal for the agreed shape (`/opsx:propose` behaviour): proposal,
design, delta specs, tasks. Then `openspec validate <change> --strict`.

## Step 3 — Hand to the pipeline

Invoke `/orchestrate <change-name>`. From here the orchestrate playbook owns the run,
including its two gates. Do not add a third gate.

Tell the user, in two lines, the change name and that the next thing they must do is
answer G1.

## Mobile rules for the whole run

- Progress lines: one short sentence per phase, no tables.
- At G1, put the approval question **last** in the message, after the summary, so it is
  the first thing visible above the keyboard.
- Never ask a question you can answer from `CONTEXT.md`, the contracts, or a default
  written in the orchestrate playbook.
- If the dev VM is needed for proof, start it, lease it, capture, deallocate — and say
  so in one line. That permission came with G1; do not ask again.
