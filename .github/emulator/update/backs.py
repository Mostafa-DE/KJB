#!/usr/bin/env python3
"""
Android's own word on a swipe for Back, and what a series of them comes to.
backs.py sent <dumpsys input> <logcat -v time> <sdk>: "sent", "none", "silent" or "unread", and what says so.
backs.py before <back.sh's words> <dumpsys window> <dumpsys input> <dumpsys gfxinfo framestats> <the swipe's ms>: how things stood at the
first touch.
backs.py judge <results> <reds> <series|how many>...: with voids.txt beside the results, each series in one line, the last line names those not judged; what makes the new
version not green goes to <reds>, a series named here and never swiped too.
backs.py why <back.sh's words> <dumpsys input> <dumpsys gfxinfo framestats> <finger|android> <the swipe's ms>: "cause|words" of a void Back.
backs.py voids <"version|cause|series", one a line>: the causes of both versions side by side, in one line.
backs.py picture <screencap without -p>: a quarter as wide and high, grey, as a PNG in base64 for the log.

Below Android 13 System UI sends Back as a key, which stands after the finger's lift in Android's list of its last ten events
(EdgeBackGestureHandler.sendEvent, InputDispatcher's RecentQueue). From 13 on it hands it over by a call: its own report of the
gesture (statsd's atom 224) and its log of the hand-over say it.

THE RULE, written before any run. Back sent and the page there after 5 s: not closed, red for that version, whatever made the swipe
and whether the page was at rest or not. No Back sent and the page still there: void, the finger's or Android's and not KJB's, never
green. Android says nothing: void too, once it has named a Back in the same run, else open. The page GONE and no Back named: open,
as this reader missed one, and may have missed that of a page that stayed. Not readable, or it contradicts itself: open. A series
counts when all its swipes were made, none is open and no more than 2 of 10 are void, 1 of 5, or none of 3 and fewer. 4.6.0's are
printed beside and never judged. By Android's own `input swipe`, whose moves wait for KJB, only a Back that was sent counts: the rest
is neither red, nor open, nor a pass, but for a page gone with no Back named, which is open there too. But a series in which not one
Back of the new version was sent is not judged, and red, with the causes of its voids; one with fewer than half is named in the last
line. A series "(not judged)" is printed alone. A sheet's swipe that was void is made again, three times at most; its voids are still named in the last line.

WHY A BACK IS VOID. `input swipe` waits after each touch till the window under it, KJB's, has answered, and sends no move once its time is
over. System UI only listens in, and nobody waits for it. So a KJB that is busy leaves too few moves for a Back, and the Back it was
too slow for is void, not red (android-12.0.0_r1: InputShellCommand.java 382-390, InputDispatcher.cpp 2064, 2477, 4195). A phone too busy
to run `input` itself looks the same. finger.py writes to the touch screen and waits for nobody.

WHEN A SERIES ENDS OPEN, this reader may be at fault, not KJB. Then read, under each of its swipes that is none with the page gone, silent or unread:
- "Android's last events": on 11 and 12 a KeyEvent with action=DOWN and keyCode=4 below the last MotionEvent with action=UP is a Back sent.
- "System UI on the touches": on 12 and later the last "Gesture [" with alw=true says that the back gesture took the finger's down.
- the log lines: "(224)0x10000->1" or "->2", or "triggerBack=true" or "mTriggerBack == true", is a Back sent; 4 and more, or false, is none.
A Back sent by one of these and by none denied, with "the page there" in that swipe's line, is KJB's and red; with "the page gone" it is
closed. Where none of them says anything, the run does not settle it: the reader is mended and the look goes again. Never green by hand.
"""
import base64
import collections
import pathlib
import re
import struct
import sys
import zlib

ENDS = {1: "completed", 2: "completed, from a place KJB asked to keep free", 3: "KJB keeps that place free", 4: "not completed", 5: "too far from the edge",
        6: "a second finger", 7: "held too long", 8: "up or down"}


