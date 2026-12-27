package com.emilioeh.voicenotes.data

import com.emilioeh.voicenotes.VoiceNotesApp
import com.emilioeh.voicenotes.diag.CrashReporter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The fact checker's saved work and its steps (see [FactCheck]). [Connections] runs the steps in its own run, so
 * they share its models and only one large model is ever loaded:
 * - [findClaims] with the points model (Gemma 4 E2B): claims from each new or changed item, and check one.
 * - [lookUp] with no model: the online search for each claim not looked up yet.
 * - [verify] and [findClashes] with the checker model (Qwen3 4B): what the sources say, and claims that clash.
 */
class Facts(private val app: VoiceNotesApp, dir: File) {
    private val factsDir = File(dir, "facts").apply { mkdirs() }
    private val clashesFile = File(dir, "clashes.json")

    /** A claim and what the checker made of it. */
    data class Claim(
        val source: String,
        val text: String,
        val quote: String,
        val kind: FactCheck.Kind,
        /** Check one: the passage (or for a recording, what was said) says it. */
        val backed: Boolean,
        val verdict: FactCheck.Verdict? = null,
        val sourceTitle: String = "",
        val sourceUrl: String = "",
        val says: String = "",
        val checkedAt: Long = 0,
        /** Where it is: a reading's paragraph or a recording's moment. */
        val block: Int = -1,
        val atMs: Long = -1,
        /** The article name to look it up under, as the model gave it. */
        val topic: String = "",
        /** Passed the on-phone gate that it's a general fact, so it may be looked up online. */
        val general: Boolean = false,
    ) {
        /** A recording's notes state a clear fact that what was said doesn't back up. */
        val mismatch: Boolean get() = !backed && general && source.startsWith("rec:")
        /** Shown as a flag: a source says otherwise, or the notes state a fact the recording doesn't back. */
        val flagged: Boolean get() = mismatch || verdict == FactCheck.Verdict.CONTRADICTED
    }

    /** Two claims from different items that can't both be true. */
    data class Clash(val a: Claim, val b: Claim, val fact: String)

    /**
     * [next] is the part to read next, or -1 once all parts were. Until then [was] keeps the claims from before
     * the item changed, so what was already looked up isn't looked up again.
     */
    private class Saved(val stamp: Long, val claims: List<Claim>, val vectors: List<FloatArray?>, val next: Int = -1, val was: List<Claim> = emptyList())

    private val _flagged = MutableStateFlow<List<Claim>>(emptyList())
    val flagged: StateFlow<List<Claim>> = _flagged.asStateFlow()

    /** Every claim looked up online, with what its source said, newest checks first. */
    private val _checked = MutableStateFlow<List<Claim>>(emptyList())
    val checked: StateFlow<List<Claim>> = _checked.asStateFlow()

    private val _clashes = MutableStateFlow<List<Clash>>(emptyList())
    val clashes: StateFlow<List<Clash>> = _clashes.asStateFlow()

    /** Claims checked so far and how many held up, for the Links tab's line. */
    data class Counts(val claims: Int, val checked: Int, val supported: Int, val pending: Int = 0, val contradicted: Int = 0) {
        val unclear: Int get() = checked - supported - contradicted
    }
    private val _counts = MutableStateFlow(Counts(0, 0, 0))
    val counts: StateFlow<Counts> = _counts.asStateFlow()

    init {
        runCatching { load() }
    }

    fun load(wanted: (String) -> Boolean = { true }, there: Set<String>? = null) {
        val all = factsDir.listFiles().orEmpty().mapNotNull { f ->
            val key = keyOfFile(f)
            if (there != null && key !in there) f.delete()
            if (wanted(key)) read(key)?.claims else null
        }.flatten()
        _flagged.value = all.filter { it.flagged }
        _checked.value = all.filter { it.verdict != null }.sortedByDescending { it.checkedAt }
        _counts.value = Counts(
            all.size, all.count { it.verdict != null }, all.count { it.verdict == FactCheck.Verdict.SUPPORTED },
            all.count { it.general && it.verdict == null }, all.count { it.verdict == FactCheck.Verdict.CONTRADICTED },
        )
        _clashes.value = readClashes().filter { c -> wanted(c.a.source) && wanted(c.b.source) }
    }

