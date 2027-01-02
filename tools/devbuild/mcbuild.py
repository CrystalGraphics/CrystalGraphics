"""Compiles what changed for a Minecraft run, without Gradle. mc.py --build calls it.

javac.py's compiler brings each recorded module's folder up to date, at the compiler's Java. A run loads older class
files than that, so what is newer than Gradle's build is downgraded (jvmdg), and overlay() puts it, with newer
resources, into the run's own copy of each entry that holds the module. Gradle's output is never written.
"""
import contextlib
import functools
import glob
import hashlib
import json as jsonlib
import json
import os
import re
import shutil
import struct
import subprocess
import tempfile
import time
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import javac
import tests  # javac put its folder on the path

ROOT = javac.ROOT
MADE = os.path.join(javac.FAST, "mc2")  # downgraded classes and merged jars, kept between runs


def norm(path):
    return os.path.normcase(os.path.normpath(path))


def modules(records, loaded):
    """The recorded modules the run loads, each with the entries that are its."""
    loaded = {norm(e): e for e in loaded}
    # Loom's dev mod: one remapped jar holding other modules' classes, which have no entry of their own
    bundles = {e: set(zipfile.ZipFile(e).namelist()) for e in loaded.values()
               if e.endswith(".jar") and "remapped_mods" in e and norm(e).startswith(norm(ROOT)) and os.path.exists(e)}
    found = []
    for path in sorted(glob.glob(os.path.join(glob.escape(records), "*.json"))):
        with open(path, encoding="utf-8") as f:
            module = json.load(f)
        lowered = module["lowered"] or {}
        built = (module["jar"], module["classes"], lowered.get("jar"), lowered.get("classes"))
        entries = [loaded[norm(b)] for b in built if b and norm(b) in loaded]
        bundled = [] if entries else holding(bundles, module)
        entries = entries or bundled
        if not entries:
            continue
        name, _, kind = os.path.basename(path)[:-5].rpartition("-")
        # javac.py's key, so the harness and a game share the engine's folders
        key = os.path.relpath(module["dir"], ROOT).replace(os.sep, "-") + ("" if kind == "main" else "-" + kind)
        module.update(key=key, entries=entries, bundled=bool(bundled))
        # The mixin processor writes beside Gradle's output, and a dev run needs nothing it makes
        module["apt"] = [e for e in module["apt"] if "mixin" not in os.path.basename(e)]
        module["args"] = [a for a in module["args"] if not a.startswith("-A")]
        found.append(module)
    return found


def holding(bundles, module):
    """The bundles with this module's classes in them."""
    for path in tests.listing(module["classes"]):
        if path.endswith(".class") and not path.endswith("-info.class"):
            name = path.replace(os.sep, "/")
            return [jar for jar, names in bundles.items() if name in names]
    return []


def lwjgl_first(found):
    """The modules compile against LWJGLs of their own, and one javac takes the first it finds: the newest."""
    jars = {e for m in found for e in m["classpath"] if os.path.basename(e).startswith("lwjgl") and os.path.exists(e)}
    version = lambda e: [int(n) for n in os.path.basename(os.path.dirname(os.path.dirname(e))).split(".") if n.isdigit()]
    return sorted(jars, key=version, reverse=True)


def compile_changed(found):
    """Brings every loaded module's folder up to its sources; returns (files compiled, seconds waited)."""
    newest = max(found, key=lambda m: m["release"])
    java = os.path.join(os.path.dirname(newest["javac"]), "java.exe" if os.name == "nt" else "java")
    began = time.time()
    with javac.ceiling():
        with javac.locked():
            waited = time.time() - began
            count = javac.compile_changed(java, found, lwjgl_first(found))
        # Its own lock: a harness build must not wait for what only a game loads
        with javac.held("lower", "another downgrade"), ThreadPoolExecutor() as pool:
            list(pool.map(lambda module: lower(module, java, found), found))
    print("mc: " + javac.took(count, began, waited), flush=True)
    return count, waited


@functools.lru_cache(maxsize=None)
def names_in(jar, written):
    """The jar's entry names, read once for each time it was written."""
    return frozenset(zipfile.ZipFile(jar).namelist())


