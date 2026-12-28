#!/usr/bin/env python3
"""
An open menu, for the reader of the log.
sheet.py place <uiautomator dump> <dpi>: "handle height content tile" in px: the middle of its handle, how high the menu is, where
its content begins, and its first tile, - when that is out of sight; all but the height from the top of the screen. Exit 1 when
nothing on the page scrolls, or what does has no size yet.
sheet.py same <picture before> <picture after>: how much is as before, in % of its rows (screencap without -p).
sheet.py down <picture before> <picture after>: how many px lower the menu lies, by most of the rows found once in each.
sheet.py touches <logcat -v time> <app>: which touches Android handed to the app's window, by its own log of them.
sheet.py stolen <logcat -v time> <app> <sdk>: each time Android took the finger from a window since the log's "pull begins", with the ms
since then and who took it, or none.
sheet.py both <results>: of each pull, whether it ended the same in the new version and in 4.6.0, by the count.
"""
import collections
import pathlib
import re
import sys
import xml.etree.ElementTree as ET


def rows(file):
    data = pathlib.Path(file).read_bytes()
    width, height = (int.from_bytes(data[at:at + 4], "little") for at in (0, 4))
    begin = len(data) - width * height * 4
    return [data[begin + row * width * 4:begin + (row + 1) * width * 4] for row in range(height)]


def place(file, dpi):
    nodes = [(node, node.get("text") or node.get("content-desc") or "", tuple(map(int, re.findall(r"-?\d+", node.get("bounds"))))) for node in ET.parse(file).iter("node")]
    scrolling = [box for node, _, box in nodes if node.get("scrollable") == "true"]
    if not scrolling:
        sys.exit(1)
    left, top, right, end = max(scrolling, key=lambda box: (box[2] - box[0]) * (box[3] - box[1]))
    if right <= left or end <= top:
        sys.exit(1)
    tile = next((box[1] for _, words, box in nodes if words.startswith("Add to") and top < box[1] < end and box[0] >= left), "-")
    # The handle, 4 dp high with 9 dp over and under it, ends where the scrolling part begins: the same in both versions.
    print(top - round(11 * dpi / 160), max(box[3] for *_, box in nodes) - top + round(22 * dpi / 160), top, tile)


def down(before, after):
    was, now = ({row: at for at, row in enumerate(picture) if once[row] == 1} for picture in (rows(before), rows(after)) for once in [collections.Counter(picture)])
    moved = collections.Counter(now[row] - at for row, at in was.items() if row in now)
    if not moved:
        sys.exit(1)
    print(moved.most_common(1)[0][0])


def touches(file, app):
    log = re.findall(r"channel '([^']*)'.*publishMotionEvent: .*?\baction=(\w+).*?\beventTime=(\d+)", pathlib.Path(file).read_text(errors="replace"))
    if not log:
        return "Android's log names no touch at all"
    mine = [(action, int(at) / 1e6) for window, action, at in log if app in window]
    if not mine:
        return "none reached KJB, only " + ", ".join(sorted({window for window, *_ in log}))[:200]
    times = [at for _, at in mine]
    count = [f"{sum(action == one for action, _ in mine)} {one}" for one in dict.fromkeys(action for action, _ in mine)]
    longest = max((after - before for before, after in zip(times, times[1:])), default=0)
    last = times[-1] - times[-2] if len(times) > 1 else 0
    return f"KJB got {', '.join(count)} in {times[-1] - times[0]:.0f} ms, the longest wait between two {longest:.0f} ms, before the last {last:.0f} ms"


def stolen(file, app, sdk):
    if int(sdk) < 31:
        return "not known, this Android doesn't log it"
    log = pathlib.Path(file).read_text(errors="replace").rpartition("pull begins")
    if not log[1]:
        return "not known, the pull's begin is not in the log"
    clock = [sum(float(part) * unit for part, unit in zip(at.split(":"), (3600, 60, 1))) for at in re.findall(r"(\d+:\d+:\d+\.\d+) [^\n]*$", log[0])]
    # Android 12 and 14: "Monitor|Channel <who> is stealing touch from [<windows>]"; 16: "... is stealing input gesture for device <n> from ...".
    thefts = re.findall(r"^\S+ (\d+):(\d+):(\S+) .*?(?:Monitor|[Cc]hannel) (.*?) is stealing (?:touch|input gesture for device \S+) from (.*)", log[2], re.M)
    told = [f"{((int(h) * 3600 + int(m) * 60 + float(s) - clock[0]) % 86400) * 1000:.0f} ms after the pull's begin, by {who}, from {'KJB' if app in windows else windows.strip()[:120]}" for h, m, s, who, windows in thefts]
    return ", ".join(told) or "none"


def both(file):
    ends = {}
    for line in pathlib.Path(file).read_text().splitlines():
        what, result = line.split(": ", 1)
        version, pull = what.split(", ", 1)
        ends.setdefault(pull, {"new": collections.Counter(), "old": collections.Counter()})[version][result] += 1
    for pull, seen in ends.items():
        new, old = seen["new"], seen["old"]
        known = new and old and not any(result.startswith("NOT ") for result in new + old)
        said = "not known" if not known else "same in both" if new == old else "not the same in both"
        told = "; ".join(f"{version} " + (", ".join(f"{many} {result}" for result, many in sorted(count.items())) or "nothing") for version, count in seen.items())
        print(f"BOTH: {pull}: {said} ({told})")


if sys.argv[1] == "place":
    place(sys.argv[2], int(sys.argv[3]))
elif sys.argv[1] == "same":
    same = [was == now for was, now in zip(rows(sys.argv[2]), rows(sys.argv[3]))]
    print(100 * sum(same) // len(same))
elif sys.argv[1] == "down":
    down(*sys.argv[2:])
elif sys.argv[1] == "stolen":
    print(stolen(*sys.argv[2:]))
elif sys.argv[1] == "both":
    both(sys.argv[2])
else:
    print(touches(*sys.argv[2:]))
