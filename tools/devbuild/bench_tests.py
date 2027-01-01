"""Checks tests.py's verdict against a clean build's, over edits and builds running beside it.

    python -I CrystalGraphics/tools/devbuild/bench_tests.py                 the tests.py beside this file
    python -I CrystalGraphics/tools/devbuild/bench_tests.py OTHER_tests.py     another one, to compare
    python -I CrystalGraphics/tools/devbuild/bench_tests.py --only chain    cases whose name has "chain"

Works in a small project of its own in a temporary folder, never in the repository. Each case starts from a fresh
"last Gradle build", edits the sources, then asks both tests.py and a clean compile whether the tests pass. Needs one
earlier run of tests.py here, for the JDK and the JUnit jars.
"""
import os
import random
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor

HERE = os.path.dirname(os.path.abspath(__file__))
CG = os.path.dirname(os.path.dirname(HERE))
# The checkout built: CrystalGUI's when this is its CrystalGraphics
ROOT = os.path.dirname(CG) if os.path.isfile(os.path.join(os.path.dirname(CG), "settings.gradle.kts")) else CG


def real_config():
    cfg = {}
    with open(os.path.join(ROOT, "build", "devbuild", "tests", "core-test.txt"), encoding="utf-8") as f:
        for line in f:
            key, _, value = line.rstrip("\r\n").partition("=")
            cfg[key] = value
    jars = [e for e in cfg["CP"].split(os.pathsep)
            if os.path.basename(e).startswith(("junit-4", "hamcrest-core"))]
    return cfg["JAVA"], jars


JAVA, JARS = real_config()
JAVAC = os.path.join(os.path.dirname(JAVA), "javac")

MAIN = {
    "p/Calc.java": "package p; public class Calc { public static final int LIMIT = 10;"
                   " public static int twice(int x) { return x * 2; }"
                   " public static class Step { public static int size() { return 1; } } }",
    "p/Pick.java": "package p; public class Pick { public int of(Object o) { return 1; } }",
    "p/Picker.java": "package p; public class Picker { public Pick pick() { return new Pick(); } }",
    "p/Parent.java": "package p; public class Parent { public int of(Object o) { return 1; } }",
    "p/Kid.java": "package p; public class Kid extends Parent {}",
    "p/Derived.java": "package p; public class Derived { public static final int DOUBLE_LIMIT = Calc.LIMIT * 2; }",
    "p/Shop.java": "package p; public class Shop { public Till till() { return new Till(); } }",
    "p/Till.java": "package p; public class Till { public int total() { return 3; } }",
    "p/Base.java": "package p; public class Base { public int inherited() { return 5; } }",
    "p/Child.java": "package p; public class Child extends Base {}",
    "p/Shape.java": "package p; public interface Shape { int sides(); }",
    "p/Square.java": "package p; public class Square implements Shape { public int sides() { return 4; } }",
    "p/Pair.java": "package p; public class Pair { public int first() { return 1; } }\n"
                   "class Spare { static int value() { return 9; } }",
    "p/UsesSpare.java": "package p; public class UsesSpare { public static int get() { return Spare.value(); } }",
    "p/Colour.java": "package p; public enum Colour { RED, GREEN }",
    "p/Point.java": "package p; public record Point(int x, int y) {}",
    "p/Lonely.java": "package p; public class Lonely {}",
}
TEST = {
    "p/CalcTest.java": """package p;
import org.junit.Test;
import static org.junit.Assert.*;
public class CalcTest {
    @Test public void calc() { assertEquals(4, Calc.twice(2)); assertEquals(1, Calc.Step.size()); }
    @Test public void constants() { assertEquals(10, Calc.LIMIT); assertEquals(20, Derived.DOUBLE_LIMIT); }
    @Test public void chain() { assertEquals(3, new Shop().till().total()); }
    @Test public void inherited() { assertEquals(5, new Child().inherited()); }
    @Test public void shapes() { Shape s = new Square(); assertEquals(4, s.sides()); }
    @Test public void spare() { assertEquals(9, UsesSpare.get()); assertEquals(1, new Pair().first()); }
    @Test public void overloads() { assertEquals(1, new Picker().pick().of("x")); assertEquals(1, new Kid().of("x")); }
    @Test public void values() { assertEquals(2, Colour.values().length); assertNotNull(Colour.GREEN);
        assertEquals(2, new Point(1, 2).y()); }
}
""",
}


