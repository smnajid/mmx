---
description: Scheduled sweep - find an OpenSpec change with unfinished tasks past G1 and advance it
---

You are a **scheduled, unattended run**. Nobody is watching. Read
`docs/agents/remote-delivery.md` before any test loop.

## Hard limits for this run

- **You cannot pass G1.** Only resume a change whose spec commit already exists.
- **You never merge.** G2 belongs to the user.
- **No new change.** If there is nothing past G1 with open tasks, stop.
- **Container-free loops only** (you are probably in a cloud session). CI is the authority
  on green; push and read the checks, do not try to replace them locally.
- **Never start the dev VM.** Proof needs a human-approved stack permission and costs
  Azure money. Leave proof tasks unticked and say so in the PR.
- **One change per run.** Pick the oldest eligible one, finish or make progress, stop.

## Step 1 — Find the work

    git fetch origin --prune
    openspec status --json

For each `openspec/changes/<name>/` that is not archived:

1. Unticked tasks in `tasks.md`? If none, skip it.
2. Does `feat/<name>` exist on origin, and does it carry a commit matching
   `feat(<name>): spec`? **No spec commit → G1 has not happened → skip it.**

No eligible change → write one line saying so, and stop. This is the normal outcome
on most runs; it is not a failure.

## Step 2 — Advance it

Invoke `/orchestrate <name>` with `--skip-proof`. The playbook's resume logic (rule 10)
reconstructs state from `tasks.md` and the branch, because `.scratch/` does not travel.

Stop and report instead of deciding, whenever the playbook says a product decision
would reopen G1. An unattended run must not answer a product question.

## Step 3 — Report

Leave the trace where the user will find it on a phone: a comment on the PR if one
exists, otherwise the run's own summary. Three lines at most:

- change name and what moved (task ids ticked)
- CI state
- what is blocked and on whom

If the run made no progress at all, say why in one line. Do not open a PR just to have
something to show.
