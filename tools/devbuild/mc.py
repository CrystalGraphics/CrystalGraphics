#!/usr/bin/env python3
"""Starts a Minecraft dev client or server with java directly, so a launch costs no Gradle.

    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 --build             # after editing Java: compiles, launches
    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1                     # the client, what is built already
    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 --check             # does it compile? builds and exits
    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 server
    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 --gradle            # Gradle builds and records again
    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 -Dcrystalgui.autotest=true --quickPlaySingleplayer World

-D, -X and agents go to the JVM, -P to Gradle (which then records again: cgExample, cgAcceptEula), everything else to
Minecraft. --build compiles with javac (mcbuild.py) and the run takes
what is newer than Gradle's build, classes and resources. Gradle runs the first time for a node and side, after a
build file changes, and with --gradle: it prepares the run and records how it would start (mc.gradle). The game reads a
copy of the build, as a Gradle run does.
"""
import json
import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import harness  # noqa: E402  the copies and the build locks
import javac  # noqa: E402
import mcbuild  # noqa: E402
import timings  # noqa: E402

ROOT = Path(javac.ROOT)
RECORDS = ROOT / "build" / "devbuild" / "mc"
LOADERS = ("forge", "neoforge", "fabric")


def project(loader, version):
    return f":runtime:mc:modern:{loader}:{version}"


def gradle(loader, version, side, record, properties):
    wrapper = str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    task = "runServer" if side == "server" else "runClient"
    if loader == "fabric":
        # Loom remaps CrystalGraphics' dev mod while Gradle configures, so the jar must be built by a build before
        if subprocess.run([wrapper, "-q", "--console=plain", f":CrystalGraphics{project(loader, version)}:jar"],
                          cwd=ROOT).returncode:
            sys.exit("mc: the build failed")
    done = subprocess.run([wrapper, "-q", "--console=plain", "--no-configuration-cache", "-PcgNoRunCopies",
                           f"-PcgRecord={record}", f"-PcgNode={project(loader, version)}",
                           "-I", str(Path(__file__).resolve().with_name("mc.gradle")),
                           f"{project(loader, version)}:{task}", ":recordModules",
                           ":CrystalGraphics:recordModules", *properties], cwd=ROOT)
    if done.returncode or not record.exists():
        sys.exit("mc: the build failed")


def build_files():
    """Every file that shapes a run: javac.py's, and the Minecraft nodes' scripts and build plugins, which lie deeper."""
    for pattern in javac.tests.BUILD_FILES + ["CrystalGraphics/tools/devbuild/mc.gradle"]:
        yield from (path for path in ROOT.glob(pattern) if path.is_file())
    for tree in ("runtime", "CrystalGraphics/runtime", "CrystalGraphics/singlejar-logic"):
        for base, dirs, files in os.walk(ROOT / tree):
            dirs[:] = [d for d in dirs if d not in ("build", "versions", "runs", "run") and not d.startswith(".")]
            yield from (Path(base, f) for f in files if f.endswith((".kts", ".kt", ".properties")))


def stale_record(record):
    """Why the record cannot be launched as it is, or None."""
    if not record.exists():
        return "this node has not been recorded"
    built = record.stat().st_mtime
    for path in build_files():
        if path.stat().st_mtime > built:
            return f"{path.relative_to(ROOT)} changed"
    # A jar gone since, as a clean leaves it. A class folder that is not there may never have been
    for entry in entries_of(json.loads(record.read_text(encoding="utf-8"))):
        if entry.endswith(".jar") and not os.path.exists(entry):
            return f"{os.path.basename(entry)} is gone"
    return None


def generated(record):
    """Whether a module's sources are Stonecutter's copies, as every version but the active one's are: javac would
    compile the copy Gradle last made, not the edit."""
    return any("stonecutter" in source
               for module in Path(str(record) + ".modules").glob("*.json")
               for source in json.loads(module.read_text(encoding="utf-8"))["sources"])


def built_here(path):
    return ROOT in path.parents and "build" in path.relative_to(ROOT).parts


CHANGED = {}  # a built entry -> {path inside it: the newer file}, from mcbuild


def copied(entry):
    """The run's own copy of a built file or folder; anything else as it is. A folder nothing built yet stays too."""
    if not os.path.exists(entry):
        return entry
    newer = CHANGED.get(mcbuild.norm(entry))
    return mcbuild.overlay(entry, newer, harness.stored) if newer else harness.copy([entry])[0]


def entries_of(launch):
    """Every file and folder the launch names its code by."""
    out = list(launch["classpath"])
    out += [e.rpartition("%%")[2] for e in launch["env"].get("MOD_CLASSES", "").split(os.pathsep) if e]
    for arg in launch["jvmArgs"]:
        if not arg.startswith("@") or not os.path.exists(arg[1:]):
            continue
        for line in Path(arg[1:]).read_text(encoding="utf-8").split("\n"):
            if line.startswith("-DlegacyClassPath.file="):
                listed = Path(line.partition("=")[2].replace("\\\\", "\\"))
                out += [e for e in listed.read_text(encoding="utf-8").split("\n") if e]
    return out