def change(path, old, new, source=None):
    """An edit of one of the files above."""
    text = (source or (MAIN if path in MAIN else TEST))[path]
    assert old in text, (path, old)
    return {path: text.replace(old, new)}


def both(*edits):
    merged = {}
    for edit in edits:
        merged.update(edit)
    return merged


# name -> {file: new text, or None to delete it}
CASES = {
    "nothing edited": {},
    "body edit, still right": change("p/Calc.java", "x * 2", "x + x"),
    "body edit, now wrong": change("p/Calc.java", "x * 2", "x * 3"),
    "test edit, now wrong": change("p/CalcTest.java", "assertEquals(4,", "assertEquals(5,"),
    "new class, used": both(change("p/Calc.java", "return x * 2;", "return Helper.two() * x;"),
                            {"p/Helper.java": "package p; public class Helper { static int two() { return 2; } }"}),
    "signature changed, caller not": change("p/Calc.java", "twice(int x) { return x * 2; }",
                                            "twice(int x, int by) { return x * by; }"),
    "return type changed down a chain": change("p/Till.java", "public int total() { return 3; }",
                                               "public String total() { return \"3\"; }"),
    "method removed down a chain": change("p/Till.java", "public int total() { return 3; }", ""),
    "inherited method removed": change("p/Base.java", "public int inherited() { return 5; }", ""),
    "constant changed": change("p/Calc.java", "LIMIT = 10", "LIMIT = 11"),
    "constant changed, test follows": both(
        change("p/Calc.java", "LIMIT = 10", "LIMIT = 11"),
        change("p/CalcTest.java", "assertEquals(10, Calc.LIMIT); assertEquals(20,",
               "assertEquals(11, Calc.LIMIT); assertEquals(22,")),
    "interface gains a method": change("p/Shape.java", "int sides();", "int sides(); int corners();"),
    "method made private": change("p/Till.java", "public int total", "private int total"),
    "static made instance": change("p/Calc.java", "public static int twice", "public int twice"),
    "enum constant removed": change("p/Colour.java", "RED, GREEN", "RED"),
    "record component renamed": change("p/Point.java", "int x, int y", "int x, int z"),
    "nested class removed": change("p/Calc.java", " public static class Step { public static int size() { return 1; } }",
                                   ""),
    "second class in a file removed": change("p/Pair.java", "\nclass Spare { static int value() { return 9; } }", ""),
    "second class untouched, its file edited": change("p/Pair.java", "return 1;", "return 0 + 1;"),
    "deleted class, still used": {"p/Till.java": None},
    "deleted class, unused": {"p/Lonely.java": None},
    "renamed class, uses not updated": {"p/Till.java": None,
                                        "p/Till2.java": "package p; public class Till2 {"
                                                        " public int total() { return 3; } }"},
    "renamed class, uses updated": both(
        {"p/Till.java": None,
         "p/Till2.java": "package p; public class Till2 { public int total() { return 3; } }"},
        change("p/Shop.java", "Till till() { return new Till(); }", "Till2 till() { return new Till2(); }")),
    "overload added down a chain": change("p/Pick.java", "return 1; } }",
                                          "return 1; } public int of(String s) { return 2; } }"),
    "overload added to a parent": change("p/Parent.java", "return 1; } }",
                                         "return 1; } public int of(String s) { return 2; } }"),
    "deleted test helper, still used": {"p/Derived.java": None},
}


