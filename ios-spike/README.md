# iPhone spike (i0)

The throwaway spike of lyrify-bench handoff/ios/design.md 4.1, on the `ios/spike` branch only; it never merges into
`main`. GitHub Actions builds it (`.github/workflows/ios-test.yml` and `ios.yml`); nothing here builds without a Mac.

## Phone round notes

The app writes every result to its report: "Copy report", or Files > On My iPhone > KJB spike > report.txt.

### Heard time

The iPhone and an Android phone play the same click track (a 5 ms 1 kHz burst every half second) from one server time,
and a third device records both. Both phones start at the next whole 30 s of the Huddle server's clock, at least 3 s
away, and each writes once a second the place in the track it heard and the server time it heard it at. The recording
then shows whether the iPhone's heard place is right (within 20 ms, or a per-route offset brings it there).

CI builds no Android, so before the first round the two Android tests on this branch (ClickTrackTest and
GoldenVectorsTest) must compile: `./gradlew :app:compileDebugAndroidTestKotlin`.

Once, on a computer with the Android phone plugged in, from the repo on this branch:

```
./gradlew :app:installDebug :app:installDebugAndroidTest
```

Each round (speaker, wired, AirPods, a cheap Bluetooth headset; speed 1.0, then 1.04):

1. Put the phones side by side and the recording device about 1 m in front of both, and start the recording.
2. On the iPhone, pick the speed, then tap "Click track on server time". The report says when it is scheduled, and
   its heard lines run from the start to the end of the track.
3. Within the next few seconds, start the Android half (it plays at 1.0 every round):
   ```
   adb shell am instrument -w -e class app.lyrify.huddle.ClickTrackTest app.lyrify.debug.test/androidx.test.runner.AndroidJUnitRunner
   ```
4. After the minute, stop the recording. Copy the iPhone's report, and get the Android's:
   ```
   adb pull /sdcard/Android/data/app.lyrify.debug/files/ClickTrack.txt
   ```
5. Both files must name the same start ("scheduled at server ... ms"). If they don't, run the round again.

How to read it: the Android lines map the recording to server time (its heard place comes from Android's own audio
timestamps). On that time line, each iPhone click in the recording must sound where the iPhone's own lines put it.
If the speaker and the wired route both miss by about the IO buffer the report logs for that route, in the same
direction, the render's host time is already the output time: drop `IOBufferDuration` from `heardAt` (Engine.kt) and
from design.md 6.2b's formula (A-41) rather than adding per-route offsets.

### Recorded, not run

- Member HEREs every HERE_MS: the spike sends only a `clock` frame every 15 s, to see the socket stay open.
- Rule D's hand-over after a long call: the spike records the background time left and `shouldResume`, which set
  ACK_WAIT_MS and TASK_SPARE_MS.

## Golden vectors

- `JvmVectors.kt` comes from `tools/GoldenVectors.java`, a port of HuddleCrypto and FileSeal at 59b2f230:
  `java tools/GoldenVectors.java > spike/src/iosMain/kotlin/app/lyrify/spike/JvmVectors.kt` (JDK 21).
- The Android set comes from today's HuddleCrypto and FileSeal on a phone. With the debug app and its tests installed:
  `adb shell am instrument -w -e class app.lyrify.huddle.GoldenVectorsTest app.lyrify.debug.test/androidx.test.runner.AndroidJUnitRunner`,
  then `adb pull /sdcard/Android/data/app.lyrify.debug/files/AndroidVectors.kt spike/src/iosMain/kotlin/app/lyrify/spike/`,
  and add `ANDROID_VECTORS` to `GOLDEN_SETS` in its own commit.
- A 4.4 backup is not a vector set. A backup is PBKDF2 plus HuddleCrypto's `open` with a format AAD over a JSON section
  (HuddleStore.kt), so the PBKDF2 and AES-GCM lines of the Android set cover its primitives. A real 4.4 backup file is
  checked when the backup reader is ported, not in this spike.

## Before the owner turns signing on

1. Protect `ios/spike`.
2. Make the `testflight` environment: the owner as required reviewer, deployment branches `main` and `ios/spike` and
   tags `ios-*`, then its secrets.
3. Commit `iosApp/Package.resolved` from the first build's job summary. With signing on, the build refuses to resolve
   packages that no committed file pins.
4. Check that the runner's `python3` is still 3.15 (the sign job's hash-pinned wheels are built for it).
5. Set the repository variables `IOS_NONEXEMPT_ENCRYPTION` and, last, `IOS_SIGNING=on`.
