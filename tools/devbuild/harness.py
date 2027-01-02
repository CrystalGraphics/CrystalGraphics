#!/usr/bin/env python3
"""Starts the GL debug harness with java directly, so a launch costs no Gradle.

    python -I CrystalGraphics/tools/devbuild/harness.py --build --mode=cgui-desktop   # after editing code: compiles, then launches
    python -I CrystalGraphics/tools/devbuild/harness.py --mode=cgui-desktop           # what is built already, at once
    python -I CrystalGraphics/tools/devbuild/harness.py --check                       # does it compile? builds and exits
    python -I CrystalGraphics/tools/devbuild/harness.py -Dcrystalgui.paint.idleSkip=false -Xlog:gc --mode=cgui-gallery --rhi=vulkan

-D, -X and agents go to the JVM, everything else to the harness. --build compiles with javac (javac.py); Gradle
runs the first time, after a build file changes, with --gradle, and for a -P (cgExample, harness.assetRoots,
harness.extraClasspath), which stays until Gradle next builds. Without --build it runs what was last built, and says so
where a source file is newer. It reads a copy of the build, as runHarness does, so a build beside it breaks neither.
--downlevel still needs runHarness (-Pharness.downlevel).
"""
import contextlib
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import javac  # noqa: E402
import timings  # noqa: E402

ROOT = Path(javac.ROOT)
LAUNCH = ROOT / "build" / "devbuild" / "launch.json"
COPIES = ROOT / "build" / "run-copies"
POOL = COPIES / "files"  # each copied file once, which the stored folders link to
TABLE = ROOT / ".gradle" / "output-locks.txt"
SHARED = ROOT / "build" / "devbuild" / "cds"


def build(properties):
    wrapper = str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    done = subprocess.run([wrapper, "-q", "--console=plain", "-I",
                           str(Path(__file__).resolve().with_name("harness.gradle")), ":gl-debug-harness:writeHarnessLaunch", *properties], cwd=ROOT)
    if done.returncode:
        sys.exit("harness: the build failed")


def stale(classpath):
    """Whether a Java source is newer than everything built for the run."""
    built = 0.0
    for entry in [*classpath, str(javac.FAST)]:
        path = Path(entry)
        if ROOT in path.parents and path.exists():
            files = path.rglob("*.class") if path.is_dir() else [path]
            built = max([built] + [f.stat().st_mtime for f in files])
    for tree in ("core", "language", "taffy", "harness-scenes", "gl-debug-harness", "CrystalGraphics/core",
                 "CrystalGraphics/platform", "CrystalGraphics/runtime/lwjgl"):
        for base, dirs, files in os.walk(ROOT / tree):
            dirs[:] = [d for d in dirs if d not in ("build", "test", "headlessTest", "trackedTest", "resources")
                       and not d.startswith(".")]
            for name in files:
                if name.endswith(".java") and os.path.getmtime(os.path.join(base, name)) > built:
                    return os.path.join(base, name)
    return None


@contextlib.contextmanager
def table():
    """Gradle's table of who holds which build folder (output-locks.gradle.kts), locked, as a list of lines to change."""
    TABLE.parent.mkdir(exist_ok=True)
    with open(TABLE, "r+b" if TABLE.exists() else "w+b") as file:
        # Java locks the whole file; a lock on its first byte collides with that
        if os.name == "nt":
            import msvcrt
            while True:
                try:
                    file.seek(0)
                    msvcrt.locking(file.fileno(), msvcrt.LK_NBLCK, 1)
                    break
                except OSError:
                    time.sleep(0.02)
        else:
            import fcntl
            fcntl.lockf(file, fcntl.LOCK_EX)
        try:
            file.seek(0)
            lines = [line for line in file.read().decode().split("\n") if line.strip()]
            yield lines
            file.seek(0)
            file.truncate()
            file.write("\n".join(lines).encode())
            file.flush()
        finally:
            if os.name == "nt":
                file.seek(0)
                msvcrt.locking(file.fileno(), msvcrt.LK_UNLCK, 1)


