#!/usr/bin/env python3
"""
How long until the Azure-side scheduled deallocate fires?

The dev VM is deallocated by Automation Account `azure-vm1-autostop`, runbook
`StopDevVmDeallocate`, schedule `EveryTwoHours` (frequency=Hour, interval=2,
Etc/UTC). That schedule runs OUTSIDE the guest OS: `scripts/vm-lease.sh` cannot
veto it, and it deallocates whatever is running, proof capture included.

**The anchor slides.** Azure derives the runs from `startTime`, and `startTime`
is rewritten to now+2h on every `dev-vm-start` and `dev-vm-snooze-autostop`. So
the next fire is NOT derivable from the wall clock; recorded runs have landed on
17:18, 19:18, 21:23, 02:43, 11:42 UTC. Never compute it from a cron.

Sources, best first:
  --next-run ISO8601   authoritative, from ARM (see --how-to-read below)
  $MMX_VM_NEXT_RUN     same, exported by whoever queried ARM
  boot time + 2h       conservative estimate: dev-vm-start snoozes to now+2h, so
                       the first fire of a session is about boot+2h. A later
                       snooze only pushes it further away, never nearer — so the
                       estimate errs towards refusing work, never towards
                       promising time that does not exist.

  scripts/vm-window.py              # human line
  scripts/vm-window.py --json
  scripts/vm-window.py --need 45    # exit 1 if 45 minutes do not fit
"""
import argparse, datetime, json, os, pathlib, sys

UTC = datetime.timezone.utc
INTERVAL_HOURS = 2
HOW_TO_READ = (
    "az rest --method get --url "
    "'https://management.azure.com/subscriptions/<sub>/resourceGroups/devenv/providers/"
    "Microsoft.Automation/automationAccounts/azure-vm1-autostop/schedules/EveryTwoHours"
    "?api-version=2023-11-01' --query properties.nextRun -o tsv"
)


def parse_iso(text):
    return datetime.datetime.fromisoformat(text.replace("Z", "+00:00"))


def boot_epoch():
    """Epoch second this machine booted, from /proc/stat btime."""
    try:
        for line in pathlib.Path("/proc/stat").read_text().splitlines():
            if line.startswith("btime "):
                return int(line.split()[1])
    except OSError:
        pass
    return None


def main():
    ap = argparse.ArgumentParser(add_help=True)
    ap.add_argument("--now", type=int, default=None, help="epoch seconds, for tests")
    ap.add_argument("--next-run", default=None,
                    help="authoritative next fire, ISO8601 (from ARM)")
    ap.add_argument("--boot-time", type=int, default=None, help="epoch seconds, for tests")
    ap.add_argument("--no-boot-fallback", action="store_true",
                    help="do not fall back to the boot-time estimate")
    ap.add_argument("--json", action="store_true")
    ap.add_argument("--need", type=int, default=None,
                    help="minutes of work planned; exit 1 if they do not fit")
    ap.add_argument("--how-to-read", action="store_true",
                    help="print the ARM call that gives the authoritative nextRun")
    args, unknown = ap.parse_known_args()

    if unknown:
        hint = ""
        if any(u.startswith("--cron") for u in unknown):
            hint = ("\nThere is no cron: the schedule is frequency=Hour/interval=2 "
                    "anchored on a startTime that slides. Pass --next-run instead.")
        print(f"vm-window: unsupported argument(s): {' '.join(unknown)}{hint}", file=sys.stderr)
        return 2

    if args.how_to_read:
        print(HOW_TO_READ)
        return 0

    now = args.now if args.now is not None else int(datetime.datetime.now(UTC).timestamp())

    # --- resolve the next fire, best source first ----------------------------
    source, fire = None, None
    explicit = args.next_run or os.environ.get("MMX_VM_NEXT_RUN")
    if explicit:
        try:
            fire = int(parse_iso(explicit).timestamp())
        except ValueError as e:
            print(f"vm-window: cannot parse --next-run {explicit!r}: {e}", file=sys.stderr)
            return 2
        source = "explicit"
    elif not args.no_boot_fallback:
        boot = args.boot_time if args.boot_time is not None else boot_epoch()
        if boot is not None:
            fire = boot + INTERVAL_HOURS * 3600
            source = "boot-estimate"

    if fire is None:
        print("vm-window: next deallocate is UNKNOWN — no nextRun given and no boot time.\n"
              f"Read the authoritative value with:\n  {HOW_TO_READ}\n"
              "then pass it as --next-run or $MMX_VM_NEXT_RUN.", file=sys.stderr)
        return 2

    minutes_left = max(0, (fire - now) // 60)
    fire_iso = datetime.datetime.fromtimestamp(fire, UTC).strftime("%Y-%m-%dT%H:%M:%SZ")

    if source == "boot-estimate":
        print(f"vm-window: ESTIMATE from boot time + {INTERVAL_HOURS}h, not the real "
              f"schedule. A snooze since boot pushes the real fire later. "
              f"Authoritative value:\n  {HOW_TO_READ}", file=sys.stderr)

    if args.json:
        print(json.dumps({"minutes_left": minutes_left,
                          "next_deallocate_utc": fire_iso,
                          "source": source}))
    else:
        print(f"{minutes_left} min before the scheduled deallocate "
              f"({fire_iso}, source: {source})")

    if minutes_left == 0:
        print("vm-window: that window has already elapsed — read a fresh nextRun.",
              file=sys.stderr)
        return 1

    if args.need is not None and args.need > minutes_left:
        print(f"vm-window: {args.need} min of work does NOT fit in {minutes_left} min "
              f"— it will be cut off at {fire_iso}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
