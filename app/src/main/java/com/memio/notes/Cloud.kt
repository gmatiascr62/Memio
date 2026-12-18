package com.memio.notes

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Listas compartidas en Firestore.
 *
 * lists/{listId}: owner, members (uids), color.
 * lists/{listId}/items/{itemId}: un documento por bloque (texto, tarea o imagen) con su posición.
 * Las imágenes viajan como JPEG chico en base64 dentro del ítem.
 *
 * Cada nota compartida sigue guardada en el celular como siempre; "shared" guarda el id de la lista.
 * Los recordatorios no se comparten: cada uno pone los suyos.
 */
object Cloud {
    /** Error con un motivo para mostrar (texto en strings.xml). */
    class CloudException(val reason: Int) : Exception()

    /** Cambios que hizo otra persona en una lista, para avisar con la app cerrada. */
    data class ListChange(val noteId: String, val name: String, val lines: List<String>)

    const val INVITE_URL = "https://memio-25c7d.web.app/unirse/#"

    private val db: FirebaseFirestore get() = FirebaseFirestore.getInstance()
    private fun list(listId: String) = db.collection("lists").document(listId)
    private fun items(listId: String) = list(listId).collection("items")

    fun inviteLink(listId: String) = INVITE_URL + listId

    fun isValidListId(id: String) = id.matches(Regex("[A-Za-z0-9]{10,40}"))

    /** Usuario anónimo de este celular (se crea la primera vez). */
    fun withUser(onReady: (String) -> Unit, onError: (Exception) -> Unit) {
        val auth = FirebaseAuth.getInstance()
        auth.currentUser?.let { onReady(it.uid); return }
        auth.signInAnonymously()
            .addOnSuccessListener { result -> result.user?.uid?.let(onReady) ?: onError(CloudException(R.string.no_connection)) }
            .addOnFailureListener(onError)
    }

    /** Ítem de Firestore de cada bloque: id, campos compartidos y el bloque. El texto usa su orden entre los textos. */
    private fun itemsOf(blocks: List<NoteStore.Block>): List<Triple<String, Map<String, Any>, NoteStore.Block>> {
        var texts = 0
        return blocks.mapIndexed { i, block ->
            val pos = i.toDouble()
            when (block) {
                is NoteStore.Block.Text -> Triple("txt_${texts++}", mapOf("type" to "text", "text" to block.text, "pos" to pos), block)
                is NoteStore.Block.Task -> Triple(block.id, mapOf("type" to "task", "text" to block.text, "done" to block.done, "pos" to pos), block)
                is NoteStore.Block.Image -> Triple("img_" + block.file.removeSuffix(".jpg"), mapOf("type" to "image", "pos" to pos), block)
            }
        }
    }

    private fun withImageData(context: Context, fields: Map<String, Any>, block: NoteStore.Block): Map<String, Any> {
        if (block !is NoteStore.Block.Image) return fields
        val data = NoteStore.sharedImageData(context, block.file) ?: return fields
        return fields + ("data" to data)
    }