    /** The claims flagged in one recording or reading. */
    fun flaggedIn(key: String): List<Claim> = _flagged.value.filter { it.source == key }

    // ------------------------------------------------------------------ 1. claims and check one

    /** What one item gives the fact checker: parts to take claims from, and what to check them against. */
    class Passage(val text: String, val against: String, val firstBlock: Int = -1, val atMs: Long = -1)

    /** Closed partway through its parts. */
    fun unfinished(key: String): Boolean = (read(key)?.next ?: -1) >= 0

    fun needsClaims(key: String, stamp: Long): Boolean = read(key)?.let { it.stamp == stamp && it.next < 0 } != true

    /**
     * Finds claims in [parts] and checks each against what it came from. [privateNames] never go online.
     * Kept verdicts carry over for claims seen before.
     */
    fun findClaims(
        key: String, stamp: Long, parts: List<Passage>, privateNames: Collection<String>, ask: Connections.Ask, stop: () -> Boolean,
        onPart: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        val saved = read(key)
        // Closed partway last time: goes on from the part after the last one saved.
        val halfway = saved?.takeIf { it.stamp == stamp && it.next >= 0 }
        val before = halfway?.was ?: saved?.claims.orEmpty()
        val old = before.associateBy { Links.squash(it.text) }
        val out = ArrayList(halfway?.claims.orEmpty())
        val first = halfway?.next ?: 0
        fun keep(next: Int) = out.take(MAX_PER_ITEM).let { c -> write(key, Saved(stamp, c, List(c.size) { null }, next, if (next < 0) emptyList() else before)) }
        val started = System.currentTimeMillis()
        for (n in first until parts.size) {
            val p = parts[n]
            if (out.size >= MAX_PER_ITEM) break
            if (stop()) throw Connections.Stopped()
            // One long item can't hold the whole run: past its time, it keeps the claims found so far.
            if (n > first && System.currentTimeMillis() - started > ITEM_LIMIT_MS) {
                CrashReporter.crumb("fact check: an item ran out of time after ${n} of ${parts.size} parts")
                break
            }
            onPart(n, parts.size)
            val reply = ask.ask(FactCheck.CLAIMS_SYSTEM, FactCheck.claimsPrompt(p.text), CLAIMS_TOKENS, 0.2f) ?: throw Connections.Stopped()
            val found = FactCheck.parseClaims(reply, p.text, privateNames).filter { c -> out.none { Links.squash(it.text) == Links.squash(c.text) } }
            if (found.isEmpty()) { keep(n + 1); continue }
            val backedReply = ask.ask(FactCheck.BACKED_SYSTEM, FactCheck.backedPrompt(found, p.against), 10 * found.size + 8, 0.1f)
                ?: throw Connections.Stopped()
            val backed = FactCheck.parseBacked(backedReply, found.size)
            // The second gate: only what reads as a general fact may go online. Anything else stays on the phone.
            val generalReply = ask.ask(FactCheck.GENERAL_SYSTEM, FactCheck.generalPrompt(found), 10 * found.size + 8, 0.1f)
                ?: throw Connections.Stopped()
            val general = FactCheck.parseBacked(generalReply, found.size)
            found.forEachIndexed { i, c ->
                val was = old[Links.squash(c.text)]
                // In a reading the words are the source's own, so a claim the passage doesn't back is our misreading:
                // it's dropped. In a recording the claim comes from the notes, so an unbacked one is a real flag.
                if (i !in backed && p.atMs < 0 && key.startsWith("read:")) return@forEachIndexed
                // A reading's claim that isn't a general fact (a story's event, one person's life) isn't worth keeping.
                // A recording's stays for check one, which never leaves the phone.
                if (i !in general && key.startsWith("read:")) return@forEachIndexed
                out += Claim(
                    key, c.text, c.quote, c.kind, backed = i in backed,
                    verdict = was?.verdict, sourceTitle = was?.sourceTitle.orEmpty(), sourceUrl = was?.sourceUrl.orEmpty(),
                    says = was?.says.orEmpty(), checkedAt = was?.checkedAt ?: 0, block = p.firstBlock, atMs = p.atMs, topic = c.topic, general = i in general,
                )
            }
            keep(n + 1)
        }
        keep(-1)
    }

