#!/usr/bin/env python3
"""
What became of a pull that should close a menu, for the reader and the count; it judges nothing.
pulls.py told <folder> <app> <x> <from y> <swipe|finger> <closed|still|moved|other>: "row|words". The folder has what the phone kept at once
after its second picture: times.txt, input.txt (dumpsys input), frames.txt (gfxinfo framestats), and log.txt when there is one.
pulls.py queue <folder>: the list of the last ten events, as Android gives it.
pulls.py windows <folder> <app>: what Android's input says of touches, windows and KJB's connections.
pulls.py table <pulls.txt>: how often each, per version, menu and finger.

How a pull that moved nothing is read (InputDispatcher.cpp and InputShellCommand.java, android-12.0.0_r1; Android 11 the same, without
eventTime, so there the age is used). The list keeps the last 10 events, dropped ones too, so a DOWN missing from it says nothing.
not sent: the pull's DOWN and UP and no MOVE between them that goes further than a finger's slack, or no event of the pull at all.
`input swipe` waits after each event till the window that took it has answered. Its moves 2 ms apart or less: no window was waited for.
Which window a touch at that place goes to: the first from the front that is visible, may be touched, and is modal or has the place.
"""
import collections
import pathlib
import re
import statistics
import sys

ROWS = {
    "closed": "closed",
    "ignored": "nothing moved, moves sent, to the menu's window (KJB's)",
    "not sent": "nothing moved, no move sent (Android's)",
    "elsewhere": "nothing moved, moves sent, no window or another window took them",
    "not known": "nothing moved, not known",
    "moved": "moved, not closed",
    "other": "another page, or KJB's process ended",
    "not done": "not pulled, the menu not open and at rest",
}
# 8 dp at 420 dpi: less than that is no drag yet.
SLACK = 21
DROPS = re.compile(r"Dropp(?:ed|ing) (?:move |split motion |untrusted touch )?event|Not sending touch event|will not (?:get|receive) the new gesture|Pruning (?:the )?input queue")


def read(folder, name):
    file = pathlib.Path(folder) / name
    # Behind that title lies an older list.
    return file.read_text(errors="replace").split("Input Dispatcher State at time of last ANR")[0] if file.exists() else ""


def queue(folder):
    found = re.search(r"^ *RecentQueue:.*?(?=^ *PendingEvent)", read(folder, "input.txt"), re.M | re.S)
    return found[0].rstrip() if found else ""


def times(folder):
    return {word: float(at) for word, at in re.findall(r"^(BEGAN|ENDED|DUMPED) (\d+\.\d+)$", read(folder, "times.txt"), re.M)}


def touches(folder):
    """The pull's own: (seconds since the phone's start, DOWN, MOVE or UP, y)."""
    clock, mine = times(folder), []
    if "BEGAN" not in clock or "DUMPED" not in clock:
        return None
    lines = [line for line in queue(folder).splitlines() if "MotionEvent" in line]
    for line in lines:
        at, age = re.search(r"eventTime=(\d+)", line), re.search(r"age=(\d+)ms", line)
        action, place = re.search(r"action=(\w+)", line), re.search(r"pointers=\[0: \((-?[\d.]+), (-?[\d.]+)\)", line)
        if not (action and place and (at or age)):
            return None
        mine.append((int(at[1]) / 1e9 if at else clock["DUMPED"] - int(age[1]) / 1000, action[1], float(place[2])))
    # The tap that opened the menu, or the pull before, came seconds earlier.
    return [touch for touch in mine if touch[0] >= clock["BEGAN"] - 0.5] if queue(folder) else None


