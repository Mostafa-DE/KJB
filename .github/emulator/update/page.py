#!/usr/bin/env python3
"""
page.py <uiautomator dump> [words]: where the last thing with those words is, as "x y"; nothing when it is there without a size; exit 1 when there is none. Without words, all of the page's.
page.py <uiautomator dump> <words> <button>: with it, how that row lies: "low" when it reaches the bar with the button, "high" when the top of its list cuts it, else "clear".
"""
import re
import sys
import xml.etree.ElementTree as ET

page = ET.parse(sys.argv[1])
nodes = [(node.get("text") or node.get("content-desc") or "", node.get("bounds")) for node in page.iter("node")]
if len(sys.argv) < 3:
    print("\n".join(f"   {words}" for words, _ in nodes if words))
    sys.exit(0)
asked = sys.argv[2].lower()
found = [bounds for words, bounds in nodes if (asked[1:] in words.lower() if asked.startswith("~") else asked == words.lower())]
if not found:
    sys.exit(1)
left, top, right, bottom = map(int, re.findall(r"-?\d+", found[-1]))
# A row still out of sight can be in the tree at [0,0][0,0]: it has no place yet.
if right <= left or bottom <= top:
    print(f'"{sys.argv[2]}" is on the page without a size: {found[-1]}', file=sys.stderr)
    sys.exit(0)
if len(sys.argv) < 4:
    print((left + right) // 2, (top + bottom) // 2)
    sys.exit(0)


def edges(bounds):
    return [int(edge) for edge in re.findall(r"-?\d+", bounds)][1::2]


# The bar has room of its own around its button: half the button's height.
bars = [edges(bounds) for words, bounds in nodes if words.lower() == sys.argv[3].lower()]
floor = min([start - (end - start) // 2 for start, end in bars if start < end], default=bottom)
lists = [node for node in page.iter("node") if node.get("scrollable") == "true" and any(row.get("bounds") == found[-1] for row in node.iter("node"))]
ceiling = max([edges(node.get("bounds"))[0] for node in lists], default=-1)
print((left + right) // 2, (top + bottom) // 2, "low" if bottom > floor else "high" if top <= ceiling else "clear")