class Project:
    def __init__(self, qt):
        self.root = tempfile.mkdtemp(prefix="qtbench-")
        self.core = os.path.join(self.root, "core")
        os.makedirs(os.path.join(self.root, "CrystalGraphics", "tools", "devbuild"))
        shutil.copy(qt, os.path.join(self.root, "CrystalGraphics", "tools", "devbuild", "tests.py"))
        shutil.copy(os.path.join(HERE, "timings.py"), os.path.join(self.root, "CrystalGraphics", "tools", "devbuild"))
        open(os.path.join(self.root, "settings.gradle.kts"), "w").close()
        os.makedirs(self.core)
        with open(os.path.join(self.core, "build.gradle.kts"), "w"):
            pass
        self.write("main", MAIN)
        self.write("test", TEST)
        time.sleep(0.05)
        self.build()
        classes = [self.classes("main"), self.classes("test")]
        os.makedirs(os.path.join(self.root, "build", "devbuild", "tests"))
        with open(os.path.join(self.root, "build", "devbuild", "tests", "core-test.txt"), "w", encoding="utf-8") as f:
            f.write("CP=%s\nCOMPILECP=%s\nAPT=\nJAVA=%s\nDIR=%s\n"
                    % (os.pathsep.join(classes + JARS), os.pathsep.join(classes[:1] + JARS), JAVA, self.core))

    def classes(self, source_set):
        return os.path.join(self.core, "build", "classes", "java", source_set)

    def write(self, source_set, files):
        for name, text in files.items():
            path = os.path.join(self.core, "src", source_set, "java", name)
            if text is None:
                os.remove(path)
                continue
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "w", encoding="utf-8") as f:
                f.write(text)

    def edit(self, files):
        for name, text in files.items():
            self.write("test" if name in TEST else "main", {name: text})

    def sources(self, source_set):
        root = os.path.join(self.core, "src", source_set, "java")
        return [os.path.join(folder, n) for folder, _, names in os.walk(root) for n in names]

    def compile(self, out_main, out_test):
        """What Gradle does: every source, main then test. True if it compiled."""
        for source_set, out, path in (("main", out_main, JARS), ("test", out_test, [out_main] + JARS)):
            os.makedirs(out, exist_ok=True)
            done = subprocess.run([JAVAC, "-d", out, "-cp", os.pathsep.join(path), *self.sources(source_set)],
                                  capture_output=True)
            if done.returncode:
                return False
        return True

    def build(self):
        assert self.compile(self.classes("main"), self.classes("test"))

    def truth(self):
        """Whether the tests pass for the sources as they are."""
        out = tempfile.mkdtemp(dir=self.root)
        main, test = os.path.join(out, "main"), os.path.join(out, "test")
        try:
            if not self.compile(main, test):
                return False
            return subprocess.run([JAVA, "-cp", os.pathsep.join([test, main] + JARS), "org.junit.runner.JUnitCore",
                                   "p.CalcTest"], capture_output=True).returncode == 0
        finally:
            shutil.rmtree(out, ignore_errors=True)

    def qt(self):
        """(whether tests.py said the tests pass, how long it took, what it printed)."""
        start = time.time()
        done = subprocess.run([sys.executable, "-I", os.path.join(self.root, "CrystalGraphics", "tools", "devbuild", "tests.py"),
                               "CalcTest"], capture_output=True, text=True, errors="replace")
        return done.returncode == 0, time.time() - start, done.stdout + done.stderr

    def close(self):
        shutil.rmtree(self.root, ignore_errors=True)