@contextlib.contextmanager
def reading(classpath):
    """Holds the build folders of the classpath as a reader, so no build rewrites a jar while it is copied."""
    modules = set()
    for entry in classpath:
        path = Path(entry)
        if ROOT in path.parents:
            parts = path.relative_to(ROOT).parts
            if "build" in parts:
                modules.add("/" + "/".join(parts[:parts.index("build")]))
    mine = f"{os.getpid()}|harness.py|:harness.py|read|"
    began = said = time.time()
    while True:
        with table() as lines:
            if not any(l.split("|")[3] != "read" and l.split("|")[4] in modules and not l.startswith(mine) for l in lines):
                lines.extend(mine + m for m in sorted(modules))
                break
        # A killed build's lines stay until Gradle next writes the table, so give up as Gradle does
        if time.time() - began > 600:
            break
        if time.time() - said > 5:
            said = time.time()
            print("harness: waiting for a build to finish writing")
        time.sleep(0.1)
    try:
        yield
    finally:
        with table() as lines:
            lines[:] = [l for l in lines if not l.startswith(mine)]


def linked(source, stat, target):
    """Puts a copy of `source` at `target`: a hard link to the one copy kept of that file as it is now, so a folder with
    one file changed costs one copy, not thousands. Nothing writes into a stored folder, so the links are safe."""
    name = hashlib.sha1(f"{source}|{stat.st_mtime_ns}|{stat.st_size}".encode()).hexdigest()[:20]
    kept = POOL / name[:2] / name
    try:
        os.link(kept, target)
        return
    except OSError:  # not kept yet, or a volume without hard links
        pass
    try:
        kept.parent.mkdir(parents=True, exist_ok=True)
        part = kept.with_name(f"{name}.{os.getpid()}.part")
        shutil.copy2(source, part)
        os.replace(part, kept)
        os.link(kept, target)
    except OSError:
        shutil.copy2(source, target)


def stored(files):
    """A folder holding exactly these (source, path inside it) files, made once and shared by every run until one of
    them changes: a launch with nothing new copies nothing. A run only reads it.

    Directly under run-copies: the engine reads build/run-copies/<folder>/<path> as a copy of <path>, which is how it
    finds the source folders to hot reload."""
    sizes, stats = [], []
    for source, inside in files:
        stat = os.stat(source)
        stats.append(stat)
        sizes.append(f"{inside}|{stat.st_mtime_ns}|{stat.st_size}")
    target = COPIES / ("store-" + hashlib.sha1("\n".join(sorted(sizes)).encode()).hexdigest()[:16])
    if target.is_dir():
        with contextlib.suppress(OSError):
            os.utime(target)  # in use: not pruned
        return target
    part = COPIES / f"{target.name}.{os.getpid()}.part"
    for folder in {(part / inside).parent for _, inside in files}:
        folder.mkdir(parents=True, exist_ok=True)
    with ThreadPoolExecutor(8) as pool:  # each link waits on the disk, not on Python
        list(pool.map(lambda of: linked(of[0][0], of[1], part / of[0][1]), zip(files, stats)))
    try:
        os.replace(part, target)
    except OSError:  # another run made it first
        shutil.rmtree(part, ignore_errors=True)
    return target


def packed(files, name="classes.jar"):
    """stored() as one jar. Java looks for each class it loads in every folder ahead of it on the classpath, a disk
    check each, and in a jar only an index: twelve folders of fresh classes took a fifth of the start."""
    sizes = []
    for source, inside in files:
        stat = os.stat(source)
        sizes.append(f"{inside}|{stat.st_mtime_ns}|{stat.st_size}")
    target = COPIES / ("store-" + hashlib.sha1("\n".join(["jar", name, *sorted(sizes)]).encode()).hexdigest()[:16]) / name
    if target.is_file():
        with contextlib.suppress(OSError):
            os.utime(target.parent)  # in use: not pruned
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    part = target.with_name(f"{target.name}.{os.getpid()}.part")
    with zipfile.ZipFile(part, "w", zipfile.ZIP_STORED, strict_timestamps=False) as jar:
        for source, inside in files:
            jar.write(source, inside)
    try:
        os.replace(part, target)
    except OSError:  # another run made it first
        part.unlink(missing_ok=True)
    return target