def sent(record, log, sdk):
    yes, no, told = [], [], []
    read = False
    for queue in pathlib.Path(record).read_text(errors="replace").split("RecentQueue: ")[1:]:
        events = re.findall(r"(Key|Motion)Event\((.*)", queue.split("PendingEvent")[0])
        lifts = [at for at, (kind, words) in enumerate(events) if kind == "Motion" and re.search(r"\baction=(UP|CANCEL)\b", words)]
        if not lifts:
            continue
        read = True
        if any(kind == "Key" and re.search(r"\baction=DOWN\b.*\bkeyCode=(4\b|\w*BACK\(4\))", words) for kind, words in events[lifts[-1]:]):
            yes.append("the key Back after the lift")
    log = pathlib.Path(log).read_text(errors="replace")
    for end in map(int, re.findall(r"\(224\)\D*0x10000->(\d+)", log)):
        (yes if end in (1, 2) else no).append(f"its report of the gesture: {ENDS.get(end, end)}")
    for end in re.findall(r"[tT]riggerBack(?:=| == )(true|false)", log):
        (yes if end == "true" else no).append(f"handed over: {end}")
    for ours in re.findall(r"is stealing (?:touch|input gesture).* from (.*)", log):
        told.append(f"Android took the finger from {ours}")
    if yes and no:
        word = "unread"
    elif yes:
        word = "sent"
    elif no:
        word = "none"
    elif read:
        word = "none" if sdk < 33 else "silent"
    else:
        word = "unread"
    said = list(dict.fromkeys(yes + no + told)) or ["the finger's lift and no Back" if read else "no lift in Android's list"]
    print(word, "; ".join(said))


def before(words, windows, record, frames, ms):
    words, windows, record, frames = (pathlib.Path(one).read_text(errors="replace") if pathlib.Path(one).exists() else "" for one in (words, windows, record, frames))
    said = []
    looks = re.findall(r'^SEEN ([\d.]+) bounds="(.*)"', words, re.M)
    start, listed = re.search(r"^START (\d+)", words, re.M), re.search(r"^LIST ([\d.]+)", words, re.M)
    lifts = re.findall(r"MotionEvent\(.*\baction=(?:UP|CANCEL)\b.*\bage=(\d+)ms", record.split("PendingEvent")[0])
    touch = float(listed[1]) - (int(lifts[-1]) + int(ms)) / 1000 if listed and lifts else None
    if touch and looks:
        said.append(f"the first touch about {(touch - float(looks[-1][0])) * 1000:.0f} ms after the words were seen")
    else:
        said.append("the time from the words to the first touch not known")
    if start and looks:
        # The kernel counts a process's start in hundredths of a second since the phone's.
        said.append(f"{(touch or float(looks[-1][0])) - int(start[1]) / 100:.1f} s after KJB's start")
    if len(looks) > 1:
        (first, one), (second, other) = looks[-2:]
        said.append(f"the page at {one} and {(float(second) - float(first)) * 1000:.0f} ms later at {other}: {'at rest' if one == other else 'still moving'}")
    elif looks:
        said.append(f"the page at {looks[0][1]}, one look")
    focus = re.findall(r"mCurrentFocus=Window\{(\w+) ([^}]*)", windows)
    if focus:
        window, name = focus[-1]
        kind = re.search(r"Window #\d+ Window\{" + window + r" .*?\bty=(\w+)", windows, re.S)
        said.append("the focus on " + (name if "app.lyrify" not in name else "KJB, which of its windows not known" if not kind else "KJB's main window, NOT the page's" if kind[1] == "BASE_APPLICATION" else "the page's window"))
    else:
        said.append("no window had the focus")
    drawn, at = [], None
    for line in frames.splitlines():
        cells = line.strip().split(",")
        if "IntendedVsync" in cells:
            at = cells.index("IntendedVsync")
        elif at is not None and len(cells) > at and cells[at].isdigit():
            drawn.append(int(cells[at]) / 1e9)
    drawn = [one for one in drawn if touch and one <= touch]
    # Of the windows still there a second later: a page that closed has taken its own along.
    said.append(f"KJB drew {sum(touch - one <= 0.3 for one in drawn)} frames in the 300 ms before it, the last {(touch - max(drawn)) * 1000:.0f} ms before" if drawn else "KJB's frames before it not known")
    print("; ".join(said))


