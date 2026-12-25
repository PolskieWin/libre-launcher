package org.libre.launcher.widgets;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.util.SizeF;
import android.widget.RemoteViews;

import java.util.LinkedHashMap;
import java.util.Map;

import org.libre.launcher.R;
import org.libre.launcher.TestStorageActivity;
import org.libre.launcher.Tools;
import org.libre.launcher.instances.Instance;
import org.libre.launcher.instances.InstanceIconProvider;
import org.libre.launcher.instances.InstanceShortcut;
import org.libre.launcher.instances.Instances;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.utils.PlayTimeTracker;

/** Quick launch widget with full, wide (4x1) and mini (2x1) layouts. */
public class QuickInstanceWidgetProvider extends AppWidgetProvider {
    private static final String TAG = "QuickInstanceWidget";
    private static final int ICON_SIZE_PX = 128;

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        ensureInitialized(context);
        for (int appWidgetId : appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId);
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager, int appWidgetId, Bundle newOptions) {
        ensureInitialized(context);
        updateAppWidget(context, appWidgetManager, appWidgetId);
    }

    public static void ensureInitialized(Context context) {
        try {
            if (Tools.DIR_DATA == null) {
                Tools.initEarlyConstants(context);
            }
            if (Tools.DIR_GAME_HOME == null && Tools.checkStorageRoot(context)) {
                Tools.initStorageConstants(context);
            }
            if (LauncherPreferences.DEFAULT_PREF == null) {
                LauncherPreferences.loadPreferences(context);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Initialization failed", t);
        }
    }

    private static int layoutFor(int mode) {
        switch (mode) {
            case WidgetSizing.FULL: return R.layout.widget_quick_instance;
            case WidgetSizing.WIDE: return R.layout.widget_quick_instance_wide;
            default: return R.layout.widget_quick_instance_mini;
        }
    }

    private static Bitmap renderIcon(Context context, Instance instance) {
        if (instance == null) return null;
        try {
            Drawable drawable = InstanceIconProvider.fetchIcon(context.getResources(), instance);
            Bitmap bitmap = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            drawable.setBounds(0, 0, ICON_SIZE_PX, ICON_SIZE_PX);
            drawable.draw(canvas);
            return bitmap;
        } catch (Throwable t) {
            return null;
        }
    }

    private static RemoteViews build(Context context, int layoutId, Instance instance, Bitmap icon, PendingIntent click) {
        RemoteViews views = new RemoteViews(context.getPackageName(), layoutId);

        if (instance != null) {
            String name = Tools.isValidString(instance.name) ? instance.name : instance.getKey();
            views.setTextViewText(R.id.widget_instance_name, name);

            String version = Tools.validOrNullString(instance.versionId);
            String playTime = PlayTimeTracker.getFormattedInstanceTime(context, instance.getKey());
            views.setTextViewText(R.id.widget_instance_version,
                    (version != null ? version + " \u2022 " : "") + playTime);
        } else {
            views.setTextViewText(R.id.widget_instance_name, context.getString(R.string.app_short_name));
            views.setTextViewText(R.id.widget_instance_version, context.getString(R.string.home_instance_missing));
        }

        if (icon != null) {
            views.setImageViewBitmap(R.id.widget_instance_icon, icon);
        } else {
            views.setImageViewResource(R.id.widget_instance_icon, R.drawable.ic_libre_full);
        }

        views.setOnClickPendingIntent(R.id.widget_quick_instance_root, click);
        views.setOnClickPendingIntent(R.id.widget_launch_button, click);
        return views;
    }

    public static void updateAppWidget(Context context, AppWidgetManager appWidgetManager, int appWidgetId) {
        ensureInitialized(context);

        Instance instance = null;
        try {
            instance = Instances.loadSelectedInstance();
        } catch (Throwable ignored) {}

        Intent intent = new Intent(context, TestStorageActivity.class);
        if (instance != null) {
            intent.setAction(InstanceShortcut.ACTION_LAUNCH_INSTANCE);
            intent.putExtra(InstanceShortcut.EXTRA_INSTANCE_KEY, instance.getKey());
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        } else {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        }
        PendingIntent click = WidgetSizing.activity(context, appWidgetId, intent);
        Bitmap icon = renderIcon(context, instance);

        RemoteViews views;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Map<SizeF, RemoteViews> map = new LinkedHashMap<>();
            map.put(new SizeF(WidgetSizing.MINI_W, WidgetSizing.MINI_H),
                    build(context, layoutFor(WidgetSizing.MINI), instance, icon, click));
            map.put(new SizeF(WidgetSizing.WIDE_W, WidgetSizing.WIDE_H),
                    build(context, layoutFor(WidgetSizing.WIDE), instance, icon, click));
            map.put(new SizeF(WidgetSizing.FULL_W, WidgetSizing.FULL_H),
                    build(context, layoutFor(WidgetSizing.FULL), instance, icon, click));
            views = new RemoteViews(map);
        } else {
            int mode = WidgetSizing.modeFromOptions(appWidgetManager, appWidgetId);
            views = build(context, layoutFor(mode), instance, icon, click);
        }

        appWidgetManager.updateAppWidget(appWidgetId, views);
    }
}
