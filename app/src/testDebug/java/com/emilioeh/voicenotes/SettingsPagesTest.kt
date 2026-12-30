package com.emilioeh.voicenotes

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.emilioeh.voicenotes.data.Theme
import com.emilioeh.voicenotes.listen.Block
import com.emilioeh.voicenotes.listen.ListenState
import com.emilioeh.voicenotes.listen.Read
import com.emilioeh.voicenotes.listen.Sleep
import com.emilioeh.voicenotes.ui.Screen
import com.emilioeh.voicenotes.ui.SettingsPart
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Settings and each of its pages, the themes, and the sleep timer in the player. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SettingsPagesTest : HomeStage() {
    @After fun asBefore() = app.settings.update { copy(theme = Theme.PHONE, sleepTimer = 0) }

    private fun ready(c: VoiceNotesApp, theme: Theme) {
        seed(c, link = false)
        c.settings.update { copy(theme = theme) }
        // Most of the app's own models are there, one isn't.
        (c.connections.models + c.models.byId("phonon-31m")!!).drop(1).forEach { x -> x.allFiles.forEach { File(c.models.dir(x), it).apply { parentFile?.mkdirs(); writeText("test") } } }
        c.models.rescan()
        c.reads.save(Read("tide", "", "The tide table and other quiet books", "", at(0, 9, 0), listOf(Block("Morning", heading = true)) + List(12) { Block("The tide came in twice that day, and nobody on the pier looked at the clock. ".repeat(3)) } + Block("Evening", heading = true) + Block("The lamp came on."), position = 5))
    }

    private fun whole(name: String) = captureScreenRoboImage("$PICTURES/$name.png")

    /** The list, then every page from its row, and its end. */
    private fun pages(name: String, theme: Theme = Theme.PHONE, text: Float = 1f) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        run({ ready(it, theme) }) {
            waitTag("overflow")
            tag("overflow").performClick()
            waitTag("menu-settings")
            tag("menu-settings").performClick()
            until("the list") { has("settings-look") }
            shot("$name-list")
            SettingsPart.listed.forEach { p ->
                vm.navigate(Screen.SettingsPage(p))
                until(p.title) { has("settings-title") && !has("settings-look") }
                val n = p.name.lowercase()
                shot("$name-$n")
                compose.onRoot().performTouchInput { swipeUp(startY = height * 0.85f, endY = height * 0.1f) }
                compose.mainClock.advanceTimeBy(1_500)
                if (p == SettingsPart.LOOK) tag("theme-" + theme.key).assertIsSelected()
                if (p == SettingsPart.MODELS || p == SettingsPart.ADVANCED || p == SettingsPart.RECORDING) shot("$name-$n-end")
                compose.runOnIdle { vm.back() }
                until("the list again") { has("settings-look") }
            }
            listOf(SettingsPart.PEOPLE, SettingsPart.NOTRA, SettingsPart.OTHER_MODELS).forEach { p ->
                vm.navigate(Screen.SettingsPage(p))
                until(p.title) { has("settings-title") && !has("settings-look") }
                shot("$name-${p.name.lowercase()}")
                compose.runOnIdle { vm.back() }
                until("the list again") { has("settings-look") }
            }
        }
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun foldedLight() = pages("settings-folded-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun foldedDark() = pages("settings-folded-dark")
    @Test @Config(qualifiers = "$FOLDED-notnight") fun foldedOled() = pages("settings-folded-oled", Theme.OLED)
    @Test @Config(qualifiers = "$FOLDED-night") fun bigText() = pages("settings-folded-bigtext", text = 1.5f)
    @Test @Config(qualifiers = "$OPEN-notnight") fun openLight() = pages("settings-open-light")

    /** The other pages in true black: a pick in the app wins over what the phone is on. */
    @Test @Config(qualifiers = "$FOLDED-notnight") fun oledHome() = run({ ready(it, Theme.OLED) }) {
        waitTag("recap-card")
        shot("oled-today")
        vm.navigate(Screen.Detail(vm.core.store.recordings.value.first().id))
        until("the note") { !has("recap-card") }
        shot("oled-note")
    }

    @Test @Config(qualifiers = "$FOLDED-night") fun lightWhileThePhoneIsDark() = run({ ready(it, Theme.LIGHT) }) {
        waitTag("recap-card")
        shot("light-on-dark-phone-today")
    }

    @Suppress("UNCHECKED_CAST")
    private fun reading(playing: Boolean) {
        val l = vm.core.listener
        val f = l.javaClass.getDeclaredField("_state").apply { isAccessible = true }.get(l) as MutableStateFlow<ListenState>
        f.value = f.value.copy(playing = playing, waiting = false, error = null, word = 6, level = 0.6f)
    }

    private fun player(name: String, theme: Theme = Theme.PHONE, text: Float = 1f, focus: Boolean = false) {
        if (text != 1f) RuntimeEnvironment.setFontScale(text)
        app.getSharedPreferences("listen", 0).edit().putBoolean("focus_mode", focus).commit()
        try {
            run({ ready(it, theme) }) {
                val l = vm.core.listener
                vm.navigate(Screen.Focus("tide"))
                until("the piece") { has("sleep") && l.state.value.let { it.readId == "tide" && it.sentences.isNotEmpty() } }
                until("the voice to give up") { l.state.value.error != null }
                reading(true)
                compose.mainClock.advanceTimeBy(1_000)
                shot("$name-off")
                tag("sleep").performClick()
                until("the choices") { has("sleep-15") }
                whole("$name-choices")
                tag("sleep-15").performClick()
                until("it runs") { l.sleep.value?.minutes == 15 }
                reading(false)
                l.startSleep(Sleep(15, 754_000))
                reading(true)
                compose.mainClock.advanceTimeBy(1_000)
                shot("$name-on")
                reading(false)
                tag("sleep").performClick()
                until("what's left") { has("sleep-longer") }
                whole("$name-running")
                tag("sleep-longer").performClick()
                until("5 more") { l.sleep.value?.minutes == 20 }
                tag("sleep-off").performClick()
                until("off") { l.sleep.value == null }
                // The end of the chapter, which this piece has.
                l.sleepAtChapterEnd()
                assertNull(l.sleep.value!!.minutes)
                assertTrue("time left in the chapter", l.sleep.value!!.leftMs > 0)
                l.close()
                assertEquals(null, l.sleep.value)
            }
        } finally {
            app.getSharedPreferences("listen", 0).edit().putBoolean("focus_mode", false).commit()
        }
    }

    @Test @Config(qualifiers = "$FOLDED-notnight") fun sleepLight() = player("sleep-folded-light")
    @Test @Config(qualifiers = "$FOLDED-night") fun sleepDark() = player("sleep-folded-dark")
    @Test @Config(qualifiers = "$FOLDED-night") fun sleepOled() = player("sleep-folded-oled", Theme.OLED)
    @Test @Config(qualifiers = "$FOLDED-night") fun sleepBigText() = player("sleep-folded-bigtext", text = 1.5f)
    @Test @Config(qualifiers = "$FOLDED-night") fun sleepFocus() = player("sleep-folded-focus", Theme.OLED, focus = true)
    @Test @Config(qualifiers = "$OPEN-night") fun sleepOpen() = player("sleep-open-dark")
}
