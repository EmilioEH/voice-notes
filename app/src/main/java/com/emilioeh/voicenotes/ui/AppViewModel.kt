package com.emilioeh.voicenotes.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.audio.Importer
import com.emilioeh.voicenotes.data.ListQuery
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.Chapter
import com.emilioeh.voicenotes.listen.ListenState
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Span
import com.emilioeh.voicenotes.listen.Sentences
import com.emilioeh.voicenotes.models.ModelKind
import com.emilioeh.voicenotes.usb.NotraImport
import com.emilioeh.voicenotes.work.Notifier
import com.emilioeh.voicenotes.work.RecordingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class Screen {
    /** Today: the page the app opens on. Every other page sits on top of it, so Back always ends here. */
    data object Home : Screen()
    /** Every recording and piece to listen to, and the folders. */
    data object Library : Screen()
    /** A search by words: everything, or one folder. */
    data class Search(val folderId: String? = null) : Screen()
    /** The to-dos page: every to-do from every note. */
    data object Todos : Screen()
    /** The daily recap: one day's recordings, what was learned, and what to follow up on. Opens at [day] (an epoch day), or today. */
    data class Recap(val day: Long? = null) : Screen()
    /** Connections: ideas that link across recordings and readings. */
    data object Links : Screen()
    data object Recorder : Screen()
    /** A note; [jump] opens it at a passage a search found. */
    data class Detail(val id: String, val jump: Jump? = null) : Screen()
    /** Settings: one list, each row opening its page. */
    data object Settings : Screen()
    /** One page of Settings. [at] opens the models at the first one of that kind. */
    data class SettingsPage(val page: SettingsPart, val at: ModelKind? = null) : Screen()
    data class HfBrowser(val kind: ModelKind) : Screen()
    data object Runs : Screen()
    data class FolderView(val id: String) : Screen()
    /** The text of a page, a file or a book, to read. With [jump] it shows a passage found there and keeps its place where it was. */
    data class Reading(val id: String, val jump: Jump? = null) : Screen()
    /** Focus mode: listening to a saved page with big controls. */
    data class Focus(val id: String) : Screen()
    /** Test screen for the knowledge index: search everything by meaning. */
    data object SearchTest : Screen()
}

/**
 * Where to open a note or a page so a search result lands on its passage: [atMs] in a transcript,
 * a notes [section] ("Decisions"), or a reading's first paragraph [block]. [text] is the passage,
 * used to mark the lines it covers. [play] starts the recording there (a to-do's source line).
 */
data class Jump(val atMs: Long = -1, val section: String? = null, val block: Int = -1, val text: String = "", val play: Boolean = false)

/** The test search screen's last search, kept while a result is open so Back returns to it. */
data class SearchMemory(
    val query: String = "",
    val folderId: String? = null,
    val results: List<com.emilioeh.voicenotes.data.KnowledgeIndex.Found>? = null,
    val took: Long = 0,
    val index: Int = 0,
    val offset: Int = 0,
)

/** What the screen hands to the activity: things that need Android's own pickers or permissions. */
data class AppActions(
    val onRecord: (folderId: String?) -> Unit,
    val onImport: (folderId: String?) -> Unit,
    val pickStorageFolder: () -> Unit,
    val pickNotraFolder: () -> Unit,
)

/** Shown once after the Notra is picked, so the user decides what to do with recordings already on it. */
data class NotraFirstLook(val count: Int)

class AppViewModel(app: Application) : AndroidViewModel(app) {

    val core = app as VoiceNotesApp

    private val _stack = MutableStateFlow<List<Screen>>(listOf(Screen.Home))
    val stack: StateFlow<List<Screen>> = _stack.asStateFlow()

    private val _snack = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snack: SharedFlow<String> = _snack.asSharedFlow()

    /** A short message with an Undo button. */
    class UndoSnack(val text: String, val undo: () -> Unit)
    /** Null takes away the one showing. */
    private val _undoSnack = MutableSharedFlow<UndoSnack?>(extraBufferCapacity = 4)
    val undoSnack: SharedFlow<UndoSnack?> = _undoSnack.asSharedFlow()

