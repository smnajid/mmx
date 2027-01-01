# Remote delivery: cloud sessions, CI, and the Azure dev VM

How to deliver an MMX change without sitting at the VM. Read this before running
any test loop in a cloud session, and before starting or stopping the dev VM.

Three places can run work. They are not interchangeable.

| Place | Good for | Never |
|---|---|---|
| **Cloud session** (`claude.ai/code`, mobile) | Orchestration, OpenSpec artifacts, contracts, prose, `-Dgroups=fast`, frontend Vitest | Full reactor, proof on a running stack, Cypress |
| **GitHub Actions** (`.github/workflows/ci.yml`) | The authority on green: fast+architecture, integration, e2e, frontend — in parallel on every PR | Anything interactive |
| **Azure dev VM** | Proof on the running stack, cross-org smoke, screenshots | Routine test loops that CI already covers |

**The local laptop is resource-limited**: treat it like a cloud session, not like the VM.

## Which loop may run in a cloud session

Allowed, because they need no container and no broker:

    cd backend  && mvn test -Dgroups=fast
    cd backend  && mvn test -pl mmx-domain -Dtest=<Class>
    cd backend  && mvn test -pl mmx-application -Dtest=<Class>
    cd backend  && mvn test -pl mmx-adapter-in-rest -Dtest=<Class> -DskipOpenApiGenerate=true
    cd frontend && npm test
    openspec validate --all --strict
    cd frontend && npm run verify:contracts

**Do not** run `-Dgroups=integration`, `-Dgroups=e2e`, a bare `mvn test`, or `npm run e2e`
in a cloud session. Docker exists there, but Testcontainers support is unverified and a
failed container pull costs real quota for no signal. Push the branch and let CI answer.
Rule 4 of the orchestrate playbook already says the PR is what ticks the full-reactor task.

## `gh` is crippled in a cloud session

`gh pr` and `gh issue` fail with 403 (the GraphQL API is blocked by the session proxy).
REST works. So in a cloud session:

    # instead of: gh pr create --base main --body-file <f>
    gh api repos/{owner}/{repo}/pulls -f title="<t>" -f head="feat/<change>" -f base=main -F body=@<f>

    # instead of: gh pr checks <url> --watch
    gh api repos/{owner}/{repo}/commits/<sha>/check-runs --jq '.check_runs[]|"\(.name) \(.status) \(.conclusion)"'

`gh api` is also how a cloud session reaches the VM workflow (next section).
Git pushes work normally.

## The dev VM: start it, lease it, let it go

The VM **cannot start itself**. Starting always goes through `.github/workflows/vm.yml`.

    # from a terminal
    gh workflow run vm.yml -f action=start -f reason="proof for <change>"

    # from a cloud session (REST only)
    gh api repos/{owner}/{repo}/actions/workflows/vm.yml/dispatches \
       -f ref=main -f 'inputs[action]=start' -f 'inputs[reason]=proof for <change>'

Then poll `gh api repos/{owner}/{repo}/actions/workflows/vm.yml/runs --jq '.workflow_runs[0].conclusion'`
and read the run summary for the public IP.

**On the VM, hold a lease for as long as you need it** — the idle guard will not
deallocate under a live lease:

    scripts/vm-lease.sh take 45     # before a proof run or a stack launch
    scripts/vm-lease.sh release     # as soon as the evidence is captured

**Stopping has three layers**, because the expensive failure is a session that dies
with the VM up:

1. Explicit: `action=deallocate` on the workflow, or the owner's `dev-vm-stop` from their
   laptop (which does a real `az vm deallocate --no-wait`, not a guest shutdown).
2. `scripts/vm-idle-guard.sh` on the VM (systemd timer, every 5 min): no login, no build,
   no stack, no lease, for 15 minutes → it asks the workflow to deallocate. The Claude
   remote agent (`~/.claude/remote/srv/<hash>/server`) does not count as work: it starts at
   boot and never exits, so counting it would hold the VM up for ever. A Claude CLI
   session counts only while it is active: a transcript write in the last 30 minutes
   (`MMX_CLAUDE_IDLE_MIN`), or a command still running. So a forgotten session lets the
   VM go about 45 minutes after its last activity; take a lease if a session must wait
   longer than that. `scripts/test-vm-guard-probe.sh` covers these distinctions.
