"""javac.py on a project of two modules made in a temporary folder, so no edit or compile error touches the tree.

    python -I CrystalGraphics/tools/devbuild/test_javac.py

Run after changing javac.py or the parts of tests.py it shares.
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import javac  # noqa: E402
import tests  # noqa: E402

LAUNCH = os.path.join(tests.ROOT, "build", "devbuild", "launch.json")


def main():
    with open(LAUNCH, encoding="utf-8") as f:
        java = json.load(f)["java"]
    top = tempfile.mkdtemp(prefix="javac-")
    javac.ROOT = tests.ROOT = top
    javac.FAST = os.path.join(top, "build", "fast")
    javac.RECORDS = os.path.join(top, "records")
    os.makedirs(javac.FAST)

    def path(module, name):
        return os.path.join(top, module, "src", "main", "java", "p", name + ".java")

    def write(module, name, text):
        os.makedirs(os.path.dirname(path(module, name)), exist_ok=True)
        with open(path(module, name), "w", encoding="utf-8") as f:
            f.write("package p;\n" + text + "\n")

    # "core" is a guarded name, so the import check applies to it
    loaded = []
    for name in ("core", "app"):
        folder = os.path.join(top, name)
        classes = os.path.join(folder, "build", "classes", "java", "main")
        os.makedirs(classes)
        os.makedirs(os.path.join(folder, "src", "main", "java"))
        loaded.append({"key": name, "dir": folder, "sources": [os.path.join(folder, "src", "main", "java")],
                       "resources": [], "classes": classes, "jar": None, "classpath": [], "apt": [], "args": []})
    for module in loaded:
        module["entry"] = module["classes"]

    write("core", "Base", "public class Base { public static final int N = 1; public int one() { return 1; } }")
    write("app", "User", "public class User { int use(Base b) { return b.one() + Base.N; } }")
    write("app", "Other", "public class Other {}")
    # Written well before Gradle's build
    for module, name in (("core", "Base"), ("app", "User"), ("app", "Other")):
        os.utime(path(module, name), (time.time() - 3600,) * 2)
    # What Gradle would have left
    exe = os.path.join(os.path.dirname(java), "javac")
    subprocess.run([exe, "-d", loaded[0]["classes"], path("core", "Base")], check=True)
    subprocess.run([exe, "-d", loaded[1]["classes"], "-cp", loaded[0]["classes"], path("app", "User"),
                    path("app", "Other")], check=True)

    failures = []

    def built(module, name):
        return os.path.join(javac.FAST, module, "p", name + ".class")

    def case(what, expected):
        """Compiles, and checks the number of files compiled, or that it fails."""
        time.sleep(0.05)
        try:
            got = javac.compile_changed(java, loaded)
        except javac.Failed as failed:
            got = "failed"
        ok = got == expected
        print("%-4s %s: %s" % ("ok" if ok else "FAIL", what, got))
        if not ok:
            failures.append(what)
        time.sleep(0.05)

    case("nothing changed", 0)
    # A build that started before an edit writes the old text's class after it
    write("app", "Other", "public class Other { int edited; }")
    time.sleep(0.05)
    old = os.path.join(top, "old")
    os.makedirs(old)
    with open(os.path.join(old, "Other.java"), "w", encoding="utf-8") as f:
        f.write("package p;\npublic class Other {}\n")
    subprocess.run([exe, "-d", loaded[1]["classes"], os.path.join(old, "Other.java")], check=True)
    case("an edit a build compiled around", 1)
    case("and nothing on the run after it", 0)
    write("core", "Base", "public class Base { public static final int N = 1; public int one() { return 2; } }")
    case("a method's body", 1)
    case("and nothing on the run after", 0)
    write("core", "Base", "public class Base { public static final int N = 2; public int one() { return 2; } }")
    case("a constant reaches its user", 2)
    write("core", "Base", "public class Base { public static final int N = 2; public long one() { return 2; } }")
    case("a signature its user no longer fits", "failed")
    case("and it still fails until fixed", "failed")
    write("app", "User", "public class User { long use(Base b) { return b.one() + Base.N; } }")
    case("fixed", 2)
    write("app", "Fresh", "public class Fresh { Base b = new Base(); }")
    case("a new file", 1)
    os.remove(path("core", "Base"))
    case("a deleted class that is still used", "failed")
    case("and it still fails on the next run", "failed")
    os.remove(path("app", "Fresh"))
    write("app", "User", "public class User {}")
    case("its users gone too", 1)
    if os.path.exists(built("core", "Base")):
        failures.append("the deleted class is still there")
    write("core", "Bad", "import org.lwjgl.Version;\npublic class Bad {}")
    case("a banned import in a guarded module", "failed")
    os.remove(path("core", "Bad"))
    write("app", "Other", "public class Other { void broken( }")
    case("a syntax error", "failed")
    write("app", "Other", "public class Other { class Inner {} }")
    case("and once fixed", 1)
    write("app", "Other", "public class Other {}")
    case("an inner class taken out", 1)
    if os.path.exists(built("app", "Other$Inner")):
        failures.append("the inner class is still there")
    write("app", "User", "public class User { int n = 1; }")
    write("app", "Other", "public class Other { Object o = new Object() {}; }")
    case("an anonymous class added", 2)
    write("app", "Other", "public class Other {}")
    case("an anonymous class taken out reaches no file for holding a 1", 1)

    # What a run gets ahead of the jar: what is newer than it
    jar = os.path.join(top, "app.jar")
    open(jar, "w").close()
    launch_file = os.path.join(top, "launch.json")
    open(launch_file, "w").close()
    time.sleep(0.05)
    write("app", "Other", "public class Other { int two; }")
    case("an edit after the jar", 1)
    os.makedirs(javac.RECORDS)
    with open(os.path.join(javac.RECORDS, "app.json"), "w", encoding="utf-8") as f:
        json.dump(dict(loaded[1], jar=jar), f)
    def stored(into):
        def make(files):
            target = os.path.join(top, into)
            for source, inside in files:
                tests.copy_whole(source, os.path.join(target, inside))
            return target
        return make

    entries = javac.ahead(launch_file, {"classpath": [jar]}, stored("run"))
    got = sorted(os.path.basename(p) for e in entries for p in tests.listing(e))
    ok = got == ["Other.class"]
    print("%-4s only what is newer than the jar goes ahead of it: %s" % ("ok" if ok else "FAIL", got))
    if not ok:
        failures.append("ahead")

    javac.WHOLE = ("app",)
    entries = javac.ahead(launch_file, {"classpath": [jar]}, stored("whole"))
    got = sorted(os.path.basename(p) for e in entries for p in tests.listing(e))
    ok = got == ["Other.class", "User.class"]
    print("%-4s a module with its own loader goes ahead whole: %s" % ("ok" if ok else "FAIL", got))
    if not ok:
        failures.append("whole")

    shutil.rmtree(top, ignore_errors=True)
    print("test_javac: %s" % ("FAILED: " + "; ".join(failures) if failures else "PASSED"))
    sys.exit(bool(failures))


if __name__ == "__main__":
    main()
