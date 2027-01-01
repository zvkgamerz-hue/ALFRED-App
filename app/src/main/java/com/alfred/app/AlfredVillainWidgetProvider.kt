package com.alfred.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class AlfredVillainWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val base = "https://ais-pre-3ojxnp3eivkqx7ju4dvefy-936275000782.asia-east1.run.app"
        for (id in ids) {
            val views = RemoteViews(context.packageName, R.layout.widget_alfred_villain)
            views.setOnClickPendingIntent(R.id.villain_root, makePi(context, 300, "$base/?persona=villain&mode=core"))
            views.setOnClickPendingIntent(R.id.btn_v_core, makePi(context, 301, "$base/?persona=villain&mode=core&action=voice"))
            views.setOnClickPendingIntent(R.id.btn_v_weapons, makePi(context, 302, "$base/?persona=villain&mode=weapons"))
            views.setOnClickPendingIntent(R.id.btn_v_timer, makePi(context, 303, "$base/?persona=villain&mode=timer"))
            manager.updateAppWidget(id, views)
        }
    }

    private fun makePi(context: Context, req: Int, url: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("widget_target_url", url)
        }
        return PendingIntent.getActivity(
            context,
            req,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
