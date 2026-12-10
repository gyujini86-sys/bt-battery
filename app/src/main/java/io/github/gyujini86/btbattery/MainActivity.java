package io.github.gyujini86.btbattery;

import android.Manifest;
import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private LinearLayout box;
    private final Runnable redraw = () -> {
        if (box != null) box.post(this::draw);
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, pad, pad, pad);
        sv.addView(box, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.setFitsSystemWindows(true);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Updater.listener = redraw;
        draw();
        if (Bt.hasPermission(this)) {
            MonitorService.start(this);
            Updater.refresh(this, true, null);
        }
    }

    @Override
    protected void onPause() {
        Updater.listener = null;
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (Bt.hasPermission(this)) {
            MonitorService.start(this);
            Updater.refresh(this, true, null);
        }
        draw();
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        return t;
    }

    private void space(int h) {
        View v = new View(this);
        box.addView(v, new LinearLayout.LayoutParams(1, dp(h)));
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        box.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private void draw() {
        if (box == null) return;
        box.removeAllViews();
        box.addView(text("블루투스 배터리", 24, true));
        box.addView(text("연결된 키보드와 마우스의 배터리 잔량을 보여 줍니다.", 14, false));
        space(16);

        if (!Bt.hasPermission(this)) {
            box.addView(text("주변 기기 권한이 필요합니다. 연결된 블루투스 기기 목록과 잔량을 읽는 데만 씁니다.", 15, false));
            space(8);
            button("권한 허용", v -> requestPermissions(new String[]{
                    Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS}, 1));
            button("설정에서 직접 허용", v -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()))));
            return;
        }

        List<Bt.Dev> all = Bt.snapshot(this);
        if (Bt.adapter(this) == null || !Bt.adapter(this).isEnabled()) {
            box.addView(text("블루투스가 꺼져 있습니다.", 15, false));
        } else if (all.isEmpty()) {
            box.addView(text("등록된 블루투스 기기가 없습니다.", 15, false));
        }
        SimpleDateFormat fmt = new SimpleDateFormat("M/d HH:mm", Locale.KOREA);
        for (Bt.Dev d : all) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(10), 0, dp(10));

            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            left.addView(text(d.name, 17, true));
            String state = d.connected ? "연결됨" : "연결 안 됨";
            String lv;
            if (d.level < 0) lv = d.connected ? "잔량 확인 안 됨" : "";
            else if (d.connected) lv = "잔량 " + Updater.levelText(d) + (d.chargingGuessed ? " (잔량이 올라 추정)" : "");
            else lv = "마지막 잔량 " + d.level + "% (" + fmt.format(new Date(d.ts)) + ")";
            left.addView(text(state + (lv.isEmpty() ? "" : " · " + lv), 14, false));
            row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            Button kind = new Button(this);
            kind.setAllCaps(false);
            kind.setText(d.kind == Bt.KIND_KEYBOARD ? "키보드" : d.kind == Bt.KIND_MOUSE ? "마우스" : "기타");
            kind.setOnClickListener(v -> {
                int next = d.kind == Bt.KIND_KEYBOARD ? Bt.KIND_MOUSE : d.kind == Bt.KIND_MOUSE ? Bt.KIND_OTHER : Bt.KIND_KEYBOARD;
                Bt.prefs(this).edit().putInt("kind_" + d.addr, next).apply();
                Updater.publish(getApplicationContext());
            });
            row.addView(kind);

            Switch show = new Switch(this);
            show.setText("표시 ");
            show.setChecked(d.shown);
            show.setOnCheckedChangeListener((v, on) -> {
                Bt.prefs(this).edit().putBoolean("show_" + d.addr, on).apply();
                Updater.refresh(this, true, null);
            });
            row.addView(show);
            box.addView(row);
        }

        space(12);
        button("지금 새로고침", v -> {
            Updater.refresh(this, true, null);
            Toast.makeText(this, "잔량을 다시 읽는 중", Toast.LENGTH_SHORT).show();
        });

        Switch notif = new Switch(this);
        notif.setText("상단 알림창에 항상 표시");
        notif.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        notif.setPadding(0, dp(12), 0, dp(12));
        notif.setChecked(MonitorService.enabled(this));
        notif.setOnCheckedChangeListener((v, on) -> {
            Bt.prefs(this).edit().putBoolean("notif", on).apply();
            if (on) {
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
                }
                MonitorService.start(this);
            } else {
                MonitorService.stop(this);
            }
        });
        box.addView(notif);
        if (Build.VERSION.SDK_INT >= 33 && MonitorService.enabled(this)
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            button("알림 권한 허용", v -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2));
        }

        button("홈 화면에 위젯 추가", v -> {
            AppWidgetManager m = AppWidgetManager.getInstance(this);
            if (m.isRequestPinAppWidgetSupported()) {
                m.requestPinAppWidget(new ComponentName(this, BatteryWidget.class), null, null);
            } else {
                Toast.makeText(this, "홈 화면을 길게 눌러 위젯 목록에서 추가해 주세요", Toast.LENGTH_LONG).show();
            }
        });

        space(16);
        box.addView(text("잔량이 '확인 안 됨'으로 나오면 아래 버튼으로 진단 정보를 복사해 Claude에 붙여넣어 주세요.", 13, false));
        button("진단 정보 복사", v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("진단", Bt.diagnose(this)));
            Toast.makeText(this, "복사했습니다", Toast.LENGTH_SHORT).show();
        });
    }
}
