package ru.bettercompanion.dgis;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.google.android.gms.tasks.OnSuccessListener;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Встраивается в 2GIS. libbcroute.so перехватывает слой маршрута ядра и зовёт {@link #onRoute(double[])}
 * с геометрией (lat0, lon0, lat1, lon1, …). Маршрут уходит:
 *  - на часы, компаньону (тот же package/ключ): /bc/route, encoded polyline 1e-6;
 *  - в render-phone (гибрид): broadcast ru.bettercompanion.ROUTE.
 */
public final class BcRoute {
    private static final String TAG = "BC_Route";
    private static Context ctx;
    private static Handler main;
    private static volatile String last = null;
    /** Процесс движка Android Auto: его слой маршрута — автомобильный, на часы не шлём. */
    private static boolean engine;

    private BcRoute() {}

    public static void init(Context c) {
        ctx = c.getApplicationContext();
        String proc = android.os.Build.VERSION.SDK_INT >= 28 ? android.app.Application.getProcessName() : "";
        engine = proc != null && proc.endsWith(":androidauto_engine");
        if (engine) return;
        main = new Handler(Looper.getMainLooper());
        main.postDelayed(resend, 30_000);
        // Только основной процесс: нет ли на часах нашего приложения / не устарело ли оно (уведомление «Установить»)
        if (c.getPackageName().equals(proc)) {
            try { ru.bettercompanion.watchsetup.WatchSetup.schedule(ctx); } catch (Throwable t) { Log.w(TAG, "watch setup: " + t); }
        }
    }

    /** Из натива, любой поток. Пустой массив — маршрута больше нет. */
    public static void onRoute(double[] ll) {
        if (engine || ctx == null) return;
        final String enc = encode(ll);
        if (enc.equals(last)) return;
        // Уходя в фон (и перед тем, как его убьёт движок Android Auto), 2GIS разбирает слой маршрута.
        // Для часов маршрут при этом не исчез: стираем его только по действию пользователя в открытом 2GIS.
        if (enc.isEmpty() && !foreground()) { Log.i(TAG, "route cleared in background — keep on watch"); return; }
        last = enc;
        Log.i(TAG, "route " + ll.length / 2 + " pts, " + enc.length() + " chars");
        if (main != null) main.post(new Runnable() { public void run() { send(enc); } });
    }

    private static boolean foreground() {
        android.app.ActivityManager.RunningAppProcessInfo i = new android.app.ActivityManager.RunningAppProcessInfo();
        android.app.ActivityManager.getMyMemoryState(i);
        return i.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
    }

    /** Повтор раз в 30 с: часы могли подключиться/запустить компаньон позже. */
    private static final Runnable resend = new Runnable() {
        public void run() {
            String s = last;
            if (s != null && !s.isEmpty()) send(s);
            main.postDelayed(this, 30_000);
        }
    };

    private static void send(final String enc) {
        if (ctx == null) return;
        final byte[] data = enc.getBytes(StandardCharsets.UTF_8);
        try {
            Wearable.getNodeClient(ctx).getConnectedNodes().addOnSuccessListener(new OnSuccessListener<List<Node>>() {
                public void onSuccess(List<Node> nodes) {
                    for (Node n : nodes) Wearable.getMessageClient(ctx).sendMessage(n.getId(), "/bc/route", data);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "wear send: " + t);
        }
        try {
            ctx.sendBroadcast(new Intent("ru.bettercompanion.ROUTE").setPackage("ru.bettercompanion.render").putExtra("polyline", enc));
        } catch (Throwable t) {
            Log.w(TAG, "broadcast: " + t);
        }
    }

    /** Google encoded polyline, точность 1e-6 (как ждёт компаньон). */
    static String encode(double[] ll) {
        StringBuilder sb = new StringBuilder();
        long plat = 0, plon = 0;
        for (int i = 0; i + 1 < ll.length; i += 2) {
            long lat = Math.round(ll[i] * 1e6), lon = Math.round(ll[i + 1] * 1e6);
            enc(sb, lat - plat); enc(sb, lon - plon);
            plat = lat; plon = lon;
        }
        return sb.toString();
    }

    private static void enc(StringBuilder sb, long v) {
        v = v < 0 ? ~(v << 1) : (v << 1);
        while (v >= 0x20) { sb.append((char) ((0x20 | (v & 0x1f)) + 63)); v >>= 5; }
        sb.append((char) (v + 63));
    }
}
