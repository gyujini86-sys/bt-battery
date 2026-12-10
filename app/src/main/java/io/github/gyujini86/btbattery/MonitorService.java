package io.github.gyujini86.btbattery;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 상단 알림창에 잔량을 계속 띄워 두고, 잔량·연결 변화를 받아 위젯까지 갱신한다. */
public class MonitorService extends Service {
    private static final String CHANNEL = "battery";
    private static final int NOTIF_ID = 1;
    private static final long PERIOD = 15 * 60 * 1000L;
    private static MonitorService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            Updater.refresh(MonitorService.this, false, null);
            handler.postDelayed(this, PERIOD);
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        @SuppressWarnings("deprecation")
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (action == null) return;
            BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (Bt.ACTION_BATTERY.equals(action)) {
                int lv = intent.getIntExtra(Bt.EXTRA_BATTERY, -1);
                if (d != null && lv >= 0) {
                    Bt.store(context, d.getAddress(), lv, "broadcast");
                    Bt.log(Bt.nameOf(d) + ": 시스템 알림 " + lv + "%");
                }
                Updater.publish(getApplicationContext());
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)
                    || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                if (d != null) {
                    Bt.prefs(context).edit().putBoolean("conn_" + d.getAddress(),
                            BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)).apply();
                    if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) Bt.onDisconnected(context, d.getAddress());
                }
                Updater.publish(getApplicationContext());
                handler.postDelayed(() -> Updater.refresh(MonitorService.this, true, null), 5000);
            } else {
                Updater.publish(getApplicationContext());
            }
        }
    };

    static boolean enabled(Context c) {
        return Bt.prefs(c).getBoolean("notif", true);
    }

    static void start(Context c) {
        if (!enabled(c) || !Bt.hasPermission(c)) return;
        try {
            c.startForegroundService(new Intent(c, MonitorService.class));
        } catch (Throwable t) {
            Bt.log("알림 서비스 시작 실패: " + t);
        }
    }

    static void stop(Context c) {
        try {
            c.stopService(new Intent(c, MonitorService.class));
        } catch (Throwable ignored) {
        }
    }

    static void updateNotification(Context c, List<Bt.Dev> all) {
        MonitorService s = instance;
        if (s == null) return;
        NotificationManager nm = s.getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_ID, s.build(all));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "배터리 잔량", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        IntentFilter f = new IntentFilter();
        f.addAction(Bt.ACTION_BATTERY);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(NOTIF_ID, build(Bt.snapshot(this)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } catch (Throwable t) {
            Bt.log("알림 고정 실패: " + t);
            stopSelf();
            return START_NOT_STICKY;
        }
        instance = this;
        handler.removeCallbacks(tick);
        handler.post(tick);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        instance = null;
        handler.removeCallbacksAndMessages(null);
        try {
            unregisterReceiver(receiver);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification build(List<Bt.Dev> all) {
        List<Bt.Dev> vis = Updater.visible(all);
        StringBuilder title = new StringBuilder();
        boolean low = false;
        for (Bt.Dev d : vis) {
            if (title.length() > 0) title.append(" · ");
            title.append(Updater.kindLabel(d)).append(' ').append(Updater.levelText(d));
            if (d.level >= 0 && d.level <= Bt.LOW && !d.charging) low = true;
        }
        if (vis.isEmpty()) title.append("연결된 키보드·마우스 없음");
        StringBuilder text = new StringBuilder();
        for (Bt.Dev d : vis) {
            if (text.length() > 0) text.append(", ");
            text.append(d.name);
        }
        if (text.length() > 0) text.append(" · ");
        text.append(new SimpleDateFormat("HH:mm", Locale.KOREA).format(new Date())).append(" 기준");

        PendingIntent open = PendingIntent.getActivity(this, 2,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title.toString())
                .setContentText(text.toString())
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (low) b.setColor(getColor(R.color.low));
        return b.build();
    }
}
