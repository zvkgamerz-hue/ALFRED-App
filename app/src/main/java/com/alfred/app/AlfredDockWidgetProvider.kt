package com.alfred.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class AlfredDockWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val base = "https://ais-pre-3ojxnp3eivkqx7ju4dvefy-936275000782.asia-east1.run.app"
        for (id in ids) {
            val views = RemoteViews(context.packageName, R.layout.widget_alfred_dock)
            views.setOnClickPendingIntent(R.id.dock_root, makePi(context, 400, "$base/?mode=core"))
            views.setOnClickPendingIntent(R.id.btn_dock_voice, makePi(context, 401, "$base/?persona=alfred&mode=core&action=voice"))
            views.setOnClickPendingIntent(R.id.btn_dock_core, makePi(context, 402, "$base/?persona=alfred&mode=core"))
            views.setOnClickPendingIntent(R.id.btn_dock_villain, makePi(context, 403, "$base/?persona=villain&mode=core"))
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
