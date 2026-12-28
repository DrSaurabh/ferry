package app.ferry.ui.phone

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.media.PickerMode
import app.ferry.net.UpdateState
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.logName
import app.ferry.ui.nav.Screen
import app.ferry.ui.nav.Tab
import app.ferry.ui.nav.TabNavigator
import app.ferry.ui.phone.guide.GuidePlace
import app.ferry.ui.phone.more.MoreScreen
import app.ferry.ui.phone.send.SendToViewModel
import app.ferry.ui.tv.CastSinkImpl
import app.ferry.ui.tv.TvCastScreen

/**
 * Phone layout root (2.2 N1, design §2.1): the current tab's top screen above the bottom bar Send · PC · TV · More.
 * Each tab keeps its stack ([TabNavigator]) and its screens' saved state ([rememberSaveableStateHolder]: grid scroll,
 * typed text), so switching tabs never loses place. Welcome, Transfer and the preview overlay (Ph24a, [TabNavigator.layer]) hide the bar.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun PhoneRoot(tabs: TabNavigator, onLeave: () -> Unit) {
    val ctx = LocalContext.current
    val castVm: CastViewModel = viewModel() // shared by the controller, Browse and the cast pickers
    // 2.3 Ph50 (design §1.5): a chosen phone or TV goes when Ferry was away for long, whatever tab is shown
    val sendTo: SendToViewModel = viewModel()
    val look: app.ferry.ui.phone.pc.LookViewModel = viewModel()
    val folders: app.ferry.ui.phone.pc.PcFolderStates = viewModel()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { SystemClock.elapsedRealtime().let { sendTo.left(it); look.left(it) } }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { SystemClock.elapsedRealtime().let { sendTo.back(it); look.back(it, folders.picking) } }
    tabs.onLeave = onLeave
    // Back at a tab root (the screens' own handlers pop inside a tab): other tab → Send; Send root → leave Ferry.
    // Registered before the screens' handlers, so a screen that handles Back itself wins.
    BackHandler { tabs.back() }
    val saved = rememberSaveableStateHolder()
    val tab = tabs.current
    val nav = tabs.nav
    Surface(Modifier.fillMaxSize().testTag("phone-root"), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            // With the bar shown, the bar takes the system navigation inset; the screens' safeDrawing padding skips it.
            val notices by AppGraph.share.notices.collectAsState()
            val receiveBar = notices.isNotEmpty() && tabs.layer != tab && nav.current != Screen.Welcome
            val content = if (tabs.barVisible || receiveBar) Modifier.consumeWindowInsets(NavigationBarDefaults.windowInsets) else Modifier
            Box(Modifier.weight(1f).fillMaxWidth().then(content)) {
                val s = nav.current
                // One saved-state slot per tab and stack depth (a screen keeps its scroll when it is shown again).
                key(tab, nav.stack.size) {
                    saved.SaveableStateProvider("${tab.name}/${nav.stack.size}/${s.logName}") {
                        TabScreen(tabs, nav, s, castVm, sendTo, ctx)
                    }
                }
                app.ferry.ui.phone.controller.TooLargeDialog(castVm) // U7, over the picker
                app.ferry.ui.phone.controller.ReplaceDialog(castVm) // B7 (CO204)
                if (AppGraph.castReceiverOn) LoopbackTv()
            }
            if (receiveBar) ReceiveBar(notices, atBottom = !tabs.barVisible, onShow = { nav.show(Screen.Received) })
            if (tabs.barVisible) BottomBar(tabs)
        }
    }
}

/** Ph35: [p] goes to the TV tab's controller, which hands it to the TV and stays as its remote. */
private fun toTv(tabs: TabNavigator, castVm: CastViewModel, p: TvPending) {
    castVm.pending.value = p
    tabs.setLayer(tabs.current, false)
    tabs.select(Tab.Tv)
    tabs.nav.popTo(Screen.Controller)
}

/** 2.3 Ph58: **Try it** in the guide: the first screen of the tab the card is about, or Settings. */
private fun tryIt(tabs: TabNavigator, place: GuidePlace) {
    val tab = when (place) {
        GuidePlace.Send -> Tab.Send
        GuidePlace.Devices -> Tab.Pc
        GuidePlace.Tv -> Tab.Tv
        GuidePlace.Settings -> Tab.More
    }
    if (tabs.current != tab) tabs.select(tab, from = "guide")
    tabs.select(tab) // once more: down to its first screen
    if (place == GuidePlace.Settings) tabs.nav.show(Screen.Settings)
}

