package com.emilioeh.voicenotes

import com.emilioeh.voicenotes.listen.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Not kept: what the outline makes of books it was never run on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BlindTest {
    private fun list(c: List<Chapter>) = JSONArray().apply { c.forEach { put(JSONObject().put("t", it.title).put("b", it.block).put("l", it.level).put("x", it.extra)) } }

    @Test fun outlines() {
        val out = File("/tmp/out").apply { mkdirs() }
        File("/tmp/books").listFiles().orEmpty().sortedBy { it.name }.forEach { f ->
            val o = JSONObject()
            runCatching {
                val bytes = f.readBytes()
                val name = Documents.titleFromName(f.name)
                val t0 = System.currentTimeMillis()
                val a = if (f.extension == "pdf") PdfText.read(RuntimeEnvironment.getApplication(), bytes).let { p ->
                    o.put("marks", JSONArray().apply { p.marks.forEach { put(JSONArray().put(it.level).put(it.title).put(it.page)) } }); o.put("pages", p.pages.size)
                    Documents.pdf(p.pages, p.title, name, p.marks, p.sizes)
                } else Documents.epub(bytes, name)
                o.put("ms", System.currentTimeMillis() - t0)
                val r = Read("r", "", a.title, a.site, 0, a.blocks, contents = a.contents)
                o.put("title", a.title).put("site", a.site).put("blocks", a.blocks.size)
                o.put("own", list(a.contents.orEmpty())).put("shown", list(Contents.of(r))).put("saved", list(Contents.of(r.copy(contents = null))))
                o.put("short", JSONArray().apply { a.blocks.forEachIndexed { i, b -> if (b.heading || b.text.length < 90) put(JSONArray().put(i).put(if (b.heading) 1 else 0).put(b.text.take(90))) } })
                val at = (o.getJSONArray("shown").let { s -> (0 until s.length()).map { s.getJSONObject(it).getInt("b") } }).toSet()
                o.put("near", JSONObject().apply { at.forEach { i -> put("$i", JSONArray(((i - 1)..(i + 2)).map { k -> a.blocks.getOrNull(k)?.text?.take(70) ?: "" })) } })
            }.onFailure { o.put("error", it.toString()) }
            File(out, f.nameWithoutExtension + ".json").writeText(o.toString())
        }
    }
}
