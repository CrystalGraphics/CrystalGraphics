"""Run test classes with javac and JUnit, without waiting on Gradle.

    python -I CrystalGraphics/tools/devbuild/tests.py DesktopTaskbarTest
    python -I CrystalGraphics/tools/devbuild/tests.py com.crystalgui.style.StyleGovernanceTest DesktopTaskbarTest
    python -I CrystalGraphics/tools/devbuild/tests.py "com.crystalgui.style.*"      every test class whose full name matches

Covers every JUnit test set of CrystalGUI, CrystalGraphics and taffy (SETS below); run it from the CrystalGUI
checkout, for CrystalGraphics' tests too. Gradle is asked for the classpath the first
time and after a build file changes. Each run compiles the sources newer than Gradle's classes, in every module on
the classpath, into a folder of its own; Gradle's output is never written. What Gradle builds is read from a copy in
build/devbuild/tests/m, so a build running beside a test cannot take classes from under it. A test file that does not
compile is left out unless it was asked for. The last line starts tests: PASSED or tests: FAILED. Where another module does
not compile, the tests still run, on its last build, and the run fails saying so: they did not test what is on disk.

Use Gradle instead for trackedTest, and for apiDump and the other checks. After changing this file, run
bench_tests.py (edits and builds running beside it) and compare_tests.py (the same classes through Gradle).
"""
import contextlib
import difflib
import fnmatch
import glob
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import timings  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
CG = os.path.dirname(os.path.dirname(HERE))
# The checkout built: CrystalGUI's when this is its CrystalGraphics
ROOT = os.path.dirname(CG) if os.path.isfile(os.path.join(os.path.dirname(CG), "settings.gradle.kts")) else CG
CACHE = os.path.join(ROOT, "build", "devbuild", "tests")
NAME = "tests"  # what its verdicts start with; javac.py says its own
MIRROR = os.path.join(CACHE, "m")
SETS = [(module, source_set) for module, source_sets in [
    ("core", "test headlessTest trackedTest"), ("language", "test"), ("taffy", "test"),
    ("CrystalGraphics/core", "test headlessTest"), ("CrystalGraphics/platform", "test"),
    ("CrystalGraphics/natives/desktop", "test"), ("CrystalGraphics/natives/fonts", "test"),
    ("CrystalGraphics/natives/media", "test"), ("CrystalGraphics/runtime/lwjgl/2", "test"),
    ("CrystalGraphics/runtime/lwjgl/vulkan", "test"), ("CrystalGraphics/runtime/mc/shared", "test"),
] for source_set in source_sets.split()]
BUILD_FILES = ["*.kts", "gradle.properties", "gradle/*", "core/*.kts", "language/*.kts", "taffy/*.kts",
               "CrystalGraphics/*.kts", "CrystalGraphics/gradle/*", "CrystalGraphics/*/*.kts",
               "CrystalGraphics/natives/*/*.kts"]


def gradle(*tasks):
    wrapper = os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")
    init = os.path.join(HERE, "tests.gradle")
    code = subprocess.call([wrapper, *tasks, "--init-script", init, "-Ddevbuild.root=" + ROOT,
                            "--no-configuration-cache", "-q"], cwd=ROOT)
    if code:
        sys.exit(code)


# The projects whose names are not their folders (CrystalGraphics/settings.gradle.kts)
RENAMED = {"CrystalGraphics/natives/desktop": ":CrystalGraphics:desktop",
           "CrystalGraphics/natives/media": ":CrystalGraphics:media",
           "CrystalGraphics/natives/fonts": ":CrystalGraphics:freetype-msdfgen-harfbuzz-bindings"}


def project(module):
    """A module's Gradle path: its folders, an included build's name first."""
    return RENAMED.get(module) or ":" + module.replace("/", ":")


def read_config(module, source_set):
    path = os.path.join(CACHE, "%s-%s.txt" % (module.replace("/", "-"), source_set))
    changed = max(os.path.getmtime(f) for p in BUILD_FILES for f in glob.glob(os.path.join(ROOT, p))
                  if os.path.isfile(f))
    if not os.path.exists(path) or os.path.getmtime(path) < changed:
        print("asking Gradle for the classpath ...", flush=True)
        gradle(project(module) + ":printQtCp")
    cfg = {"JVM": [], "ARG": []}
    with open(path, encoding="utf-8") as f:
        for line in f:
            key, _, value = line.rstrip("\r\n").partition("=")
            if key in ("JVM", "ARG"):
                cfg[key].append(value)
            else:
                cfg[key] = value.split(os.pathsep) if key in ("CP", "COMPILECP") else value
    for deps in glob.glob(os.path.join(CACHE, "deps-*.txt")):
        with open(deps, encoding="utf-8") as f:
            cfg["COMPILECP"] += [e for e in f.read().splitlines() if e and e not in cfg["COMPILECP"]]
    return cfg