    // ------------------------------------------------------------------ 2. online

    /** Claims that still need their online look-up, at most [most], oldest items first. */
    fun toLookUp(keys: Collection<String>, most: Int = MAX_LOOKUPS): List<Claim> =
        keys.flatMap { k -> read(k)?.claims.orEmpty() }
            // A general fact goes online even when the recording doesn't say it word for word.
            .filter { it.general && it.verdict == null }
            .take(most)

    /** Looks each claim up; what came back waits in memory for [verify]. Offline, it finds nothing and tries next time. */
    fun lookUp(claims: List<Claim>, stop: () -> Boolean, progress: (Int, Int) -> Unit): Map<Claim, List<FactCheck.Evidence>> {
        val out = LinkedHashMap<Claim, List<FactCheck.Evidence>>()
        claims.forEachIndexed { i, c ->
            if (stop()) throw Connections.Stopped()
            progress(i, claims.size)
            // Never send anything but the claim's own words, and only if they still read as general.
            if (!c.general || !FactCheck.shareable(c.text)) return@forEachIndexed
            val started = System.currentTimeMillis()
            // Each claim gets a time limit, so one slow site can't hold the whole run.
            out[c] = FactSources.lookUp(c.text, c.kind, c.topic.takeIf { FactCheck.shareableTopic(it) }.orEmpty(), started + LOOKUP_LIMIT_MS)
            val took = (System.currentTimeMillis() - started) / 1000
            if (took >= 10) CrashReporter.crumb("fact check: look-up ${i + 1} of ${claims.size} took ${took}s")
        }
        return out
    }

    /** The checker reads what came back for each claim; the verdicts are saved with the claims. */
    fun verify(found: Map<Claim, List<FactCheck.Evidence>>, judge: Connections.Ask, stop: () -> Boolean, progress: (Int, Int) -> Unit) {
        val now = System.currentTimeMillis()
        var i = 0
        for ((c, ev) in found) {
            if (stop()) throw Connections.Stopped()
            progress(i++, found.size)
            val done = if (ev.isEmpty()) {
                c.copy(verdict = FactCheck.Verdict.UNCLEAR, says = "Nothing found online.", checkedAt = now)
            } else {
                val reply = judge.ask(FactCheck.VERIFY_SYSTEM, FactCheck.verifyPrompt(c.text, ev), 70, 0.1f) ?: throw Connections.Stopped()
                val got = FactCheck.parseVerify(reply, ev.size) ?: continue // unreadable: asked again next time
                val src = ev.getOrNull(got.source - 1)
                c.copy(verdict = got.verdict, says = got.says, sourceTitle = src?.title.orEmpty(), sourceUrl = src?.url.orEmpty(), checkedAt = now)
            }
            // Saved one by one, so a close keeps the answers so far.
            val saved = read(c.source) ?: continue
            write(c.source, Saved(saved.stamp, saved.claims.map { if (it.text == c.text) done else it }, saved.vectors, saved.next, saved.was))
        }
    }

    // ------------------------------------------------------------------ 3. clashes

    /** Every claim's text, for the meaning model, with the ones that have no vector yet. */
    fun claimsNeedingVectors(keys: Collection<String>): List<String> =
        keys.flatMap { k -> read(k)?.let { s -> s.claims.filterIndexed { i, _ -> s.vectors.getOrNull(i) == null }.map { it.text } }.orEmpty() }.distinct()

