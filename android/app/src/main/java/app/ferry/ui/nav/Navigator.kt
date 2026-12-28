package app.ferry.ui.nav

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList

/** The app's screens (Picker, Transfer, FromPc, Controller, TV player…). */
sealed interface Screen {
    object Welcome : Screen
    /** 2.2 (Ph23, N1): the More tab's root (design §2.2); the 2.1 Home screen is gone (CP216). */
    object More : Screen
    object Settings : Screen
    /** Settings › About (Ph19, A2, CP145). */
    object About : Screen
    /** 2.2 (Ph32, M1, design §6.5): More › Set up another device; the setup server runs only while it shows. */
    object SetupDevice : Screen
    /** 2.3 (Ph58, design §10): More › Guide: the cards, and "If something doesn't work" under them; without the bottom bar. */
    object Guide : Screen
    object GuideHelp : Screen
    object Transfer : Screen
    object FromPc : Screen
    /** 2.3 (Ph47, design §3.2): what other devices sent to this phone. */
    object Received : Screen
    /** 2.2 PC tab (Ph27a, design §4.1): quick links + drives + the last folder + "Saved to phone". */
    object PcRoot : Screen
    /** 2.2 PC tab: one folder; the tab's stack is the folder path (Back = up one folder). [device] (2.3) = a phone or TV; null = the PC in use. */
    data class PcFolder(val loc: app.ferry.core.fs.FsLoc, val device: app.ferry.core.device.DeviceKey? = null) : Screen
    /** 2.3 (Ph57, design §8.7): the phone's reader, over the bottom bar. */
    data class Reader(val doc: app.ferry.core.reader.DocRef) : Screen
    /** 2.3 Ph59 (D3): music or a sound of another device, or one that arrived here. */
    data class Music(val doc: app.ferry.core.reader.DocRef) : Screen
    data class Picker(val mode: app.ferry.media.PickerMode) : Screen
    /** The phone controller (Ph18, design §2, M21): the one TV screen (Browse, remote pad, what the TV shows). */
    object Controller : Screen
    object TvHome : Screen
    /**
     * The TV video player (Ph8b); [url] is absolute; [resumeKey] = `name|size|mtime` (null: no resume). Ph28a (B17):
     * [list] = the playlist it was started from (the outbox row, later the explorer folder), [index] = this video in it.
     */
    data class TvPlayer(
        val name: String, val url: String, val resumeKey: String? = null,
        val list: List<app.ferry.ui.tv.PlayItem> = emptyList(), val index: Int = 0,
    ) : Screen
    /** The TV explorer (Ph28a, X4): its folder lives in `TvExplorer.loc` (comes back the same after a player). */
    object TvExplorer : Screen
    /** TV photo viewer (paused at [start]) or slideshow (auto-advance from [start]) (Ph8b). */
    data class TvViewer(val photos: List<app.ferry.ui.tv.TvPhoto>, val start: Int, val slideshow: Boolean) : Screen
    /** TV document (Ph17b, T8): a PDF or text file; [url] absolute; [kind] = [PDF] | [TEXT]. */
    data class TvDoc(val name: String, val url: String, val kind: String) : Screen {
        /** The URL path on the PC for the Continue row (2.3 Ph56; null: not a file of the PC in use). */
        val path: String? get() = if (url.startsWith("file:") || app.ferry.ui.tv.TvLook.fromAnother(url)) null else app.ferry.player.ResumeRule.pathOf(url)

