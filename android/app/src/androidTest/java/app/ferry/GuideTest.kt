package app.ferry

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.SetupStep
import app.ferry.ui.phone.guide.GuideCard
import app.ferry.ui.phone.guide.GuidePlace
import app.ferry.ui.phone.guide.GuideProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3 Ph58 (F1, design §10): More › Guide without a PC or Wi-Fi: arrows and swipes, the kept card, **Try it** leads where the card says,
 * Done, "If something doesn't work", still pictures when Android's animations are off, and the end of the first setup.
 */
@RunWith(AndroidJUnit4::class)
class GuideTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device

    @After fun reset() {
        GuideProbe.animations = null
        GuideProbe.card = null
    }

    private fun text(id: Int) = ctx.getString(id)
    private fun press(id: Int, done: () -> Boolean) = SendHelpers.tapUntil(text(id), By.text(text(id)), UiSelector().text(text(id)), done)
    private fun pressDesc(id: Int, done: () -> Boolean) = SendHelpers.tapUntil(text(id), By.desc(text(id)), UiSelector().description(text(id)), done)
    private fun waitCard(c: GuideCard) = SendHelpers.waitUntil("card ${c.name}", 10_000) { GuideProbe.card == c }

    private fun offline(sc: ActivityScenario<MainActivity>) {
        PhoneNav.waitSend(sc)
        Probe.instrumentation.runOnMainSync { AppGraph.connection.showForTest(ConnectionState.NoWifi) }
    }

    private fun openGuide(sc: ActivityScenario<MainActivity>, c: GuideCard) {
        AppGraph.prefs.guideCard = c.name
        sc.onActivity { a ->
            a.tabs!!.select(Tab.More, from = "test")
            a.nav!!.push(Screen.Guide)
        }
        waitCard(c)
        SendHelpers.settle()
    }

    @Test
    fun cardByCard() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        GuideProbe.animations = false
        LaunchHelpers.launch().use { sc ->
            offline(sc)
            PhoneNav.select(sc, Tab.More)
            press(R.string.more_guide) { PhoneNav.screen(sc) == Screen.Guide }
            waitCard(GuideCard.Hello)
            var bar = true
            sc.onActivity { bar = it.tabs!!.barVisible }
            assertFalse("over the bottom bar", bar)
            SendHelpers.waitText(text(R.string.guide_hello_text))
            press(R.string.guide_start) { GuideProbe.card == GuideCard.Pick }
            SendHelpers.settle()
            Shots.take("guide-screen-pick") // against the mockup phone-guide-pick
            assertEquals("a still picture", GuideCard.Pick.still, GuideProbe.moment, 0f)
            Thread.sleep(1_200)
            assertEquals("it stays still", GuideCard.Pick.still, GuideProbe.moment, 0f)

            val y = d.displayHeight / 3
            d.swipe(d.displayWidth * 4 / 5, y, d.displayWidth / 5, y, 15)
            waitCard(GuideCard.Send)
            pressDesc(R.string.guide_prev) { GuideProbe.card == GuideCard.Pick }
            pressDesc(R.string.guide_next) { GuideProbe.card == GuideCard.Send }

            // ---- closed and opened: the same card; now with animations: only then it moves
            d.pressBack()
            PhoneNav.waitScreen(sc, Screen.More, "Back from the guide → More")
            GuideProbe.animations = true
            press(R.string.more_guide) { PhoneNav.screen(sc) == Screen.Guide }
            waitCard(GuideCard.Send)
            SendHelpers.waitUntil("the picture moves", 10_000) { GuideProbe.moment in 0.2f..0.4f }
            SendHelpers.waitUntil("and goes on", 10_000) { GuideProbe.moment in 0.6f..0.8f }
            GuideProbe.animations = false

            // ---- If something doesn't work: rows that open, without a PC
            val help = text(R.string.guide_help) + " ›"
            SendHelpers.tapUntil(help, By.text(help), UiSelector().text(help)) { PhoneNav.screen(sc) == Screen.GuideHelp }
            press(R.string.guide_help_stops) { SendHelpers.hasFresh(By.text(text(R.string.guide_help_stops_text))) }
            SendHelpers.settle()
            Shots.take("guide-help")
            d.pressBack()
            PhoneNav.waitScreen(sc, Screen.Guide, "Back from the help → the same card")
            waitCard(GuideCard.Send)
            pressDesc(R.string.guide_close) { PhoneNav.screen(sc) == Screen.More }

            // ---- the last card: Done, and the next time from the start
            openGuide(sc, GuideCard.Feedback)
            press(R.string.guide_done) { PhoneNav.screen(sc) == Screen.More }
            assertNull(AppGraph.prefs.guideCard)
            press(R.string.more_guide) { PhoneNav.screen(sc) == Screen.Guide }
            waitCard(GuideCard.Hello)
            d.setOrientationLeft()
            try {
                SendHelpers.waitUntil("turned", 15_000) { d.displayWidth > d.displayHeight }
                SendHelpers.settle()
                SendHelpers.waitText(text(R.string.guide_hello_text))
                Shots.take("guide-landscape")
            } finally {
                d.setOrientationNatural()
                d.unfreezeRotation()
            }
            for (e in listOf("open card=hello", "card card=pick", "close card=send", "open card=send", "close card=feedback")) {
                assertTrue("logged: guide event=$e", SendHelpers.logged("guide event=$e"))
            }
        }
    }

    @Test
    fun tryItLeadsToThePlace() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            offline(sc)
            for (c in GuideCard.of().filter { it.place != null }) {
                val want = when (c.place!!) {
                    GuidePlace.Send -> PhoneNav.sendRoot
                    GuidePlace.Devices -> Screen.PcRoot
                    GuidePlace.Tv -> Screen.Controller
                    GuidePlace.Settings -> Screen.Settings
                }
                openGuide(sc, c)
                press(R.string.guide_try) { PhoneNav.screen(sc) == want }
                assertTrue(SendHelpers.logged("guide event=try card=${c.name.lowercase()}"))
                sc.onActivity { a -> assertFalse("the guide has closed", Tab.entries.any { Screen.Guide in a.tabs!!.navFor(it).stack }) }
                assertEquals("kept for the next time", c.name, AppGraph.prefs.guideCard)
                Probe.record("guide_try", "${c.name} → $want")
            }
        }
    }

    /** The first setup ends with "See what Ferry can do" (SetupFlowTest) and "Later": straight to the Send tab. */
    @Test
    fun laterAfterTheFirstSetup() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        AppGraph.prefs.firstSetupStep = SetupStep.Name.logName
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitText(text(R.string.setup_guide))
            press(R.string.setup_later) { AppGraph.prefs.welcomeDone }
            PhoneNav.waitSend(sc, "Later → the Send tab")
            assertNull(GuideProbe.card)
        }
    }
}
