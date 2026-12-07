---
name: android-mods-development
description: Develop and verify native mods in the Dovie’s Android Mods checkout. Use for integrating feature settings, Android event handlers, permissions, device smoke tests, or APK packaging in this app.
---

# Android Mods development

## Find the integration point

- Start at `ModsHomeScreen.kt`, `Routes.kt`, and `AppPrefs.kt` under the app's Kotlin source tree. Preserve existing setting keys and shortcut entry points. Feature-specific settings and policy live beside the feature.
- Use the existing JetPref model so portable settings flow through file backup and restore. Resolve special Android grants and other device state at runtime, including after a restore. Keep preferences separate from that state.
- Keep platform callbacks at their owning service or activity. Put decision logic where tests can feed in events and expected state without starting Android. Use app-scoped registrations only when they are necessary for a mod's enabled behavior.
- Treat volume-key dispatch, accessibility callbacks, and app startup as hot paths. Check the enabled policy before querying the platform. Acquire screen nodes only for the current action. Keep notification bodies, clipboard contents, and audio out of diagnostics unless the user specifically requests them.
- For UI performance or permission and exported-component changes, use the relevant pinned Android skill listed in [SOURCES.md](../SOURCES.md). Apply its checks to the changed surfaces.

## Build and check

- Use the existing JDK 17 and Android SDK 36 toolchain. The README documents provisioning the vendored native dependencies. Add `-PdictationAbi=arm64-v8a` for the Galaxy or `-PdictationAbi=x86_64` for a matching emulator. The default covers all supported ABIs.
- On a memory-constrained workstation, run one Gradle invocation at a time with `--max-workers=2 --no-parallel`. A clean compile or R8 can use several GiB. Keep build, signature verification, and device validation distinct in reports.
- Use the test cases for changes in observable policy or lifecycle. For on-device work, enumerate transports and select the exact serial with `adb -s`. Use the verified full MagicDNS hostname for network devices. If the port is stale, the project's existing Android remote access setup may provide a separate Android shell.
- Smoke test from the real launcher, settings, tile, or hardware entry point. Exercise disabled behavior, a missing permission, and cancellation when they affect the change. Verify the package name, version code, ABI, and signing certificate when publishing or upgrading a release.
- Read [Tasker export](references/tasker-export.md) when the user asks to capture Tasker projects or use them to identify mod candidates.
