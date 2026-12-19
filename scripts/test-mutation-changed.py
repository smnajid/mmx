#!/usr/bin/env python3
"""Table test for mutation-changed.py. Run: python3 scripts/test-mutation-changed.py"""
import importlib.util
import pathlib
import sys
import unittest

sys.dont_write_bytecode = True  # keep scripts/ free of __pycache__

_spec = importlib.util.spec_from_file_location(
    "mutation_changed", pathlib.Path(__file__).with_name("mutation-changed.py"))
mc = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mc)

SRC = "backend/mmx-application/src/main/java"
SVC = f"{SRC}/com/mmx/order/application/service/Svc.java"

DIFF = f"""diff --git a/{SVC} b/{SVC}
--- a/{SVC}
+++ b/{SVC}
@@ -10,0 +11,3 @@ class Svc {{
+  added
+  added
+  added
@@ -40 +43 @@ void m() {{
-  old
+  new
@@ -60,2 +62,0 @@ void gone() {{
-  deleted
-  deleted
diff --git a/backend/mmx-application/src/main/java/com/mmx/Gone.java b/backend/mmx-application/src/main/java/com/mmx/Gone.java
deleted file mode 100644
--- a/backend/mmx-application/src/main/java/com/mmx/Gone.java
+++ /dev/null
@@ -1,2 +0,0 @@
-gone
-gone
"""


def mutation(status, line, cls="com.mmx.order.application.service.Svc", source="Svc.java"):
    return (f"<mutation detected='{str(status == 'KILLED').lower()}' status='{status}'>"
            f"<sourceFile>{source}</sourceFile><mutatedClass>{cls}</mutatedClass>"
            f"<mutatedMethod>m</mutatedMethod><lineNumber>{line}</lineNumber>"
            f"<mutator>X</mutator><description>d{line}</description></mutation>")


class ChangedLines(unittest.TestCase):
    def test_hunks(self):
        self.assertEqual(mc.changed_lines(DIFF), {SVC: {11, 12, 13, 43}})


class TargetClasses(unittest.TestCase):
    cases = [
        (SVC, ["com.mmx.order.application.service.Svc",
               "com.mmx.order.application.service.Svc$*"]),
        ("backend/mmx-domain/src/main/java/com/mmx/order/domain/Order.java",
         ["com.mmx.order.domain.Order", "com.mmx.order.domain.Order$*"]),
        ("backend/mmx-application/src/test/java/com/mmx/SvcTest.java", []),
        ("backend/mmx-adapter-in-rest/src/main/java/com/mmx/X.java", []),
        ("frontend/src/app/x.ts", []),
    ]

    def test_table(self):
        for path, want in self.cases:
            with self.subTest(path=path):
                self.assertEqual(mc.target_classes(path), want)


class Survivors(unittest.TestCase):
    def report(self, *mutations):
        return "<mutations>" + "".join(mutations) + "</mutations>"

    def test_table(self):
        changed = {SVC: {11, 12, 13, 43}}
        cases = [
            ("killed on a changed line", mutation("KILLED", 12), []),
            ("survived on a changed line", mutation("SURVIVED", 12), [(SVC, 12, "SURVIVED")]),
            ("no coverage on a changed line", mutation("NO_COVERAGE", 43), [(SVC, 43, "NO_COVERAGE")]),
            ("survived on an unchanged line", mutation("SURVIVED", 20), []),
            ("timed out counts as killed", mutation("TIMED_OUT", 11), []),
            ("inner class maps to the outer file",
             mutation("SURVIVED", 13, cls="com.mmx.order.application.service.Svc$Inner"),
             [(SVC, 13, "SURVIVED")]),
        ]
        for name, m, want in cases:
            with self.subTest(name):
                got = [(s["file"], s["line"], s["status"])
                       for s in mc.survivors_on_changed_lines(self.report(m), SRC, changed)]
                self.assertEqual(got, want)


if __name__ == "__main__":
    unittest.main()