def built_at(module):
    """When Gradle last wrote what the run loads of the module, by class path inside it; 0 for a class that build lacks.

    A downgraded copy answers with its jar's time: its class folder keeps the old time of a file that did not change."""
    # A bundle is what the run loads, so its time is the one that counts
    lowered = None if module["bundled"] else module["lowered"]
    folders = [] if lowered else [e for e in module["entries"] if os.path.isdir(e)]
    jars = [(os.stat(e).st_mtime_ns, names_in(e, os.stat(e).st_mtime_ns))
            for e in ([lowered["jar"]] if lowered else module["entries"]) if e.endswith(".jar") and os.path.exists(e)]

    def at(path):
        for folder in folders:
            file = os.path.join(folder, path)
            if os.path.exists(file):
                return os.stat(file).st_mtime_ns
        for written, names in jars:
            if path.replace(os.sep, "/") in names:
                return written
        return 0

    return at


def newer_classes(module):
    """The classes in the module's folder that the run's own entries are behind on. javac rewrites classes it leaves as
    they were, so one byte for byte what Gradle built them from is not newer."""
    at, mine = built_at(module), javac.view(module)

    gradle = tests.listing(module["classes"])
    # Pairs already found alike, by when each side was written, so a launch reads only what changed since the last
    record = os.path.join(MADE, module["key"] + ".same.json")
    known, found = {}, False
    with contextlib.suppress(OSError, ValueError), open(record, encoding="utf-8") as f:
        known = jsonlib.load(f)

    def unchanged(path, written, size):
        nonlocal found
        built = gradle.get(path)
        if not built or built[0] > at(path) or built[1] != size:
            return False
        if known.get(path) == [written, built[0]]:
            return True
        with open(os.path.join(module["classes"], path), "rb") as a, open(os.path.join(mine, path), "rb") as b:
            same = a.read() == b.read()
        if same:
            known[path], found = [written, built[0]], True
        return same

    newer = {path: written for path, (written, size) in tests.listing(mine).items()
             if path.endswith(".class") and written > at(path) and not unchanged(path, written, size)}
    if found:
        os.makedirs(MADE, exist_ok=True)
        part = "%s.%d.part" % (record, os.getpid())
        with open(part, "w", encoding="utf-8") as f:
            jsonlib.dump(known, f)
        with contextlib.suppress(OSError):
            os.replace(part, record)
    return newer


def downgrader(found):
    """jvmdg's command line, the api it reads and that api at Java 8, as the recorded build used them."""
    lowered = next(m["lowered"] for m in found if m["lowered"])
    api = lowered["api"][0]
    at_8 = glob.glob(os.path.join(glob.escape(os.path.dirname(api)), "*-downgraded52.jar"))
    return lowered["tool"], api, at_8[0] if at_8 else api


def prefix(module):
    """Where the stubs of what is downgraded here go: a package of their own, since the module's jar already holds those
    its last build needed."""
    lowered = module["lowered"]
    return (lowered["shade"] if lowered else "cgfast/" + module["key"].replace("-", "_").replace(".", "_")) + "/fast"


def parse(data):
    """A class file's UTF8 constants as (offset, length), and the offset its constant pool ends at."""
    texts, count, at, index = {}, struct.unpack_from(">H", data, 8)[0], 10, 1
    while index < count:
        tag = data[at]
        if tag == 1:
            length = struct.unpack_from(">H", data, at + 1)[0]
            texts[index] = (at + 3, length)
            at += 3 + length
        else:
            at += {7: 3, 8: 3, 16: 3, 19: 3, 20: 3, 15: 4, 5: 9, 6: 9}.get(tag, 5)
            index += tag in (5, 6)
        index += 1
    return texts, at


def members(data, fast, base):
    """The fields and methods a class declares, as (name, descriptor), with stub names as Gradle's build spells them."""
    texts, at = parse(data)
    text = lambda i: data[texts[i][0]:sum(texts[i])].replace(fast, base)
    at += 8 + 2 * struct.unpack_from(">H", data, at + 6)[0]
    declared = set()
    for _ in range(2):  # fields, then methods
        count, at = struct.unpack_from(">H", data, at)[0], at + 2
        for _ in range(count):
            name, descriptor, attributes = struct.unpack_from(">HHH", data, at + 2)
            declared.add((text(name), text(descriptor)))
            at += 8
            for _ in range(attributes):
                at += 6 + struct.unpack_from(">I", data, at + 2)[0]
    return declared


