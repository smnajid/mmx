Status: needs-triage
Kind: risk
Found: 2026-12-22 in show-awaiting-hub-age (P6, proof could not be captured)

# A cloud session can start the dev VM but cannot run anything on it

## Modules / files

- `.github/workflows/vm.yml`
- `docs/agents/remote-delivery.md` ("The dev VM: start it, lease it, let it go")
- `.claude/skills/orchestrate/SKILL.md` (P6 proof), `.claude/skills/feature/SKILL.md`

## Problem

`/feature` is the mobile entry point and runs in a cloud session. Its brief says that if the dev VM is needed
for proof, the agent should "start it, lease it, capture, deallocate", and that this permission comes with G1.

A cloud session cannot do the capture. `vm.yml` only starts/deallocates the VM and echoes its public IP; there
is no run-command step, and the container has no `~/.ssh`. `remote-delivery.md` itself says the only
cloud-session route is that REST dispatch. The VM is driven by a Claude remote agent running **on** the VM,
i.e. a session the user starts there.

So in a cloud session, P6 proof is unreachable, and acting on the G1 permission as written would allocate a
billed VM and capture nothing. `show-awaiting-hub-age` therefore shipped with its UI scenario unproven: the
"Awaiting hub" column and its Overdue chip have never been rendered in a browser.

This is a gap in the pipeline, not in any one change — and it bites hardest in exactly the workflow designed
for mobile use, where the user is least able to run the stack themselves.

## Decision

Options, cheapest first:

1. **Say so in the docs.** Have `remote-delivery.md` and the `/feature` brief state plainly that a cloud
   session cannot capture stack proof, so G1 offers a tests-only proof plan instead of implying the VM path.
2. **Give the workflow a run step.** Add an `action=run` input to `vm.yml` (Azure `az vm run-command`, which
   the workflow's OIDC credentials already permit) so a cloud session can drive a capture script on the VM.
3. **Hand off.** Have P6 ask the user to run `/orchestrate --from=P6` from a session on the VM.

Option 2 is the only one that actually restores proof for mobile delivery; option 1 is honest and costs
nothing. Doing neither leaves every mobile-delivered change shipping with its UI unproven.
