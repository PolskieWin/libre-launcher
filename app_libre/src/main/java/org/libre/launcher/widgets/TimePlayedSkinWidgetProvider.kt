package org.libre.launcher.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import org.libre.launcher.R
import org.libre.launcher.TestStorageActivity
import org.libre.launcher.Tools
import org.libre.launcher.authenticator.accounts.Account
import org.libre.launcher.authenticator.accounts.Accounts
import org.libre.launcher.prefs.LauncherPreferences
import org.libre.launcher.utils.PlayTimeTracker

/** Material 3 Expressive time-played & player-skin widget synced to launcher theme. */
class TimePlayedSkinWidgetProvider : AppWidgetProvider() {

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
        private const val TAG = "TimePlayedWidget"
        private const val AVATAR_SIZE_PX = 144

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

        private fun buildRemoteViews(
            context: Context,
            layoutId: Int,
            currentAccount: Account?,
            pendingIntent: PendingIntent,
            palette: WidgetTheme.Palette,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, layoutId)
            WidgetTheme.applyChrome(views, palette)
            views.setInt(R.id.widget_avatar_bg_fill, "setColorFilter", palette.avatarBg)
            views.setTextColor(R.id.widget_player_name, palette.textPrimary)
            views.setTextColor(R.id.widget_play_time, palette.accent)

            if (layoutId != R.layout.widget_time_played_mini) {
                views.setTextColor(R.id.widget_last_played, palette.textSecondary)
                views.setInt(R.id.widget_time_pill_fill, "setColorFilter", palette.pillBg)
            }
            if (layoutId == R.layout.widget_time_played_tall) {
                views.setTextColor(R.id.widget_play_time_label, palette.textSecondary)
            }

            val username = if (currentAccount != null && Tools.isValidString(currentAccount.username)) {
                currentAccount.username
            } else {
                "Player"
            }
            views.setTextViewText(R.id.widget_player_name, username)

            val skinFace = currentAccount?.skinFace
            if (skinFace != null && !skinFace.isRecycled) {
                val crisp = try {
                    WidgetTheme.roundedBitmap(
                        skinFace,
                        AVATAR_SIZE_PX,
                        AVATAR_SIZE_PX * 0.24f,
                        pixelArt = true,
                    )
                } catch (_: Throwable) {
                    skinFace
                }
                views.setImageViewBitmap(R.id.widget_skin_avatar, crisp)
            } else {
                views.setImageViewResource(R.id.widget_skin_avatar, R.drawable.ic_widget_author)
                views.setInt(R.id.widget_skin_avatar, "setColorFilter", palette.accent)
            }

            val timePlayed = PlayTimeTracker.getFormattedTotalTime(context)
            views.setTextViewText(R.id.widget_play_time, timePlayed)

            if (layoutId != R.layout.widget_time_played_mini) {
                val lastPlayed = PlayTimeTracker.getLastPlayedSummary(context)
                if (!lastPlayed.isNullOrEmpty()) {
                    views.setTextViewText(R.id.widget_last_played, lastPlayed)
                    views.setViewVisibility(R.id.widget_last_played, View.VISIBLE)
                } else {
                    views.setViewVisibility(R.id.widget_last_played, View.GONE)
                }
            }

            views.setOnClickPendingIntent(R.id.widget_time_played_root, pendingIntent)
            return views
        }

        @JvmStatic
        fun updateAppWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            ensureInitialized(context)

            val currentAccount = try {
                Accounts.getCurrent()
            } catch (_: Throwable) {
                null
            }

            val launchIntent = Intent(context, TestStorageActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = WidgetSizing.activity(context, appWidgetId, launchIntent)
            val palette = WidgetTheme.resolve(context)

            val views = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val map = LinkedHashMap<SizeF, RemoteViews>()
                map[SizeF(WidgetSizing.MINI_W, WidgetSizing.MINI_H)] =
                    buildRemoteViews(context, R.layout.widget_time_played_mini, currentAccount, pendingIntent, palette)
                map[SizeF(WidgetSizing.WIDE_W, WidgetSizing.WIDE_H)] =
                    buildRemoteViews(context, R.layout.widget_time_played, currentAccount, pendingIntent, palette)
                map[SizeF(WidgetSizing.FULL_W, WidgetSizing.FULL_H)] =
                    buildRemoteViews(context, R.layout.widget_time_played_tall, currentAccount, pendingIntent, palette)
                RemoteViews(map)
            } else {
                val mode = WidgetSizing.modeFromOptions(appWidgetManager, appWidgetId)
                val layoutId = when (mode) {
                    WidgetSizing.FULL -> R.layout.widget_time_played_tall
                    WidgetSizing.WIDE -> R.layout.widget_time_played
                    else -> R.layout.widget_time_played_mini
                }
                buildRemoteViews(context, layoutId, currentAccount, pendingIntent, palette)
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
