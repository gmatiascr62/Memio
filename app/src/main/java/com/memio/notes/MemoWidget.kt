package com.memio.notes

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.widget.RemoteViews

class MemoWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        claimPendingPin(context, ids)
        ids.forEach { update(context, manager, it) }
    }

    /** Vincula un widget recién agregado con la nota de «Fijar», aunque el inicio no haya avisado. */
    private fun claimPendingPin(context: Context, ids: IntArray) {
        val prefs = NoteStore.prefs(context)
        val noteId = prefs.getString("pending_pin", null) ?: return
        val recent = System.currentTimeMillis() - prefs.getLong("pending_pin_at", 0) < PIN_WINDOW_MS
        val target = ids.firstOrNull { prefs.getString("linked_$it", null) == null }
        if (recent && target == null) return
        val edit = prefs.edit().remove("pending_pin").remove("pending_pin_at")
        if (recent && target != null) edit.putString("linked_$target", noteId)
        edit.commit()
    }
    companion object {
        private const val PIN_WINDOW_MS = 2 * 60 * 1000L
        val colors = intArrayOf(
            Color.rgb(255,241,154), Color.rgb(255,192,213),
            Color.rgb(174,226,255), Color.rgb(193,238,190), Color.WHITE
        )
        private val backgrounds = intArrayOf(R.drawable.note_color_0, R.drawable.note_color_1, R.drawable.note_color_2, R.drawable.note_color_3, R.drawable.note_color_4)

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            manager.getAppWidgetIds(ComponentName(context, MemoWidget::class.java)).forEach { update(context, manager, it) }
        }

        /** Dibuja el widget: una lista deslizable con el texto y las imágenes de la nota vinculada. */
        fun update(context: Context, manager: AppWidgetManager, id: Int) {
            val note = NoteStore.linkedNote(context, id)
            val color = (note?.optInt("color", 0) ?: 0).coerceIn(colors.indices)
            val views = RemoteViews(context.packageName, R.layout.widget_note)
            views.setInt(R.id.widget_root, "setBackgroundResource", backgrounds[color])
            val adapter = Intent(context, NoteWidgetService::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            // Un Uri distinto por widget para que el sistema no reutilice la lista de otro widget.
            adapter.data = Uri.parse(adapter.toUri(Intent.URI_INTENT_SCHEME))
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.note_list, adapter)
            views.setEmptyView(R.id.note_list, R.id.note_empty)
            val open = Intent(context, MainActivity::class.java)
                .putExtra("widget_id", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            // Cada ítem agrega "action" (abrir o tildar) a esta plantilla; por eso tiene que ser mutable.
            val itemAction = Intent(context, WidgetActionActivity::class.java)
                .putExtra("widget_id", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            views.setPendingIntentTemplate(R.id.note_list,
                PendingIntent.getActivity(context, id * 2, itemAction, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE))
            val openApp = PendingIntent.getActivity(context, id * 2 + 1, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.note_empty, openApp)
            views.setOnClickPendingIntent(R.id.widget_brand, openApp)
            manager.updateAppWidget(id, views)
            manager.notifyAppWidgetViewDataChanged(id, R.id.note_list)
        }
    }
    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val edit = NoteStore.prefs(context).edit()
        appWidgetIds.forEach { edit.remove("linked_$it") }
        edit.apply()
    }
}