WHY = {"held": "KJB's window, or a phone too busy, held a touch back", "android": "KJB had answered, so Android's", "finger": "a finger's, which KJB can't hold up", "unknown": "not known"}


def why(words, record, frames, way, ms):
    words, record, frames = (pathlib.Path(one).read_text(errors="replace") if pathlib.Path(one).exists() else "" for one in (words, record, frames))
    listed, touches, said = re.search(r"^LIST ([\d.]+)", words, re.M), [], []
    for line in record.split("PendingEvent")[0].splitlines():
        action, at, age = re.search(r"MotionEvent\(.*\baction=(\w+)", line), re.search(r"\beventTime=(\d+)", line), re.search(r"\bage=(\d+)ms", line)
        if action and (at or age and listed):
            touches.append((int(at[1]) / 1e9 if at else float(listed[1]) - int(age[1]) / 1000, action[1]))
    lifts = [n for n, (_, action) in enumerate(touches) if action in ("UP", "CANCEL")]
    swipe = touches[lifts[-2] + 1 if len(lifts) > 1 else 0:lifts[-1] + 1] if lifts else []
    cause, moves = "unknown", sum(action == "MOVE" for _, action in swipe)
    if len(swipe) > 1:
        held, after = max((later[0] - first[0], first[1]) for first, later in zip(swipe, swipe[1:]))
        said.append(f"{moves} moves in Android's list, the longest wait {held * 1000:.0f} ms, after a {after}")
        if way == "android":
            cause = "held" if held * 1000 >= int(ms) / 2 else "android" if moves > 2 else "unknown"
        at, done, long = None, None, []
        for line in frames.splitlines():
            cells = line.strip().split(",")
            if "IntendedVsync" in cells and "FrameCompleted" in cells:
                at, done = cells.index("IntendedVsync"), cells.index("FrameCompleted")
            elif at is not None and len(cells) > max(at, done) and cells[at].isdigit() and cells[done].isdigit():
                began, ended = int(cells[at]) / 1e9, int(cells[done]) / 1e9
                if began <= swipe[-1][0] and ended >= swipe[0][0]:
                    long.append(ended - began)
        said.append(f"KJB had {len(long)} frames under way in it, the longest {max(long) * 1000:.0f} ms" if long else "no frame of KJB's known in it" if at is not None else "KJB's frames not known")
    else:
        said.append("the swipe's touches are not in Android's list")
    if way == "finger":
        cause = "finger"
    print(f"{cause}|{WHY[cause]}: {'; '.join(said)}")


def voids(file):
    count = collections.Counter(tuple(line.split("|")[:2]) for line in pathlib.Path(file).read_text().splitlines())
    said = [f"{words}: {count['new', cause]} in the new version, {count['old', cause]} in 4.6.0" for cause, words in WHY.items() if count["new", cause] or count["old", cause]]
    print("VOID BY CAUSE: " + ("; ".join(said) if said else "none")
          + (". MORE HELD BACK IN THE NEW VERSION, look at its lines" if count["new", "held"] > count["old", "held"] else "")
          + ". A void Back by `input swipe` alone is not red, so green here doesn't say that KJB answers in time")