def prune():
    """Removes what no launch has used for a day; Windows refuses to move what a run still holds."""
    removed = False
    for old in [*COPIES.glob("store*"), *COPIES.glob("instant-*")]:
        try:
            if time.time() - old.stat().st_mtime <= 86400:
                continue
            aside = old.with_name(old.name + "-done")
            old.rename(aside)
        except OSError:  # held, or another run removed it first
            continue
        shutil.rmtree(aside, ignore_errors=True)
        removed = True
    if removed:  # kept files no folder links to any more
        for kept in POOL.glob("*/*"):
            with contextlib.suppress(OSError):
                if os.stat(kept).st_nlink == 1:
                    kept.unlink()


def files_of(folder, prefix):
    return [(os.path.join(folder, path), os.path.join(prefix, path)) for path in javac.tests.listing(folder)]


def copy(classpath, pack=False):
    """The run's own copy of every built entry, each at its path under ROOT inside a stored folder. With `pack`, a folder
    of classes alone comes as a jar; Minecraft's mod folders have to stay folders."""
    out = []
    for entry in classpath:
        path = Path(entry)
        if not path.exists():
            # An empty source set's folder is never made; a jar that is gone means the record is old
            if path.suffix == ".jar":
                sys.exit(f"harness: {path.name} is missing; run with --build")
            continue
        if ROOT not in path.parents or "build" not in path.relative_to(ROOT).parts:
            out.append(str(path))
            continue
        inside = str(path.relative_to(ROOT))
        files = files_of(str(path), inside) if path.is_dir() else [(str(path), inside)]
        if pack and path.is_dir() and files and all(f.endswith(".class") for _, f in files):
            out.append(str(packed(files_of(str(path), ""), "classes.jar")))
        elif files:
            out.append(str(stored(files) / inside))
    return out


def libraries(classpath):
    """The jars no edit here rewrites: everything from outside the checkout."""
    return [str(path) for path in map(Path, classpath) if ROOT not in path.parents and path.is_file()]


def shared_archive(launch, jars):
    """Where Java's class archive for these libraries belongs: another JDK, jar or JVM option is another file."""
    seen = [*launch["jvmArgs"]]
    for path in (launch["java"], *jars):
        stat = os.stat(path)
        seen.append(f"{path}|{stat.st_mtime_ns}|{stat.st_size}")
    return SHARED / ("libraries-" + hashlib.sha1("\n".join(seen).encode()).hexdigest()[:16] + ".jsa")


def dump(launch, jars, listed, archive):
    """Builds `archive` from the class list a run left, of Java's and the libraries' classes alone, so it holds through
    every edit here. Half a second off each later start. Returns False where this Java cannot."""
    # A line with a source is a class another loader defined, which the dump refuses
    rows = [row for row in listed.read_text(encoding="utf-8", errors="replace").splitlines() if "source:" not in row]
    listed.write_text("\n".join(rows) + "\n", encoding="utf-8")
    args, part = listed.with_suffix(".args"), listed.with_suffix(".part")
    joined = os.pathsep.join(jars).replace("\\", "/")
    args.write_text(f'-cp "{joined}"\n', encoding="utf-8")
    done = subprocess.run([launch["java"], *launch["jvmArgs"], "-Xshare:dump", f"-XX:SharedClassListFile={listed}",
                           f"-XX:SharedArchiveFile={part}", "-XX:+AOTClassLinking", "-Xlog:disable", f"@{args}"],
                          cwd=launch["dir"], capture_output=True)
    args.unlink(missing_ok=True)
    if done.returncode or not part.is_file():
        part.unlink(missing_ok=True)
        return False
    os.replace(part, archive)
    for old in SHARED.glob("libraries-*"):
        if old.stem.split(".")[0] != archive.stem:
            with contextlib.suppress(OSError):
                old.unlink()
    return True


def own_copies(recorded, given):
    """The recorded JVM options, the engines folder among them copied as the classpath is."""
    out = []
    for option in recorded:
        name, _, value = option.partition("=")
        if name == "-Dcrystalgui.engines.dir" and Path(value).is_dir():
            inside = str(Path(value).relative_to(ROOT))
            option = f"{name}={stored(files_of(value, inside)) / inside}"
        # Roots given by hand come ahead of the run's own, as runHarness merges them
        if name == "-Dcrystalgraphics.resourceOverrideDirs":
            for mine in [g for g in given if g.startswith(name + "=")]:
                given[given.index(mine)] = name + "=" + os.pathsep.join([mine.partition("=")[2], value])
        out.append(option)
    return out


