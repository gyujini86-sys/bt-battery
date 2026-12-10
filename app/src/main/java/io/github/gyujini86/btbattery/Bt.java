package io.github.gyujini86.btbattery;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** 블루투스 기기 목록과 배터리 잔량을 읽는 곳. */
@SuppressLint("MissingPermission")
final class Bt {
    static final String ACTION_BATTERY = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED";
    static final String EXTRA_BATTERY = "android.bluetooth.device.extra.BATTERY_LEVEL";

    static final int KIND_AUTO = 0, KIND_KEYBOARD = 1, KIND_MOUSE = 2, KIND_OTHER = 3;
    static final int LOW = 20;

    private static final UUID BATTERY_SERVICE = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb");
    private static final UUID BATTERY_LEVEL = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb");
    private static final UUID BATTERY_LEVEL_STATUS = UUID.fromString("00002bed-0000-1000-8000-00805f9b34fb");
    private static final UUID BATTERY_POWER_STATE = UUID.fromString("00002a1a-0000-1000-8000-00805f9b34fb");
    private static final long CHARGE_HOLD = 45 * 60 * 1000L;
    private static final long GATT_MIN_INTERVAL = 10 * 60 * 1000L;
    private static final long GATT_TIMEOUT = 8000L;

    static final class Dev {
        String addr;
        String name;
        int kind;          // KIND_KEYBOARD / KIND_MOUSE / KIND_OTHER (자동 판별 결과 포함)
        boolean connected;
        boolean shown;
        int level = -1;    // 0~100, 모르면 -1
        long ts;           // 잔량을 확인한 시각
        String src = "";   // system / gatt / broadcast
        boolean charging;
        boolean chargingGuessed; // 기기가 직접 알려 준 게 아니라 잔량이 오르는 걸 보고 판단
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final StringBuilder DIAG = new StringBuilder();
    private static boolean busy;
    private static final List<Runnable> waiters = new ArrayList<>();

    private Bt() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("bt", Context.MODE_PRIVATE);
    }

    static boolean hasPermission(Context c) {
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    static BluetoothAdapter adapter(Context c) {
        BluetoothManager m = c.getSystemService(BluetoothManager.class);
        return m == null ? null : m.getAdapter();
    }

    static synchronized void log(String s) {
        if (DIAG.length() > 12000) DIAG.delete(0, 4000);
        DIAG.append(new java.text.SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new java.util.Date()))
                .append(' ').append(s).append('\n');
    }

    static synchronized String diagLog() {
        return DIAG.toString();
    }

    // ---- 시스템이 알고 있는 값 (숨은 API, 실패하면 다른 방법으로 넘어감) ----

    static int sysLevel(BluetoothDevice d) {
        try {
            Object r = BluetoothDevice.class.getMethod("getBatteryLevel").invoke(d);
            return r instanceof Integer ? (Integer) r : -1;
        } catch (Throwable t) {
            return -2;
        }
    }

