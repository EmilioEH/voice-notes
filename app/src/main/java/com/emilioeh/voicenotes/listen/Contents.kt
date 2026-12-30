package com.emilioeh.voicenotes.listen

import org.json.JSONArray
import org.json.JSONObject

/**
 * A chapter in a book's contents: the block it starts at, how deep it sits (a chapter inside a part is 1),
 * and whether it's one of the pages around the book itself ([extra]: cover, copyright, about the author).
 */
data class Chapter(val title: String, val block: Int, val level: Int = 0, val extra: Boolean = false)

/** The same, by the sentence it starts at. */
data class ChapterAt(val sentence: Int, val title: String, val level: Int = 0, val extra: Boolean = false)

/** What a piece's outline shows: the book's own contents list, or what the text itself tells when it has none. */
object Contents {

    /** Pages around a book rather than in it, by the names they go by. The book's own marks come first ([Chapter.extra]). */
    private val around = Regex(
        "^(cover( page)?|front cover|back cover|half[- ]?title( ?page)?|title( ?page)?|copyright.*|dedications?|contributors|epigraph|frontispiece|" +
            "(table of )?contents|also by .*|also available.*|by the same author|(other )?books (by|for|in) .*|other titles.*|more (from|by|books).*|" +
            "praise( for.*)?|about (the|this) (author|illustrator|translator|publisher|book|type).*|acknowledge?ments?|colophon|imprint|credits|" +
            "(photo |image |text )?permissions|newsletter.*|sign up.*|landing page|series page|advert.*|(end)?notes( and (further reading|references|sources|bibliography).*)?|footnotes|index|bibliography|works cited|" +
            "references|further readings?|glossary|(list of |the )?(figures|illustrations|tables)( and (figures|illustrations|tables))?|((illustrated|translated|edited|adapted|compiled|with illustrations) )+by .*|(the )?end( of (.* )?(book|volume|part|novel|story|tale))?|(fin|fine|ende|fim)( (du|de|del|della|des|do) .*)?|list of maps|maps?|(reading group|discussion) (guide|questions)|" +
            "(an )?excerpt.*|(a )?preview of.*|(.* )?teaser.*|dedicated to.*|.*project gutenberg.*|" +
            // The same few in other languages.
            "couverture|page de titre|table des mati[èe]res|sommaire|d[ée]dicace|remerciements|du m[êe]me auteur|" +
            "umschlag|titelseite|titelblatt|inhalt(sverzeichnis)?|impressum|widmung|danksagung|" +
            "portada|cubierta|[íi]ndice( general)?|tabla de contenidos?|dedicatoria|agradecimientos|cr[ée]ditos|" +
            "copertina|frontespizio|sommario|dedica|ringraziamenti|capa|sum[áa]rio|agradecimentos|omslag|inhoud(sopgave)?|" +
            "содержание|оглавление|目次|目录|目錄)$",
        RegexOption.IGNORE_CASE,
    )

    /** Those of them that only ever come before the first chapter: whatever stands ahead of one isn't a chapter either. */
    private val before = Regex(
        "^(cover( page)?|half[- ]?title( page)?|title page|copyright.*|dedication|(table of )?contents|also by .*|by the same author)$",
        RegexOption.IGNORE_CASE,
    )

    /** A piece of a book by its name: "Part One", "Livre premier", "Akt 2", in the languages books here mostly come in. */
    private val piece = Regex(
        "^(the )?((first|second|third|fourth|fifth|sixth|last|\\d+(st|nd|rd|th)) )?(chapter|part|book|section|act|scene|canto|volume|stave|letter|appendix|annexe|anhang|ap[ée]ndice|" +
            "chapitre|partie|livre|tome|acte|sc[èe]ne|chant|premi[èe]re partie|deuxi[èe]me partie|troisi[èe]me partie|" +
            "kapitel|teil|buch|band|akt|aufzug|szene|gesang|(erste[rs]?|zweite[rs]?|dritte[rs]?|vierte[rs]?) (teil|buch|kapitel|akt|aufzug)|" +
            "cap[íi]tulo|parte|libro|acto|escena|tomo|(primera|segunda|tercera|cuarta) parte|capitolo|atto|scena|ato|cena|livro|" +
            "hoofdstuk|deel|boek|глава|часть|книга|том)\\b.*|^第.{1,6}[章部編编回巻卷].*",
        RegexOption.IGNORE_CASE,
    )

