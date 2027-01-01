"""Compiles what changed for a harness run, with javac instead of Gradle. harness.py --build calls it.

    python -I CrystalGraphics/tools/devbuild/harness.py --build --mode=cgui-desktop

Each module the run loads has a folder of classes of its own, build/devbuild/classes/<module>: Gradle's output, brought up to date
before each compile, with what javac made since on top. The compiler is tests.py's: the edited files, then the files that
use a class whose public shape changed. A run gets the classes and resources newer than Gradle's jar ahead of it.
Gradle's output is never written.

Gradle still runs (harness.py decides by needs_gradle) for a build file changed since the last one, a -P, and the first
build.
"""
import contextlib
import glob
import json
import os
import re
import shutil
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import tests  # noqa: E402  the compiler this shares

tests.NAME = "harness"

ROOT = tests.ROOT
FAST = os.path.join(ROOT, "build", "devbuild", "classes")
RECORDS = os.path.join(ROOT, "build", "devbuild", "modules")
# The modules whose main sources may name no Minecraft, loader or LWJGL type: their compileJava checks it
GUARDED = ("core", "CrystalGraphics/core", "CrystalGraphics/platform")
# Modules that open a class loader of their own over their one jar or folder (EngineHost): all their classes must sit in
# one place, or package-private access fails across the two loaders
WHOLE = ("language",)
BANNED = re.compile(r"^\s*import\s.*(net\.minecraft|cpw\.mods\.fml|net\.minecraftforge|org\.lwjgl)", re.M)


class Failed(Exception):
    pass


def modules(classpath):
    """The recorded modules whose jar or class folder the run loads, each with its key and the entry it is loaded as."""
    loaded = {os.path.normcase(os.path.normpath(e)): e for e in classpath}
    found = []
    for path in sorted(glob.glob(os.path.join(glob.escape(RECORDS), "*.json"))):
        with open(path, encoding="utf-8") as f:
            module = json.load(f)
        for built in (module["jar"], module["classes"]):
            entry = built and loaded.get(os.path.normcase(os.path.normpath(built)))
            if entry:
                module.update(key=os.path.basename(path)[:-5], entry=entry)
                found.append(module)
                break
    return found


def needs_gradle(launch_file):
    """Why javac alone cannot bring the last build up to date, or None."""
    if not os.path.exists(launch_file) or not glob.glob(os.path.join(glob.escape(RECORDS), "*.json")):
        return "nothing is built yet"
    built = os.path.getmtime(launch_file)
    for pattern in tests.BUILD_FILES + [os.path.relpath(os.path.join(HERE, "harness.gradle"), ROOT)]:
        for path in glob.glob(os.path.join(ROOT, pattern)):
            if os.path.isfile(path) and os.path.getmtime(path) > built:
                return "%s changed" % os.path.relpath(path, ROOT)
    return None


def locked():
    """One build at a time: the next one finds most of its work done."""
    return held("lock", "another build")


def publishing():
    """Held to write the modules' folders, or to copy them. A build takes it only to write, so a launch beside one does
    not wait for its compile: it gets the classes of before it, all of them. Not reentrant."""
    return held("publish", "the classes to be written")


@contextlib.contextmanager
def held(name, what):
    os.makedirs(FAST, exist_ok=True)
    with open(os.path.join(FAST, name), "a+b") as file:
        if os.name == "nt":
            import msvcrt
            began = said = time.time()
            while True:
                try:
                    file.seek(0)
                    msvcrt.locking(file.fileno(), msvcrt.LK_NBLCK, 1)
                    break
                except OSError:
                    if time.time() - said > 5:
                        said = time.time()
                        print("harness: waiting for %s (%d s)" % (what, said - began), flush=True)
                    time.sleep(0.1)
            try:
                yield
            finally:
                file.seek(0)
                msvcrt.locking(file.fileno(), msvcrt.LK_UNLCK, 1)
        else:
            import fcntl
            fcntl.lockf(file, fcntl.LOCK_EX)
            yield


@contextlib.contextmanager
def ceiling():
    """The limit Gradle's builds run under (cpu-ceiling.gradle.kts): the first half of the threads, or cgCpus of them,
    at below normal priority. javac inherits it; the game after it does not."""
    if os.name != "nt":
        yield
        return
    import ctypes
    kernel = ctypes.windll.kernel32
    kernel.GetCurrentProcess.restype = ctypes.c_void_p
    kernel.SetProcessAffinityMask.argtypes = [ctypes.c_void_p, ctypes.c_size_t]
    kernel.GetProcessAffinityMask.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p]
    kernel.SetPriorityClass.argtypes = [ctypes.c_void_p, ctypes.c_uint]
    kernel.GetPriorityClass.argtypes = [ctypes.c_void_p]
    process = ctypes.c_void_p(kernel.GetCurrentProcess())
    mask, system = ctypes.c_size_t(), ctypes.c_size_t()
    kernel.GetProcessAffinityMask(process, ctypes.byref(mask), ctypes.byref(system))
    priority = kernel.GetPriorityClass(process)
    threads = os.cpu_count() or 2
    count = threads // 2
    home = os.environ.get("GRADLE_USER_HOME") or os.path.join(os.path.expanduser("~"), ".gradle")
    with contextlib.suppress(OSError), open(os.path.join(home, "gradle.properties"), encoding="utf-8") as f:
        for asked in re.findall(r"^cgCpus\s*=\s*(\d+)", f.read(), re.M):
            count = int(asked)
    if 0 < count < threads:
        kernel.SetProcessAffinityMask(process, (1 << count) - 1)
    kernel.SetPriorityClass(process, 0x4000)  # below normal
    try:
        yield
    finally:
        kernel.SetProcessAffinityMask(process, mask.value)
        kernel.SetPriorityClass(process, priority)