def modules_of(cfg):
    """The modules built in this repository that the test runs against."""
    found = []
    for entry in cfg["CP"] + cfg["COMPILECP"]:
        entry = os.path.normpath(entry)
        if entry.startswith(ROOT + os.sep) and os.sep + "build" + os.sep in entry:
            module = entry.split(os.sep + "build" + os.sep)[0]
            if module not in found:
                found.append(module)
    return found


def listing(folder):
    """{path under folder: (when written, size)} of every file in it."""
    found, todo = {}, [""]
    while todo:
        under = todo.pop()
        try:
            with os.scandir(os.path.join(folder, under)) as entries:
                for entry in entries:
                    path = os.path.join(under, entry.name)
                    if entry.is_dir():
                        todo.append(path)
                    elif not entry.name.endswith(".part"):
                        stat = entry.stat()
                        found[path] = (stat.st_mtime_ns, stat.st_size)
        except OSError:
            pass  # deleted as it was read
    return found


def copy_whole(source, target):
    """Copies a file nothing is writing, in one step; False where it could not."""
    part = "%s.%d.part" % (target, os.getpid())
    try:
        os.makedirs(os.path.dirname(target), exist_ok=True)
        before = os.stat(source)
        shutil.copy2(source, part)
        after = os.stat(source)
        if (before.st_mtime_ns, before.st_size) != (after.st_mtime_ns, after.st_size):
            raise OSError("still being written")
        os.replace(part, target)
        return True
    except OSError:
        with contextlib.suppress(OSError):
            os.remove(part)
        return False


def read_class(path):
    """(the file a class says it was compiled from, what it extends and implements), or None for one not whole."""
    with open(path, "rb") as f:
        data = f.read()

    def number(at, size=2):
        return int.from_bytes(data[at:at + size], "big")

    if data[:4] != b"\xca\xfe\xba\xbe":
        return None
    count, at, index, text, classes = number(8), 10, 1, {}, {}
    while index < count and at < len(data):
        tag, at = data[at], at + 1
        if tag == 1:
            length = number(at)
            text[index] = data[at + 2:at + 2 + length]
            at += 2 + length
        elif tag in (7, 8, 16, 19, 20):
            if tag == 7:
                classes[index] = number(at)
            at += 2
        elif tag == 15:
            at += 3
        elif tag in (5, 6):
            at, index = at + 8, index + 1
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            at += 4
        else:
            return None
        index += 1
    interfaces = number(at + 6)
    supers = [number(at + 4)] + [number(at + 8 + 2 * i) for i in range(interfaces)]
    at += 8 + 2 * interfaces
    for _ in range(2):  # fields, then methods
        members, at = number(at), at + 2
        for _ in range(members):
            attributes, at = number(at + 6), at + 8
            for _ in range(attributes):
                at += 6 + number(at + 2, 4)
    source, attributes, at = "", number(at), at + 2
    for _ in range(attributes):
        if text.get(number(at)) == b"SourceFile":
            source = text.get(number(at + 6), b"").decode("utf-8", "replace")
        at += 6 + number(at + 2, 4)
    if at != len(data):
        return None
    return source, [text.get(classes.get(i), b"").decode("utf-8", "replace") for i in supers if i]


def source_roots(folder):
    """The source folders a class folder is built from, or none for any other folder."""
    built = re.match(r"(.*)[\\/]build[\\/]classes[\\/]java[\\/](\w+)$", folder)
    if not built:
        return []
    module, source_set = built.groups()
    return [os.path.join(module, "src", source_set, "java")] + glob.glob(
        os.path.join(glob.escape(module), "build", "generated", "sources", "*", "java", source_set))


def is_orphan(roots, path, copy, known=None):
    """Whether the source a compiled class came from is gone. `known` is a set of the sources there are."""
    there = known.__contains__ if known is not None else os.path.isfile
    package = os.path.dirname(path)
    name = os.path.basename(path)[:-6].split("$")[0] + ".java"
    if any(there(os.path.join(root, package, name)) for root in roots):
        return False
    with contextlib.suppress(OSError):
        read = read_class(os.path.join(copy, path))  # a second class in a file is named after neither
        if read and read[0]:
            return not any(there(os.path.join(root, package, read[0])) for root in roots)
    return True


def whole(path):
    """Whether a build has finished writing a file."""
    if path.endswith(".class"):
        return read_class(path) is not None
    return not path.endswith(".jar") or zipfile.is_zipfile(path)


# The longest a build runs
BUILDING = 15 * 60 * 10 ** 9


