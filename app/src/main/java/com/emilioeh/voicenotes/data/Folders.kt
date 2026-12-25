package com.emilioeh.voicenotes.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A folder; [parentId] is the folder it sits in, or null for one on the home screen. */
data class Folder(val id: String, val name: String, val createdAt: Long, val parentId: String? = null)

/** The user's folders, kept in filesDir/folders.json. A recording points at its folder by id. */
class FolderStore(context: Context) {

    private val file = File(context.filesDir, "folders.json")

    private val _folders = MutableStateFlow(read())
    val folders: StateFlow<List<Folder>> = _folders.asStateFlow()

    private fun read(): List<Folder> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Folder(o.getString("id"), o.getString("name"), o.optLong("createdAt"), o.optString("parentId").ifBlank { null })
        }
    }.getOrDefault(emptyList()).sortedBy { it.name.lowercase() }

    private fun write(list: List<Folder>) {
        val arr = JSONArray()
        list.forEach { f ->
            arr.put(JSONObject().put("id", f.id).put("name", f.name).put("createdAt", f.createdAt).apply { if (f.parentId != null) put("parentId", f.parentId) })
        }
        file.writeText(arr.toString(2))
        _folders.value = list.sortedBy { it.name.lowercase() }
    }

    /** Reads the folders again after they were brought back from a saved copy. */
    @Synchronized
    fun reload() { _folders.value = read() }

    /** After [reload]ing saved folders: keeps these too, when they aren't among them. */
    @Synchronized
    fun keepAlso(list: List<Folder>) {
        val now = read()
        write(now + list.filter { f -> now.none { it.id == f.id } })
    }

    fun get(id: String?): Folder? = id?.let { i -> _folders.value.firstOrNull { it.id == i } }

    /** The folders from the top down to [id], itself last; empty for home. */
    fun path(id: String?): List<Folder> {
        val out = mutableListOf<Folder>()
        var at = get(id)
        while (at != null && out.none { it.id == at!!.id }) {
            out.add(0, at)
            at = get(at.parentId)
        }
        return out
    }

    /** The folder and every folder inside it, at any depth. */
    fun withInside(id: String): Set<String> {
        val all = _folders.value
        val out = mutableSetOf(id)
        var grew = true
        while (grew) {
            grew = false
            all.forEach { if (it.parentId in out && out.add(it.id)) grew = true }
        }
        return out
    }

    @Synchronized
    fun create(name: String, parentId: String? = null): Folder {
        val f = Folder(UUID.randomUUID().toString(), name.trim().ifBlank { "New folder" }, System.currentTimeMillis(), parentId)
        write(_folders.value + f)
        return f
    }

    @Synchronized
    fun findOrCreate(name: String): Folder =
        _folders.value.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: create(name)

    @Synchronized
    fun rename(id: String, name: String) {
        if (name.isBlank()) return
        write(_folders.value.map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    /** Removes the folder only; folders inside it move up a level. The caller moves its recordings out first. */
    @Synchronized
    fun delete(id: String) {
        val gone = get(id) ?: return
        write(_folders.value.filterNot { it.id == id }.map { if (it.parentId == id) it.copy(parentId = gone.parentId) else it })
    }
}
