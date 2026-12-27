package com.emilioeh.voicenotes.storage

import android.content.Context
import com.emilioeh.voicenotes.VoiceNotesApp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.attribute.FileTime
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * What the app knows beside the sound files, cut into parts that are saved one zip each: every
 * recording's transcript, notes, ticks and days; every piece to listen to; and the folders, voices,
 * recaps, links with what was kept or dismissed, and settings. Enough to bring the app back as it was.
 */
class AppData(private val app: VoiceNotesApp) {

    private val home: File = app.filesDir

    /** One zip: its name in the saved folder, the files in it (by the name each has there), and small texts made on the spot. */
    class Part(val name: String, val files: Map<String, File>, val texts: Map<String, String> = emptyMap()) {
        /** Changes whenever anything in the part does. */
        val sig: String get() = files.entries.joinToString("\n") { (n, f) -> "$n ${f.length()} ${f.lastModified()}" } + texts.entries.joinToString { it.key + it.value.hashCode() }
    }

    private fun inside(dir: File, under: File = dir): Map<String, File> =
        dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.sortedBy { it.path }.associateBy { it.relativeTo(under).path }

    /** A recording without its sound file, which is saved as it is; [where] says where. */
    fun recording(id: String, audioName: String, where: JSONObject): Part =
        Part("$RECORDINGS/$id.zip", inside(app.store.dir(id)).filterKeys { it != audioName }, mapOf(WHERE to where.toString()))

    fun reads(): List<Part> = app.reads.reads.value.map { r ->
        val f = File(home, "reads/${r.id}.json")
        val aloud = File(home, "reads/${r.id}${com.emilioeh.voicenotes.data.Aloud.ENDING}")
        Part("$READS/${r.id}.zip", listOf(f, aloud).filter { it == f || it.exists() }.associateBy { it.name })
    }

    /** The parts that aren't about one recording or piece. */
    fun rest(): List<Part> = listOf(
        Part(
            APP,
            listOf("folders.json", "voiceprints.json", "folder-ideas.json", "folder-ideas-new.json").map { File(home, it) }.filter { it.exists() }.associateBy { it.name } +
                inside(File(home, "recaps"), home),
            mapOf(PREFS to prefsOut().toString()),
        ),
        Part(LINKS, inside(File(home, "connections"), home)),
        Part(RUNS, inside(File(home, "runs"), home)),
        Part(VOICES, inside(File(home, com.emilioeh.voicenotes.listen.VoiceShelf.DIR), home)),
    ).filter { it.files.isNotEmpty() || it.texts.isNotEmpty() }

    fun write(part: Part, out: OutputStream) {
        ZipOutputStream(out.buffered()).use { z ->
            part.texts.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() }
            part.files.forEach { (n, f) ->
                if (!f.exists()) return@forEach
                z.putNextEntry(ZipEntry(n).apply { setLastModifiedTime(FileTime.fromMillis(f.lastModified())) })
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }

    /**
     * Unpacks a part into [to]. [take] picks the files; one it turns down is left out. Returns the small
     * texts that came with it and whether every file was taken.
     */
    fun read(input: InputStream, to: File, take: (File) -> Boolean = { true }): Pair<Map<String, String>, Boolean> {
        val texts = HashMap<String, String>()
        var all = true
        val base = to.canonicalPath + File.separator
        ZipInputStream(input.buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                if (e.name == WHERE || e.name == PREFS) { texts[e.name] = z.readBytes().toString(Charsets.UTF_8); continue }
                val f = File(to, e.name)
                if (!f.canonicalPath.startsWith(base)) continue // never outside the app's own files
                if (!take(f)) { all = false; continue }
                f.parentFile?.mkdirs()
                val tmp = File(f.path + ".tmp")
                tmp.outputStream().use { z.copyTo(it) }
                tmp.renameTo(f)
                e.lastModifiedTime?.let { f.setLastModified(it.toMillis()) }
            }
        }
        return texts to all
    }

    // ------------------------------------------------------------------ choices kept as settings

    private fun prefsOut(): JSONObject = JSONObject().apply {
        KEPT.forEach { (file, leaveOut) ->
            val o = JSONObject()
            app.getSharedPreferences(file, Context.MODE_PRIVATE).all.toSortedMap().forEach { (k, v) ->
                if (k in leaveOut || v == null) return@forEach
                o.put(
                    k,
                    when (v) {
                        is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(v.map { it.toString() }.sorted()))
                        is Boolean -> JSONObject().put("t", "bool").put("v", v)
                        is Int -> JSONObject().put("t", "int").put("v", v)
                        is Long -> JSONObject().put("t", "long").put("v", v)
                        is Float -> JSONObject().put("t", "float").put("v", v.toDouble())
                        else -> JSONObject().put("t", "text").put("v", v.toString())
                    },
                )
            }
            put(file, o)
        }
    }

    fun prefsIn(text: String) {
        val all = JSONObject(text)
        KEPT.forEach { (file, leaveOut) ->
            val o = all.optJSONObject(file) ?: return@forEach
            val e = app.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            o.keys().forEach { k ->
                if (k in leaveOut) return@forEach
                val x = o.getJSONObject(k)
                when (x.getString("t")) {
                    "set" -> e.putStringSet(k, x.getJSONArray("v").let { a -> List(a.length()) { a.getString(it) }.toSet() })
                    "bool" -> e.putBoolean(k, x.getBoolean("v"))
                    "int" -> e.putInt(k, x.getInt("v"))
                    "long" -> e.putLong(k, x.getLong("v"))
                    "float" -> e.putFloat(k, x.getDouble("v").toFloat())
                    else -> e.putString(k, x.getString("v"))
                }
            }
            e.commit()
        }
    }

    companion object {
        const val RECORDINGS = "recordings"
        const val READS = "reads"
        const val APP = "app.zip"
        const val LINKS = "links.zip"
        const val RUNS = "runs.zip"
        const val VOICES = "voices.zip"
        const val WHERE = "where.json"
        const val PREFS = "choices.json"

        /** Choices kept as settings, and the ones left out because they only make sense on one install. */
        private val KEPT = mapOf(
            "settings" to setOf("storage_uri", "notra_uri", "folder_asked"),
            "listen" to emptySet(),
            "links_seen" to emptySet(),
            "folder_looks" to emptySet(),
            "notra" to emptySet(),
            "models" to setOf("active"),
            "old_copies" to emptySet(),
        )
    }
}