    // ---- to-dos ----

    /** Ticks a to-do off (or back on) in its note. Ticking off offers Undo. */
    fun tickTodo(recordingId: String, key: String, done: Boolean) {
        core.store.setTick(recordingId, key, done)
        if (done) _undoSnack.tryEmit(UndoSnack("Marked done") { core.store.setTick(recordingId, key, false) })
    }

    /** Sets the day for a to-do by hand (null clears it), with Undo. */
    fun scheduleTodo(recordingId: String, key: String, epochDay: Long?, said: String) {
        val before = core.store.schedules(recordingId)[key]
        core.store.setSchedule(recordingId, key, epochDay)
        _undoSnack.tryEmit(UndoSnack(said) { core.store.setSchedule(recordingId, key, before) })
    }

    /** Goes to one of the pages on the bar. They sit on top of Today, so Back goes there. */
    fun showTab(tab: Tab) {
        _stack.value = when (tab) {
            Tab.TODAY -> listOf(Screen.Home)
            Tab.LIBRARY -> listOf(Screen.Home, Screen.Library)
            Tab.LINKS -> listOf(Screen.Home, Screen.Links)
        }
    }

    /** The link the Links page should open at (see [com.emilioeh.voicenotes.data.Connections.keyOf]), until it has. */
    val linkToShow = MutableStateFlow<String?>(null)

    /** Opens the Links page at one link. */
    fun openLink(link: com.emilioeh.voicenotes.data.Links.Link) {
        linkToShow.value = core.connections.keyOf(link)
        showTab(Tab.LINKS)
    }

    // ---- links in long pieces ----

    /** The answer to whether links and fact checks look into a long piece, from the question or its menu. */
    fun answerLinks(id: String, yes: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { core.connections.answer(id, yes) }
        message(if (yes) "It looks for insights and checks facts while your phone charges." else "Only the lines you highlight go into insights. Search still finds all of it.")
    }

    // ---- folder suggestions ----

    /** Moves an item into the folder the app suggested for it, with Undo. [key] is "rec:<id>" or "read:<id>". */
    fun acceptIdea(key: String) {
        val idea = core.folderIdeas.ideaFor(key) ?: return
        val name = core.folders.get(idea.folderId)?.name ?: return
        val id = key.substringAfter(':')
        val before = if (key.startsWith("rec:")) core.store.get(id)?.folderId else core.reads.get(id)?.folderId
        setItemFolder(key, idea.folderId)
        _undoSnack.tryEmit(UndoSnack("Moved to $name") { setItemFolder(key, before); core.folderIdeas.reshow() })
    }

    /** Moves every suggested item that has no folder into its folder at once, with Undo. */
    fun acceptAllIdeas() {
        val ideas = core.folderIdeas.ideas.value.values.toList()
        if (ideas.isEmpty()) return
        ideas.forEach { setItemFolder(it.key, it.folderId) }
        val n = ideas.size
        _undoSnack.tryEmit(UndoSnack("Moved $n item${if (n == 1) "" else "s"} into folders") {
            ideas.forEach { setItemFolder(it.key, null) }
            core.folderIdeas.reshow()
        })
    }

    /** No to the suggested folder: it isn't suggested for this item again. */
    fun declineIdea(key: String) = core.folderIdeas.decline(key)

    /** Makes the suggested new folder, named [name], and moves the ticked items ([keys]) into it, with Undo. */
    fun acceptNewFolder(idea: com.emilioeh.voicenotes.data.NewFolderIdea, name: String, keys: List<String> = idea.keys) {
        val clean = name.trim().ifBlank { return }
        if (keys.isEmpty()) return
        val folderId = createFolder(clean)
        keys.forEach { setItemFolder(it, folderId) }
        core.folderIdeas.madeNewFolder(idea.id, leftOut = idea.keys - keys.toSet())
        val n = keys.size
        _undoSnack.tryEmit(UndoSnack("Made folder $clean with $n item${if (n == 1) "" else "s"}") {
            keys.forEach { setItemFolder(it, null) }
            core.folders.delete(folderId)
            core.folderIdeas.reshow()
        })
    }

