#!/usr/bin/env python3
"""
A finger on the phone's own touch screen, told as its driver would: Linux's input_event, 24 bytes each, as Android's sendevent
writes them. One process tells all of it by one clock, whatever KJB does meanwhile.
finger.py find <getevent -lp>: the touch screen's file and its largest x, y and pressure; exit 1 when there is none.
finger.py play <x> <from> <to> <ms> <still> <width> <height> <largest x, y and pressure>: down, a move each 10 ms, and <still> ms
after the last one up, to the output.
finger.py across <y> <from> <to> and the rest as for play, <file>: the same from left to right, as soon as the file says GO (back.sh);
its moves and their time to the error output. LEFT there, or 5 minutes without a word: no touch.
"""
import os
import re
import struct
import sys
import time

SYN, KEY, ABS = 0, 1, 3
TOUCH, SLOT, X, Y, FINGER, PRESSURE = 0x14A, 0x2F, 0x35, 0x36, 0x39, 0x3A


def find(file):
    screens = []
    for part in open(file).read().split("add device ")[1:]:
        largest = {axis: int(end) for axis, end in re.findall(r"ABS_MT_(\w+) .*?max (\d+)", part)}
        if "POSITION_X" in largest and "POSITION_Y" in largest:
            name = re.search(r'name: +"(.*)"', part)[1]
            screens.append((name, re.search(r"/dev/input/\w+", part)[0], largest["POSITION_X"], largest["POSITION_Y"], largest.get("PRESSURE", 0)))
    if not screens:
        sys.exit(1)
    # The emulator has one for each display it could have; the phone's own is the first.
    screens.sort(key=lambda screen: (len(screen[0]), screen[0]))
    print(*screens[0][1:])


def bidden(file):
    until = time.monotonic() + 300
    while time.monotonic() < until:
        said = open(file).read().split() if os.path.exists(file) else []
        if "GO" in said:
            return
        if "LEFT" in said:
            break
        time.sleep(0.005)
    sys.exit(1)


def play(across, lane, start, end, ms, still, width, height, most_x, most_y, most_pressure, word=None):
    going, other = (X, width, most_x), (Y, height, most_y)
    if not across:
        going, other = other, going

    def tell(*events):
        sys.stdout.buffer.write(b"".join(struct.pack("<qqHHi", 0, 0, *event) for event in (*events, (SYN, 0, 0))))
        sys.stdout.buffer.flush()

    def at(px, axis=going):
        code, size, most = axis
        return ABS, code, px * (most + 1) // size

    # The phone's side has to be open first, or the first moves would come at once.
    if word:
        bidden(word)
    else:
        time.sleep(2)
    begin = time.monotonic()
    # Another number each time: Linux keeps to itself what has not changed.
    times = [begin]
    tell((ABS, SLOT, 0), (ABS, FINGER, int(time.time()) % 60000 + 1), (KEY, TOUCH, 1), at(lane, other), at(start),
         (ABS, PRESSURE, most_pressure // 2))
    for now in range(10, ms + 1, 10):
        time.sleep(max(0, begin + now / 1000 - time.monotonic()))
        tell(at(start + (end - start) * now // ms))
        times.append(time.monotonic())
    time.sleep(max(0, begin + (ms + still) / 1000 - time.monotonic()))
    tell((ABS, FINGER, -1), (KEY, TOUCH, 0))
    if across:
        times.append(time.monotonic())
        longest = max(after - before for before, after in zip(times, times[1:]))
        print(f"{len(times) - 2} moves in {(times[-1] - begin) * 1000:.0f} ms, the longest wait between two {longest * 1000:.0f} ms", file=sys.stderr)


if __name__ == "__main__":
    if sys.argv[1] == "find":
        find(sys.argv[2])
    elif sys.argv[1] == "across":
        play(True, *map(int, sys.argv[2:-1]), sys.argv[-1])
    else:
        play(False, *map(int, sys.argv[2:]))
