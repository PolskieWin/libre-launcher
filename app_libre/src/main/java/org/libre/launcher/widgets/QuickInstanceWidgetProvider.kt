package org.libre.launcher.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import android.widget.RemoteViews
import org.libre.launcher.R
import org.libre.launcher.TestStorageActivity
import org.libre.launcher.Tools
import org.libre.launcher.instances.Instance
import org.libre.launcher.instances.InstanceIconProvider
import org.libre.launcher.instances.InstanceShortcut
import org.libre.launcher.instances.Instances
import org.libre.launcher.prefs.LauncherPreferences
import org.libre.launcher.utils.PlayTimeTracker

/** Material 3 Expressive quick-launch widget with full, wide (4x1), and mini (2x1) layouts. */
class QuickInstanceWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        ensureInitialized(context)
        for (appWidgetId in appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        ensureInitialized(context)
        updateAppWidget(context, appWidgetManager, appWidgetId)
    }

    companion object {
        private const val TAG = "QuickInstanceWidget"
        private const val ICON_SIZE_PX = 144

        @JvmStatic
        fun ensureInitialized(context: Context) {
            try {
                if (Tools.DIR_DATA == null) {
                    Tools.initEarlyConstants(context)
                }
                if (Tools.DIR_GAME_HOME == null && Tools.checkStorageRoot(context)) {
                    Tools.initStorageConstants(context)
                }
                if (LauncherPreferences.DEFAULT_PREF == null) {
                    LauncherPreferences.loadPreferences(context)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Initialization failed", t)
            }
        }

        private fun layoutFor(mode: Int): Int = when (mode) {
            WidgetSizing.FULL -> R.layout.widget_quick_instance
            WidgetSizing.WIDE -> R.layout.widget_quick_instance_wide
            else -> R.layout.widget_quick_instance_mini
        }

        private fun renderIcon(context: Context, instance: Instance?): Bitmap? {
            if (instance == null) return null
            return try {
                val drawable = InstanceIconProvider.fetchIcon(context.resources, instance)
                val raw = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(raw)
                drawable.setBounds(0, 0, ICON_SIZE_PX, ICON_SIZE_PX)
                drawable.draw(canvas)
                WidgetTheme.roundedBitmap(raw, ICON_SIZE_PX, ICON_SIZE_PX * 0.24f, pixelArt = true)
            } catch (_: Throwable) {
                null
            }
        }

        private fun build(
            context: Context,
            layoutId: Int,
            instance: Instance?,
            icon: Bitmap?,
            click: PendingIntent,
            palette: WidgetTheme.Palette,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, layoutId)
            WidgetTheme.applyChrome(views, palette)
            views.setInt(R.id.widget_avatar_bg_fill, "setColorFilter", palette.avatarBg)
            views.setInt(R.id.widget_btn_bg_fill, "setColorFilter", palette.btnBg)
            views.setInt(R.id.widget_launch_icon, "setColorFilter", palette.btnFg)
            views.setTextColor(R.id.widget_instance_name, palette.textPrimary)
            views.setTextColor(R.id.widget_instance_version, palette.textSecondary)

            if (layoutId == R.layout.widget_quick_instance || layoutId == R.layout.widget_quick_instance_wide) {
                views.setTextColor(R.id.widget_launch_label, palette.btnFg)
            }
            if (layoutId == R.layout.widget_quick_instance) {
                views.setInt(R.id.widget_version_pill_fill, "setColorFilter", palette.pillBg)
                views.setTextColor(R.id.widget_instance_version, palette.accent)
            }

            if (instance != null) {
                val name = if (Tools.isValidString(instance.name)) instance.name else instance.key
                views.setTextViewText(R.id.widget_instance_name, name)

                val version = Tools.validOrNullString(instance.versionId)
                val playTime = PlayTimeTracker.getFormattedInstanceTime(context, instance.key)
                val meta = if (version != null) "$version • $playTime" else playTime
                views.setTextViewText(R.id.widget_instance_version, meta)
            } else {
                views.setTextViewText(R.id.widget_instance_name, context.getString(R.string.app_short_name))
                views.setTextViewText(R.id.widget_instance_version, context.getString(R.string.home_instance_missing))
            }

            if (icon != null) {
                views.setImageViewBitmap(R.id.widget_instance_icon, icon)
            } else {
                views.setImageViewResource(R.id.widget_instance_icon, R.drawable.ic_libre_full)
            }

            views.setOnClickPendingIntent(R.id.widget_quick_instance_root, click)
            views.setOnClickPendingIntent(R.id.widget_launch_button, click)
            return views
        }

        @JvmStatic
        fun updateAppWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            ensureInitialized(context)

            val instance = try {
                Instances.loadSelectedInstance()
            } catch (_: Throwable) {
                null
            }

            val intent = Intent(context, TestStorageActivity::class.java).apply {
                if (instance != null) {
                    action = InstanceShortcut.ACTION_LAUNCH_INSTANCE
                    putExtra(InstanceShortcut.EXTRA_INSTANCE_KEY, instance.key)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                } else {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            }

            val click = WidgetSizing.activity(context, appWidgetId, intent)
            val icon = renderIcon(context, instance)
            val palette = WidgetTheme.resolve(context)

            val views = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val map = LinkedHashMap<SizeF, RemoteViews>()
                map[SizeF(WidgetSizing.MINI_W, WidgetSizing.MINI_H)] =
                    build(context, layoutFor(WidgetSizing.MINI), instance, icon, click, palette)
                map[SizeF(WidgetSizing.WIDE_W, WidgetSizing.WIDE_H)] =
                    build(context, layoutFor(WidgetSizing.WIDE), instance, icon, click, palette)
                map[SizeF(WidgetSizing.FULL_W, WidgetSizing.FULL_H)] =
                    build(context, layoutFor(WidgetSizing.FULL), instance, icon, click, palette)
                RemoteViews(map)
            } else {
                val mode = WidgetSizing.modeFromOptions(appWidgetManager, appWidgetId)
                build(context, layoutFor(mode), instance, icon, click, palette)
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
