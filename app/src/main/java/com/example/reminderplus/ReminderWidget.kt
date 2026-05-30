package com.example.reminderplus

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews

class ReminderWidgetProvider : AppWidgetProvider() {

    override fun onReceive(
        context: Context,
        intent: Intent?
    ) {
        if (intent?.action == ACTION_REFRESH_REMINDERS) {
            val widgetId =
                intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID
                )

            showRefreshMessage(context, widgetId, "Refreshing.")

            val pendingResult = goAsync()

            Thread {
                try {
                    sleepQuietly(REFRESH_FRAME_DELAY_MS)
                    showRefreshMessage(context.applicationContext, widgetId, "Refreshing..")
                    sleepQuietly(REFRESH_FRAME_DELAY_MS)
                    showRefreshMessage(context.applicationContext, widgetId, "Refreshing...")
                    GoogleTasksBackgroundRefresher.refreshCacheFromApi(context.applicationContext)
                    showRefreshMessage(context.applicationContext, widgetId, "Updated")
                    sleepQuietly(UPDATED_VISIBLE_MS)
                } finally {
                    ReminderWidgetUpdater.updateAll(context.applicationContext)
                    pendingResult.finish()
                }
            }.start()
            return
        }

        super.onReceive(context, intent)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { widgetId ->
            renderWidget(context, appWidgetManager, widgetId)
        }
    }

    companion object {
        private const val ACTION_REFRESH_REMINDERS =
            "com.example.reminderplus.ACTION_REFRESH_WIDGET_REMINDERS"
        private const val REFRESH_FRAME_DELAY_MS = 250L
        private const val UPDATED_VISIBLE_MS = 650L

        fun renderWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            widgetId: Int,
            statusMessage: String? = null
        ) {
            val views = RemoteViews(context.packageName, R.layout.reminder_widget)
            val allTasks = TaskCache.loadTasksAnyAge(context)

            val openAppIntent =
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }

            val pendingIntent = PendingIntent.getActivity(
                context,
                widgetId,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)

            val refreshIntent =
                Intent(context, ReminderWidgetProvider::class.java).apply {
                    action = ACTION_REFRESH_REMINDERS
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                }

            val refreshPendingIntent = PendingIntent.getBroadcast(
                context,
                widgetId,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            views.setOnClickPendingIntent(R.id.widget_refresh_hitbox, refreshPendingIntent)
            views.setContentDescription(R.id.widget_refresh_hitbox, "Refresh reminders")

            val widgetTasks =
                allTasks.filter { it.isOverdue() || it.isDueToday() || it.dueDate == null }
                    .sortedWith(
                        compareBy<GoogleTaskItem> { it.dueSortMillis() }
                            .thenBy { it.taskListTitle.lowercase() }
                            .thenBy { it.title.lowercase() }
                    )

            if (widgetTasks.isEmpty()) {
                views.setInt(
                    R.id.widget_root,
                    "setBackgroundResource",
                    R.drawable.reminder_widget_transparent_bg
                )
                views.setViewVisibility(R.id.widget_header, View.GONE)
                views.setViewVisibility(R.id.widget_status, View.GONE)
                views.setViewVisibility(R.id.widget_refresh_hitbox, View.VISIBLE)
                views.setFloat(R.id.widget_refresh_hitbox, "setAlpha", 0f)
                views.setViewVisibility(R.id.widget_reminder_name, View.VISIBLE)
                views.setTextViewText(R.id.widget_reminder_name, "Todo:")
                views.setFloat(R.id.widget_reminder_name, "setAlpha", 0f)
                views.setViewVisibility(R.id.widget_task_2, View.GONE)
                views.setViewVisibility(R.id.widget_task_3, View.GONE)
                views.setViewVisibility(R.id.widget_task_4, View.GONE)
                views.setViewVisibility(R.id.widget_meta, View.GONE)
            } else {
                views.setInt(
                    R.id.widget_root,
                    "setBackgroundResource",
                    R.drawable.reminder_widget_transparent_bg
                )
                views.setViewVisibility(R.id.widget_header, View.GONE)
                views.setViewVisibility(R.id.widget_status, View.GONE)
                views.setViewVisibility(R.id.widget_refresh_hitbox, View.VISIBLE)
                views.setFloat(R.id.widget_refresh_hitbox, "setAlpha", 1f)
                views.setViewVisibility(R.id.widget_reminder_name, View.VISIBLE)
                views.setTextViewText(R.id.widget_reminder_name, "Todo:")
                views.setFloat(R.id.widget_reminder_name, "setAlpha", 1f)
                bindTaskRow(views, R.id.widget_task_2, widgetTasks.getOrNull(0))
                bindTaskRow(views, R.id.widget_task_3, widgetTasks.getOrNull(1))
                bindTaskRow(views, R.id.widget_task_4, widgetTasks.getOrNull(2))

                val remainingCount = widgetTasks.size - 3
                if (remainingCount > 0) {
                    views.setViewVisibility(R.id.widget_meta, View.VISIBLE)
                    views.setTextViewText(R.id.widget_meta, "+$remainingCount more")
                } else {
                    views.setViewVisibility(R.id.widget_meta, View.GONE)
                }
            }

            if (statusMessage != null) {
                views.setViewVisibility(R.id.widget_status, View.VISIBLE)
                views.setTextViewText(R.id.widget_status, statusMessage)
                views.setFloat(R.id.widget_status, "setAlpha", 1f)
            }

            appWidgetManager.updateAppWidget(widgetId, views)
        }

        private fun showRefreshMessage(
            context: Context,
            widgetId: Int,
            message: String
        ) {
            val manager = AppWidgetManager.getInstance(context)
            val ids =
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
                    manager.getAppWidgetIds(
                        ComponentName(context, ReminderWidgetProvider::class.java)
                    )
                } else {
                    intArrayOf(widgetId)
                }

            ids.forEach { id ->
                renderWidget(context, manager, id, message)
            }
        }

        private fun sleepQuietly(durationMillis: Long) {
            try {
                Thread.sleep(durationMillis)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        private fun bindTaskRow(
            views: RemoteViews,
            rowId: Int,
            task: GoogleTaskItem?
        ) {
            if (task == null) {
                views.setViewVisibility(rowId, View.GONE)
            } else {
                views.setViewVisibility(rowId, View.VISIBLE)
                views.setTextViewText(rowId, formatTaskRow(task))
            }
        }

        private fun formatTaskRow(task: GoogleTaskItem): String {
            return "- ${task.title}"
        }
    }
}

object ReminderWidgetUpdater {

    fun updateAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(
            ComponentName(context, ReminderWidgetProvider::class.java)
        )
        ids.forEach { id ->
            ReminderWidgetProvider.renderWidget(context, manager, id)
        }
    }
}