@Composable
private fun TabScreen(tabs: TabNavigator, nav: Navigator, s: Screen, castVm: CastViewModel, sendTo: SendToViewModel, ctx: android.content.Context) {
    when (s) {
        Screen.Welcome -> WelcomeScreen(onDone = { guide ->
            tabs.welcomeDone()
            (ctx as? app.ferry.MainActivity)?.startSharing()
            if (guide) tabs.nav.push(Screen.Guide) // Back from it: the Send tab
        })
        Screen.Settings -> SettingsScreen(nav)
        Screen.About -> AboutScreen(nav)
        Screen.SetupDevice -> app.ferry.ui.phone.more.SetupDeviceScreen(nav)
        Screen.Guide -> app.ferry.ui.phone.guide.GuideScreen(nav, onTry = { tryIt(tabs, it) })
        Screen.GuideHelp -> app.ferry.ui.phone.guide.GuideHelpScreen(nav)
        Screen.Transfer -> TransferScreen(nav)
        Screen.FromPc -> FromPcScreen(nav)
        Screen.Received -> ReceivedScreen(nav, onLayer = { open -> tabs.setLayer(tabs.tabOfNav(nav), open) })
        Screen.PcRoot -> app.ferry.ui.phone.pc.PcRootScreen(nav)
        is Screen.PcFolder -> app.ferry.ui.phone.pc.PcFolderScreen(nav, s.loc, s.device, onLayer = { open -> tabs.setLayer(tabs.tabOfNav(nav), open) },
            onTv = { p -> toTv(tabs, castVm, TvPending.Open(p)) })
        is Screen.Reader -> app.ferry.ui.reader.phone.PhoneReaderScreen(nav, s.doc, onTv = { p -> toTv(tabs, castVm, TvPending.Open(p)) })
        is Screen.Music -> app.ferry.ui.phone.preview.MusicPreview(nav, s.doc)
        Screen.More -> MoreScreen(nav)
        Screen.Controller -> app.ferry.ui.phone.controller.ControllerScreen(nav, castVm)
        is Screen.Picker -> app.ferry.ui.phone.send.SendScreen(
            nav, s.mode,
            onCast = if (s.mode == PickerMode.Send) null else { picks ->
                castVm.start(ctx, s.mode, picks) {
                    nav.popTo(Screen.Controller) // the picker → the controller (Browse opened it)
                }
            },
            onTv = if (s.mode != PickerMode.Send) null else { picks, name ->
                val mode = if (picks.first().isVideo) PickerMode.CastVideo else PickerMode.CastPhotos
                toTv(tabs, castVm, TvPending.Cast(name, mode, picks))
            },
            header = if (s.mode == PickerMode.Send && nav.stack.size == 1) { { SendHeader(nav) } } else null,
            onLayer = { open -> tabs.setLayer(tabs.tabOfNav(nav), open) },
            to = sendTo.takeIf { s.mode == PickerMode.Send },
            onCopy = { tv, files ->
                castVm.startCopies(ctx, tv, files) {
                    // as "A file for the TV" of 2.2: the controller shows how the copy goes
                    tabs.select(Tab.Tv)
                    tabs.nav.popTo(Screen.Controller)
                }
            },
        )
        else -> Unit // TV screens never reach the phone root
    }
}

/** Send · Devices · TV · More (N1; 2.3: "PC" is called Devices, mockups `phone-send`, `phone-more`); a dot on More when an update is ready (§2.1). */
@Composable
private fun BottomBar(tabs: TabNavigator) {
    val update by AppGraph.update.collectAsState()
    NavigationBar(Modifier.testTag("bottom-bar"), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        for (t in Tab.entries) {
            val label = stringResource(
                when (t) {
                    Tab.Send -> R.string.tab_send
                    Tab.Pc -> R.string.tab_pc
                    Tab.Tv -> R.string.tab_tv
                    Tab.More -> R.string.tab_more
                },
            )
            val icon = when (t) {
                Tab.Send -> R.drawable.ic_send
                Tab.Pc -> R.drawable.ic_desktop_windows
                Tab.Tv -> R.drawable.ic_tv
                Tab.More -> R.drawable.ic_more_horiz
            }
            NavigationBarItem(
                selected = tabs.current == t,
                onClick = onClickLogged("tab." + t.logName) { tabs.select(t) },
                icon = {
                    if (t == Tab.More && update is UpdateState.Available) {
                        BadgedBox(badge = { Badge(Modifier.testTag("more-dot")) }) { Icon(painterResource(icon), contentDescription = null) }
                    } else {
                        Icon(painterResource(icon), contentDescription = null)
                    }
                },
                label = { Text(label) },
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                modifier = Modifier.testTag("tab-" + t.logName),
            )
        }
    }
}

/**
 * Debug loopback only (`app.ferry.debug.CAST_RECEIVER`, [B27], B78): this phone is also the "TV"; what the TV would
 * show is drawn small in the top corner, over the phone's own screens.
 */
@Composable
private fun BoxScope.LoopbackTv() {
    val show by CastSinkImpl.show.collectAsState()
    val s = show ?: return
    Box(
        // Top right: over the screen titles, clear of the Remote's buttons and the picker's bottom bar.
        Modifier.align(Alignment.TopEnd).padding(top = 48.dp, end = 8.dp).size(192.dp, 108.dp).background(Color.Black)
            .testTag("loopback-tv"),
    ) {
        // B187: the "TV" screens' BackHandlers get a dispatcher of their own, so the phone's Back stays the phone's
        // (on a real TV the remote's Back reaches them through the activity as before).
        val lc = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        val tvBack = androidx.compose.runtime.remember(lc) {
            object : androidx.activity.OnBackPressedDispatcherOwner {
                override val onBackPressedDispatcher = androidx.activity.OnBackPressedDispatcher()
                override val lifecycle: androidx.lifecycle.Lifecycle = lc
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(androidx.activity.compose.LocalOnBackPressedDispatcherOwner provides tvBack) {
            key(s.id) { TvCastScreen(s) }
        }
    }
}
