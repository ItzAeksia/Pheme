package io.github.itzaeksia.pheme.modeltest

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Uses the real screens with made-up results, and saves a picture of each to build/screens. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class ScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val clip = Clip("1", "Shop floor", "Move the blue cage to aisle four", 31f)
    private val good = Run(
        "1", "parakeet-v3", "en", clipSeconds = 31f, loadMs = 1400, workMs = 1550, peakMb = 1011, startTemp = 31f, endTemp = 32.4f,
        phrases = listOf(Phrase(1f, 3f, "Move the blue cage to aisle four.", "Move the blue cage to aisle four.".split(" ").mapIndexed { i, w -> Word(w, 1f + i / 4f) })),
    )
    private val rough = good.copy(modelId = "whisper-tiny", phrases = listOf(Phrase(1f, 3f, "Move the blue cage to I'll for", emptyList())))
    private val crashed = Run("1", "cohere", "en", failure = "The phone ran out of memory.")
    private val runs = listOf(crashed, rough, good)

    private var content by mutableStateOf<@Composable () -> Unit>({})
    private var fontScale by mutableStateOf(1f)

    private fun show(name: String, screen: @Composable () -> Unit) {
        content = screen
        for ((size, scale) in listOf("" to 1f, "-large" to 2f)) {
            fontScale = scale
            compose.waitForIdle()
            val view = compose.activity.window.decorView
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(picture)) }
            File("build/screens").mkdirs()
            File("build/screens/$name$size.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        fontScale = 1f
        compose.waitForIdle()
    }

    private fun start() = compose.setContent {
        MaterialTheme {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) { Surface { content() } }
        }
    }

    @Test
    fun `lists clips and models`() {
        start()
        show("clips") { ClipsTab(listOf(clip), runs, null, false, {}, {}, {}, {}) }
        compose.onNodeWithText("Live test").assertIsNotEnabled()
        var picked: Model? = null
        show("models") {
            ModelsTab(
                mapOf("whisper-tiny.en" to Progress.Ready, "whisper-tiny" to Progress.Downloading(0.4f, "Waiting for signal"), "whisper-base.en" to Progress.Unpacking(0.7f)),
                { if (it.id == "cohere") "May not fit" else null }, { picked = it }, {}, {}, {},
            )
        }
        compose.onAllNodesWithText("Download").onFirst().performScrollTo().performClick()
        assertEquals("whisper-base", picked!!.id)
    }

    @Test
    fun `picks models that can do the language, and tests them`() {
        start()
        var asked: Pair<List<String>, String>? = null
        val ready = listOf("whisper-tiny.en", "whisper-tiny", "cohere").map(::modelById)
        show("clip") { ClipScreen(clip, runs, ready, {}, {}, {}, {}, {}) { m, l -> asked = m.map { it.id } to l } }
        compose.onNodeWithText("Test 3 models").performScrollTo().performClick()
        assertEquals(listOf("whisper-tiny.en", "whisper-tiny", "cohere") to "en", asked)
        compose.onNodeWithText("Detect it").performScrollTo().performClick()
        compose.onNodeWithText("Test 1 model").performScrollTo().performClick()
        assertEquals(listOf("whisper-tiny") to "", asked)
    }

    @Test
    fun `shows results with the fewest mistakes first`() {
        start()
        var opened: Run? = null
        show("results") { ResultsTab(listOf(clip), runs, {}) { opened = it } }
        compose.onNodeWithText("0.0% of words wrong").performClick()
        assertEquals("parakeet-v3", opened!!.modelId)
        show("run") { RunScreen(good, clip.said) {} }
        compose.onNodeWithText("cage").assertExists()
        show("testing") { BusyScreen(Busy.Testing("Whisper Turbo", 2, 5, null, 0.45f, "Move the blue cage")) }
        show("cooling") { BusyScreen(Busy.Testing("Whisper Turbo", 2, 5, "Cooling down: 33.0°C, waiting for 32.0°C", 0f, "")) }
        show("live") { BusyScreen(Busy.Live(true, "Move the blue cage to aisle four", 0.3f)) }
    }
}
