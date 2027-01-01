package com.alfred.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class AlfredWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_alfred)

            views.setOnClickPendingIntent(
                R.id.widget_root,
                makeLaunchIntent(
                    context,
                    100,
                    "https://ais-pre-3ojxnp3eivkqx7ju4dvefy-936275000782.asia-east1.run.app/?mode=core"
                )
            )
            views.setOnClickPendingIntent(
                R.id.btn_widget_voice,
                makeLaunchIntent(
                    context,
                    101,
                    "https://ais-pre-3ojxnp3eivkqx7ju4dvefy-936275000782.asia-east1.run.app/?persona=alfred&mode=core&action=voice"
                )
            )
            views.setOnClickPendingIntent(
                R.id.btn_widget_villain,
                makeLaunchIntent(
                    context,
                    102,
                    "https://ais-pre-3ojxnp3eivkqx7ju4dvefy-936275000782.asia-east1.run.app/?persona=villain&mode=core"
                )
            )

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    private fun makeLaunchIntent(context: Context, requestCode: Int, url: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("widget_target_url", url)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
