package app.ferry.ui.phone.guide

import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryIconButton
import app.ferry.ui.common.FerryListRow
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.theme.FerryTokens
import kotlinx.coroutines.launch

/** One round of a picture: it moves for four seconds and rests for one. */
private const val MOVES_MS = 4_000L
private const val ROUND_MS = 5_000L

/** What the guide shows now (tests). */
object GuideProbe {
    @Volatile var card: GuideCard? = null
    /** The moment of the visible picture, 0..1. */
    @Volatile var moment = 0f
    /** Android's setting, unless a test says otherwise. */
    @Volatile var animations: Boolean? = null
}

private fun animationsOn(): Boolean = GuideProbe.animations
    ?: (Settings.Global.getFloat(AppGraph.app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f)

/**
 * 2.3 Ph58 (design §10, mockups `phone-guide-pick`, `phone-guide-remote`): More › Guide: one card at a time: a moving picture, a title,
 * a sentence or two. It needs no PC and no internet. The card is kept for the next time; **Done** on the last one starts over.
 * [onTry] leads to the place a card is about, after the guide has closed.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GuideScreen(nav: Navigator, onTry: (GuidePlace) -> Unit) {
    val cards = remember { GuideCard.of() }
    // Not `rememberPagerState`: that one comes back with the saved state of an earlier visit, also after Done.
    val pager = remember { PagerState(cards.indexOfFirst { it.name == AppGraph.prefs.guideCard }.coerceAtLeast(0)) { cards.size } }
    val scope = rememberCoroutineScope()
    val card = cards[pager.settledPage]
    fun log(what: String) = AppGraph.event("guide", "event" to what, "card" to card.name.lowercase())
    LaunchedEffect(card) {
        AppGraph.event("guide", "event" to if (GuideProbe.card == null) "open" else "card", "card" to card.name.lowercase())
        GuideProbe.card = card
        AppGraph.prefs.guideCard = card.name
    }
    fun leave(result: String) {
        GuideProbe.card = null
        nav.pop(result)
    }
    fun close() {
        log("close")
        leave("popped")
    }
    fun go(by: Int) {
        val to = (pager.targetPage + by).coerceIn(0, cards.lastIndex)
        scope.launch { if (animationsOn()) pager.animateScrollToPage(to) else pager.scrollToPage(to) }
    }
    BackHandler { close() }
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).testTag("guide")) {
        val wide = maxWidth > maxHeight
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            PhoneTopBar(stringResource(R.string.more_guide), showBack = false, actions = {
                IconButton(onClick = onClickLogged("guide.close") { close() }, Modifier.testTag("guide-close")) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.guide_close))
                }
            })
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), pageSpacing = 16.dp, key = { cards[it].name }) { i ->
                GuidePage(cards[i], wide, guideTime(cards[i], visible = i == pager.settledPage))
            }
            val at = pager.targetPage
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FerryTokens.space12),
            ) {
                FerryIconButton(onClickLogged("guide.prev") { go(-1) }, R.drawable.ic_chevron_right, stringResource(R.string.guide_prev),
                    Modifier.graphicsLayer { rotationZ = 180f }.alpha(if (at == 0) 0.3f else 1f).testTag("guide-prev"), enabled = at > 0)
                val last = at == cards.lastIndex
                val place = cards[at].place
                FerryButton(
                    onClick = when { // tap-id: guide.done, guide.start, guide.try
                        last -> onClickLogged("guide.done") {
                            log("close")
                            leave("done")
                            AppGraph.prefs.guideCard = null
                        }
                        place == null -> onClickLogged("guide.start") { go(1) }
                        else -> onClickLogged("guide.try") {
                            log("try")
                            leave("try")
                            onTry(place)
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("guide-button"),
                ) {
                    Text(stringResource(if (last) R.string.guide_done else if (place == null) R.string.guide_start else R.string.guide_try),
                        style = MaterialTheme.typography.titleMedium)
                }
                FerryIconButton(onClickLogged("guide.next") { go(1) }, R.drawable.ic_chevron_right, stringResource(R.string.guide_next),
                    Modifier.alpha(if (last) 0.3f else 1f).testTag("guide-next"), enabled = !last)
            }
            val help: @Composable () -> Unit = {
                TextButton(onClick = onClickLogged("guide.help") { nav.push(Screen.GuideHelp) }, Modifier.testTag("guide-help")) {
                    Text(stringResource(R.string.guide_help) + " ›")
                }
            }
            if (wide) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Dots(cards.size, at)
                    help()
                }
            } else {
                Dots(cards.size, at)
                help()
            }
        }
    }
}

/** The moment of a card's picture: only the visible one moves; with Android's animations off it is a still picture. */
@Composable
private fun guideTime(card: GuideCard, visible: Boolean): State<Float> {
    val moves = remember { animationsOn() }
    val t = remember(card) { mutableFloatStateOf(if (moves) 0f else card.still) }
    LaunchedEffect(card, visible) {
        if (!visible) return@LaunchedEffect
        if (moves) {
            val start = withFrameMillis { it }
            while (true) withFrameMillis {
                t.floatValue = (((it - start) % ROUND_MS).toFloat() / MOVES_MS).coerceAtMost(1f)
                GuideProbe.moment = t.floatValue
            }
        } else {
            GuideProbe.moment = t.floatValue
        }
    }
    return t
}

/** One card. The words have as much room as they need (up to half; then they scroll), the picture takes the rest. */
@Composable
fun GuidePage(card: GuideCard, wide: Boolean, t: State<Float>) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val most = maxHeight * 0.55f
        if (wide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Picture(card, t, Modifier.weight(1f).fillMaxHeight())
                Words(card, Modifier.weight(1f))
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Picture(card, t, Modifier.weight(1f).fillMaxWidth())
                Words(card, Modifier.fillMaxWidth().heightIn(min = 132.dp, max = most))
            }
        }
    }
}

