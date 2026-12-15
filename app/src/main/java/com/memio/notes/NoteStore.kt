package com.memio.notes

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.Base64
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import kotlin.math.max

/**
 * Notas guardadas como JSON en SharedPreferences. Cada nota tiene "blocks": texto e imágenes
 * en el orden en que se escribieron. Las notas viejas solo tienen "text" y se leen igual.
 * Las imágenes se copian (achicadas) a filesDir/images y la nota guarda solo el nombre del archivo.
 */
object NoteStore {
    sealed class Block {
        data class Text(val text: String) : Block()
        data class Image(val file: String) : Block()
        /** Tarea con casilla. [remindAt] es la hora del recordatorio en milisegundos (0 = sin recordatorio). */
        data class Task(val id: String, val text: String, val done: Boolean = false,
                        val remindAt: Long = 0, val repeat: String = Reminders.NONE) : Block()
    }

    private const val MAX_IMAGE_SIDE = 1600
    private const val SHARED_WIDTH = 320
    private const val SHARED_MAX_HEIGHT = 640

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences("notes", Context.MODE_PRIVATE)

    fun all(context: Context): JSONArray = try {
        JSONArray(prefs(context).getString("all_notes", "[]"))
    } catch (_: Exception) { JSONArray() }

    fun indexOf(notes: JSONArray, id: String): Int {
        for (i in 0 until notes.length()) if (notes.optJSONObject(i)?.optString("id") == id) return i
        return -1
    }

    fun linkedNote(context: Context, widgetId: Int): JSONObject? {
        val linked = prefs(context).getString("linked_$widgetId", null) ?: return null
        val notes = all(context)
        return notes.optJSONObject(indexOf(notes, linked))
    }

    fun blocks(note: JSONObject): List<Block> {
        val array = note.optJSONArray("blocks")
            ?: return note.optString("text").takeIf { it.isNotBlank() }?.let { listOf(Block.Text(it)) } ?: emptyList()
        return blocksFromJson(array)
    }

    fun blocksFromJson(array: JSONArray): List<Block> = (0 until array.length()).mapNotNull { i ->
        val block = array.optJSONObject(i) ?: return@mapNotNull null
        when (block.optString("type")) {
            "image" -> block.optString("file").takeIf { it.isNotEmpty() }?.let { Block.Image(it) }
            "task" -> Block.Task(block.optString("id").ifEmpty { UUID.randomUUID().toString() }, block.optString("text"),
                block.optBoolean("done"), block.optLong("remindAt"), block.optString("repeat", Reminders.NONE))
            else -> Block.Text(block.optString("text"))
        }
    }

    fun blocksToJson(blocks: List<Block>): JSONArray = JSONArray().apply {
        blocks.forEach { block ->
            put(when (block) {
                is Block.Text -> JSONObject().put("type", "text").put("text", block.text)
                is Block.Image -> JSONObject().put("type", "image").put("file", block.file)
                is Block.Task -> JSONObject().put("type", "task").put("id", block.id).put("text", block.text)
                    .put("done", block.done).put("remindAt", block.remindAt).put("repeat", block.repeat)
            })
        }
    }

    fun plainText(blocks: List<Block>): String = blocks.mapNotNull {
        when (it) {
            is Block.Text -> it.text
            is Block.Task -> (if (it.done) "☑ " else "☐ ") + it.text
            is Block.Image -> null
        }
    }.joinToString("\n")

    /** Guarda todas las notas y deja al día imágenes, recordatorios y widgets. */
    fun saveAll(context: Context, notes: JSONArray) {
        prefs(context).edit().putString("all_notes", notes.toString()).commit()
        cleanupImages(context)
        Reminders.sync(context)
        MemoWidget.updateAll(context)
    }

    /**
     * Cambia una tarea de una nota y guarda. Devuelve la tarea nueva, o null si ya no existe.
     */
    fun updateTask(context: Context, noteId: String, taskId: String, change: (Block.Task) -> Block.Task): Block.Task? {
        val notes = all(context)
        val note = notes.optJSONObject(indexOf(notes, noteId)) ?: return null
        var result: Block.Task? = null
        val updated = blocks(note).map { block ->
            if (block is Block.Task && block.id == taskId) change(block).also { result = it } else block
        }
        val before = blocks(note).firstOrNull { it is Block.Task && it.id == taskId } as Block.Task?
        val after = result ?: return null
        note.put("blocks", blocksToJson(updated)).put("text", plainText(updated))
        saveAll(context, notes)
        val listId = note.optString("shared")
        if (listId.isNotEmpty() && before?.done != after.done) Cloud.pushTaskDone(listId, taskId, after.done)
        return after
    }

