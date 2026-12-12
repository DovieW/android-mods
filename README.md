# Dovie’s Android Mods

One native Android app for small tools that work with your current keyboard and apps.
Includes cloud dictation, local dictation history, per-app rotation, an adaptive
brightness tile, and optional alerts for the Homelab Termux and Shizuku setup.

[Access inventory](docs/access-inventory.md) lists each mod's Android permissions,
device and service access, and what happens when access is revoked.

## Automation philosophy

Android Mods is the home for Dovie’s phone automations. Build new workflows as
native mods and move the existing Tasker workflows that still matter into the app.
Bring over the behavior we want today, including fixes for unreliable triggers.
Verify each migrated workflow on the phone before retiring its Tasker profile.

## Build

Use JDK 17 and Android SDK 36. For a test APK and the ARM64 size check:

```sh
./gradlew --max-workers=2 :core:test :app:testDebugUnitTest :app:assembleDebug
./gradlew --max-workers=2 -PmodsAbi=arm64-v8a :app:assembleRelease
python3 tools/check-release.py app/build/outputs/apk/release/app-release-unsigned.apk
```

Set `keystore.properties` locally with `storeFile`, `storePassword`, `keyAlias` and
`keyPassword` to use the corresponding release signing identity. Installed
production and debug upgrades must match the existing APK certificate.

Home Wi-Fi Handoff requires a local build with the IdeaPad's full MagicDNS
hostname set as `homeWifiHandoffHost` in a private Gradle property. The build
allows cleartext only for that exact host. The app binds requests to the
Tailscale VPN and only accepts a tailnet IPv4 result for that host. Builds
without the property leave the mod unavailable. The IdeaPad authorizes the
configured Galaxy through its Tailscale peer address. Enable the mod, save the
home Wi-Fi name, and grant Precise Location. Select **Allow all the time** in
Android's location permissions to resume watching after reboot or an app update.

## Add a mod

Put its settings, pure policy, Android adapters, and views together. Register
its stable ID and settings page in the app shell. Shared Android callbacks use
an index of the active subscriptions and own teardown. Use narrow Android
permissions and keep credentials out of portable settings. Add a fixture for
disabled behavior, permission revocation, and lifecycle cleanup. Measure changes
to hot callbacks or app startup. See [Browser Mods' feature admission guide](https://github.com/DovieW/browser-mods/blob/master/docs/feature-admission.md).

## History and migration

History is local. New recordings are kept by default when history and recording
retention are enabled. Existing entries and pinned rows are imported from Dictation
on first history use. History export is separate from portable settings export.

Android Mods derives from [Dictate Keyboard](https://github.com/DevEmperor/DictateKeyboard)
and [FlorisBoard](https://github.com/florisboard/florisboard). Source baseline
`DovieW/android-dictation@26a4a281`, plus the deployed Service Recovery changes.
See [NOTICE](NOTICE) and [LICENSE](LICENSE). The pinned WebRTC VAD AAR is
[android-vad 2.0.10](https://github.com/gkonovalov/android-vad/releases/tag/2.0.10),
SHA-256 `e4e575614772cbe27c711752d90771b594de601a9c52f69cca7b07c7da1f75e7`.

## Performance and device checks

The benchmark app variant uses release optimization and debug signing.
Run `:benchmark:connectedBenchmarkAndroidTest` on a controlled physical device
for cold startup measurements and the startup profile generator. Measure the
recording and foreground interactions independently on the Galaxy. Verify
history search in the Android test fixture. Use the ABI filter for the target
device and keep debug and release size measurements separate.