    /** Titles that are part of the book wherever it says the book starts. */
    private val inside = Regex(
        "^((first|second|third|last) )?(prologue|epilogue|introduction|preface|foreword|prelude|author.s note|prolog|epilog|vorwort|einleitung|pr[ée]face|avant-propos|" +
            "pr[óo]logo|ep[íi]logo|introducci[óo]n|introduzione|prefazione)\\b.*|^\\d+\\b.*|" +
            "^(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)$",
        RegexOption.IGNORE_CASE,
    )

    private val romanFirst = Regex("^[IVXLC]+([.:)]?\\s.*)?$")

    private val year = Regex("^\\(?(1[4-9]|20)\\d\\d\\)?$")

    /** A stage direction or a label: "SCENE. The pier at night". */
    private val direction = Regex("^\\p{L}+[.:]\\s.*")

    private fun numbered(title: String) = piece.matches(title) && !direction.matches(title) || inside.matches(title) || romanFirst.matches(title)

    /** Only a number, or a word and one: "7", "Chapter IV", "Chapitre 2.". */
    private val bare = Regex(
        "^((\\p{L}+\\.?\\s+)?([IVXLCDM]+|\\d{1,3})|\\p{L}+\\s+(?i:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|(thir|four|fif|six|seven|eigh|nine)teen|(twenty|thirty|forty|fifty)([- ]\\w+)?))\\s*[.:]?$",
    )

    private val backs = Regex("^((end)?notes\\b.*|index|bibliography|references)$", RegexOption.IGNORE_CASE)

    /** "Chapter 7" or "IV": a title that counts. */
    fun counts(title: String) = bare.matches(title.trim())

    /** A chapter that goes by what it is, like a prologue. */
    fun opens(title: String) = Regex("^(prologue|epilogue|introduction|preface|foreword|afterword|conclusion|appendix)\\b.*", RegexOption.IGNORE_CASE).matches(title.trim())

    fun isAround(title: String): Boolean = around.matches(title.trim().trimEnd(':', '.'))

