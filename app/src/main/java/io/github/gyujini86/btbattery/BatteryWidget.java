package io.github.gyujini86.btbattery;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.RemoteViews;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class BatteryWidget extends AppWidgetProvider {
    static final String ACTION_REFRESH = "io.github.gyujini86.btbattery.REFRESH";
    private static final int MAX_ROWS = 5;

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (ACTION_REFRESH.equals(intent.getAction())) refreshAsync(context, true);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        refreshAsync(context, false);
    }

    /** 직접 읽기는 몇 초 걸리므로 리시버가 끝난 뒤에도 잠깐 살아 있게 한다. */
    private void refreshAsync(Context context, boolean force) {
        final BroadcastReceiver.PendingResult pr = goAsync();
        final boolean[] finished = {false};
        final Runnable finish = () -> {
            if (finished[0]) return;
            finished[0] = true;
            try {
                pr.finish();
            } catch (Throwable ignored) {
            }
        };
        new Handler(Looper.getMainLooper()).postDelayed(finish, 9000);
        try {
            Updater.refresh(context, force, finish);
        } catch (Throwable t) {
            Bt.log("위젯 새로고침 실패: " + t);
            finish.run();
        }
    }

    static void render(Context c, List<Bt.Dev> all) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(c);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(c, BatteryWidget.class));
        if (ids == null || ids.length == 0) return;

        RemoteViews root = new RemoteViews(c.getPackageName(), R.layout.widget);
        root.removeAllViews(R.id.rows);
        root.setTextViewText(R.id.time, new SimpleDateFormat("HH:mm", Locale.KOREA).format(new Date()));

        PendingIntent refresh = PendingIntent.getBroadcast(c, 1,
                new Intent(c, BatteryWidget.class).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(c, 2,
                new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        root.setOnClickPendingIntent(R.id.header, open);
        root.setOnClickPendingIntent(R.id.root, refresh);

        List<Bt.Dev> vis = Updater.visible(all);
        if (vis.isEmpty()) {
            root.setViewVisibility(R.id.rows, View.GONE);
            root.setViewVisibility(R.id.empty, View.VISIBLE);
            String msg;
            if (!Bt.hasPermission(c)) msg = "앱을 열어 블루투스 권한을 허용해 주세요";
            else if (Bt.adapter(c) == null || !Bt.adapter(c).isEnabled()) msg = "블루투스가 꺼져 있음";
            else msg = "연결된 키보드·마우스 없음";
            root.setTextViewText(R.id.empty, msg);
            root.setOnClickPendingIntent(R.id.empty, Bt.hasPermission(c) ? refresh : open);
        } else {
            root.setViewVisibility(R.id.rows, View.VISIBLE);
            root.setViewVisibility(R.id.empty, View.GONE);
            int n = 0;
            for (Bt.Dev d : vis) {
                if (n++ >= MAX_ROWS) break;
                RemoteViews row = new RemoteViews(c.getPackageName(), R.layout.widget_row);
                row.setImageViewResource(R.id.icon, d.kind == Bt.KIND_KEYBOARD ? R.drawable.ic_keyboard
                        : d.kind == Bt.KIND_MOUSE ? R.drawable.ic_mouse : R.drawable.ic_device);
                row.setTextViewText(R.id.name, d.name);
                row.setTextViewText(R.id.level, Updater.levelText(d));
                boolean low = d.level >= 0 && d.level <= Bt.LOW;
                int color = c.getColor(d.level < 0 ? R.color.sub : low ? R.color.low : R.color.ok);
                row.setTextColor(R.id.level, d.level < 0 ? c.getColor(R.color.sub) : low ? color : c.getColor(R.color.text));
                row.setProgressBar(R.id.bar, 100, Math.max(d.level, 0), false);
                row.setColorStateList(R.id.bar, "setProgressTintList", ColorStateList.valueOf(color));
                row.setOnClickPendingIntent(R.id.row, refresh);
                root.addView(R.id.rows, row);
            }
        }
        mgr.updateAppWidget(ids, root);
    }
}
