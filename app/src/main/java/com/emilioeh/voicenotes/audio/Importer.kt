package com.emilioeh.voicenotes.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.data.RecordingStore

/** Copies audio shared to the app or picked with the file picker into app storage. */
object Importer {

    fun import(
        context: Context,
        store: RecordingStore,
        uri: Uri,
        folderId: String? = null,
        createdAt: Long? = null,
        source: String = "imported",
    ): Recording {
        val resolver = context.contentResolver
        var name: String? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        }
        if (name == null) name = uri.lastPathSegment?.substringAfterLast('/')

        val mime = resolver.getType(uri)
        val extFromName = name?.substringAfterLast('.', "")?.takeIf { it.length in 1..5 }
        val ext = extFromName ?: mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) } ?: "audio"
        val title = name?.substringBeforeLast('.')?.ifBlank { null } ?: "Imported audio"

        // The Notra names files by number, so those get a real title from the summary model later.
        val titleBy = if (source == "notra") com.emilioeh.voicenotes.data.Recording.TITLE_APP
            else com.emilioeh.voicenotes.data.Recording.TITLE_FILE
        val rec = store.create(title, source, ext, folderId, createdAt ?: System.currentTimeMillis(), titleBy)
        val dest = store.audioFile(rec)
        try {
            resolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Could not open the file" }
                dest.outputStream().use { input.copyTo(it, 1 shl 16) }
            }
        } catch (t: Throwable) {
            store.delete(rec.id)
            throw t
        }

        val updated = rec.copy(durationMs = durationOf(dest))
        store.save(updated)
        return updated
    }

    /** How long a sound file is, or 0 when that can't be read. */
    fun durationOf(f: java.io.File): Long = runCatching {
        MediaMetadataRetriever().run {
            try {
                setDataSource(f.absolutePath)
                extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                release()
            }
        }
    }.getOrDefault(0L)
}