def predate(copy, written, path, roots):
    """Dates a class copied from a build just before its source, where the source was edited shortly before the build
    wrote it: a build that started before the edit writes the old text's class after it, which no time tells apart.
    So it counts as stale, and is compiled once more."""
    name = os.path.basename(path)[:-6].split("$")[0] + ".java"
    for root in roots:
        with contextlib.suppress(OSError):
            edited = os.stat(os.path.join(root, os.path.dirname(path), name)).st_mtime_ns
            if written - BUILDING <= edited <= written:
                os.utime(copy, ns=(edited - 10 ** 6, edited - 10 ** 6))
            return


def mirror(folder, copy):
    now, had = listing(folder), listing(copy)
    if os.path.exists(copy + ".keeping"):  # a run died while keeping what it compiled
        shutil.rmtree(copy, ignore_errors=True)
        with contextlib.suppress(OSError):
            os.remove(copy + ".keeping")
        had = {}
    roots = source_roots(folder)
    for path, stamp in now.items():
        if had.get(path) != stamp and not (path.endswith(".class") and path in had and had[path][0] >= stamp[0]):
            source = os.path.join(folder, path)
            with contextlib.suppress(OSError):
                if whole(source) and copy_whole(source, os.path.join(copy, path)) and path.endswith(".class"):
                    predate(os.path.join(copy, path), stamp[0], path, roots)
    for path in had.keys() - now.keys():
        # A build remaking a class takes it away first: the copy stays while its source does
        if roots and path.endswith(".class") and is_orphan(roots, path, copy):
            with contextlib.suppress(OSError):
                os.remove(os.path.join(copy, path))
    return copy


def jar_copy(jar, key):
    """A copy named for what it holds, so one a running test has open is never written over."""
    with contextlib.suppress(OSError):
        stat = os.stat(jar)
        copy = os.path.join(MIRROR, "%s-%d-%d.jar" % (key, stat.st_mtime_ns, stat.st_size))
        if os.path.exists(copy) or whole(jar) and copy_whole(jar, copy):
            for old in glob.glob(os.path.join(glob.escape(MIRROR), key + "-*.jar")):
                if old != copy and time.time() - os.path.getmtime(old) > 86400:
                    with contextlib.suppress(OSError):
                        os.remove(old)
            return copy
    earlier = sorted(glob.glob(os.path.join(glob.escape(MIRROR), key + "-*.jar")), key=os.path.getmtime)
    return earlier[-1] if earlier else jar


def copy_of(path):
    """Where the copy of a folder or a jar a build writes is kept."""
    return os.path.join(MIRROR, hashlib.sha1(os.path.normpath(path).encode()).hexdigest()[:10])


class Snapshot:
    """Where each thing a build writes is read from: a copy of it."""

    def __init__(self):
        self.known = {}

    def of(self, entry):
        path = os.path.normpath(entry)
        if not (path.startswith(ROOT + os.sep) and os.sep + "build" + os.sep in path):
            return entry
        if path not in self.known:
            self.known[path] = (jar_copy(path, os.path.basename(copy_of(path))) if path.endswith(".jar")
                                else mirror(path, copy_of(path)))
        return self.known[path]


def link_without(folder, view, dropped):
    """A folder of links to all of `folder` but `dropped`, for one run."""
    for path in listing(folder):
        if path not in dropped:
            target = os.path.join(view, path)
            os.makedirs(os.path.dirname(target), exist_ok=True)
            try:
                os.link(os.path.join(folder, path), target)
            except OSError:
                with contextlib.suppress(OSError):
                    shutil.copy2(os.path.join(folder, path), target)


