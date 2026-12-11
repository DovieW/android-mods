# Dovie’s Android Mods

Android Mods ships as one Android app. Keep application IDs, signing identity,
and Android component names used by grants, tiles, and launcher shortcuts stable.

- Commit and push completed Android Mods changes after the relevant checks.
- Build phone automations in Android Mods. Migrate useful Tasker workflows
  as native mods and verify their behavior on the device.
- Instant Actions must dispatch through supported Android intents, shortcuts, or
  APIs. Actions without a supported integration stay unavailable. Never drive a
  third-party screen with taps, gestures, or accessibility node actions to execute
  an Instant Action. External screen-click exceptions are limited to the verified
  composer Send fallback in Dictation Auto Send and the wireless Start button in
  Shizuku for opt-in Service Recovery. Shizuku recovery never accepts system,
  pairing, or authorization dialogs.
- Put pure policies in the core module or the feature’s own domain code. Android
  adapters own binder, UI, and filesystem calls. Feature internals are private to
  the feature package. Compose native entry points in the app module.
- Build dock and submenu controls with the shared `OverlayDesign`, `OverlayActionRow`,
  `OverlayActionStack`, and `QuickPanel` helpers. Use spaced action groups for buttons;
  compact presentation should keep full-size touch targets.
- Keep Android Mods-owned screens and overlays available to system screenshots.
- Register settings screens by stable mod ID. Index active event subscriptions.
  Disabled features register no recurring work. Hold hardware-key ownership through
  release and cancel active work when the user disables the feature.
- Persist portable settings separately from credentials, grants, clipboard
  contents, recordings, and history. Preserve existing data during upgrades.
- Update [the access inventory](docs/access-inventory.md) in every change that
  adds or changes a mod's access. Include permission and revocation behavior,
  content URI grants, external helpers, account credentials, and outbound data.
- Prove packaged behavior, disable/re-enable, permissions, teardown, and upgrades.
  Measure size using ARM64 release APKs and performance with the benchmark module.
- Before phone work and after a network change, run `~/repos/homelab-infra/services/android-remote/phone-doctor --prefer-adb --json`.
  Use the verified `adb_serial` when the transport is `adb`. Otherwise use the reported fallback.
- For interactive screen work on the Galaxy, start a session with `~/repos/homelab-infra/services/android-remote/phone-control begin`, send each UI step through `phone-control run`, and check `phone-control status` before continuing after a pause. End the session when done. Respect the phone owner's Resume action before sending more input.
  Use `phone-control message` for a short on-device message and `phone-control ask` for a specific permission request. Wait for `approved` before taking that step. Treat `declined` or expiry as permission withheld.
  Inspect the screen with a capture during Phone Control. Android's default UI Automator session can suspend the accessibility service that owns the handoff.
- See the pinned Android skills in .agents/skills/SOURCES.md for platform changes.
