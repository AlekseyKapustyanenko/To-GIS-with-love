package ru.bettercompanion.dgis;

import android.content.Context;
import android.util.Log;

/**
 * Точка входа из Application.onCreate пропатченного 2GIS (вставка patch.py / патча ReVanced — одна инструкция
 * invoke-static). Любая ошибка здесь не должна ронять 2GIS.
 */
public final class Tgwl {
    private Tgwl() {}

    public static void onCreate(Context c) {
        try {
            System.loadLibrary("bcroute");
            BcRoute.init(c);
        } catch (Throwable t) {
            Log.w("TGWL", "init: " + t);
        }
    }
}
