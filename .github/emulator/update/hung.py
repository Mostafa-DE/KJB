#!/usr/bin/env python3
"""hung.py <folder> <app>: why Android's System UI hangs, by what the phone said and kept: log.txt, events.txt, anr/ (Android's traces),
list.txt (their sizes), errors.txt (what can't be read), lastanr.txt, dropbox.txt, media.txt, pidof.txt (the app's process now) and
installs.txt (the phone's clock and the version, before each install). What is missing is said, never a reason to stop.
<folder>/when.txt: whether it hung before or after the app's last start. <folder>/whose.txt: old, new, none (installed, no process) or before
(no install yet), then why. What can't be read counts against the new version. Beside <folder>, anrs.txt: the events counted so far."""
import datetime
import itertools
import pathlib
import re
import sys

folder, app = pathlib.Path(sys.argv[1]), sys.argv[2]
SYSTEM_UI = "com.android.systemui"
# A trace up to this many bytes is printed whole.
SMALL = 20_000


def lines(name):
    file = folder / name
    return file.read_text(errors="replace").splitlines() if file.exists() else []


def at(line):
    found = re.match(r"(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)", line)
    if not found:
        return None
    month, *rest = map(int, found.groups())
    # The log has no year: the phone starts in 2026 and is then set to January 2027 (kjb.sh).
    return datetime.datetime(2026 if month > 6 else 2027, month, *rest)


def last(found):
    return found[-1] if found else None


def told(title, found, most):
    print(f"LOOK: {title}{'' if found else ': none'}")
    for line in found[:most]:
        print(f"LOOK:    {line[:220]}")


def block(text, start, ends):
    """From the last line that start matches to the first after it that ends matches."""
    first = last([n for n, line in enumerate(text) if re.search(start, line)])
    if first is None:
        return []
    end = next((n for n in range(first + 1, len(text)) if re.search(ends, text[n])), len(text))
    return text[first:end]


log, events, dropbox = lines("log.txt"), lines("events.txt"), lines("dropbox.txt")
anr = last([line for line in events if "am_anr" in line and f",{SYSTEM_UI}," in line])
started = last([line for line in events if "am_proc_start" in line and f",{app}," in line])
in_log = block(log, rf"ANR in {re.escape(SYSTEM_UI)}\b", r"^(?!.*E/ActivityManager)")
hung = at(anr) if anr else at(in_log[0]) if in_log else None

told("Android's event of the hang", [anr] if anr else [], 1)
told("Android's own lines on it, in the log since KJB's last start", in_log, 30)
if not in_log:
    told("the same from what Android keeps of it (dropbox)", [line for line in block(dropbox, rf"^Process: {re.escape(SYSTEM_UI)}", r"^-----|^=====") if line.strip()], 30)

entries = [n for n, line in enumerate(dropbox) if line.startswith("=====")] + [len(dropbox)]
for start, end in reversed(list(zip(entries, entries[1:]))):
    entry = [line for line in dropbox[start:end] if line.strip()]
    if f"Process: {SYSTEM_UI}" in entry:
        cpu = next((n for n, line in enumerate(entry) if re.match(r"Load:|CPU usage from", line)), len(entry))
        stamp = next((line for line in entry if line.startswith("Timestamp:")), "no Timestamp")
        told(f"who took the processor, by the last such report Android keeps ({stamp})", list(itertools.takewhile(lambda line: not line.startswith("----- pid"), entry[cpu:])), 25)
        break
else:
    told("who took the processor, by what Android keeps", [], 0)

HEAD = r"^----- (?:dumping )?pid:? (\d+) at"
numbered = re.search(r"\[\d+,(\d+),", anr or "")
pid = numbered.group(1) if numbered else None


def parts(text):
    """System UI's parts of a trace, by its number or its name: Android's fallback writes a second one after a first that failed."""
    heads = [n for n, line in enumerate(text) if re.search(HEAD, line)]
    found = [text[n:next((m for m in range(n + 1, len(text)) if re.search(r"^----- (end|pid|dumping)", text[m])), len(text))] for n in heads]
    named = rf"^Cmd ?line: {re.escape(SYSTEM_UI)}(?![\w:.])"
    return [part for part in found if re.search(HEAD, part[0]).group(1) == pid or any(re.search(named, line) for line in part[:5])]


def main_thread(part):
    """The main thread and how it was found. The fallback has no "main": there it bears the process's number, and its name's last 15 letters."""
    heads = [n for n, line in enumerate(part) if line.startswith('"')]
    threads = [part[n:next((m for m in range(n, len(part)) if not part[m].strip()), len(part))] for n in heads]
    number = re.search(HEAD, part[0]).group(1)
    for how, sign in ('by the name "main"', r'^"main" '), ("by the process's number", rf"\bsysTid={number}\b"), ("by the process's name", rf'^"{re.escape(SYSTEM_UI[-15:])}"'):
        for thread in threads:
            if re.search(sign, "\n".join(thread)):
                return thread, how
    return [], ""


def written(name):
    """How long after the hang a trace was begun, by its name: the phone's date is set back between the stages, so the newest can be an old one."""
    found = re.match(r"anr_(\d{4})-(\d\d)-(\d\d)-(\d\d)-(\d\d)-(\d\d)", name)
    return (datetime.datetime(*map(int, found.groups())) - hung).total_seconds() if found and hung else None


