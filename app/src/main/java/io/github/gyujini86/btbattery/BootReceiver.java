package io.github.gyujini86.btbattery;

import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

/** 부팅·앱 업데이트·기기 연결/해제 때 화면을 맞춘다. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) return;
        if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action) || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
            @SuppressWarnings("deprecation")
            BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (d != null) {
                Bt.prefs(context).edit()
                        .putBoolean("conn_" + d.getAddress(), BluetoothDevice.ACTION_ACL_CONNECTED.equals(action))
                        .apply();
                if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) Bt.onDisconnected(context, d.getAddress());
            }
        }
        MonitorService.start(context);
        final PendingResult pr = goAsync();
        final Context c = context.getApplicationContext();
        // 연결 직후에는 잔량이 아직 안 올라와 있어서 조금 기다렸다가 읽는다
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                Updater.refresh(c, true, null);
            } catch (Throwable t) {
                Bt.log("연결 변화 처리 실패: " + t);
            }
            try {
                pr.finish();
            } catch (Throwable ignored) {
            }
        }, 4000);
    }
}
