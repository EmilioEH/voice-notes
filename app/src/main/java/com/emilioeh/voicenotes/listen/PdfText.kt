package com.emilioeh.voicenotes.listen

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlin.math.roundToInt

/** Pulls the text out of a PDF, page by page, on the phone. */
object PdfText {
    private const val MAX_PAGES = 2000

    /** A bookmark in the file: its title, the page it goes to (from 1) and how deep it sits. */
    data class Mark(val title: String, val page: Int, val level: Int)

    class Pdf(val pages: List<String>, val title: String?, val marks: List<Mark>, val sizes: List<List<Float>> = emptyList())

    /** Each page's text, the title saved in the file, if any, and its bookmarks. */
    fun read(context: Context, bytes: ByteArray): Pdf {
        PDFBoxResourceLoader.init(context.applicationContext)
        val doc = try {
            PDDocument.load(bytes)
        } catch (e: Exception) {
            val locked = e.javaClass.simpleName.contains("Password", ignoreCase = true)
            throw IllegalStateException(if (locked) "That PDF is locked with a password." else "That PDF couldn't be opened.")
        }
        doc.use { d ->
            val stripper = Sized()
            val count = minOf(d.numberOfPages, MAX_PAGES)
            val pages = (1..count).map { n ->
                stripper.startPage = n
                stripper.endPage = n
                Sized.apart(stripper.getText(d))
            }
            return Pdf(pages.map { it.first }, d.documentInformation?.title, runCatching { marks(d) }.getOrDefault(emptyList()), pages.map { it.second })
        }
    }

    /** Text with the size of its letters noted in front of each run, for [apart] to take out again, line by line. */
    private class Sized : PDFTextStripper() {
        override fun writeString(text: String, at: MutableList<TextPosition>) {
            val pt = at.firstOrNull { it.unicode?.isNotBlank() == true }?.fontSizeInPt ?: 0f
            super.writeString("$MARK${(BASE + (pt * 2).roundToInt().coerceIn(0, 400)).toChar()}$text", at)
        }

        companion object {
            private const val MARK = '\uE000'
            private const val BASE = 0xE100

            /** Older Adobe fonts keep their other set of digits, and more, in places that have no character of their own. */
            private fun plain(s: String) = if (s.none { it in '\uE000'..'\uF8FF' }) s else buildString {
                for (c in s) when (c) {
                    in '\uF643'..'\uF64C' -> append('0' + (c - '\uF643'))
                    in '\uF730'..'\uF739' -> append('0' + (c - '\uF730'))
                    in '\uE000'..'\uF8FF' -> Unit
                    else -> append(c)
                }
            }

            /** The text, and for each of its lines the size most of it is in, in points to the nearest half. */
            fun apart(noted: String): Pair<String, List<Float>> {
                val lines = noted.replace("\r", "").split('\n').map { line ->
                    val runs = line.split(MARK)
                    val by = HashMap<Int, Int>()
                    runs.drop(1).forEach { r -> if (r.isNotEmpty()) by[r[0].code - BASE] = (by[r[0].code - BASE] ?: 0) + r.length - 1 }
                    (runs[0] + runs.drop(1).joinToString("") { it.drop(1) }).let(::plain) to (by.maxByOrNull { it.value }?.key ?: 0) / 2f
                }
                return lines.joinToString("\n") { it.first } to lines.map { it.second }
            }
        }
    }

    private fun marks(d: PDDocument): List<Mark> {
        val out = mutableListOf<Mark>()
        fun walk(node: PDOutlineNode, level: Int) {
            for (item in node.children()) {
                if (out.size >= 1000) return
                val page = runCatching { item.findDestinationPage(d) }.getOrNull()?.let { d.pages.indexOf(it) } ?: -1
                if (page >= 0 && !item.title.isNullOrBlank()) out += Mark(item.title, page + 1, level)
                if (level < 2) walk(item, level + 1)
            }
        }
        d.documentCatalog.documentOutline?.let { walk(it, 0) }
        return out
    }
}