class Sources:
    def __init__(self, modules, test_module, test_set, snapshot, work, helpers):
        """`helpers` are the modules whose `test` classes this set is compiled against."""
        self.roots = []  # (source folder, the copy of Gradle's class folder for it, module)
        self.work = work
        self.views = {}  # a copy -> this run's view of it, without what is gone
        self.gone = set()  # internal names of classes whose source is
        self.read = {}  # a class folder -> {class path: its bytes}, filled when first asked
        wanted = []
        for module in modules:
            # Test fixtures are compiled into what other modules test against
            used = ["main", "testFixtures"] + ([test_set] + ["test"] * (test_set != "test" and module in helpers)
                                               if module == test_module else [])
            for source_set in [s for s in used if s == test_set or os.path.isdir(os.path.join(module, "src", s, "java"))]:
                folder = os.path.join(module, "build", "classes", "java", source_set)
                wanted.append((os.path.join(module, "src", source_set, "java"), snapshot.of(folder), module, folder))
        self.files = {}  # source file -> (class name, its index in roots)
        for index, (root, _, _, _) in enumerate(wanted):
            for folder, _, names in os.walk(root):
                for name in names:
                    if name.endswith(".java") and name not in ("package-info.java", "module-info.java"):
                        path = os.path.join(folder, name)
                        self.files[path] = (os.path.relpath(path, root)[:-5].replace(os.sep, "."), index)
        self.home = [classes for _, classes, _, _ in wanted]  # the copies, which outlive the run
        self.dropped = set()  # (root index, class file) whose source is gone or no longer makes it
        for root, classes, module, folder in wanted:
            self.roots.append((root, classes, module))
            roots = source_roots(folder)
            known = set(self.files)
            for generated in roots[1:]:
                known.update(os.path.join(at, n) for at, _, names in os.walk(generated) for n in names)
            orphans = {path for path in listing(classes)
                       if path.endswith(".class") and is_orphan(roots, path, classes, known)}
            if orphans:
                self.drop(len(self.roots) - 1, orphans)

    def classes(self, index):
        return self.roots[index][1]

    def drop(self, index, paths):
        """Takes classes out of what this run sees."""
        root, classes, module = self.roots[index]
        self.dropped.update((index, path) for path in paths)
        self.gone.update(path[:-6].replace(os.sep, "/") for path in paths)
        if classes in self.views.values():
            for path in paths:
                with contextlib.suppress(OSError):
                    os.remove(os.path.join(classes, path))  # a link: the copy keeps its file
        else:
            view = os.path.join(self.work, "view-%d" % index)
            link_without(classes, view, paths)
            self.views[classes] = view
            self.roots[index] = (root, view, module)
        self.read.pop(classes, None)

    def seen(self, entry):
        """A classpath entry as this run sees it."""
        return self.views.get(entry, entry)

    def compiled_from(self, path, out):
        """The class files a source had that compiling it no longer makes."""
        name, index = self.files[path]
        package = os.path.dirname(name.replace(".", os.sep))
        folder = os.path.join(self.classes(index), package)
        simple, file = name.rsplit(".", 1)[-1], os.path.basename(path)
        dropped = set()
        for entry in os.listdir(folder) if os.path.isdir(folder) else []:
            if not entry.endswith(".class") or os.path.exists(os.path.join(out, package, entry)):
                continue
            outer = entry[:-6].split("$")[0]
            if outer != simple:
                if os.path.join(os.path.dirname(path), outer + ".java") in self.files:
                    continue
                read = read_class(os.path.join(folder, entry))
                if not read or read[0] != file:
                    continue
            dropped.add(os.path.join(package, entry))
        return dropped

    def stale(self):
        # Each folder listed once: asking Windows about every source and class in turn took a second of every run
        listed = {}

        def written(folder, path):
            if folder not in listed:
                listed[folder] = listing(folder)
            found = listed[folder].get(path)
            return found and found[0]

        for path, (name, index) in list(self.files.items()):
            root = self.roots[index][0]
            edited = written(root, path[len(root):].lstrip(os.sep))
            if edited is None:  # deleted since it was listed, as another session's scratch file is
                del self.files[path]
                continue
            built = written(self.classes(index), name.replace(".", os.sep) + ".class")
            if built is None or edited > built:
                yield path

    def class_files(self):
        for index in range(len(self.roots)):
            classes = self.classes(index)
            if classes not in self.read:
                found = self.read[classes] = {}
                for path in listing(classes):
                    if path.endswith(".class"):
                        with contextlib.suppress(OSError), open(os.path.join(classes, path), "rb") as f:
                            found[path] = f.read()
            for path, data in self.read[classes].items():
                yield index, path, data

    def using(self, names):
        """The sources that use any of the classes, given as internal names: by what their classes refer to, which finds
        `a.b().c()` where the type of `a.b()` is never written, and by the word, which finds a constant that left no
        reference behind. A subtype of one of them counts as it."""
        names = set(names)
        # An anonymous or local class (Foo$1, Foo$1Bar) is named by no source: its word would be "1", in every file
        words = {n.rsplit("/", 1)[-1].rsplit("$", 1)[-1] for n in names}
        words = {re.escape(w) for w in words if not w[0].isdigit()}
        word = re.compile(r"\b(%s)\b" % "|".join(words) if words else r"(?!)")
        found = set()
        for path in self.files:
            with contextlib.suppress(FileNotFoundError), open(path, encoding="utf-8", errors="replace") as f:
                if word.search(f.read()):
                    found.add(path)
        by_class = {(index, name.replace(".", os.sep)): path for path, (name, index) in self.files.items()}
        todo = names
        while todo:
            needles = [n.encode() for n in todo]
            subtypes = set()
            for index, path, data in self.class_files():
                if not any(n in data for n in needles):
                    continue
                source = by_class.get((index, path[:-6].split("$")[0]))
                if source:
                    found.add(source)
                read = read_class(os.path.join(self.classes(index), path))
                if read and not todo.isdisjoint(read[1]):
                    subtypes.add(path[:-6].replace(os.sep, "/"))
            todo = subtypes - names
            names |= todo
        return found