    /** No to a suggested new folder: its items aren't offered in a new folder again. */
    fun declineNewFolder(id: String) = core.folderIdeas.declineNewFolder(id)

    private fun setItemFolder(key: String, folderId: String?) {
        val id = key.substringAfter(':')
        if (key.startsWith("rec:")) core.store.setFolder(listOf(id), folderId) else core.reads.setFolder(id, folderId)
        if (folderId != null) core.folderIdeas.filed(key)
    }

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    // ---- lists: search, sort and filter, kept per list so they survive opening a recording ----

    private val _queries = MutableStateFlow<Map<String, ListQuery>>(emptyMap())
    val queries: StateFlow<Map<String, ListQuery>> = _queries.asStateFlow()

    fun setQuery(key: String, q: ListQuery) {
        _queries.value = _queries.value + (key to q)
    }

    /** Opens a fresh search, over everything or inside [folderId]. Back returns to the page it was opened from. */
    fun openSearch(folderId: String? = null) {
        val to = Screen.Search(folderId)
        if (_stack.value.last() == to) return
        setQuery(searchKey(folderId), ListQuery())
        _stack.value = _stack.value + to
    }

    fun searchKey(folderId: String?) = "search:" + (folderId ?: "")

    // ---- listening ----

    private val _fetching = MutableStateFlow(false)
    /** A shared link is being fetched and cleaned. */
    val fetching: StateFlow<Boolean> = _fetching.asStateFlow()

    /** A link or text shared from another app (for example Chrome): save it as a page to listen to. */
    fun importShared(text: String, subject: String?, folderId: String? = null) {
        viewModelScope.launch {
            _fetching.value = true
            message("Getting the page ready…")
            val r = runCatching { withContext(Dispatchers.IO) { core.reads.addFromShare(text, subject) } }
            _fetching.value = false
            r.onSuccess { read -> openNew(read.id, folderId) }
                .onFailure {
                    android.util.Log.w("VoiceNotesListen", "shared link failed", it)
                    message(it.message ?: "Couldn't open that page.")
                }
        }
    }

    /** A link pasted from the add menu. */
    fun importLink(link: String, folderId: String? = null) {
        val url = Regex("https?://\\S+").find(link)?.value ?: Regex("^[\\w-]+(\\.[\\w-]+)+(/\\S*)?$").find(link.trim())?.let { "https://" + it.value }
        if (url == null) { message("That doesn't look like a link. Try Paste text instead."); return }
        importShared(url, null, folderId)
    }

    /** Text pasted from the add menu: save it to listen to. */
    fun importText(text: String, title: String?, folderId: String? = null) {
        viewModelScope.launch {
            val r = runCatching { core.reads.addText(text, title) }
            r.onSuccess { read -> openNew(read.id, folderId) }
                .onFailure { message(it.message ?: "Couldn't save that text.") }
        }
    }

    /** Something new to listen to: file it in [folderId] (if it still exists) and open it, with back going to that folder. */
    private fun openNew(readId: String, folderId: String?) {
        val folder = core.folders.get(folderId)
        if (folder != null) core.reads.setFolder(readId, folder.id)
        val under = if (folder != null) folderStack(folder.id) else listOf(Screen.Home) + _stack.value.filter { it == Screen.Library }.take(1)
        _stack.value = under + placeFor(readId)
    }

    /** Text or player, whichever [id] was open in last; a new piece opens to its text. What's playing stays in the player. */
    private fun placeFor(id: String): Screen {
        val r = core.reads.get(id)
        val playing = core.listener.state.value.let { it.readId == id && it.playing }
        // Before the app noted how a piece was open, it was always in the player.
        val player = playing || r?.view == Read.PLAYER || r?.view == null && (r?.sentences ?: 0) > 0
        return if (player) Screen.Focus(id) else Screen.Reading(id)
    }