def windows(folder):
    found = []
    for line in read(folder, "input.txt").splitlines():
        window = re.match(r" +\d+: name='(.*?)', .*?displayId=0, .*?visible=(\w+), .*?flags=(.*?), type=.*?touchableRegion=(.*?), inputFeatures", line)
        if window:
            name, visible, flags, region = window.groups()
            if flags.startswith("0x"):
                bits = int(flags.split()[0], 16)
                flags = {word for bit, word in ((8, "NOT_FOCUSABLE"), (16, "NOT_TOUCHABLE"), (32, "NOT_TOUCH_MODAL")) if bits & bit}
            else:
                flags = set(flags.split(" | "))
            boxes = [tuple(map(int, box)) for box in re.findall(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", region)]
            if visible == "true":
                found.append((name, flags, boxes))
    return found


def target(folder, app, x, y):
    seen, mine = windows(folder), 0
    if not seen:
        return None, "Android's windows can't be read"
    for name, flags, boxes in seen:
        kjb = f"{app}/" in name
        mine += kjb
        modal = not flags & {"NOT_FOCUSABLE", "NOT_TOUCH_MODAL"}
        if "NOT_TOUCHABLE" not in flags and (modal or any(left <= x < right and top <= y < bottom for left, top, right, bottom in boxes)):
            if not kjb:
                return False, f"a touch there goes to {name}"
            if mine > 1 or sum(f"{app}/" in other for other, *_ in seen) < 2:
                return False, "a touch there goes to KJB's page, not to a menu over it"
            return True, "a touch there goes to KJB's window in front, the menu's"
    return False, "a touch there goes to no window"


def drops(folder):
    log = read(folder, "log.txt")
    # Only since the mark written just before the first picture.
    return [line for line in log[log.rfind("pull begins"):].splitlines() if DROPS.search(line) and "Unresponsive monitor" not in line]


def frames(folder):
    clock, count = times(folder), []
    if "BEGAN" not in clock or "ENDED" not in clock:
        return "KJB's frames not known"
    for part in read(folder, "frames.txt").split("---PROFILEDATA---")[1::2]:
        head, *lines = part.strip().splitlines() or [""]
        if "IntendedVsync" in head:
            column = head.split(",").index("IntendedVsync")
            began = [int(line.split(",")[column]) / 1e9 for line in lines if line.count(",") >= column]
            count.append(str(sum(clock["BEGAN"] <= at <= clock["ENDED"] + 0.1 for at in began)))
    return f"frames KJB began by the lift, a window each: {', '.join(count)}" if count else "KJB's frames not known"


def told(folder, app, x, start, by, end):
    mine, words, row = touches(folder), [], {"closed": "closed", "moved": "moved", "other": "other"}.get(end)
    to_menu, where = target(folder, app, x, start)
    if mine is None:
        words.append("Android's list of touches can't be read")
        sent = None
    else:
        moves = [touch for touch in mine if touch[1] == "MOVE"]
        far = max((y - start for _, _, y in moves), default=0)
        downs = sum(action == "DOWN" for _, action, _ in mine)
        words.append(f"in the list {downs} DOWN, {len(moves)} MOVE, {sum(action == 'UP' for _, action, _ in mine)} UP" + (f", the furthest move {far:.0f} px down" if moves else ""))
        # Without the DOWN the list was full, and what is gone from it were moves.
        sent = True if moves and far > SLACK else False if downs or not mine else None
        if len(mine) > 1:
            words[-1] += f", over {(mine[-1][0] - mine[0][0]) * 1000:.0f} ms"
    gap = None
    if sent and len(moves) > 2:
        gap = statistics.median((after[0] - before[0]) * 1000 for before, after in zip(moves, moves[1:]))
        words.append(f"the moves {gap:.0f} ms apart")
    words += [frames(folder), where]
    dropped = drops(folder)
    if dropped:
        words.append(f"Android says it dropped touches, {len(dropped)} lines, the first: {dropped[0][:200]}")
    if row is None:
        if sent is None:
            row = "not known"
        elif not sent:
            row = "not sent"
        elif dropped or to_menu is False or (by == "swipe" and gap is not None and gap <= 2):
            row = "elsewhere"
        elif to_menu:
            row = "ignored"
        else:
            row = "not known"
    print(f"{row}|{'; '.join(words)}".replace("\n", " "))


def table(file):
    count, fingers = collections.Counter(), {"swipe": "input swipe", "finger": "finger.py"}
    for line in pathlib.Path(file).read_text().splitlines():
        version, menu, by, row = line.split("|")[:4]
        count[version, menu, by, row] += 1
    for version, name in (("old", "4.7.0"), ("new", "the new version")):
        print(f"{name:<68}" + "".join(f"{menu + ', ' + fingers[by]:>21}" for menu in ("song", "player") for by in fingers))
        for row, words in ROWS.items():
            print(f"   {words:<65}" + "".join(f"{count[version, menu, by, row]:>21}" for menu in ("song", "player") for by in fingers))


if __name__ == "__main__":
    what, *rest = sys.argv[1:]
    if what == "told":
        told(rest[0], rest[1], int(rest[2]), int(rest[3]), rest[4], rest[5])
    elif what == "queue":
        print(queue(rest[0]) or "   (no RecentQueue)")
    elif what == "windows":
        text = read(rest[0], "input.txt")
        state = re.search(r"^ *(?:FocusedApplications|TouchStates).*?(?=^ *Display: )", text, re.M | re.S)
        print(state[0].rstrip()[:3000] if state else "   (no state of the touches)")
        for name, flags, boxes in windows(rest[0]):
            print(f"   window {name}: {' '.join(sorted(flags & {'NOT_FOCUSABLE', 'NOT_TOUCHABLE', 'NOT_TOUCH_MODAL'})) or 'modal'}, touchable {boxes[:4]}")
        link = re.findall(r"^ *\d+: channelName='[^']*" + re.escape(rest[1]) + r".*(?:\n(?! *\d+: channelName).*){0,8}", text, re.M)
        print("\n".join(link)[:3000] or "   (no connection of KJB's)")
    else:
        table(rest[0])