    /** Sube la nota como lista compartida nueva y devuelve el id. Si ya estaba compartida, devuelve el de siempre. */
    fun share(context: Context, noteId: String, onDone: (String) -> Unit, onError: (Exception) -> Unit) {
        withUser({ uid ->
            val notes = NoteStore.all(context)
            val note = notes.optJSONObject(NoteStore.indexOf(notes, noteId))
            if (note == null) {
                onError(CloudException(R.string.note_gone))
                return@withUser
            }
            note.optString("shared").takeIf { it.isNotEmpty() }?.let { onDone(it); return@withUser }
            val ref = db.collection("lists").document()
            val blocks = NoteStore.blocks(note)
            // Primero la lista: las reglas piden ser miembro para escribir los ítems.
            ref.set(mapOf("owner" to uid, "members" to listOf(uid), "color" to note.optInt("color", 0),
                "created" to FieldValue.serverTimestamp()))
            itemsOf(blocks).chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { (id, fields, block) -> batch.set(items(ref.id).document(id), withImageData(context, fields, block)) }
                batch.commit()
            }
            note.put("shared", ref.id).put("owner", true)
                .put("blocks", NoteStore.blocksToJson(blocks)).put("text", NoteStore.plainText(blocks))
            NoteStore.saveAll(context, notes)
            onDone(ref.id)
        }, onError)
    }

    /** Se suma a una lista compartida por link. Devuelve el id de la nota local nueva (o la que ya estaba). */
    fun join(context: Context, listId: String, onDone: (String) -> Unit, onError: (Exception) -> Unit) {
        val notes = NoteStore.all(context)
        sharedIndex(notes, listId).takeIf { it >= 0 }?.let { onDone(notes.getJSONObject(it).optString("id")); return }
        withUser({ uid ->
            list(listId).get(Source.SERVER).addOnSuccessListener { snapshot ->
                if (!snapshot.exists()) {
                    onError(CloudException(R.string.list_gone))
                    return@addOnSuccessListener
                }
                fun download() {
                    items(listId).get(Source.SERVER).addOnSuccessListener { result ->
                        val all = NoteStore.all(context)
                        val noteId = UUID.randomUUID().toString()
                        all.put(org.json.JSONObject().put("id", noteId).put("text", "")
                            .put("color", (snapshot.getLong("color") ?: 0L).toInt().coerceIn(MemoWidget.colors.indices))
                            .put("blocks", org.json.JSONArray()).put("shared", listId).put("owner", false))
                        NoteStore.saveAll(context, all)
                        applyItems(context, listId, result.documents)
                        onDone(noteId)
                    }.addOnFailureListener(onError)
                }
                val members = snapshot.get("members") as? List<*> ?: emptyList<Any>()
                if (uid in members) download()
                else list(listId).update("members", FieldValue.arrayUnion(uid))
                    .addOnSuccessListener { download() }
                    .addOnFailureListener(onError)
            }.addOnFailureListener(onError)
        }, onError)
    }

    /**
     * Sube lo que cambió en el editor respecto de [base] (cómo estaba la nota al abrirla), campo por campo,
     * para no pisar lo que otro cambió mientras tanto.
     */
    fun pushEdit(context: Context, listId: String, base: List<NoteStore.Block>, now: List<NoteStore.Block>, baseColor: Int, color: Int) {
        val before = itemsOf(base).associate { it.first to it.second }
        val after = itemsOf(now)
        val batch = db.batch()
        var writes = 0
        after.forEach { (id, fields, block) ->
            val old = before[id]
            val changed = if (old == null) withImageData(context, fields, block) else fields.filter { (key, value) -> old[key] != value }
            if (changed.isNotEmpty()) {
                batch.set(items(listId).document(id), changed, SetOptions.merge())
                writes++
            }
        }
        val kept = after.map { it.first }.toSet()
        before.keys.filter { it !in kept }.forEach { batch.delete(items(listId).document(it)); writes++ }
        if (color != baseColor) { batch.update(list(listId), "color", color); writes++ }
        if (writes > 0) batch.commit()
        // Si otro cambió algo mientras se editaba, se vuelve a traer la lista completa.
        items(listId).get().addOnSuccessListener { applyItems(context, listId, it.documents) }
    }

    fun pushTaskDone(listId: String, taskId: String, done: Boolean) {
        items(listId).document(taskId).update("done", done)
    }

    /** El dueño deja de compartir: se borra la lista para todos y la nota queda solo en este celular. */
    fun stopSharing(context: Context, listId: String) {
        unlink(context, listId)
        items(listId).get().addOnSuccessListener { result ->
            result.documents.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { batch.delete(it.reference) }
                batch.commit()
            }
            list(listId).delete()
        }
    }

    /** Un invitado sale de la lista; su nota queda como copia solo en su celular. */
    fun leave(context: Context, listId: String) {
        unlink(context, listId)
        withUser({ uid -> list(listId).update("members", FieldValue.arrayRemove(uid)) }, {})
    }

    private fun sharedIndex(notes: org.json.JSONArray, listId: String): Int {
        for (i in 0 until notes.length()) if (notes.optJSONObject(i)?.optString("shared") == listId) return i
        return -1
    }

    /** La nota deja de estar compartida en este celular (se conserva su contenido). */
    private fun unlink(context: Context, listId: String) {
        val notes = NoteStore.all(context)
        val note = notes.optJSONObject(sharedIndex(notes, listId)) ?: return
        note.remove("shared")
        note.remove("owner")
        NoteStore.saveAll(context, notes)
    }

    /** Reemplaza el contenido de la nota local por el de la lista. Devuelve true si cambió algo. */
    private fun applyItems(context: Context, listId: String, docs: List<DocumentSnapshot>): Boolean {
        val notes = NoteStore.all(context)
        val note = notes.optJSONObject(sharedIndex(notes, listId)) ?: return false
        // Los recordatorios son de cada uno: se conservan los de este celular.
        val reminders = NoteStore.blocks(note).filterIsInstance<NoteStore.Block.Task>().associateBy { it.id }
        val blocks = docs.sortedBy { it.getDouble("pos") ?: 0.0 }.mapNotNull { doc ->
            when (doc.getString("type")) {
                "task" -> NoteStore.Block.Task(doc.id, doc.getString("text").orEmpty(), doc.getBoolean("done") ?: false,
                    reminders[doc.id]?.remindAt ?: 0, reminders[doc.id]?.repeat ?: Reminders.NONE)
                "image" -> {
                    val file = doc.id.removePrefix("img_") + ".jpg"
                    if (NoteStore.hasImage(context, file) || NoteStore.saveImageData(context, file, doc.getString("data"))) {
                        NoteStore.Block.Image(file)
                    } else null
                }
                else -> NoteStore.Block.Text(doc.getString("text").orEmpty())
            }
        }
        val json = NoteStore.blocksToJson(blocks)
        if (json.toString() == note.optJSONArray("blocks")?.toString()) return false
        note.put("blocks", json).put("text", NoteStore.plainText(blocks))
        NoteStore.saveAll(context, notes)
        return true
    }

    private fun applyColor(context: Context, listId: String, color: Int): Boolean {
        val notes = NoteStore.all(context)
        val note = notes.optJSONObject(sharedIndex(notes, listId)) ?: return false
        if (note.optInt("color", 0) == color) return false
        note.put("color", color.coerceIn(MemoWidget.colors.indices))
        NoteStore.saveAll(context, notes)
        return true
    }

    /**
     * Trae cada lista compartida y aplica lo que cambiaron otras personas. Devuelve qué cambió en cada una.
     * Bloquea el hilo: se usa desde [ListWatchWorker], nunca desde el hilo principal.
     * Lo que este celular cambió sin internet viaja dentro de la respuesta de Firestore, así que no cuenta como cambio.
     */
    fun fetchChanges(context: Context): List<ListChange> {
        if (FirebaseAuth.getInstance().currentUser == null) return emptyList()
        val notes = NoteStore.all(context)
        val shared = (0 until notes.length()).mapNotNull { notes.optJSONObject(it) }.filter { it.optString("shared").isNotEmpty() }
        return shared.mapNotNull { note ->
            val listId = note.optString("shared")
            val before = NoteStore.blocks(note)
            val snapshot = try {
                Tasks.await(items(listId).get(), 30, TimeUnit.SECONDS)
            } catch (_: Exception) {
                return@mapNotNull null  // Sin internet, o la lista ya no existe.
            }
            if (snapshot.metadata.isFromCache || !applyItems(context, listId, snapshot.documents)) return@mapNotNull null
            val all = NoteStore.all(context)
            val after = all.optJSONObject(sharedIndex(all, listId))?.let { NoteStore.blocks(it) } ?: return@mapNotNull null
            ListChange(note.optString("id"), ListWatcher.listName(context, after), ListWatcher.describe(context, before, after))
        }
    }

    /**
     * Escucha los cambios de todas las listas compartidas mientras la app está abierta.
     * [onChange] se llama cuando algo cambió en el celular por un cambio de otra persona.
     */
    fun listen(context: Context, onChange: () -> Unit): List<ListenerRegistration> {
        val notes = NoteStore.all(context)
        val listIds = (0 until notes.length()).mapNotNull { notes.optJSONObject(it)?.optString("shared")?.takeIf { id -> id.isNotEmpty() } }
        return listIds.flatMap { listId ->
            listOf(
                list(listId).addSnapshotListener { snapshot, error ->
                    val removed = error?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                        (snapshot != null && !snapshot.exists() && !snapshot.metadata.isFromCache)
                    if (removed) {
                        unlink(context, listId)
                        onChange()
                    } else {
                        val color = snapshot?.getLong("color")?.toInt()
                        if (color != null && applyColor(context, listId, color)) onChange()
                    }
                },
                items(listId).addSnapshotListener { snapshot, _ ->
                    if (snapshot != null && applyItems(context, listId, snapshot.documents)) onChange()
                },
            )
        }
    }
}
