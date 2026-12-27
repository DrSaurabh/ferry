package app.ferry.ui.phone.guide

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.drawscope.DrawScope
import app.ferry.R

/** Where **Try it** leads. */
enum class GuidePlace { Send, Devices, Tv, Settings }

/**
 * 2.3 Ph58 (design §10): the guide's cards in their order. [draw] is the picture at the moment 0..1 (a still for the same
 * moment is always the same); [still] = the moment that says most, shown when Android's animations are off. [place] null: the
 * first card's big button goes on to the next card, the last one's is **Done**.
 */
enum class GuideCard(
    @StringRes val title: Int, @StringRes val text: Int, val place: GuidePlace?, val still: Float,
    val draw: DrawScope.(Float) -> Unit, val minSdk: Int = 0,
) {
    Hello(R.string.guide_hello, R.string.guide_hello_text, null, 0.5f, { sceneHello(it) }),
    Pick(R.string.guide_pick, R.string.guide_pick_text, GuidePlace.Send, 0.8f, { scenePick(it) }),
    Send(R.string.guide_send, R.string.guide_send_text, GuidePlace.Send, 0.44f, { sceneSend(it) }),
    AnyDevice(R.string.guide_any, R.string.guide_any_text, GuidePlace.Send, 0.5f, { sceneAny(it) }),

    /** Deleting needs Android 11 (Ph52). */
    MakeRoom(R.string.guide_room, R.string.guide_room_text, GuidePlace.Send, 0.5f, { sceneRoom(it) }, Build.VERSION_CODES.R),
    LookInside(R.string.guide_look, R.string.guide_look_text, GuidePlace.Devices, 0.7f, { sceneLook(it) }),
    PlayOnTv(R.string.guide_play, R.string.guide_play_text, GuidePlace.Devices, 0.8f, { scenePlay(it) }),
    Remote(R.string.guide_remote, R.string.guide_remote_text, GuidePlace.Tv, 0.3f, { sceneRemote(it) }),
    Read(R.string.guide_read, R.string.guide_read_text, GuidePlace.Devices, 0.34f, { sceneRead(it) }),
    WhoSees(R.string.guide_who, R.string.guide_who_text, GuidePlace.Settings, 0.8f, { sceneWho(it) }),
    Feedback(R.string.guide_feedback, R.string.guide_feedback_text, null, 0.65f, { sceneFeedback(it) });

    companion object {
        fun of(sdk: Int = Build.VERSION.SDK_INT): List<GuideCard> = entries.filter { sdk >= it.minSdk }
    }
}

/** "If something doesn't work": a question and its answer, in the app itself (no PC, no internet). */
enum class GuideHelp(@StringRes val title: Int, @StringRes val text: Int, val minSdk: Int = 0) {
    Pc(R.string.guide_help_pc, R.string.guide_help_pc_text),
    Device(R.string.guide_help_device, R.string.guide_help_device_text),
    Tv(R.string.guide_help_tv, R.string.guide_help_tv_text),
    Stops(R.string.guide_help_stops, R.string.guide_help_stops_text),
    Video(R.string.guide_help_video, R.string.guide_help_video_text),
    Delete(R.string.guide_help_delete, R.string.guide_help_delete_text, Build.VERSION_CODES.R);

    companion object {
        fun of(sdk: Int = Build.VERSION.SDK_INT): List<GuideHelp> = entries.filter { sdk >= it.minSdk }
    }
}
