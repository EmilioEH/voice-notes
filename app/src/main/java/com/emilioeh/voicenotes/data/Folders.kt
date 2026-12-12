package com.emilioeh.voicenotes.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Folder(val id: String, val name: String, val createdAt: Long)

/** The user's folders, kept in filesDir/folders.json. A recording points at its folder by id. */
class FolderStore(context: Context) {

    private val file = File(context.filesDir, "folders.json")

    private val _folders = MutableStateFlow(read())
    val folders: StateFlow<List<Folder>> = _folders.asStateFlow()

    private fun read(): List<Folder> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Folder(o.getString("id"), o.getString("name"), o.optLong("createdAt"))
        }
    }.getOrDefault(emptyList()).sortedBy { it.name.lowercase() }

    private fun write(list: List<Folder>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("createdAt", it.createdAt)) }
        file.writeText(arr.toString(2))
        _folders.value = list.sortedBy { it.name.lowercase() }
    }

    fun get(id: String?): Folder? = id?.let { i -> _folders.value.firstOrNull { it.id == i } }

    @Synchronized
    fun create(name: String): Folder {
        val f = Folder(UUID.randomUUID().toString(), name.trim().ifBlank { "New folder" }, System.currentTimeMillis())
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

    /** Removes the folder only. The caller moves its recordings out first. */
    @Synchronized
    fun delete(id: String) {
        write(_folders.value.filterNot { it.id == id })
    }
}
