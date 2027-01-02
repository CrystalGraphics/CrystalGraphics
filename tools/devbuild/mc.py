#!/usr/bin/env python3
"""Starts a Minecraft dev client or server with java directly, so a launch costs no Gradle.

    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 --build             # after editing Java: compiles, launches
    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1                     # the client, what is built already
    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 --check             # does it compile? builds and exits
    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 server
    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 --gradle            # Gradle builds and records again
    python -I CrystalGraphics/tools/devbuild/mc.py forge 1.20.1 -Dcrystalgui.autotest=true --quickPlaySingleplayer World

-D, -X and agents go to the JVM, everything else to Minecraft. -P options work as they do for runClient and runServer:
those that only change the launch (cgJoin, cgUser, cgClientDir, cgLiveServer...) are applied here, and any other set of
them (cgExample, cgDevMods) is recorded on its own, so Gradle runs for it once. --build compiles with javac (mcbuild.py) and the run takes
what is newer than Gradle's build, classes and resources. Gradle runs the first time for a node and side, after a
build file changes, and with --gradle: it prepares the run and records how it would start (mc.gradle). The game reads a
copy of the build, as a Gradle run does.
"""
import hashlib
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
import mcwatch  # noqa: E402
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
    for tree in ("runtime", "CrystalGraphics/runtime", "CrystalGraphics/singlejar-logic", "docs/examples"):
        for base, dirs, files in os.walk(ROOT / tree):
            # Sources and game assets hold no build script, and are most of the folders
            dirs[:] = [d for d in dirs if d not in ("build", "versions", "runs", "run", "java", "assets")
                       and not d.startswith(".")]
            yield from (Path(base, f) for f in files if f.endswith((".kts", ".kt", ".properties")))


def run_folder(path):
    """Whether a game may run in `path`. It writes caches, logs and worlds where it runs, so inside the checkout that
    has to be under a run folder, never a module's own."""
    path = Path(path).resolve()
    return ROOT not in path.parents and path != ROOT or any(p in ("runs", "run", "build") for p in path.relative_to(ROOT).parts)


def stale_record(record):
    """Why the record cannot be launched as it is, or None."""
    if not record.exists():
        return "this node has not been recorded"
    built = record.stat().st_mtime
    for path in build_files():
        if path.stat().st_mtime > built:
            return f"{path.relative_to(ROOT)} changed"
    if not run_folder(json.loads(record.read_text(encoding="utf-8"))["dir"]):
        return "its run folder is a module's own"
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


# Options whose build scripts only change how the game is started, so they are applied here and record nothing
LAUNCH_ONLY = ("cgJoin", "cgUser", "cgClientDir", "cgGameDir", "cgJvmArgs", "cgGraphics", "cgVulkanValidation",
               "cgLiveServer", "cgAcceptEula", "cgSmokePort")


def split(args):
    """The -P options: {name: value} applied at launch, and those Gradle has to build with."""
    launch, build = {}, []
    for arg in (a for a in args if a.startswith("-P")):
        name, _, value = arg[2:].partition("=")
        if name in LAUNCH_ONLY:
            launch[name] = value
        else:
            build.append(arg)
    # A smoke run reads the EULA and the port as Gradle prepares it
    if any(a.startswith("-PcgServerSmoke") for a in build):
        build += [f"-P{n}={launch[n]}" for n in ("cgAcceptEula", "cgSmokePort") if n in launch]
    return launch, build


def record_of(loader, version, side, build):
    """Each set of options Gradle builds with has a record of its own, so each is Gradle's once."""
    tag = "-" + hashlib.sha1("\n".join(sorted(build)).encode()).hexdigest()[:8] if build else ""
    return RECORDS / f"{loader}-{version}-{side}{tag}.json"


def applied(given, loader, version, side, run_dir):
    """What the options add to a run, as the loader's build script adds it: JVM options, game arguments, run folder."""
    node = ROOT / "runtime" / "mc" / "modern" / loader / "versions" / version
    jvm, game, folder = given.get("cgJvmArgs", "").split(), [], run_dir
    if side == "client":
        if "cgGameDir" in given:
            folder = str(node / "runs" / given["cgGameDir"])
        if "cgClientDir" in given:
            folder = str(node / given["cgClientDir"])
        if "cgJoin" in given:
            server = given["cgJoin"]
            host, _, port = server.partition(":")
            # 1.20 replaced --server/--port with --quickPlayMultiplayer
            new = tuple(int(n) for n in version.split(".")) >= (1, 20)
            jvm.append("-Dcrystalgraphics.join=" + server)
            game += ["--quickPlayMultiplayer", server] if new else ["--server", host, "--port", port or "25565"]
        if "cgUser" in given:
            game += ["--username", given["cgUser"]]
    if "cgGraphics" in given:
        game += ["--graphicsBackend", given["cgGraphics"]]
    if "cgVulkanValidation" in given:
        game.append("--vulkanValidation")
    if side == "server" and "cgLiveServer" in given:
        prepare_server(Path(folder), given.get("cgSmokePort") or "25599", "cgAcceptEula" in given)
        game.append("nogui")
    return jvm, game, folder


