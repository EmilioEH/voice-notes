package com.emilioeh.voicenotes.e2e

import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import java.util.regex.Pattern

/** Works Android's own folder picker, the way a person does. Built into the older app's tests too. */
object FolderPicker {
    private val d get() = E2e.device
    private fun words(re: String): BySelector = By.text(Pattern.compile(re, Pattern.CASE_INSENSITIVE))
    private fun find(s: BySelector): UiObject2? = runCatching { d.findObject(s) }.getOrNull()

    private fun tap(s: BySelector, what: String, timeoutMs: Long = 20_000) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val o = find(s)
            if (o != null && runCatching { o.click() }.isSuccess) { E2e.log("picker: tapped $what"); return }
            Thread.sleep(400)
        }
        E2e.shot("zz-picker-$what")
        val f = java.io.ByteArrayOutputStream().also { d.dumpWindowHierarchy(it) }.toString()
        Regex("text=\"([^\"]+)\"|content-desc=\"([^\"]+)\"").findAll(f).map { it.value }.distinct().chunked(12).forEach { E2e.log("picker shows: $it") }
        throw AssertionError("The picker didn't show $what")
    }

    /** Picks [folder], which sits at the top of the phone's storage. */
    fun pick(folder: String) {
        Thread.sleep(3_000)
        val row = By.text(folder)
        if (find(row) == null) {
            runCatching { UiScrollable(UiSelector().scrollable(true)).scrollTextIntoView(folder) }
        }
        if (find(row) == null) {
            tap(By.desc(Pattern.compile("show roots|open navigation.*", Pattern.CASE_INSENSITIVE)), "the side list")
            Thread.sleep(1_000)
            tap(words(".*(sdk_|internal storage|emulator|android sdk).*"), "the phone's storage")
            Thread.sleep(1_500)
            runCatching { UiScrollable(UiSelector().scrollable(true)).scrollTextIntoView(folder) }
        }
        tap(row, folder)
        Thread.sleep(1_500)
        tap(words("use this folder"), "use this folder")
        tap(words("allow"), "allow")
        Thread.sleep(1_000)
    }
}
