package org.libre.launcher.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Build

/** Picks between the full, wide (4x1), and mini (2x1) layouts of a widget. */
internal object WidgetSizing {
    const val MINI = 0
    const val WIDE = 1
    const val FULL = 2

    const val MINI_W = 60f
    const val MINI_H = 40f
    const val WIDE_W = 180f
    const val WIDE_H = 40f
    const val FULL_W = 110f
    const val FULL_H = 100f

    fun modeFor(widthDp: Float, heightDp: Float): Int {
        if (heightDp >= FULL_H && widthDp >= FULL_W) return FULL
        return if (widthDp >= WIDE_W) WIDE else MINI
    }

    fun modeFromOptions(manager: AppWidgetManager, appWidgetId: Int): Int {
        val options = manager.getAppWidgetOptions(appWidgetId) ?: return WIDE
        val w = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250).toFloat()
        val h = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110).toFloat()
        return modeFor(w, h)
    }

    fun activity(context: Context, requestCode: Int, intent: Intent): PendingIntent {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getActivity(context, requestCode, intent, flags)
    }
}
