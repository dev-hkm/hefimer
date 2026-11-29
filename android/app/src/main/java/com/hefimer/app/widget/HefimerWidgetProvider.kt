package com.hefimer.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.hefimer.app.MainActivity
import com.hefimer.app.R

/**
 * Lightweight 4x1 Home Screen widget giving 1-tap access to Receive, QR Scanner, and Quick Send.
 */
class HefimerWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        appWidgetIds.forEach { widgetId ->
            updateAppWidget(context, appWidgetManager, widgetId)
        }
    }

    companion object {
        const val ACTION_OPEN_RECEIVE = "com.hefimer.app.ACTION_OPEN_RECEIVE"
        const val ACTION_SCAN_QR = "com.hefimer.app.ACTION_SCAN_QR"
        const val ACTION_SEND_CLIPBOARD = "com.hefimer.app.ACTION_SEND_CLIPBOARD"
        const val ACTION_OPEN_SEND = "com.hefimer.app.ACTION_OPEN_SEND"

        private fun actionPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                this.action = action
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            return PendingIntent.getActivity(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun updateAppWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_hefimer).apply {
                setOnClickPendingIntent(R.id.widget_logo, actionPendingIntent(context, Intent.ACTION_MAIN, 100))
                setOnClickPendingIntent(R.id.widget_btn_receive, actionPendingIntent(context, ACTION_OPEN_RECEIVE, 101))
                setOnClickPendingIntent(R.id.widget_btn_qr, actionPendingIntent(context, ACTION_SCAN_QR, 102))
                setOnClickPendingIntent(R.id.widget_btn_send, actionPendingIntent(context, ACTION_OPEN_SEND, 103))
            }
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