def renamed(data, names):
    """The class with each of `names` replaced inside its constants."""
    texts, _ = parse(data)
    out, done = [], 0
    for start, length in texts.values():
        text = data[start:start + length]
        for old, new in names.items():
            text = re.sub(re.escape(old) + rb"(?![\w$])", lambda _: new, text)
        if text != data[start:start + length]:
            out += [data[done:start - 2], struct.pack(">H", len(text)), text]
            done = start + length
    return b"".join(out) + data[done:] if out else data


def adopt_stubs(files, jar, shade):
    """Points what was downgraded at the stubs the module's jar already has, dropping the copies of those from `files`.

    A stub that stands for a type, as J_L_Record does for Record, has to be one class for old and new classes alike, or
    the verifier refuses them. A copy that lacks a member the new classes need keeps its own package."""
    fast, base = shade + "/fast/", shade + "/"
    names = {}
    with zipfile.ZipFile(jar) as built:
        have = set(built.namelist())
        for path, file in files.items():
            name = path.replace(os.sep, "/")
            if not name.startswith(fast) or not name.endswith(".class"):
                continue
            kept = base + name[len(fast):]
            if kept in have:
                with open(file, "rb") as f:
                    if members(f.read(), fast.encode(), base.encode()) <= members(built.read(kept), b"", b""):
                        names[name[:-6].encode()] = kept[:-6].encode()
    for path in list(files):
        if path.replace(os.sep, "/")[:-6].encode() in names:
            del files[path]
        elif names and path.endswith(".class"):
            with open(files[path], "rb") as f:
                data = f.read()
            with open(files[path], "wb") as f:
                f.write(renamed(data, names))


def lower(module, java, found):
    """Downgrades the newer classes to the Java the run's copy of the module is in, into MADE/<module>."""
    lowered = module["lowered"]
    target = lowered["java"] if lowered else module["release"]
    out = os.path.join(MADE, module["key"])
    had = tests.listing(out)
    stale = [p for p, written in newer_classes(module).items() if p not in had or had[p][0] < written]
    if not stale:
        return
    work = tempfile.mkdtemp(prefix="low-", dir=javac.FAST)
    try:
        given, made = os.path.join(work, "changed"), os.path.join(work, "lowered")
        os.makedirs(made)
        with javac.publishing():  # a build beside this one writes under it
            for path in stale:
                os.makedirs(os.path.dirname(os.path.join(given, path)), exist_ok=True)
                shutil.copy2(os.path.join(javac.view(module), path), os.path.join(given, path))
        classpath, api, api8 = downgrader(found)
        # Only what this checkout builds and the game: the JDK's command line cannot hold every library
        seen = [javac.view(m) for m in found] + [e for e in module["classpath"]
                                                 if os.path.exists(e) and (norm(e).startswith(norm(ROOT)) or "neoform" in e)]
        done = subprocess.run([java, "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-cp", os.pathsep.join(classpath),
                               "xyz.wagyourtail.jvmdg.cli.Main", "-q",
                               "-a", api, "-c", str(target + 44),
                               "downgrade", "-t", given, "-", "-cp", os.pathsep.join(seen),
                               "shade", "-p", prefix(module), "-d", api8, "-t", "-", made], capture_output=True, text=True)
        if done.returncode:
            raise javac.Failed("the downgrade failed:\n" + done.stdout + done.stderr)
        written = newer_classes(module)
        results = set(tests.listing(made))
        files = {}
        for path in results:
            # A stub only some Javas need comes out under META-INF/versions, which nothing here reads: Gradle's jar has
            # it at its plain path
            plain = re.sub(r"^META-INF.versions.\d+.", "", path)
            if plain == path or plain not in results:
                files[plain] = os.path.join(made, path)
        if lowered:
            adopt_stubs(files, lowered["jar"], lowered["shade"])
        with javac.publishing():
            for plain, source in files.items():
                target_file = os.path.join(out, plain)
                os.makedirs(os.path.dirname(target_file), exist_ok=True)
                shutil.copy2(source, target_file)
                if plain in written:  # dated as its source, so an unchanged class is not downgraded again
                    os.utime(target_file, ns=(written[plain], written[plain]))
    finally:
        shutil.rmtree(work, ignore_errors=True)


