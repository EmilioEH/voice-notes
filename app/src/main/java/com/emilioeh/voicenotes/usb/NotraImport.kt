package com.emilioeh.voicenotes.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.storage.StorageManager
import androidx.documentfile.provider.DocumentFile
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.audio.Importer
import com.emilioeh.voicenotes.data.Recording
import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.work.Notifier
import kotlin.concurrent.thread

/**
 * Brings in new recordings from the BOYA Notra. In USB drive mode the Notra shows up on the phone
 * as a USB drive. The user picks it once with the system folder picker; after that, plugging it
 * in lets the app copy any recordings it hasn't seen yet.
 */
object NotraImport {

    const val FOLDER_NAME = "BOYA Notra"

    private val AUDIO = setOf("wav", "mp3", "m4a", "aac", "ogg", "opus", "flac", "amr", "3gp", "wma", "mp4")

    data class Found(val uri: Uri, val name: String, val size: Long, val lastModified: Long) {
        val key: String get() = "$name|$size|$lastModified"
    }

    data class Result(val imported: List<Recording>, val failed: Int, val reachable: Boolean)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("notra", Context.MODE_PRIVATE)

    fun seen(ctx: Context): Set<String> = prefs(ctx).getStringSet("seen", emptySet()).orEmpty()

    fun markSeen(ctx: Context, keys: Collection<String>) {
        val all = seen(ctx) + keys
        prefs(ctx).edit().putStringSet("seen", HashSet(all)).apply()
    }

    fun forgetSeen(ctx: Context) {
        prefs(ctx).edit().remove("seen").apply()
    }

    /** Every audio file on the Notra, or null if it isn't plugged in or can't be read. */
    fun list(ctx: Context, tree: Uri): List<Found>? {
        val root = runCatching { DocumentFile.fromTreeUri(ctx, tree) }.getOrNull() ?: return null
        if (!runCatching { root.exists() && root.canRead() }.getOrDefault(false)) return null
        val out = ArrayList<Found>()
        fun walk(dir: DocumentFile, depth: Int) {
            val kids = runCatching { dir.listFiles() }.getOrNull() ?: return
            for (f in kids) {
                val name = f.name ?: continue
                if (name.startsWith(".") || name.equals("System Volume Information", ignoreCase = true)) continue
                if (f.isDirectory) {
                    if (depth < 4) walk(f, depth + 1)
                } else if (name.substringAfterLast('.', "").lowercase() in AUDIO && f.length() > 0) {
                    out += Found(f.uri, name, f.length(), f.lastModified())
                }
            }
        }
        walk(root, 0)
        return out.sortedBy { it.lastModified }
    }

    /** Waits up to [timeoutMs] for the drive to be readable, since it mounts a moment after plugging in. */
    fun waitAndList(ctx: Context, tree: Uri, timeoutMs: Long): List<Found>? {
        val until = System.currentTimeMillis() + timeoutMs
        while (true) {
            list(ctx, tree)?.let { return it }
            if (System.currentTimeMillis() >= until) return null
            Thread.sleep(1000)
        }
    }

    fun newFiles(ctx: Context, tree: Uri, timeoutMs: Long = 0): List<Found>? {
        val all = (if (timeoutMs > 0) waitAndList(ctx, tree, timeoutMs) else list(ctx, tree)) ?: return null
        val seen = seen(ctx)
        return all.filter { it.key !in seen }
    }

    /** Copies new recordings into the app, in the BOYA Notra folder. Runs on a background thread. */
    fun importNew(ctx: Context, timeoutMs: Long): Result {
        val app = VoiceNotesApp.instance
        val tree = app.settings.current.notraUri?.let(Uri::parse) ?: return Result(emptyList(), 0, false)
        val files = newFiles(ctx, tree, timeoutMs) ?: return Result(emptyList(), 0, false)
        if (files.isEmpty()) return Result(emptyList(), 0, true)
        val folder = app.folders.findOrCreate(FOLDER_NAME)
        val ok = ArrayList<Recording>()
        var failed = 0
        for (f in files) {
            runCatching {
                Importer.import(ctx, app.store, f.uri, folderId = folder.id, createdAt = f.lastModified.takeIf { it > 0 }, source = "notra")
            }.onSuccess {
                ok += it
                markSeen(ctx, listOf(f.key))
            }.onFailure {
                failed++
                CrashReporter.crumb("Notra import failed for ${f.name}: ${it.message}")
            }
        }
        return Result(ok, failed, true)
    }

    /** A plain-text list of connected USB devices and storage, to see how the Notra shows up. */
    fun usbReport(ctx: Context): String = buildString {
        val usb = ctx.getSystemService(UsbManager::class.java)
        val devices = runCatching { usb.deviceList.values.toList() }.getOrDefault(emptyList())
        append("USB devices: ").append(devices.size).append('\n')
        devices.forEach { d ->
            append("- ")
            append(runCatching { d.manufacturerName }.getOrNull() ?: "?").append(' ')
            append(runCatching { d.productName }.getOrNull() ?: d.deviceName)
            append(" · vendor %04x product %04x · class %d".format(d.vendorId, d.productId, d.deviceClass))
            val ifaces = (0 until d.interfaceCount).map { d.getInterface(it).interfaceClass }
            append(" · interface classes ").append(ifaces.joinToString(",")).append('\n')
        }
        val sm = ctx.getSystemService(StorageManager::class.java)
        val vols = runCatching { sm.storageVolumes }.getOrDefault(emptyList())
        append("\nStorage: ").append(vols.size).append('\n')
        vols.forEach { v ->
            append("- ").append(v.getDescription(ctx))
            append(if (v.isRemovable) " · removable" else " · built in")
            append(" · ").append(v.state).append('\n')
        }
        append("\nClass 8 means USB drive (mass storage). Class 1 means audio, 6 means camera or MTP.")
    }
}

/**
 * Android announces a newly mounted drive. If it's the Notra and it has recordings the app hasn't
 * seen, bring them in (app open) or post a notification to do it with one tap (app closed).
 */
class StorageMountReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MEDIA_MOUNTED) return
        val app = VoiceNotesApp.instance
        val tree = app.settings.current.notraUri?.let(Uri::parse) ?: return
        val pending = goAsync()
        thread(name = "notra-check") {
            try {
                val files = NotraImport.newFiles(context, tree, timeoutMs = 4000)
                if (!files.isNullOrEmpty()) {
                    if (app.isForeground) app.notraConnected.tryEmit(Unit)
                    else Notifier.notraConnected(context, files.size)
                }
            } catch (t: Throwable) {
                CrashReporter.crumb("Notra check failed: ${t.message}")
            } finally {
                pending.finish()
            }
        }
    }
}
