#!/usr/bin/env python3
"""Read check: every path a unit test names must be a declared test input (gradle/test-reads.txt).

test-reads-check.py <worktree>. A tripwire for literal paths. In every Gradle module (a top folder with build.gradle.kts)
each src/<name> is classified: test, test* and *Test (not androidTest) are unit-test sources and are scanned; androidTest
is a device test folder; any other name with "test" in it cannot be classified and fails. Each scanned string literal,
its text before any template ($), is resolved from the module's folder (a test's working folder); bare "." and ".."
name no file and are skipped, and a literal that names nothing in the worktree is test data. One that names a file or
folder must sit under one of the module's declared lines and outside that line's test source sets, or under the
module's src/test/resources (on the test classpath already), or be a "-" line exactly.

Paths a test finds at run time are not literals: TestShapeTest lists every module's src/androidTest, so every
src/androidTest folder must have its own :app line. A folder that cannot be read fails. Exit 1 lists each problem.
"""
import os
import re
import sys

wt = os.path.abspath(sys.argv[1])
listed = os.path.join(wt, "gradle/test-reads.txt")
if not os.path.isfile(listed):
    print("read check: no gradle/test-reads.txt")
    sys.exit(2)

declared, named = {}, {}
for line in open(listed):
    line = line.strip()
    if line.startswith(":"):
        module, read = line.split(" ", 1)
        declared.setdefault(module, []).append(read)
    elif line.startswith("-:"):
        module, read = line[1:].split()[:2]
        named.setdefault(module, set()).add(os.path.normpath(read))

bad = []
for module, reads in declared.items():
    for read in reads:
        if not os.path.exists(os.path.join(wt, read)):
            bad.append(f"declared but not there: {module} {read}")

LITERAL = re.compile(r'"((?:[^"\\\n]|\\.)*)"')
RAW = re.compile(r'""".*?"""', re.S)


def raise_error(error):
    raise error


def covered(module, rel):
    if os.path.normpath(rel) in named.get(module, set()):
        return True
    if rel == f"{module[1:]}/src/test/resources" or rel.startswith(f"{module[1:]}/src/test/resources/"):
        return True
    for root in declared.get(module, []):
        if rel == root:
            return True
        if rel.startswith(root + "/"):
            first = rel[len(root) + 1:].split("/")[0]
            if os.path.isdir(os.path.join(wt, root)) and (first == "test" or first.endswith("Test")):
                continue
            return True
    return False


scanned = []
for top in sorted(os.listdir(wt)):
    src = os.path.join(wt, top, "src")
    if not os.path.isfile(os.path.join(wt, top, "build.gradle.kts")) or not os.path.isdir(src):
        continue
    for name in sorted(os.listdir(src)):
        if name == "androidTest":
            if f"{top}/src/androidTest" not in declared.get(":app", []):
                bad.append(f"not a declared input: {top}/src/androidTest (TestShapeTest reads every module's src/androidTest; needs ':app {top}/src/androidTest')")
        elif name == "test" or name.startswith("test") or name.endswith("Test"):
            scanned.append(f"{top}/src/{name}")
        elif "test" in name.lower():
            bad.append(f"test folder not classified: {top}/src/{name}")

checked = reads_found = 0
for tests in scanned:
    top = tests.split("/")[0]
    module = ":" + top
    for folder, _, files in os.walk(os.path.join(wt, tests), onerror=raise_error):
        for name in files:
            if not name.endswith((".kt", ".java")):
                continue
            source = os.path.join(folder, name)
            text = open(source, encoding="utf-8", errors="replace").read()
            text = RAW.sub(lambda m: "\n" * m.group(0).count("\n"), text)
            for match in LITERAL.finditer(text):
                value = match.group(1).split("$", 1)[0].rstrip("/")
                if not value or value.startswith("/") or "\\" in value or "://" in value:
                    continue
                if all(part in ("", ".", "..") for part in value.split("/")):
                    continue
                checked += 1
                # As written: "20/.." names a file only if 20 is there.
                if not os.path.exists(os.path.join(wt, top, value)):
                    continue
                rel = os.path.relpath(os.path.normpath(os.path.join(wt, top, value)), wt)
                if rel.startswith(".."):
                    continue
                if "/build/" in f"/{rel}/" or rel == "build":
                    continue
                reads_found += 1
                if not covered(module, rel):
                    at = text.count("\n", 0, match.start()) + 1
                    bad.append(f"not a declared input: {module} {os.path.relpath(source, wt)}:{at} \"{match.group(1)}\" -> {rel}")

for line in bad:
    print(line)
print(f"read check: scanned {', '.join(scanned)}")
print(f"read check: {checked} literals, {reads_found} name a file or folder, {len(bad)} problems")
sys.exit(1 if bad else 0)
