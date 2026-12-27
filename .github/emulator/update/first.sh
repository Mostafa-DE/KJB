#!/usr/bin/env bash
# first.sh: one store test of each version, started as the check starts them. With a network once, as Robolectric fetches
# its Android then; and by offline.sh before the emulator starts, so that something missing there ends the job early.
set -euo pipefail
for v in old new; do
  t="$RUNNER_TEMP/tests-$v"
  mapfile -t options < "$t/options"
  (cd "$(cat "$t/folder")" && timeout 300 "$(cat "$t/java")" -Xmx1500m "${options[@]}" -cp "$(cat "$t/classpath")" \
    org.junit.runner.JUnitCore app.lyrify.reading.ShelfStoreTest) > "$t/first.txt" 2>&1 || { tail -40 "$t/first.txt" | cut -c1-300; echo "RED: the $v version's store test can't run"; exit 1; }
  echo "$v version's stores run: $(grep '^OK' "$t/first.txt")"
done