3. Automation Account `azure-vm1-autostop`, runbook `StopDevVmDeallocate`, schedule
   `EveryTwoHours`, in resource group `devenv`. It runs outside the guest OS.

Layer 2 is the one that saves money. Without it, an abandoned session keeps the VM
allocated and billed until layer 3 fires — up to two hours of waste per abandonment.

**The VM has no managed identity, by design.** Layer 2 reaches Azure through GitHub
Actions, which holds the credentials via OIDC, so this box needs no Azure rights at all —
only an authenticated `gh`. Do not "fix" this by assigning the VM an identity.

### The 2-hour window slides — never compute it

Layer 3 is `frequency=Hour, interval=2, Etc/UTC`, anchored on a `startTime` that
`dev-vm-start` and `dev-vm-snooze-autostop` **rewrite to now+2h**. There is no cron and no
fixed anchor: recorded fires have landed on 17:18, 19:18, 21:23, 02:43 and 11:42 UTC.
Deriving the next fire from the wall clock gives a confidently wrong answer.

A lease cannot veto layer 3 — `scripts/vm-lease.sh` is a file inside the guest. So check
the window before committing to VM-side work:

    scripts/vm-window.py                     # minutes left, and which source it used
    scripts/vm-window.py --need 45           # exit 1 if 45 minutes do not fit
    scripts/vm-window.py --how-to-read       # the ARM call for the authoritative value

With no `--next-run` it falls back to **boot time + 2h** and says so on stderr. That is a
deliberate under-estimate: `dev-vm-start` snoozes to now+2h, and any later snooze only
pushes the real fire further away. It errs towards refusing work, never towards promising
time that does not exist. When the authoritative value matters, read it from ARM and pass
it as `--next-run` or `$MMX_VM_NEXT_RUN`.

`vm-lease.sh take <n>` runs that check and **refuses a lease that outlives the window**
(`--force` overrides). A refusal is not an error to work around: split the capture, or
wait for the next window.

Install the guard once: `sudo scripts/systemd/install-vm-guard.sh`. It checks `gh` and
prints the GitHub variables and secrets the workflow still needs. Until those exist,
layer 2 detects idleness but cannot act, and layer 3 is the only protection.

## Gates stay exactly two

`.claude/skills/orchestrate/SKILL.md` defines them and this document adds none:

- **G1 Spec** — the user approves spec + proof plan + standing permissions, in one message.
- **G2 Merge** — the user reads the proof in the PR and merges on GitHub. Agents never merge.

Everything between the gates runs without asking, including starting and deallocating
the VM. Treat "may start the dev VM for proof, and deallocate it after" as part of the
stack permission the user grants at G1; do not ask again at proof time.

**A scheduled run can never pass G1.** It may only resume a change whose spec commit
(`feat(<change>): spec`, orchestrate rule 6) already exists on `feat/<change>`. No spec
commit means G1 has not happened: the run reports and stops.

Note that `.scratch/` is gitignored, so `.scratch/orchestrate/<change>/log.md` does **not**
travel to a cloud session. The spec commit on the branch is the portable G1 receipt; the
log is local colour only. A resuming agent reconstructs state from `tasks.md`, the branch
commits and the PR, per orchestrate rule 10.

## Cloud environment setup

`scripts/cloud-setup.sh` is the environment's setup script (installs JDK 25, warms the
Maven and npm caches). Cloud environments are configured in the UI at `claude.ai/code`,
not from a file in this repo — network access, setup script and environment variables
live in the environment dialog. Keep `CYPRESS_INSTALL_BINARY=0` there.

**The file here is the source; the dialog holds a copy.** Changing the script in this
repo changes nothing until someone pastes it into the environment again.

A failing setup script kills the run before the agent takes a single turn: a scheduled
sweep then reports `Setup script failed with exit code 1` with `turns=0` and no other
clue, because the condensed run log truncates long apt output before the failing
command. So the script names the step it is on, names the command that fails, resolves
the checkout instead of trusting `$PWD` (the environment may clone the repo more than
once), and treats a cold cache as a warning rather than a failure.
`scripts/test-cloud-setup.sh` covers those guarantees.