    /** Letters and digits only, to tell whether two titles are the same. */
    fun key(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    /** [text], a short line, is the title [title], or either is the other with something left out ("One" and "Chapter One"). */
    fun same(title: String, text: String): Boolean {
        if (text.length > 120) return false
        val a = key(title); val b = key(text)
        return a.isNotEmpty() && b.isNotEmpty() && (a == b || a.endsWith(b) || b.endsWith(a) || a.startsWith(b) && b.length > 5 || b.startsWith(a) && a.length > 5)
    }

    private val small = setOf("a", "an", "and", "at", "by", "for", "from", "in", "of", "on", "or", "the", "to", "with")
    private val halves = Regex("^((?i:chapter|part|book|act|scene|section|letter|canto|stave|volume|chapitre|livre|partie|acte|sc[èe]ne|kapitel|teil|buch|akt|cap[íi]tulo|libro|acto|escena)\\s+[\\w-]+[.:]?\\s*[—–-]?\\s*)(?<=[\\s—–-])(\\S.+)$")
    /** A picture's caption that got into the title of the chapter it stands over. */
    private val captioned = Regex("^.+[.!?”\"] (CHAPTER\\s+[IVXLC\\d]+)\\.?$")
    private val numberWord = Regex("^([A-Z]|[IVXLC]+|\\d+)[.:]?$")
    private val initials = Regex("^(\\p{L}\\.)+\\p{L}?$")
    private val roman = Regex("^C{0,3}(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})$")

    /** "THE LONG WAY DOWN" reads "The Long Way Down", like the titles around it; anything else stays as it is. */
    fun calm(title: String): String {
        val all = title.replace(Regex("\\s+"), " ").trim()
        val t = captioned.find(all)?.groupValues?.get(1) ?: all
        // "Chapter II. THE SHADOW" and "CHAPTER II. The Shadow": the two halves on their own.
        halves.find(t)?.let { m -> val (n, name) = m.destructured; if (t.any { it.isLowerCase() }) return calm(n.trimEnd()) + n.takeLastWhile { it == ' ' } + calm(name) }
        val letters = t.count { it.isLetter() }
        // Nearly all in capitals counts too: "THE VOYAGE HOME—continued".
        if (letters < 5 && !bare.matches(t) || letters < 3 || t.count { it.isUpperCase() } < letters * 0.5 || t.split(' ').none { w -> w.count { it.isLetter() } > 1 }) return t
        if (t.any { it.isLowerCase() } && letters < 12) return t
        val parts = t.split(Regex("(?<=[ —])"))
        val words = parts.map { it.trimEnd(' ') }
        return words.mapIndexed { i, w ->
            val bare = w.trim { !it.isLetterOrDigit() }
            // The first word of a sentence, or after a number: "2.3 THE RISE".
            val afterColon = i > 0 && (words[i - 1].last() in ":.–—-?!" || words[i - 1].none { it.isLetter() } || i > 1 && numberWord.matches(words[i - 1]) && piece.matches(words[i - 2] + " 1") || i == 1 && roman.matches(words[0]))
            when {
                roman.matches(bare) && bare != "I" || initials.matches(bare) -> w
                i == 1 && bare.length == 1 && piece.matches(words[0]) -> w
                bare.any { it.isLowerCase() } && bare.takeWhile { it.isUpperCase() }.length < 2 -> w
                i > 0 && !afterColon && bare.lowercase() in small -> w.lowercase()
                else -> w.lowercase().let { l -> val k = l.indexOfFirst { it.isLetter() }; if (k < 0) l else l.substring(0, k) + l[k].uppercase() + l.substring(k + 1) }
                    .replace(Regex("(?<=[:–,/])\\p{Ll}")) { if (w.getOrNull(it.range.first)?.isUpperCase() == true) it.value.uppercase() else it.value }
            }
        }.withIndex().joinToString("") { (i, w) -> w + parts[i].takeLastWhile { it == ' ' } }
    }

    /**
     * A list as found, made tidy: in the order of the text, nothing twice, titles in one style, and the pages
     * before the first chapter and after the last one marked as extra. What tells a chapter from a line of the
     * title page is whether it has text of its own, so a list doesn't have to come in any known shape.
     * [bodyFrom] is where the book says its text starts, if it does; [blocks] is that text.
     */
    fun tidy(raw: List<Chapter>, bookTitle: String, bodyFrom: Int? = null, blocks: List<Block> = emptyList(), author: String = ""): List<Chapter> {
        val book = key(bookTitle)
        var list = raw.map { it.copy(title = calm(it.title).trimEnd('.')) }.filter { it.title.isNotBlank() }
            .map { if (key(it.title) == book) it.copy(title = bookTitle) else it }
            .sortedBy { it.block }.distinctBy { it.block to key(it.title) }
        list = named(list)
        val front = list.filter { before.matches(it.title) }.map { it.block }
        list = withText(list, book)
        val by = key(author).takeIf { it.length >= 6 }
        val counted = list.indexOfFirst { numbered(it.title) && !year.matches(it.title) }
        fun around(i: Int): Boolean {
            val c = list[i]
            // Under the notes at the back: "Notes", with a line for each chapter.
            if (i > 0 && c.level > 0) (i - 1 downTo 0).firstOrNull { list[it].level < c.level }?.let { if (backs.matches(list[it].title) && list[it].block > blocks.size / 4) return true }
            // The rest of the title page: "A Tale of the Sea" before Chapter I of "Low Water: A Tale of the Sea".
            if (i < counted && (key(c.title).length >= 4 && key(c.title) in book || year.matches(c.title) && !year.matches(list[i + 1].title))) return true
            return c.extra || isAround(c.title) || key(c.title) == book || i == 0 && shortened(key(c.title), book) ||
                by != null && by in key(c.title) && c.block <= blocks.size / 10 || listsChapters(list, i, blocks)
        }
        val out = BooleanArray(list.size) { around(it) }
        var first = list.indices.firstOrNull { !out[it] && (bodyFrom == null || list[it].block >= bodyFrom || numbered(list[it].title)) } ?: -1
        // The book's word on where it starts leaves nothing over: go by the titles alone.
        if (first < 0) first = out.indexOfFirst { !it }
        // One long piece, named like the book: that's what there is to read.
        if (first < 0) {
            first = list.indices.firstOrNull { key(list[it].title) == book && !list[it].extra } ?: list.indices.firstOrNull { !list[it].extra && !isAround(list[it].title) } ?: return list.map { it.copy(level = 0) }
            list = list.mapIndexed { i, c -> if (i == first) c.copy(title = bookTitle) else c }
            out[first] = false
        }
        // Something ahead of the contents page or the copyright page: an edition, a second title.
        val start = list[first].block
        val page = front.lastOrNull { b -> b > start && list.count { it.block in start until b } <= 5 }
        if (page != null && list.none { it.block in start until page && numbered(it.title) }) list.indices.firstOrNull { !out[it] && list[it].block >= page }?.let { first = it }
        val last = maxOf(first, out.indexOfLast { !it })
        val marked = list.mapIndexed { i, c -> c.copy(extra = i < first || i > last) }
            // Pages with nothing of their own to read would only lead to the chapter after them.
            .filterIndexed { i, c -> !(i < first && c.block >= list[first].block) }
        return leveled(marked)
    }

    /** The book's title without its last part: "On the Tides" of "On the Tides, or the Moon's Work". Not a story that a collection is named for. */
    private fun shortened(title: String, book: String) =
        title.length >= 10 && book.length > title.length && book.startsWith(title) && !Regex("^(and|und|et|y|e|en)?(other|andere|autres|otr[ao]s|altr[ei]).*").matches(book.drop(title.length))

    /** "Chapter IV" and the name on the line under it are one chapter; a lone line under a named one says nothing new. */
    private fun named(list: List<Chapter>): List<Chapter> {
        val out = mutableListOf<Chapter>()
        var i = 0
        while (i < list.size) {
            val a = list[i]
            val b = list.getOrNull(i + 1)
            val c = list.getOrNull(i + 2)
            val label = bare.matches(a.title)
            val under = b != null && b.block == a.block && !bare.matches(b.title) && !b.extra && !isAround(b.title) && b.level >= a.level &&
                // Its only one: with more beside it, the first line is a part and holds them.
                if (b.level > a.level) (c == null || c.level < b.level) && !numbered(b.title) else label && !piece.matches(b.title) && (c == null || bare.matches(c.title) || piece.matches(c.title) || isAround(c.title))
            if (under && label) { out += a.copy(title = a.title.trimEnd('.', ':', ' ') + ": " + b!!.title); i += 2; continue }
            if (under && !numbered(b!!.title)) { out += a; i += 2; continue }
            out += a; i++
        }
        return out
    }

    /**
     * Leaves out lines that lead to the same place as the next one, so have no text of their own, unless they
     * hold what follows (a part) or are named like one. What stood under one that goes moves up a level.
     */
    private fun withText(list: List<Chapter>, book: String): List<Chapter> {
        // "Volume I" and "Volume II" at one place, and later "Volume I" again: a title page that names them all.
        fun kind(c: Chapter) = c.title.substringBefore(' ').lowercase()
        fun named(i: Int): Boolean {
            val c = list[i]
            if (!piece.matches(c.title)) return false
            val run = list.filter { it.block == c.block && it.level == c.level && kind(it) == kind(c) }
            return run.size >= 2 && list.any { it.block > c.block && key(it.title) == key(run[0].title) }
        }
        fun idle(i: Int): Boolean {
            if (named(i)) return true
            val c = list[i]
            val next = list.getOrNull(i + 1) ?: return false
            if (next.block != c.block) return false
            // Notes at the back can hold a line for each chapter.
            if (backs.matches(c.title) && next.level > c.level) return false
            if (key(c.title) == book || c.extra || isAround(c.title)) return true
            // One line over all the rest is the book itself, by whatever longer or shorter name.
            if (!numbered(c.title) && list.drop(i + 1).all { it.level > c.level || it.extra || isAround(it.title) } && list.take(i).none { !it.extra && !isAround(it.title) && key(it.title) != book }) return true
            return next.level < c.level || next.level == c.level && !numbered(c.title)
        }
        val start = list.firstOrNull()?.block
        // A book can group its chapters under plain names: they show up all through it, not only at the front.
        // Those named like parts show it too: with three of either, a plain one ("The Later Years") is one as well.
        fun plain(c: Chapter) = key(c.title) != book && !c.extra && !isAround(c.title)
        fun shares(i: Int) = i + 1 < list.size && list[i + 1].block == list[i].block
        val names = list.indices.filter { shares(it) && !shares(it + 1) && list[it].level <= list[it + 1].level && plain(list[it]) && list[it].block != start }
        val groups = if (names.size >= 3) names.toSet() else emptySet()
        val out = mutableListOf<Chapter>()
        val gone = ArrayDeque<Int>() // levels of the ones left out that the next lines may stand under
        for ((i, c) in list.withIndex()) {
            while (gone.isNotEmpty() && c.level <= gone.last()) gone.removeLast()
            if (idle(i) && i !in groups) gone.addLast(c.level) else out += c.copy(level = c.level - gone.size)
        }
        return out
    }

    /** What stands under line [i], up to the next one, is mostly a list of the chapters. */
    private fun listsChapters(list: List<Chapter>, i: Int, blocks: List<Block>): Boolean {
        // The list can have got into the line itself: "Part One I II III Part Two".
        val here = key(list[i].title)
        if (here.length >= 25 && list.withIndex().count { (k, c) -> k != i && key(c.title).let { it.length >= 6 && it.length < here.length / 2 && it in here } } >= 2) return true
        val from = list[i].block
        val to = list.getOrNull(i + 1)?.block ?: return false
        if (to - from < 5 || to > blocks.size) return false
        val names = list.filterIndexed { k, _ -> k != i }.map { key(it.title) }.filter { it.length >= 4 }
        val lines = blocks.subList(from, to).filter { it.text.length <= 200 }.map { key(it.text) }.filter { it.isNotEmpty() }
        // Each line little more than a title, and each title once: a paragraph can well say the name of somebody with a chapter.
        val hits = lines.map { l -> names.firstOrNull { l == it || it.length >= 8 && it in l && l.length <= it.length * 2 + 8 || l.length >= 8 && l in it } }
        return hits.count { it != null } >= (to - from) * 0.5 && hits.filterNotNull().distinct().size >= 5
    }

    /** Levels by what each line really stands under. */
    private fun leveled(list: List<Chapter>): List<Chapter> {
        val over = ArrayDeque<Int>()
        return list.map { c ->
            if (c.extra) return@map c.copy(level = 0)
            while (over.isNotEmpty() && over.last() >= c.level) over.removeLast()
            c.copy(level = over.size.coerceAtMost(2)).also { over.addLast(c.level) }
        }
    }

    /** The headings in the text. [book] when it's one, where a heading that's the book's title is its title page. */
    fun ofHeadings(blocks: List<Block>, title: String, book: Boolean, author: String = ""): List<Chapter> {
        val hs = blocks.withIndex().filter { it.value.heading }.map { (i, b) -> Chapter(b.text, i) }
        return if (book) tidy(hs, title, blocks = blocks, author = author) else hs.map { it.copy(title = it.title.trimEnd('.')) }
    }

    /**
     * The contents page printed in a book, for one with no list of its own and no headings: a line that says
     * Contents, then a run of titles that each come again later, in the same order.
     */
    fun ofPrintedPage(blocks: List<Block>, title: String): List<Chapter> {
        val at = blocks.indexOfFirst { key(it.text) in setOf("contents", "tableofcontents") }
        if (at < 0) return emptyList()
        val lines = blocks.drop(at + 1).takeWhile { it.text.length <= 80 }.take(150)
        val names = lines.map { key(it.text.replace(Regex("[ .]*\\d+$"), "")) }
        var from = at + 1 + lines.size
        // The first chapter's own title is short too, so the run can go one line into the text.
        val out = mutableListOf<Chapter>()
        var tried = 0
        for ((k, n) in names.withIndex()) {
            if (n.isEmpty()) continue
            if (k > 0 && n == names[0]) { from = minOf(from, at + 1 + k); break }
        }
        val run = names.take(from - at - 1).filter { it.isNotEmpty() }
        for (n in run) {
            tried++
            val hit = (from until blocks.size).firstOrNull { blocks[it].text.length <= 80 && key(blocks[it].text) == n } ?: continue
            out += Chapter(blocks[hit].text, hit)
            from = hit + 1
        }
        return if (out.size >= 3 && out.size * 10 >= tried * 7) tidy(out, title, blocks = blocks) else emptyList()
    }

    /** What the outline of [r] goes by: its own list, else its headings, else the contents page printed in it. */
    fun of(r: Read): List<Chapter> {
        val own = r.contents.orEmpty()
        if (own.count { !it.extra } >= 2) return own
        val book = r.url.isBlank() && r.site != "PDF" && r.site != "Shared text"
        val heads = ofHeadings(r.blocks, r.title, book, r.site)
        return when {
            heads.count { !it.extra } >= maxOf(2, own.count { !it.extra }) -> heads
            own.isNotEmpty() -> own
            else -> (if (book) ofPrintedPage(r.blocks, r.title) else emptyList()).ifEmpty { heads }
        }
    }

    /** The sentence each chapter starts at, for sentences that come from the blocks [blockOf]. */
    fun at(chapters: List<Chapter>, blockOf: IntArray): List<ChapterAt> {
        if (blockOf.isEmpty()) return emptyList()
        return chapters.mapNotNull { c ->
            // blockOf only ever goes up.
            val k = blockOf.asList().binarySearch(c.block).let { if (it >= 0) it else -it - 1 }
            var i = k
            while (i > 0 && blockOf[i - 1] == c.block) i--
            if (i < blockOf.size) ChapterAt(i, c.title, c.level, c.extra) else null
        }
    }

    /**
     * Where each block of [new] is in [old], the same book as it was saved before (-1 where it isn't), or null
     * when they aren't the same text. The app reads files a little better over time, so a few blocks may differ.
     */
    fun match(old: List<Block>, new: List<Block>): IntArray? {
        if (old.isEmpty() || new.isEmpty()) return null
        val out = IntArray(new.size) { -1 }
        var from = 0
        var hits = 0
        for (i in new.indices) {
            val t = new[i].text
            val j = (from until minOf(old.size, from + 200)).firstOrNull { old[it].text == t } ?: continue
            out[i] = j; from = j + 1; hits++
        }
        return out.takeIf { hits >= new.size * 0.8 && hits >= old.size * 0.8 }
    }

    /** [chapters] of the new copy, at the same places in the old one. */
    fun moved(chapters: List<Chapter>, where: IntArray): List<Chapter> =
        chapters.mapNotNull { c -> (c.block until where.size).firstOrNull { where[it] >= 0 }?.let { c.copy(block = where[it]) } }

    fun toJson(list: List<Chapter>): JSONArray = JSONArray().apply {
        list.forEach { c -> put(JSONObject().put("t", c.title).put("b", c.block).apply { if (c.level > 0) put("l", c.level); if (c.extra) put("x", true) }) }
    }

    fun fromJson(a: JSONArray): List<Chapter> =
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Chapter(o.getString("t"), o.getInt("b"), o.optInt("l"), o.optBoolean("x")) } }
}