def view(module):
    return os.path.join(FAST, module["key"])


def known_sources(module):
    roots = module["sources"] + glob.glob(os.path.join(glob.escape(module["dir"]), "build", "generated", "sources",
                                                       "*", "java", "main"))
    return roots, {os.path.join(at, n) for root in roots for at, _, names in os.walk(root) for n in names
                   if n.endswith(".java")}


def sync(module):
    """Brings the module's folder up to Gradle's output, and returns the classes whose source is gone from it."""
    built, mine = module["classes"], view(module)
    if os.path.exists(mine + ".moving"):  # a build died while writing it
        shutil.rmtree(mine, ignore_errors=True)
        os.remove(mine + ".moving")
    os.makedirs(mine, exist_ok=True)
    roots, known = known_sources(module)
    had = tests.listing(mine)
    for path, (written, _) in tests.listing(built).items():
        if path in had and had[path][0] >= written:
            continue
        source = os.path.join(built, path)
        if path.endswith(".class") and tests.is_orphan(roots, path, built, known):
            continue
        with contextlib.suppress(OSError):
            if tests.whole(source) and tests.copy_whole(source, os.path.join(mine, path)) and path.endswith(".class"):
                tests.predate(os.path.join(mine, path), written, path, roots)
    gone = {p for p in had if p.endswith(".class") and tests.is_orphan(roots, p, mine, known)}
    for path in gone:
        with contextlib.suppress(OSError):
            os.remove(os.path.join(mine, path))
    return {p[:-6].replace(os.sep, "/") for p in gone}


def declares(path):
    """Whether a source has a type in it. A file a version directive comments out whole makes no class, ever."""
    with open(path, encoding="utf-8", errors="replace") as f:
        code = re.sub(r"//[^\n]*|/\*.*?\*/", "", f.read(), flags=re.S)
    return re.search(r"\b(class|interface|enum|record)\s+\w", code) is not None


class Sources(tests.Sources):
    """tests.py's sources over each module's folder: what it compiles against, and what an edited file is compared with."""

    def __init__(self, loaded, gone, work):
        self.roots, self.files, self.read, self.views = [], {}, {}, {}
        self.gone, self.work = set(gone), work
        self.writing = None  # publishing(), held from the first class taken out until the new ones are in
        self.modules = []  # the module of each root
        for module in loaded:
            for root in module["sources"]:
                index = len(self.roots)
                self.roots.append((root, view(module), module["dir"]))
                self.modules.append(module)
                for at, _, names in os.walk(root):
                    for name in names:
                        if name.endswith(".java") and name not in ("package-info.java", "module-info.java"):
                            path = os.path.join(at, name)
                            self.files[path] = (os.path.relpath(path, root)[:-5].replace(os.sep, "."), index)

    def stale(self):
        for path in super().stale():
            name, index = self.files[path]
            built = os.path.join(self.classes(index), name.replace(".", os.sep) + ".class")
            if os.path.exists(built) or declares(path):
                yield path

    def write(self):
        if not self.writing:
            self.writing = publishing()
            self.writing.__enter__()

    def written(self):
        if self.writing:
            self.writing.__exit__(None, None, None)
            self.writing = None

    def drop(self, index, paths):
        # A copy taken now would have the class gone and its users not yet recompiled
        self.write()
        self.gone.update(p[:-6].replace(os.sep, "/") for p in paths)
        for path in paths:
            with contextlib.suppress(OSError):
                os.remove(os.path.join(self.classes(index), path))
        self.read.pop(self.classes(index), None)


