#!/usr/bin/env python3
"""page.py <uiautomator dump> [words]: where the last thing with those words is, as "x y"; nothing when it is there without a size; exit 1 when there is none. Without words, all of the page's."""
import re
import sys
import xml.etree.ElementTree as ET

nodes = [(node.get("text") or node.get("content-desc") or "", node.get("bounds")) for node in ET.parse(sys.argv[1]).iter("node")]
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
print((left + right) // 2, (top + bottom) // 2)
