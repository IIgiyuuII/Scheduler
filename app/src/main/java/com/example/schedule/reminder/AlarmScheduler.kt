package com.example.schedule.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.schedule.data.EventEntity
import com.example.schedule.domain.ReminderPlan
import com.example.schedule.domain.ReminderPlanner

object AlarmScheduler {
    /**
     * Ставит два будильника: напоминание за N минут и отдельное уведомление в момент начала.
     * Если N = 0, второго будильника нет: напоминание само сработает в момент начала.
     */
    fun schedule(ctx: Context, e: EventEntity) {
        val now = System.currentTimeMillis()
        val prePlan = ReminderPlanner.plan(now, e.startUtcMillis, e.remindMinutes, e.notified)
        if (prePlan is ReminderPlan.At &&
            (e.remindMinutes <= 0 || prePlan.triggerAtMillis < e.startUtcMillis)
        ) {
            scheduleAlarm(ctx, e, prePlan.triggerAtMillis, atStart = false)
        }

        // Уведомление «Событие начинается» нужно только если напоминание стоит раньше старта.
        if (e.remindMinutes > 0) {
            val startPlan = ReminderPlanner.plan(now, e.startUtcMillis, 0, notified = false)
            if (startPlan is ReminderPlan.At) {
                scheduleAlarm(ctx, e, startPlan.triggerAtMillis, atStart = true)
            }
        }
    }

    private fun scheduleAlarm(ctx: Context, e: EventEntity, triggerAtMillis: Long, atStart: Boolean) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = pending(ctx, e.id, e.title, atStart)
        // С Android 12 точные будильники требуют разрешения; без него — неточный
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
        }
    }

    fun cancel(ctx: Context, id: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx, id, "", atStart = false))
        am.cancel(pending(ctx, id, "", atStart = true))
    }

    private fun pending(ctx: Context, id: Long, title: String, atStart: Boolean): PendingIntent {
        val requestCode = if (atStart) -id.toInt() - 1 else id.toInt()
        return PendingIntent.getBroadcast(
            ctx,
            requestCode,
            Intent(ctx, ReminderReceiver::class.java)
                .putExtra("id", id)
                .putExtra("title", title)
                .putExtra("atStart", atStart),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
