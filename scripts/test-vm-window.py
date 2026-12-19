#!/usr/bin/env python3
"""Tests for scripts/vm-window.py. Run: python3 scripts/test-vm-window.py

The schedule is Automation Account "EveryTwoHours": frequency=Hour, interval=2,
derived from startTime, and startTime is rewritten to now+2h on every
dev-vm-start / dev-vm-snooze-autostop. There is no cron and no fixed anchor,
so the window is never computed from the wall clock.
"""
import subprocess, sys, json, calendar, datetime, pathlib

HERE = pathlib.Path(__file__).resolve().parent
WINDOW = HERE / "vm-window.py"
fails = []


def epoch(y, mo, d, h, mi):
    return calendar.timegm(datetime.datetime(y, mo, d, h, mi).timetuple())


def run(args, expect_rc=0):
    p = subprocess.run([sys.executable, str(WINDOW), *args],
                       capture_output=True, text=True)
    if p.returncode != expect_rc:
        raise AssertionError(f"exit {p.returncode} (wanted {expect_rc}): "
                             f"{p.stdout.strip()} {p.stderr.strip()}")
    want_json = "--json" in args
    return (json.loads(p.stdout) if want_json and p.stdout.strip() else {}), p.stderr


def check(label, got, want):
    if got != want:
        fails.append(f"{label}: expected {want}, got {got}")


NOW = epoch(2026, 12, 19, 12, 30)

# --- authoritative nextRun from ARM / the laptop wins ------------------------
out, _ = run(["--json", "--now", str(NOW), "--next-run", "2026-12-19T14:01:00Z"])
check("explicit nextRun 14:01 at 12:30 -> 91 min", out["minutes_left"], 91)
check("explicit source is authoritative", out["source"], "explicit")

# --- boot-time estimate, used when nothing authoritative is available --------
# dev-vm-start rewrites startTime to now+2h, so the first fire is ~boot+2h.
BOOT = epoch(2026, 12, 19, 11, 45)
out, err = run(["--json", "--now", str(NOW), "--boot-time", str(BOOT)])
check("boot 11:45 + 2h, now 12:30 -> 75 min", out["minutes_left"], 75)
check("boot estimate is labelled", out["source"], "boot-estimate")
if "estimate" not in err.lower():
    fails.append("boot estimate: expected a warning on stderr, got none")

# explicit beats the estimate when both are given
out, _ = run(["--json", "--now", str(NOW), "--boot-time", str(BOOT),
              "--next-run", "2026-12-19T16:00:00Z"])
check("explicit overrides boot estimate", out["source"], "explicit")

# --- a window that already elapsed is not a window ---------------------------
out, _ = run(["--json", "--now", str(NOW), "--next-run", "2026-12-19T12:00:00Z"],
             expect_rc=1)
check("elapsed window -> 0 min", out["minutes_left"], 0)

# --- no source at all: refuse to guess ---------------------------------------
_, err = run(["--json", "--now", str(NOW), "--no-boot-fallback"], expect_rc=2)
if "unknown" not in err.lower():
    fails.append("no source: expected 'unknown' on stderr, got " + repr(err.strip()))

# --- --need gates on the window ----------------------------------------------
run(["--now", str(NOW), "--next-run", "2026-12-19T14:01:00Z", "--need", "45"])
run(["--now", str(NOW), "--next-run", "2026-12-19T14:01:00Z", "--need", "120"],
    expect_rc=1)

# --- a cron expression is no longer accepted ---------------------------------
p = subprocess.run([sys.executable, str(WINDOW), "--cron", "0 */2 * * *"],
                   capture_output=True, text=True)
if p.returncode == 0:
    fails.append("--cron: expected rejection, got 0")

if fails:
    print("FAILED")
    for f in fails:
        print("  -", f)
    sys.exit(1)
print("test-vm-window: 11 passed, 0 failed")