    /** Opens a piece the way it was left, at its place, without a sound. */
    fun openRead(id: String) { wayBack = null; navigate(placeFor(id)) }

    /** Where they were in a piece before a jump, shared by its text and its player, and forgotten when it's closed. */
    internal var wayBack by mutableStateOf<WayBack?>(null)

    /** The piece the player should start as soon as it's open. */
    private var startsPlaying: String? = null
    internal fun takeStart(id: String): Boolean = (startsPlaying == id).also { if (it) startsPlaying = null }

    /** Reads [id] aloud, from [sentence] or from its place. */
    fun listen(id: String, sentence: Int? = null) {
        if (sentence != null) placeAt(id, sentence)
        startsPlaying = id
        val stack = _stack.value
        when (val top = stack.last()) {
            // The text and the player are two sides of one page: back leaves both.
            is Screen.Reading -> _stack.value = (stack.dropLast(1).let { if (it.lastOrNull() == Screen.Focus(id)) it.dropLast(1) else it }) + Screen.Focus(id)
            else -> if (top == Screen.Focus(id)) core.listener.play().also { startsPlaying = null } else navigate(Screen.Focus(id))
        }
    }

    /** From the player to the text, at the same place. */
    fun readText(id: String) {
        val l = core.listener
        if (l.state.value.readId == id) l.pause()
        core.reads.opened(id, Read.TEXT)
        replaceTop(Screen.Reading(id))
    }

    /** The one place reading and listening share. */
    fun placeAt(id: String, sentence: Int, of: Int = core.reads.get(id)?.sentences ?: 0) {
        val l = core.listener
        if (l.state.value.let { it.readId == id && it.sentences.isNotEmpty() }) l.readTo(sentence)
        else core.reads.setPosition(id, sentence, of, heard = false)
    }

    /** The text of the piece looked at last, cut into sentences, so turning back to it is instant. */
    private var text: Triple<List<Block>, List<Chapter>?, ListenState>? = null

    /** [r]'s text with its chapters, prepared off the main thread. */
    suspend fun textOf(r: Read): ListenState {
        text?.let { (b, c, t) -> if (b === r.blocks && c === r.contents && t.readId == r.id) return t }
        return withContext(Dispatchers.Default) {
            val t0 = System.currentTimeMillis()
            val (sentences, from) = Sentences.of(r.blocks)
            ListenState.of(r, sentences.map { it.first }, from).also { android.util.Log.i("VoiceNotesE2E", "pages: sentences in ${System.currentTimeMillis() - t0} ms") }
        }.also { text = Triple(r.blocks, r.contents, it) }
    }

    /** Today, the Library, then each folder down to [folderId]. */
    private fun folderStack(folderId: String?): List<Screen> =
        listOf(Screen.Home, Screen.Library) + core.folders.path(folderId).map { Screen.FolderView(it.id) }

    /** Goes to a folder (or the Library for null), with back going up one level at a time. */
    fun openFolder(folderId: String?) {
        _stack.value = folderStack(folderId)
    }

    fun moveReadToFolder(readId: String, folderId: String?) {
        core.reads.setFolder(readId, folderId)
        if (folderId != null) core.folderIdeas.filed("read:$readId")
        val name = core.folders.get(folderId)?.name
        _snack.tryEmit(if (name != null) "Moved to $name" else "Taken out of its folder")
    }

    fun deleteRead(id: String) {
        if (core.listener.state.value.readId == id) core.listener.close()
        core.reads.delete(id)
        _stack.value = _stack.value.filterNot { (it is Screen.Reading && it.id == id) || (it is Screen.Focus && it.id == id) }
            .ifEmpty { listOf(Screen.Home) }
    }

