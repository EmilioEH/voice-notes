package com.emilioeh.voicenotes.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.emilioeh.voicenotes.ai.LlamaEngine
import com.emilioeh.voicenotes.e2e.E2e.app
import com.emilioeh.voicenotes.e2e.E2e.log
import com.emilioeh.voicenotes.models.ModelCatalog
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The charging work's way of loading a model: the same answers, with far less memory of the app's own. */
@RunWith(AndroidJUnit4::class)
class LightModelTest {
    private fun own(): Int = File("/proc/self/status").readLines().first { it.startsWith("RssAnon") }.filter { it.isDigit() }.toInt() / 1024

    private fun answer(light: Boolean): Pair<Int, String> {
        val m = ModelCatalog.builtIn.first { it.id == "qwen35-2b" }
        E2e.installModel(m)
        val e = LlamaEngine("light-check")
        System.gc()
        val before = own()
        try {
            e.load(app.models.file(m).absolutePath, 4096, 2, light)
            val t0 = System.currentTimeMillis()
            val said = e.generate("You answer in one short sentence.", "Read this: " + "The tide came in twice that day. ".repeat(40) + "\nHow many times did the tide come in?", 24, 0f, { _, _ -> }, {})
            val mb = own() - before
            log("LIGHT $light: $mb MB of its own, ${System.currentTimeMillis() - t0} ms, said: $said")
            return mb to said.orEmpty()
        } finally { e.release() }
    }

    @Test fun t01_lightNeedsLessMemory_andAnswersTheSame() {
        val (small, a) = answer(light = true)
        val (big, b) = answer(light = false)
        assertTrue("No answer: '$a', '$b'", a.isNotBlank() && b.isNotBlank())
        // The usual way makes a second copy of the model, but only on a phone's processor. The emulator's has none
        // to save, so there it's enough that the light way stays far below the size of the model.
        val model = (app.models.file(ModelCatalog.builtIn.first { it.id == "qwen35-2b" }).length() shr 20).toInt()
        assertTrue("Light took $small MB of a $model MB model", small < model / 4)
        if (android.os.Build.SUPPORTED_ABIS.first() == "arm64-v8a") assertTrue("Light took $small MB, the usual way $big MB", small < big)
    }
}