    fun saveVectors(keys: Collection<String>, vectors: Map<String, FloatArray>) {
        for (k in keys) {
            val s = read(k) ?: continue
            if (s.claims.none { vectors.containsKey(it.text) }) continue
            write(k, Saved(s.stamp, s.claims, s.claims.mapIndexed { i, c -> vectors[c.text] ?: s.vectors.getOrNull(i) }, s.next, s.was))
        }
    }

    /** Pairs of backed claims from different items that mean nearly the same, best first: those may clash. */
    fun clashCandidates(keys: Collection<String>): List<Pair<Claim, Claim>> {
        val all = keys.flatMap { k -> read(k)?.let { s -> s.claims.mapIndexedNotNull { i, c -> s.vectors.getOrNull(i)?.takeIf { c.backed && c.general }?.let { c to it } } }.orEmpty() }
        val out = ArrayList<Triple<Claim, Claim, Float>>()
        for (i in all.indices) for (j in i + 1 until all.size) {
            if (all[i].first.source == all[j].first.source) continue
            val d = dot(all[i].second, all[j].second)
            if (d >= CLASH_MIN) out += Triple(all[i].first, all[j].first, d)
        }
        return out.sortedByDescending { it.third }.take(MAX_CLASH_CHECKS).map { it.first to it.second }
    }

    fun findClashes(pairs: List<Pair<Claim, Claim>>, judge: Connections.Ask, stop: () -> Boolean, progress: (Int, Int) -> Unit = { _, _ -> }) {
        val kept = readClashAnswers()
        val fresh = HashMap<String, String>()
        for ((n, pair) in pairs.withIndex()) {
            val (a, b) = pair
            progress(n, pairs.size)
            val k = clashKey(a, b)
            kept[k]?.let { fresh[k] = it; continue }
            if (stop()) throw Connections.Stopped()
            val reply = judge.ask(FactCheck.CLASH_SYSTEM, FactCheck.clashPrompt(a.text, b.text), 30, 0.1f) ?: throw Connections.Stopped()
            fresh[k] = FactCheck.parseClash(reply) ?: ""
            writeClashes(kept + fresh, readClashes())
        }
        val clashes = pairs.mapNotNull { (a, b) -> fresh[clashKey(a, b)]?.takeIf { it.isNotBlank() }?.let { Clash(a, b, it) } }
        writeClashes(fresh, clashes)
        _clashes.value = clashes
        CrashReporter.crumb("fact check: ${pairs.size} pairs compared, ${clashes.size} clash")
    }

    // ------------------------------------------------------------------ files

    private fun clashKey(a: Claim, b: Claim) = listOf(a.source + "\u0000" + a.text, b.source + "\u0000" + b.text).sorted().joinToString("\u0001")

    private fun fileOf(key: String) = File(factsDir, key.replace(':', '-') + ".json")
    private fun keyOfFile(f: File) = f.name.removeSuffix(".json").replaceFirst('-', ':')

    private fun claimJson(c: Claim) = JSONObject().put("s", c.source).put("t", c.text).put("q", c.quote).put("k", c.kind.name)
        .put("b", c.backed).put("v", c.verdict?.name ?: "").put("st", c.sourceTitle).put("su", c.sourceUrl).put("says", c.says)
        .put("at", c.checkedAt).put("bl", c.block).put("ms", c.atMs).put("tp", c.topic).put("g", c.general)

    private fun claimOf(o: JSONObject) = Claim(
        o.getString("s"), o.getString("t"), o.optString("q"),
        runCatching { FactCheck.Kind.valueOf(o.optString("k")) }.getOrDefault(FactCheck.Kind.GENERAL),
        o.optBoolean("b", true), o.optString("v").takeIf { it.isNotBlank() }?.let { runCatching { FactCheck.Verdict.valueOf(it) }.getOrNull() },
        o.optString("st"), o.optString("su"), o.optString("says"), o.optLong("at"), o.optInt("bl", -1), o.optLong("ms", -1),
        o.optString("tp"), o.optBoolean("g", false),
    )

