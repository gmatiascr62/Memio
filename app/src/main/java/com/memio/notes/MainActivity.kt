package com.memio.notes

import android.Manifest
import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.graphics.Paint
import android.graphics.Path
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import java.util.Calendar
import kotlin.math.abs
import android.app.AlertDialog
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.DynamicDrawableSpan
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.*
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import com.google.firebase.firestore.ListenerRegistration
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView

class MainActivity : Activity() {
    private val cream = Color.rgb(255, 250, 235)
    private val ink = Color.rgb(66, 48, 32)
    private val cocoa = Color.rgb(109, 75, 53)
    private val danger = Color.rgb(170, 58, 48)
    private val inkTint = Color.argb(28, 66, 48, 32)
    private val doneInk = Color.argb(130, 66, 48, 32)
    private var restyling = false
    /** Se llama cuando el cursor del editor cambia de lugar (para marcar el botón ✓). */
    private var onCursorMoved: (() -> Unit)? = null
    private val prefs by lazy { NoteStore.prefs(this) }
    /** Notas tal como se dibujaron en el inicio, para redibujar si cambiaron con la app en segundo plano (widget, aviso). */
    private var homeNotes: String? = null
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    /** Editor abierto; null mientras se ve la lista de notas. */
    private var editor: Editor? = null
        set(value) { field = value; syncEditorBackCallback() }
    /** true mientras se ve el mosaico con todas las notas; «atrás» vuelve al inicio. */
    private var board = false
        set(value) { field = value; syncEditorBackCallback() }
    /** Desde Android 13 el botón «atrás» del editor se atiende con este callback (en Android 16 es la única forma). */
    private var backCallback: Any? = null
    /** Archivo donde la cámara está guardando la foto. */
    private var pendingCamera: File? = null

    /** [base] y [baseColor]: la nota guardada al abrir el editor, para subir solo lo que cambió si es compartida. */
    private class Editor(val noteId: String?, val fromWidget: Int, val input: EditText, var color: Int, val initial: String,
                         val base: List<NoteStore.Block>, val baseColor: Int) {
        /** Adorno elegido (chinche o cinta) y su color; es solo de este teléfono, no se comparte. */
        var deco = MemoWidget.DECO_NONE
        var decoColor = 0
        var initialDeco = "0|0"
        fun decoChanged() = "$deco|$decoColor" != initialDeco
    }

    /** Escuchas de las listas compartidas mientras la app está a la vista. */
    private var cloudListeners: List<ListenerRegistration> = emptyList()
    private var started = false
    private var homeScroll: ScrollView? = null
    /** Parte de abajo de la pantalla principal: botón «Quitar publicidad» y banner. */
    private var adBar: LinearLayout? = null
    private var adView: AdView? = null
    private var adFreeShown = false
    private var purchasesListener: (() -> Unit)? = null

    /** Imagen dentro del texto del editor; [file] es el nombre guardado en la nota. */
    private class NoteImageSpan(drawable: Drawable, val file: String) : ImageSpan(drawable, DynamicDrawableSpan.ALIGN_BOTTOM)