def main():
    args = sys.argv[1:]
    properties = [a for a in args if a.startswith("-P")]
    built = "--build" in args or "--gradle" in args or "--check" in args or bool(properties)
    reason = None
    began = time.time()
    seen = {"mode": next((a[len("--mode="):] for a in args if a.startswith("--mode=")), None),
            "check": "--check" in args or None}

    def note(**more):
        timings.record("harness", began, **{**seen, **more})

    if not LAUNCH.exists():
        reason = "nothing is built yet"
    elif built:
        reason = "asked" if properties or "--gradle" in args else javac.needs_gradle(str(LAUNCH))
    if reason:
        print(f"harness: building with Gradle ({reason})", flush=True)
        try:
            build(properties)
        except SystemExit:
            note(route="gradle", reason=reason, build=time.time() - began, ok=False)
            raise
        seen.update(route="gradle", reason=reason, build=time.time() - began)
    launch = json.loads(LAUNCH.read_text(encoding="utf-8"))
    if built and not reason:
        try:
            count, waited = javac.build(launch)
            seen.update(route="javac", files=count, waited=waited, build=time.time() - began)
        except javac.Failed as failed:
            note(route="javac", build=time.time() - began, ok=False)
            sys.exit(f"harness: the build failed: {failed}")
    if "--check" in args:
        note()
        return
    jvm = [a for a in args if a.startswith(("-D", "-X", "-javaagent", "-agentlib"))]
    rest = [a for a in args if a not in ("--build", "--gradle") and a not in jvm and a not in properties]
    COPIES.mkdir(parents=True, exist_ok=True)
    held = time.time()
    with reading(launch["classpath"]):
        seen["waited"] = seen.get("waited", 0.0) + time.time() - held
        jars = libraries(launch["classpath"])
        entries = copy([entry for entry in launch["classpath"] if str(Path(entry)) not in jars], pack=True)
        # The libraries first: Java takes the class archive only where the classpath starts as it did when dumped
        classpath = os.pathsep.join(jars + javac.ahead(str(LAUNCH), launch, packed) + entries).replace("\\", "/")
        options = own_copies(launch["jvmArgs"], jvm)
    archive, classes = shared_archive(launch, jars), None
    # A run naming an archive of its own takes neither
    if not any("AOT" in a or "Shar" in a or "Xshare" in a for a in [*options, *jvm]):
        if archive.is_file():
            options += [f"-XX:SharedArchiveFile={archive}", "-Xlog:cds=off,aot=off"]
        elif not archive.with_suffix(".failed").exists():
            SHARED.mkdir(parents=True, exist_ok=True)
            classes = archive.with_name(f"{archive.stem}.{os.getpid()}.lst")
            options += [f"-XX:DumpLoadedClassList={classes}"]
    # An argument file: the classpath alone is longer than Windows lets a command be
    with tempfile.NamedTemporaryFile("w", suffix=".args", delete=False, encoding="utf-8") as listed:
        listed.write(f'-cp "{classpath}"\n')
    try:
        command = [launch["java"], *options, *jvm, "@" + listed.name, launch["main"], *rest]
        note(ready=time.time() - began)  # before the window, which may stay open for hours
        game = subprocess.Popen(command, cwd=launch["dir"])
        # Both behind the starting game: the scan alone took a second before it
        newer = not built and stale(launch["classpath"])
        if newer:
            print(f"harness: {os.path.relpath(newer, ROOT)} is newer than the build; --build to include it", flush=True)
        prune()
        code = game.wait()
        if classes is not None and classes.is_file():
            if not archive.is_file() and not dump(launch, jars, classes, archive) and code == 0:
                print("harness: this Java made no class archive; starting without one", flush=True)
                archive.with_suffix(".failed").touch()
            classes.unlink(missing_ok=True)
        sys.exit(code)
    finally:
        os.unlink(listed.name)


if __name__ == "__main__":
    main()
