package com.emilioeh.voicenotes.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * A file or folder outside the app. Used for the folder the user picked ([Picked]); the tests use
 * plain files ([Plain]).
 */
interface Place {
    val name: String
    val isDir: Boolean
    val size: Long
    /** When it last changed, or 0 when that isn't known. */
    val modified: Long

    /** What's in this folder, read in one go. */
    fun list(): List<Place>
    fun makeDir(name: String): Place
    fun makeFile(name: String): Place
    fun read(): InputStream
    /** Writes the file from the start, over what was there. */
    fun write(): OutputStream
    fun delete(): Boolean
    /** Gives it another name in the same folder; false when that didn't work. */
    fun rename(to: String): Boolean

    fun find(name: String): Place? = list().firstOrNull { it.name == name }
    fun dir(name: String): Place = list().firstOrNull { it.name == name && it.isDir } ?: makeDir(name)
    fun file(name: String): Place = list().firstOrNull { it.name == name && !it.isDir } ?: makeFile(name)

    /** An ordinary file or folder. */
    class Plain(private val f: File) : Place {
        override val name: String get() = f.name
        override val isDir: Boolean get() = f.isDirectory
        override val size: Long get() = f.length()
        override val modified: Long get() = f.lastModified()
        override fun list() = f.listFiles().orEmpty().map { Plain(it) }
        override fun makeDir(name: String) = Plain(File(f, name).apply { mkdirs() })
        override fun makeFile(name: String) = Plain(File(f, name).apply { createNewFile() })
        override fun read(): InputStream = f.inputStream()
        override fun write(): OutputStream = f.outputStream()
        override fun delete() = f.deleteRecursively()
        override fun rename(to: String) = f.renameTo(File(f.parentFile, to))
    }

    /** Something in a folder the user picked with Android's folder picker. */
    class Picked private constructor(
        private val ctx: Context,
        private val tree: Uri,
        private var id: String,
        override val name: String,
        private val mime: String,
        override val size: Long,
        override val modified: Long,
    ) : Place {
        override val isDir: Boolean get() = mime == DocumentsContract.Document.MIME_TYPE_DIR
        private val uri: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, id)

        override fun list(): List<Place> {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val out = ArrayList<Place>()
            val c = ctx.contentResolver.query(children, COLUMNS, null, null, null) ?: throw IllegalStateException("Couldn't look in $name")
            c.use { while (it.moveToNext()) out += from(ctx, tree, it) }
            return out
        }

        override fun makeDir(name: String): Place = make(DocumentsContract.Document.MIME_TYPE_DIR, name)

        override fun makeFile(name: String): Place {
            val ext = name.substringAfterLast('.', "").lowercase()
            return make(MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream", name)
        }

        private fun make(mime: String, name: String): Place {
            val made = DocumentsContract.createDocument(ctx.contentResolver, uri, mime, name)
                ?: throw IllegalStateException("Couldn't make $name")
            return Picked(ctx, tree, DocumentsContract.getDocumentId(made), name, mime, 0, 0)
        }

        override fun read(): InputStream = ctx.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Couldn't open $name")

        override fun write(): OutputStream =
            runCatching { ctx.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: ctx.contentResolver.openOutputStream(uri, "w")
                ?: throw IllegalStateException("Couldn't write $name")

        override fun delete() = runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, uri) }.getOrDefault(false)

        override fun rename(to: String): Boolean {
            val now = runCatching { DocumentsContract.renameDocument(ctx.contentResolver, uri, to) }.getOrNull() ?: return false
            id = DocumentsContract.getDocumentId(now)
            return true
        }

        companion object {
            private val COLUMNS = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )

            private fun from(ctx: Context, tree: Uri, c: android.database.Cursor) = Picked(
                ctx, tree, c.getString(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(),
                if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4),
            )

            /** The picked folder itself, or null when the app can't reach it any more (deleted, moved, or no longer allowed). */
            fun root(ctx: Context, tree: Uri): Place? = runCatching {
                val allowed = ctx.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission && it.isReadPermission }
                if (!allowed) return null
                val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                ctx.contentResolver.query(doc, COLUMNS, null, null, null)?.use { if (it.moveToFirst()) from(ctx, tree, it) else null }
            }.getOrNull()
        }
    }
}

/** Fills a file in this folder so that a copy cut short never replaces a good one: written beside it first, then swapped in. */
internal fun Place.replace(name: String, write: (OutputStream) -> Unit) {
    val here = list()
    here.filter { it.name == name + NEW }.forEach { it.delete() }
    val fresh = makeFile(name + NEW)
    fresh.write().use(write)
    here.firstOrNull { it.name == name }?.delete()
    if (!fresh.rename(name)) {
        // This place can't rename: write it straight.
        file(name).write().use(write)
        fresh.delete()
    }
}

/** The end of the name of a file that's still being written. */
internal const val NEW = ".new"
