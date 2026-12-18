package com.memio.notes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Aviso de cambios en las listas compartidas con la app cerrada.
 * Cada 15 minutos (lo mínimo que permite Android, y solo con internet) [ListWatchWorker] trae las listas
 * y, si otra persona cambió algo, actualiza la nota y el widget y muestra una notificación.
 * Con la app abierta no hace falta: los cambios llegan al instante por [Cloud.listen].
 */
object ListWatcher {
    private const val WORK = "shared_list_watch"
    private const val CHANNEL = "shared_lists"
    private const val MAX_LINES = 4

    /** Lo marca MainActivity: con la app a la vista no se muestran avisos. */
    @Volatile var appVisible = false

    fun schedule(context: Context) {
        val request = PeriodicWorkRequest.Builder(ListWatchWorker::class.java, 15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    fun hasSharedLists(context: Context): Boolean {
        val notes = NoteStore.all(context)
        return (0 until notes.length()).any { notes.optJSONObject(it)?.optString("shared")?.isNotEmpty() == true }
    }

    /** Líneas del aviso: «✓ fideos», «☐ vino», «+ arroz», «− pan». */
    fun describe(context: Context, before: List<NoteStore.Block>, after: List<NoteStore.Block>): List<String> {
        val old = before.filterIsInstance<NoteStore.Block.Task>().associateBy { it.id }
        val new = after.filterIsInstance<NoteStore.Block.Task>()
        val lines = mutableListOf<String>()
        new.forEach { task ->
            val previous = old[task.id]
            when {
                previous == null -> lines += "+ ${task.text}"
                !previous.done && task.done -> lines += "✓ ${task.text}"
                previous.done && !task.done -> lines += "☐ ${task.text}"
            }
        }
        val kept = new.map { it.id }.toSet()
        old.values.filter { it.id !in kept }.forEach { lines += "− ${it.text}" }
        if (lines.isEmpty()) return listOf(context.getString(R.string.list_changed_generic))
        if (lines.size <= MAX_LINES) return lines
        return lines.take(MAX_LINES - 1) + context.getString(R.string.list_changed_more, lines.size - (MAX_LINES - 1))
    }

    /** Nombre corto de la lista: su primera línea, sin la casilla. */
    fun listName(context: Context, blocks: List<NoteStore.Block>): String {
        val first = blocks.firstNotNullOfOrNull {
            when (it) {
                is NoteStore.Block.Text -> it.text.lineSequence().firstOrNull { line -> line.isNotBlank() }
                is NoteStore.Block.Task -> it.text.takeIf { text -> text.isNotBlank() }
                is NoteStore.Block.Image -> null
            }
        }
        return first?.trim()?.take(40) ?: context.getString(R.string.list_changed_untitled)
    }

    fun notify(context: Context, change: Cloud.ListChange) {
        if (appVisible) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.list_changes_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = context.getString(R.string.list_changes_channel_description)
        })
        val id = ("list/" + change.noteId).hashCode()
        val open = Intent(context, MainActivity::class.java)
            .putExtra("open_note", change.noteId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val title = context.getString(R.string.list_changed_title, change.name)
        val text = change.lines.joinToString("\n")
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(change.lines.joinToString(" · "))
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .build()
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // Sin permiso de notificaciones: la nota igual quedó actualizada.
        }
    }
}

/** Revisión periódica de las listas compartidas (ver [ListWatcher]). */
class ListWatchWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        if (!ListWatcher.hasSharedLists(applicationContext)) {
            ListWatcher.cancel(applicationContext)
            return Result.success()
        }
        val changes = try { Cloud.fetchChanges(applicationContext) } catch (_: Exception) { emptyList() }
        changes.forEach { ListWatcher.notify(applicationContext, it) }
        return Result.success()
    }
}