    /** null 이면 시스템에 물어볼 수 없었다는 뜻. */
    static Boolean sysConnected(BluetoothDevice d) {
        try {
            Object r = BluetoothDevice.class.getMethod("isConnected").invoke(d);
            return r instanceof Boolean ? (Boolean) r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Set<String> gattConnected(Context c) {
        Set<String> out = new HashSet<>();
        try {
            BluetoothManager m = c.getSystemService(BluetoothManager.class);
            if (m != null) {
                for (BluetoothDevice d : m.getConnectedDevices(BluetoothProfile.GATT)) out.add(d.getAddress());
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static String nameOf(BluetoothDevice d) {
        String n = null;
        try {
            n = d.getAlias();
        } catch (Throwable ignored) {
        }
        if (n == null || n.isEmpty()) {
            try {
                n = d.getName();
            } catch (Throwable ignored) {
            }
        }
        return (n == null || n.isEmpty()) ? d.getAddress() : n;
    }

    private static int majorClass(BluetoothDevice d) {
        try {
            BluetoothClass bc = d.getBluetoothClass();
            return bc == null ? -1 : bc.getMajorDeviceClass();
        } catch (Throwable t) {
            return -1;
        }
    }

    static int autoKind(BluetoothDevice d, String name) {
        try {
            BluetoothClass bc = d.getBluetoothClass();
            if (bc != null && bc.getMajorDeviceClass() == BluetoothClass.Device.Major.PERIPHERAL) {
                int sub = bc.getDeviceClass() & 0xC0;
                if (sub == 0x40) return KIND_KEYBOARD;
                if (sub == 0x80) return KIND_MOUSE;
            }
        } catch (Throwable ignored) {
        }
        String n = name.toLowerCase(Locale.ROOT);
        String[] mouse = {"mouse", "anywhere", "mx master", "mx vertical", "ergo", "trackball", "마우스"};
        String[] kb = {"keyboard", "keys", "kbd", " kb", "office", "master", "gk", "k3", "k8", "키보드", "오피스"};
        for (String s : mouse) if (n.contains(s)) return KIND_MOUSE;
        for (String s : kb) if (n.contains(s)) return KIND_KEYBOARD;
        return KIND_OTHER;
    }

    /** 이어폰·폰·PC·워치는 기본으로 숨긴다. 앱에서 켤 수 있다. */
    private static boolean defaultShown(BluetoothDevice d, int kind) {
        if (kind == KIND_KEYBOARD || kind == KIND_MOUSE) return true;
        int major = majorClass(d);
        return !(major == BluetoothClass.Device.Major.AUDIO_VIDEO
                || major == BluetoothClass.Device.Major.PHONE
                || major == BluetoothClass.Device.Major.COMPUTER
                || major == BluetoothClass.Device.Major.WEARABLE);
    }

    // ---- 현재 상태 한 번에 읽기 ----

    static List<Dev> snapshot(Context c) {
        List<Dev> out = new ArrayList<>();
        if (!hasPermission(c)) return out;
        BluetoothAdapter a = adapter(c);
        if (a == null || !a.isEnabled()) return out;
        SharedPreferences p = prefs(c);
        Set<String> le = gattConnected(c);
        Set<BluetoothDevice> bonded;
        try {
            bonded = a.getBondedDevices();
        } catch (Throwable t) {
            log("목록 읽기 실패: " + t);
            return out;
        }
        if (bonded == null) return out;
        for (BluetoothDevice d : bonded) {
            Dev v = new Dev();
            v.addr = d.getAddress();
            v.name = nameOf(d);
            int userKind = p.getInt("kind_" + v.addr, KIND_AUTO);
            v.kind = userKind == KIND_AUTO ? autoKind(d, v.name) : userKind;
            Boolean sc = sysConnected(d);
            v.connected = sc != null ? sc : (le.contains(v.addr) || p.getBoolean("conn_" + v.addr, false));
            v.shown = p.contains("show_" + v.addr) ? p.getBoolean("show_" + v.addr, true) : defaultShown(d, v.kind);
            int sys = sysLevel(d);
            if (sys >= 0 && sys <= 100) {
                v.level = sys;
                v.ts = System.currentTimeMillis();
                v.src = "system";
                if (v.connected) track(c, v.addr, sys);
            } else if (p.contains("lv_" + v.addr)) {
                v.level = p.getInt("lv_" + v.addr, -1);
                v.ts = p.getLong("ts_" + v.addr, 0);
                v.src = p.getString("src_" + v.addr, "");
            }
            if (v.connected && v.level >= 0) {
                String cap = p.getString("chgcap_" + v.addr, "");
                if ("yes".equals(cap)) {
                    v.charging = p.getBoolean("chg_" + v.addr, false);
                } else {
                    v.charging = p.getBoolean("hchg_" + v.addr, false);
                    v.chargingGuessed = v.charging;
                }
            }
            out.add(v);
        }
        Collections.sort(out, (x, y) -> {
            if (x.connected != y.connected) return x.connected ? -1 : 1;
            if (x.kind != y.kind) return Integer.compare(x.kind, y.kind);
            return x.name.compareToIgnoreCase(y.name);
        });
        return out;
    }

    /**
     * 잔량이 오르는지 지켜본다. 키보드·마우스 대부분은 충전 여부를 블루투스로 알려 주지 않아서,
     * 가장 낮았던 값보다 2% 이상 오르면 충전 중으로 본다.
     */
    static void track(Context c, String addr, int level) {
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        int last = p.getInt("last_" + addr, -1);
        int base = p.getInt("base_" + addr, -1);
        boolean chg = p.getBoolean("hchg_" + addr, false);
        long ts = p.getLong("hts_" + addr, 0);
        if (last < 0 || base < 0) {
            base = level;
            chg = false;
        } else if (level < last) {
            base = level;
            chg = false;
        } else if (level > last && level >= base + 2) {
            chg = true;
            ts = now;
        } else if (chg && now - ts > CHARGE_HOLD) {
            chg = false;
            base = level;
        }
        if (level == last && base == p.getInt("base_" + addr, -1) && chg == p.getBoolean("hchg_" + addr, false)) return;
        p.edit().putInt("last_" + addr, level).putInt("base_" + addr, base)
                .putBoolean("hchg_" + addr, chg).putLong("hts_" + addr, ts).apply();
    }

    static void onDisconnected(Context c, String addr) {
        prefs(c).edit().remove("last_" + addr).remove("base_" + addr).remove("hchg_" + addr)
                .remove("chg_" + addr).apply();
    }

    static void store(Context c, String addr, int level, String src) {
        if (level < 0 || level > 100) return;
        track(c, addr, level);
        prefs(c).edit()
                .putInt("lv_" + addr, level)
                .putLong("ts_" + addr, System.currentTimeMillis())
                .putString("src_" + addr, src)
                .apply();
    }

    // ---- 시스템이 값을 안 줄 때: 기기의 배터리 서비스(BLE)를 직접 읽는다 ----

    /** 시스템이 잔량을 모르는 연결 기기만 골라 차례로 읽고, 끝나면 done 을 부른다. */
    static void readMissing(Context ctx, boolean force, Runnable done) {
        final Context c = ctx.getApplicationContext();
        MAIN.post(() -> {
            if (done != null) waiters.add(done);
            if (busy) return;
            if (!hasPermission(c)) {
                finishAll();
                return;
            }
            BluetoothAdapter a = adapter(c);
            if (a == null || !a.isEnabled()) {
                finishAll();
                return;
            }
            List<BluetoothDevice> todo = new ArrayList<>();
            SharedPreferences p = prefs(c);
            long now = System.currentTimeMillis();
            for (Dev v : snapshot(c)) {
                if (!v.connected || !v.shown) continue;
                // 시스템이 잔량을 주는 기기라도, 충전 상태를 알려 주는지 확인될 때까지는 직접 읽어 본다
                if ("system".equals(v.src) && "no".equals(p.getString("chgcap_" + v.addr, ""))) continue;
                if (!force && now - p.getLong("try_" + v.addr, 0) < GATT_MIN_INTERVAL) continue;
                try {
                    BluetoothDevice d = a.getRemoteDevice(v.addr);
                    if (d.getType() == BluetoothDevice.DEVICE_TYPE_CLASSIC) {
                        log(v.name + ": 클래식 블루투스라 직접 읽기 불가");
                        p.edit().putString("chgcap_" + v.addr, "no").apply();
                        continue;
                    }
                    todo.add(d);
                } catch (Throwable t) {
                    log(v.name + ": " + t);
                }
            }
            if (todo.isEmpty()) {
                finishAll();
                return;
            }
            busy = true;
            readNext(c, todo, 0);
        });
    }

    private static void finishAll() {
        busy = false;
        List<Runnable> copy = new ArrayList<>(waiters);
        waiters.clear();
        for (Runnable r : copy) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void readNext(Context c, List<BluetoothDevice> todo, int i) {
        if (i >= todo.size()) {
            finishAll();
            return;
        }
        BluetoothDevice d = todo.get(i);
        prefs(c).edit().putLong("try_" + d.getAddress(), System.currentTimeMillis()).apply();
        gattRead(c, d, () -> readNext(c, todo, i + 1));
    }

    private static void gattRead(Context c, BluetoothDevice d, Runnable next) {
        final String name = nameOf(d);
        final boolean[] finished = {false};
        final BluetoothGatt[] holder = {null};
        final Runnable finish = () -> {
            if (finished[0]) return;
            finished[0] = true;
            try {
                if (holder[0] != null) holder[0].close();
            } catch (Throwable ignored) {
            }
            next.run();
        };
        BluetoothGattCallback cb = new BluetoothGattCallback() {
            @Override
            public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    try {
                        if (!g.discoverServices()) {
                            log(name + ": 서비스 조회 시작 실패");
                            MAIN.post(finish);
                        }
                    } catch (Throwable t) {
                        log(name + ": " + t);
                        MAIN.post(finish);
                    }
                } else {
                    log(name + ": GATT 연결 끊김 (status " + status + ")");
                    MAIN.post(finish);
                }
            }

            private final List<BluetoothGattCharacteristic> queue = new ArrayList<>();
            private boolean sawCharge;

            @Override
            public void onServicesDiscovered(BluetoothGatt g, int status) {
                try {
                    BluetoothGattService s = g.getService(BATTERY_SERVICE);
                    if (s == null) {
                        log(name + ": 배터리 서비스 없음 (status " + status + ")");
                        prefs(c).edit().putString("chgcap_" + d.getAddress(), "no").apply();
                        MAIN.post(finish);
                        return;
                    }
                    for (UUID u : new UUID[]{BATTERY_LEVEL, BATTERY_LEVEL_STATUS, BATTERY_POWER_STATE}) {
                        BluetoothGattCharacteristic ch = s.getCharacteristic(u);
                        if (ch != null && (ch.getProperties() & BluetoothGattCharacteristic.PROPERTY_READ) != 0) queue.add(ch);
                    }
                    readNextChar(g);
                } catch (Throwable t) {
                    log(name + ": " + t);
                    MAIN.post(finish);
                }
            }

            private void readNextChar(BluetoothGatt g) {
                while (!queue.isEmpty()) {
                    BluetoothGattCharacteristic ch = queue.remove(0);
                    try {
                        if (g.readCharacteristic(ch)) return;
                    } catch (Throwable t) {
                        log(name + ": " + t);
                    }
                }
                prefs(c).edit().putString("chgcap_" + d.getAddress(), sawCharge ? "yes" : "no").apply();
                if (!sawCharge) log(name + ": 충전 상태를 알려 주지 않는 기기 (잔량 변화로 판단)");
                MAIN.post(finish);
            }

            @Override
            public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value, int status) {
                got(g, ch, value, status);
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic ch, int status) {
                got(g, ch, ch.getValue(), status);
            }

            private void got(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value, int status) {
                UUID u = ch.getUuid();
                boolean ok = status == BluetoothGatt.GATT_SUCCESS && value != null && value.length > 0;
                if (BATTERY_LEVEL.equals(u)) {
                    if (ok) {
                        int lv = value[0] & 0xFF;
                        log(name + ": 직접 읽기 " + lv + "%");
                        store(c, d.getAddress(), lv, "gatt");
                    } else {
                        log(name + ": 배터리 값 읽기 실패 (status " + status + ")");
                    }
                } else if (BATTERY_LEVEL_STATUS.equals(u)) {
                    if (ok && value.length >= 3) {
                        int state = ((value[1] & 0xFF) | ((value[2] & 0xFF) << 8)) >> 5 & 0x3;
                        if (state != 0) {
                            sawCharge = true;
                            prefs(c).edit().putBoolean("chg_" + d.getAddress(), state == 1).apply();
                            log(name + ": 충전 상태 " + (state == 1 ? "충전 중" : "충전 아님"));
                        }
                    }
                } else if (BATTERY_POWER_STATE.equals(u)) {
                    if (ok && !sawCharge) {
                        int state = (value[0] & 0xFF) >> 4 & 0x3;
                        if (state >= 2) {
                            sawCharge = true;
                            prefs(c).edit().putBoolean("chg_" + d.getAddress(), state == 3).apply();
                            log(name + ": 충전 상태 " + (state == 3 ? "충전 중" : "충전 아님"));
                        }
                    }
                }
                try {
                    readNextChar(g);
                } catch (Throwable t) {
                    log(name + ": " + t);
                    MAIN.post(finish);
                }
            }
        };
        try {
            holder[0] = d.connectGatt(c, false, cb, BluetoothDevice.TRANSPORT_LE);
            if (holder[0] == null) {
                log(name + ": GATT 연결 불가");
                MAIN.post(finish);
                return;
            }
        } catch (Throwable t) {
            log(name + ": " + t);
            MAIN.post(finish);
            return;
        }
        MAIN.postDelayed(() -> {
            if (!finished[0]) {
                log(name + ": 응답 없음 (" + (GATT_TIMEOUT / 1000) + "초)");
                finish.run();
            }
        }, GATT_TIMEOUT);
    }

    // ---- 진단 ----

    static String diagnose(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append("블루투스 배터리 진단\n");
        sb.append("기기: ").append(android.os.Build.MODEL).append(" / Android ").append(android.os.Build.VERSION.RELEASE)
                .append(" (SDK ").append(android.os.Build.VERSION.SDK_INT).append(")\n");
        sb.append("권한: ").append(hasPermission(c) ? "허용" : "없음").append('\n');
        BluetoothAdapter a = adapter(c);
        sb.append("블루투스: ").append(a == null ? "없음" : (a.isEnabled() ? "켜짐" : "꺼짐")).append('\n');
        if (a != null && a.isEnabled() && hasPermission(c)) {
            Set<String> le = gattConnected(c);
            try {
                for (BluetoothDevice d : a.getBondedDevices()) {
                    BluetoothClass bc = d.getBluetoothClass();
                    sb.append("- ").append(nameOf(d))
                            .append(" | type ").append(d.getType())
                            .append(" | class ").append(bc == null ? "null" : Integer.toHexString(bc.getDeviceClass()))
                            .append(" | isConnected ").append(sysConnected(d))
                            .append(" | gatt ").append(le.contains(d.getAddress()))
                            .append(" | getBatteryLevel ").append(sysLevel(d))
                            .append(" | 저장값 ").append(prefs(c).getInt("lv_" + d.getAddress(), -1))
                            .append(' ').append(prefs(c).getString("src_" + d.getAddress(), ""))
                            .append(" | 충전정보 ").append(prefs(c).getString("chgcap_" + d.getAddress(), "미확인"))
                            .append('\n');
                }
            } catch (Throwable t) {
                sb.append("목록 읽기 실패: ").append(t).append('\n');
            }
        }
        sb.append("\n최근 기록\n").append(diagLog());
        return sb.toString();
    }
}