/**
 * The words as they're written, beside the sentences the voice says (numbers written out, no quote marks):
 * where in the written paragraph each of its spoken sentences starts.
 */
object Written {
    private val word = Regex("\\S+")
    private fun bare(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    fun starts(text: String, spoken: List<String>): IntArray {
        val out = IntArray(spoken.size)
        if (spoken.size < 2 || text.isBlank()) return out
        val words = word.findAll(text).map { it.range.first to it.value }.toList()
        val names = words.map { bare(it.second) }
        val total = spoken.sumOf { it.length + 1 }.toFloat()
        var said = 0
        var prev = 0
        for (k in 1 until spoken.size) {
            said += spoken[k - 1].length + 1
            val about = said / total * text.length
            val first = word.findAll(spoken[k]).map { bare(it.value) }.filter { it.isNotEmpty() }.take(3).toList()
            // How well the words from here on fit the sentence's first ones, and whether a sentence ended just before.
            var best = -1
            var bestScore = -1e9f
            for (w in prev + 1 until words.size) {
                val at = words[w].first
                val off = kotlin.math.abs(at - about)
                if (off > 40 + text.length * 0.25f) continue
                var fit = 0
                var j = w
                for (f in first) { while (j < names.size && names[j].isEmpty()) j++; if (j < names.size && names[j] == f) fit++; j++ }
                val ends = words[w - 1].second.trimEnd('"', '\'', '”', '’', ')', ']').lastOrNull()?.let { it in ".!?…:;" } == true
                val score = fit * 60f + (if (ends) 50f else 0f) - off
                if (score > bestScore) { bestScore = score; best = w }
            }
            if (best < 0) best = (prev + 1).coerceAtMost(words.size - 1)
            prev = best
            out[k] = words[best].first
        }
        return out
    }
}
