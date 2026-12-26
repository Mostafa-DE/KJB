#!/usr/bin/env python3
"""hung.py <folder> <app>: why Android's System UI hangs, by what the phone said and kept: log.txt, events.txt, trace.txt, lastanr.txt,
dropbox.txt and media.txt. What is missing is said, never a reason to stop. <folder>/when.txt: whether it hung before or after the
app's last start."""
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
started = last([line for line in events if "am_proc_start" in line and f",{app}," in line])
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
    seconds = int((hung - at(started)).total_seconds())
    when = f"{abs(seconds)} s {'before' if seconds < 0 else 'after'} KJB's last start"
elif hung:
    when = "KJB not started yet, by the events kept"
print(f"LOOK: it hung: {when}")
(folder / "when.txt").write_text(when + "\n")
