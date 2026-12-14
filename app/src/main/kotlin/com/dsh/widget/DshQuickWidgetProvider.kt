package com.dsh.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.dsh.AppLanguage
import com.dsh.IncomingShare
import com.dsh.MainActivity
import com.dsh.R

/**
 * Виджет рабочего стола DSH: быстрый запуск нового прямого чата, голосового ввода,
 * режима инкогнито или режима разработки/агента.
 */
class DshQuickWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        for (widgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(widgetId, buildRemoteViews(context))
        }
    }

    companion object {
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, DshQuickWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildRemoteViews(context)
            for (widgetId in ids) {
                manager.updateAppWidget(widgetId, views)
            }
        }

        internal fun buildRemoteViews(context: Context): RemoteViews {
            val localized = AppLanguage.wrap(context)
            return RemoteViews(context.packageName, R.layout.dsh_quick_widget).apply {
                setTextViewText(R.id.widget_label_new_chat, localized.getString(R.string.widget_new_chat))
                setTextViewText(R.id.widget_label_voice, localized.getString(R.string.widget_voice))
                setTextViewText(R.id.widget_label_camera, localized.getString(R.string.widget_camera))
                setTextViewText(R.id.widget_label_incognito, localized.getString(R.string.widget_incognito))
                setTextViewText(R.id.widget_label_code, localized.getString(R.string.widget_code))
                setOnClickPendingIntent(
                    R.id.widget_btn_new_chat,
                    activityPendingIntent(context, IncomingShare.ACTION_NEW_CHAT, 6101),
                )
                setOnClickPendingIntent(
                    R.id.widget_btn_voice,
                    activityPendingIntent(context, IncomingShare.ACTION_VOICE, 6102),
                )
                setOnClickPendingIntent(
                    R.id.widget_btn_camera,
                    activityPendingIntent(context, IncomingShare.ACTION_CAMERA, 6105),
                )
                setOnClickPendingIntent(
                    R.id.widget_btn_incognito,
                    activityPendingIntent(context, IncomingShare.ACTION_INCOGNITO, 6103),
                )
                setOnClickPendingIntent(
                    R.id.widget_btn_code,
                    activityPendingIntent(context, IncomingShare.ACTION_CODE, 6104),
                )
            }
        }

        internal fun activityPendingIntent(
            context: Context,
            action: String,
            requestCode: Int,
        ): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                this.action = action
                putExtra(IncomingShare.EXTRA_INTERNAL_TOKEN, IncomingShare.internalToken(context))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}