    private fun read(key: String): Saved? = runCatching {
        val f = fileOf(key)
        if (!f.exists()) return null
        val o = JSONObject(f.readText())
        if (o.optInt("v") != VERSION) return null
        val arr = o.getJSONArray("claims")
        val claims = (0 until arr.length()).map { claimOf(arr.getJSONObject(it)) }
        val vecs = o.optJSONArray("vec")
        Saved(o.getLong("stamp"), claims, claims.indices.map { i ->
            vecs?.optJSONArray(i)?.let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
        }, o.optInt("next", -1), o.optJSONArray("was")?.let { w -> (0 until w.length()).map { claimOf(w.getJSONObject(it)) } }.orEmpty())
    }.getOrNull()

    private fun write(key: String, s: Saved) {
        val vec = JSONArray()
        s.vectors.forEach { v -> vec.put(if (v == null) JSONObject.NULL else JSONArray().also { a -> v.forEach { a.put(it.toDouble()) } }) }
        atomicWrite(fileOf(key), JSONObject().put("v", VERSION).put("stamp", s.stamp)
            .put("claims", JSONArray().also { a -> s.claims.forEach { a.put(claimJson(it)) } }).put("vec", vec)
            .apply { if (s.next >= 0) put("next", s.next).put("was", JSONArray().also { a -> s.was.forEach { a.put(claimJson(it)) } }) }.toString())
    }

    private fun readClashAnswers(): Map<String, String> = runCatching {
        if (!clashesFile.exists()) return emptyMap()
        val o = JSONObject(clashesFile.readText())
        val a = o.getJSONObject("answers")
        a.keys().asSequence().associateWith { a.getString(it) }
    }.getOrDefault(emptyMap())

    private fun readClashes(): List<Clash> = runCatching {
        if (!clashesFile.exists()) return emptyList()
        val arr = JSONObject(clashesFile.readText()).getJSONArray("clashes")
        (0 until arr.length()).map { i -> arr.getJSONObject(i).let { Clash(claimOf(it.getJSONObject("a")), claimOf(it.getJSONObject("b")), it.getString("f")) } }
    }.getOrDefault(emptyList())

    private fun writeClashes(answers: Map<String, String>, clashes: List<Clash>) {
        val a = JSONObject().also { o -> answers.forEach { (k, v) -> o.put(k, v) } }
        val c = JSONArray().also { arr -> clashes.forEach { arr.put(JSONObject().put("a", claimJson(it.a)).put("b", claimJson(it.b)).put("f", it.fact)) } }
        atomicWrite(clashesFile, JSONObject().put("answers", a).put("clashes", c).toString())
    }

    private fun atomicWrite(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in 0 until minOf(a.size, b.size)) s += a[i] * b[i]
        return s
    }

    companion object {
        const val VERSION = 2
        /** Most time one claim's online look-up may take, all sources together. */
        const val LOOKUP_LIMIT_MS = 25_000L
        const val MAX_PER_ITEM = 6
        /** Most time finding claims in one item may take. */
        const val ITEM_LIMIT_MS = 8 * 60_000L
        /** Room for the claims answer: three claims with their words, kind and topic. */
        const val CLAIMS_TOKENS = 240
        /** Most parts of one reading the fact checker reads, spread through it. */
        const val READING_PARTS = 4
        /** Online look-ups in one run, so a first run doesn't send hundreds of searches at once. */
        const val MAX_LOOKUPS = 40
        /** How alike two claims must be (on the meaning model's scale) to be checked for a clash. */
        const val CLASH_MIN = 0.82f
        const val MAX_CLASH_CHECKS = 20
    }
}
