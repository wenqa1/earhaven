"""Require executed Android media-identity migration tests in Gradle's JUnit report."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

CLASS = "com.earhaven.rebuild.LocalLibraryStoreTest"


def verify(report):
    suite = ET.parse(report).getroot()
    tests = [case for case in suite.findall("testcase") if case.get("classname") == CLASS]
    names = {case.get("name") for case in tests}
    if suite.tag != "testsuite" or len(tests) < 3 or len(names) != len(tests) or not all(names):
        raise ValueError(f"{CLASS}: expected at least three distinct native migration tests")
    if any(case.find(status) is not None for case in tests for status in ("failure", "error", "skipped")):
        raise ValueError(f"{CLASS}: a native migration test failed or did not run")
    return len(tests)


def main():
    if len(sys.argv) != 2:
        raise SystemExit("Usage: check_migration_junit.py <Gradle test-results directory>")
    report = Path(sys.argv[1]) / f"TEST-{CLASS}.xml"
    try:
        count = verify(report)
    except (OSError, ET.ParseError, ValueError) as error:
        raise SystemExit(f"Android migration check failed: {error}")
    print(f"Android: {count} {CLASS} tests executed and passed.")


if __name__ == "__main__":
    main()
