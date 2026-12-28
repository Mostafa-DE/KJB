# KJB for iPhone

The Xcode project spec (`project.yml`, generated on CI by XcodeGen; no `.xcodeproj` is committed), the Swift entry and
the entitlements. The screen is Kotlin: `:shared-ui`'s `MainViewController`, linked as the static `Shared` framework.
Nothing here builds without a Mac: GitHub Actions builds it (`.github/workflows/ios-test.yml` and `ios.yml`), and
lyrify-bench handoff/ios/design.md 10.1 has the pipeline.

`Notify` is the notification extension: iOS runs it for each wake-up, also with KJB closed, and it says in Android's words
what a friend sent, or leaves the server's words. It is Swift alone (iOS gives it 24 MB), so it reads a friend's message by
itself: `NotifyTests/messages.json`, made by `:shared`'s NotifyGoldenTest, holds both readings together. What it needs is one
keychain item KJB keeps for it (`NotifyKeys.kt`), in KJB's own keychain group, which the extension's entitlement names.

A Debug build, as Xcode runs it, has no Huddle: it names a server that does not exist (`project.yml`).

## The icon

`Assets.xcassets/AppIcon.appiconset/AppIcon.png` is the Android app's launcher icon as it ships
(`app/src/main/res/drawable/ic_launcher_background.xml` and `ic_launcher_foreground.xml`): both layers, cropped to the
72 dp a launcher shows, at 1024 by 1024 with no alpha; iOS rounds the corners. It follows the Android icon: when the
owner picks a new one, this file is rendered again from the new drawables.

## The first macOS run

Check in its logs: the test job's post steps saved both caches (setup-gradle's and `~/.konan`; a denied save is only a
warning, so a green run does not prove it), and the build job printed its lowest free memory (A-45).

## Before the owner turns signing on

The sign job runs only when the repository variable `IOS_SIGNING` is `on`, so the steps below come first; without
that gate, GitHub would make an unprotected `testflight` environment on the first run.

1. Protect `main` and `ios/spike`, and the `ios-*` tags.
2. Make the `testflight` environment: the owner as required reviewer, deployment branches `main` and `ios/spike` and
   tags `ios-*`, then its secrets: `ASC_ISSUER_ID`, `ASC_KEY_ID`, `ASC_PRIVATE_KEY`, `IOS_CERT_PRIVATE_KEY` and
   `FIREBASE_IOS_CONFIG`.
3. `iosApp/Package.resolved` pins the Swift packages. For another Firebase version, delete it and commit the one from the
   next build's job summary. With signing on, the build refuses to resolve packages that no committed file pins.
4. Check that the runner's `python3` is still 3.15 (the sign job's hash-pinned wheels are built for it).
5. Set the repository variable `IOS_NONEXEMPT_ENCRYPTION` (and `IOS_EXPORT_COMPLIANCE_CODE` if App Store Connect gave
   one) and, last, `IOS_SIGNING=on`.
