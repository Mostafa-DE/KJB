#!/usr/bin/env python3
"""
An open sheet, for the reader of the log. dp are the phone's own units, under the top of the screen.
sheet.py lies <uiautomator dump> <dpi>: where the sheet and its handle lie, and whether its content is scrolled.
sheet.py spot <uiautomator dump> <dpi> <handle|header|content>: where a finger lands on that part, "x y", and what is there.
sheet.py shots <picture before> <picture after> ...: how much of each is as before, by its rows (screencap without -p).
"""
import pathlib
import re
import sys
import xml.etree.ElementTree as ET


def rows(file):
    data = pathlib.Path(file).read_bytes()
    width, height = (int.from_bytes(data[at:at + 4], "little") for at in (0, 4))
    begin = len(data) - width * height * 4
    return [data[begin + row * width * 4:begin + (row + 1) * width * 4] for row in range(height)]


if sys.argv[1] == "shots":
    before = rows(sys.argv[2])
    for number, file in enumerate(sys.argv[3:], 1):
        same = [was == now for was, now in zip(before, rows(file))]
        print(f"   picture {number}: {100 * sum(same) // len(same)} % of its rows are as before the drag")
    sys.exit()

dpi = int(sys.argv[3])
nodes = [(node, node.get("text") or node.get("content-desc") or "", tuple(map(int, re.findall(r"-?\d+", node.get("bounds"))))) for node in ET.parse(sys.argv[2]).iter("node")]
right, bottom = max(box[2] for *_, box in nodes), max(box[3] for *_, box in nodes)
scrolling = [box for node, _, box in nodes if node.get("scrollable") == "true"]
if not scrolling:
    sys.exit("   no part of the sheet scrolls, so its handle and top aren't known")
left, top, _, end = max(scrolling, key=lambda box: (box[2] - box[0]) * (box[3] - box[1]))


def dp(px):
    return round(px * 160 / dpi)


# The handle, 4 dp high with 9 dp over and under it, ends where the scrolling part begins: the same in both versions.
card = top - round(22 * dpi / 160)
if sys.argv[1] == "lies":
    inside = [(words, box) for _, words, box in nodes if words and top <= box[1] < end and box[0] >= left]
    first = min(inside, key=lambda one: one[1][1], default=("none", (0, top)))
    tile = next((box for words, box in inside if words.startswith("Add to")), None)
    print(f"   the sheet from {card} px ({dp(card)} dp), its handle to {top}, its content {top} to {end}, the screen {right} x {bottom};"
          f" its first words \"{first[0]}\" {dp(first[1][1] - top)} dp down, its first tile {f'{dp(tile[1] - top)} dp down' if tile else 'out of sight'}")
else:
    y = {"handle": top - round(11 * dpi / 160), "header": top + round(38 * dpi / 160), "content": bottom * 40 // 100}[sys.argv[4]]
    there = [words for _, words, box in nodes if words and box[1] <= y < box[3] and box[3] - box[1] < bottom // 2]
    print(right // 2, y, bottom * 90 // 100, "; ".join(there) or "no words")
