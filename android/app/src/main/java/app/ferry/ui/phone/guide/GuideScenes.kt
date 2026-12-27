package app.ferry.ui.phone.guide

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import app.ferry.ui.theme.FerryTokens

/*
 * 2.3 Ph58 (design §10): the eleven pictures, each a function of the moment t (0..1 of four seconds). They show only what Ferry
 * does: nothing leaves another device, nothing is deleted without a tap.
 */

/** Three columns of tiles in [r], from its top. */
private fun grid(r: Rect, n: Int, gap: Float = 5f, columns: Int = 3): Rect {
    val s = (r.width - gap * (columns - 1)) / columns
    return rect(r.left + (n % columns) * (s + gap), r.top + (n / columns) * (s + gap), s, s)
}

internal fun DrawScope.sceneHello(t: Float) = scene {
    val a = Offset(80f, 330f)
    val b = Offset(268f, 318f)
    val c = Offset(180f, 100f)
    way(a, b, seg(t, .05f, .3f))
    way(b, c, seg(t, .36f, .62f), violet)
    way(a, c)
    val phone = phone(rect(34f, 245f, 92f, 165f))
    for (i in 0..5) photo(grid(phone, i, 4f, 2), i)
    val pc = pc(rect(198f, 262f, 140f, 96f))
    folder(rect(pc.left + 8, pc.top + 10, 34f, 28f))
    val tv = tv(rect(82f, 40f, 196f, 116f))
    // a photo to the PC, a film from the PC to the TV, a page from the PC to the phone
    if (t < .3f) photo(around(fly(a, b, seg(t, .05f, .3f)), 40f, 40f), 4, seg(t, 0f, .05f))
    photo(rect(pc.left + 52, pc.top + 10, 30f, 30f), 4, seg(t, .28f, .32f))
    tick(pc.at(.78f, .24f), 9f, seg(t, .3f, .36f), FerryTokens.success)
    if (t in .36f..<.62f) around(fly(b, c, seg(t, .36f, .62f)), 56f, 36f).let {
        photo(it, 3)
        play(it.center, 9f)
    }
    val on = seg(t, .6f, .66f)
    photo(tv, 3, on)
    if (on > 0f) play(tv.center, 20f * on)
    if (t in .7f..<.94f) page(around(fly(b, a, seg(t, .7f, .94f)), 32f, 42f))
    page(rect(phone.right - 30, phone.bottom - 38, 28f, 36f), alpha = seg(t, .93f, .97f))
    tick(phone.at(.74f, .66f), 9f, seg(t, .94f, 1f), FerryTokens.success)
}

internal fun DrawScope.scenePick(t: Float) = scene {
    val s = phone(rect(80f, 20f, 200f, 400f))
    val first = grid(s, 3).center
    val end = grid(s, 5).center
    val last = grid(s, 7).center
    val along = seg(t, .26f, .5f)
    val down = seg(t, .52f, .74f)
    // everything between the first photo and the finger is picked
    val upTo = if (t < .16f) 2 else if (down > .5f) 7 else if (down > .1f) 6 else 3 + (along * 2 + .4f).toInt()
    for (i in 0..11) tile(grid(s, i), i, if (i in 3..upTo) 1f else 0f)
    val at = if (t < .52f) Offset(mix(first.x, end.x, along), first.y) else Offset(mix(end.x, last.x, down), mix(end.y, last.y, down))
    finger(at, seg(t, .06f, .14f) * (1 - seg(t, .84f, .9f)), seg(t, 0f, .06f) * (1 - seg(t, .9f, .98f)))
}

