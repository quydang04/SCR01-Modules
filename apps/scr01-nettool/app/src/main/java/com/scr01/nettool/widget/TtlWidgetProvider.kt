package com.scr01.nettool.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.scr01.nettool.MainActivity
import com.scr01.nettool.R
import com.scr01.nettool.receiver.TtlToggleReceiver
import com.scr01.nettool.ttl.HotspotBackend
import com.scr01.nettool.ttl.TtlConfig
import com.scr01.nettool.ttl.TtlPreferences
import com.scr01.nettool.ttl.TtlStatus

class TtlWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val cfg = TtlPreferences(context).loadConfig()
        val currentStatus = com.scr01.nettool.service.TtlCoordinator.state.value.status
        appWidgetIds.forEach { widgetId ->
            appWidgetManager.updateAppWidget(widgetId, buildRemoteViews(context, cfg, currentStatus))
        }
    }

    companion object {
        fun updateAll(context: Context, config: TtlConfig, status: TtlStatus?) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, TtlWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildRemoteViews(context, config, status)
            ids.forEach { id -> mgr.updateAppWidget(id, views) }
        }

        private fun buildRemoteViews(
            context: Context,
            config: TtlConfig,
            status: TtlStatus?
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_ttl)
            if (config.enabled) {
                views.setTextViewText(R.id.widget_ttl_value, "TTL ${config.ttlValue}")
                val backendLabel = when (status?.hotspotBackendV4) {
                    HotspotBackend.IPTABLES_NATIVE -> "iptables"
                    HotspotBackend.NFQUEUE_DAEMON -> "NFQUEUE"
                    else -> context.getString(R.string.status_on)
                }
                views.setTextViewText(R.id.widget_ttl_status, backendLabel)
                views.setTextViewText(R.id.widget_toggle_btn, context.getString(R.string.status_on))
                views.setInt(
                    R.id.widget_toggle_btn,
                    "setBackgroundResource",
                    R.drawable.bg_oneui_chip_active
                )
                views.setTextColor(
                    R.id.widget_toggle_btn,
                    ContextCompat.getColor(context, R.color.oneui_accent)
                )
            } else {
                views.setTextViewText(R.id.widget_ttl_value, "TTL 64")
                views.setTextViewText(R.id.widget_ttl_status, context.getString(R.string.status_off))
                views.setTextViewText(R.id.widget_toggle_btn, context.getString(R.string.status_off))
                views.setInt(
                    R.id.widget_toggle_btn,
                    "setBackgroundResource",
                    R.drawable.bg_oneui_chip
                )
                views.setTextColor(
                    R.id.widget_toggle_btn,
                    ContextCompat.getColor(context, R.color.oneui_text_primary)
                )
            }

            val openIntent = PendingIntent.getActivity(
                context,
                10,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openIntent)

            val toggleIntent = PendingIntent.getBroadcast(
                context,
                11,
                Intent(context, TtlToggleReceiver::class.java)
                    .setAction(TtlToggleReceiver.ACTION_TOGGLE_TTL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_toggle_btn, toggleIntent)

            return views
        }
    }
}
