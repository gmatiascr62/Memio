package com.memio.notes

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle

/**
 * Recibe los toques del widget sin mostrar nada: tilda una tarea o abre la nota.
 * Los ítems de un widget deslizable comparten un solo PendingIntent, así que pasan por acá.
 */
class WidgetActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val noteId = intent.getStringExtra("note_id")
        val taskId = intent.getStringExtra("task_id")
        if (intent.getStringExtra("action") == "toggle" && noteId != null && taskId != null) {
            NoteStore.updateTask(this, noteId, taskId) { it.copy(done = !it.done) }
        } else {
            startActivity(Intent(this, MainActivity::class.java)
                .putExtra("widget_id", intent.getIntExtra("widget_id", AppWidgetManager.INVALID_APPWIDGET_ID))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }
        finish()
    }
}