internal fun DrawScope.sceneSend(t: Float) = scene {
    val pc = pc(rect(90f, 24f, 180f, 116f))
    val r = rect(112f, 186f, 136f, 236f)
    val s = phone(r)
    for (i in 0..5) tile(grid(s, i), i + 3, 1f)
    val button = Rect(s.left + 6, s.bottom - 34, s.right - 6, s.bottom - 6)
    pill(button, pulse(t, .08f, .22f))
    finger(button.center, pulse(t, .06f, .22f), 1 - seg(t, .2f, .26f))
    // the screen goes off, the send goes on
    fill(r.deflate(3f), Color.Black, 15f, .88f * seg(t, .4f, .5f))
    way(Offset(180f, 182f), Offset(180f, 160f), seg(t, .25f, .3f))
    for (i in 0..2) {
        val from = .26f + i * .2f
        val place = rect(pc.left + 8 + i * 51, pc.top + 26, 44f, 44f)
        if (t in from..<from + .18f) photo(mix(around(Offset(180f, 200f), 40f, 40f), place, seg(t, from, from + .18f)), i + 3)
        photo(place, i + 3, if (t >= from + .18f) 1f else 0f)
        tick(Offset(place.right - 6, place.bottom - 4), 10f, seg(t, from + .2f, from + .26f), FerryTokens.success)
    }
}

internal fun DrawScope.sceneAny(t: Float) = scene {
    val from = Offset(180f, 262f)
    val targets = listOf(rect(14f, 78f, 108f, 74f), rect(148f, 40f, 64f, 112f), rect(236f, 78f, 112f, 68f))
    val phase = (t * 3).toInt().coerceAtMost(2)
    val p = (t * 3 - phase).coerceAtMost(1f)
    targets.forEachIndexed { i, r ->
        val lit = if (i == phase) seg(p, .1f, .25f) else 0f
        way(from, Offset(r.center.x, r.bottom + 26), if (i == phase) seg(p, .2f, .6f) else 0f, if (i == 2) violet else cyan)
        if (lit > 0f) fill(r.inflate(12f), if (i == 2) violet else cyan, 18f, .16f * lit)
    }
    val pc = pc(targets[0])
    folder(around(pc.center, 44f, 36f))
    val other = phone(targets[1], mine = false)
    val tv = tv(targets[2])
    val places = listOf(around(pc.at(.5f, .56f), 28f, 22f), around(other.center, 40f, 40f), around(tv.center, 58f, 40f))
    for (i in 0..2) photo(places[i], 4, if (i < phase || i == phase && p > .72f) 1f else 0f)
    val s = phone(rect(112f, 238f, 136f, 186f))
    // "To: …" at the top, with the device it goes to
    val to = Rect(s.left, s.top, s.right, s.top + 26)
    fill(to, raised, 13f)
    fill(Rect(to.left + 10, to.center.y - 3, to.left + 28, to.center.y + 3), grey, 3f)
    fill(Rect(to.left + 34, to.center.y - 3, to.left + 34 + listOf(52f, 40f, 30f)[phase], to.center.y + 3), if (phase == 2) violet else cyan, 3f)
    val rest = Rect(s.left, to.bottom + 8, s.right, s.bottom)
    for (i in 0..5) tile(grid(rest, i), i + 3, if (i == 1) 1f else 0f)
    if (p > .3f && p < .72f) photo(mix(grid(rest, 1), places[phase], seg(p, .3f, .72f)), 4)
}

internal fun DrawScope.sceneRoom(t: Float) = scene {
    val s = phone(rect(96f, 14f, 168f, 290f))
    val bin = Offset(180f, 380f)
    val button = Rect(s.left + 6, s.bottom - 34, s.right - 6, s.bottom - 6)
    pill(button, pulse(t, .1f, .24f), FerryTokens.success)
    for (i in 0..8) {
        val r = grid(s, i)
        val sent = i != 2 && i != 6 // two weren't sent: they stay
        val go = if (sent) seg(t, .28f + i * .035f, .5f + i * .035f) else 0f
        if (go >= 1f) continue
        val to = around(fly(r.center, bin, go, 0f), mix(r.width, 12f, go), mix(r.width, 12f, go))
        photo(to, i)
        if (sent && go < .3f) tick(Offset(to.right - 8, to.bottom - 8), 9f, 1f, FerryTokens.success)
    }
    finger(button.center, pulse(t, .08f, .24f), 1 - seg(t, .22f, .28f))
    // the phone's trash: a lid that opens while something falls in
    val open = seg(t, .26f, .32f) * (1 - seg(t, .84f, .9f))
    val w = 30f
    val body = Path().apply {
        moveTo(bin.x - w, bin.y - 14)
        lineTo(bin.x + w, bin.y - 14)
        lineTo(bin.x + w - 7, bin.y + 42)
        lineTo(bin.x - w + 7, bin.y + 42)
        close()
    }
    drawPath(body, raised)
    drawPath(body, grey, style = Stroke(4f, join = StrokeJoin.Round))
    for (k in -1..1) drawLine(grey, Offset(bin.x + k * 14, bin.y), Offset(bin.x + k * 12, bin.y + 30), 3f, StrokeCap.Round)
    drawLine(grey, Offset(bin.x - w - 6, bin.y - 22), Offset(bin.x + (w + 6) * mix(1f, .8f, open), bin.y - 22 - 30 * open), 5f, StrokeCap.Round)
}

