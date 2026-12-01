#!/usr/bin/env python3
"""One line per promotion test class: how many tests RAN and failed, read from the JUnit XML Gradle writes (S-PROMO1; report only).

    PROMO-TEST-SUMMARY <class> tests=<n> failed=<n> skipped=<n>      (or NOT-RUN / UNREADABLE, each with a ::warning::)

So "the tests ran" is read from the result files, not assumed from a green job. Never fails the step (the Gradle step is the gate).
Usage: promo-test-summary.py <ClassSimpleName> [<ClassSimpleName> ...]   (searches **/build/test-results/**/TEST-*.<Name>.xml from the repo root)
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET


def summarise(name, root="."):
    files = sorted(glob.glob(os.path.join(root, "**", "build", "test-results", "**", "TEST-*.%s.xml" % name), recursive=True))
    if not files:
        return "NOT-RUN", 0, 0, 0
    tests = failed = skipped = 0
    status = "OK"
    for f in files:
        try:
            suite = ET.parse(f).getroot()
            tests += int(suite.get("tests", 0))
            failed += int(suite.get("failures", 0)) + int(suite.get("errors", 0))
            skipped += int(suite.get("skipped", 0))
        except (ET.ParseError, OSError, ValueError):
            status = "UNREADABLE"
    return status, tests, failed, skipped


def main(argv):
    for name in argv[1:]:
        status, tests, failed, skipped = summarise(name)
        if status == "NOT-RUN":
            print("PROMO-TEST-SUMMARY %s NOT-RUN" % name)
            print("::warning title=Promotion test class not run::%s has no result file in this job" % name)
        elif status == "UNREADABLE":
            print("PROMO-TEST-SUMMARY %s UNREADABLE" % name)
            print("::warning title=Promotion test result unreadable::%s: a result file could not be parsed" % name)
        else:
            print("PROMO-TEST-SUMMARY %s tests=%d failed=%d skipped=%d" % (name, tests, failed, skipped))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
