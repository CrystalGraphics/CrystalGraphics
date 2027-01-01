"""Every harness and test run's timings, one JSON line each in .gradle/devbuild-timings.jsonl, and their statistics.

    python -I CrystalGraphics/tools/devbuild/timings.py                 everything recorded
    python -I CrystalGraphics/tools/devbuild/timings.py --hours 3       the last three hours
    python -I CrystalGraphics/tools/devbuild/timings.py --compare       beside what Gradle cost before devbuild
"""
import datetime
import glob
import json
import os
import re
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)


# When the sessions moved to devbuild: 2027-01-01 19:00 local
SWITCHED = time.mktime((2027, 1, 1, 19, 0, 0, 0, 0, -1))


def path():
    import tests
    return os.path.join(tests.ROOT, ".gradle", "devbuild-timings.jsonl")  # a `gradlew clean` leaves it


def record(tool, began, **fields):
    """Adds a run. Never fails the run it records."""
    try:
        entry = {"at": round(began, 1), "tool": tool, "total": round(time.time() - began, 2),
                 "session": os.environ.get("CLAUDE_CODE_SESSION_ID", "")[:8]}
        entry.update({k: round(v, 2) if isinstance(v, float) else v for k, v in fields.items() if v is not None})
        os.makedirs(os.path.dirname(path()), exist_ok=True)
        with open(path(), "a", encoding="utf-8") as f:
            f.write(json.dumps(entry) + "\n")
    except Exception as e:  # noqa: BLE001
        print("timings: not recorded (%s)" % e, file=sys.stderr)


def spread(values):
    """count, median, 90th percentile and worst of seconds."""
    if not values:
        return "     none"
    ordered = sorted(values)

    def at(share):
        return ordered[min(len(ordered) - 1, int(share * len(ordered)))]

    return "%4d runs  median %6.1fs  p90 %6.1fs  worst %6.1fs  sum %5.1f min" % (
        len(ordered), at(0.5), at(0.9), ordered[-1], sum(ordered) / 60)


def gradle_commands(since=0.0, until=1e18):
    """Each Gradle command the Claude sessions on this machine ran in this project: (when, kind, seconds it was waited
    for). Read from their transcripts, so what Gradle cost them, queuing included. Commands run in the background, whose
    end a transcript does not time, are left out."""
    home = os.path.join(os.path.expanduser("~"), ".claude", "projects")
    found = []
    for path_ in glob.glob(os.path.join(home, "*CrystalGUI*", "**", "*.jsonl"), recursive=True):
        if os.path.getmtime(path_) < since:
            continue
        asked = {}
        with open(path_, encoding="utf-8", errors="replace") as f:
            for line in f:
                if '"tool_use' not in line:
                    continue
                try:
                    entry = json.loads(line)
                    at = datetime.datetime.fromisoformat(entry["timestamp"].replace("Z", "+00:00")).timestamp()
                    content = entry["message"]["content"]
                except (ValueError, KeyError, TypeError):
                    continue
                for part in content if isinstance(content, list) else []:
                    if part.get("type") == "tool_use":
                        command = str(part.get("input", {}).get("command", ""))
                        if re.search(r"(^|[;&|]\s*|/)gradlew(\.bat)?\s", command, re.M) \
                                and not part["input"].get("run_in_background"):
                            asked[part["id"]] = (at, command)
                    elif part.get("type") == "tool_result" and part.get("tool_use_id") in asked:
                        began, command = asked.pop(part["tool_use_id"])
                        if not since <= began < until or "moved to the background" in str(part.get("content"))[:300] \
                                or "backgrounded by user" in str(part.get("content"))[:300]:
                            continue
                        kind = ("harness run" if "runHarness" in command
                                else "game run" if re.search(r"run(Client|Server)|Smoke", command)
                                else "tests" if re.search(r"[:\s](test|trackedTest|headlessTest)\b|--tests", command)
                                else "compile" if re.search(r"compile\w*Java|:classes\b|\bclasses\b|checkAllTargets",
                                                            command)
                                else "other")
                        took = at - began
                        if kind == "harness run":
                            # Without its own running time, which devbuild's "to the window" leaves out; a window
                            # somebody closes by hand says nothing
                            seconds = re.search(r"--seconds[= ](\d+)", command)
                            if not seconds:
                                continue
                            took -= int(seconds[1])
                        found.append((began, kind, max(0.0, took)))
    return found