internal fun DrawScope.sceneLook(t: Float) = scene {
    val pc = pc(rect(76f, 20f, 208f, 126f))
    val s = phone(rect(112f, 194f, 136f, 230f))
    val open = seg(t, .2f, .3f)
    for (i in 0..2) {
        folder(rect(pc.left + 14 + i * 60, pc.top + 14, 46f, 38f), alpha = if (i == 1) 1f else mix(1f, .45f, open))
        val row = rect(s.left, s.top + 6 + i * 40, s.width, 32f)
        fill(row, raised, 7f, 1 - open)
        folder(rect(row.left + 7, row.top + 6, 24f, 19f), alpha = 1 - open)
        fill(rect(row.left + 40, row.center.y - 3, 46f, 6f), grey, 3f, 1 - open)
    }
    // the open folder: the same files there and here
    for (i in 0..3) {
        photo(rect(pc.left + 12 + i * 44, pc.top + 66, 36f, 36f), i + 4, open)
        photo(grid(s, i, 6f, 2), i + 4, open)
    }
    val from = rect(pc.left + 12 + 44, pc.top + 66, 36f, 36f)
    val go = seg(t, .52f, .78f)
    if (t in .52f..<.8f) photo(mix(from, grid(s, 1, 6f, 2), go), 5) // a copy: the file itself stays where it is
    tick(grid(s, 1, 6f, 2).let { Offset(it.right - 12, it.bottom - 12) }, 12f, seg(t, .78f, .84f), FerryTokens.success)
    val first = rect(s.left, s.top + 46, s.width, 32f).center
    val second = grid(s, 1, 6f, 2).center
    val move = seg(t, .3f, .4f)
    finger(Offset(mix(first.x, second.x, move), mix(first.y, second.y, move)), pulse(t, .1f, .22f) + pulse(t, .42f, .54f), 1 - seg(t, .54f, .6f))
}

internal fun DrawScope.scenePlay(t: Float) = scene {
    val tv = tv(rect(48f, 26f, 264f, 160f))
    val s = phone(rect(112f, 232f, 136f, 192f))
    val film = rect(s.left, s.top + 4, s.width, 74f)
    photo(film, 7)
    play(film.center, 16f)
    val button = Rect(s.left + 4, film.bottom + 24, s.right - 4, film.bottom + 54)
    pill(button, pulse(t, .1f, .24f))
    finger(button.center, pulse(t, .08f, .24f), 1 - seg(t, .24f, .3f))
    way(Offset(180f, 228f), Offset(180f, 206f), seg(t, .22f, .3f), violet)
    val on = seg(t, .28f, .42f)
    if (t in .22f..<.42f) photo(mix(film, tv, on), 7)
    if (t >= .42f) {
        photo(tv, 7)
        // it plays: the sun of the film wanders, the bar grows
        val run = ((t - .42f) / .58f).coerceIn(0f, 1f)
        drawCircle(FerryTokens.warning, 12f, tv.at(.2f + .6f * run, .34f - .12f * pulse(run, 0f, 1f)))
        val bar = Rect(tv.left + 14, tv.bottom - 16, tv.right - 14, tv.bottom - 10)
        fill(bar, Color.Black, 3f, .5f)
        fill(Rect(bar.left, bar.top, mix(bar.left + 6, bar.right, run), bar.bottom), cyan, 3f)
    }
}