    /** A PDF or EPUB file picked or shared: save it to listen to. */
    fun importDocument(uri: Uri, folderId: String? = null) {
        viewModelScope.launch {
            _fetching.value = true
            message("Getting the file ready…")
            val started = System.currentTimeMillis()
            val r = runCatching { core.reads.addDocument(uri) }
            _fetching.value = false
            r.onSuccess { read ->
                val old = read.createdAt < started
                openNew(read.id, folderId ?: read.folderId)
                if (old) message("You already had this book. It kept its place, and its outline is up to date.")
            }
                .onFailure {
                    android.util.Log.w("VoiceNotesListen", "file failed", it)
                    message(it.message ?: "Couldn't open that file.")
                }
        }
    }

    // ---- highlights and notes in a piece ----

    /** Tells what was done to a piece's highlights, with Undo to put them back as they were. */
    private fun changedMarks(readId: String, before: List<com.emilioeh.voicenotes.listen.Moment>, said: String) {
        _undoSnack.tryEmit(UndoSnack(said) { core.reads.setMoments(readId, before) })
    }

    init {
        // Two taps on the headphones highlighted a line: with the app on the screen, that can be undone.
        viewModelScope.launch {
            com.emilioeh.voicenotes.listen.Headphones.highlighted.collect { (id, before) -> if (core.isForeground) changedMarks(id, before, "Highlighted the line") }
        }
    }

    /** Highlights the sentence being read, or the one [at] in the piece that's open for listening. */
    fun markLine(at: Int? = null) {
        val readId = core.listener.state.value.readId ?: return
        val before = core.reads.get(readId)?.moments.orEmpty()
        val (_, new) = (if (at == null) core.listener.markLine() else core.listener.markLine(at = at)) ?: run { message("Nothing to highlight yet"); return }
        if (new) changedMarks(readId, before, "Highlighted the line") else message("This line is highlighted already")
    }

    /** Keeps the words picked in the text as a highlight. */
    internal fun highlight(readId: String, pick: Pick, sentenceOf: (Span) -> Int) {
        val before = core.reads.get(readId)?.moments ?: return
        core.reads.mark(readId, pick.span, sentenceOf(pick.span), sentenceOf = sentenceOf) ?: return
        changedMarks(readId, before, "Highlighted")
    }

    fun removeHighlight(readId: String, momentId: String) {
        val before = core.reads.get(readId)?.moments ?: return
        core.reads.deleteMoment(readId, momentId)
        changedMarks(readId, before, "Highlight removed")
    }

    /** Keeps what the person wrote about the picked words, which are highlighted with it. Nothing written takes the note away. */
    internal fun writeNote(readId: String, pick: Pick, note: String, sentenceOf: (Span) -> Int) {
        val before = core.reads.get(readId)?.moments ?: return
        val text = note.trim().ifEmpty { null }
        if (pick.markId != null) core.reads.writeNote(readId, pick.markId, text)
        else core.reads.mark(readId, pick.span, sentenceOf(pick.span), note = text, sentenceOf = sentenceOf)
        changedMarks(readId, before, if (text == null) "Note removed" else "Note saved")
    }

    /** What was said in a recording, as far as a few lines show it; null while it isn't written out yet. */
    fun saidIn(recordingId: String): String? =
        core.store.transcript(recordingId)?.joinToString(" ") { it.text.trim() }?.take(300)?.trim()?.ifEmpty { null }

    /** The highlight waiting for the voice note that's starting, and the recording that holds it. */
    private var noteFor: Pair<String, String>? = null
    private var noteRecording: String? = null

    /** Pauses listening and records a voice note about the sentence being read, which is highlighted with it. */
    fun recordNote() {
        val listener = core.listener
        val readId = listener.state.value.readId ?: return
        if (RecordingService.state.value.active) { message("A recording is already running"); return }
        val m = listener.markLine()?.first ?: run { message("Nothing to note yet"); return }
        listener.pause()
        noteFor = readId to m.id
        startRecording()
    }

