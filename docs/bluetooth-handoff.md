# Bluetooth audio handoff

The Android Mods listener uses TCP **7335** and binds only to the IPv4 tailnet
address on the phone's VPN interface. Permit the IdeaPad to reach that port in
the tailnet policy. Leave Tasker's existing port and profile in place until
both directions have been verified with the screen locked.

1. Build the shell helper using Android SDK 36 and JDK 17:

   ```sh
   classes=$(mktemp -d)
   android_jar="$ANDROID_HOME/platforms/android-36/android.jar"
   javac --release 11 -cp "$android_jar" -d "$classes" tools/bluetooth-handoff/BluetoothHandoff.java
   "$ANDROID_HOME/build-tools/36.0.0/d8" --lib "$android_jar" --min-api 31 \
     --output /tmp/mods-bluetooth-handoff.jar "$classes"/*.class
   ```

   Install the JAR read-only at `/data/local/tmp/mods-bluetooth-handoff.jar` using
   the verified ADB or Shizuku connection. Install the executable
   `termux-bluetooth-handoff` in Termux's `~/.local/bin`. The helper requires the
   existing authorized `phone-rish` entry point.

2. In Android Mods enable **Bluetooth audio handoff**, grant Nearby devices and
   Termux Run Command, and run **Check privileged bridge**. Start the listener
   from that screen. Provision the token in the IdeaPad's private Instant Connect
   configuration with mode 0600. Use the phone's full MagicDNS name, port 7335,
   and the `android_mods` configuration object. Rotate by replacing the app's
   private token and the IdeaPad's stored copy together.
3. With Tasker's profile still enabled, test both authenticated endpoints and
   compare the physical audio output on both devices. Verify that the phone
   radio stays on for targeted actions. Test a wrong token and a fixture address
   outside the phone's paired inventory. Verify listener reachability from an
   allowed tailnet peer and verify that the LAN address does not accept port 7335.
4. If targeted release is unavailable, enable the optional 30-second pause
   and verify that it restores the radio. The mod leaves system and other apps'
   notifications alone. Disable only the old Tasker handoff profile after the
   new workflow passes.

A response of `not_paired` is based on Android's paired list when the radio is
on. The headset must advertise an audio UUID or a known audio device class.
The listener returns an error if the requested state cannot be verified. A
Shizuku shell bridge permission check alone does not prove Bluetooth profile
control on a given Samsung firmware.
