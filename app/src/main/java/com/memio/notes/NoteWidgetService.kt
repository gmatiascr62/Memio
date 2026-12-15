package com.memio.notes

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import kotlin.math.min

/** Da al widget las filas de la nota: un ítem por bloque de texto o imagen. */
class NoteWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        NoteFactory(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID))
}

private class NoteFactory(private val context: Context, private val widgetId: Int) : RemoteViewsService.RemoteViewsFactory {
    private var blocks: List<NoteStore.Block> = emptyList()
    private var noteId = ""

    override fun onCreate() {}
    override fun onDestroy() {}

    override fun onDataSetChanged() {
        val note = NoteStore.linkedNote(context, widgetId)
        noteId = note?.optString("id").orEmpty()
        // Sin nota vinculada la lista queda vacía y se ve el texto «Tocá para elegir una nota».
        blocks = if (note == null) emptyList() else NoteStore.blocks(note).ifEmpty { listOf(NoteStore.Block.Text(context.getString(R.string.empty_note))) }
    }

    override fun getCount() = blocks.size

    private fun openNote() = Intent().putExtra("action", "open")

    override fun getViewAt(position: Int): RemoteViews = when (val block = blocks.getOrNull(position)) {
        is NoteStore.Block.Image -> RemoteViews(context.packageName, R.layout.widget_item_image).apply {
            widgetBitmap(block.file)?.let { setImageViewBitmap(R.id.item_image, it) }
            setOnClickFillInIntent(R.id.item_image_row, openNote())
        }
        is NoteStore.Block.Task -> RemoteViews(context.packageName, R.layout.widget_item_task).apply {
            setImageViewResource(R.id.task_check, if (block.done) R.drawable.task_checked else R.drawable.task_unchecked)
            val text = SpannableString(block.text)
            if (block.done) {
                text.setSpan(StrikethroughSpan(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.setSpan(ForegroundColorSpan(Color.argb(130, 56, 44, 25)), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            setTextViewText(R.id.task_text, text)
            if (block.remindAt > 0) {
                setTextViewText(R.id.task_reminder, Reminders.label(context, block.remindAt, block.repeat))
                setViewVisibility(R.id.task_reminder, View.VISIBLE)
            } else {
                setViewVisibility(R.id.task_reminder, View.GONE)
            }
            setOnClickFillInIntent(R.id.task_check, Intent().putExtra("action", "toggle")
                .putExtra("note_id", noteId).putExtra("task_id", block.id))
            setOnClickFillInIntent(R.id.item_task, openNote())
        }
        else -> RemoteViews(context.packageName, R.layout.widget_item_text).apply {
            setTextViewText(R.id.item_text, (block as? NoteStore.Block.Text)?.text ?: "")
            setOnClickFillInIntent(R.id.item_text, openNote())
        }
    }

    /** Copia chica en RGB_565: cada ítem viaja al launcher por binder, que tiene un límite de ~1 MB. */
    private fun widgetBitmap(file: String): Bitmap? {
        val source = NoteStore.loadBitmap(context, file, MAX_WIDTH) ?: return null
        val scale = min(MAX_WIDTH.toFloat() / source.width, MAX_HEIGHT.toFloat() / source.height).coerceAtMost(1f)
        val scaled = Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1), (source.height * scale).toInt().coerceAtLeast(1), true)
        return scaled.copy(Bitmap.Config.RGB_565, false)
    }

    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount() = 3
    override fun getItemId(position: Int) = position.toLong()
    override fun hasStableIds() = false

    companion object {
        const val MAX_WIDTH = 240
        const val MAX_HEIGHT = 360
    }
}