def argfile(folder, name, args):
    path = os.path.join(folder, name)
    with open(path, "w", encoding="utf-8") as f:
        for a in args:
            f.write('"' + a.replace("\\", "/").replace('"', '\\"') + '"\n')
    return "@" + path


def seen_classes(folder, name):
    """The class files of {@code name} that other files can see."""
    base = os.path.join(folder, name.replace(".", os.sep))
    files = [base + ".class"] + sorted(f for f in glob.glob(glob.escape(base) + "$*.class")
                                       if not re.search(r"\$\d", f))
    return [f for f in files if os.path.exists(f)]


def same_bytes(one, other):
    if [os.path.basename(f) for f in one] != [os.path.basename(f) for f in other]:
        return False
    for a, b in zip(one, other):
        with open(a, "rb") as x, open(b, "rb") as y:
            if x.read() != y.read():
                return False
    return True


def signatures(java, files):
    """What other files can see of each class file, in one javap per few hundred: a launch each takes minutes."""
    javap = os.path.join(os.path.dirname(java), "javap")

    def shown(batch):
        out = subprocess.run([javap, *LIGHT, "-package", "-constants", *batch], capture_output=True, text=True).stdout
        found = [part for part in re.split(r"(?m)^\}\n", out) if part.strip()]
        if len(found) == len(batch):
            return dict(zip(batch, found))
        if len(batch) == 1:
            return {batch[0]: out}
        half = len(batch) // 2
        return {**shown(batch[:half]), **shown(batch[half:])}

    result, batch, length = {}, [], 0
    for path in files:
        if batch and length + len(path) > 24000:  # Windows' command line holds 32767
            result.update(shown(batch))
            batch, length = [], 0
        batch.append(path)
        length += len(path) + 3
    if batch:
        result.update(shown(batch))
    return result


# Below this, javac is done before its JVM has warmed up; above it the light settings cost more than they save
FEW = 200
LIGHT = ["-J-XX:+UseSerialGC", "-J-XX:TieredStopAtLevel=1"]


def quick(javac, files):
    """JVM flags for a short javac, and what to call once it has run. From JDK 25 the compiler's warm-up is saved by the
    first such build and loaded by the ones after, which with LIGHT takes 3.3 s of a three-file compile to 2.0."""
    if files >= FEW:
        return [], lambda: None
    home = os.path.dirname(os.path.dirname(javac))
    with contextlib.suppress(OSError, ValueError, IndexError), open(os.path.join(home, "release"), encoding="utf-8") as f:
        release = f.read()
        if int(re.search(r'^JAVA_VERSION="(\d+)', release, re.M)[1]) >= 25:
            cache = os.path.join(CACHE, "javac-%s.aot" % hashlib.sha1((home + release).encode()).hexdigest()[:10])
            quiet = LIGHT + ["-J-Xlog:disable"]  # a warning about the cache is not a compile error
            if os.path.exists(cache):
                # Checked as it loads: a file damaged in the middle crashes javac, and with this is only ignored
                checked = ["-J-XX:+UnlockDiagnosticVMOptions", "-J-XX:+VerifySharedSpaces", "-J-XX:AOTCache=" + cache]
                return quiet + checked, lambda: None
            part = "%s.%d.part" % (cache, os.getpid())

            def keep_cache():
                with contextlib.suppress(OSError):
                    os.replace(part, cache)

            os.makedirs(CACHE, exist_ok=True)
            return quiet + ["-J-XX:AOTCacheOutput=" + part], keep_cache
    return LIGHT, lambda: None


