#!/usr/bin/env bash
# build.sh [dev]: both versions as app.lyrify.bench, minified as a release is and signed with this job's debug key, to
# old.apk and new.apk in RUNNER_TEMP, and both versions' store tests. With dev as KJB dev (app.lyrify.debug), and its device
# tests to old-test.apk and new-test.apk. Then no build here may name a server. The new tree is the current folder, 4.6.0's
# is old/.
set -euo pipefail
types=(benchmarkRelease debug); id=app.lyrify.bench; apps=(:app:assembleBenchmarkRelease)
if [ "${1:-}" = dev ]; then types=(debug); id=app.lyrify.debug; apps=(:app:assembleDebug :app:assembleDebugAndroidTest); fi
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
  for task in "${apps[@]}" :app:testsTo; do
    echo "== $v $task  $(date -u +%T)"
    (cd "$tree" && ./gradlew --no-daemon --no-configuration-cache -Pkotlin.compiler.execution.strategy=in-process --init-script "$here/../../gradle/central-mirror.init.gradle.kts" \
      --init-script "$here/tests.init.gradle" -PtestsTo="$RUNNER_TEMP/tests-$v" "$@" $task)
  done
  cp "$tree"/app/build/outputs/apk/${types[0]}/*.apk "$RUNNER_TEMP/$v.apk"
  [ $id != app.lyrify.debug ] || cp "$tree"/app/build/outputs/apk/androidTest/debug/*.apk "$RUNNER_TEMP/$v-test.apk"
}
build old old -PhuddleHost=huddle.invalid -PnoLiveName
build . new

echo "== the names in both versions' builds"
aapt2=$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | sort -V | tail -1)
for v in old new; do
  tree=.; [ $v = new ] || tree=old
  # The installed build and the store tests' own.
  for type in "${types[@]}"; do
    names=$(grep 'HUDDLE_' "$tree/app/build/generated/source/buildConfig/$type/app/lyrify/BuildConfig.java")
    echo "$v $type:"; echo "$names"
    [ "$(grep -c '"huddle.invalid"' <<< "$names")" = 2 ] && [ "$(wc -l <<< "$names")" = 2 ] || { echo "STOPPED: $v $type names a server"; exit 1; }
  done
  hosts=$("$aapt2" dump xmltree --file AndroidManifest.xml "$RUNNER_TEMP/$v.apk" | sed -nE 's/.*:host\([^)]*\)="([^"]*)".*/\1/p' | sort -u)
  echo "$v manifest:" $hosts
  # "media" is Android's own list of songs, content://media.
  [ "$hosts" = $'huddle.invalid\nmedia' ] || { echo "STOPPED: $v's manifest names a server"; exit 1; }
  # And in the code itself, whatever file it came from.
  # The same search must find the name that is there, or a 0 below would say nothing.
  there=$(unzip -p "$RUNNER_TEMP/$v.apk" 'classes*.dex' | grep -acE 'huddle\.invalid' || true)
  [ "$there" -gt 0 ] || { echo "STOPPED: $v's code can't be searched"; exit 1; }
  live=$(unzip -p "$RUNNER_TEMP/$v.apk" 'classes*.dex' | grep -acE 'kjb-huddle\.|huddle\.kjb\.' || true)
  [ "$live" = 0 ] || { echo "STOPPED: a live name in $v's code"; exit 1; }
  "$aapt2" dump badging "$RUNNER_TEMP/$v.apk" | grep -E '^package|^native-code' | cut -c1-120 | tee "$RUNNER_TEMP/$v.txt"
done
grep -q "name='$id' versionCode='26' versionName='4.6.0" "$RUNNER_TEMP/old.txt" || { echo "STOPPED: old is not 4.6.0"; exit 1; }
grep -q "name='$id' versionCode='27' versionName='4.7.0" "$RUNNER_TEMP/new.txt" || { echo "STOPPED: new is no higher version"; exit 1; }

echo "== the store tests, with a network and without"
"$here/first.sh"
