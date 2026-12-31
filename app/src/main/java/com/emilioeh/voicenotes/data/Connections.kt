package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.ai.GemmaEmbedder
import com.emilioeh.voicenotes.diag.CrashReporter
import com.emilioeh.voicenotes.listen.Marks
import com.emilioeh.voicenotes.models.ModelCatalog
import com.emilioeh.voicenotes.models.ModelInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Connections on the phone (see [Links] for how they're found). Kept in filesDir/connections:
 * each item's key points and tags, the meaning vector of every tag, and the links last found.
 *
 * The work runs as a job ([com.emilioeh.voicenotes.work.JobManager]): when asked on the
 * Connections page, or while the phone charges. Only one big model is in memory at a time: the
 * language model for key points and tags, then the meaning model for matching, then the checker.
 */
class Connections(private val app: VoiceNotesApp) {

    /** Asks the language model; null when stopped. */
    fun interface Ask {
        fun ask(system: String, user: String, maxTokens: Int, temperature: Float): String?
    }

    class Stopped : Exception()

    data class Status(
        val running: Boolean = false,
        val phase: String? = null,
        val fraction: Float? = null,
        /** Recordings and readings whose key points are ready. */
        val items: Int = 0,
        val points: Int = 0,
        /** How many of [points] are lines the person highlighted. */
        val mine: Int = 0,
        /** Recordings and readings not looked at yet, or changed since. */
        val waiting: Int = 0,
        val madeAt: Long = 0,
        val error: String? = null,
    )

    /**
     * How far the last look got: ideas compared, possible links matching found, how many the checker
     * read, how many it passed, and close calls (scored 3 of 5). [unread] counts answers the checker
     * gave that couldn't be read; those pairs are asked again next time.
     */
    data class Funnel(val ideas: Int, val pairs: Int, val checked: Int, val passed: Int, val maybe: Int, val unread: Int = 0)

    /** A link ready to show, with each side's title and folder, and whether the person kept it. */
    data class Shown(val link: Links.Link, val titleA: String, val folderA: String?, val titleB: String, val folderB: String?, val kept: Boolean = false,
        /** The side is in words the person highlighted, as they are now. */
        val markedA: Boolean = false, val markedB: Boolean = false)

    private val dir = File(app.filesDir, "connections").apply { mkdirs() }
    private val itemsDir = File(dir, "items").apply { mkdirs() }
    private val linksFile = File(dir, "links.json")
    private val vectorsFile = File(dir, "tags.vec")
    private val judgedFile = File(dir, "judged.json")
    private val writtenFile = File(dir, "written.json")
    /** The person's keep and dismiss choices, with the link each was about. */
    private val choicesFile = File(dir, "choices.json")

    /** The fact checker's claims, flags and clashes, worked out in the same run (part 3). */
    val facts = Facts(app, dir)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _links = MutableStateFlow<List<Links.Link>>(emptyList())
    val links: StateFlow<List<Links.Link>> = _links.asStateFlow()

    /** Close calls from the last look: pairs the checker scored 3 of 5, shown apart as "Maybe". */
    private val _maybe = MutableStateFlow<List<Links.Link>>(emptyList())
    val maybe: StateFlow<List<Links.Link>> = _maybe.asStateFlow()

    private val _funnel = MutableStateFlow<Funnel?>(null)
    val funnel: StateFlow<Funnel?> = _funnel.asStateFlow()

    @Volatile private var loaded = false

    /** The four models connections need. */
    val models: List<ModelInfo> get() = listOfNotNull(
        app.models.byId(ModelCatalog.LINKS_LLM_ID),
        app.models.byId(ModelCatalog.LINKS_EMBED_ID),
        app.models.byId(ModelCatalog.LINKS_JUDGE_ID),
        app.models.byId(ModelCatalog.LINKS_WRITER_ID),
    )

    val modelsReady: Boolean get() = models.size == MODEL_COUNT && models.all { it.id in app.models.installed.value }

    // ------------------------------------------------------------------ keep and dismiss

    private class Choice(val keep: Boolean, val link: Links.Link, val at: Long)

    @Volatile private var choices: Map<String, Choice>? = null

    private fun choices(): Map<String, Choice> = choices ?: readChoices().also { choices = it }

    /** Keeps a link: it stays on the tab, and the checker learns this kind is worth the person's time. */
    fun keep(link: Links.Link) = choose(link, keep = true)

    /** Dismisses a link: it leaves the tab for good, and the checker learns this kind isn't worth it. */
    fun dismiss(link: Links.Link) = choose(link, keep = false)

    /** Takes back a keep or a dismiss. */
    fun undo(link: Links.Link) {
        synchronized(this) {
            val next = choices().toMutableMap().apply { remove(pairKey(link)) }
            writeChoices(next)
            choices = next
        }
        refreshShown()
    }

    private fun choose(link: Links.Link, keep: Boolean) {
        synchronized(this) {
            val next = choices().toMutableMap().apply { put(pairKey(link), Choice(keep, link, System.currentTimeMillis())) }
            writeChoices(next)
            choices = next
        }
        refreshShown()
    }

    /** Bumped so the tab redraws after a keep or dismiss. */
    private val _choiceCount = MutableStateFlow(0)
    val choiceCount: StateFlow<Int> = _choiceCount.asStateFlow()

    private fun refreshShown() { _choiceCount.value = _choiceCount.value + 1 }

    fun isKept(link: Links.Link) = choices()[pairKey(link)]?.keep == true

    /** The person's latest keeps and dismissals, as examples for the checker. */
    private fun examples(): List<Links.Example> = choices().values.sortedByDescending { it.at }.let { all ->
        (all.filter { it.keep }.take(EXAMPLES_EACH) + all.filter { !it.keep }.take(EXAMPLES_EACH))
            .map { Links.Example(it.link.shared, it.link.a.text, it.link.b.text, it.keep) }
    }

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val saved = readLinks()
            _links.value = saved.links
            _maybe.value = saved.maybe
            _funnel.value = saved.funnel
            _status.value = _status.value.copy(madeAt = saved.madeAt)
            facts.load(::lookedInto)
            loaded = true
        }
        refreshStatus()
    }

    /** Reads the saved links again (after they were written from outside, as in tests). */
    fun reload() {
        synchronized(this) { loaded = false }
        ensureLoaded()
    }

    /** Reads everything again after it was brought back from a saved copy, keeps and dismissals too. */
    fun reloadAll() {
        choices = null
        reload()
        refreshShown()
    }

    /** Counts what's ready and what's waiting, without any model. */
    fun refreshStatus() {
        val sources = sources()
        val marked = marked()
        val waiting = HashSet<String>()
        var points = 0
        var mine = 0
        for (m in marked) {
            val saved = readMarks(m.key)
            if (m.lines.all { l -> saved[l.id]?.tagged == true }) mine += m.lines.size
            else waiting += m.key
        }
        for (s in sources) {
            val saved = readItem(s.key)
            if (saved != null && saved.stamp == s.stamp && saved.whole && saved.points.all { it.tagged } && !facts.needsClaims(s.key, s.stamp)) {
                points += unmarked(s.key, marked).size
            } else waiting += s.key
        }
        val all = (sources.map { it.key } + marked.map { it.key }).toSet()
        _status.value = _status.value.copy(items = all.size - waiting.size, points = points + mine, mine = mine, waiting = waiting.size)
    }

    // ------------------------------------------------------------------ long pieces ask first

    /**
     * Whether to ask about [r]: it's long, there's no answer yet, and it wasn't looked into before there was
     * a question. Search covers it either way.
     */
    fun asksAbout(r: com.emilioeh.voicenotes.listen.Read): Boolean =
        r.links == null && isLong(r) && r.blocks.isNotEmpty() && !lookedInBefore("read:${r.id}", stampOf(r))

    /** Long enough that links and fact checks are the person's choice. */
    fun isLong(r: com.emilioeh.voicenotes.listen.Read): Boolean = app.reads.words(r) > ASK_WORDS

    /**
     * The person's answer for a long piece, which they can change later: whether to look through it. The lines they
     * highlight in it go in either way. What was already found stays saved.
     */
    fun answer(id: String, yes: Boolean) {
        app.reads.setLinks(id, yes)
        facts.load(::lookedInto)
        refreshStatus()
        refreshShown()
    }

    /** False for a piece the person wants left alone, or a long one still waiting for the answer. */
    private fun lookedInto(key: String): Boolean {
        if (!key.startsWith("read:")) return true
        val r = app.reads.get(key.substringAfter(':')) ?: return true
        return r.links ?: (!isLong(r) || readItem(key)?.whole == true && !facts.unfinished(key))
    }

    private fun lookedInBefore(key: String, stamp: Long): Boolean =
        readItem(key)?.let { it.stamp == stamp && it.whole } == true && !facts.needsClaims(key, stamp)

    private fun stampOf(rd: com.emilioeh.voicenotes.listen.Read): Long {
        var h = rd.title.hashCode().toLong()
        for (b in rd.blocks) h = h * 31 + b.text.hashCode() + (if (b.heading) 1 else 0)
        return h * 31 + VERSION
    }

    /** True when something is new or changed since the links were last found. */
    val hasWork: Boolean get() = _status.value.waiting > 0 || facts.counts.value.pending > 0

    /** The links to show: kept ones first, then the rest, without any the person dismissed. */
    fun shown(): List<Shown> {
        ensureLoaded()
        val c = choices()
        val kept = c.values.filter { it.keep }.sortedByDescending { it.at }.map { it.link }
        val keptKeys = kept.map { pairKey(it) }.toSet()
        val rest = _links.value.filter { c[pairKey(it)] == null && pairKey(it) !in keptKeys && wanted(it) }
        return toShown(kept, kept = true) + toShown(rest)
    }

    /** The close calls, ready to show, without any the person kept or dismissed. */
    fun shownMaybe(): List<Shown> {
        ensureLoaded()
        val c = choices()
        return toShown(_maybe.value.filter { c[pairKey(it)] == null && wanted(it) })
    }

    /** Not from a piece left alone for now, and not from a highlight that's gone since. */
    private fun wanted(l: Links.Link) = listOf(l.a, l.b).all { if (it.mine) isMarked(it) else lookedInto(it.source) }

    /** Whether [p] is in words the person has highlighted now. */
    private fun isMarked(p: Links.Point): Boolean {
        if (!p.source.startsWith("read:")) return false
        val r = app.reads.get(p.source.substringAfter(':')) ?: return false
        return r.moments.isNotEmpty() && Highlighted.holds(Marks.of(r.moments, r.blocks).map { Marks.text(r.blocks, it.span) }, p)
    }

    // ---- what's new since the person last looked at the Links page, for the big tile on Today ----

    private val seenPrefs = app.getSharedPreferences("links_seen", android.content.Context.MODE_PRIVATE)

    /** The Links page was looked at: these links aren't news any more. */
    fun markSeen(links: List<Links.Link>) {
        if (links.isEmpty()) return
        val keys = links.map { keyOf(it) }.toSet()
        val now = seenPrefs.getStringSet("keys", emptySet()).orEmpty()
        // Only the links there are now matter, so the list never grows past them.
        if (keys != now) seenPrefs.edit().putStringSet("keys", keys).apply()
    }

    /**
     * The link to show on Today: the best strong one not looked at, kept or dismissed yet, otherwise the
     * best close call. The second value is true for a close call. Null when there's nothing new.
     */
    fun news(): Pair<Shown, Boolean>? {
        val seen = seenPrefs.getStringSet("keys", emptySet()).orEmpty()
        shown().firstOrNull { !it.kept && keyOf(it.link) !in seen }?.let { return it to false }
        return shownMaybe().firstOrNull { keyOf(it.link) !in seen }?.let { it to true }
    }

    /** One link's key on this phone, the same whichever side comes first. */
    fun keyOf(l: Links.Link): String = java.util.UUID.nameUUIDFromBytes(pairKey(l).toByteArray()).toString()

    private fun toShown(list: List<Links.Link>, kept: Boolean = false): List<Shown> =
        list.mapNotNull { l ->
            val ta = titleOf(l.a.source) ?: return@mapNotNull null
            val tb = titleOf(l.b.source) ?: return@mapNotNull null
            Shown(l, ta, folderNameOf(l.a.source), tb, folderNameOf(l.b.source), kept, isMarked(l.a), isMarked(l.b))
        }

    /** The title of a recording or reading, by its key, or null if it's gone. */
    fun titleFor(key: String): String? = titleOf(key)

    private fun titleOf(key: String): String? {
        val id = key.substringAfter(':')
        return if (key.startsWith("rec:")) app.store.get(id)?.title else app.reads.get(id)?.title
    }

    private fun folderIdOf(key: String): String? {
        val id = key.substringAfter(':')
        return if (key.startsWith("rec:")) app.store.get(id)?.folderId else app.reads.get(id)?.folderId
    }

    private fun folderNameOf(key: String): String? = app.folders.get(folderIdOf(key))?.name

    /** The top folder an item is filed under, so a subfolder counts as the same subject. */
    private fun subjectOf(key: String): String? = folderIdOf(key)?.let { app.folders.path(it).firstOrNull()?.id ?: it }

    // ------------------------------------------------------------------ what can be linked

    private data class Source(
        val key: String,
        val stamp: Long,
        /** A recording's points from its notes, before the check, or null for a reading (the model finds them). */
        val notePoints: List<Links.Point>?,
        val blocks: List<com.emilioeh.voicenotes.listen.Block> = emptyList(),
    )

    /** The lines the person highlighted in one piece. Every piece counts, long or not: they chose these themselves. */
    private class MarkedRead(val key: String, val lines: List<Highlighted.Line>, val recordings: List<String>)

    private fun marked(): List<MarkedRead> = app.reads.reads.value.filter { it.moments.isNotEmpty() && it.blocks.isNotEmpty() }.mapNotNull { r ->
        val lines = Highlighted.of(r) { id -> app.store.transcript(id)?.joinToString(" ") { it.text.trim() } }
        if (lines.isEmpty()) null else MarkedRead("read:${r.id}", lines, r.moments.flatMap { it.recordings }.map { "rec:$it" })
    }

    /** What's saved for the highlights there are now, in their order. */
    private fun marks(m: MarkedRead): List<Saved> = readMarks(m.key).let { saved -> m.lines.mapNotNull { saved[it.id] } }

    /** What the model found by itself in [key], without what a highlight in [marked] says already. */
    private fun unmarked(key: String, marked: List<MarkedRead>): List<Saved> {
        val points = readItem(key)?.points.orEmpty()
        val mine = marked.firstOrNull { it.key == key }?.let { marks(it) }.orEmpty().map { it.point.quote }
        return if (mine.isEmpty()) points else points.filterNot { Highlighted.holds(mine, it.point) }
    }

    private fun sources(): List<Source> {
        val out = ArrayList<Source>()
        val store = app.store
        for (r in store.recordings.value) {
            val summary = store.output(r.id, OutputType.SUMMARY) ?: continue
            val split = NotesFormat.splitSummary(summary) ?: continue
            val key = "rec:${r.id}"
            // Casual recordings (play, chats at home) give no ideas worth linking.
            val casual = NotesFormat.kind(summary) == NotesFormat.CASUAL
            val points = if (casual) emptyList() else NotesFormat.keyPoints(split.second)
                .filterNot { it.text.startsWith("Nothing stood out") || it.text.length < 12 }
                .mapNotNull { kp ->
                    // A point needs words that back it; the check below looks at whether they do.
                    val m = kp.moments.firstOrNull { it.second.isNotBlank() } ?: return@mapNotNull null
                    Links.Point(key, kp.text, m.second, m.first)
                }
                .take(PER_RECORDING)
            out += Source(key, summary.hashCode().toLong() * 31 + VERSION, points)
        }
        for (rd in app.reads.reads.value) {
            if (rd.blocks.isEmpty()) continue
            val key = "read:${rd.id}"
            val stamp = stampOf(rd)
            // A long piece waits for a yes, unless it was looked into before there was a question.
            if (rd.links == false || rd.links == null && isLong(rd) && !lookedInBefore(key, stamp)) continue
            out += Source(key, stamp, null, rd.blocks)
        }
        return out
    }

    /**
     * What the fact checker reads in one item: for a reading, its parts, each checked against itself; for a
     * recording, its notes, checked against what was said. Also the names that must never go online.
     */
    private fun claimParts(s: Source): Pair<List<Facts.Passage>, List<String>> {
        val id = s.key.substringAfter(':')
        if (s.key.startsWith("read:")) {
            val all = Links.sections(s.blocks.map { it.text to it.heading })
            // A long reading gives a few parts spread through it, not all of them.
            val parts = if (all.size <= Facts.READING_PARTS) all else (0 until Facts.READING_PARTS).map { k -> all[(k * all.size) / Facts.READING_PARTS] }
            return parts.map { it.text.take(FactCheck.PASSAGE_CHARS).let { t -> Facts.Passage(t, t, it.firstBlock) } } to emptyList()
        }
        val summary = app.store.output(id, OutputType.SUMMARY) ?: return emptyList<Facts.Passage>() to emptyList()
        if (NotesFormat.kind(summary) == NotesFormat.CASUAL) return emptyList<Facts.Passage>() to emptyList()
        val split = NotesFormat.splitSummary(summary) ?: return emptyList<Facts.Passage>() to emptyList()
        val kps = NotesFormat.keyPoints(split.second).filterNot { it.text.startsWith("Nothing stood out") }
        if (kps.isEmpty()) return emptyList<Facts.Passage>() to emptyList()
        val names = app.store.speakerNames(id).values.filter { it.isNotBlank() } + listOf("Me")
        val transcript = app.store.transcript(id).orEmpty().joinToString(" ") { it.text.trim() }
        // What was said: the whole transcript when it fits, otherwise the words each key point rests on.
        val said = if (transcript.length <= 4000) transcript else kps.flatMap { k -> k.moments.map { it.second } }.joinToString("\n")
        val notes = kps.joinToString("\n") { it.text }
        val at = kps.firstNotNullOfOrNull { k -> k.moments.firstOrNull()?.first } ?: -1L
        return listOf(Facts.Passage(notes, said, atMs = at)) to names
    }

    // ------------------------------------------------------------------ the work

    /**
     * Brings key points and tags up to date, then matches. [ask] runs the language model, which the
     * caller loads on the first question; [releaseLanguageModel] frees it before the meaning model loads.
     */
    fun run(
        ask: Ask,
        releaseLanguageModel: () -> Unit,
        judge: Ask,
        releaseJudge: () -> Unit,
        writer: Ask,
        releaseWriter: () -> Unit,
        shouldStop: () -> Boolean,
        progress: (String, Float?) -> Unit,
    ) {
        ensureLoaded()
        check(modelsReady) { "Connections need their models downloaded first." }
        _status.value = _status.value.copy(running = true, error = null)
        var lastStep = ""
        fun phase(p: String, f: Float?) {
            _status.value = _status.value.copy(phase = p, fraction = f)
            progress(p, f)
            // Each step goes in the troubleshooting log, so a run that stops shows where.
            if (p != lastStep) { lastStep = p; CrashReporter.crumb("connections: $p") }
        }
        /** A step over [n] things, at thing [i] (from 0), [within] of the way through it. */
        fun step(name: String, i: Int, n: Int, within: Float = 0f) = phase("$name, ${i + 1} of $n", (i + within.coerceIn(0f, 1f)) / n)
        try {
            val sources = sources()
            val keys = sources.map { it.key }.toSet()
            // What was found in a piece goes when the piece does, not when it's left alone for now.
            val there = keys + app.reads.reads.value.map { "read:${it.id}" }
            val marked = marked()
            val marksThere = marked.map { marksKey(it.key) }.toSet()
            itemsDir.listFiles().orEmpty().forEach { f -> keyOfFile(f).let { if (it !in there && it !in marksThere) f.delete() } }

            // 0. The lines the person highlighted, first: a charge that's cut short still gets to them.
            val toSay = marked.flatMap { m -> val saved = readMarks(m.key); m.lines.filter { it.id !in saved }.chunked(Highlighted.BATCH).map { m to it } }
            toSay.forEachIndexed { i, (m, lines) ->
                if (shouldStop()) throw Stopped()
                step("Reading your highlights", i, toSay.size)
                val reply = ask.ask(Highlighted.SYSTEM, Highlighted.prompt(lines), 60 * lines.size + 8, 0.2f) ?: throw Stopped()
                val said = lines.zip(Highlighted.parse(reply, lines)).associate { (l, idea) -> l.id to Saved(Highlighted.point(m.key, l, idea), null) }
                val now = m.lines.map { it.id }.toSet()
                writeMarks(m.key, readMarks(m.key).filterKeys { it in now } + said)
            }

            // 1. Key points: recordings from their notes, keeping only real ideas that what was said backs up;
            //    readings from the language model.
            val readings = ArrayList<Source>()
            val recordings = ArrayList<Source>()
            for (s in sources) {
                val saved = readItem(s.key)
                if (saved != null && saved.stamp == s.stamp && saved.whole) continue
                if (s.notePoints != null) recordings += s else readings += s
            }
            recordings.forEachIndexed { i, s ->
                if (shouldStop()) throw Stopped()
                step("Checking key points", i, recordings.size)
                val all = s.notePoints.orEmpty()
                val keep = HashSet<Int>()
                all.chunked(CHECK_BATCH).forEachIndexed { b, chunk ->
                    if (shouldStop()) throw Stopped()
                    val reply = ask.ask(Links.CHECK_SYSTEM, Links.checkPrompt(chunk.map { it.text to it.quote }), 12 * chunk.size + 8, 0.1f)
                        ?: throw Stopped()
                    Links.parseKeep(reply, chunk.size).forEach { keep += b * CHECK_BATCH + it }
                }
                val kept = readItem(s.key)?.points.orEmpty().associateBy { it.point.text }
                val points = all.filterIndexed { n, _ -> n in keep }
                writeItem(s.key, Item(s.stamp, points.map { p -> kept[p.text]?.copy(point = p) ?: Saved(p, null) }))
            }
            readings.forEachIndexed { i, s ->
                if (shouldStop()) throw Stopped()
                step("Reading for key points", i, readings.size)
                val texts = s.blocks.map { it.text }
                val parts = Links.sections(s.blocks.map { it.text to it.heading })
                val most = if (parts.size > 4) 2 else 3
                // Each part is saved once it's read: Android may close the app any time, and a part can take minutes.
                val before = readItem(s.key)?.takeIf { it.stamp == s.stamp }
                val points = ArrayList(before?.points.orEmpty())
                val first = before?.next ?: 0
                if (first > 0) CrashReporter.crumb("connections: going on from part ${first + 1} of ${parts.size}")
                if (first >= parts.size) writeItem(s.key, Item(s.stamp, points))
                for (n in first until parts.size) {
                    val part = parts[n]
                    if (shouldStop()) throw Stopped()
                    step("Reading for key points", i, readings.size, n.toFloat() / parts.size)
                    val reply = ask.ask(Links.POINTS_SYSTEM, Links.pointsPrompt(part.text, most), 320, 0.2f) ?: throw Stopped()
                    for ((idea, quote) in Links.parsePoints(reply, part.text, most)) {
                        points += Saved(Links.Point(s.key, idea, quote, block = Links.blockOf(quote, texts, part.firstBlock)), null)
                    }
                    writeItem(s.key, Item(s.stamp, points, next = if (n == parts.lastIndex) Item.WHOLE else n + 1))
                }
            }

            // 1b. The fact checker: claims from each new or changed item, each checked against what it came from.
            val claimItems = sources.filter { facts.needsClaims(it.key, it.stamp) }
            claimItems.forEachIndexed { i, s ->
                if (shouldStop()) throw Stopped()
                step("Finding claims to check", i, claimItems.size)
                val (parts, names) = claimParts(s)
                facts.findClaims(s.key, s.stamp, parts, names, ask, shouldStop) { done, total ->
                    step("Finding claims to check", i, claimItems.size, done.toFloat() / total)
                }
            }

            // 2. Tags for every point that has none yet.
            val untagged = marked.flatMap { m -> marks(m).filter { !it.tagged }.map { marksKey(m.key) to it.point } } +
                sources.flatMap { s -> readItem(s.key)?.points.orEmpty().filter { !it.tagged }.map { s.key to it.point } }
            val batches = untagged.chunked(Links.TAG_BATCH)
            batches.forEachIndexed { i, batch ->
                if (shouldStop()) throw Stopped()
                step("Labelling ideas", i, batches.size)
                val reply = ask.ask(Links.TAGS_SYSTEM, Links.tagsPrompt(batch.map { it.second.text }), 90 * batch.size, 0.3f)
                    ?: throw Stopped()
                val tags = Links.parseTags(reply, batch.size)
                batch.zip(tags).groupBy({ it.first.first }, { it.first.second to it.second }).forEach { (key, got) ->
                    val byText = got.associate { it.first.text to it.second }
                    if (key.startsWith(MARKS)) {
                        val read = "read:" + key.removePrefix(MARKS)
                        writeMarks(read, readMarks(read).mapValues { (_, sp) -> byText[sp.point.text]?.let { sp.copy(tags = it) } ?: sp })
                        return@forEach
                    }
                    val item = readItem(key) ?: return@forEach
                    writeItem(key, item.copy(points = item.points.map { sp -> byText[sp.point.text]?.let { sp.copy(tags = it) } ?: sp }))
                }
            }
            releaseLanguageModel()

            // 3. A meaning vector for every tag, then matching.
            val tagged = (marked.flatMap { marks(it) } + sources.flatMap { s -> unmarked(s.key, marked) })
                .mapNotNull { sp -> sp.tags?.let { Links.Tagged(sp.point, it) } }
            val vectors = readVectors()
            val missing = tagged.flatMap { it.tags.all }.distinct().filter { it !in vectors }
            val claimTexts = facts.claimsNeedingVectors(keys)
            if (missing.isNotEmpty() || claimTexts.isNotEmpty()) {
                if (shouldStop()) throw Stopped()
                phase("Comparing ideas", 0f)
                val model = app.models.byId(ModelCatalog.LINKS_EMBED_ID)!!
                val claimVectors = HashMap<String, FloatArray>()
                GemmaEmbedder(app.models.file(model).absolutePath, THREADS).use { e ->
                    missing.chunked(64).forEachIndexed { i, chunk ->
                        if (shouldStop()) throw Stopped()
                        phase("Comparing ideas", i * 64f / missing.size)
                        chunk.zip(e.similarity(chunk)).forEach { (t, v) -> vectors[t] = v }
                    }
                    claimTexts.chunked(64).forEach { chunk ->
                        if (shouldStop()) throw Stopped()
                        chunk.zip(e.similarity(chunk)).forEach { (t, v) -> claimVectors[t] = v }
                    }
                }
                if (missing.isNotEmpty()) {
                    val used = tagged.flatMap { it.tags.all }.toSet()
                    writeVectors(vectors.filterKeys { it in used })
                }
                if (claimVectors.isNotEmpty()) facts.saveVectors(keys, claimVectors)
            }

            // 3b. The fact checker's online look-up: only each claim's own words go out, and nothing is loaded meanwhile.
            val toLookUp = facts.toLookUp(keys)
            val lookedUp = if (toLookUp.isEmpty()) emptyMap() else {
                phase("Looking claims up online", 0f)
                facts.lookUp(toLookUp, shouldStop) { k, n -> step("Looking claims up online", k, n) }
            }
            phase("Finding insights", null)
            val centred = Links.centred(tagged.flatMap { it.tags.all }.distinct().mapNotNull { t -> vectors[t]?.let { t to it } }.toMap())
            // A recording about a highlight says the same thing by nature, so the two don't make an insight.
            val own = marked.associate { it.key to it.recordings.toSet() }
            val matched = Links.match(tagged, { centred[it] }, { subjectOf(it) }, { a, b -> a in own[b].orEmpty() || b in own[a].orEmpty() })
            // Pairs the person kept or dismissed aren't read again.
            val chosen = choices()
            val candidates = Links.toJudge(matched.filter { chosen[pairKey(it)] == null })
            val examples = examples()

            // 4. The checker reads each possible link; only the ones it passes are shown. Its answers are kept,
            //    so a pair is only read once.
            val judged = readJudged()
            val fresh = HashMap<String, Pair<Int, String>>()
            var unread = 0
            candidates.forEachIndexed { i, l ->
                val k = pairKey(l)
                judged[k]?.let { fresh[k] = it; return@forEachIndexed }
                if (shouldStop()) throw Stopped()
                step("Checking insights", i, candidates.size)
                val reply = judge.ask(Links.JUDGE_SYSTEM, Links.judgePrompt(l.a, l.b, examples), 40, 0.2f) ?: throw Stopped()
                // An answer that can't be read isn't kept, so the pair is asked again next time.
                val verdict = Links.parseJudge(reply)
                if (verdict == null) unread++ else { fresh[k] = verdict; writeJudged(judged + fresh) }
            }
            // 4b. While the checker model is loaded: what the sources say about each claim, and claims that clash.
            if (lookedUp.isNotEmpty()) facts.verify(lookedUp, judge, shouldStop) { k, n -> step("Reading what the sources say", k, n) }
            val clashPairs = facts.clashCandidates(keys)
            if (clashPairs.isNotEmpty()) {
                phase("Looking for claims that disagree", 0f)
                facts.findClashes(clashPairs, judge, shouldStop) { k, n -> step("Looking for claims that disagree", k, n) }
            }
            facts.load({ it in keys }, there)
            releaseJudge()
            writeJudged(fresh)
            val passed = candidates.mapNotNull { l ->
                val (score, idea) = fresh[pairKey(l)] ?: return@mapNotNull null
                if (score < Links.JUDGE_PASS) null
                else l.copy(shared = idea.ifBlank { l.shared }, sharedB = "", score = score + l.score)
            }
            val found = Links.pick(passed)
            // Two items that made an insight don't also show as a close call.
            val done = found.map { setOf(it.a.source, it.b.source) }.toSet()
            val close = Links.pick(candidates.filter { setOf(it.a.source, it.b.source) !in done }.mapNotNull { l ->
                val (score, idea) = fresh[pairKey(l)] ?: return@mapNotNull null
                if (score != Links.JUDGE_PASS - 1) null
                else l.copy(shared = idea.ifBlank { l.shared }, sharedB = "", score = score + l.score)
            }).take(MAX_MAYBE)
            val funnel = Funnel(tagged.size, matched.size, candidates.size, passed.size,
                candidates.count { fresh[pairKey(it)]?.first == Links.JUDGE_PASS - 1 }, unread)

            // 5. The writer explains each link shown and each close call: what they share and how each side
            //    shows it. It only explains; the checker already decided. Its writing is kept too.
            val written = readWritten()
            val writtenNow = HashMap<String, Pair<String, String>>()
            val toWrite = found + close
            toWrite.forEachIndexed { i, l ->
                val k = pairKey(l)
                written[k]?.let { writtenNow[k] = it; return@forEachIndexed }
                if (shouldStop()) throw Stopped()
                step("Writing how they connect", i, toWrite.size)
                val reply = writer.ask(Links.WRITER_SYSTEM, Links.writerPrompt(l.a, l.b), 160, 0.7f) ?: throw Stopped()
                when (val w = Links.parseWriter(reply)) {
                    is Links.Written.Link -> writtenNow[k] = w.shared to w.why
                    Links.Written.None -> writtenNow[k] = "" to ""
                    null -> Unit
                }
                writeWritten(written + writtenNow)
            }
            releaseWriter()
            // Kept links keep their writing even when they aren't among this look's links.
            choices().forEach { (k, c) -> written[k]?.let { if (c.keep) writtenNow.putIfAbsent(k, it) } }
            writeWritten(writtenNow)
            fun withWhy(l: Links.Link) = writtenNow[pairKey(l)]?.second?.takeIf { it.isNotBlank() }?.let { l.copy(why = it) } ?: l
            val foundW = found.map(::withWhy)
            val closeW = close.map(::withWhy)
            CrashReporter.crumb("connections: $funnel")
            val now = System.currentTimeMillis()
            writeLinks(now, foundW, closeW, funnel)
            _links.value = foundW
            _maybe.value = closeW
            _funnel.value = funnel
            _status.value = _status.value.copy(madeAt = now)
        } catch (t: Throwable) {
            if (t !is Stopped && t !is com.emilioeh.voicenotes.ai.LlamaEngine.GaveUp) {
                CrashReporter.crumb("connections failed: $t")
                _status.value = _status.value.copy(error = t.message ?: t.toString())
            }
            throw t
        } finally {
            _status.value = _status.value.copy(running = false, phase = null, fraction = null)
            refreshStatus()
        }
    }

    // ------------------------------------------------------------------ files

    private data class Saved(val point: Links.Point, val tags: Links.Tags?) {
        val tagged: Boolean get() = tags != null
    }

    /** [next] is the part of a reading to read next, or [WHOLE] once all of it was read. */
    private data class Item(val stamp: Long, val points: List<Saved>, val next: Int = WHOLE) {
        val whole: Boolean get() = next == WHOLE
        companion object { const val WHOLE = -1 }
    }

    private fun fileOf(key: String) = File(itemsDir, key.replace(':', '-') + ".json")
    private fun keyOfFile(f: File) = f.name.removeSuffix(".json").replaceFirst('-', ':')

    private fun readItem(key: String): Item? = runCatching {
        val f = fileOf(key)
        if (!f.exists()) return null
        val o = JSONObject(f.readText())
        val arr = o.getJSONArray("points")
        Item(o.getLong("stamp"), (0 until arr.length()).map { i ->
            val p = arr.getJSONObject(i)
            Saved(
                Links.Point(key, p.getString("t"), p.optString("q"), p.optLong("at", -1), p.optInt("b", -1)),
                if (p.has("a")) Links.Tags(strings(p.optJSONArray("c")), strings(p.optJSONArray("a"))) else null,
            )
        }, o.optInt("next", Item.WHOLE))
    }.getOrNull()

    private fun writeItem(key: String, item: Item) {
        val arr = JSONArray()
        for (sp in item.points) {
            val p = sp.point
            arr.put(JSONObject().put("t", p.text).put("q", p.quote).put("at", p.atMs).put("b", p.block).apply {
                sp.tags?.let { put("c", JSONArray(it.concrete)); put("a", JSONArray(it.abstract)) }
            })
        }
        atomicWrite(fileOf(key), JSONObject().put("stamp", item.stamp).put("points", arr)
            .apply { if (!item.whole) put("next", item.next) }.toString())
    }

    /** "read:<id>" to "marks:<id>": kept beside what the model found, so neither is read again for the other. */
    private fun marksKey(key: String) = MARKS + key.substringAfter(':')
    private fun marksFile(key: String) = fileOf(marksKey(key))

    /** The points made from a piece's highlights, by the highlight's id. */
    private fun readMarks(key: String): Map<String, Saved> = runCatching {
        val f = marksFile(key)
        if (!f.exists()) return emptyMap()
        val arr = JSONObject(f.readText()).getJSONArray("marks")
        (0 until arr.length()).map { arr.getJSONObject(it) }.associate { p ->
            p.getString("id") to Saved(
                Links.Point(key, p.getString("t"), p.optString("q"), block = p.optInt("b", -1), mine = true),
                if (p.has("a")) Links.Tags(strings(p.optJSONArray("c")), strings(p.optJSONArray("a"))) else null,
            )
        }
    }.getOrDefault(emptyMap())

    private fun writeMarks(key: String, marks: Map<String, Saved>) {
        val arr = JSONArray()
        for ((id, sp) in marks) arr.put(JSONObject().put("id", id).put("t", sp.point.text).put("q", sp.point.quote).put("b", sp.point.block).apply {
            sp.tags?.let { put("c", JSONArray(it.concrete)); put("a", JSONArray(it.abstract)) }
        })
        atomicWrite(marksFile(key), JSONObject().put("marks", arr).toString())
    }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }

    private fun pointJson(p: Links.Point) = JSONObject().put("s", p.source).put("t", p.text).put("q", p.quote).put("at", p.atMs).put("b", p.block)
        .apply { if (p.mine) put("m", true) }
    private fun pointOf(o: JSONObject) = Links.Point(o.getString("s"), o.getString("t"), o.optString("q"), o.optLong("at", -1), o.optInt("b", -1), o.optBoolean("m"))

    private fun pairKey(l: Links.Link): String =
        listOf(l.a.key + "\u0000" + l.a.quote, l.b.key + "\u0000" + l.b.quote).sorted().joinToString("\u0001")

    private fun readJudged(): Map<String, Pair<Int, String>> = runCatching {
        if (!judgedFile.exists()) return emptyMap()
        val o = JSONObject(judgedFile.readText())
        if (o.optInt("v") != JUDGE_VERSION) return emptyMap()
        val arr = o.getJSONArray("pairs")
        // A score of 0 was an answer that couldn't be read (earlier builds kept those): ask again.
        (0 until arr.length()).map { i -> arr.getJSONObject(i) }.filter { it.getInt("s") in 1..5 }.associate { p ->
            p.getString("k") to (p.getInt("s") to p.optString("i"))
        }
    }.getOrDefault(emptyMap())

    private fun writeJudged(map: Map<String, Pair<Int, String>>) {
        val arr = JSONArray()
        for ((k, v) in map) arr.put(JSONObject().put("k", k).put("s", v.first).put("i", v.second))
        atomicWrite(judgedFile, JSONObject().put("v", JUDGE_VERSION).put("pairs", arr).toString())
    }

    private class SavedLinks(val madeAt: Long, val links: List<Links.Link>, val maybe: List<Links.Link>, val funnel: Funnel?)

    private fun linksJson(list: List<Links.Link>) = JSONArray().also { arr ->
        for (l in list) arr.put(JSONObject().put("a", pointJson(l.a)).put("b", pointJson(l.b))
            .put("tag", l.shared).put("tagB", l.sharedB).put("score", l.score.toDouble()).put("why", l.why))
    }

    private fun linksOf(arr: JSONArray?): List<Links.Link> = if (arr == null) emptyList() else (0 until arr.length()).map { i ->
        val l = arr.getJSONObject(i)
        linkOf(arr.getJSONObject(i))
    }

    private fun linkJson(l: Links.Link) = JSONObject().put("a", pointJson(l.a)).put("b", pointJson(l.b))
        .put("tag", l.shared).put("tagB", l.sharedB).put("score", l.score.toDouble()).put("why", l.why)

    private fun linkOf(l: JSONObject) = Links.Link(pointOf(l.getJSONObject("a")), pointOf(l.getJSONObject("b")),
        l.optString("tag"), l.optString("tagB"), l.optDouble("score").toFloat(), l.optString("why"))

    private fun readWritten(): Map<String, Pair<String, String>> = runCatching {
        if (!writtenFile.exists()) return emptyMap()
        val o = JSONObject(writtenFile.readText())
        if (o.optInt("v") != WRITER_VERSION) return emptyMap()
        val arr = o.getJSONArray("pairs")
        (0 until arr.length()).associate { i -> arr.getJSONObject(i).let { it.getString("k") to (it.optString("s") to it.optString("w")) } }
    }.getOrDefault(emptyMap())

    private fun writeWritten(map: Map<String, Pair<String, String>>) {
        val arr = JSONArray()
        for ((k, v) in map) arr.put(JSONObject().put("k", k).put("s", v.first).put("w", v.second))
        atomicWrite(writtenFile, JSONObject().put("v", WRITER_VERSION).put("pairs", arr).toString())
    }

    private fun readChoices(): Map<String, Choice> = runCatching {
        if (!choicesFile.exists()) return emptyMap()
        val arr = JSONObject(choicesFile.readText()).getJSONArray("choices")
        (0 until arr.length()).associate { i ->
            val o = arr.getJSONObject(i)
            o.getString("k") to Choice(o.getBoolean("keep"), linkOf(o.getJSONObject("link")), o.optLong("at"))
        }
    }.getOrDefault(emptyMap())

    private fun writeChoices(map: Map<String, Choice>) {
        val arr = JSONArray()
        for ((k, c) in map) arr.put(JSONObject().put("k", k).put("keep", c.keep).put("link", linkJson(c.link)).put("at", c.at))
        atomicWrite(choicesFile, JSONObject().put("choices", arr).toString())
    }

    private fun writeLinks(madeAt: Long, list: List<Links.Link>, maybe: List<Links.Link>, funnel: Funnel) {
        val f = JSONObject().put("ideas", funnel.ideas).put("pairs", funnel.pairs).put("checked", funnel.checked)
            .put("passed", funnel.passed).put("maybe", funnel.maybe).put("unread", funnel.unread)
        atomicWrite(linksFile, JSONObject().put("v", VERSION).put("madeAt", madeAt)
            .put("links", linksJson(list)).put("maybe", linksJson(maybe)).put("funnel", f).toString())
    }

    private fun readLinks(): SavedLinks = runCatching {
        if (!linksFile.exists()) return SavedLinks(0L, emptyList(), emptyList(), null)
        val o = JSONObject(linksFile.readText())
        // Links found the old way aren't shown; the next run finds them again.
        if (o.optInt("v") != VERSION) return SavedLinks(0L, emptyList(), emptyList(), null)
        val funnel = o.optJSONObject("funnel")?.let {
            Funnel(it.optInt("ideas"), it.optInt("pairs"), it.optInt("checked"), it.optInt("passed"), it.optInt("maybe"), it.optInt("unread"))
        }
        SavedLinks(o.optLong("madeAt"), linksOf(o.optJSONArray("links")), linksOf(o.optJSONArray("maybe")), funnel)
    }.getOrDefault(SavedLinks(0L, emptyList(), emptyList(), null))

    private fun readVectors(): MutableMap<String, FloatArray> {
        val out = HashMap<String, FloatArray>()
        if (!vectorsFile.exists()) return out
        runCatching {
            DataInputStream(vectorsFile.inputStream().buffered()).use { inp ->
                if (inp.readInt() != VEC_MAGIC) return out
                val dims = inp.readInt()
                if (dims != GemmaEmbedder.DIMS) return out
                repeat(inp.readInt()) {
                    val tag = inp.readUTF()
                    out[tag] = FloatArray(dims) { inp.readFloat() }
                }
            }
        }.onFailure { out.clear() }
        return out
    }

    private fun writeVectors(map: Map<String, FloatArray>) {
        val tmp = File(dir, "tags.vec.tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeInt(VEC_MAGIC)
            out.writeInt(GemmaEmbedder.DIMS)
            out.writeInt(map.size)
            for ((tag, v) in map) {
                out.writeUTF(tag)
                for (x in v) out.writeFloat(x)
            }
        }
        tmp.renameTo(vectorsFile)
    }

    private fun atomicWrite(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    companion object {
        /** Bumped when how points or tags are made changes, so everything is looked at again. */
        const val VERSION = 2
        /** Bumped when the checker's question changes, so kept answers are thrown away. */
        const val JUDGE_VERSION = 1
        /** In front of a piece's id for what its highlights gave. */
        private const val MARKS = "marks:"
        /** Close calls shown at most. */
        const val MAX_MAYBE = 10
        /** Models connections need: points and tags, comparing, the checker and the writer. */
        const val MODEL_COUNT = 4
        /** Bumped when the writer's question changes, so kept writing is thrown away. */
        const val WRITER_VERSION = 1
        /** The writer's room: the two ideas, their words and the answer. */
        const val WRITER_CONTEXT = 2048
        /** Keeps and dismissals shown to the checker as examples, of each. */
        const val EXAMPLES_EACH = 3

        /** How far the last look got, in a sentence for the Links tab. */
        fun funnelText(f: Funnel): String = buildString {
            append("Last look: ").append(count(f.ideas, "idea"))
            if (f.pairs == 0) {
                append(", and none were close enough to pair up.")
            } else {
                append(", ").append(count(f.pairs, "possible insight")).append(". ")
                append("The checker read ").append(if (f.checked == f.pairs) "them" else "the closest ${f.checked}")
                append(": ").append(f.passed).append(" passed")
                append(if (f.maybe == 1) ", 1 close call." else ", ${f.maybe} close calls.")
            }
            if (f.unread > 0) append(" ").append(count(f.unread, "answer")).append(" couldn't be read and will be asked again.")
        }

        private fun count(n: Int, one: String) = "$n " + if (n == 1) one else one + "s"
        /** Longer pieces than this, in words, get links and fact checks only on the person's yes. Search covers any length. */
        const val ASK_WORDS = 10_000
        /** Key points checked in one question. */
        const val CHECK_BATCH = 8
        /** Most key points taken from one recording's notes. */
        const val PER_RECORDING = 8
        const val THREADS = 4
        /** Room the language model gets for connections: a part of a reading plus the question. */
        const val CONTEXT = 4096
        /** Room the checker gets: two key points with their quotes plus the question. */
        const val JUDGE_CONTEXT = 2048
        private const val VEC_MAGIC = 0x564D5456 // "VMTV"
    }
}
