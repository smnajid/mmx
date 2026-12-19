#!/usr/bin/env python3
"""Mutation-test only what a change touched in mmx-domain / mmx-application.

Usage: scripts/mutation-changed.py [BASE]   (default BASE: origin/main)

Runs PIT (backend/pom.xml pluginManagement) on the main classes changed since
merge-base(BASE, HEAD), working tree and untracked files included, with the `fast`
tests. Fails when a mutant on a changed line SURVIVED or had NO_COVERAGE: a test that
only ever failed to compile has then not been seen catching wrong behaviour.
Exit 0 = every mutant on a changed line was killed; 1 = survivors listed; 2 = error.
"""
import pathlib
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

MODULES = ("mmx-domain", "mmx-application")
SRC_ROOTS = tuple(f"backend/{m}/src/main/java" for m in MODULES)
NOT_KILLED = {"SURVIVED", "NO_COVERAGE"}
HUNK = re.compile(r"^@@ -\S+ \+(\d+)(?:,(\d+))? @@")


def changed_lines(diff_text):
    """{path: {new-side line numbers}} from `git diff -U0` output."""
    changed, path = {}, None
    for line in diff_text.splitlines():
        if line.startswith("+++ "):
            target = line[4:]
            path = target[2:] if target.startswith("b/") else None
        elif path and (m := HUNK.match(line)):
            start, count = int(m.group(1)), int(m.group(2) or 1)
            if count:
                changed.setdefault(path, set()).update(range(start, start + count))
    return changed


def target_classes(java_path):
    """PIT targetClasses globs for a changed main source file, or [] if out of scope."""
    for root in SRC_ROOTS:
        if java_path.startswith(root + "/") and java_path.endswith(".java"):
            fqn = java_path[len(root) + 1:-len(".java")].replace("/", ".")
            return [fqn, fqn + "$*"]
    return []


def mutations_on_changed_lines(mutations_xml, src_root, changed):
    """Every PIT mutation whose source line is in `changed`, as dicts."""
    found = []
    for m in ET.fromstring(mutations_xml).iter("mutation"):
        package = m.findtext("mutatedClass").split("$")[0].rpartition(".")[0]
        path = f"{src_root}/{package.replace('.', '/')}/{m.findtext('sourceFile')}"
        line = int(m.findtext("lineNumber"))
        if line in changed.get(path, ()):
            found.append({"file": path, "line": line, "status": m.get("status"),
                          "mutator": m.findtext("mutator").rpartition(".")[2],
                          "description": m.findtext("description")})
    return found


def survivors_on_changed_lines(mutations_xml, src_root, changed):
    return [m for m in mutations_on_changed_lines(mutations_xml, src_root, changed)
            if m["status"] in NOT_KILLED]


def _git(*args, cwd):
    return subprocess.run(["git", *args], cwd=cwd, check=True, capture_output=True, text=True).stdout


def main(argv):
    base = argv[1] if len(argv) > 1 else "origin/main"
    root = pathlib.Path(_git("rev-parse", "--show-toplevel", cwd=".").strip())
    merge_base = _git("merge-base", base, "HEAD", cwd=root).strip()
    changed = changed_lines(_git("diff", "-U0", "--no-color", merge_base, "--", *SRC_ROOTS, cwd=root))
    for path in _git("ls-files", "--others", "--exclude-standard", "--", *SRC_ROOTS, cwd=root).split():
        changed[path] = set(range(1, len((root / path).read_text().splitlines()) + 1))
    changed = {p: lines for p, lines in changed.items() if target_classes(p)}
    if not changed:
        print(f"mutation-changed: no changed main classes in {', '.join(MODULES)} since {base}")
        return 0

    modules = sorted({p.split("/")[1] for p in changed})
    targets = sorted({c for p in changed for c in target_classes(p)})
    print(f"mutation-changed: PIT on {len(changed)} file(s) in {', '.join(modules)} since {base}")
    run = subprocess.run(
        ["mvn", "-q", "-ntp", "-pl", ",".join(modules), "test-compile",
         "org.pitest:pitest-maven:mutationCoverage", "-DtargetClasses=" + ",".join(targets),
         "-DtargetTests=com.mmx.*", "-DfailWhenNoMutations=false"],
        cwd=root / "backend", capture_output=True, text=True)
    log = root / "backend/target/mutation-changed.log"
    log.parent.mkdir(exist_ok=True)
    log.write_text(run.stdout + run.stderr)
    if run.returncode:
        print(f"mutation-changed: PIT run failed; full log: {log}", file=sys.stderr)
        return 2

    on_changed = []
    for module in modules:
        report = root / "backend" / module / "target/pit-reports/mutations.xml"
        if report.exists():
            on_changed += mutations_on_changed_lines(report.read_text(), f"backend/{module}/src/main/java", changed)
    survivors = [m for m in on_changed if m["status"] in NOT_KILLED]
    for s in survivors:
        print(f"  {s['file']}:{s['line']} {s['status']} {s['mutator']}: {s['description']}")
    print(f"mutation-changed: {len(on_changed)} mutant(s) on changed lines, {len(survivors)} not killed")
    return 1 if survivors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
