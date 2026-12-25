#!/usr/bin/env python3
"""Prints how many unit tests ran, from the XML files that Gradle leaves behind."""
import glob
import sys
import xml.etree.ElementTree as ET

total = failed = skipped = 0
for path in glob.glob("app/build/test-results/testDebugUnitTest/*.xml"):
    suite = ET.parse(path).getroot()
    total += int(suite.get("tests"))
    failed += int(suite.get("failures")) + int(suite.get("errors"))
    skipped += int(suite.get("skipped"))
    for case in suite.iter("testcase"):
        for kind in ("failure", "error", "skipped"):
            if case.find(kind) is not None:
                print(f"{kind}: {case.get('classname')} > {case.get('name')}")
print(f"Unit tests: {total} run, {total - failed - skipped} passed, {failed} failed, {skipped} skipped")
sys.exit(0 if total else 1)
