#!/usr/bin/env bash
# build.sh: both versions as app.lyrify.bench, minified as a release is and signed with this job's debug key, to
# old.apk and new.apk in RUNNER_TEMP, and both versions' store tests. Then no build here may name a server. The new tree is
# the current folder, 4.6.0's is old/.
set -euo pipefail
here="$PWD/.github/emulator/update"
# The debug key's folder: this runner's own settings would send Gradle to another.
export ANDROID_USER_HOME="$HOME/.android"
# The bench builds list only Music/KJB test/ and Audiobooks/KJB test/ (SharedWrites.kt), so 4.6.0's made-up songs lie there.
made=app/src/test/java/app/lyrify/backup/BackupFixtures.kt
sed -i 's#song("Music/#&KJB test/#; s#song("Audiobooks/#&KJB test/#; s#setOf("Music/Night Ferry")#setOf("Music/KJB test/Night Ferry")#' old/$made
[ "$(git -C old diff --numstat | cut -f1,2 | tr '\t' ' ')" = "7 7" ] || { echo "not the seven paths of $made"; exit 1; }
cp "$here"/{Fill,Read}460Test.kt old/app/src/test/java/app/lyrify/backup/
cp "$here/Read460Test.kt" app/src/test/java/app/lyrify/backup/
echo "changed in 4.6.0's tree, its tests alone:"; git -C old status --short
[ -z "$(git -C old status --short | grep -v ' app/src/test/')" ] || { echo "more than tests changed"; exit 1; }

# build <tree> <old|new> [options]: one after the other and compiled inside Gradle, as a compiler of its own with both
# variants of KJB in hand ran out of memory, and would stay beside the emulator.
build() {
  local tree=$1 v=$2 task; shift 2
  for task in :app:assembleBenchmarkRelease :app:testsTo; do
    echo "== $v $task  $(date -u +%T)"
    (cd "$tree" && ./gradlew --no-daemon --no-configuration-cache -Pkotlin.compiler.execution.strategy=in-process --init-script "$here/../../gradle/central-mirror.init.gradle.kts" \
      --init-script "$here/tests.init.gradle" -PtestsTo="$RUNNER_TEMP/tests-$v" "$@" $task)
  done
  cp "$tree"/app/build/outputs/apk/benchmarkRelease/*.apk "$RUNNER_TEMP/$v.apk"
}
build old old -PhuddleHost=huddle.invalid -PnoLiveName
build . new
# Robolectric fetches its Android when a first test runs, so one of the new tree's runs here: later there is no network.
mapfile -t options < "$RUNNER_TEMP/tests-new/options"
(cd "$(cat "$RUNNER_TEMP/tests-new/folder")" && "$(cat "$RUNNER_TEMP/tests-new/java")" "${options[@]}" -cp "$(cat "$RUNNER_TEMP/tests-new/classpath")" \
  org.junit.runner.JUnitCore app.lyrify.reading.ShelfStoreTest) > "$RUNNER_TEMP/first-test.txt" 2>&1 || { tail -40 "$RUNNER_TEMP/first-test.txt" | cut -c1-300; exit 1; }
grep '^OK' "$RUNNER_TEMP/first-test.txt"

echo "== the names in both versions' builds"
aapt2=$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | sort -V | tail -1)
for v in old new; do
  tree=.; [ $v = new ] || tree=old
  # The installed build and the store tests' own.
  for type in benchmarkRelease debug; do
    names=$(grep 'HUDDLE_' "$tree/app/build/generated/source/buildConfig/$type/app/lyrify/BuildConfig.java")
    echo "$v $type:"; echo "$names"
    [ "$(grep -c '"huddle.invalid"' <<< "$names")" = 2 ] && [ "$(wc -l <<< "$names")" = 2 ] || { echo "STOPPED: $v $type names a server"; exit 1; }
  done
  hosts=$("$aapt2" dump xmltree --file AndroidManifest.xml "$RUNNER_TEMP/$v.apk" | sed -nE 's/.*:host\([^)]*\)="([^"]*)".*/\1/p' | sort -u)
  echo "$v manifest:" $hosts
  # "media" is Android's own list of songs, content://media.
  [ "$hosts" = $'huddle.invalid\nmedia' ] || { echo "STOPPED: $v's manifest names a server"; exit 1; }
  # And in the code itself, whatever file it came from.
  live=$(unzip -p "$RUNNER_TEMP/$v.apk" 'classes*.dex' | grep -acE 'kjb-huddle\.|huddle\.kjb\.' || true)
  [ "$live" = 0 ] || { echo "STOPPED: a live name in $v's code"; exit 1; }
  "$aapt2" dump badging "$RUNNER_TEMP/$v.apk" | grep -E '^package|^native-code' | cut -c1-120
done
