package app.ferry

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.probe.Shots
import app.ferry.ui.phone.guide.GuideCard
import app.ferry.ui.phone.guide.GuidePage
import app.ferry.ui.theme.FerryTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3 Ph58 (F1, design §10): every card of the guide drawn at three fixed moments: a picture each time and never the same one, the
 * same moment always the same; with Android's largest letters no word of title or text is cut off.
 */
@RunWith(AndroidJUnit4::class)
class GuideCardsTest {
    @get:Rule val compose = createComposeRule()
    private var card by mutableStateOf(GuideCard.Hello)
    private val moment = mutableFloatStateOf(0f)
    private var letters by mutableStateOf(1f)

    private fun picture(t: Float): IntArray {
        moment.floatValue = t
        compose.waitForIdle()
        val m = compose.onNodeWithTag("guide-picture").captureToImage().toPixelMap()
        return m.buffer.copyOf()
    }

    private fun show() = compose.setContent {
        FerryTheme {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, letters)) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { GuidePage(card, wide = false, moment) }
            }
        }
    }

    @Test
    fun threeMomentsOfEveryCard() {
        show()
        for (c in GuideCard.of()) {
            card = c
            val three = listOf(0.15f, 0.45f, 0.9f).map { picture(it) }
            for (p in three) assertTrue("${c.name}: a picture, not an empty box", p.toSet().size > 50)
            for ((a, b) in listOf(0 to 1, 1 to 2, 0 to 2)) assertFalse("${c.name}: moments $a and $b look the same", three[a].contentEquals(three[b]))
            assertTrue("${c.name}: the same moment, the same picture", picture(0.45f).contentEquals(three[1]))
            picture(c.still)
            Shots.take("guide-" + c.name.lowercase())
        }
    }

    @Test
    fun noWordIsCutAtTheLargestLetters() {
        show()
        letters = 2f
        for (c in GuideCard.of()) {
            card = c
            for (tag in listOf("guide-title", "guide-text")) {
                compose.waitForIdle()
                val node = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
                val out = mutableListOf<TextLayoutResult>()
                val n = node.fetchSemanticsNode()
                n.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
                assertFalse("${c.name} $tag is cut", out.single().hasVisualOverflow)
                // scrolled to, all of it is inside what is shown
                assertEquals("${c.name} $tag: its height on the screen", n.size.height.toFloat(), n.boundsInRoot.height, 1f)
            }
            if (c == GuideCard.Remote) Shots.take("guide-largest-letters")
        }
    }
}
