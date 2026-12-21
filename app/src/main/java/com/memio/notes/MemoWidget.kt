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

        /** Adornos de la nota ("deco" en el JSON): sin adorno, chinche o cinta. */
        const val DECO_NONE = 0
        const val DECO_PIN = 1
        const val DECO_TAPE = 2
        /** Colores del adorno ("deco_color"): rosa, celeste, verde, lila y naranja. */
        val decoColors = intArrayOf(
            Color.rgb(250,160,190), Color.rgb(132,200,240), Color.rgb(150,215,140), Color.rgb(195,165,238), Color.rgb(250,182,112)
        )
        private val pins = intArrayOf(R.drawable.deco_pin_0, R.drawable.deco_pin_1, R.drawable.deco_pin_2, R.drawable.deco_pin_3, R.drawable.deco_pin_4)
        private val tapes = intArrayOf(R.drawable.deco_tape_0, R.drawable.deco_tape_1, R.drawable.deco_tape_2, R.drawable.deco_tape_3, R.drawable.deco_tape_4)

        fun deco(note: org.json.JSONObject?): Int = (note?.optInt("deco", DECO_NONE) ?: DECO_NONE).let { if (it in DECO_PIN..DECO_TAPE) it else DECO_NONE }
        fun decoColor(note: org.json.JSONObject?): Int = (note?.optInt("deco_color", 0) ?: 0).coerceIn(decoColors.indices)
        /** Imagen del adorno, o 0 si no tiene. */
        fun decoImage(deco: Int, color: Int): Int = when (deco) {
            DECO_PIN -> pins[color.coerceIn(pins.indices)]
            DECO_TAPE -> tapes[color.coerceIn(tapes.indices)]
            else -> 0
        }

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
            // Con adorno, la nota baja un poco y la primera línea deja lugar a la chinche o la cinta.
            val deco = deco(note)
            val density = context.resources.displayMetrics.density
            views.setViewVisibility(R.id.deco_space, if (deco == DECO_NONE) android.view.View.GONE else android.view.View.VISIBLE)
            views.setViewVisibility(R.id.deco_pin, if (deco == DECO_PIN) android.view.View.VISIBLE else android.view.View.GONE)
            views.setViewVisibility(R.id.deco_tape, if (deco == DECO_TAPE) android.view.View.VISIBLE else android.view.View.GONE)
            if (deco != DECO_NONE) {
                views.setImageViewResource(if (deco == DECO_PIN) R.id.deco_pin else R.id.deco_tape, decoImage(deco, decoColor(note)))
            }
            views.setViewPadding(R.id.note_list, 0, ((if (deco == DECO_NONE) 0 else 18) * density).toInt(), 0, (20 * density).toInt())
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