def compile_stale(cfg, sources, front, out, work, test_module, tests, wanted):
    """Compiles the edited files, then the files that use any class that changed or is gone."""
    javac = os.path.join(os.path.dirname(cfg["JAVA"]), "javac")
    left_out = []  # modules that will not compile, run from Gradle's last build of them
    errors, skipped = [], set()
    todo = set(sources.stale())
    if sources.gone:
        todo |= sources.using(sources.gone)
    while todo:
        shutil.rmtree(out, ignore_errors=True)
        os.makedirs(out)
        todo = {p for p in todo if os.path.exists(p)}
        classpath = ([out] + [c for _, c, _ in sources.roots] + front
                     + [sources.seen(e) for e in cfg["COMPILECP"]])
        flags, ran = quick(javac, len(todo))
        done = subprocess.run([javac, *flags, argfile(work, "javac.args", cfg["ARG"] + [
            "-d", out, "-cp", os.pathsep.join(classpath), "-processorpath", cfg["APT"], "-implicit:none",
            "-encoding", "UTF-8", "-nowarn", *sorted(todo)])], capture_output=True, text=True)
        ran()
        # What recording the warm-up says about itself, whatever the log settings
        done.stderr = re.sub(r"(?m)^(Temporary AOTConfiguration|AOTCache).*\n", "", done.stderr)
        done.stdout = re.sub(r"(?m)^(Temporary AOTConfiguration|AOTCache).*\n", "", done.stdout)
        if done.returncode:
            broken = {os.path.normpath(p) for p in re.findall(r"^(.+?\.java):\d+: error", done.stderr, re.M)}
            # Nor should somebody's half-written test stop another
            unasked = {p for p in broken if p.startswith(tests + os.sep) and p not in wanted} & todo
            if unasked:
                todo -= unasked
                print("left out, does not compile: %s" % ", ".join(sorted(map(os.path.basename, unasked))), flush=True)
                continue
            # Another session's half-written module should not stop a test that does not live in it
            failed = {path.split(os.sep + "src" + os.sep)[0] for path in broken}
            if not failed or test_module in failed:
                sys.stderr.write(done.stderr)
                print("%s: FAILED, it does not compile" % NAME, flush=True)
                sys.exit(done.returncode)
            left_out += failed
            errors += [line for line in done.stderr.splitlines() if re.search(r"\.java:\d+: error", line)]
            skipped |= {p for p in todo if any(p.startswith(m + os.sep) for m in left_out)}
            todo = {p for p in todo if not any(p.startswith(m + os.sep) for m in left_out)}
            for module in sorted(failed):
                print("%s does not compile: running its last build, so this run fails" % os.path.relpath(module, ROOT),
                      flush=True)
            continue
        sys.stderr.write(done.stderr)
        changed, removed = set(), False
        differs = []
        for path in todo:
            name, index = sources.files[path]
            old = seen_classes(sources.classes(index), name)
            new = seen_classes(out, name)
            if old and not same_bytes(old, new):
                differs.append((name, old, new))
        shown = signatures(cfg["JAVA"], [f for _, old, new in differs for f in old + new])
        changed.update(name.replace(".", "/") for name, old, new in differs
                       if [shown[f] for f in old] != [shown[f] for f in new])
        for path in todo:
            name, index = sources.files[path]
            dropped = sources.compiled_from(path, out)
            if dropped:
                sources.drop(index, dropped)
                changed.update(p[:-6].replace(os.sep, "/") for p in dropped)
                removed = True
        more = sources.using(changed) - todo if changed else set()
        more = {p for p in more if not any(p.startswith(m + os.sep) for m in left_out)}
        # What was compiled beside a class since removed saw it, so it is compiled again
        if not more and not removed:
            break
        if more:
            print("changed: %s. Compiling %d files that use it" % (", ".join(sorted(
                n.rsplit("/", 1)[-1] for n in changed)), len(more)), flush=True)
        todo |= more
    unseen = unseen_imports(sources, out, {p for p in todo if p in sources.files}, cfg["COMPILECP"])
    if unseen:
        print("\n".join(unseen))
        print("%s: FAILED, it does not compile" % NAME, flush=True)
        sys.exit(1)
    stale = None
    if left_out:
        print("\n".join(dict.fromkeys(errors)), flush=True)
        stale = "%s does not compile, so %d edited file%s there ran as last built" % (
            ", ".join(sorted({os.path.relpath(m, ROOT).replace(os.sep, "/") for m in left_out})), len(skipped),
            "" if len(skipped) == 1 else "s")
    return len(todo), stale