@Composable
private fun Picture(card: GuideCard, t: State<Float>, modifier: Modifier) {
    val glow = Brush.radialGradient(listOf(MaterialTheme.colorScheme.surfaceContainerHigh, FerryTokens.backgroundTvEnd))
    Canvas(
        modifier.clip(FerryTokens.shapeL).background(glow).border(1.dp, MaterialTheme.colorScheme.outlineVariant, FerryTokens.shapeL)
            .padding(FerryTokens.space12).clearAndSetSemantics { testTag = "guide-picture" },
    ) { card.draw(this, t.value) }
}

@Composable
private fun Words(card: GuideCard, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(start = 8.dp, top = 16.dp, end = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(FerryTokens.space8)) {
        Text(stringResource(card.title), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() }.testTag("guide-title"))
        Text(stringResource(card.text), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("guide-text"))
    }
}

@Composable
private fun Dots(n: Int, at: Int) {
    val says = stringResource(R.string.guide_place, at + 1, n)
    Row(
        Modifier.padding(top = 12.dp).clearAndSetSemantics { contentDescription = says; testTag = "guide-dots" },
        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until n) {
            val c = if (i == at) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
            Box(Modifier.size(if (i == at) 18.dp else 6.dp, 6.dp).background(c, CircleShape))
        }
    }
}

/** "If something doesn't work": rows that open; one at a time. */
@Composable
fun GuideHelpScreen(nav: Navigator) {
    BackHandler { nav.pop() }
    var open by rememberSaveable { mutableStateOf<GuideHelp?>(null) }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp).testTag("guide-help-screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PhoneTopBar(stringResource(R.string.guide_help_title), showBack = true)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (h in GuideHelp.of()) {
                val id = h.name.lowercase()
                FerryListRow(
                    stringResource(h.title),
                    Modifier.testTag("guide-help-$id"),
                    onClick = onClickLogged("guide.help_$id") { open = if (open == h) null else h },
                    trailing = {
                        Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.graphicsLayer { rotationZ = if (open == h) 90f else 0f })
                    },
                )
                if (open == h) {
                    Text(stringResource(h.text), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp).testTag("guide-help-text"))
                }
            }
        }
    }
}
