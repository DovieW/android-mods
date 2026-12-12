# Android Mods access inventory

This inventory describes what each mod can access and when it uses that access.
It is the setup and review reference for Android Mods. Check the actual grant in
Android Settings when troubleshooting. A mod toggle, a manifest declaration, and
an active device grant are separate things. Portable settings preserve feature
preferences. Android grants, selected folder access, pairing keys, API credentials,
recordings, and history are managed separately.

Android separates [runtime and special permissions](https://developer.android.com/guide/topics/permissions/overview),
[permission to post notifications](https://developer.android.com/develop/ui/views/notifications/notification-permission),
and [notification listener access](https://developer.android.com/reference/android/service/notification/NotificationListenerService).
Use Android Mods' permission links where available. For runtime grants, use
**Settings → Apps → Android Mods → Permissions**. For notifications, use the
app's **Notifications** settings, including its channel controls. Accessibility,
media session access, Modify system settings, and Alarms and reminders each have
their own Android settings page. OEM labels can vary.

## Mods and their access

| Mod ID | Required access for its main behavior | Access used by specific options and effect of revocation |
| --- | --- | --- |
| `dictation` | Android Mods **Accessibility** for the hardware shortcut, overlay, editor and selection access, insertion, and Auto Send. **Microphone** for recordings. Internet and a configured transcription provider for cloud recognition. | **Camera** for photo paste. **Photos** for enumerating camera-roll and screenshot images. Use a specific folder grant for an added image folder. Media session access improves foreground playback detection. Failure screenshots use the existing accessibility grant and the opt-in in **History → Logging**. Without Accessibility, the overlay workflow stops. Without Microphone, file transcription and existing history remain available. |
| `instant-actions` | Dictation's recording and accessibility access for voice entry. Internet and the enabled action's configured decision, detail, or answer provider. | Rewrite sends the selected text and instruction to the detail model and replaces the selected text through Accessibility. Screen context can send the source window image to the configured decision/detail provider. Recent text/image history is shared only when those context options are on. Todoist creation uses a Todoist token. Obsidian actions use the selected vault grants. Android and ChatGPT launches use supported intents or app links. Image sharing hands off just the selected image with a temporary read grant. Missing grants, credentials, or handlers limit the affected action. |
| `rotation` | **Accessibility** to identify the current app and **Modify system settings** to change automatic rotation. | Without either grant, per-app rotation rules cannot apply. Disable the mod before removing its write access so it can restore any rotation state it owns. |
| `brightness` | **Modify system settings** to toggle adaptive brightness. Android must add the tile to **Quick Settings** before it can be used there. | Removing the tile removes the shortcut. Revoking Modify system settings prevents the tile from changing brightness mode. |
| `recovery` | Android Mods **Allow notifications** for Termux and Shizuku reminders. Android Mods reads the two service readiness flags from a Termux helper over phone-local loopback. | Automatic Termux start uses **Run commands in Termux**, `allow-external-apps = true` in Termux, and the installed startup helper. Automatic Shizuku start uses Android Mods Accessibility with the phone unlocked and connected to Wi-Fi, plus Shizuku's own wireless debugging setup. The automation can invoke only Shizuku’s Start control and back out of the recovery screens it opened. Manual launch remains available if automatic startup is disabled. While Wi-Fi is connected, Android Mods checks its phone-local readiness signal and applies a retry backoff when startup fails. A silent fallback reminder is cleared when the shell is reachable. A private activity can turn on an already-unlocked display. Recovery does not change lock settings or interact with keyguard. |
| `phone-control` | Android Mods **Accessibility** and an authorized Android shell via ADB or Shizuku `rish`. The app's provider checks shell UID `2000` and `android.permission.DUMP`. | The session controls the handoff overlay, pause/resume, messages, and permission requests. Device commands run through the separate shell transport. Turning the mod off or disconnecting Accessibility disables the in-app handoff. Revoking debugging or Shizuku authorization removes the corresponding shell route. |
| `obsidian` | Add each vault through the Android folder picker. A read grant supports search and opening notes. A write grant enables capture, attachments, new/updated notes, and daily-note writes. | **Vault sync status** also uses Run commands in Termux, its external-app setting, and the installed status helper to read local Git state. Shared attachments are read through their supplied file URIs. Removing a vault removes the grant when another feature no longer needs it. Vault operations stop when Android revokes access to that folder. |
| `bus-reminder` | **Precise location while using the app** to start a user-initiated location foreground service. **Allow notifications** and an enabled **Bus arrival alarm** channel to start and signal an arrival. | Location checks continue during the active trip through that service. The stop or coordinates can be entered directly, or looked up through Android's geocoder. Stop the trip to end location monitoring. If precise location, location services, or the arrival notification is unavailable, the tracking or alarm path is unavailable. The arrival alert uses the alarm notification channel. |
| `clipboard` | Android Mods **Accessibility** for Quick Actions, screenshot tools, and writing to the original editor. Android exposes the current clip while the dock has focus. Quick Image Paste uses existing media access or a photo-picker grant. | Saved text and images stay on-device with configurable expiry and confirmed clearing in settings. Android screenshots and screen sharing can include visible Quick Actions content. Per-app expiry uses the app where Clipboard was opened. Clips marked sensitive by Android are skipped. Dictated search uses the configured dictation provider only when requested. OCR sends the selected image or crop and any configured instructions to the OCR provider only after tapping Extract text. Disabling Accessibility removes the dock and its editor/screenshot integrations. |
| `remote-send` | Internet, a paired Desktop Mods receiver, and an accepted destination. The direct route uses a reachable Tailnet receiver. Relay mode uses the paired relay and receiver. | A file send reads only the chosen or shared content URIs. Clipboard send reads the current clip when requested. Dictate uses Dictation's Accessibility, microphone and provider. Progress uses app notifications. An Android foreground data-sync service can continue a user-started send if the system declines the transfer job. Save requires a folder approved on the receiver. Paste uses the receiver's interactive desktop session and OS support. Remove the device pairing to prevent future transfers. A diagnostic ZIP uses the same transfer and contains a run's delivery events plus an optional saved screenshot. |
| `flashlight` | **Camera** to observe and switch off the rear torch. | **Alarms and reminders** is optional for exact timing when Android idles. With the grant off, the app uses an in-process timer and an inexact Android alarm, which can fire later. The camera app can temporarily own the torch. |
| `headphones` | Android 13+ audio routing APIs and the app's install-time audio settings permission to mute/unmute the media stream it controls. | **Nearby devices** (`BLUETOOTH_CONNECT`) identifies classic Bluetooth headsets. Wired, USB and recognized BLE headset routes use audio-device types. Without the grant, classic Bluetooth may be treated as an unknown/other output rather than a headset. |
| `bluetooth-handoff` | **Nearby devices** to find paired audio devices and verify connection state. **Termux Run Command** invokes the fixed phone bridge for targeted operations. | The private listener requires a token and binds to the Tailscale VPN. Turn off the mod to stop accepting requests. The optional radio pause is off by default. |
| `smart-dnd` | **Do Not Disturb access** to observe the interruption filter. **Modify system settings** to switch off vibration and touch feedback while DND is on. | On Samsung devices that restrict writes to system vibration intensity, keyboard vibration, and gesture feedback, the optional fixed Termux helper uses the existing Shizuku shell. Prior values are kept locally and restored when DND ends or the mod is disabled. Restore the required access and reopen the mod to retry a failed restoration. Android can still permit accessibility and privileged system vibrations. |
| `home-wifi-handoff` | Android 12+, **Precise Location** and the system Location switch for reading the connected Wi-Fi name. A foreground location service watches while the mod is enabled. **Allow all the time** lets it start again after boot or an app update while the app is closed. | Only a matching home network triggers an empty request to the configured laptop on the Tailscale VPN. The Wi-Fi name is compared locally. The laptop authorizes the phone by its Tailscale peer address. Disabling the mod stops watching and cancels pending sends. Revoking Location access or turning Location off prevents sends. |

## Access shared by more than one mod

- **Accessibility** can retrieve view trees, filter hardware key events,
  display the app's accessibility overlays, interact with editors and capture
  windows. The app uses this for enabled features, including optional
  window screenshots. Screenshot capture uses Android's window screenshot API
  on supported versions. **History → Logging** controls local failure captures.
  **Instant Actions** context options separately control provider uploads.
- **Android Mods media session access** is the Android notification-listener
  grant for **Dovie’s Android Mods**. It authorizes querying active media
  sessions and checking playback for the foreground package. The implementation
  uses listener connection callbacks and reads media playback state. For apps
  with detectable in-app playback controls, the accessibility fallback can still
  handle some voice-note and video cases when the media-session grant is off.
- **Notification posting** is a per-app ability with app-specific channels.
  Android Mods uses it for recovery, bus reminders, and Remote Send progress.
  APK install alerts from **Termux:API** use Termux:API's own posting setting and
  **Updates** channel. Termux:API's separate notification-listener grant lets it
  inspect notifications from other apps. Update delivery only needs posting.
- **Scoped files and folders** use [Android's document picker](https://developer.android.com/training/data-storage/shared/documents-files)
  or a URI from the app supplying a share. Obsidian vaults and added image
  folders retain certain grants across restarts until disconnected or revoked.
  History exports, diagnostics, recordings, photos, and selected images that
  leave the app use a narrow file-provider grant or a user-picked destination.
  Delete retained data in the corresponding history or clipboard view when you
  want to remove an app-local copy.
- **Provider credentials and transfers** live in private app storage protected
  by Android Keystore where used. Removing a configured credential or pairing
  stops future access to that service. Audio goes to the chosen transcription
  endpoint. Text, and optional context, go to the configured action or cleanup
  provider. Todoist receives task details; ChatGPT receives an explicit draft or
  shared attachment. [Remote Send](remote-send-v1.md) encrypts content for the
  paired receiver. Diagnostics include only the selected run and its chosen
  screenshot, with speech, audio, and API request bodies excluded.
- **App visibility** is scoped in the manifest to launcher activities and the
  Termux, Shizuku, and ChatGPT packages. This supports app/rule selection,
  recovery, and action launches. Screen/app state for the active editor, app
  rotation, and some playback heuristics comes from Accessibility.
- **Remote Send invitations** can open a browser-facing pairing confirmation.
  Android Mods validates the invitation and shows the receiver address before
  contacting it. The manual pairing dialog reads one clipboard item only when
  you tap **Paste and pair**.

## Manifest permissions and component boundaries

The first column tracks the exact manifest permission or the app-scoped name
generated by AndroidX. Component caller permissions are identified separately
from grants requested by Android Mods. References are the
[app manifest](../app/src/main/AndroidManifest.xml) and
[accessibility service configuration](../app/src/main/res/xml/accessibility_service.xml).

| Permission | Type and scope |
| --- | --- |
| `android.permission.INTERNET` | Install-time network access for providers, Remote Send, local recovery health, and the Home Wi-Fi Handoff receiver on the laptop. |
| `android.permission.ACCESS_NETWORK_STATE` | Install-time network availability and Wi-Fi transport checks for recovery. |
| `android.permission.RECORD_AUDIO` | Runtime microphone permission for Dictation and voice replies. |
| `android.permission.CAMERA` | Runtime camera permission for photo paste and torch control. |
| `android.permission.READ_MEDIA_IMAGES` | Runtime photo access for Android 13+ screenshot and camera-roll sources. The effective library is governed by the system grant. |
| `android.permission.READ_EXTERNAL_STORAGE` | Legacy runtime media access, capped at Android 12L (API 32). |
| `android.permission.ACCESS_FINE_LOCATION` | Runtime precise location for an active bus trip and permission to read the connected SSID for Home Wi-Fi Handoff. |
| `android.permission.ACCESS_BACKGROUND_LOCATION` | Optional Android settings grant used by Home Wi-Fi Handoff to start its watcher from the boot and app-update broadcasts. |
| `android.permission.ACCESS_COARSE_LOCATION` | Runtime approximate location requested alongside fine location for Android's location chooser. Bus trip start checks the precise grant. |
| `android.permission.BLUETOOTH_CONNECT` | Runtime Nearby devices permission for classification of known classic Bluetooth audio outputs. |
| `android.permission.POST_NOTIFICATIONS` | Runtime posting grant on Android 13+ for Android Mods channels. |
| `android.permission.WRITE_SETTINGS` | Special **Modify system settings** grant for rotation, adaptive brightness, and Smart DND. |
| `android.permission.ACCESS_NOTIFICATION_POLICY` | Allows the special **Do Not Disturb access** grant. Smart DND uses it to observe DND transitions. |
| `android.permission.SCHEDULE_EXACT_ALARM` | Special **Alarms and reminders** grant for precise flashlight timeout. |
| `com.termux.permission.RUN_COMMAND` | Runtime grant from Termux to Android Mods for Service Recovery, vault status, and Smart DND's Samsung helper. Termux also has its `allow-external-apps` configuration. |
| `android.permission.MODIFY_AUDIO_SETTINGS` | Install-time audio settings for volume handling and Headphones-only media. |
| `android.permission.VIBRATE` | Install-time vibration capability for alert channels. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Install-time permission for Service Recovery and Home Wi-Fi Handoff boot receivers. |
| `android.permission.FOREGROUND_SERVICE` | Install-time foreground service baseline. |
| `android.permission.FOREGROUND_SERVICE_MICROPHONE` | Foreground recording service type, paired with Microphone permission. |
| `android.permission.FOREGROUND_SERVICE_CAMERA` | Foreground camera service type, paired with Camera permission. |
| `android.permission.FOREGROUND_SERVICE_LOCATION` | Foreground location service type for an active bus trip or Home Wi-Fi Handoff monitoring. |
| `android.permission.FOREGROUND_SERVICE_DATA_SYNC` | Foreground transfer fallback on Android versions without user-initiated data transfer jobs. |
| `android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE` | Foreground listener for Bluetooth audio handoff. |
| `android.permission.RUN_USER_INITIATED_JOBS` | Install-time permission for user-initiated Remote Send jobs on Android 14+. |
| `${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | AndroidX-generated signature permission that protects non-exported dynamic receivers on compatible older Android versions. |
| `android.permission.BIND_ACCESSIBILITY_SERVICE` | System caller permission on the Android Mods accessibility service. Android grants the user-facing Accessibility access separately. |
| `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE` | System caller permission on the Android Mods media session listener. Android grants the user-facing listener access separately. |
| `android.permission.BIND_QUICK_SETTINGS_TILE` | System caller permission on the adaptive brightness tile. |
| `android.permission.BIND_JOB_SERVICE` | System caller permission declared on the recovery, clipboard expiry, and Remote Send job services. |
| `android.permission.DUMP` | Caller permission on the Phone Control provider. The provider also enforces the shell UID. |

## Keep this inventory current

For every mod or access change, update the rows here in the same change. Record
the feature, the granting app or system screen, whether it is required or
optional, what data or control it exposes, what leaves the device, and what
happens on denial or revocation. Include new provider credentials, URI grants,
desktop/relay pairings, and external helper privileges even if none adds an
Android manifest permission. Keep device-specific approval and current grant
state in the private phone runbook. Avoid including keys or raw device dumps.

### Bluetooth audio handoff

Bluetooth audio handoff uses Nearby devices to read the paired list and verify radio
state. A non-exported connected-device foreground service binds TCP 7335 to the
phone's IPv4 tailnet interface and requires a local private bearer token.
The Termux Run Command grant lets a fixed bridge call the authorized Shizuku
shell helper with a validated paired Bluetooth address. No access token, device
address, or clipboard data is written to diagnostic logs. Disable the mod to
stop accepting requests. A pending radio restoration may keep the service active
until the radio is restored. Revoke Termux and Nearby devices access in Android
Settings after completing any pending restoration. See [setup](bluetooth-handoff.md).