    /** Casilla al principio de una línea de tarea; guarda los datos de la tarea. */
    private inner class TaskSpan(val id: String, var done: Boolean, var remindAt: Long, var repeat: String) : ReplacementSpan() {
        private val radius = dp(10).toFloat()

        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            fm?.let { paint.getFontMetricsInt(it) }
            return dp(34) + if (remindAt > 0) dp(22) else 0
        }

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float,
                          top: Int, y: Int, bottom: Int, paint: Paint) {
            val cx = x + dp(2) + radius
            val cy = y + (paint.ascent() + paint.descent()) / 2
            val brush = Paint(Paint.ANTI_ALIAS_FLAG)
            if (done) {
                brush.color = cocoa
                canvas.drawCircle(cx, cy, radius, brush)
                brush.color = Color.WHITE
                brush.style = Paint.Style.STROKE
                brush.strokeWidth = dp(2).toFloat()
                brush.strokeCap = Paint.Cap.ROUND
                brush.strokeJoin = Paint.Join.ROUND
                canvas.drawPath(Path().apply {
                    moveTo(cx - radius * 0.45f, cy + radius * 0.05f)
                    lineTo(cx - radius * 0.12f, cy + radius * 0.38f)
                    lineTo(cx + radius * 0.48f, cy - radius * 0.3f)
                }, brush)
            } else {
                brush.color = cocoa
                brush.style = Paint.Style.STROKE
                brush.strokeWidth = dp(2).toFloat()
                canvas.drawCircle(cx, cy, radius - dp(1), brush)
            }
            if (remindAt > 0) {
                val bell = Paint(paint).apply { textSize = paint.textSize * 0.7f }
                canvas.drawText("🔔", x + dp(30), y.toFloat(), bell)
            }
        }
    }

    /** Estilos de las tareas tildadas; se recalculan con cada cambio del texto. */
    private class DoneStrike : StrikethroughSpan()
    private class DoneColor(color: Int) : ForegroundColorSpan(color)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = cream
        window.navigationBarColor = cream
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            // window.insetsController falla con NullPointerException si se llama antes de setContentView;
            // decorView crea la vista de la ventana primero.
            window.decorView.windowInsetsController?.setSystemBarsAppearance(light, light)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        adFreeShown = Purchases.adFree(this)
        purchasesListener = {
            val adFree = Purchases.adFree(this)
            if (adFree && !adFreeShown) toast(getString(R.string.thanks_ad_free))
            adFreeShown = adFree
            if (!adFree) Ads.prepare(this) { fillAdBar() }
            fillAdBar()
        }
        Purchases.onChanged = purchasesListener
        Purchases.connect(this)
        if (!Purchases.adFree(this)) Ads.prepare(this) { fillAdBar() }
        widgetId = intent.getIntExtra("widget_id", AppWidgetManager.INVALID_APPWIDGET_ID)
        pendingCamera = savedInstanceState?.getString("pending_camera")?.let { File(it) }
        // Si Android cerró la app mientras estaba abierta la cámara o la galería, se recupera el borrador.
        val draft = savedInstanceState?.getString("draft_blocks")
        if (savedInstanceState != null && draft != null) {
            showEditor(savedInstanceState.getString("draft_note_id"),
                savedInstanceState.getInt("draft_from_widget", AppWidgetManager.INVALID_APPWIDGET_ID),
                NoteStore.blocksFromJson(JSONArray(draft)), savedInstanceState.getInt("draft_color"),
                savedInstanceState.getString("draft_initial") ?: "")
            return
        }
        showHome()
        if (savedInstanceState == null && handleJoinLink(intent)) return
        val openNote = intent.getStringExtra("open_note")
        if (savedInstanceState == null && openNote != null) {
            window.decorView.post { if (NoteStore.indexOf(notes(), openNote) >= 0) editNote(openNote) }
            return
        }
        if (savedInstanceState == null && widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            val linked = prefs.getString("linked_$widgetId", null)
            window.decorView.post {
                if (linked != null && NoteStore.indexOf(notes(), linked) >= 0) editNote(linked, widgetId) else chooseNote(widgetId)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingCamera?.let { outState.putString("pending_camera", it.path) }
        editor?.let {
            outState.putString("draft_note_id", it.noteId)
            outState.putInt("draft_from_widget", it.fromWidget)
            outState.putString("draft_blocks", NoteStore.blocksToJson(readBlocks(it.input.text)).toString())
            outState.putInt("draft_color", it.color)
            outState.putString("draft_initial", it.initial)
        }
    }

    private fun syncEditorBackCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val current = backCallback as OnBackInvokedCallback?
        val needed = editor != null || board
        if (needed && current == null) {
            val callback = OnBackInvokedCallback { if (editor != null) saveEditor() else showHome() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            backCallback = callback
        } else if (!needed && current != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(current)
            backCallback = null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editor != null) {
            saveEditor()
        } else if (board) {
            showHome()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    /** Desde Android 15 la app se dibuja de borde a borde: dejamos espacio para las barras del sistema y el teclado. */
    private fun applySystemBarPadding(root: View, left: Int, top: Int, right: Int, bottom: Int) {
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Antes de Android 15 el teclado ya achica la ventana (adjustResize); sumarlo acá lo duplicaría.
                val types = if (Build.VERSION.SDK_INT >= 35) WindowInsets.Type.systemBars() or WindowInsets.Type.ime()
                            else WindowInsets.Type.systemBars()
                val bars = insets.getInsets(types)
                v.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(left + insets.systemWindowInsetLeft, top + insets.systemWindowInsetTop,
                    right + insets.systemWindowInsetRight, bottom + insets.systemWindowInsetBottom)
            }
            insets
        }
    }

    private fun notes(): JSONArray = NoteStore.all(this)

    private fun save(notes: JSONArray) = NoteStore.saveAll(this, notes)

    private fun label(text: String, size: Float, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(ink)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    /** Motivo corto de un error de la nube, en el idioma del celular. */
    private fun cloudError(error: Exception) =
        getString((error as? Cloud.CloudException)?.reason ?: R.string.no_connection)

    /** Botón redondeado y plano; por defecto, blanco translúcido para que tome el color de la nota. */
    private fun pillButton(text: CharSequence, textColor: Int, fill: Int = Color.argb(115, 255, 255, 255),
                           size: Float = 15f, radius: Int = 14, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(textColor)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            val shape = GradientDrawable().apply { setColor(fill); cornerRadius = dp(radius).toFloat() }
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(50, 66, 48, 32)), shape, null)
            setOnClickListener { onClick() }
        }

    /** Botón de las tarjetas: ícono grande arriba y texto abajo. */
    private fun actionButton(icon: String, text: String, textColor: Int, onClick: () -> Unit): TextView {
        val label = SpannableString("$icon\n$text").apply {
            setSpan(RelativeSizeSpan(1.4f), 0, icon.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return pillButton(label, textColor, size = 13f, onClick = onClick).apply { setLineSpacing(dp(2).toFloat(), 1f) }
    }

    private fun actionParams(first: Boolean) =
        LinearLayout.LayoutParams(0, dp(60), 1f).apply { if (!first) marginStart = dp(6) }

    private fun noteBackground(color: Int) =
        GradientDrawable().apply { setColor(MemoWidget.colors[color]); cornerRadius = dp(18).toFloat() }

    private fun styleTaskText(view: TextView, done: Boolean) {
        view.paintFlags = if (done) view.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else view.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
        view.setTextColor(if (done) doneInk else ink)
    }

    /** Fila de tarea: casilla, texto y, si tiene, la hora del recordatorio. Con [noteId] la casilla se puede tocar. */
    private fun taskRow(task: NoteStore.Block.Task, noteId: String?): LinearLayout {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(2), 0, dp(2)) }
        val check = ImageView(this).apply {
            setImageResource(if (task.done) R.drawable.task_checked else R.drawable.task_unchecked)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            contentDescription = getString(R.string.tick_task)
        }
        row.addView(check, LinearLayout.LayoutParams(dp(34), dp(34)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = label(task.text, 18f).also { styleTaskText(it, task.done) }
        texts.addView(title)
        if (task.remindAt > 0) texts.addView(label(Reminders.label(this, task.remindAt, task.repeat), 12f).apply { alpha = 0.7f })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        if (noteId != null) check.setOnClickListener {
            val updated = NoteStore.updateTask(this, noteId, task.id) { it.copy(done = !it.done) } ?: return@setOnClickListener
            check.setImageResource(if (updated.done) R.drawable.task_checked else R.drawable.task_unchecked)
            styleTaskText(title, updated.done)
        }
        return row
    }

    /** Texto, tareas e imágenes de una nota, en orden; el texto va centrado como en el widget. */
    private fun noteContent(blocks: List<NoteStore.Block>, width: Int, noteId: String? = null): LinearLayout {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (blocks.isEmpty()) content.addView(label(getString(R.string.empty_note), 19f).apply { gravity = Gravity.CENTER })
        blocks.forEach { block ->
            when (block) {
                is NoteStore.Block.Text -> content.addView(label(block.text, 19f).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, dp(4))
                })
                is NoteStore.Block.Task -> content.addView(taskRow(block, noteId),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                is NoteStore.Block.Image -> {
                    val maxWidth = (width * IMAGE_FRACTION).toInt()
                    val bitmap = NoteStore.loadBitmap(this, block.file, maxWidth) ?: return@forEach
                    val (w, h) = imageSize(bitmap, maxWidth)
                    content.addView(ImageView(this).apply {
                        // Esquinas redondeadas dibujadas en la imagen: también salen así al compartir.
                        setImageDrawable(RoundedBitmapDrawableFactory.create(resources, bitmap).apply {
                            cornerRadius = dp(8) * bitmap.width.toFloat() / w
                        })
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = getString(R.string.note_image)
                    }, LinearLayout.LayoutParams(w, h).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        setMargins(0, dp(6), 0, dp(6))
                    })
                }
            }
        }
        return content
    }

    private fun cardContentWidth() = resources.displayMetrics.widthPixels - dp(20 * 2 + 18 * 2)

    private fun showHome() {
        editor = null
        board = false
        onCursorMoved = null
        homeNotes = prefs.getString("all_notes", "[]")
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cream)
        }
        applySystemBarPadding(root, dp(20), dp(24), dp(20), dp(16))
        root.addView(label(getString(R.string.home_title), 30f, true))
        root.addView(label(getString(R.string.home_subtitle), 15f).apply {
            setPadding(0, dp(6), 0, dp(18))
        })
        root.addView(pillButton(getString(R.string.new_note_button), Color.WHITE, fill = cocoa, size = 17f, radius = 16) { editNote(null) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)))
        val previousScroll = homeScroll?.scrollY ?: 0
        val scroll = ScrollView(this)
        homeScroll = scroll
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val all = notes()
        if (all.length() == 0) {
            list.addView(label(getString(R.string.no_notes), 17f).apply {
                setPadding(0, dp(36), 0, 0)
            })
        }
        for (i in 0 until all.length()) {
            val note = all.optJSONObject(i) ?: continue
            val noteId = note.optString("id")
            val color = note.optInt("color", 0).coerceIn(MemoWidget.colors.indices)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(16), dp(18), dp(12))
                elevation = dp(3).toFloat()
                background = noteBackground(color)
            }
            if (note.optString("shared").isNotEmpty()) {
                card.addView(label(getString(if (note.optBoolean("owner")) R.string.shared_by_me else R.string.shared_with_me), 12f, true).apply {
                    alpha = 0.7f
                    setPadding(0, 0, 0, dp(6))
                })
            }
            card.addView(noteContent(NoteStore.blocks(note), cardContentWidth(), noteId).apply {
                minimumHeight = dp(65)
                gravity = Gravity.CENTER
                setOnClickListener { editNote(noteId) }
            })
            val actions = LinearLayout(this).apply { setPadding(0, dp(10), 0, 0) }
            actions.addView(actionButton("✎", getString(R.string.edit), ink) { editNote(noteId) }, actionParams(true))
            actions.addView(actionButton("📌", getString(R.string.pin), ink) { pinNote(noteId) }, actionParams(false))
            actions.addView(actionButton("📤", getString(R.string.share), ink) { shareMenu(noteId) }, actionParams(false))
            val deleteMessage = when {
                note.optString("shared").isEmpty() -> getString(R.string.delete_note_question)
                note.optBoolean("owner") -> getString(R.string.delete_shared_owner)
                else -> getString(R.string.delete_shared_member)
            }
            actions.addView(actionButton("🗑", getString(R.string.delete), danger) {
                AlertDialog.Builder(this@MainActivity).setMessage(deleteMessage)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        deleteNote(noteId)
                        showHome()
                    }.show()
            }, actionParams(false))
            card.addView(actions)
            list.addView(decorated(note, card, 40), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, dp(10), 0, dp(10))
            })
        }
        scroll.addView(list)
        scroll.post { scroll.scrollTo(0, previousScroll) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(label(getString(R.string.pin_hint), 13f))
        val bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bar)
        adBar = bar
        fillAdBar()
        setContentView(root)
    }

    /** Muestra el botón «Quitar publicidad» y el banner, salvo que ya se haya pagado. */
    private fun fillAdBar() {
        val bar = adBar ?: return
        bar.removeAllViews()
        if (Purchases.adFree(this)) {
            adView?.destroy()
            adView = null
            return
        }
        val price = Purchases.price()
        val text = if (price != null) getString(R.string.remove_ads_price, price) else getString(R.string.remove_ads)
        bar.addView(pillButton(text, ink, fill = inkTint, size = 14f) {
            if (!Purchases.buy(this)) {
                Purchases.connect(this)
                toast(getString(R.string.store_unavailable))
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(8) })
        if (Ads.ready && Ads.privacyOptionsRequired(this)) {
            bar.addView(label(getString(R.string.privacy_options), 12f).apply {
                gravity = Gravity.CENTER
                alpha = 0.7f
                setPadding(0, dp(6), 0, 0)
                setOnClickListener { Ads.showPrivacyOptions(this@MainActivity) }
            })
        }
        if (Ads.ready) {
            val banner = adView ?: AdView(this).apply {
                adUnitId = getString(R.string.admob_banner_id)
                // Banner adaptable: ocupa el ancho disponible (la pantalla menos los márgenes).
                val widthDp = ((resources.displayMetrics.widthPixels - dp(40)) / resources.displayMetrics.density).toInt()
                setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(this@MainActivity, widthDp))
                loadAd(AdRequest.Builder().build())
            }.also { adView = it }
            (banner.parent as? ViewGroup)?.removeView(banner)
            bar.addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
                gravity = Gravity.CENTER_HORIZONTAL
            })
        }
    }

    override fun onResume() {
        super.onResume()
        adView?.resume()
    }

    override fun onPause() {
        adView?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        adView?.destroy()
        adView = null
        if (Purchases.onChanged === purchasesListener) Purchases.onChanged = null
        super.onDestroy()
    }

    private fun deleteNote(noteId: String) {
        notes().let { it.optJSONObject(NoteStore.indexOf(it, noteId)) }?.let { note ->
            val listId = note.optString("shared")
            if (listId.isNotEmpty()) {
                if (note.optBoolean("owner")) Cloud.stopSharing(this, listId) else Cloud.leave(this, listId)
            }
        }
        val updated = notes()
        val index = NoteStore.indexOf(updated, noteId)
        if (index < 0) return
        updated.remove(index)
        val manager = AppWidgetManager.getInstance(this)
        manager.getAppWidgetIds(ComponentName(this, MemoWidget::class.java)).forEach { id ->
            if (prefs.getString("linked_$id", null) == noteId) prefs.edit().remove("linked_$id").apply()
        }
        save(updated)
    }

    /**
     * Abre el editor de la nota con ese [noteId], o de una nota nueva si es null.
     * Si se abre desde un widget ([fromWidget]), ofrece cambiar la nota que muestra.
     */
    private fun editNote(noteId: String?, fromWidget: Int = AppWidgetManager.INVALID_APPWIDGET_ID) {
        val all = notes()
        val existing = noteId?.let { all.optJSONObject(NoteStore.indexOf(all, it)) }
        val blocks = existing?.let { NoteStore.blocks(it) } ?: emptyList()
        val color = (existing?.optInt("color", 0) ?: 0).coerceIn(MemoWidget.colors.indices)
        // Sin [initial]: se toma tal como queda en el editor, así cerrar sin tocar nada no pregunta si descartar.
        showEditor(existing?.optString("id"), fromWidget, blocks, color, null)
    }

    private fun snapshot(blocks: List<NoteStore.Block>, color: Int) = "$color|${NoteStore.blocksToJson(blocks)}"

    private fun editorImageWidth() = resources.displayMetrics.widthPixels - dp(16 * 2 + 16 * 2 + 4)

    /** Tamaño en pantalla de una foto: [maxWidth] de ancho, sin pasar de 1,5 veces ese ancho de alto. */
    private fun imageSize(bitmap: Bitmap, maxWidth: Int): Pair<Int, Int> {
        val scale = minOf(maxWidth.toFloat() / bitmap.width, maxWidth * 1.5f / bitmap.height)
        return (bitmap.width * scale).toInt().coerceAtLeast(1) to (bitmap.height * scale).toInt().coerceAtLeast(1)
    }

    private fun imageSpan(file: String): NoteImageSpan {
        val width = (editorImageWidth() * IMAGE_FRACTION).toInt()
        val bitmap = NoteStore.loadBitmap(this, file, width)
        val drawable: Drawable = if (bitmap != null) {
            val (w, h) = imageSize(bitmap, width)
            BitmapDrawable(resources, bitmap).apply { setBounds(0, 0, w, h) }
        } else {
            ColorDrawable(inkTint).apply { setBounds(0, 0, width, width) }
        }
        return NoteImageSpan(drawable, file)
    }

    /** Convierte los bloques en texto editable: cada imagen y cada tarea van en su propia línea. */
    private fun toEditable(blocks: List<NoteStore.Block>): SpannableStringBuilder {
        val text = SpannableStringBuilder()
        blocks.forEach { block ->
            if (text.isNotEmpty() && text[text.length - 1] != '\n') text.append('\n')
            when (block) {
                is NoteStore.Block.Text -> text.append(block.text)
                is NoteStore.Block.Task -> {
                    val start = text.length
                    text.append(TASK_CHAR)
                    text.setSpan(TaskSpan(block.id, block.done, block.remindAt, block.repeat), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    text.append(block.text)
                }
                is NoteStore.Block.Image -> {
                    val start = text.length
                    text.append(IMAGE_CHAR)
                    text.setSpan(imageSpan(block.file), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    text.append('\n')
                }
            }
        }
        return text
    }

    private fun clean(part: CharSequence) = part.toString().replace(IMAGE_CHAR.toString(), "").replace(TASK_CHAR.toString(), "")

    /** Lee el texto del editor línea por línea y lo separa en bloques de texto, tarea e imagen, en orden. */
    private fun readBlocks(text: Spanned): List<NoteStore.Block> {
        val blocks = mutableListOf<NoteStore.Block>()
        val buffer = StringBuilder()
        fun flush() {
            val part = buffer.toString().trim('\n')
            if (part.isNotBlank()) blocks += NoteStore.Block.Text(part)
            buffer.setLength(0)
        }
        var lineStart = 0
        while (true) {
            val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
            val images = text.getSpans(lineStart, lineEnd, NoteImageSpan::class.java)
                .filter { text.getSpanStart(it) in lineStart until lineEnd && text.getSpanStart(it) < text.getSpanEnd(it) }
                .sortedBy { text.getSpanStart(it) }
            val task = taskSpanAt(text, lineStart)
            if (task != null) {
                flush()
                val title = clean(text.subSequence(lineStart + 1, lineEnd)).trim()
                if (title.isNotEmpty()) blocks += NoteStore.Block.Task(task.id, title, task.done, task.remindAt, task.repeat)
                images.forEach { blocks += NoteStore.Block.Image(it.file) }
            } else {
                var position = lineStart
                images.forEach { image ->
                    buffer.append(clean(text.subSequence(position, text.getSpanStart(image))))
                    flush()
                    blocks += NoteStore.Block.Image(image.file)
                    position = text.getSpanEnd(image)
                }
                buffer.append(clean(text.subSequence(position, lineEnd))).append('\n')
            }
            if (lineEnd >= text.length) break
            lineStart = lineEnd + 1
        }
        flush()
        return blocks
    }

    /** La casilla de la línea que empieza en [lineStart], si esa línea es una tarea. */
    private fun taskSpanAt(text: Spanned, lineStart: Int): TaskSpan? {
        if (lineStart >= text.length || text[lineStart] != TASK_CHAR) return null
        return text.getSpans(lineStart, lineStart + 1, TaskSpan::class.java)
            .firstOrNull { text.getSpanStart(it) == lineStart && text.getSpanEnd(it) == lineStart + 1 }
    }

    private fun lineStartOf(text: CharSequence, position: Int): Int =
        if (position <= 0) 0 else text.lastIndexOf('\n', position - 1) + 1

    private fun lineEndOf(text: CharSequence, position: Int): Int =
        text.indexOf('\n', position).let { if (it < 0) text.length else it }

    private fun newTaskMarker(): SpannableString = SpannableString(TASK_CHAR.toString()).apply {
        setSpan(TaskSpan(UUID.randomUUID().toString(), false, 0, Reminders.NONE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** Tacha las tareas hechas y borra casillas sueltas (por ejemplo, pegadas sin su tarea). */
    private fun restyle(text: Editable) {
        // Borrar una casilla suelta vuelve a disparar el TextWatcher, que llama acá de nuevo.
        if (restyling) return
        restyling = true
        try { restyleNow(text) } finally { restyling = false }
    }

    private fun restyleNow(text: Editable) {
        text.getSpans(0, text.length, DoneStrike::class.java).forEach { text.removeSpan(it) }
        text.getSpans(0, text.length, DoneColor::class.java).forEach { text.removeSpan(it) }
        var i = text.length - 1
        while (i >= 0) {
            if (text[i] == TASK_CHAR && (i != lineStartOf(text, i) || taskSpanAt(text, i) == null)) {
                text.getSpans(i, i + 1, TaskSpan::class.java).forEach { text.removeSpan(it) }
                text.delete(i, i + 1)
            }
            i--
        }
        text.getSpans(0, text.length, TaskSpan::class.java).forEach { span ->
            val start = text.getSpanStart(span)
            if (start < 0 || start >= text.getSpanEnd(span) || !span.done) return@forEach
            val end = lineEndOf(text, start)
            if (end > start + 1) {
                text.setSpan(DoneStrike(), start + 1, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.setSpan(DoneColor(doneInk), start + 1, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /** Vuelve a poner la casilla para que el editor la redibuje (y le recalcule el ancho). */
    private fun refreshSpan(text: Editable, span: TaskSpan) {
        val start = text.getSpanStart(span)
        val end = text.getSpanEnd(span)
        if (start < 0) return
        text.removeSpan(span)
        text.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        restyle(text)
    }

    /**
     * Enter al final de una tarea crea otra tarea debajo; Enter en una tarea vacía termina la lista.
     * [newline] es la posición del salto de línea recién escrito.
     */
    private fun continueList(text: Editable, newline: Int) {
        val previous = lineStartOf(text, newline)
        val task = taskSpanAt(text, previous) ?: return
        if (clean(text.subSequence(previous + 1, newline)).isBlank()) {
            text.removeSpan(task)
            text.delete(previous, newline + 1)
        } else {
            text.insert(newline + 1, newTaskMarker())
        }
    }

    /** Botón ✓: convierte en tarea la línea del cursor (o las seleccionadas), o le saca la casilla si ya era tarea. */
    private fun toggleTaskLines(input: EditText) {
        val text = input.text
        val from = lineStartOf(text, input.selectionStart.coerceAtLeast(0))
        val to = lineStartOf(text, input.selectionEnd.coerceAtLeast(0))
        val starts = generateSequence(from) { lineEndOf(text, it) + 1 }.takeWhile { it <= to && it <= text.length }.toList()
        val allTasks = starts.all { taskSpanAt(text, it) != null }
        starts.asReversed().forEach { start ->
            val task = taskSpanAt(text, start)
            if (allTasks && task != null) {
                text.removeSpan(task)
                text.delete(start, start + 1)
            } else if (task == null) {
                val isImageLine = text.getSpans(start, lineEndOf(text, start), NoteImageSpan::class.java).isNotEmpty()
                if (!isImageLine) text.insert(start, newTaskMarker())
            }
        }
        input.requestFocus()
    }

    /** Botón 🔔: recordatorio para la tarea de la línea del cursor (si no era tarea, la convierte). */
    private fun reminderForCurrentLine(input: EditText) {
        val text = input.text
        val start = lineStartOf(text, input.selectionStart.coerceAtLeast(0))
        if (text.getSpans(start, lineEndOf(text, start), NoteImageSpan::class.java).isNotEmpty()) {
            toast(getString(R.string.cursor_on_task))
            return
        }
        if (taskSpanAt(text, start) == null) text.insert(start, newTaskMarker())
        val task = taskSpanAt(text, start) ?: return
        if (task.remindAt > 0) {
            AlertDialog.Builder(this).setTitle(R.string.reminder)
                .setMessage(Reminders.label(this, task.remindAt, task.repeat))
                .setPositiveButton(R.string.change) { _, _ -> pickReminder(text, task) }
                .setNeutralButton(R.string.remove) { _, _ ->
                    task.remindAt = 0
                    task.repeat = Reminders.NONE
                    refreshSpan(text, task)
                }
                .setNegativeButton(R.string.cancel, null).show()
        } else {
            pickReminder(text, task)
        }
    }

    /** Pide fecha, hora y repetición, y se las pone a la tarea. Se activa al guardar la nota. */
    private fun pickReminder(text: Editable, task: TaskSpan) {
        val calendar = Calendar.getInstance().apply {
            if (task.remindAt > System.currentTimeMillis()) timeInMillis = task.remindAt
            else { add(Calendar.HOUR_OF_DAY, 1); set(Calendar.MINUTE, 0) }
        }
        DatePickerDialog(this, { _, year, month, day ->
            calendar.set(year, month, day)
            TimePickerDialog(this, picked@{ _, hour, minute ->
                calendar.set(Calendar.HOUR_OF_DAY, hour)
                calendar.set(Calendar.MINUTE, minute)
                calendar.set(Calendar.SECOND, 0)
                calendar.set(Calendar.MILLISECOND, 0)
                if (calendar.timeInMillis <= System.currentTimeMillis()) {
                    toast(getString(R.string.time_in_past))
                    return@picked
                }
                val repeats = arrayOf(Reminders.NONE, Reminders.DAILY, Reminders.WEEKLY, Reminders.MONTHLY)
                AlertDialog.Builder(this).setTitle(R.string.repeat_question)
                    .setItems(arrayOf(getString(R.string.repeat_none), getString(R.string.repeat_daily), getString(R.string.repeat_weekly), getString(R.string.repeat_monthly))) { _, which ->
                        task.remindAt = calendar.timeInMillis
                        task.repeat = repeats[which]
                        refreshSpan(text, task)
                        askNotificationPermission()
                        toast(getString(R.string.reminder_set_on_save, Reminders.label(this, task.remindAt, task.repeat)))
                    }.show()
            }, calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), android.text.format.DateFormat.is24HourFormat(this)).show()
        }, calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH)).apply {
            datePicker.minDate = System.currentTimeMillis() - 1000
        }.show()
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
        }
    }

    /** La tarjeta con su chinche o cinta encima, como en el widget. [pinSize]: alto de la chinche en dp. */
    private fun decorated(note: JSONObject, card: View, pinSize: Int): View {
        val deco = MemoWidget.deco(note)
        if (deco == MemoWidget.DECO_NONE) return card
        val image = MemoWidget.decoImage(deco, MemoWidget.decoColor(note))
        val overlap = pinSize * 3 / 8
        card.setPadding(card.paddingLeft, card.paddingTop + dp(overlap / 2 + 4), card.paddingRight, card.paddingBottom)
        return FrameLayout(this).apply {
            clipChildren = false
            // La tarjeta baja lo justo para que el adorno quede mitad sobre el papel y mitad afuera.
            addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(pinSize - overlap - 8)
            })
            val (w, h) = if (deco == MemoWidget.DECO_PIN) pinSize to pinSize else pinSize * 90 / 40 to pinSize * 41 / 40
            addView(ImageView(this@MainActivity).apply {
                setImageResource(image)
                scaleType = ImageView.ScaleType.FIT_CENTER
                elevation = dp(8).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(dp(w), dp(h), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
    }

    /** Elegir el adorno de la nota: ninguno, chinche o cinta, y su color. Se guarda junto con la nota. */
    private fun chooseDeco(state: Editor) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val kinds = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val colors = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(8)) }
        val kindViews = mutableListOf<LinearLayout>()
        val swatches = MemoWidget.decoColors.indices.map { i -> View(this).apply { contentDescription = getString(R.string.color_n, i + 1) } }
        fun paint() {
            listOf(MemoWidget.DECO_NONE, MemoWidget.DECO_PIN, MemoWidget.DECO_TAPE).forEachIndexed { i, kind ->
                val view = kindViews[i]
                view.background = GradientDrawable().apply {
                    setColor(inkTint)
                    cornerRadius = dp(14).toFloat()
                    if (kind == state.deco) setStroke(dp(3), ink)
                }
                val image = view.getChildAt(0) as ImageView
                if (kind == MemoWidget.DECO_NONE) image.setImageDrawable(null)
                else image.setImageResource(MemoWidget.decoImage(kind, state.decoColor))
            }
            swatches.forEachIndexed { i, view ->
                view.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(MemoWidget.decoColors[i])
                    if (i == state.decoColor) setStroke(dp(3), ink) else setStroke(dp(1), Color.argb(60, 66, 48, 32))
                }
            }
        }
        listOf(MemoWidget.DECO_NONE to R.string.deco_none, MemoWidget.DECO_PIN to R.string.deco_pin, MemoWidget.DECO_TAPE to R.string.deco_tape)
            .forEachIndexed { i, (kind, name) ->
                val view = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(8), dp(6), dp(8))
                    addView(ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER },
                        LinearLayout.LayoutParams(dp(64), dp(40)))
                    addView(label(getString(name), 14f, true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
                    isClickable = true
                    setOnClickListener {
                        state.deco = kind
                        paint()
                    }
                }
                kindViews.add(view)
                kinds.addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) marginStart = dp(8)
                })
            }
        swatches.forEachIndexed { i, view ->
            view.setOnClickListener {
                state.decoColor = i
                // Elegir un color sin adorno pone la chinche, para que se vea el cambio.
                if (state.deco == MemoWidget.DECO_NONE) state.deco = MemoWidget.DECO_PIN
                paint()
            }
            colors.addView(view, LinearLayout.LayoutParams(dp(34), dp(34)).apply { setMargins(dp(6), 0, dp(6), 0) })
        }
        box.addView(kinds)
        box.addView(colors)
        paint()
        AlertDialog.Builder(this).setTitle(R.string.deco_title).setView(box)
            .setPositiveButton(R.string.deco_done, null).show()
    }

    /** Todas las notas en mosaico de dos columnas, como post-its. Tocar una la abre. */
    private fun showBoard() {
        editor = null
        board = true
        onCursorMoved = null
        adBar = null
        homeNotes = prefs.getString("all_notes", "[]")
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cream)
        }
        applySystemBarPadding(root, dp(16), dp(12), dp(16), dp(12))
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bar.addView(pillButton("←", ink, fill = inkTint, size = 18f) { showHome() }, LinearLayout.LayoutParams(dp(48), dp(44)))
        bar.addView(label(getString(R.string.all_notes), 21f, true).apply { setPadding(dp(14), 0, dp(8), 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(pillButton(getString(R.string.new_note_short), Color.WHITE, fill = cocoa, size = 16f) { editNote(null) }.apply {
            setPadding(dp(16), 0, dp(16), 0)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        root.addView(bar)

        val all = notes()
        if (all.length() == 0) {
            root.addView(label(getString(R.string.no_notes), 16f).apply { setPadding(0, dp(24), 0, 0) })
            setContentView(root)
            return
        }
        val gap = dp(10)
        val columnWidth = (resources.displayMetrics.widthPixels - dp(16 * 2) - gap) / 2
        val columns = LinearLayout(this).apply { setPadding(0, dp(12), 0, dp(12)) }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        columns.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        columns.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gap })
        // Cada tarjeta va a la columna más corta (por cantidad estimada de líneas), así el mosaico queda parejo.
        var leftHeight = 0
        var rightHeight = 0
        for (i in 0 until all.length()) {
            val note = all.optJSONObject(i) ?: continue
            val (card, height) = boardCard(note, columnWidth)
            val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = gap
            }
            val view = decorated(note, card, 32)
            if (leftHeight <= rightHeight) { left.addView(view, params); leftHeight += height }
            else { right.addView(view, params); rightHeight += height }
        }
        root.addView(ScrollView(this).apply { addView(columns) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    /** Tarjeta chica del mosaico y su alto estimado en líneas. Muestra el principio de la nota. */
    private fun boardCard(note: JSONObject, width: Int): Pair<View, Int> {
        val noteId = note.optString("id")
        val color = note.optInt("color", 0).coerceIn(MemoWidget.colors.indices)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            elevation = dp(2).toFloat()
            background = noteBackground(color)
            minimumHeight = dp(70)
            isClickable = true
            setOnClickListener { editNote(noteId) }
        }
        var lines = 2
        if (note.optString("shared").isNotEmpty()) {
            card.addView(label(getString(if (note.optBoolean("owner")) R.string.shared_by_me else R.string.shared_with_me), 11f, true).apply {
                alpha = 0.7f
                setPadding(0, 0, 0, dp(4))
            })
            lines++
        }
        val blocks = NoteStore.blocks(note)
        if (blocks.isEmpty()) card.addView(label(getString(R.string.empty_note), 14f).apply { alpha = 0.6f })
        val shown = blocks.take(BOARD_BLOCKS)
        shown.forEach { block ->
            when (block) {
                is NoteStore.Block.Text -> {
                    if (block.text.isBlank()) return@forEach
                    card.addView(label(block.text, 14f).apply {
                        maxLines = 5
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(0, dp(1), 0, dp(1))
                    })
                    lines += block.text.lines().size.coerceAtMost(5)
                }
                is NoteStore.Block.Task -> {
                    card.addView(label((if (block.done) "☑ " else "☐ ") + block.text, 14f).apply {
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        styleTaskText(this, block.done)
                        setPadding(0, dp(1), 0, dp(1))
                    })
                    lines++
                }
                is NoteStore.Block.Image -> {
                    val maxWidth = (width * 0.6f).toInt()
                    val bitmap = NoteStore.loadBitmap(this, block.file, maxWidth) ?: return@forEach
                    val (w, h) = imageSize(bitmap, maxWidth)
                    card.addView(ImageView(this).apply {
                        setImageDrawable(RoundedBitmapDrawableFactory.create(resources, bitmap).apply {
                            cornerRadius = dp(6) * bitmap.width.toFloat() / w
                        })
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = getString(R.string.note_image)
                    }, LinearLayout.LayoutParams(w, h).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        setMargins(0, dp(4), 0, dp(4))
                    })
                    lines += 4
                }
            }
        }
        if (blocks.size > shown.size) {
            card.addView(label("…", 14f).apply { alpha = 0.6f })
            lines++
        }
        return card to lines
    }

    private fun showEditor(noteId: String?, fromWidget: Int, blocks: List<NoteStore.Block>, color: Int, initial: String?) {
        adBar = null
        board = false
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cream)
        }
        applySystemBarPadding(root, dp(16), dp(12), dp(16), dp(12))

        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bar.addView(pillButton("✕", ink, fill = inkTint, size = 18f) { closeEditor() }, LinearLayout.LayoutParams(dp(48), dp(44)))
        bar.addView(label(getString(if (noteId == null) R.string.new_note else R.string.edit_note), 21f, true).apply {
            setPadding(dp(14), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(pillButton(getString(R.string.save), Color.WHITE, fill = cocoa, size = 16f) { saveEditor() },
            LinearLayout.LayoutParams(dp(112), dp(44)))
        root.addView(bar)

        onCursorMoved = null
        val input = object : EditText(this@MainActivity) {
            override fun onSelectionChanged(selStart: Int, selEnd: Int) {
                super.onSelectionChanged(selStart, selEnd)
                onCursorMoved?.invoke()
            }
        }.apply {
            hint = getString(R.string.editor_hint)
            textSize = 19f
            setTextColor(ink)
            setHintTextColor(Color.argb(120, 66, 48, 32))
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = noteBackground(color)
            setText(toEditable(blocks))
            restyle(text)
            setSelection(text.length)
        }
        root.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
        val stored = noteId?.let { id -> notes().let { it.optJSONObject(NoteStore.indexOf(it, id)) } }
        // La nota guardada puede diferir en detalles (espacios, líneas sueltas) de cómo la lee el editor;
        // se compara contra lo que el editor muestra al abrir.
        val state = Editor(noteId, fromWidget, input, color, initial ?: snapshot(readBlocks(input.text), color),
            stored?.let { NoteStore.blocks(it) } ?: emptyList(), stored?.optInt("color", 0) ?: color)
        state.deco = MemoWidget.deco(stored)
        state.decoColor = MemoWidget.decoColor(stored)
        state.initialDeco = "${state.deco}|${state.decoColor}"
        editor = state

        // Tocar una casilla la tilda; tocar una imagen ofrece quitarla. Si el dedo se movió, era para desplazar.
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        input.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y }
                MotionEvent.ACTION_UP -> if (abs(event.x - downX) < slop && abs(event.y - downY) < slop) {
                    val task = taskSpanAtTouch(input, event)
                    if (task != null) {
                        view.post {
                            task.done = !task.done
                            refreshSpan(input.text, task)
                        }
                    } else {
                        imageSpanAt(input, event)?.let { span -> view.post { confirmRemoveImage(input, span) } }
                    }
                }
            }
            false
        }

        input.addTextChangedListener(object : TextWatcher {
            private var busy = false
            private var newline = -1
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                // Algunos teclados mandan el Enter junto con la palabra que se estaba escribiendo.
                newline = if (!busy && count > before && s[start + count - 1] == '\n') start + count - 1 else -1
            }
            override fun afterTextChanged(text: Editable) {
                if (busy) return
                busy = true
                try {
                    if (newline >= 0) continueList(text, newline)
                    restyle(text)
                } finally {
                    busy = false
                    newline = -1
                    onCursorMoved?.invoke()
                }
            }
        })

        val palette = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0) }
        val taskButton = pillButton("✓", ink, fill = inkTint, size = 20f, radius = 22) {
            toggleTaskLines(input)
            onCursorMoved?.invoke()
        }.apply { contentDescription = getString(R.string.make_task) }
        // Si el cursor está en una tarea, el ✓ lleva el mismo borde grueso que el color elegido.
        fun paintTaskButton() {
            val text = input.text
            val active = taskSpanAt(text, lineStartOf(text, input.selectionStart.coerceAtLeast(0))) != null
            val shape = GradientDrawable().apply {
                setColor(inkTint)
                cornerRadius = dp(22).toFloat()
                if (active) setStroke(dp(3), ink)
            }
            taskButton.background = RippleDrawable(ColorStateList.valueOf(Color.argb(50, 66, 48, 32)), shape, null)
        }
        onCursorMoved = { paintTaskButton() }
        paintTaskButton()
        palette.addView(taskButton, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(3) })
        val swatches = MemoWidget.colors.indices.map { i -> View(this).apply { contentDescription = getString(R.string.color_n, i + 1) } }
        // El color elegido se marca con un borde oscuro.
        fun paintSwatches() = swatches.forEachIndexed { i, view ->
            view.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(MemoWidget.colors[i])
                if (i == state.color) setStroke(dp(3), ink) else setStroke(dp(1), Color.argb(60, 66, 48, 32))
            }
        }
        swatches.forEachIndexed { i, view ->
            view.setOnClickListener {
                state.color = i
                input.background = noteBackground(i)
                paintSwatches()
            }
            palette.addView(view, LinearLayout.LayoutParams(dp(30), dp(30)).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        paintSwatches()
        palette.addView(pillButton("🔔", ink, fill = inkTint, size = 18f, radius = 22) { reminderForCurrentLine(input) }.apply {
            contentDescription = getString(R.string.reminder)
        }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginStart = dp(3) })
        palette.addView(pillButton("📌", ink, fill = inkTint, size = 18f, radius = 22) { chooseDeco(state) }.apply {
            contentDescription = getString(R.string.deco_title)
        }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginStart = dp(3) })
        root.addView(palette)

        val tools = LinearLayout(this).apply { setPadding(0, dp(12), 0, 0) }
        tools.addView(pillButton(getString(R.string.add_image_button), ink, fill = inkTint) { chooseImageSource() },
            LinearLayout.LayoutParams(0, dp(48), 1f))
        if (fromWidget != AppWidgetManager.INVALID_APPWIDGET_ID && noteId != null) {
            tools.addView(pillButton(getString(R.string.change_note_button), ink, fill = inkTint) {
                saveEditor()
                chooseNote(fromWidget)
            }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
        }
        root.addView(tools)

        // Guardan la nota abierta y pasan a una nota nueva o al mosaico con todas.
        val more = LinearLayout(this).apply { setPadding(0, dp(8), 0, 0) }
        more.addView(pillButton(getString(R.string.add_note_button), ink, fill = inkTint) {
            saveEditor()
            editNote(null)
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        more.addView(pillButton(getString(R.string.view_notes_button), ink, fill = inkTint) {
            saveEditor()
            showBoard()
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
        root.addView(more)

        setContentView(root)
        input.requestFocus()
    }

    /** La casilla tocada, si el toque cayó sobre el círculo al principio de una tarea. */
    private fun taskSpanAtTouch(input: EditText, event: MotionEvent): TaskSpan? {
        val layout = input.layout ?: return null
        val x = event.x - input.totalPaddingLeft + input.scrollX
        val y = event.y - input.totalPaddingTop + input.scrollY
        if (y < 0 || y > layout.height || x > dp(34)) return null
        val line = layout.getLineForVertical(y.toInt())
        val start = layout.getLineStart(line)
        if (start != lineStartOf(input.text, start)) return null
        return taskSpanAt(input.text, start)
    }

    private fun imageSpanAt(input: EditText, event: MotionEvent): NoteImageSpan? {
        val layout = input.layout ?: return null
        val x = event.x - input.totalPaddingLeft + input.scrollX
        val y = event.y - input.totalPaddingTop + input.scrollY
        if (y < 0 || y > layout.height) return null
        val line = layout.getLineForVertical(y.toInt())
        val text = input.text
        return text.getSpans(layout.getLineStart(line), layout.getLineEnd(line), NoteImageSpan::class.java)
            .firstOrNull { text.getSpanStart(it) < text.getSpanEnd(it) && x <= it.drawable.bounds.width() }
    }

    private fun confirmRemoveImage(input: EditText, span: NoteImageSpan) {
        AlertDialog.Builder(this).setMessage(R.string.remove_image_question)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.remove) { _, _ ->
                val text = input.text
                val start = text.getSpanStart(span)
                var end = text.getSpanEnd(span)
                if (start < 0) return@setPositiveButton
                if (end < text.length && text[end] == '\n') end++
                text.removeSpan(span)
                text.delete(start, end)
            }.show()
    }

    /** Mete las imágenes donde está el cursor, cada una en su línea, y deja el cursor debajo. */
    private fun insertImages(files: List<String>) {
        val input = editor?.input ?: return
        val text: Editable = input.text
        var position = input.selectionStart.takeIf { it >= 0 } ?: text.length
        files.forEach { file ->
            val piece = SpannableStringBuilder()
            if (position > 0 && text[position - 1] != '\n') piece.append('\n')
            val start = piece.length
            piece.append(IMAGE_CHAR)
            piece.setSpan(imageSpan(file), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            piece.append('\n')
            text.insert(position, piece)
            position += piece.length
        }
        input.setSelection(position)
        input.requestFocus()
    }

    private fun closeEditor() {
        val state = editor ?: return
        if (snapshot(readBlocks(state.input.text), state.color) == state.initial && !state.decoChanged()) {
            showHome()
            return
        }
        AlertDialog.Builder(this).setMessage(R.string.discard_question)
            .setNegativeButton(R.string.keep_editing, null)
            .setPositiveButton(R.string.discard) { _, _ -> showHome() }.show()
    }

    private fun saveEditor() {
        val state = editor ?: return
        val blocks = readBlocks(state.input.text)
        if (blocks.isEmpty() && state.noteId == null) {
            showHome()
            return
        }
        if (snapshot(blocks, state.color) == state.initial && !state.decoChanged()) {
            showHome()
            return
        }
        val updated = notes()
        // Se busca por id al guardar: si la nota se borró mientras tanto, se guarda como nueva.
        val index = state.noteId?.let { NoteStore.indexOf(updated, it) } ?: -1
        // Se parte de la nota guardada para no perder datos como el id de la lista compartida.
        val note = (if (index >= 0) updated.getJSONObject(index) else JSONObject())
            .put("id", state.noteId ?: UUID.randomUUID().toString())
            .put("text", NoteStore.plainText(blocks))
            .put("color", state.color)
            .put("blocks", NoteStore.blocksToJson(blocks))
            .put("deco", state.deco)
            .put("deco_color", state.decoColor)
        if (index < 0) updated.put(note)
        save(updated)
        val listId = note.optString("shared")
        if (listId.isNotEmpty()) Cloud.pushEdit(this, listId, state.base, blocks, state.baseColor, state.color)
        showHome()
    }

    private fun chooseImageSource() {
        AlertDialog.Builder(this).setTitle(R.string.add_image)
            .setItems(arrayOf(getString(R.string.from_gallery), getString(R.string.take_photo))) { _, which ->
                if (which == 0) openGallery() else openCamera()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun openGallery() {
        val picker = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 10)
        } else null
        val fallback = Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try {
            startActivityForResult(picker ?: fallback, REQ_GALLERY)
        } catch (_: ActivityNotFoundException) {
            try { startActivityForResult(fallback, REQ_GALLERY) } catch (_: ActivityNotFoundException) { toast(getString(R.string.no_gallery)) }
        }
    }

    private fun openCamera() {
        val file = File(File(cacheDir, "camera").apply { mkdirs() }, "${UUID.randomUUID()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri("", uri)
        try {
            pendingCamera = file
            startActivityForResult(intent, REQ_CAMERA)
        } catch (_: ActivityNotFoundException) {
            pendingCamera = null
            toast(getString(R.string.no_camera))
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_GALLERY && requestCode != REQ_CAMERA) return
        val cameraFile = if (requestCode == REQ_CAMERA) pendingCamera else null
        pendingCamera = null
        if (resultCode != RESULT_OK) {
            cameraFile?.delete()
            return
        }
        val sources: List<() -> InputStream?> = if (requestCode == REQ_CAMERA) {
            if (cameraFile == null) return
            listOf({ cameraFile.takeIf { it.exists() }?.inputStream() })
        } else {
            val uris = mutableListOf<Uri>()
            data?.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris += it } }
            if (uris.isEmpty()) data?.data?.let { uris += it }
            uris.map { uri -> { contentResolver.openInputStream(uri) } }
        }
        if (sources.isEmpty()) return
        // Achicar fotos grandes tarda un poco: se hace fuera del hilo de la pantalla.
        Thread {
            val files = sources.mapNotNull { NoteStore.importImage(this, it) }
            cameraFile?.delete()
            runOnUiThread {
                if (files.isEmpty()) toast(getString(R.string.image_failed)) else insertImages(files)
            }
        }.start()
    }

    private fun shareMenu(noteId: String) {
        val note = notes().let { it.optJSONObject(NoteStore.indexOf(it, noteId)) } ?: return
        val listId = note.optString("shared")
        if (listId.isEmpty()) {
            AlertDialog.Builder(this).setTitle(R.string.share)
                .setItems(arrayOf(getString(R.string.share_list_option), getString(R.string.send_as_image))) { _, which ->
                    if (which == 0) shareList(noteId) else shareNote(noteId)
                }.setNegativeButton(R.string.cancel, null).show()
            return
        }
        val owner = note.optBoolean("owner")
        AlertDialog.Builder(this).setTitle(R.string.shared_list)
            .setItems(arrayOf(getString(R.string.resend_link), getString(R.string.send_as_image),
                getString(if (owner) R.string.stop_sharing_option else R.string.leave_list_option))) { _, which ->
                when (which) {
                    0 -> sendInvite(listId)
                    1 -> shareNote(noteId)
                    else -> AlertDialog.Builder(this)
                        .setMessage(if (owner) R.string.stop_sharing_message
                                    else R.string.leave_list_message)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(if (owner) R.string.stop_sharing else R.string.leave) { _, _ ->
                            if (owner) Cloud.stopSharing(this, listId) else Cloud.leave(this, listId)
                            restartCloud()
                            showHome()
                        }.show()
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun shareList(noteId: String) {
        toast(getString(R.string.preparing_list))
        Cloud.share(this, noteId, { listId ->
            restartCloud()
            showHome()
            sendInvite(listId)
        }, { error -> runOnUiThread { toast(getString(R.string.share_failed, cloudError(error))) } })
    }

    private fun sendInvite(listId: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, getString(R.string.invite_text, Cloud.inviteLink(listId)))
        startActivity(Intent.createChooser(send, getString(R.string.send_list_link)))
    }

    /** Link memio://unirse/<id>: se suma a la lista compartida. */
    private fun handleJoinLink(intent: Intent?): Boolean {
        val uri = intent?.data ?: return false
        if (uri.scheme != "memio" || uri.host != "unirse") return false
        val listId = uri.lastPathSegment.orEmpty()
        if (!Cloud.isValidListId(listId)) {
            toast(getString(R.string.invalid_link))
            return true
        }
        toast(getString(R.string.joining_list))
        Cloud.join(this, listId, {
            restartCloud()
            if (editor == null) showHome()
            toast(getString(R.string.joined_list))
        }, { error -> toast(getString(R.string.join_failed, cloudError(error))) })
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleJoinLink(intent)
    }

    override fun onStart() {
        super.onStart()
        started = true
        ListWatcher.appVisible = true
        // Si se tildó algo desde el widget o llegó un cambio de una lista mientras la app estaba atrás, se redibuja.
        if (editor == null && homeNotes != null && homeNotes != prefs.getString("all_notes", "[]")) {
            if (board) showBoard() else showHome()
        }
        restartCloud()
    }

    override fun onStop() {
        super.onStop()
        started = false
        ListWatcher.appVisible = false
        cloudListeners.forEach { it.remove() }
        cloudListeners = emptyList()
    }

    /** Vuelve a escuchar las listas compartidas (por ejemplo, después de compartir o sumarse a una). */
    private fun restartCloud() {
        cloudListeners.forEach { it.remove() }
        cloudListeners = emptyList()
        if (!ListWatcher.hasSharedLists(this)) {
            ListWatcher.cancel(this)
            return
        }
        // Con la app cerrada, los cambios de otros se revisan cada 15 minutos y se avisan con una notificación.
        ListWatcher.schedule(this)
        if (!prefs.getBoolean("asked_list_notifications", false)) {
            prefs.edit().putBoolean("asked_list_notifications", true).apply()
            askNotificationPermission()
        }
        Cloud.withUser({
            if (started) {
                cloudListeners.forEach { listener -> listener.remove() }
                cloudListeners = Cloud.listen(this) { if (editor == null) showHome() }
            }
        }, {})
    }

    /** Comparte la nota como una imagen JPG que se ve igual que la tarjeta de la app. */
    private fun shareNote(noteId: String) {
        val all = notes()
        val note = all.optJSONObject(NoteStore.indexOf(all, noteId)) ?: return
        val color = note.optInt("color", 0).coerceIn(MemoWidget.colors.indices)
        val width = resources.displayMetrics.widthPixels
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cream)
            setPadding(dp(20), dp(20), dp(20), dp(14))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = noteBackground(color)
            gravity = Gravity.CENTER
            minimumHeight = dp(90)
        }
        card.addView(noteContent(NoteStore.blocks(note), cardContentWidth()))
        page.addView(card)
        page.addView(label(getString(R.string.home_title), 13f, true).apply {
            gravity = Gravity.END
            setPadding(0, dp(10), dp(4), 0)
        })
        page.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        page.layout(0, 0, page.measuredWidth, page.measuredHeight)
        val height = page.measuredHeight.coerceAtMost(MAX_SHARE_HEIGHT)
        val file = try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).apply { drawColor(cream); page.draw(this) }
            val dir = File(cacheDir, "share").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            File(dir, "memio_${System.currentTimeMillis()}.jpg").also { out ->
                FileOutputStream(out).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                bitmap.recycle()
            }
        } catch (_: Throwable) {
            toast(getString(R.string.share_image_failed))
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("image/jpeg")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri("", uri)
        startActivity(Intent.createChooser(send, getString(R.string.share_note)))
    }

    private fun pinNote(noteId: String) {
        val manager = AppWidgetManager.getInstance(this)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !manager.isRequestPinAppWidgetSupported) {
            AlertDialog.Builder(this).setMessage(R.string.pin_unsupported)
                .setPositiveButton(R.string.got_it, null).show()
            return
        }
        val callbackIntent = Intent(this, PinWidgetReceiver::class.java)
            .setAction("com.memio.notes.PIN_WIDGET")
            .putExtra("note_id", noteId)
        val callback = PendingIntent.getBroadcast(this, noteId.hashCode(), callbackIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        // Algunas pantallas de inicio no avisan a la app cuando el widget queda puesto:
        // guardamos la nota pedida para que el widget nuevo la tome igual (ver MemoWidget.onUpdate).
        prefs.edit().putString("pending_pin", noteId).putLong("pending_pin_at", System.currentTimeMillis()).apply()
        val provider = ComponentName(this, MemoWidget::class.java)
        val accepted = manager.requestPinAppWidget(provider, null, callback)
        if (!accepted) Toast.makeText(this, R.string.pin_failed, Toast.LENGTH_LONG).show()
    }

    private fun chooseNote(id: Int) {
        val all = notes()
        if (all.length() == 0) {
            AlertDialog.Builder(this).setTitle(R.string.create_note_first)
                .setMessage(R.string.create_note_first_message)
                .setPositiveButton(R.string.create_note) { _, _ -> editNote(null) }
                .setNegativeButton(R.string.later, null).show()
            return
        }
        val names = Array(all.length()) { i -> all.optJSONObject(i)?.let { NoteStore.title(this, it) } ?: getString(R.string.note) }
        AlertDialog.Builder(this).setTitle(R.string.choose_widget_note)
            .setItems(names) { _, index ->
                val noteId = all.optJSONObject(index)?.optString("id") ?: return@setItems
                prefs.edit().putString("linked_$id", noteId).apply()
                MemoWidget.update(this, AppWidgetManager.getInstance(this), id)
                Toast.makeText(this, R.string.note_pinned, Toast.LENGTH_SHORT).show()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    companion object {
        /** Parte del ancho de la nota que ocupa cada foto. */
        private const val IMAGE_FRACTION = 0.4f
        /** Bloques (líneas, tareas o fotos) que muestra cada tarjeta del mosaico. */
        private const val BOARD_BLOCKS = 8
        private const val REQ_GALLERY = 1
        private const val REQ_CAMERA = 2
        private const val REQ_NOTIFICATIONS = 3
        /** Carácter que ocupa el lugar de la casilla al principio de cada tarea en el editor. */
        private const val TASK_CHAR = '\uE000'
        /** Carácter que ocupa el lugar de cada imagen dentro del texto del editor. */
        private const val IMAGE_CHAR = '￼'
        private const val MAX_SHARE_HEIGHT = 16000
    }
}
