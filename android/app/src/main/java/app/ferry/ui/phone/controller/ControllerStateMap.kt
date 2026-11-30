package app.ferry.ui.phone.controller

import app.ferry.core.cast.CastClient
import app.ferry.core.model.ControlResult
import app.ferry.core.model.TvStateV2

/** What the status line says (the screen words it). */
enum class StatusKind { Connecting, Home, Video, Photos, Doc, Other, NotFound, OldTv }

/** The context card under the status line / pad (design §2, M20). */
enum class CardKind { None, Video, Photos, Doc }

/** One state of the controller, from the TV's state v2 (pure, `ControllerStateMapTest`). */
data class ControllerView(
    val status: StatusKind,
    val card: CardKind,
    /** Volume row (in the card header when a card shows); hidden when the TV has a fixed volume (`volume:null`, M13). */
    val volume: Boolean,
    /** The TV's text field (label, value) when one is focused there, else null. */
    val textField: Pair<String, String>?,
    val zoomRow: Boolean,
    /** The touch pad; hidden for an old TV (api < 2, H95). */
    val pad: Boolean,
    /** A video or slideshow plays/shows: the card moves under the status line and the pad shrinks (M20). */
    val cardOnTop: Boolean,
    /** The TV is idle on its home screen: Browse opens at once on entry (M21). */
    val idle: Boolean,
)

/** A note under the status line after a command, from the TV's answer (plan §2.4 [PO14, H95]). */
enum class AckNote { None, NotForeground, OldTv }

object ControllerStateMap {
    fun map(st: TvStateV2?, lost: Boolean = false): ControllerView {
        if (lost) return ControllerView(StatusKind.NotFound, CardKind.None, false, null, false, false, false, false)
        if (st == null) return ControllerView(StatusKind.Connecting, CardKind.None, false, null, false, false, false, false)
        if (st.api < 2) return ControllerView(StatusKind.OldTv, CardKind.None, false, null, false, pad = false, cardOnTop = false, idle = false)
        val (status, card) = when (st.screen) {
            TvStateV2.SCREEN_PLAYER, TvStateV2.SCREEN_CAST_VIDEO -> StatusKind.Video to CardKind.Video
            TvStateV2.SCREEN_VIEWER, TvStateV2.SCREEN_CAST_PHOTOS -> StatusKind.Photos to CardKind.Photos
            TvStateV2.SCREEN_DOC, TvStateV2.SCREEN_CAST_DOC -> StatusKind.Doc to CardKind.Doc
            TvStateV2.SCREEN_HOME, TvStateV2.SCREEN_PC_NOT_FOUND -> StatusKind.Home to CardKind.None
            else -> StatusKind.Other to CardKind.None
        }
        return ControllerView(
            status = status,
            card = card,
            volume = st.volume != null,
            textField = st.textField?.let { it.label to it.value },
            zoomRow = st.zoom.zoomable,
            pad = true,
            cardOnTop = card == CardKind.Video || card == CardKind.Photos,
            // On the TV's home; a screen that reports nothing (kind idle, "other") counts too (the debug loopback).
            idle = status == StatusKind.Home || (status == StatusKind.Other && st.kind == app.ferry.core.model.CastState.IDLE && st.textField == null),
        )
    }

    /** `ignored:not_foreground` → the status note; any other `ignored` → nothing (it is in the log); old TV → its message. */
    fun note(a: CastClient.Answer): AckNote = when (a) {
        is CastClient.Answer.Ignored -> if (a.why == ControlResult.NOT_FOREGROUND) AckNote.NotForeground else AckNote.None
        CastClient.Answer.OldTv -> AckNote.OldTv
        CastClient.Answer.Applied -> AckNote.None
    }
}
