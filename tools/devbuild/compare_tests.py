"""Runs the same test classes through Gradle and through tests.py, and reports where they differ.

    python -I CrystalGraphics/tools/devbuild/compare_tests.py                  a random pick from each test set
    python -I CrystalGraphics/tools/devbuild/compare_tests.py --count 40       a bigger one
    python -I CrystalGraphics/tools/devbuild/compare_tests.py --seed 7         another one

The same classes, in one JVM a set as Gradle runs them: the tests that failed by name, and how many ran. It builds
with Gradle, so it takes minutes.
"""
import argparse
import glob
import os
import random
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ElementTree

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from tests import ROOT, SETS, project  # noqa: E402  (beside this file, which -I keeps off the path)


def classes(module, source_set):
    """Every concrete test class of a set."""
    root = os.path.join(ROOT, module, "src", source_set, "java")
    found = []
    for folder, _, names in os.walk(root):
        for name in names:
            path = os.path.join(folder, name)
            if name.endswith("Test.java"):
                with open(path, encoding="utf-8", errors="replace") as f:
                    text = f.read()
                if "@Test" in text and not re.search(r"\babstract\s+class\b", text):
                    found.append(os.path.relpath(path, root)[:-5].replace(os.sep, "."))
    return sorted(found)


def with_gradle(module, source_set, names):
    """(tests run, {failed tests}, seconds, tests skipped)."""
    results = os.path.join(ROOT, module, "build", "test-results", source_set)
    wrapper = os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")
    command = [wrapper, "%s:%s" % (project(module), source_set), "--continue", "-q"]
    for name in names:
        command += ["--tests", name]
    start = time.time()
    done = subprocess.run(command + ["--rerun"], cwd=ROOT, capture_output=True, text=True, errors="replace")
    seconds = time.time() - start
    ran, skipped, failed = 0, 0, set()
    for path in glob.glob(os.path.join(results, "TEST-*.xml")):
        suite = ElementTree.parse(path).getroot()
        if suite.get("name") not in names or os.path.getmtime(path) < start - 1:
            continue
        ran += int(suite.get("tests")) - int(suite.get("skipped"))
        skipped += int(suite.get("skipped"))
        for case in suite.iter("testcase"):
            if case.find("failure") is not None or case.find("error") is not None:
                failed.add("%s.%s" % (case.get("classname"), case.get("name")))
    if not ran:
        sys.exit("Gradle ran nothing:\n" + done.stdout[-2000:] + done.stderr[-4000:])
    return ran, failed, seconds, skipped


def with_qt(names):
    start = time.time()
    done = subprocess.run([sys.executable, "-I", os.path.join(HERE, "tests.py"), *names], capture_output=True, text=True,
                          errors="replace")
    seconds = time.time() - start
    out = done.stdout
    total = re.search(r"^OK \((\d+) tests?\)", out, re.M) or re.search(r"^Tests run: (\d+),", out, re.M)
    if not total:
        sys.exit("tests.py ran nothing:\n" + out[-4000:] + done.stderr[-4000:])
    failed = {"%s.%s" % (m.group(2), m.group(1)) for m in re.finditer(r"^\d+\) (.+?)\(([\w.$]+)\)\s*$", out, re.M)}
    return int(total.group(1)), failed, seconds


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--count", type=int, default=30, help="classes in all, shared out by the size of each set")
    parser.add_argument("--seed", type=int, default=1)
    args = parser.parse_args()
    choose = random.Random(args.seed)
    every = {s: found for s in SETS if (found := classes(*s))}
    total = sum(map(len, every.values()))
    differences = 0
    for (module, source_set), names in every.items():
        picked = sorted(choose.sample(names, min(len(names), max(3, round(args.count * len(names) / total)))))
        ran_g, failed_g, seconds_g, skipped = with_gradle(module, source_set, picked)
        ran_q, failed_q, seconds_q = with_qt(picked)
        print("%s %s: %d classes | Gradle %d tests, %d failed, %.0fs | tests.py %d tests, %d failed, %.0fs"
              % (module, source_set, len(picked), ran_g, len(failed_g), seconds_g, ran_q, len(failed_q), seconds_q))
        for name in sorted(failed_g ^ failed_q):
            print("   fails only under %s: %s" % ("Gradle" if name in failed_g else "tests.py", name))
        # A test that skips itself by an assumption counts as run to JUnit and as skipped to Gradle
        differences += len(failed_g ^ failed_q) + (not ran_g <= ran_q <= ran_g + skipped)
    print("compare: %s" % ("SAME" if not differences else "DIFFERENT, %d" % differences))
    sys.exit(1 if differences else 0)


if __name__ == "__main__":
    main()
