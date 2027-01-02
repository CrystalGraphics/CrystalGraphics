"""Keeps the next Minecraft launch ready while its sources are being edited, so the launch only starts the game.

mc.py starts one after a launch, and it ends an hour after the last: `mc.py forge 1.20.1 --no-watch` launches without.
When a source or resource has changed and then stayed still for a few seconds, it runs
`mc.py <loader> <version> --build --prepare` at low priority. Its log is build/devbuild/mc/<record>.watch.log.
"""
import contextlib
import json
import os
import subprocess
import sys
import time
from pathlib import Path

import tests

IDLE = 3600  # seconds after the last launch
EVERY, STILL = 5, 5  # seconds between looks, and unchanged before preparing


def paths(record):
    stem = str(record)[:-len(".json")]
    return Path(stem + ".used"), Path(stem + ".watching"), Path(stem + ".watch.log")


def start(record, again):
    """Marks a launch and starts a watcher; one already running holds the lock, and the new one ends."""
    used, _, log = paths(record)
    used.touch()
    flags = subprocess.CREATE_NO_WINDOW | subprocess.CREATE_NEW_PROCESS_GROUP if os.name == "nt" else 0
    with open(log, "ab") as out:
        subprocess.Popen([sys.executable, "-I", "-u", str(Path(__file__).with_name("mc.py")), *again, "--watch"],
                         stdin=subprocess.DEVNULL, stdout=out, stderr=out, creationflags=flags,
                         start_new_session=os.name != "nt")


def alone(file):
    """Locks the open file for as long as this process lives; False if another watcher has it."""
    try:
        if os.name == "nt":
            import msvcrt
            msvcrt.locking(file.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.lockf(file, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        return False
    return True


def state(record):
    """When each source and resource file the run compiles or copies was last written."""
    found = {}
    for file in Path(str(record) + ".modules").glob("*.json"):
        module = json.loads(file.read_text(encoding="utf-8"))
        for folder in module["sources"] + module["resources"]:
            for path, written in tests.listing(folder).items():
                found[os.path.join(folder, path)] = written
    return found


def watch(record, again):
    used, lock, _ = paths(record)
    with open(lock, "a+b") as held:
        held.seek(0)
        if not alone(held):
            return
        seen = state(record)
        say(f"watching {len(seen)} files")
        prepared = seen  # the launch just made these, and preparing beside a game starting up slows it
        changed = 0.0
        while used.exists() and time.time() - used.stat().st_mtime < IDLE:
            time.sleep(EVERY)
            with contextlib.suppress(OSError, ValueError):
                now = state(record)
                if now != seen:
                    seen, changed = now, time.time()
                elif prepared != seen and time.time() - changed >= STILL:
                    prepared = seen
                    subprocess.run([sys.executable, "-I", "-u", str(Path(__file__).with_name("mc.py")), *again,
                                    "--build", "--prepare"], stdin=subprocess.DEVNULL)
        say("no launch for an hour: done")


def say(text):
    print(time.strftime("%H:%M:%S ") + text, flush=True)