    /** Records a voice note about the picked words, which are highlighted with it. [note] is what was written so far. */
    internal fun sayNote(readId: String, pick: Pick, note: String, sentenceOf: (Span) -> Int) {
        if (RecordingService.state.value.active) { message("A recording is already running"); return }
        val text = note.trim().ifEmpty { null }
        val id = pick.markId?.also { if (text != null) core.reads.writeNote(readId, it, text) }
            ?: core.reads.mark(readId, pick.span, sentenceOf(pick.span), note = text, sentenceOf = sentenceOf)?.id ?: return
        core.listener.pause()
        noteFor = readId to id
        startRecording()
    }

    /** Opens what's being listened to now (from the notification). */
    fun openListening() {
        val id = core.listener.state.value.readId ?: return
        if (_stack.value.lastOrNull() == Screen.Focus(id)) return
        _stack.value = listOf(Screen.Home, Screen.Focus(id))
    }

    fun openRecording(id: String) {
        if (core.store.get(id) == null) return
        _stack.value = listOf(Screen.Home, Screen.Detail(id))
    }

    // ---- folders ----

    fun createFolder(name: String, parentId: String? = null): String = core.folders.create(name, parentId).id

    fun renameFolder(id: String, name: String) {
        core.folders.rename(id, name)
        core.mirror.touch()
    }

    /** Deletes the folder; what's in it (recordings, things to listen to and folders) moves up a level. */
    fun deleteFolder(id: String) {
        val parent = core.folders.get(id)?.parentId
        val ids = core.store.recordings.value.filter { it.folderId == id }.map { it.id }
        core.folders.delete(id)
        core.store.setFolder(ids, parent)
        core.reads.reads.value.filter { it.folderId == id }.forEach { core.reads.setFolder(it.id, parent) }
        _stack.value = _stack.value.filterNot { (it is Screen.FolderView && it.id == id) || it == Screen.Search(id) }.ifEmpty { listOf(Screen.Home) }
    }

    fun saveTranscriptEdits(recordingId: String, segments: List<com.emilioeh.voicenotes.data.Segment>) {
        core.store.editTranscript(recordingId, segments)
        val text = segments.filter { it.text.isNotBlank() }.joinToString(" ") { it.text.trim() }
        runCatching { core.runs.recordEdit(recordingId, text) }
        message("Saved your edits")
    }

    fun restoreOriginalTranscript(recordingId: String) {
        core.store.restoreOriginalTranscript(recordingId)
        runCatching { core.runs.recordEdit(recordingId, null) }
        message("Back to the original transcript")
    }

    fun renameSpeaker(recordingId: String, speaker: Int, name: String) {
        val names = core.store.speakerNames(recordingId).toMutableMap()
        if (name.isBlank()) names.remove(speaker) else names[speaker] = name
        core.store.saveSpeakerNames(recordingId, names)
        // A name the user gave teaches the app that voice, for later recordings.
        if (name.isNotBlank()) {
            val voice = core.store.voices(recordingId)[speaker]
            if (voice != null) core.voiceprints.learn(name, voice)
            else message("Name saved. To learn $name's voice, find the speakers again on this recording.")
        }
    }

    fun moveToFolder(recordingId: String, folderId: String?) {
        core.store.setFolder(listOf(recordingId), folderId)
        if (folderId != null) core.folderIdeas.filed("rec:$recordingId")
        val name = core.folders.get(folderId)?.name
        _snack.tryEmit(if (name != null) "Moved to $name" else "Taken out of its folder")
    }

    fun deleteRecording(id: String) {
        core.jobs.cancelFor(id)
        core.store.delete(id)
    }

    // ---- where files are saved ----