told("Android's traces (the reader's number, then the folder)", lines("list.txt"), 70)
told("what the phone would not give", lines("errors.txt"), 20)
told("Android's words on writing the trace", [line for line in log if re.search(
    r"Dumping to |Dumping Java threads failed|Native stack dump failed|ANR (dump |temporary )?file|(Aborting|Aborted) stack trace|Done dumping|libdebuggerd|tombstoned" + (rf"|Collecting stacks for pid {pid}\b" if pid else ""), line)][-15:], 15)

traces = sorted(file.name for file in (folder / "anr").glob("*") if file.stat().st_size)
# Begun within 25 s of Android's event, or before its lines in the log, which come after the trace.
low, high = (-1, 25) if anr else (-25, 1)
own = [name for name in traces if written(name) is not None and low <= written(name) <= high]
name = next((name for name in reversed(own) if parts(lines(f"anr/{name}"))), last(own) or last(traces))
trace = lines(f"anr/{name}") if name else []
if name:
    size = (folder / "anr" / name).stat().st_size
    print(f"LOOK: the trace read: {name}, {size} bytes, {'of this hang by its time' if name in own else 'NOT of this hang by its time, the last by name'}, "
          f"{'closed by Android' if any('dumping ended at' in line for line in trace) else 'without the closing line of Android 16'}")
else:
    print("LOOK: no trace to read")
main = how = where = None
for where, text in (name, trace), ("dropbox.txt, perhaps of an earlier hang", lines("dropbox.txt")), ("lastanr.txt", lines("lastanr.txt")):
    main, how = next((found for found in map(main_thread, reversed(parts(text))) if found[0]), ([], ""))
    if main:
        break
told(f"System UI's main thread, from {where}, {how}" if main else "System UI's main thread, in no file", main, 40)
if trace and size <= SMALL:
    told("the whole trace", trace, len(trace))
elif trace and not main:
    own_part = next((n for n, line in enumerate(trace) if parts(trace) and line == parts(trace)[0][0]), None)
    told("no main thread found: the trace from " + ("System UI's part on" if own_part is not None else "its top, for it has no part of System UI's"), trace[own_part or 0:], 60)

kjb = [line for line in log if re.search(r"/KJB\s*\(", line)]
before = [line for line in kjb if hung is None or (at(line) and at(line) <= hung)]
told("KJB's last lines " + ("before it" if hung else "(when it hung is not known)"), before[-20:], 20)
session = "\n".join(block(lines("media.txt"), rf"package={re.escape(app)}\b", r"^\s*$"))
state = re.search(r"state=(PlaybackState \{state=)?[^,]*", session)
size = re.search(r"queueTitle=.*size=\d+", session)
print(f"LOOK: KJB's session now: {state.group(0) if state else 'none'}; {size.group(0) if size else 'no queue'}")
if hung:
    recent = [line for line in log + events if at(line) and 0 <= (hung - at(line)).total_seconds() <= 30 and app in line]
    notified = sum("notification_enqueue" in line for line in recent)
    print(f"LOOK: in the 30 s before it, by Android's log: {notified} notifications from KJB, {sum('MediaSession' in line for line in recent)} lines on its session (Android logs no update of one by itself)")

def whose():
    """The version whose process was there at Android's event of the hang. The window may be seen minutes later, over another one."""
    if not anr:
        return "new", "when it hung can't be read, Android's event is not there: against the new version"
    if anr in counted:
        return "new", "Android's last event is of a hang counted before, this one's can't be read: against the new version"
    installs = [line.split("|") for line in lines("installs.txt")]
    if any(at(clock) is None for clock, _ in installs):
        return "new", "the phone's clock at an install can't be read: against the new version"
    there = [version for clock, version in installs if at(clock) <= hung]
    # In the order of the log, from the hang on to now and from its beginning to the hang: a start or an end may be missing.
    n = len(events) - 1 - events[::-1].index(anr)
    alive, before = set(" ".join(lines("pidof.txt")).split()), set()
    for line in reversed(events[n:]):
        moved(line, alive.discard, alive.add)
    for line in events[:n]:
        moved(line, before.add, before.discard)
    # Early only when nothing speaks against it: installed.txt lies beside <folder> from the first install on.
    noted = not installs and (folder.parent / "installed.txt").exists()
    if not there and (alive or noted or any("am_" in line and app in line for line in events[:n])):
        return "new", "KJB was on the phone and no install before the hang is noted, one of the two is misread: against the new version"
    if not there:
        return "before", "it hung before any KJB was installed"
    if alive | before:
        return there[-1], "its process was there when it hung"
    return "none", "KJB was installed and had no process when it hung"


def moved(line, started, ended):
    found = re.search(rf"am_(proc_start|proc_died|kill)\b.*?\[\d+,(\d+),(?:\d+,)?{re.escape(app)},", line)
    if found:
        (started if found.group(1) == "proc_start" else ended)(found.group(2))


when = "when not known"
if hung and started:
    seconds = int((hung - at(started)).total_seconds())
    when = f"{abs(seconds)} s {'before' if seconds < 0 else 'after'} KJB's last start"
elif hung:
    when = "KJB not started yet, by the events kept"
print(f"LOOK: it hung: {when}")
(folder / "when.txt").write_text(when + "\n")
anrs = folder.parent / "anrs.txt"
counted = anrs.read_text().splitlines() if anrs.exists() else []
(folder / "whose.txt").write_text(" ".join(whose()) + "\n")
anrs.write_text("\n".join([*counted, anr or ""]) + "\n")
