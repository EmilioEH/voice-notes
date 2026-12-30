package com.emilioeh.voicenotes.listen

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper

/** Pulls the text out of a PDF, page by page, on the phone. */
object PdfText {
    private const val MAX_PAGES = 2000

    /** A bookmark in the file: its title, the page it goes to (from 1) and how deep it sits. */
    data class Mark(val title: String, val page: Int, val level: Int)

    class Pdf(val pages: List<String>, val title: String?, val marks: List<Mark>)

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
            val stripper = PDFTextStripper()
            val count = minOf(d.numberOfPages, MAX_PAGES)
            val pages = (1..count).map { n ->
                stripper.startPage = n
                stripper.endPage = n
                stripper.getText(d)
            }
            return Pdf(pages, d.documentInformation?.title, runCatching { marks(d) }.getOrDefault(emptyList()))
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
