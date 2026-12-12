package com.memio.notes

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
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
    }

    private const val MAX_IMAGE_SIDE = 1600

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
            else -> Block.Text(block.optString("text"))
        }
    }

    fun blocksToJson(blocks: List<Block>): JSONArray = JSONArray().apply {
        blocks.forEach { block ->
            put(when (block) {
                is Block.Text -> JSONObject().put("type", "text").put("text", block.text)
                is Block.Image -> JSONObject().put("type", "image").put("file", block.file)
            })
        }
    }

    fun plainText(blocks: List<Block>): String =
        blocks.filterIsInstance<Block.Text>().joinToString("\n") { it.text }

    /** Título corto para listas: el texto, o «Imagen» si la nota solo tiene fotos. */
    fun title(note: JSONObject, length: Int = 55): String {
        val blocks = blocks(note)
        return plainText(blocks).take(length).ifBlank {
            if (blocks.any { it is Block.Image }) "📷 Imagen" else "Nota vacía"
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
