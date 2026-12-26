#!/usr/bin/env python3
"""hung.py <folder> <app>: why Android's System UI hangs, by what the phone said and kept: log.txt, events.txt, trace.txt, lastanr.txt,
dropbox.txt and media.txt. What is missing is said, never a reason to stop. <folder>/when.txt: whether it hung before or after the
app's last start, and after its first if that was before."""
import datetime
import pathlib
import re
import sys

folder, app = pathlib.Path(sys.argv[1]), sys.argv[2]
SYSTEM_UI = "com.android.systemui"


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
starts = [line for line in events if "am_proc_start" in line and f",{app}," in line]
started = last(starts)
in_log = block(log, rf"ANR in {re.escape(SYSTEM_UI)}\b", r"^(?!.*E/ActivityManager)")
hung = at(anr) if anr else at(in_log[0]) if in_log else None

told("Android's event of the hang", [anr] if anr else [], 1)
told("Android's own lines on it, in the log since KJB's last start", in_log, 30)
if not in_log:
    told("the same from what Android keeps of it (dropbox)", [line for line in block(dropbox, rf"^Process: {re.escape(SYSTEM_UI)}", r"^-----|^=====") if line.strip()], 30)

for name in "trace.txt", "dropbox.txt", "lastanr.txt":
    process = block(lines(name), rf"^Cmd ?line: {re.escape(SYSTEM_UI)}", r"^----- end")
    main = block(process, r'^"main" ', r"^\s*$")
    if main:
        break
told(f"System UI's main thread, from {name}, {(lines(name) or [''])[0][:80]}" if main else "System UI's main thread, in no file", main, 40)


def threads(process):
    """The threads of a process in a trace, each as its lines."""
    heads = [n for n, line in enumerate(process) if re.match(r'"', line)]
    return [process[n:next((m for m in range(n, len(process)) if not process[m].strip()), len(process))] for n in heads]


def holder(thread, process):
    """The thread that holds the lock this one waits for, by the number Android gives it."""
    number = re.search(r"held by thread (\d+)", "\n".join(thread))
    return next((other for other in threads(process) if number and re.search(rf"\btid={number.group(1)}\b", other[0])), [])


held, waits = main, 0
while (held := holder(held, process)) and waits < 3:
    waits += 1
    told("the holder of the lock " + ("the main thread" if waits == 1 else "that one") + " waits for", held, 25)
if main and not waits:
    print("LOOK: the main thread waits for no lock of System UI's own")
# Waiting for an answer from Android's own process: which of that one's threads wait for a lock, and for whose.
if any("BinderProxy.transact" in line for line in main):
    server = block(lines(name), r"^Cmd ?line: system_server", r"^----- end")
    blocked = [thread for thread in threads(server) if re.search(r"held by thread \d+", "\n".join(thread))]
    print(f"LOOK: the main thread waits for another process; {len(blocked)} threads of Android's own wait for a lock" + ("" if server else " (its threads are not in this file)"))
    for thread in blocked[:4]:
        told("one of them", thread, 8)
        told("its lock's holder", holder(thread, server), 12)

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

when = "when not known"
if hung and started:
    # By their order in the log where it has both, and the seconds only where they can be: the date is set after each start of the phone.
    def after(start):
        return events.index(start) < events.index(anr) if anr else at(start) <= hung

    def far(start):
        seconds = abs(int((hung - at(start)).total_seconds()))
        return f"{seconds} s " if seconds < 3600 else ""

    when = f"{far(started)}{'after' if after(started) else 'before'} KJB's last start"
    if starts[0] != started and after(starts[0]):
        when += f", {far(starts[0])}after its first"
elif hung:
    when = "KJB not started yet, by the events kept"
print(f"LOOK: it hung: {when}")
(folder / "when.txt").write_text(when + "\n")