    fun findTask(context: Context, noteId: String, taskId: String): Block.Task? {
        val notes = all(context)
        val note = notes.optJSONObject(indexOf(notes, noteId)) ?: return null
        return blocks(note).firstOrNull { it is Block.Task && it.id == taskId } as Block.Task?
    }

    /** Título corto para listas: el texto, o «Imagen» si la nota solo tiene fotos. */
    fun title(context: Context, note: JSONObject, length: Int = 55): String {
        val blocks = blocks(note)
        return plainText(blocks).take(length).ifBlank {
            context.getString(if (blocks.any { it is Block.Image }) R.string.image_note else R.string.empty_note)
        }
    }

    private fun imagesDir(context: Context) = File(context.filesDir, "images").apply { mkdirs() }

    /**
     * Copia una imagen a la app, achicada a [MAX_IMAGE_SIDE] y derecha según su EXIF.
     * [open] se llama varias veces porque el stream se lee una vez por pasada.
     * Devuelve el nombre del archivo guardado, o null si no se pudo leer.
     */
    fun importImage(context: Context, open: () -> InputStream?): String? {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_IMAGE_SIDE) sample *= 2
            val decoded: Bitmap = open()?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
            val longest = max(decoded.width, decoded.height)
            val scaled: Bitmap = if (longest > MAX_IMAGE_SIDE) {
                val scale = MAX_IMAGE_SIDE.toFloat() / longest
                Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt(), true)
            } else decoded
            val rotation = try {
                open()?.use {
                    when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            } catch (_: Exception) { 0f }
            val upright: Bitmap = if (rotation != 0f) {
                Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, Matrix().apply { postRotate(rotation) }, true)
            } else scaled
            val name = "${UUID.randomUUID()}.jpg"
            FileOutputStream(File(imagesDir(context), name)).use { upright.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            return name
        } catch (_: Exception) {
            return null
        }
    }

    fun hasImage(context: Context, file: String) = File(imagesDir(context), file).exists()

    /** Copia chica (320 px de ancho, 640 de alto como máximo) en JPEG base64, para listas compartidas. */
    fun sharedImageData(context: Context, file: String): String? = try {
        val source = loadBitmap(context, file, SHARED_WIDTH)
        if (source == null) null else {
            val scale = minOf(SHARED_WIDTH.toFloat() / source.width, SHARED_MAX_HEIGHT.toFloat() / source.height, 1f)
            val small = Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1), true)
            val bytes = java.io.ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 65, it) }.toByteArray()
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
    } catch (_: Exception) { null }

    /** Guarda una imagen recibida de una lista compartida. */
    fun saveImageData(context: Context, file: String, data: String?): Boolean {
        if (data.isNullOrEmpty() || !file.matches(Regex("[A-Za-z0-9-]+\\.jpg"))) return false
        return try {
            File(imagesDir(context), file).writeBytes(Base64.decode(data, Base64.DEFAULT))
            true
        } catch (_: Exception) { false }
    }

    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    /** Carga una imagen guardada con un ancho de al menos [width] px (o el original si es más chica). */
    fun loadBitmap(context: Context, file: String, width: Int): Bitmap? {
        val key = "$file@$width"
        cache.get(key)?.let { return it }
        val path = File(imagesDir(context), file)
        if (!path.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= width) sample *= 2
        val bitmap = BitmapFactory.decodeFile(path.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        cache.put(key, bitmap)
        return bitmap
    }

    /** Borra las imágenes que ya no usa ninguna nota. */
    fun cleanupImages(context: Context) {
        val notes = all(context)
        val used = (0 until notes.length()).flatMap { i ->
            notes.optJSONObject(i)?.let { blocks(it) }.orEmpty().filterIsInstance<Block.Image>().map { it.file }
        }.toSet()
        imagesDir(context).listFiles()?.forEach { if (it.name !in used) it.delete() }
    }
}
