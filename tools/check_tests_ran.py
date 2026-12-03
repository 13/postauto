#!/usr/bin/env python3
"""Fail if a declared @Test method never shows up in the JUnit XML results.

JUnit silently skips Kotlin @Test functions whose body returns non-Unit
(e.g. `fun x() = runBlocking { ... }`). Skipped testcases count as ran.
Run after the gradle tests (including `-p buildSrc test`), from the repo root.
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC_DIRS = ["android/shared/src/commonTest", "android/shared/src/jvmTest", "android/app/src/test",
            "android/buildSrc/src/test"]
RESULT_GLOBS = [
    "android/shared/build/test-results/jvmTest/*.xml",
    "android/app/build/test-results/testDebugUnitTest/*.xml",
    "android/buildSrc/build/test-results/test/*.xml",
]

CLASS_RE = re.compile(r"\bclass\s+(\w+)")
TEST_RE = re.compile(
    r"@Test\b(?:\([^)]*\))?(?:\s+@\w+(?:\([^)]*\))?)*\s+(?:(?:public|internal|private|protected|open|override|suspend)\s+)*fun\s+"
    r"(?:`([^`]+)`|(\w+))\s*\("
)


def declared_tests(text, stem=None):
    """Return a list of (class simple name, method name) declared in Kotlin source.

    A test belongs to the class named like the file (stem) when the file declares one,
    otherwise to the closest preceding class (helper classes may precede the test class).
    """
    classes = [(m.start(), m.group(1)) for m in CLASS_RE.finditer(text)]
    found = []
    for m in TEST_RE.finditer(text):
        owner = stem if stem in [n for _, n in classes] else None
        if owner is None:
            for pos, name in classes:
                if pos < m.start():
                    owner = name
        if owner is not None:
            found.append((owner, m.group(1) or m.group(2)))
    return found


def ran_tests(xml_files):
    """Return the set of (class simple name, method name) in JUnit XML files."""
    ran = set()
    for f in xml_files:
        for tc in ET.parse(f).getroot().iter("testcase"):
            cls = (tc.get("classname") or "").replace("$", ".").rsplit(".", 1)[-1]
            ran.add((cls, tc.get("name") or ""))
    return ran


def normalize(name):
    # KMP results name tests "foo()[jvm]"; plain JVM uses "foo()" or "foo"
    name = re.sub(r"\[[^\]]*\]$", "", name)
    return name[:-2] if name.endswith("()") else name


def main():
    declared = []
    for d in SRC_DIRS:
        for f in sorted((ROOT / d).rglob("*.kt")):
            declared += [(f, c, n) for c, n in declared_tests(f.read_text(encoding="utf-8"), f.stem)]
    xml_files = [p for g in RESULT_GLOBS for p in sorted(ROOT.glob(g))]
    if not xml_files:
        print("check_tests_ran: no JUnit XML results found; run the gradle tests first", file=sys.stderr)
        return 1
    ran = {(c, normalize(n)) for c, n in ran_tests(xml_files)}
    missing = [(f, c, n) for f, c, n in declared if (c, n) not in ran]
    print(f"check_tests_ran: {len(declared)} declared, {len(ran)} in results, {len(missing)} never ran")
    for f, c, n in missing:
        print(f"  NOT RUN: {c}.{n}  ({f.relative_to(ROOT)})")
    return 1 if missing else 0


if __name__ == "__main__":
    sys.exit(main())
