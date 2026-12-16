package com.memio.notes

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Recordatorios de tareas con AlarmManager. [sync] es la única fuente de verdad: se llama cada vez
 * que se guardan las notas y programa o cancela las alarmas según lo guardado.
 */
object Reminders {
    const val NONE = "none"
    const val DAILY = "daily"
    const val WEEKLY = "weekly"
    const val MONTHLY = "monthly"

    private const val CHANNEL = "reminders"
    private const val SNOOZE_MS = 10 * 60 * 1000L
    const val ACTION_FIRE = "com.memio.notes.REMINDER_FIRE"
    const val ACTION_DONE = "com.memio.notes.REMINDER_DONE"
    const val ACTION_SNOOZE = "com.memio.notes.REMINDER_SNOOZE"

    /** Texto corto, por ejemplo «🔔 lun 15 dic, 10:00 · semanal». */
    fun label(context: Context, remindAt: Long, repeat: String): String {
        val suffix = when (repeat) {
            DAILY -> context.getString(R.string.repeat_suffix_daily)
            WEEKLY -> context.getString(R.string.repeat_suffix_weekly)
            MONTHLY -> context.getString(R.string.repeat_suffix_monthly)
            else -> ""
        }
        // Formato del idioma del celular: «lun 15 dic, 10:00» o «Mon, Dec 15, 10:00 AM».
        val skeleton = if (android.text.format.DateFormat.is24HourFormat(context)) "EEEdMMMHHmm" else "EEEdMMMhmma"
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton)
        return "🔔 ${SimpleDateFormat(pattern, Locale.getDefault()).format(Date(remindAt))}$suffix"
    }

    /** Próxima vez que tiene que sonar una repetición, después de [now]. */
    fun nextRepeat(remindAt: Long, repeat: String, now: Long): Long {
        val calendar = Calendar.getInstance().apply { timeInMillis = remindAt }
        val field = when (repeat) {
            DAILY -> Calendar.DAY_OF_YEAR
            WEEKLY -> Calendar.WEEK_OF_YEAR
            MONTHLY -> Calendar.MONTH
            else -> return remindAt
        }
        while (calendar.timeInMillis <= now) calendar.add(field, 1)
        return calendar.timeInMillis
    }

    private fun key(noteId: String, taskId: String) = "$noteId/$taskId"

    private fun alarmIntent(context: Context, noteId: String, taskId: String, snooze: Boolean): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(ACTION_FIRE)
            .setData(Uri.parse("memio://reminder/$noteId/$taskId" + if (snooze) "/snooze" else ""))
            .putExtra("note_id", noteId)
            .putExtra("task_id", taskId)
            .putExtra("snooze", snooze)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun schedule(context: Context, at: Long, pending: PendingIntent) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        try {
            if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        } catch (_: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }

    /** Programa las alarmas de todas las tareas pendientes con recordatorio y cancela las que ya no van. */
    fun sync(context: Context) {
        val prefs = NoteStore.prefs(context)
        val now = System.currentTimeMillis()
        val scheduled = mutableSetOf<String>()
        val notes = NoteStore.all(context)
        for (i in 0 until notes.length()) {
            val note = notes.optJSONObject(i) ?: continue
            val noteId = note.optString("id")
            NoteStore.blocks(note).filterIsInstance<NoteStore.Block.Task>().forEach { task ->
                if (task.remindAt <= 0) return@forEach
                if (task.done && task.repeat == NONE) return@forEach
                val at = when {
                    task.remindAt > now -> task.remindAt
                    task.repeat != NONE -> nextRepeat(task.remindAt, task.repeat, now)
                    // Un aviso único que no sonó (celular apagado, app cerrada por el sistema): avisar ya.
                    else -> now + 2000
                }
                schedule(context, at, alarmIntent(context, noteId, task.id, snooze = false))
                scheduled += key(noteId, task.id)
            }
        }
        val alarms = context.getSystemService(AlarmManager::class.java)
        prefs.getStringSet("scheduled_reminders", emptySet()).orEmpty().filter { it !in scheduled }.forEach { old ->
            val (noteId, taskId) = old.split("/", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            alarms.cancel(alarmIntent(context, noteId, taskId, snooze = false))
        }
        prefs.edit().putStringSet("scheduled_reminders", scheduled).apply()
    }

    fun snooze(context: Context, noteId: String, taskId: String) =
        schedule(context, System.currentTimeMillis() + SNOOZE_MS, alarmIntent(context, noteId, taskId, snooze = true))

    fun notificationId(noteId: String, taskId: String) = key(noteId, taskId).hashCode()

    fun notify(context: Context, noteId: String, task: NoteStore.Block.Task) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.reminders_channel), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.reminders_channel_description)
        })
        val id = notificationId(noteId, task.id)
        val open = Intent(context, MainActivity::class.java)
            .putExtra("open_note", noteId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        fun action(action: String) = PendingIntent.getBroadcast(context, id,
            Intent(context, ReminderReceiver::class.java).setAction(action)
                .putExtra("note_id", noteId).putExtra("task_id", task.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val icon = Icon.createWithResource(context, R.drawable.ic_notification)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(task.text)
            .setContentText(context.getString(R.string.reminder_notification))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(icon, context.getString(R.string.done_action), action(ACTION_DONE)).build())
            .addAction(Notification.Action.Builder(icon, context.getString(R.string.snooze_action), action(ACTION_SNOOZE)).build())
            .build()
        manager.notify(id, notification)
    }
}

/** Recibe las alarmas y los botones «✓ Hecho» y «Posponer» de la notificación. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val noteId = intent.getStringExtra("note_id") ?: return
        val taskId = intent.getStringExtra("task_id") ?: return
        val notifications = context.getSystemService(android.app.NotificationManager::class.java)
        when (intent.action) {
            Reminders.ACTION_FIRE -> {
                val task = NoteStore.findTask(context, noteId, taskId) ?: return
                if (intent.getBooleanExtra("snooze", false)) {
                    if (!task.done) Reminders.notify(context, noteId, task)
                    return
                }
                if (task.repeat != Reminders.NONE) {
                    // Las tareas que se repiten se destildan solas para la próxima vez.
                    val next = Reminders.nextRepeat(task.remindAt, task.repeat, System.currentTimeMillis())
                    NoteStore.updateTask(context, noteId, taskId) { it.copy(done = false, remindAt = next) }
                    Reminders.notify(context, noteId, task.copy(done = false))
                } else {
                    // Aviso único: ya sonó, se saca la hora de la tarea.
                    NoteStore.updateTask(context, noteId, taskId) { it.copy(remindAt = 0) }
                    if (!task.done) Reminders.notify(context, noteId, task)
                }
            }
            Reminders.ACTION_DONE -> {
                NoteStore.updateTask(context, noteId, taskId) { it.copy(done = true) }
                notifications.cancel(Reminders.notificationId(noteId, taskId))
            }
            Reminders.ACTION_SNOOZE -> {
                Reminders.snooze(context, noteId, taskId)
                notifications.cancel(Reminders.notificationId(noteId, taskId))
            }
        }
    }
}

/**
 * Las alarmas se borran al reiniciar el celular o actualizar la app: se vuelven a programar.
 * También cuando la persona activa «Alarmas y recordatorios», para que pasen a ser exactas.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> Reminders.sync(context)
        }
    }
}