def mod_folders(value):
    """MOD_CLASSES and -Dfml.modFolders: modid%%path entries."""
    out = []
    for entry in value.split(os.pathsep):
        mod, sep, path = entry.rpartition("%%")
        out.append(mod + sep + copied(path))
    return os.pathsep.join(out)


def option(argument, listed):
    """A JVM option naming built files, naming the copies instead."""
    name, sep, value = argument.partition("=")
    if name == "-Dfml.modFolders":
        return name + sep + mod_folders(value)
    if name == "-Dcrystalgui.engines.dir" and Path(value).is_dir() and built_here(Path(value)):
        inside = str(Path(value).relative_to(ROOT))
        return name + sep + str(harness.stored(harness.files_of(value, inside)) / inside)
    if argument.startswith("@"):
        return "@" + repointed(Path(argument[1:]), listed)
    return argument


def repointed(argfile, listed):
    """ModDevGradle's argument file, with its list of libraries naming copies."""
    lines = argfile.read_text(encoding="utf-8").split("\n")
    for at, line in enumerate(lines):
        if line.startswith("-DlegacyClassPath.file="):
            libraries = Path(line.partition("=")[2].replace("\\\\", "\\"))
            entries = [copied(e) for e in libraries.read_text(encoding="utf-8").split("\n") if e]
            copy = temporary(".classpath", "\n".join(entries), listed)
            lines[at] = "-DlegacyClassPath.file=" + copy.replace("\\", "\\\\")
            return temporary(".args", "\n".join(lines), listed)
    return str(argfile)


def temporary(suffix, text, listed):
    with tempfile.NamedTemporaryFile("w", suffix=suffix, delete=False, encoding="utf-8") as file:
        file.write(text)
    listed.append(file.name)
    return file.name


def main():
    args = sys.argv[1:]
    if len(args) < 2 or args[0] not in LOADERS:
        sys.exit("usage: mc.py <forge|neoforge|fabric> <version> [client|server] [--build|--check] [--gradle] [-D...] [game arguments]")
    loader, version, args = args[0], args[1], args[2:]
    side = args.pop(0) if args and args[0] in ("client", "server") else "client"
    record = RECORDS / f"{loader}-{version}-{side}.json"
    began = time.time()
    seen = {"mode": f"{loader}-{version}-{side}"}

    properties = [a for a in args if a.startswith("-P")]
    reason = "asked" if "--gradle" in args or properties else stale_record(record)
    if not reason and ("--build" in args or "--check" in args) and generated(record):
        reason = "this version compiles from copies Gradle generates"
    if reason:
        print(f"mc: building with Gradle ({reason})", flush=True)
        RECORDS.mkdir(parents=True, exist_ok=True)
        record.unlink(missing_ok=True)
        gradle(loader, version, side, record, properties)
        seen.update(route="gradle", reason=reason, build=time.time() - began)
    launch = json.loads(record.read_text(encoding="utf-8"))
    found = mcbuild.modules(str(record) + ".modules", entries_of(launch))
    if ("--build" in args or "--check" in args) and not reason:
        try:
            count, waited = mcbuild.compile_changed(found)
            seen.update(route="javac", files=count, waited=waited, build=time.time() - began)
        except javac.Failed as failed:
            timings.record("mc", began, ok=False, route="javac", **seen)
            sys.exit(f"mc: the build failed: {failed}")
    if "--check" in args:
        timings.record("mc", began, check=True, **seen)
        return

    jvm = [a for a in args if a.startswith(("-D", "-X", "-javaagent", "-agentlib"))]
    rest = [a for a in args if a not in ("--gradle", "--build") and a not in jvm and a not in properties]
    harness.COPIES.mkdir(parents=True, exist_ok=True)
    listed = []
    try:
        with harness.reading(entries_of(launch)), javac.publishing():
            CHANGED.update(mcbuild.overrides(found, entries_of(launch), record.stat().st_mtime_ns))
            classpath = [copied(e) for e in launch["classpath"]]
            options = [option(a, listed) for a in launch["jvmArgs"]]
            env = dict(os.environ, **launch["env"])
            if "MOD_CLASSES" in env:
                env["MOD_CLASSES"] = mod_folders(env["MOD_CLASSES"])
        # An argument file: the classpath alone is longer than Windows lets a command be
        joined = os.pathsep.join(classpath).replace("\\", "/")
        cp = temporary(".args", f'-cp "{joined}"\n', listed)
        command = [launch["java"], *options, *jvm, "@" + cp, launch["main"], *launch["args"], *rest]
        os.makedirs(launch["dir"], exist_ok=True)
        timings.record("mc", began, ready=time.time() - began, **seen)
        print(f"mc: starting after {time.time() - began:.1f}s, log in {os.path.relpath(launch['dir'], ROOT)}{os.sep}logs",
              flush=True)
        game = subprocess.Popen(command, cwd=launch["dir"], env=env)
        harness.prune()
        mcbuild.prune()
        sys.exit(game.wait())
    finally:
        for name in listed:
            os.unlink(name)


if __name__ == "__main__":
    main()