    fun setStorageFolder(uri: Uri?) {
        val old = core.settings.current.storageUri
        if (old != null && old != uri?.toString()) {
            runCatching {
                getApplication<Application>().contentResolver.releasePersistableUriPermission(
                    Uri.parse(old),
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        core.settings.update { copy(storageUri = uri?.toString()) }
        core.mirror.setFolder(uri)
        if (uri != null && core.settings.current.folderAsked) _snack.tryEmit("Everything is saved there from now on")
    }

    // ---- BOYA Notra ----

    private val _notraFirstLook = MutableStateFlow<NotraFirstLook?>(null)
    val notraFirstLook: StateFlow<NotraFirstLook?> = _notraFirstLook.asStateFlow()

    private val _notraBusy = MutableStateFlow(false)
    val notraBusy: StateFlow<Boolean> = _notraBusy.asStateFlow()

    fun setNotraFolder(uri: Uri) {
        core.settings.update { copy(notraUri = uri.toString()) }
        NotraImport.forgetSeen(getApplication())
        viewModelScope.launch {
            val all = withContext(Dispatchers.IO) { NotraImport.list(getApplication(), uri) }
            when {
                all == null -> _snack.emit("Couldn't read the Notra. Make sure it's plugged in and in USB drive mode, then pick it again.")
                all.isEmpty() -> _snack.emit("Notra saved. No recordings on it yet. New ones come in when you plug it in.")
                else -> _notraFirstLook.value = NotraFirstLook(all.size)
            }
        }
    }

    /** After the first look: bring in everything already there, or only recordings made from now on. */
    fun answerNotraFirstLook(importAll: Boolean) {
        _notraFirstLook.value = null
        if (importAll) {
            importFromNotra(pluggedIn = false)
        } else {
            val uri = core.settings.current.notraUri?.let(Uri::parse) ?: return
            viewModelScope.launch {
                withContext(Dispatchers.IO) {
                    NotraImport.list(getApplication(), uri)?.let { all -> NotraImport.markSeen(getApplication(), all.map { it.key }) }
                }
                _snack.emit("Done. Only recordings you make from now on will come in.")
            }
        }
    }

    fun forgetNotra() {
        core.settings.current.notraUri?.let { old ->
            runCatching {
                getApplication<Application>().contentResolver.releasePersistableUriPermission(
                    Uri.parse(old), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        core.settings.update { copy(notraUri = null) }
        NotraImport.forgetSeen(getApplication())
    }

    fun importFromNotra(pluggedIn: Boolean) {
        Notifier.cancelNotra(getApplication())
        if (core.settings.current.notraUri == null) {
            if (pluggedIn) {
                _snack.tryEmit("A USB drive was plugged in. To bring in BOYA Notra recordings, set it up under Recording, in Settings.")
                navigate(Screen.SettingsPage(SettingsPart.NOTRA))
            }
            return
        }
        if (_notraBusy.value) return
        viewModelScope.launch {
            _notraBusy.value = true
            if (pluggedIn) _snack.emit("Looking for new recordings on the Notra…")
            val result = withContext(Dispatchers.IO) {
                NotraImport.importNew(getApplication(), timeoutMs = if (pluggedIn) 20_000 else 3_000)
            }
            _notraBusy.value = false
            val auto = core.settings.current.notraAutoTranscribe
            if (auto) result.imported.sortedBy { it.createdAt }.forEach { core.jobs.makeNotes(it.id) }
            val n = result.imported.size
            _snack.emit(
                when {
                    !result.reachable -> "Can't reach the Notra. Check it's plugged in and in USB drive mode."
                    n == 0 && result.failed == 0 -> "No new recordings on the Notra"
                    n == 0 -> "Couldn't bring in ${result.failed} recording${if (result.failed == 1) "" else "s"} from the Notra"
                    else -> "Brought in $n recording${if (n == 1) "" else "s"} from the Notra" +
                        (if (auto) " and started transcribing" else "") +
                        (if (result.failed > 0) ". ${result.failed} failed." else "")
                }
            )
            if (n > 0) {
                val folder = core.folders.findOrCreate(NotraImport.FOLDER_NAME)
                if (n == 1) openRecording(result.imported.first().id)
                else openFolder(folder.id)
            }
        }
    }

    init {
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(_importing, _fetching, _notraBusy) { a, b, c -> a || b || c }
                .collect { com.emilioeh.voicenotes.diag.CrashReporter.working("bringing something in", it) }
        }
        viewModelScope.launch { core.jobs.messages.collect { _snack.emit(it) } }
        viewModelScope.launch { core.notraConnected.collect { importFromNotra(pluggedIn = true) } }
        viewModelScope.launch {
            RecordingService.state.collect { s ->
                val finished = s.lastFinishedId
                val pending = noteFor
                if (pending != null && s.recordingId != null) {
                    // The voice note about a line has started: link it to its highlight.
                    core.reads.setMomentNote(pending.first, pending.second, s.recordingId)
                    noteFor = null
                    noteRecording = s.recordingId
                }
                if (finished != null) {
                    RecordingService.consumeFinished()
                    if (s.error != null) _snack.emit("Recording problem: ${s.error}")
                    if (finished == noteRecording) {
                        // A note about a line: go back to it.
                        noteRecording = null
                        _stack.value = _stack.value.filterNot { it is Screen.Recorder }.ifEmpty { listOf(Screen.Home) }
                        _snack.emit("Your note is saved with the line")
                    } else {
                        // Replace the recorder screen with the new recording.
                        justStopped = finished
                        _stack.value = _stack.value.filterNot { it is Screen.Recorder } + Screen.Detail(finished)
                    }
                } else if (s.error != null && !s.active) {
                    RecordingService.consumeFinished()
                    noteFor = null
                    _snack.emit(s.error)
                    _stack.value = _stack.value.filterNot { it is Screen.Recorder }
                }
            }
        }
    }

    /** Report about the last unexpected close, shown once on start. */
    val crashReport = MutableStateFlow(
        runCatching { com.emilioeh.voicenotes.diag.CrashReporter.pendingReport(app) }.getOrNull()
    )

    fun dismissCrashReport() {
        crashReport.value = null
    }

    /** The test search screen's last search (see [SearchMemory]). */
    var searchMemory = SearchMemory()

    override fun onCleared() {
        com.emilioeh.voicenotes.diag.CrashReporter.working("bringing something in", false)
        super.onCleared()
    }

    fun navigate(s: Screen) {
        com.emilioeh.voicenotes.diag.CrashReporter.crumb("opened $s")
        _stack.value = _stack.value + s
    }

    /** What each page showed last (see [produceKept]). */
    internal val kept = HashMap<String, Any?>()

    /** The recording that was just stopped: its shape is where the Record button's circle flies to. */
    internal var justStopped: String? = null

    /** Goes back, but only from the page [here] says; one that's already closing leaves the next alone. */
    fun leave(here: (Screen) -> Boolean) {
        if (here(_stack.value.last())) back()
    }

    fun back(): Boolean {
        if (_stack.value.size <= 1) return false
        if (_stack.value.last().let { it is Screen.Reading || it is Screen.Focus }) wayBack = null
        _stack.value = _stack.value.dropLast(1)
        return true
    }

    fun replaceTop(s: Screen) {
        _stack.value = _stack.value.dropLast(1) + s
    }

    fun message(text: String) {
        _snack.tryEmit(text)
    }

    fun startRecording(folderId: String? = null) {
        // It has nothing to do with the recording, and would sit on its buttons.
        _undoSnack.tryEmit(null)
        RecordingService.send(getApplication(), RecordingService.ACTION_START, folderId)
        navigate(Screen.Recorder)
    }

    fun importUris(uris: List<Uri>, folderId: String? = null) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _importing.value = true
            val results = withContext(Dispatchers.IO) {
                uris.map { uri -> runCatching { Importer.import(getApplication(), core.store, uri, folderId = folderId) } }
            }
            _importing.value = false
            val ok = results.mapNotNull { it.getOrNull() }
            val failed = results.count { it.isFailure }
            when {
                ok.size == 1 && failed == 0 -> navigate(Screen.Detail(ok.first().id))
                ok.isNotEmpty() -> _snack.emit("Imported ${ok.size} recording${if (ok.size > 1) "s" else ""}" +
                    if (failed > 0) ", $failed failed" else "")
                else -> _snack.emit("Couldn't import: ${results.firstOrNull()?.exceptionOrNull()?.message ?: "unknown error"}")
            }
        }
    }
}