internal fun DrawScope.sceneRemote(t: Float) = scene {
    val tv = tv(rect(58f, 26f, 244f, 146f))
    val focus = seg(t, .16f, .28f) + seg(t, .44f, .56f) // 0 → 1 → 2
    val opened = seg(t, .78f, .92f)
    val tiles = (0..2).map { rect(tv.left + 6 + it * 74, tv.top + 36, 66f, 52f) }
    tiles.forEachIndexed { i, r -> photo(r, listOf(3, 4, 5)[i]) }
    val i = focus.toInt().coerceAtMost(1)
    val ring = mix(tiles[i], tiles[i + 1], focus - i).inflate(5f)
    edge(ring, cyan, 9f, 4f, 1 - opened)
    if (opened > 0f) photo(mix(tiles[2], tv, opened), 5)
    val s = phone(rect(104f, 208f, 152f, 216f))
    val pad = Rect(s.left, s.top + 4, s.right, s.top + 146)
    fill(pad, raised, 16f)
    fill(rect(s.center.x - 28, pad.bottom + 16, 56f, 8f), raised, 4f)
    // two swipes to the right, then a tap in the middle
    val swipe = if (t < .36f) seg(t, .1f, .28f) else seg(t, .38f, .56f)
    val tap = t >= .62f
    val x = if (tap) .5f else mix(.24f, .8f, swipe)
    val at = pad.at(x, .5f)
    if (!tap && swipe > 0f) drawLine(cyan, pad.at(.24f, .5f), at, 6f, StrokeCap.Round, alpha = .45f)
    val down = if (tap) pulse(t, .7f, .82f) else if (swipe > 0f && swipe < 1f) 1f else .3f
    finger(at, down, if (tap) 1 - seg(t, .86f, .94f) else 1f)
}

internal fun DrawScope.sceneRead(t: Float) = scene {
    val s = phone(rect(110f, 14f, 140f, 226f))
    // a tap on the right side, and the page slides
    val turn = seg(t, .22f, .42f)
    within(s) {
        page(Rect(s.left - turn * (s.width + 8), s.top, s.right - turn * (s.width + 8), s.bottom), seed = 0)
        page(Rect(s.left + (1 - turn) * (s.width + 8), s.top, s.right + (1 - turn) * (s.width + 8), s.bottom), seed = 2)
    }
    finger(s.at(.84f, .55f), pulse(t, .1f, .22f), 1 - seg(t, .24f, .32f))
    val tv = tv(rect(70f, 278f, 220f, 132f))
    // the same book on the TV, its letters made larger
    page(tv, size = mix(1f, 1.9f, seg(t, .62f, .74f)), seed = 2)
    val bar = seg(t, .5f, .56f) * (1 - seg(t, .84f, .9f))
    if (bar > 0f) {
        val b = Rect(tv.center.x - 46, tv.bottom - 32, tv.center.x + 46, tv.bottom - 8)
        fill(b, FerryTokens.surfaceContainer, 12f, bar)
        // A− and A+: the plus has the light
        edge(Rect(b.right - 32, b.top + 3, b.right - 8, b.bottom - 3), cyan, 8f, 3f, bar)
        for (k in listOf(b.left + 20, b.right - 20)) drawLine(grey, Offset(k - 6, b.center.y), Offset(k + 6, b.center.y), 3f, StrokeCap.Round, alpha = bar)
        drawLine(grey, Offset(b.right - 20, b.center.y - 6), Offset(b.right - 20, b.center.y + 6), 3f, StrokeCap.Round, alpha = bar)
    }
}

