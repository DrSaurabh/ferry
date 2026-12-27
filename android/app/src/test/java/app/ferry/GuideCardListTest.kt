package app.ferry

import app.ferry.ui.phone.guide.GuideCard
import app.ferry.ui.phone.guide.GuideHelp
import app.ferry.ui.phone.guide.GuidePlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 2.3 Ph58 (design §10, H246): which cards the guide has, in which order, and where they lead; texts short enough for a card. */
class GuideCardListTest {
    private val texts: Map<String, String> = Regex("""<string name="(\w+)">(.*?)</string>""")
        .findAll(File(RepoFiles.root, "android/app/src/main/res/values/strings_guide.xml").readText()).associate { it.groupValues[1] to it.groupValues[2] }

    @Test fun elevenCardsAndTenBelowAndroid11() {
        assertEquals(11, GuideCard.of(34).size)
        assertEquals(GuideCard.entries.toList(), GuideCard.of(30))
        for (sdk in 25..29) assertEquals(GuideCard.entries - GuideCard.MakeRoom, GuideCard.of(sdk))
        assertEquals(6, GuideHelp.of(30).size)
        assertFalse("no delete button there, so nothing about it", GuideHelp.Delete in GuideHelp.of(29))
    }

    @Test fun everyCardButTheFirstAndTheLastLeadsSomewhere() {
        assertEquals(listOf(GuideCard.Hello, GuideCard.Feedback), GuideCard.entries.filter { it.place == null })
        assertEquals(GuidePlace.Settings, GuideCard.WhoSees.place)
        assertEquals(GuidePlace.Tv, GuideCard.Remote.place)
        for (c in GuideCard.entries) assertTrue("${c.name}: a still moment inside the picture", c.still > 0f && c.still < 1f)
    }

    @Test fun cardsNotLongTexts() {
        val cards = texts.filterKeys { it.startsWith("guide_") && it.endsWith("_text") && !it.startsWith("guide_help") }
        assertEquals(11, cards.size)
        for ((k, v) in cards) assertTrue("$k has ${v.length} letters", v.length <= 125)
        for ((k, v) in texts.filterKeys { it.startsWith("guide_help") }) assertTrue("$k has ${v.length} letters", v.length <= 280)
    }
}