def place(sources, out, written):
    """Moves what javac made into each module's folder, dated from when its sources were read."""
    owners = {name.replace(".", os.sep): index for name, index in sources.files.values()}
    beside = {(os.path.dirname(name.replace(".", os.sep)), os.path.basename(path)): index
              for path, (name, index) in sources.files.items()}
    moves = {}
    for path in tests.listing(out):
        if not path.endswith(".class"):
            continue
        index = owners.get(path[:-6].split("$")[0])
        if index is None:  # a second class in a file is named after neither
            read = tests.read_class(os.path.join(out, path))
            index = beside.get((os.path.dirname(path), read[0] if read else ""))
        if index is None:
            raise Failed("no source found for %s" % path)
        moves.setdefault(index, []).append(path)
    for index, paths in moves.items():
        mine = sources.classes(index)
        open(mine + ".moving", "w").close()
        for path in paths:
            target = os.path.join(mine, path)
            os.makedirs(os.path.dirname(target), exist_ok=True)
            os.replace(os.path.join(out, path), target)
            os.utime(target, ns=(written, written))
        os.remove(mine + ".moving")


def compile_changed(java, loaded, runs=()):
    """Compiles what changed in the loaded modules into their folders; returns the number of files compiled.
    runs is the run's own classpath."""
    pending = os.path.join(FAST, "gone.json")  # kept until the users of a deleted class have compiled
    gone = set()
    with contextlib.suppress(OSError, ValueError), open(pending, encoding="utf-8") as f:
        gone = set(json.load(f))
    with publishing():
        for module in loaded:
            gone |= sync(module)
    with open(pending, "w", encoding="utf-8") as f:
        json.dump(sorted(gone), f)
    work = tempfile.mkdtemp(prefix="run-", dir=FAST)
    sources = None
    try:
        written = time.time_ns()
        sources = Sources(loaded, gone, work)
        replaced = {os.path.normcase(os.path.normpath(p)) for m in loaded for p in (m["jar"], m["classes"]) if p}

        def union(key, first=()):
            return list(dict.fromkeys(e for e in [*first, *(e for m in loaded for e in m[key])]
                                      if os.path.normcase(os.path.normpath(e)) not in replaced and os.path.exists(e)))

        cfg = {"JAVA": java, # The run's libraries first: modules compile against floors of their own (LWJGL 2, 3.2, 3.4), which
               # share package names, and one javac takes the first it finds
               "COMPILECP": union("classpath", runs), "APT": os.pathsep.join(union("apt")),
               "ARG": ["-g"] + list(dict.fromkeys(a for m in loaded for a in m["args"]))}
        out = os.path.join(work, "classes")
        try:
            count, left_out = tests.compile_stale(cfg, sources, [], out, work, "", os.path.join(work, "no-tests"), set())
        except SystemExit:
            raise Failed("it does not compile")
        if left_out:
            raise Failed("it does not compile")
        if count:
            guard(sources, out)
            sources.write()
            place(sources, out, written)
        os.remove(pending)
        return count
    finally:
        if sources:
            sources.written()
        shutil.rmtree(work, ignore_errors=True)


def guard(sources, out):
    """The import guard of the modules that have one, over what was just compiled."""
    guarded = [os.path.join(ROOT, *m.split("/"), "src", "main", "java") + os.sep for m in GUARDED]
    compiled = {os.path.splitext(p)[0].split("$")[0] for p in tests.listing(out)}
    found = []
    for path, (name, _) in sources.files.items():
        if name.replace(".", os.sep) in compiled and any(path.startswith(g) for g in guarded):
            with open(path, encoding="utf-8", errors="replace") as f:
                if BANNED.search(f.read()):
                    found.append(os.path.relpath(path, ROOT))
    if found:
        raise Failed("Minecraft, loader or LWJGL imports in a loader-blind module: " + ", ".join(found))


def took(count, began, waited):
    """The line a build ends with; a wait for another build is not its compile time."""
    line = "compiled %d file%s in %.1fs" % (count, "" if count == 1 else "s", time.time() - began - waited)
    return line + (", after %.1fs waiting for another build" % waited if waited >= 1 else "")


def build(launch):
    """Brings the run's classes up to date with the sources; raises Failed where they do not compile."""
    began = time.time()
    with locked(), ceiling():
        waited = time.time() - began
        count = compile_changed(launch["java"], modules(launch["classpath"]), launch["classpath"])
    print("harness: " + took(count, began, waited), flush=True)
    return count, waited


def ahead(launch_file, launch, stored):
    """What to put ahead of the run's classpath: a folder per module of what is newer than Gradle's build (a WHOLE
    module's classes all of them, once any is newer). stored makes a folder of (source, path inside it) files."""
    entries = []
    with publishing():
        for module in modules(launch["classpath"]):
            loaded = module["entry"]
            since = os.stat(loaded if loaded.endswith(".jar") and os.path.exists(loaded) else launch_file).st_mtime_ns
            found = [(folder, path, written > since) for folder in [view(module)] + module["resources"]
                     for path, (written, _) in tests.listing(folder).items()]
            if not any(newer for _, _, newer in found):
                continue
            every = module["key"] in WHOLE
            # A later folder's file of the same path wins, as its copy over the earlier one would
            files = {path: os.path.join(folder, path) for folder, path, newer in found
                     if newer or every and folder == view(module)}
            entries.append(str(stored([(source, path) for path, source in files.items()])))
    return entries