def prepare_server(folder, port, accept):
    """cg-modern-loader's prepareServerDir for a live server: its port, offline mode, and the EULA only if asked."""
    folder.mkdir(parents=True, exist_ok=True)
    wanted = {"server-port": port, "online-mode": "false"}
    properties = folder / "server.properties"
    lines = properties.read_text(encoding="utf-8").splitlines() if properties.is_file() else []
    lines = [l for l in lines if l.partition("=")[0] not in wanted] + [f"{k}={v}" for k, v in wanted.items()]
    properties.write_text("\n".join(lines) + "\n", encoding="utf-8")
    eula = folder / "eula.txt"
    if not (eula.is_file() and "eula=true" in eula.read_text(encoding="utf-8").replace(" ", "")):
        if not accept:
            sys.exit(f"mc: the server needs Mojang's EULA: -PcgAcceptEula writes it to {eula}")
        eula.write_text("eula=true\n", encoding="utf-8")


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


def prepared(launch, found, record, listed):
    """The run's own copies of everything built: (classpath, JVM options, environment)."""
    with harness.reading(entries_of(launch)), javac.publishing():
        CHANGED.update(mcbuild.overrides(found, entries_of(launch), record.stat().st_mtime_ns))
        classpath = [copied(e) for e in launch["classpath"]]
        options = [option(a, listed) for a in launch["jvmArgs"]]
        env = dict(os.environ, **launch["env"])
        if "MOD_CLASSES" in env:
            env["MOD_CLASSES"] = mod_folders(env["MOD_CLASSES"])
    return classpath, options, env


def main():
    args = sys.argv[1:]
    if len(args) < 2 or args[0] not in LOADERS:
        sys.exit("usage: mc.py <forge|neoforge|fabric> <version> [client|server] [--build|--check] [--gradle] [-D...] [game arguments]")
    loader, version, args = args[0], args[1], args[2:]
    prepare, watch = "--prepare" in args, "--watch" in args
    wanted = "--no-watch" not in args
    args = [a for a in args if a not in ("--prepare", "--watch", "--no-watch")]
    side = args.pop(0) if args and args[0] in ("client", "server") else "client"
    given, properties = split(args)
    record = record_of(loader, version, side, properties)
    began = time.time()
    seen = {"mode": f"{loader}-{version}-{side}"}
    again = [loader, version, side, *(a for a in args if a.startswith("-P"))]
    if watch:
        return mcwatch.watch(record, again)
    if prepare and (reason := stale_record(record)):
        sys.exit(f"mc: nothing to prepare, Gradle has to run first ({reason})")

    reason = "asked" if "--gradle" in args else stale_record(record)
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
    if prepare:
        # Everything a launch copies or merges, made now so the launch finds it
        listed = []
        harness.COPIES.mkdir(parents=True, exist_ok=True)
        try:
            with javac.ceiling():
                prepared(launch, found, record, listed)
        finally:
            for name in listed:
                os.unlink(name)
        mcbuild.prune()
        print(f"mc: prepared in {time.time() - began:.1f}s", flush=True)
        return

    jvm = [a for a in args if a.startswith(("-D", "-X", "-javaagent", "-agentlib"))]
    rest = [a for a in args if a not in ("--gradle", "--build") and a not in jvm and not a.startswith("-P")]
    more, game, run_dir = applied(given, loader, version, side, launch["dir"])
    jvm, rest = more + jvm, game + rest
    if not run_folder(run_dir):
        sys.exit(f"mc: will not run a game in {run_dir}: a run folder sits under runs/")
    # A gauntlet's last report must not pass for this run's
    for arg in launch["jvmArgs"]:
        if arg.startswith("-Dcrystalgraphics.gauntlet.out="):
            Path(arg.partition("=")[2], "report.txt").unlink(missing_ok=True)
    harness.COPIES.mkdir(parents=True, exist_ok=True)
    listed = []
    try:
        classpath, options, env = prepared(launch, found, record, listed)
        # An argument file: the classpath alone is longer than Windows lets a command be
        joined = os.pathsep.join(classpath).replace("\\", "/")
        cp = temporary(".args", f'-cp "{joined}"\n', listed)
        command = [launch["java"], *options, *jvm, "@" + cp, launch["main"], *launch["args"], *rest]
        os.makedirs(run_dir, exist_ok=True)
        timings.record("mc", began, ready=time.time() - began, **seen)
        print(f"mc: starting after {time.time() - began:.1f}s, log in {os.path.relpath(run_dir, ROOT)}{os.sep}logs",
              flush=True)
        game = subprocess.Popen(command, cwd=run_dir, env=env)
        if wanted:
            mcwatch.start(record, again)
        harness.prune()
        mcbuild.prune()
        sys.exit(game.wait())
    finally:
        for name in listed:
            os.unlink(name)


if __name__ == "__main__":
    main()
