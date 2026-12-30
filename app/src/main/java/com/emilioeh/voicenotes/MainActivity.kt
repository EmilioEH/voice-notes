package com.emilioeh.voicenotes

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.emilioeh.voicenotes.data.Theme
import com.emilioeh.voicenotes.ui.AppActions
import com.emilioeh.voicenotes.ui.AppRoot
import com.emilioeh.voicenotes.ui.AppViewModel
import com.emilioeh.voicenotes.ui.Opening
import com.emilioeh.voicenotes.ui.Screen
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()

    /** Folder that the next import or recording goes into, set just before asking. */
    private var pendingFolderId: String? = null

    /** A shortcut or the widget asked to record or import; done once the screen is showing. */
    private var pendingAction: String? = null

    private val pickAudio = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        importFiles(uris, pendingFolderId)
    }

    /** PDF and EPUB files go to To listen; audio and video become recordings. */
    private fun importFiles(uris: List<Uri>, folderId: String?) {
        val (docs, media) = uris.partition { uri ->
            val type = runCatching { contentResolver.getType(uri) }.getOrNull().orEmpty()
            val name = uri.lastPathSegment.orEmpty()
            type == "application/pdf" || type == "application/epub+zip" ||
                (!type.startsWith("audio/") && !type.startsWith("video/") &&
                    (name.endsWith(".pdf", true) || name.endsWith(".epub", true)))
        }
        docs.forEach { vm.importDocument(it, folderId) }
        if (media.isNotEmpty()) vm.importUris(media, folderId)
    }

    private val pickStorageFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && keepAccess(uri, write = true)) vm.setStorageFolder(uri)
        else if (uri != null) vm.message("Couldn't keep access to that folder. Try another one.")
    }

    private val pickNotraFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && keepAccess(uri, write = false)) vm.setNotraFolder(uri)
        else if (uri != null) vm.message("Couldn't keep access to the Notra. Try again.")
    }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startRecording(pendingFolderId) else vm.message("Vox Motif needs microphone access to record")
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dress(vm.core.settings.current.theme)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (savedInstanceState == null) handleIntent(intent)

        // The opening plays only when the app is opened from its icon, not for a shared file or a shortcut.
        val opening = Opening.choose(
            this,
            fromIcon = savedInstanceState == null && intent?.action == Intent.ACTION_MAIN &&
                intent?.getBooleanExtra(EXTRA_OPEN_RECORDER, false) != true && !RecordingService.state.value.active,
        )

        lifecycleScope.launch { vm.core.settings.values.map { it.theme }.distinctUntilChanged().drop(1).collect { dress(it) } }

        setContent {
            AppRoot(
                vm = vm,
                opening = opening,
                actions = AppActions(
                    onRecord = ::requestRecord,
                    onImport = { folderId ->
                        pendingFolderId = folderId
                        pickAudio.launch(IMPORT_TYPES)
                    },
                    pickStorageFolder = { pickStorageFolder.launch(null) },
                    pickNotraFolder = { pickNotraFolder.launch(null) },
                ),
            )
        }
    }

    /** Puts the phone's own bars, the window behind the app and the next start's first frame in line with [theme]. */
    private fun dress(theme: Theme) {
        val dark = theme.dark((resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
        val black = theme == Theme.OLED
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
            navigationBarStyle = SystemBarStyle.auto(NAV_LIGHT, NAV_DARK) { dark },
        )
        // Android lays a gray veil behind its three buttons, which true black doesn't need.
        if (black) window.isNavigationBarContrastEnforced = false
        window.setBackgroundDrawable(ColorDrawable(if (black) Color.BLACK else getColor(R.color.canvas)))
        if (Build.VERSION.SDK_INT >= 31) runCatching { splashScreen.setSplashScreenTheme(if (black) R.style.Theme_VoiceNotes_Oled else R.style.Theme_VoiceNotes) }
    }

    override fun onResume() {
        super.onResume()
        val action = pendingAction ?: return
        pendingAction = null
        when (action) {
            ACTION_RECORD -> requestRecord(null)
            ACTION_IMPORT -> {
                pendingFolderId = null
                pickAudio.launch(IMPORT_TYPES)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun keepAccess(uri: Uri, write: Boolean): Boolean = runCatching {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        contentResolver.takePersistableUriPermission(uri, flags)
    }.isSuccess

    private fun requestRecord(folderId: String?) {
        if (RecordingService.state.value.active) {
            vm.navigate(Screen.Recorder)
            return
        }
        pendingFolderId = folderId
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            vm.startRecording(folderId)
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra(EXTRA_OPEN_RECORDER, false)) {
            if (RecordingService.state.value.active) vm.navigate(Screen.Recorder)
            return
        }
        when (intent.action) {
            ACTION_RECORD, ACTION_IMPORT -> {
                pendingAction = intent.action
                return
            }
            ACTION_SEARCH -> {
                vm.showTab(com.emilioeh.voicenotes.ui.Tab.TODAY)
                vm.openSearch()
                return
            }
            ACTION_OPEN_RECORDING -> {
                intent.getStringExtra(EXTRA_RECORDING_ID)?.let { vm.openRecording(it) }
                return
            }
            ACTION_OPEN_LISTEN -> {
                vm.openListening()
                return
            }
            ACTION_NOTRA_IMPORT, UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                vm.importFromNotra(pluggedIn = true)
                return
            }
        }
        // A web page shared from a browser comes as text (a link), not a file.
        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true &&
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) == null
        ) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!text.isNullOrBlank()) vm.importShared(text, intent.getStringExtra(Intent.EXTRA_SUBJECT))
            return
        }
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> emptyList()
        }
        if (uris.isNotEmpty()) importFiles(uris, null)
    }

    companion object {
        /** What enableEdgeToEdge puts behind the three navigation buttons itself. */
        private val NAV_LIGHT = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        private val NAV_DARK = Color.argb(0x80, 0x1b, 0x1b, 0x1b)

        /** What the import picker offers: recordings, and PDF or EPUB files to listen to. */
        val IMPORT_TYPES = arrayOf("audio/*", "video/*", "application/pdf", "application/epub+zip")

        const val EXTRA_OPEN_RECORDER = "open_recorder"
        const val EXTRA_RECORDING_ID = "recording_id"
        const val ACTION_RECORD = "com.emilioeh.voicenotes.action.RECORD"
        const val ACTION_IMPORT = "com.emilioeh.voicenotes.action.IMPORT"
        const val ACTION_SEARCH = "com.emilioeh.voicenotes.action.SEARCH"
        const val ACTION_OPEN_RECORDING = "com.emilioeh.voicenotes.action.OPEN_RECORDING"
        const val ACTION_NOTRA_IMPORT = "com.emilioeh.voicenotes.action.NOTRA_IMPORT"
        const val ACTION_OPEN_LISTEN = "com.emilioeh.voicenotes.action.OPEN_LISTEN"
    }
}
