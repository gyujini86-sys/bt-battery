package io.github.gyujini86.btbattery;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/** 잔량을 다시 읽고 위젯·알림·앱 화면에 반영한다. */
final class Updater {
    static Runnable listener; // 앱 화면이 열려 있을 때만 설정됨

    private Updater() {}

    static void refresh(Context ctx, boolean force, Runnable done) {
        final Context c = ctx.getApplicationContext();
        publish(c);
        Bt.readMissing(c, force, () -> {
            publish(c);
            if (done != null) done.run();
        });
    }

    static void publish(Context c) {
        List<Bt.Dev> all = Bt.snapshot(c);
        try {
            BatteryWidget.render(c, all);
        } catch (Throwable t) {
            Bt.log("위젯 갱신 실패: " + t);
        }
        try {
            MonitorService.updateNotification(c, all);
        } catch (Throwable t) {
            Bt.log("알림 갱신 실패: " + t);
        }
        Runnable l = listener;
        if (l != null) l.run();
    }

    /** 위젯과 알림에 보여 줄 기기: 연결돼 있고 표시가 켜진 것. */
    static List<Bt.Dev> visible(List<Bt.Dev> all) {
        List<Bt.Dev> out = new ArrayList<>();
        for (Bt.Dev d : all) if (d.connected && d.shown) out.add(d);
        return out;
    }

    static String kindLabel(Bt.Dev d) {
        if (d.kind == Bt.KIND_KEYBOARD) return "키보드";
        if (d.kind == Bt.KIND_MOUSE) return "마우스";
        return d.name;
    }

    static String levelText(Bt.Dev d) {
        if (d.level < 0) return "확인 안 됨";
        String st = statusText(d);
        return d.level + "%" + (st.isEmpty() ? "" : " " + st);
    }

    static String statusText(Bt.Dev d) {
        if (d.level < 0) return "";
        if (d.charging) return "충전 중";
        return d.level <= Bt.LOW ? "낮음" : "";
    }
}
