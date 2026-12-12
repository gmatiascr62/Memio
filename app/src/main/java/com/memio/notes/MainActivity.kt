package com.memio.notes

import android.app.Activity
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
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.*
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

class MainActivity : Activity() {
    private val cream = Color.rgb(255, 250, 235)
    private val ink = Color.rgb(66, 48, 32)
    private val cocoa = Color.rgb(109, 75, 53)
    private val danger = Color.rgb(170, 58, 48)
    private val inkTint = Color.argb(28, 66, 48, 32)
    private val prefs by lazy { NoteStore.prefs(this) }
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    /** Editor abierto; null mientras se ve la lista de notas. */
    private var editor: Editor? = null
    /** Archivo donde la cámara está guardando la foto. */
    private var pendingCamera: File? = null

    private class Editor(val noteId: String?, val fromWidget: Int, val input: EditText, var color: Int, val initial: String)

    /** Imagen dentro del texto del editor; [file] es el nombre guardado en la nota. */
    private class NoteImageSpan(drawable: Drawable, val file: String) : ImageSpan(drawable, DynamicDrawableSpan.ALIGN_BOTTOM)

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

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editor != null) {
            saveEditor()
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

    private fun save(notes: JSONArray) {
        prefs.edit().putString("all_notes", notes.toString()).commit()
        NoteStore.cleanupImages(this)
        val manager = AppWidgetManager.getInstance(this)
        val component = ComponentName(this, MemoWidget::class.java)
        manager.getAppWidgetIds(component).forEach { MemoWidget.update(this, manager, it) }
    }

    private fun label(text: String, size: Float, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(ink)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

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

    /** Texto e imágenes de una nota, en orden, centrados como en el widget. */
    private fun noteContent(blocks: List<NoteStore.Block>, width: Int): LinearLayout {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (blocks.isEmpty()) content.addView(label("Nota vacía", 19f).apply { gravity = Gravity.CENTER })
        blocks.forEach { block ->
            when (block) {
                is NoteStore.Block.Text -> content.addView(label(block.text, 19f).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, dp(4))
                })
                is NoteStore.Block.Image -> {
                    val bitmap = NoteStore.loadBitmap(this, block.file, width) ?: return@forEach
                    content.addView(ImageView(this).apply {
                        // Esquinas redondeadas dibujadas en la imagen: también salen así al compartir.
                        setImageDrawable(RoundedBitmapDrawableFactory.create(resources, bitmap).apply {
                            cornerRadius = dp(12) * bitmap.width.toFloat() / width
                        })
                        adjustViewBounds = true
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = "Imagen de la nota"
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cream)
        }
        applySystemBarPadding(root, dp(20), dp(24), dp(20), dp(16))
        root.addView(label("Memio ✨", 30f, true))
        root.addView(label("Tus ideas, siempre a la vista", 15f).apply {
            setPadding(0, dp(6), 0, dp(18))
        })
        root.addView(pillButton("＋  Nueva nota", Color.WHITE, fill = cocoa, size = 17f, radius = 16) { editNote(null) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)))
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val all = notes()
        if (all.length() == 0) {
            list.addView(label("Todavía no tenés notas. Tocá «Nueva nota» para empezar.", 17f).apply {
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
            card.addView(noteContent(NoteStore.blocks(note), cardContentWidth()).apply {
                minimumHeight = dp(65)
                gravity = Gravity.CENTER
                setOnClickListener { editNote(noteId) }
            })
            val actions = LinearLayout(this).apply { setPadding(0, dp(10), 0, 0) }
            actions.addView(actionButton("✎", "Editar", ink) { editNote(noteId) }, actionParams(true))
            actions.addView(actionButton("📌", "Fijar", ink) { pinNote(noteId) }, actionParams(false))
            actions.addView(actionButton("📤", "Compartir", ink) { shareNote(noteId) }, actionParams(false))
            actions.addView(actionButton("🗑", "Borrar", danger) {
                AlertDialog.Builder(this@MainActivity).setMessage("¿Borrar esta nota?")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Borrar") { _, _ ->
                        deleteNote(noteId)
                        showHome()
                    }.show()
            }, actionParams(false))
            card.addView(actions)
            list.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, dp(10), 0, dp(10))
            })
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(label("Tocá «📌 Fijar» en cualquier nota para colocarla como widget.", 13f))
        setContentView(root)
    }

    private fun deleteNote(noteId: String) {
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
        showEditor(existing?.optString("id"), fromWidget, blocks, color, snapshot(blocks, color))
    }

    private fun snapshot(blocks: List<NoteStore.Block>, color: Int) = "$color|${NoteStore.blocksToJson(blocks)}"

    private fun editorImageWidth() = resources.displayMetrics.widthPixels - dp(16 * 2 + 16 * 2 + 4)

    private fun imageSpan(file: String): NoteImageSpan {
        val width = editorImageWidth()
        val bitmap = NoteStore.loadBitmap(this, file, width)
        val drawable: Drawable = if (bitmap != null) {
            BitmapDrawable(resources, bitmap).apply { setBounds(0, 0, width, width * bitmap.height / bitmap.width) }
        } else {
            ColorDrawable(inkTint).apply { setBounds(0, 0, width, dp(80)) }
        }
        return NoteImageSpan(drawable, file)
    }

    /** Convierte los bloques en texto editable: cada imagen va en su propia línea. */
    private fun toEditable(blocks: List<NoteStore.Block>): SpannableStringBuilder {
        val text = SpannableStringBuilder()
        blocks.forEach { block ->
            if (text.isNotEmpty() && text[text.length - 1] != '\n') text.append('\n')
            when (block) {
                is NoteStore.Block.Text -> text.append(block.text)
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

    /** Lee el texto del editor y lo separa en bloques de texto e imagen, en orden. */
    private fun readBlocks(text: Spanned): List<NoteStore.Block> {
        val blocks = mutableListOf<NoteStore.Block>()
        fun addText(part: String) {
            val clean = part.replace(IMAGE_CHAR.toString(), "").trim('\n')
            if (clean.isNotBlank()) blocks += NoteStore.Block.Text(clean)
        }
        var position = 0
        text.getSpans(0, text.length, NoteImageSpan::class.java)
            .filter { text.getSpanStart(it) < text.getSpanEnd(it) }
            .sortedBy { text.getSpanStart(it) }
            .forEach { span ->
                addText(text.substring(position, text.getSpanStart(span)))
                blocks += NoteStore.Block.Image(span.file)
                position = text.getSpanEnd(span)
            }
        addText(text.substring(position))
        return blocks
    }

    private fun showEditor(noteId: String?, fromWidget: Int, blocks: List<NoteStore.Block>, color: Int, initial: String) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cream)
        }
        applySystemBarPadding(root, dp(16), dp(12), dp(16), dp(12))

        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bar.addView(pillButton("✕", ink, fill = inkTint, size = 18f) { closeEditor() }, LinearLayout.LayoutParams(dp(48), dp(44)))
        bar.addView(label(if (noteId == null) "Nueva nota" else "Editar nota", 21f, true).apply {
            setPadding(dp(14), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(pillButton("Guardar", Color.WHITE, fill = cocoa, size = 16f) { saveEditor() },
            LinearLayout.LayoutParams(dp(112), dp(44)))
        root.addView(bar)

        val input = EditText(this).apply {
            hint = "Escribí tu recordatorio..."
            textSize = 19f
            setTextColor(ink)
            setHintTextColor(Color.argb(120, 66, 48, 32))
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = noteBackground(color)
            setText(toEditable(blocks))
            setSelection(text.length)
        }
        root.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
        val state = Editor(noteId, fromWidget, input, color, initial)
        editor = state

        // Tocar una imagen ofrece quitarla.
        input.setOnTouchListener { view, event ->
            if (event.action == MotionEvent.ACTION_UP) imageSpanAt(input, event)?.let { span -> view.post { confirmRemoveImage(input, span) } }
            false
        }

        val palette = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0) }
        val swatches = MemoWidget.colors.indices.map { i -> View(this).apply { contentDescription = "Color ${i + 1}" } }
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
            palette.addView(view, LinearLayout.LayoutParams(dp(38), dp(38)).apply { setMargins(dp(8), 0, dp(8), 0) })
        }
        paintSwatches()
        root.addView(palette)

        val tools = LinearLayout(this).apply { setPadding(0, dp(12), 0, 0) }
        tools.addView(pillButton("🖼  Agregar imagen", ink, fill = inkTint) { chooseImageSource() },
            LinearLayout.LayoutParams(0, dp(48), 1f))
        if (fromWidget != AppWidgetManager.INVALID_APPWIDGET_ID && noteId != null) {
            tools.addView(pillButton("🔁  Cambiar nota", ink, fill = inkTint) {
                saveEditor()
                chooseNote(fromWidget)
            }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
        }
        root.addView(tools)

        setContentView(root)
        input.requestFocus()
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
        AlertDialog.Builder(this).setMessage("¿Quitar esta imagen de la nota?")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Quitar") { _, _ ->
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
        if (snapshot(readBlocks(state.input.text), state.color) == state.initial) {
            showHome()
            return
        }
        AlertDialog.Builder(this).setMessage("¿Descartar los cambios?")
            .setNegativeButton("Seguir editando", null)
            .setPositiveButton("Descartar") { _, _ -> showHome() }.show()
    }

    private fun saveEditor() {
        val state = editor ?: return
        val blocks = readBlocks(state.input.text)
        if (blocks.isEmpty() && state.noteId == null) {
            showHome()
            return
        }
        val updated = notes()
        val note = JSONObject()
            .put("id", state.noteId ?: UUID.randomUUID().toString())
            .put("text", NoteStore.plainText(blocks))
            .put("color", state.color)
            .put("blocks", NoteStore.blocksToJson(blocks))
        // Se busca por id al guardar: si la nota se borró mientras tanto, se guarda como nueva.
        val index = state.noteId?.let { NoteStore.indexOf(updated, it) } ?: -1
        if (index < 0) updated.put(note) else updated.put(index, note)
        save(updated)
        showHome()
    }

    private fun chooseImageSource() {
        AlertDialog.Builder(this).setTitle("Agregar imagen")
            .setItems(arrayOf("🖼  Elegir de la galería", "📷  Sacar una foto")) { _, which ->
                if (which == 0) openGallery() else openCamera()
            }.setNegativeButton("Cancelar", null).show()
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
            try { startActivityForResult(fallback, REQ_GALLERY) } catch (_: ActivityNotFoundException) { toast("No hay una galería disponible") }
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
            toast("No hay una cámara disponible")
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
                if (files.isEmpty()) toast("No se pudo agregar la imagen") else insertImages(files)
            }
        }.start()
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
        page.addView(label("Memio ✨", 13f, true).apply {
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
            toast("No se pudo crear la imagen")
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("image/jpeg")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri("", uri)
        startActivity(Intent.createChooser(send, "Compartir nota"))
    }

    private fun pinNote(noteId: String) {
        val manager = AppWidgetManager.getInstance(this)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !manager.isRequestPinAppWidgetSupported) {
            AlertDialog.Builder(this).setMessage("Tu pantalla de inicio no permite agregar widgets desde la app. Mantené presionado un espacio vacío → Widgets → Memio.")
                .setPositiveButton("Entendido", null).show()
            return
        }
        val callbackIntent = Intent(this, PinWidgetReceiver::class.java)
            .setAction("com.memio.notes.PIN_WIDGET")
            .putExtra("note_id", noteId)
        val callback = PendingIntent.getBroadcast(this, noteId.hashCode(), callbackIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        val provider = ComponentName(this, MemoWidget::class.java)
        val accepted = manager.requestPinAppWidget(provider, null, callback)
        if (!accepted) Toast.makeText(this, "No se pudo solicitar el widget", Toast.LENGTH_LONG).show()
    }

    private fun chooseNote(id: Int) {
        val all = notes()
        if (all.length() == 0) {
            AlertDialog.Builder(this).setTitle("Primero creá una nota")
                .setMessage("Creá una nota desde Memio y después tocá el widget para elegirla.")
                .setPositiveButton("Crear nota") { _, _ -> editNote(null) }
                .setNegativeButton("Después", null).show()
            return
        }
        val names = Array(all.length()) { i -> all.optJSONObject(i)?.let { NoteStore.title(it) } ?: "Nota" }
        AlertDialog.Builder(this).setTitle("Elegí la nota del widget")
            .setItems(names) { _, index ->
                val noteId = all.optJSONObject(index)?.optString("id") ?: return@setItems
                prefs.edit().putString("linked_$id", noteId).apply()
                MemoWidget.update(this, AppWidgetManager.getInstance(this), id)
                Toast.makeText(this, "Nota fijada en el inicio", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("Cancelar", null).show()
    }

    companion object {
        private const val REQ_GALLERY = 1
        private const val REQ_CAMERA = 2
        /** Carácter que ocupa el lugar de cada imagen dentro del texto del editor. */
        private const val IMAGE_CHAR = '￼'
        private const val MAX_SHARE_HEIGHT = 16000
    }
}
