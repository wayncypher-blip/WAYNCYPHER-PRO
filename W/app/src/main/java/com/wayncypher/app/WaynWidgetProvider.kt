package com.wayncypher.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** Home-screen mini music control widget synced with PlaybackService. */
class WaynWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateAll(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, WaynWidgetProvider::class.java))
            if (ids.isNotEmpty()) updateAll(context, mgr, ids)
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.wayncypher.app.WIDGET_REFRESH"

        fun notifyUpdate(ctx: Context) {
            val i = Intent(ctx, WaynWidgetProvider::class.java).apply { action = ACTION_REFRESH }
            ctx.sendBroadcast(i)
        }

        private fun svcIntent(ctx: Context, code: Int, action: String): PendingIntent {
            val i = Intent(ctx, PlaybackService::class.java).setAction(action)
            return PendingIntent.getService(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        private fun updateAll(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
            val sp = ctx.getSharedPreferences("wayn", Context.MODE_PRIVATE)
            val title = sp.getString("widget_title", "WAYNCYPHER") ?: "WAYNCYPHER"
            val sub = sp.getString("widget_sub", "Tap to open player") ?: "Tap to open player"
            val playing = sp.getBoolean("widget_playing", false)
            val openApp = PendingIntent.getActivity(
                ctx, 50, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            ids.forEach { id ->
                val rv = RemoteViews(ctx.packageName, R.layout.widget_wayn).apply {
                    setTextViewText(R.id.widget_title, title)
                    setTextViewText(R.id.widget_sub, sub)
                    setImageViewResource(R.id.widget_play, if (playing) R.drawable.ic_pause else R.drawable.ic_play)
                    setOnClickPendingIntent(R.id.widget_root, openApp)
                    setOnClickPendingIntent(R.id.widget_prev, svcIntent(ctx, 51, PlaybackService.ACTION_WIDGET_PREV))
                    setOnClickPendingIntent(R.id.widget_play, svcIntent(ctx, 52, PlaybackService.ACTION_WIDGET_TOGGLE))
                    setOnClickPendingIntent(R.id.widget_next, svcIntent(ctx, 53, PlaybackService.ACTION_WIDGET_NEXT))
                }
                mgr.updateAppWidget(id, rv)
            }
        }
    }
}
