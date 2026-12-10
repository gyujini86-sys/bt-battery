package io.github.gyujini86.btbattery;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.SizeF;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class BatteryWidget extends AppWidgetProvider {
    static final String ACTION_REFRESH = "io.github.gyujini86.btbattery.REFRESH";
    private static final int MAX_TILES = 4;

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (ACTION_REFRESH.equals(intent.getAction())) refreshAsync(context, true);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        refreshAsync(context, false);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager mgr, int id, Bundle options) {
        try {
            render(context, Bt.snapshot(context));
        } catch (Throwable t) {
            Bt.log("위젯 크기 변경 처리 실패: " + t);
        }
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
        if (ids == null) return;
        List<Bt.Dev> vis = Updater.visible(all);
        for (int id : ids) {
            Bundle o = mgr.getAppWidgetOptions(id);
            ArrayList<SizeF> sizes = o == null ? null : o.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
            RemoteViews views;
            if (sizes != null && !sizes.isEmpty()) {
                // 가로·세로 화면마다 실제 크기가 달라서 크기별로 따로 그려 넘긴다
                Map<SizeF, RemoteViews> map = new HashMap<>();
                for (SizeF s : sizes) map.put(s, build(c, vis, s.getWidth(), s.getHeight()));
                views = map.size() == 1 ? map.values().iterator().next() : new RemoteViews(map);
            } else {
                float w = o == null ? 0 : o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH);
                float h = o == null ? 0 : o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT);
                views = build(c, vis, w <= 0 ? 250 : w, h <= 0 ? 110 : h);
            }
            mgr.updateAppWidget(id, views);
        }
    }

    /** w, h 는 위젯 크기(dp). 넓으면 기기를 옆으로 나란히, 좁으면 위아래로 쌓는다. */
    private static RemoteViews build(Context c, List<Bt.Dev> vis, float w, float h) {
        RemoteViews root = new RemoteViews(c.getPackageName(), R.layout.widget);
        PendingIntent refresh = PendingIntent.getBroadcast(c, 1,
                new Intent(c, BatteryWidget.class).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(c, 2,
                new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        root.removeAllViews(R.id.tiles_h);
        root.removeAllViews(R.id.tiles_v);

        if (vis.isEmpty()) {
            root.setViewVisibility(R.id.tiles_h, View.GONE);
            root.setViewVisibility(R.id.tiles_v, View.GONE);
            root.setViewVisibility(R.id.empty, View.VISIBLE);
            String msg;
            if (!Bt.hasPermission(c)) msg = "앱을 열어 블루투스 권한을 허용해 주세요";
            else if (Bt.adapter(c) == null || !Bt.adapter(c).isEnabled()) msg = "블루투스가 꺼져 있음";
            else msg = "연결된 키보드·마우스 없음";
            root.setTextViewText(R.id.empty, msg);
            root.setOnClickPendingIntent(R.id.empty, Bt.hasPermission(c) ? refresh : open);
            return root;
        }

        int n = Math.min(vis.size(), MAX_TILES);
        boolean sideBySide = w / n >= 104;
        boolean tall = h >= 96;
        int layout = !sideBySide ? R.layout.tile_row : tall ? R.layout.tile_large : R.layout.tile_small;
        int container = sideBySide ? R.id.tiles_h : R.id.tiles_v;
        root.setViewVisibility(R.id.tiles_h, sideBySide ? View.VISIBLE : View.GONE);
        root.setViewVisibility(R.id.tiles_v, sideBySide ? View.GONE : View.VISIBLE);
        root.setViewVisibility(R.id.empty, View.GONE);

        for (int i = 0; i < n; i++) {
            Bt.Dev d = vis.get(i);
            RemoteViews t = new RemoteViews(c.getPackageName(), layout);
            t.setImageViewResource(R.id.icon, d.kind == Bt.KIND_KEYBOARD ? R.drawable.ic_keyboard
                    : d.kind == Bt.KIND_MOUSE ? R.drawable.ic_mouse : R.drawable.ic_device);
            t.setTextViewText(R.id.name, d.name);
            boolean low = d.level >= 0 && d.level <= Bt.LOW && !d.charging;
            int accent = c.getColor(d.level < 0 ? R.color.sub : low ? R.color.low : R.color.ok);
            if (d.level < 0) {
                t.setTextViewText(R.id.level, "확인 안 됨");
                t.setTextColor(R.id.level, c.getColor(R.color.sub));
                t.setTextViewTextSize(R.id.level, TypedValue.COMPLEX_UNIT_SP, 14);
            } else {
                t.setTextViewText(R.id.level, d.level + "%");
                t.setTextColor(R.id.level, c.getColor(low ? R.color.low : R.color.text));
                if (layout == R.layout.tile_large) {
                    // 타일이 클수록 숫자도 키워 빈 곳이 남지 않게 한다
                    float tileW = w / n;
                    float size = Math.max(26, Math.min(56, Math.min((h - 70) * 0.75f, tileW * 0.24f)));
                    t.setTextViewTextSize(R.id.level, TypedValue.COMPLEX_UNIT_SP, size);
                }
            }
            String st = Updater.statusText(d);
            t.setTextViewText(R.id.status, st);
            t.setTextColor(R.id.status, c.getColor(low ? R.color.low : d.charging ? R.color.ok : R.color.sub));
            // 좁은 타일에서는 "충전 중" 글자가 잘리므로 번개 표시만 남긴다
            boolean roomForStatus = !sideBySide || !d.charging || w / n >= 170;
            t.setViewVisibility(R.id.status, st.isEmpty() || !roomForStatus ? View.GONE : View.VISIBLE);
            t.setViewVisibility(R.id.bolt, d.charging ? View.VISIBLE : View.GONE);
            t.setProgressBar(R.id.bar, 100, Math.max(d.level, 0), false);
            t.setColorStateList(R.id.bar, "setProgressTintList", ColorStateList.valueOf(accent));
            t.setOnClickPendingIntent(R.id.tile, refresh);
            root.addView(container, t);
        }
        root.setOnClickPendingIntent(R.id.root, refresh);
        return root;
    }
}
