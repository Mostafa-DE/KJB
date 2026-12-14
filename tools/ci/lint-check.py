#!/usr/bin/env python3
"""Lint against the pinned list: lint-check.py <root> <expected> <lint xml>...

Every report named must exist. An issue listed in two reports (a module's androidMain and aggregate reports) counts once.
Fails on an Error or Fatal issue, and on any (id, file) count that differs from the expected list, up or down, so the
list stays exact. Issues that a newly published library or SDK raises, with no code change, are counted but never fail.
"""
import collections
import os
import sys
import xml.etree.ElementTree as ET

TIME = {"NewerVersionAvailable", "GradleDependency", "AndroidGradlePluginVersion", "OldTargetApi"}
root, expected_path, *reports = sys.argv[1:]
root = os.path.abspath(root) + "/"
missing = [path for path in reports if not os.path.isfile(path)]
if missing or not reports:
    print(f"::error::lint report missing: {', '.join(missing) or 'none named'}")
    sys.exit(1)
issues = {}
for path in reports:
    found = list(ET.parse(path).getroot().iter("issue"))
    print(f"read {path}: {len(found)} issues")
    for issue in found:
        location = issue.find("location")
        where = location.attrib if location is not None else {}
        file = where.get("file", "").removeprefix(root)
        issues[(issue.get("id"), file, where.get("line"), where.get("column"), issue.get("message"))] = issue.get("severity")
seen, errors, timed = collections.Counter(), [], 0
for (rule, file, *_), severity in issues.items():
    if severity in ("Error", "Fatal"):
        errors.append(f"{rule}|{file}")
    elif rule in TIME:
        timed += 1
    else:
        seen[f"{rule}|{file}"] += 1
expected = collections.Counter(line.strip() for line in open(expected_path) if line.strip() and not line.startswith("#"))
new, fixed = seen - expected, expected - seen
print(f"lint: {sum(seen.values())} pinned issues ({sum(expected.values())} expected), {timed} time-dependent, {len(errors)} errors")
for key in errors:
    print(f"::error::lint error {key}")
for key, n in new.items():
    print(f"::error::new lint issue {key} (x{n})")
for key, n in fixed.items():
    print(f"::error::fixed, delete from tools/ci/lint-expected.txt: {key} (x{n})")
if errors or new or fixed:
    print("observed list, in lint-expected.txt's form:")
    print("\n".join(sorted(seen.elements())))
    sys.exit(1)
