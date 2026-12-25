package org.libre.launcher.widgets;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;

/** Picks between the full, wide (4x1) and mini (2x1) layouts of a widget. */
final class WidgetSizing {
    static final int MINI = 0;
    static final int WIDE = 1;
    static final int FULL = 2;

    /** Smallest size (dp) at which each layout is offered by the responsive RemoteViews map. */
    static final float MINI_W = 60f, MINI_H = 40f;
    static final float WIDE_W = 180f, WIDE_H = 40f;
    static final float FULL_W = 110f, FULL_H = 100f;

    private WidgetSizing() {}

    static int modeFor(float widthDp, float heightDp) {
        if (heightDp >= FULL_H && widthDp >= FULL_W) return FULL;
        return widthDp >= WIDE_W ? WIDE : MINI;
    }

    static int modeFromOptions(AppWidgetManager manager, int appWidgetId) {
        Bundle o = manager.getAppWidgetOptions(appWidgetId);
        if (o == null) return WIDE;
        float w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250);
        float h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110);
        return modeFor(w, h);
    }

    static PendingIntent activity(Context context, int requestCode, Intent intent) {
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getActivity(context, requestCode, intent, flags);
    }
}
