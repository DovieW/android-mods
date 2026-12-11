import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class BluetoothHandoff {
    private static final Set<String> SINKS = Set.of("00001108", "0000110b", "0000111e",
        "0000184e", "00001850", "0000fdf0");
    private static final List<Integer> AUDIO = List.of(1, 2, 21, 22);

    public static void main(String[] args) throws Exception {
        initializeBluetooth();
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Looper.prepareMainLooper();
        Object instance = thread.getMethod("systemMain").invoke(null);
        Context system = (Context) thread.getMethod("getSystemContext").invoke(instance);
        Context shell = system.createPackageContext("com.android.shell", 0);
        new Thread(() -> {
            String result;
            try { result = run(shell, args); }
            catch (Exception failure) { result = "unavailable"; }
            System.out.println("BLUETOOTH_HANDOFF=" + result);
            System.out.flush();
            // The existing Shizuku terminal bridge can drop the last output on fast exit.
            SystemClock.sleep(250);
            System.exit(0);
        }, "handoff").start();
        Looper.loop();
    }

    private static void initializeBluetooth() throws ReflectiveOperationException {
        Class<?> initializer = Class.forName("android.bluetooth.BluetoothFrameworkInitializer");
        if (initializer.getMethod("getBluetoothServiceManager").invoke(null) != null) return;
        Class<?> serviceManager = Class.forName("android.os.BluetoothServiceManager");
        initializer.getMethod("setBluetoothServiceManager", serviceManager)
            .invoke(null, serviceManager.getDeclaredConstructor().newInstance());
    }

    private static String run(Context context, String[] args) throws Exception {
        BluetoothAdapter adapter = context.getSystemService(BluetoothManager.class).getAdapter();
        if (args.length == 1 && args[0].equals("probe")) {
            return context.checkSelfPermission("android.permission.BLUETOOTH_PRIVILEGED") == 0
                && context.checkSelfPermission("android.permission.MODIFY_PHONE_STATE") == 0
                ? "privileged" : "unavailable";
        }
        if (args.length != 2 || !BluetoothAdapter.checkBluetoothAddress(args[1])
                || !Set.of("connect", "release", "paired").contains(args[0])) return "invalid";
        if (adapter == null || !adapter.isEnabled()) return "unavailable";
        BluetoothDevice device = adapter.getBondedDevices().stream()
            .filter(candidate -> candidate.getAddress().equals(args[1])).findFirst().orElse(null);
        if (device == null) return "not_paired";
        if (!audio(device)) return "not_audio";
        if (args[0].equals("paired")) return "paired";

        boolean connect = args[0].equals("connect");
        if (!adapter.isEnabled()) return "unavailable";
        List<BluetoothProfile> proxies = new ArrayList<>();
        for (int id : AUDIO) {
            CountDownLatch ready = new CountDownLatch(1);
            if (adapter.getProfileProxy(context, new BluetoothProfile.ServiceListener() {
                @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    synchronized (proxies) { proxies.add(proxy); }
                    ready.countDown();
                }
                @Override public void onServiceDisconnected(int profile) { }
            }, id)) ready.await(200, TimeUnit.MILLISECONDS);
        }
        if (proxies.isEmpty()) return "unavailable";
        boolean connected = hasState(proxies, device, BluetoothProfile.STATE_CONNECTED);
        boolean connecting = hasState(proxies, device, BluetoothProfile.STATE_CONNECTING);
        if (connect && connected) return "connected";
        if (!connect && !connected && !connecting) return "disconnected";
        try {
            Object result = BluetoothDevice.class.getMethod(connect ? "connect" : "disconnect").invoke(device);
            if (result instanceof Integer && (Integer) result != 0) return "unavailable";
            if (Boolean.FALSE.equals(result)) return "unavailable";
        } catch (NoSuchMethodException | IllegalAccessException failure) {
            return "unavailable";
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof SecurityException) return "unavailable";
            return "unconfirmed";
        }
        for (int i = 0; i < 32; i++) {
            boolean nowConnected = hasState(proxies, device, BluetoothProfile.STATE_CONNECTED);
            boolean pending = hasState(proxies, device, BluetoothProfile.STATE_CONNECTING)
                || hasState(proxies, device, BluetoothProfile.STATE_DISCONNECTING);
            if (connect && nowConnected) return "connected";
            if (!connect && !nowConnected && !pending) return "disconnected";
            SystemClock.sleep(180);
        }
        return "unconfirmed";
    }

    private static boolean hasState(List<BluetoothProfile> profiles, BluetoothDevice device, int state) {
        synchronized (profiles) {
            return profiles.stream().anyMatch(profile -> profile.getConnectionState(device) == state);
        }
    }

    private static boolean audio(BluetoothDevice device) {
        var uuids = device.getUuids();
        if (uuids != null) for (var uuid : uuids) {
            if (SINKS.contains(uuid.toString().substring(0, 8).toLowerCase(Locale.ROOT))) return true;
        }
        BluetoothClass type = device.getBluetoothClass();
        return type != null && Set.of(
            BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES, BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
            BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE, BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO, BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO).contains(type.getDeviceClass());
    }
}