def overrides(found, entries, since):
    """For each of the run's entries that is behind: {path inside it: the newer file}. Classes are the module's that are
    newer than its build; a resource newer than `since` goes into every entry that has it, which includes the folders
    resources are staged into, and a new one into its module's."""
    changed, resources = {}, {}
    for module in found:
        low = os.path.join(MADE, module["key"])
        files = {p: os.path.join(low, p) for p in newer_classes(module) if os.path.exists(os.path.join(low, p))}
        if files:  # and the stubs they were downgraded onto, which no source names
            stubs = os.path.normpath(prefix(module)) + os.sep
            files.update((p, os.path.join(low, p)) for p in tests.listing(low) if p.startswith(stubs))
        for folder in module["resources"]:
            for path, (written, _) in tests.listing(folder).items():
                # The build merges the service files of all modules, which one module's must not replace
                if written > since and not path.startswith("META-INF"):
                    resources[path] = (os.path.join(folder, path), module["entries"])
        if files:
            for entry in module["entries"]:
                changed.setdefault(norm(entry), {}).update(files)
    if resources:
        having = {path: [] for path in resources}
        for entry in dict.fromkeys(entries):
            if os.path.isdir(entry):
                inside = [p for p in resources if os.path.exists(os.path.join(entry, p))]
            elif entry.endswith(".jar") and os.path.exists(entry) and norm(entry).startswith(norm(ROOT)):
                names = set(zipfile.ZipFile(entry).namelist())
                inside = [p for p in resources if p.replace(os.sep, "/") in names]
            else:
                continue
            for path in inside:
                having[path].append(entry)
        for path, (source, own) in resources.items():
            for entry in having[path] or own:
                changed.setdefault(norm(entry), {})[path] = source
    return changed


def prune(keep=3):
    """Removes all but the newest merged jars of each name: each is a whole copy. A game reads them where they are, and
    Windows refuses to remove one it holds."""
    named = {}
    for jar in glob.glob(os.path.join(glob.escape(MADE), "jars", "*", "*.jar")):
        with contextlib.suppress(OSError):
            named.setdefault(os.path.basename(jar), []).append((os.stat(os.path.dirname(jar)).st_mtime, jar))
    for jars in named.values():
        for _, jar in sorted(jars, reverse=True)[keep:]:
            with contextlib.suppress(OSError):
                os.remove(jar)
                os.rmdir(os.path.dirname(jar))


def overlay(entry, files, stored):
    """A copy of the built entry with `files` over it. stored makes a folder of (source, path inside it) files."""
    inside = os.path.relpath(entry, ROOT)
    if os.path.isdir(entry):
        merged = {path: os.path.join(entry, path) for path in tests.listing(entry)}
        merged.update(files)
        return str(Path(stored([(source, os.path.join(inside, path)) for path, source in merged.items()])) / inside)
    stamp = [f"{p}|{os.stat(s).st_mtime_ns}" for p, s in sorted(files.items())]
    stamp.append(f"{entry}|{os.stat(entry).st_mtime_ns}")
    # The file's own name: the loader names a module after it
    out = os.path.join(MADE, "jars", hashlib.sha1("\n".join(stamp).encode()).hexdigest()[:16], os.path.basename(entry))
    if os.path.exists(out):
        with contextlib.suppress(OSError):
            os.utime(os.path.dirname(out))  # in use: not pruned
    else:
        os.makedirs(os.path.dirname(out), exist_ok=True)
        replaced = {p.replace(os.sep, "/"): s for p, s in files.items()}
        part = "%s.%d.part" % (out, os.getpid())
        with zipfile.ZipFile(entry) as old, zipfile.ZipFile(part, "w") as new:
            for item in old.infolist():
                if item.filename not in replaced:
                    new.writestr(item, old.read(item.filename), compress_type=zipfile.ZIP_STORED)
            for path, source in replaced.items():
                new.write(source, path)
        os.replace(part, out)
    return out
