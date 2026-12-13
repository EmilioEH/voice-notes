package com.emilioeh.voicenotes.listen

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper

/** Pulls the text out of a PDF, page by page, on the phone. */
object PdfText {
    private const val MAX_PAGES = 2000

    /** Each page's text, and the title saved in the file, if any. */
    fun read(context: Context, bytes: ByteArray): Pair<List<String>, String?> {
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
            return pages to d.documentInformation?.title
        }
    }
}