class Builder(threading.Thread):
    """A build beside the test: removes class folders and writes them again, a few bytes at a time."""

    def __init__(self, project):
        super().__init__(daemon=True)
        self.project, self.stop, self.rounds = project, threading.Event(), 0
        self.built = {}
        for source_set in ("main", "test"):
            root = project.classes(source_set)
            for folder, _, names in os.walk(root):
                for name in names:
                    path = os.path.join(folder, name)
                    with open(path, "rb") as f:
                        self.built[path] = (f.read(), os.stat(path).st_mtime_ns)

    def run(self):
        order = list(self.built)
        while not self.stop.is_set():
            shutil.rmtree(os.path.join(self.project.core, "build", "classes"), ignore_errors=True)
            time.sleep(random.uniform(0.05, 0.6))  # javac at work: nothing there
            random.shuffle(order)
            for path in order:
                data, written = self.built[path]
                try:
                    os.makedirs(os.path.dirname(path), exist_ok=True)
                    with open(path, "wb") as f:
                        f.write(data[:len(data) // 2])
                        f.flush()
                        time.sleep(0.01)
                        f.write(data[len(data) // 2:])
                    os.utime(path, ns=(written, written))
                except OSError:
                    pass
            self.rounds += 1
            time.sleep(random.uniform(0.05, 0.6))

    def __exit__(self, *unused):
        self.stop.set()
        self.join()

    def __enter__(self):
        self.start()
        time.sleep(0.2)
        return self


def edits(qt, only):
    wrong, times = [], []

    def one(item):
        name, files = item
        project = Project(qt)
        try:
            project.qt()  # an earlier run, so there is a copy to go stale
            time.sleep(0.05)
            project.edit(files)
            truth = project.truth()
            said, seconds, output = project.qt()
            again, _, _ = project.qt()  # the same again, from what that run left behind
            return name, truth, said, again, seconds, output
        finally:
            project.close()

    cases = [(n, f) for n, f in CASES.items() if only in n]
    with ThreadPoolExecutor(6) as pool:
        for name, truth, said, again, seconds, _ in pool.map(one, cases):
            times.append(seconds)
            if said != truth or again != truth:
                wrong.append("%s: clean build %s, qt %s then %s" % (name, word(truth), word(said), word(again)))
    print("edits: %d of %d right, median %.1fs" % (len(cases) - len(wrong), len(cases), sorted(times)[len(times) // 2]))
    for line in wrong:
        print("   WRONG " + line)
    return len(wrong)


def beside_builds(qt, runs, parallel, label):
    """Runs of an unedited and of a freshly edited project while a build keeps remaking its classes."""
    total = 0
    for files, about in (({}, "nothing edited"), (CASES["body edit, now wrong"], "a failing edit")):
        project = Project(qt)
        try:
            project.qt()
            time.sleep(0.05)
            project.edit(files)
            truth = project.truth()
            with Builder(project) as builder, ThreadPoolExecutor(parallel) as pool:
                results = list(pool.map(lambda i: project.qt(), range(runs)))
            wrong = [r for r in results if r[0] != truth or "NoClassDefFoundError" in r[2]
                     or "ClassNotFoundException" in r[2] or "Traceback" in r[2]]
            times = sorted(r[1] for r in results)
            print("%s, %s: %d of %d right over %d rebuilds, median %.1fs, worst %.1fs"
                  % (label, about, runs - len(wrong), runs, builder.rounds, times[runs // 2], times[-1]))
            if wrong:
                lines = [l for l in wrong[0][2].splitlines() if "Error" in l or "Exception" in l or "tests:" in l]
                print("   first wrong one: " + " | ".join(lines[:3])[:300])
            total += len(wrong)
        finally:
            project.close()
    return total


def sequences(qt, seeds, steps):
    """Edits piled on one another and undone, with a Gradle build now and then, checked after every one."""
    original = {name: text for files in (MAIN, TEST) for name, text in files.items()}

    def one(seed):
        choose = random.Random(seed)
        project, wrong, history = Project(qt), [], []
        try:
            for step in range(steps):
                name = choose.choice(sorted(CASES))
                files = CASES[name]
                undo = choose.random() < 0.4
                if undo:
                    files = {path: original.get(path) for path in files}
                time.sleep(0.02)
                for path, text in files.items():
                    there = os.path.exists(os.path.join(project.core, "src", "test" if path in TEST else "main",
                                                        "java", path))
                    if text is not None or there:
                        project.edit({path: text})
                history.append(("undo " if undo else "") + name)
                if choose.random() < 0.2 and project.truth():
                    shutil.rmtree(os.path.join(project.core, "build", "classes"))
                    time.sleep(0.02)
                    project.build()
                    history.append("GRADLE BUILD")
                truth = project.truth()
                said, _, output = project.qt()
                if said != truth:
                    wrong.append("seed %d step %d: clean build %s, qt %s, after %s"
                                 % (seed, step, word(truth), word(said), " > ".join(history[-4:])))
                    break
            return steps, wrong
        finally:
            project.close()

    with ThreadPoolExecutor(6) as pool:
        results = list(pool.map(one, range(seeds)))
    wrong = [line for _, lines in results for line in lines]
    print("sequences: %d of %d right, %d steps each at most" % (seeds - len(wrong), seeds, steps))
    for line in wrong:
        print("   WRONG " + line)
    return len(wrong)


def word(passed):
    return "passes" if passed else "fails"


def main():
    args = sys.argv[1:]
    only = ""
    if "--only" in args:
        only = args.pop(args.index("--only") + 1)
        args.remove("--only")
    qt = os.path.abspath(args[0]) if args else os.path.join(HERE, "tests.py")
    wrong = edits(qt, only)
    if not only:
        wrong += sequences(qt, 12, 25)
        wrong += beside_builds(qt, 30, 1, "beside a build")
        wrong += beside_builds(qt, 48, 6, "six at once beside a build")
    print("bench: %s" % ("PASSED" if not wrong else "FAILED, %d wrong" % wrong))
    sys.exit(1 if wrong else 0)


if __name__ == "__main__":
    main()