def unseen_imports(sources, out, compiled, visible):
    """Imports in main code of a jar its module's main classpath lacks. The one compile here sees every test jar, so
    javac would pass what Gradle's compileJava rejects."""
    def classes_in(entries):
        found = set()
        for entry in entries:
            if entry.endswith(".jar") and os.path.exists(entry):
                with contextlib.suppress(OSError, zipfile.BadZipFile), zipfile.ZipFile(entry) as jar:
                    found.update(n[:-6] for n in jar.namelist() if n.endswith(".class"))
            elif os.path.isdir(entry):
                found.update(n[:-6].replace(os.sep, "/") for n in listing(entry) if n.endswith(".class"))
        return found

    built = [out] + [classes for _, classes, _ in sources.roots]
    names, lines, extra = {}, [], None
    for path in sorted(compiled):
        module = path.split(os.sep + "src" + os.sep)[0]
        if os.sep + os.path.join("src", "main", "java") + os.sep not in path:
            continue
        deps = os.path.join(CACHE, "deps--%s.txt" % os.path.relpath(module, ROOT).replace(os.sep, "-"))
        if module not in names:
            entries = open(deps, encoding="utf-8").read().split("\n") if os.path.exists(deps) else []
            names[module] = classes_in(entries)
        if not names[module]:
            continue
        if extra is None:
            extra = classes_in(visible)
        with open(path, encoding="utf-8", errors="replace") as f:
            imports = re.findall(r"^import\s+(?!static)([\w.]+);", f.read(), re.M)
        for name in imports:
            parts = name.split(".")
            # An import may name a class nested in another, whose file says `$`
            forms = ["/".join(parts[:i]) + "".join("$" + p for p in parts[i:]) for i in range(len(parts), 1, -1)]
            # Only what this compile could see and the module's cannot; the JDK's own are in neither
            if not any(form in extra for form in forms):
                continue
            if any(form in names[module] or any(os.path.exists(os.path.join(b, form + ".class")) for b in built)
                   for form in forms):
                continue
            lines.append("%s: error: %s is not on this module's main compile classpath" % (path, name))
    return lines