def judge(results, reds, *awaited):
    series = {(name, int(many)): {"new": []} for name, many in (one.split("|") for one in awaited)}
    named, there = False, {"new": collections.Counter(), "old": collections.Counter()}
    for line in pathlib.Path(results).read_text().splitlines():
        version, name, many, word, page = line.split("|")
        named = named or word == "sent"
        if word in ("none", "silent") and page == "there":
            there[version][name if many != "0" else f"{name}, made again"] += 1
        if many == "0":
            continue
        series.setdefault((name, int(many)), {}).setdefault(version, []).append((word, page))
    found, unjudged, few, causes = [], [], [], pathlib.Path(results).with_name("voids.txt")
    causes = [line.split("|") for line in causes.read_text().splitlines()] if causes.exists() else []
    for (name, many), versions in series.items():
        for version, swipes in versions.items():
            count = collections.Counter()
            for word, page in swipes:
                if word in ("none", "silent") and page == "gone":
                    count["open"] += 1
                    count["missed"] += 1
                elif word not in ("sent", "none", "silent") or word == "silent" and not named:
                    count["open"] += 1
                elif word != "sent":
                    count["void"] += 1
                else:
                    count["sent"] += 1
                    count["closed" if page == "gone" else "stayed"] += 1
            said = f"{name}, {'the new version' if version == 'new' else '4.6.0, beside and never judged'}: {len(swipes)} of {many} tried, {count['sent']} Back sent, {count['closed']} closed, {count['void']} void, {count['open']} not readable"
            print(f"BACKS: {said}" + (f"; {count['stayed']} STAYED OPEN THOUGH A BACK WAS SENT" if count["stayed"] else "") + (f"; {count['missed']} GONE WITH NO BACK NAMED" if count["missed"] else ""))
            if version != "new":
                continue
            if "(not judged)" in name:
                unjudged.append(name)
            elif count["stayed"]:
                found.append(f"FINDING: a Back was sent and the page stayed, {said}")
            elif count["missed"] or "only a Back that was sent counts" not in name and (len(swipes) != many or count["open"] or count["void"] > {10: 2, 5: 1}.get(many, 0)):
                found.append(f"OPEN: a series that can't be judged, {said}")
                unjudged.append(f"{name} (OPEN, not green)")
            elif not count["sent"]:
                why = collections.Counter(WHY[cause] for who, cause, series_of in causes if (who, series_of) == ("new", name))
                found.append(f"NOT JUDGED: not one Back counted, {said}; why they were void: {', '.join(f'{words}: {times}' for words, times in why.items()) or 'not known'}")
                unjudged.append(f"{name} (not one Back counted, not green)")
            elif count["sent"] * 2 < many:
                few.append(f"ONLY {count['sent']} OF {many} COUNTED in {name}")
    voids = [f"{sum(there[version].values())} in {called}" + (f" ({', '.join(f'{one}: {many}' for one, many in there[version].items())})" if there[version] else "") for version, called in (("new", "the new version"), ("old", "4.6.0"))]
    print(("BACKS NOT JUDGED IN THE NEW VERSION: " + "; ".join(unjudged) if unjudged else "BACKS: every series of the new version was judged")
          + "".join(f". {one}" for one in few)
          + ". VOID, no Back and the page still there: " + ", ".join(voids))
    pathlib.Path(reds).write_text("".join(f"{one}\n" for one in found))


def picture(file):
    data = pathlib.Path(file).read_bytes()
    width, height = struct.unpack("<II", data[:8])
    begin = len(data) - width * height * 4
    rows = b"".join(b"\0" + bytes(data[begin + (row * width + at) * 4 + 1] for at in range(0, width, 4)) for row in range(0, height, 4))

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", len(range(0, width, 4)), len(range(0, height, 4)), 8, 0, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b"")
    text = base64.b64encode(png).decode()
    print("\n".join(text[at:at + 4000] for at in range(0, len(text), 4000)))


if __name__ == "__main__":
    if sys.argv[1] == "sent":
        sent(sys.argv[2], sys.argv[3], int(sys.argv[4]))
    elif sys.argv[1] == "judge":
        judge(*sys.argv[2:])
    elif sys.argv[1] == "before":
        before(*sys.argv[2:])
    elif sys.argv[1] == "why":
        why(*sys.argv[2:])
    elif sys.argv[1] == "voids":
        voids(sys.argv[2])
    else:
        picture(sys.argv[2])