        companion object {
            const val PDF = "pdf"
            const val TEXT = "text"

            /** `.pdf` → pdf, everything else (`.txt`) → text (the PC's `file_kind`, design §4). */
            fun kindOf(name: String) = if (name.substringAfterLast('.', "").equals("pdf", ignoreCase = true)) PDF else TEXT

            /** Ph30: `.epub` → the book reader, everything else → the document screen. */
            fun isBook(name: String) = name.substringAfterLast('.', "").equals("epub", ignoreCase = true)

            /** The screen that shows the document [name] at [url] (outbox `open`, phone `open`). */
            fun of(name: String, url: String): Screen = if (isBook(name)) TvBook(name, url) else TvDoc(name, url, kindOf(name))
        }
    }
    /**
     * Ph30 (T21, design §5.5): an EPUB book on the TV. [url] absolute; the download is checked against the PC's hash
     * ([fsLoc] → `fs/hash`, [outboxId] → `outbox/<id>/hash`; [key] = the SHA-256 it must have, from the Continue row)
     * and kept as `cacheDir/books/<sha256>.epub`. [path] = the URL path on the PC for the Continue row (null: a cast).
     */
    data class TvBook(
        val name: String, val url: String, val key: String? = null, val fsLoc: app.ferry.core.fs.FsLoc? = null,
        val outboxId: Int? = null, val size: Long = -1, val mtimeMs: Long? = null, val cast: Boolean = false,
    ) : Screen {
        val path: String? get() = if (cast || app.ferry.ui.tv.TvLook.fromAnother(url)) null else app.ferry.player.ResumeRule.pathOf(url)
    }
}

/** The screen's name in the log (`screen name=`, `back screen=`, `tap … screen=`; design §7.1). */
val Screen.logName: String
    get() = when (this) {
        Screen.Welcome -> "welcome"
        Screen.More -> "more"
        Screen.Settings -> "settings"
        Screen.About -> "about"
        Screen.SetupDevice -> "setup_device"
        Screen.Guide -> "guide"
        Screen.GuideHelp -> "guide_help"
        Screen.Transfer -> "transfer"
        Screen.FromPc -> "from_pc"
        Screen.Received -> "received"
        Screen.PcRoot -> "pc"
        is Screen.PcFolder -> "pc_folder"
        is Screen.Reader -> "reader"
        is Screen.Music -> "music"
        is Screen.Picker -> "picker_" + mode.name.lowercase(java.util.Locale.US)
        Screen.Controller -> "controller"
        Screen.TvHome -> "tv_home"
        is Screen.TvPlayer -> "tv_player"
        Screen.TvExplorer -> "tv_explorer"
        is Screen.TvViewer -> if (slideshow) "tv_slideshow" else "tv_viewer"
        is Screen.TvDoc -> "tv_doc"
        is Screen.TvBook -> "tv_book"
    }

/**
 * A tiny back stack instead of navigation-compose [CP1]. Each screen installs
 * `BackHandler(enabled = stack.size > 1) { pop() }`; on the root, Back finishes the activity.
 * 2.1 (design §7.1): every new top screen is reported to [onScreen] (`screen name=`), every pop to [onBack]
 * (`back screen=<the screen left> result=popped`).
 */
class Navigator(
    start: Screen,
    private val onScreen: (String) -> Unit = {},
    private val onBack: (screen: String, result: String) -> Unit = { _, _ -> },
) {
    val stack: SnapshotStateList<Screen> = mutableStateListOf(start)
    val current: Screen get() = stack.last()

    init {
        onScreen(start.logName)
    }

    fun push(s: Screen) {
        stack.add(s)
        onScreen(s.logName)
    }

    /** [result]: `popped`, or e.g. `discarded_picks` when leaving the picker threw picks away (G5). */
    fun pop(result: String = "popped"): Boolean {
        if (stack.size <= 1) return false
        val left = stack.removeAt(stack.lastIndex)
        onBack(left.logName, result)
        onScreen(current.logName)
        return true
    }

    /** 2.2 (N1): what Back does at this stack's root (the phone's tabs: switch to Send or leave Ferry). */
    var rootBack: (result: String) -> Unit = {}

    /** A screen's Back: pops, or at the root hands over to [rootBack] (design §2.1). */
    fun back(result: String = "popped") {
        if (!pop(result)) rootBack(result)
    }

    /** Shows [s] on top, unless it is already the top screen (notification tap while it is open). */
    fun show(s: Screen) {
        if (current != s) push(s)
    }

    /** "Done" on the Transfer screen (U3, Ph14): 2.2 (N1) back down to the tab's root (`back result=done`). */
    fun home() {
        while (stack.size > 1) pop("done")
    }

    /** Back down to [s] if it is on the stack (popping what is above it), else [s] on top. */
    fun popTo(s: Screen) {
        if (s !in stack) {
            push(s)
            return
        }
        while (current != s && pop()) Unit
    }

    fun replaceAll(s: Screen) {
        stack.clear()
        stack.add(s)
        onScreen(s.logName)
    }
}