# Somebody is using the computer: the test JVM gets half of it, and all of its processes give way
CORES = max(1, (os.cpu_count() or 2) // 2)


def keep(sources, out, written):
    """Keeps what compiled, for the runs after: each class into its folder's copy, dated from when its sources were
    read, and the classes that are gone taken out. So a run compiles what changed since the last one, not since Gradle's
    last build, which grows all day where nothing builds with Gradle."""
    owners = {name.replace(".", os.sep): index for name, index in sources.files.values()}
    beside = {(os.path.dirname(name.replace(".", os.sep)), os.path.basename(path)): index
              for path, (name, index) in sources.files.items()}
    moves = {}
    for path in listing(out):
        if not path.endswith(".class"):
            continue
        index = owners.get(path[:-6].split("$")[0])
        if index is None:  # a second class in a file is named after neither
            read = read_class(os.path.join(out, path))
            index = beside.get((os.path.dirname(path), read[0] if read else ""))
        if index is not None:
            moves.setdefault(index, []).append(path)
    for index in set(moves) | {i for i, _ in sources.dropped}:
        home = sources.home[index]
        os.makedirs(home, exist_ok=True)
        open(home + ".keeping", "w").close()
        for _, path in [d for d in sources.dropped if d[0] == index]:
            if path not in moves.get(index, ()):
                with contextlib.suppress(OSError):
                    os.remove(os.path.join(home, path))
        for path in moves.get(index, ()):
            target = os.path.join(home, path)
            os.makedirs(os.path.dirname(target), exist_ok=True)
            part = "%s.%d.part" % (target, os.getpid())
            shutil.copy2(os.path.join(out, path), part)
            os.utime(part, ns=(written, written))
            try:
                os.replace(part, target)
            except OSError:  # a test JVM has it open: compiled again next time
                os.remove(part)
        with contextlib.suppress(OSError):
            os.remove(home + ".keeping")


def give_way():
    """Lowers this process's priority, which what it starts inherits."""
    if os.name == "nt":
        import ctypes
        kernel = ctypes.windll.kernel32
        kernel.GetCurrentProcess.restype = ctypes.c_void_p
        kernel.SetPriorityClass(ctypes.c_void_p(kernel.GetCurrentProcess()), subprocess.BELOW_NORMAL_PRIORITY_CLASS)
    else:
        os.nice(10)


def run(module, source_set, classes):
    cfg = read_config(module, source_set)
    # Only where there is neither Gradle's nor a copy: one missing because a build is remaking it is in the copy
    if any(not os.path.exists(folder) and not listing(copy_of(folder))
           for folder in (os.path.join(m, "build", "classes", "java", "main") for m in modules_of(cfg))):
        print("building once with Gradle ...", flush=True)
        gradle("%s:%sClasses" % (project(module), source_set))
    modules = modules_of(cfg)
    test_module = os.path.normpath(os.path.join(ROOT, module))
    start = time.time()
    os.makedirs(MIRROR, exist_ok=True)
    snapshot = Snapshot()
    for key in ("CP", "COMPILECP"):
        cfg[key] = [snapshot.of(entry) for entry in cfg[key]]
    # Everything is compiled against, but only what Gradle's test runs with is run with: another module's services
    # would load into it
    running = modules_of({"CP": read_config(module, source_set)["CP"], "COMPILECP": []})
    # Source resources ahead of the built ones, so an edited stylesheet is read as it is on disk
    front = [os.path.join(test_module, "src", source_set, "resources")]
    front += [os.path.join(m, "src", "main", "resources") for m in running]

    work = tempfile.mkdtemp(prefix="run-", dir=CACHE)
    try:
        # A set such as unicodeTest can use what `test` compiled
        helpers = [m for m in modules if os.path.join(m, "build", "classes", "java", "test")
                   in map(os.path.normpath, read_config(module, source_set)["COMPILECP"])]
        written = time.time_ns()
        sources = Sources(modules, test_module, source_set, snapshot, work, helpers)
        out = os.path.join(work, "classes")
        os.makedirs(out)
        tests = os.path.join(test_module, "src", source_set, "java")
        wanted = {os.path.join(tests, name.replace(".", os.sep) + ".java") for name in classes}
        count, stale = compile_stale(cfg, sources, front, out, work, test_module, tests, wanted)
        if not stale and (count or sources.dropped):
            keep(sources, out, written)
        compiled = time.time()
        print("compiled %d files in %.1fs" % (count, compiled - start), flush=True)

        built = [c for _, c, m in sources.roots if m in running]
        classpath = [out] + front + built + [sources.seen(e) for e in cfg["CP"]]
        process = subprocess.Popen(
            [cfg["JAVA"], argfile(work, "java.args", cfg["JVM"] + [
                "-XX:ActiveProcessorCount=%d" % CORES, "-cp", os.pathsep.join(classpath), "org.junit.runner.JUnitCore", *classes])],
            cwd=cfg["DIR"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        for line in process.stdout:
            if b"[crystalgraphics] platform service" not in line:
                sys.stdout.buffer.write(line)
        sys.stdout.flush()
        code = process.wait()
        print("%s %s: tests %.1fs, total %.1fs" % (module, source_set, time.time() - compiled, time.time() - start))
        return code, stale
    finally:
        shutil.rmtree(work, ignore_errors=True)


def matching(pattern):
    """Every test class whose full name matches, as find() gives one."""
    found = []
    for module, source_set in SETS:
        root = os.path.join(ROOT, module, "src", source_set, "java")
        for folder, _, names in os.walk(root):
            for name in names:
                path = os.path.join(folder, name)
                full = os.path.relpath(path, root)[:-5].replace(os.sep, ".")
                if name.endswith("Test.java") and fnmatch.fnmatchcase(full, pattern):
                    with open(path, encoding="utf-8", errors="replace") as f:
                        text = f.read()
                    # A base class of others has no run of its own
                    if "@Test" in text and not re.search(r"\babstract\s+class\b", text):
                        found.append((module, source_set, full))
    if not found:
        sys.exit("%s: no such test class" % pattern)
    return found


def find(test):
    """(module, source set, full class name) of a test given by its simple or full name."""
    tail = test.replace(".", os.sep) + ".java"
    matches, every = [], []
    for module, source_set in SETS:
        root = os.path.join(ROOT, module, "src", source_set, "java")
        for folder, _, names in os.walk(root):
            for name in names:
                path = os.path.join(folder, name)
                every.append(name[:-5])
                if path == os.path.join(root, tail) or path.endswith(os.sep + tail):
                    matches.append((module, source_set, os.path.relpath(path, root)[:-5].replace(os.sep, ".")))
    if len(matches) != 1:
        close = difflib.get_close_matches(test.rsplit(".", 1)[-1], [n for n in every if n.endswith("Test")], 3)
        sys.exit("%s: %s" % (test, "no such test class" + (", close: " + ", ".join(close) if close else "") if not matches
                             else "give the full name: " + ", ".join(m[2] for m in matches)))
    return matches[0]


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    give_way()
    groups = {}
    for test in sys.argv[1:]:
        found = matching(test) if "*" in test else [find(test)]
        if "*" in test:
            print("%s matches %d test class%s" % (test, len(found), "" if len(found) == 1 else "es"), flush=True)
        for module, source_set, name in found:
            groups.setdefault((module, source_set), []).append(name)
    began = time.time()
    results = []
    try:
        for (module, source_set), names in groups.items():
            results.append(run(module, source_set, names))
    except SystemExit:  # it does not compile, or Gradle failed
        timings.record("tests", began, classes=len(sys.argv) - 1, ok=False)
        raise
    timings.record("tests", began, classes=sum(len(n) for n in groups.values()),
                   ok=not any(code or why for code, why in results))
    codes = [code for code, _ in results]
    stale = sorted({why for _, why in results if why})
    print("tests: %s" % ("FAILED" + "".join(", " + why for why in stale) if any(codes) or stale else "PASSED"))
    sys.exit(max(codes) or bool(stale))


if __name__ == "__main__":
    main()