internal fun DrawScope.sceneWho(t: Float) = scene {
    // the home and its Wi-Fi
    val home = Path().apply {
        moveTo(180f, 16f)
        lineTo(346f, 128f)
        lineTo(346f, 420f)
        lineTo(14f, 420f)
        lineTo(14f, 128f)
        close()
    }
    drawPath(home, cyan, alpha = .05f)
    drawPath(home, cyan, style = Stroke(4f, join = StrokeJoin.Round), alpha = .5f)
    val wave = Offset(180f, 116f)
    for (k in 1..3) {
        val on = pulse((t * 2) % 1f, .1f * k, .1f * k + .5f)
        drawArc(cyan, 225f, 90f, false, Offset(wave.x - k * 17, wave.y - k * 17), androidx.compose.ui.geometry.Size(k * 34f, k * 34f),
            style = Stroke(5f, cap = StrokeCap.Round), alpha = .3f + .7f * on)
    }
    drawCircle(cyan, 5f, wave)
    val s = phone(rect(124f, 150f, 112f, 190f))
    for (i in 0..5) photo(grid(s, i, 5f, 2), i)
    val other = phone(rect(32f, 268f, 62f, 110f), mine = false)
    val tv = tv(rect(256f, 290f, 82f, 58f))
    val look = seg(t, .2f, .32f)
    way(Offset(98f, 320f), Offset(120f, 300f), look, FerryTokens.warning)
    way(Offset(252f, 318f), Offset(240f, 300f), look, FerryTokens.warning)
    eye(Offset(63f, 240f), 46f, look)
    eye(Offset(297f, 262f), 46f, look)
    // they see the photos; the phone keeps them
    val seen = seg(t, .4f, .55f)
    photo(around(other.center, 38f, 38f), 1, seen)
    photo(tv, 2, seen)
}

internal fun DrawScope.sceneFeedback(t: Float) = scene {
    val s = phone(rect(104f, 130f, 152f, 292f))
    for (i in 0..3) {
        val row = rect(s.left, s.top + 6 + i * 52, s.width, 42f)
        fill(row, raised, 10f)
        if (i == 0) edge(row, cyan, 10f, 3f, .4f + .6f * pulse(t, .1f, .3f))
        drawCircle(if (i == 0) cyan else grey, 7f, Offset(row.left + 18, row.center.y))
        fill(rect(row.left + 36, row.center.y - 3, listOf(62f, 46f, 54f, 40f)[i], 6f), if (i == 0) cyan else grey, 3f)
    }
    finger(Offset(s.center.x + 24, s.top + 27), pulse(t, .1f, .26f), 1 - seg(t, .3f, .36f))
    // what you say goes along: something odd (!) or an idea (a lamp)
    val up = seg(t, .3f, .44f)
    if (up > 0f) {
        val b = around(Offset(180f, mix(150f, 70f, up)), 196f * up, 92f * up)
        fill(b, FerryTokens.surfaceContainerHigh, 24f * up)
        edge(b, cyan, 24f * up)
        val tail = Path().apply {
            moveTo(b.center.x - 14, b.bottom + 1)
            lineTo(b.center.x + 14, b.bottom + 1)
            lineTo(b.center.x, b.bottom + 20 * up)
            close()
        }
        drawPath(tail, cyan)
    }
    val odd = seg(t, .44f, .52f)
    if (odd > 0f) {
        drawLine(FerryTokens.warning, Offset(134f, 44f), Offset(134f, 44f + 32 * odd), 9f, StrokeCap.Round)
        drawCircle(FerryTokens.warning, 5.5f * odd, Offset(134f, 94f))
    }
    val idea = seg(t, .54f, .62f)
    if (idea > 0f) {
        drawCircle(FerryTokens.warning, 20f * idea, Offset(222f, 62f))
        fill(around(Offset(222f, 87f), 18f * idea, 9f), grey, 3f)
        for (k in -1..1) drawLine(FerryTokens.warning, Offset(222f + k * 26, 46f - (1 - k * k) * 14), Offset(222f + k * 32, 41f - (1 - k * k) * 17), 3f, StrokeCap.Round, alpha = idea)
    }
}