def compare(switched, runs):
    """What the sessions waited for Gradle before {@code switched}, beside what they waited for since."""
    # Kept from the first time: transcripts are deleted in time
    kept = os.path.join(os.path.dirname(path()), "devbuild-gradle-baseline.json")
    if os.path.exists(kept):
        with open(kept, encoding="utf-8") as f:
            before = json.load(f)
    else:
        before = gradle_commands(switched - 14 * 86400, switched)
        with open(kept, "w", encoding="utf-8") as f:
            json.dump(before, f)
    after = gradle_commands(switched)
    print("\nBEFORE (Gradle, the fortnight up to %s)" % time.strftime("%d %b %H:%M", time.localtime(switched)))
    for kind in ("compile", "tests", "harness run"):
        print("  %-12s %s" % (kind, spread([s for _, k, s in before if k == kind])))
    print("SINCE, devbuild")
    print("  %-12s %s" % ("compile", spread([r["build"] for r in runs if "build" in r])))
    print("  %-12s %s" % ("tests", spread([r["total"] for r in runs if r["tool"] == "tests"])))
    print("  %-12s %s" % ("harness run", spread([r["ready"] for r in runs if "ready" in r])) + "  (to the window)")
    print("SINCE, still through Gradle")
    for kind in ("compile", "tests", "harness run"):
        print("  %-12s %s" % (kind, spread([s for _, k, s in after if k == kind])))


def main():
    since = 0.0
    if "--hours" in sys.argv:
        since = time.time() - 3600 * float(sys.argv[sys.argv.index("--hours") + 1])
    runs = []
    try:
        with open(path(), encoding="utf-8") as f:
            for line in f:
                with_line = line.strip()
                if with_line:
                    try:
                        runs.append(json.loads(with_line))
                    except ValueError:
                        pass
    except OSError:
        pass
    runs = [r for r in runs if r["at"] >= since]
    if not runs:
        sys.exit("timings: nothing recorded")
    print("from %s to %s, %d sessions" % (time.strftime("%H:%M", time.localtime(runs[0]["at"])),
                                          time.strftime("%H:%M", time.localtime(runs[-1]["at"])),
                                          len({r["session"] for r in runs})))
    builds = [r for r in runs if "build" in r]
    for route in ("javac", "gradle"):
        of = [r for r in builds if r.get("route") == route]
        print("build by %-7s %s" % (route, spread([r["build"] for r in of])))
    print("  of javac: nothing  %s" % spread([r["build"] for r in builds if r.get("files") == 0]))
    print("  of javac: 1-10     %s" % spread([r["build"] for r in builds if 0 < r.get("files", -1) <= 10]))
    print("  of javac: over 10  %s" % spread([r["build"] for r in builds if r.get("files", -1) > 10]))
    print("waiting on others  %s" % spread([r["waited"] for r in runs if r.get("waited", 0) >= 1]))
    print("start to game      %s" % spread([r["ready"] for r in runs if "ready" in r]))
    print("test runs          %s" % spread([r["total"] for r in runs if r["tool"] == "tests"]))
    print("failed builds: %d, failed test runs: %d" % (
        sum(1 for r in builds if not r.get("ok", True)),
        sum(1 for r in runs if r["tool"] == "tests" and not r.get("ok", True))))
    reasons = {}
    for r in builds:
        if r.get("reason"):
            reasons[r["reason"]] = reasons.get(r["reason"], 0) + 1
    for reason, count in sorted(reasons.items(), key=lambda i: -i[1]):
        print("  Gradle because %s: %d" % (reason, count))
    if "--compare" in sys.argv:
        compare(SWITCHED, runs)


if __name__ == "__main__":
    main()
