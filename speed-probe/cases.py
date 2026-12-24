import glob, os, subprocess, sys, xml.etree.ElementTree as ET
bad = []
for module in ("shared", "shared-ui"):
    ran = []
    for file in sorted(glob.glob(f"{module}/build/test-results/iosSimulatorArm64*Test/*.xml")):
        for case in ET.parse(file).getroot().iter("testcase"):
            result = "FAILED" if case.find("failure") is not None or case.find("error") is not None else "skipped" if case.find("skipped") is not None else "passed"
            run, name = case.get("classname").split(".", 1)
            print(f"{result}  {case.get('classname')} > {case.get('name')}  {case.get('time')} s")
            ran.append(f"{name}.{case.get('name').removesuffix('[iosSimulatorArm64]')}")
    binary = f"{module}/build/bin/iosSimulatorArm64/debugTest/test.kexe"
    if not os.path.exists(binary):
        bad.append(f"{module}: no test binary")
        continue
    listed, suite = [], ""
    for line in subprocess.run(["xcrun", "simctl", "spawn", "--standalone", os.environ["SIMULATOR"], os.path.abspath(binary), "--", "--ktest_list_tests"], check=True, capture_output=True, text=True).stdout.splitlines():
        if line.startswith("  "):
            listed.append(suite + line[2:])
        else:
            suite = line
    print(f"{module}: {len(ran)} tests ran, the binary has {len(listed)}")
    if not listed or sorted(ran) != sorted(listed):
        bad.append(f"{module}: not run: {sorted(set(listed) - set(ran))[:20]}, not in the binary: {sorted(set(ran) - set(listed))[:20]}, {len(ran) - len(set(ran))} ran twice")
if bad:
    sys.exit("\n".join(bad))
