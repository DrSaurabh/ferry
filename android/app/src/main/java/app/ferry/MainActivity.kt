package app.ferry

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.ferry.media.SendCoordinator
import app.ferry.net.ConnectionManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.ferry.service.Notifications
import app.ferry.service.TransferService
import androidx.core.content.ContextCompat
import app.ferry.ui.common.TapLog
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.PhoneRoot
import app.ferry.ui.theme.FerryTheme
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.KeepScreenOn
import app.ferry.ui.tv.TvCaps
import app.ferry.ui.tv.TvKeys
import app.ferry.ui.tv.TvRemoteBridge
import app.ferry.ui.tv.TvRoot

/**
 * The single activity (plan §4.2): phone layout (edge-to-edge, FerryTheme) or TV layout (FerryTheme(tv = true); 2.2 Ferry Night, one theme).
 * Debug builds only: extras `app.ferry.debug.UI = tv|phone`, `app.ferry.debug.NET = any` [PR2] and
 * `app.ferry.debug.CAST_RECEIVER = true` (the TV's cast receiver in phone mode, for the loopback test) [B27].
 */
class MainActivity : ComponentActivity() {
    /** The back stack (tests read the top screen). */
    var nav: Navigator? = null
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEBUG && intent?.getStringExtra(DeviceMode.EXTRA_NET) == "any") {
            AppGraph.network.anyNetworkOverride = true
        }
        if (BuildConfig.DEBUG) intent?.getLongExtra(EXTRA_WAIT_LIMIT_MS, 0L)?.takeIf { it > 0 }?.let { AppGraph.debugWaitLimitMs = it }
        if (BuildConfig.DEBUG) intent?.getLongExtra(EXTRA_CAST_IDLE_MS, 0L)?.takeIf { it > 0 }?.let { AppGraph.debugCastIdleMs = it }
        if (BuildConfig.DEBUG && intent?.getBooleanExtra(EXTRA_TREAT_LOOPBACK_AS_FOREIGN, false) == true) {
            AppGraph.homeNetworks.treatLoopbackAsForeign = true // CP207/CP223: refusal tests through loopback
        }
        val override = if (BuildConfig.DEBUG) intent?.getStringExtra(DeviceMode.EXTRA_UI) else null
        val tv = DeviceMode.isTv(this, override)
        AppGraph.isTv = tv
        val start = when {
            tv -> Screen.TvHome
            AppGraph.prefs.welcomeDone -> Screen.Home
            else -> Screen.Welcome
        }
        AppGraph.names.refresh() // the layout may have changed (debug override): TV vs phone name chain
        val nav = Navigator(
            start,
            onScreen = {
                TapLog.screen = it
                AppGraph.event("screen", "name" to it)
            },
            onBack = { s, r -> AppGraph.event("back", "screen" to s, "result" to r) },
        )
        this.nav = nav
        // Receiving casts (design §5.5): TV mode; on a phone only with the debug extra (emulator loopback test, B27).
        val receiver = tv || (BuildConfig.DEBUG && intent?.getBooleanExtra(DeviceMode.EXTRA_CAST_RECEIVER, false) == true)
        AppGraph.castReceiverOn = receiver
        if (receiver) lifecycle.addObserver(CastReceiverHost(this))
        if (savedInstanceState == null) openFrom(intent)
        // "PC not found" looks again by itself while Ferry is on screen (audit O16): phone 10 s for a minute, then
        // 60 s, reset when Ferry comes to the front again (M19); the TV every 10 s.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(ConnectionManager.RETRY_TICK_MS)
                    AppGraph.connection.retryIfNotFound()
                }
            }
        }
        if (!tv) {
            // A7 (CS11, V4): a send waiting for the PC goes as soon as Ferry is open and finds the PC (not only at the
            // next 15-min check); the screen is visible, so the foreground start is allowed.
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    AppGraph.connection.state.collect { c ->
                        if (c is app.ferry.net.ConnectionState.Connected) resumeWaitingSend()
                    }
                }
            }
        }
        if (tv) {
            // Decoder caps (M7): computed once and logged at start, off the main thread.
            AppGraph.scope.launch(kotlinx.coroutines.Dispatchers.IO) { TvCaps.info() }
            KeepScreenOn.poke(this) // opening Ferry counts as a key press (design §5.1 [A10])
            setContent { FerryTheme(tv = true) { app.ferry.ui.overlay.OverlayHost.Host { TvRoot(nav) } } }
        } else {
            // Ferry Night is dark: light status/navigation bar icons whatever the system theme (Ph22a).
            enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
            setContent { FerryTheme { app.ferry.ui.overlay.OverlayHost.Host { PhoneRoot(nav) } } }
        }
    }

    /** TV: every key press keeps the screen on for another 30 min on Home (design §5.1 [A10] [H24]). */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (AppGraph.isTv) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                TvKeys.downs.incrementAndGet()
                KeepScreenOn.poke(this)
            }
            TvKeys.log(event) // B20 (M215 (3)): one line at key-down, one at release with repeat=, focus=<screen/overlay>
        }
        // 2.2 (B13): an open overlay gets every key through the focused Compose node; the Menu and the screens'
        // own key handlers stand aside until it closes.
        val overlay = AppGraph.isTv && app.ferry.ui.overlay.OverlayHost.anyOpen
        // Ph17a (M22): the Menu key, and every key while the Menu is open, go to the Menu first.
        if (AppGraph.isTv && !overlay && app.ferry.ui.tv.TvMenu.dispatch(event)) return true
        // Player / Viewer keys go to the screen itself, whatever has focus (B74).
        if (AppGraph.isTv && !overlay && TvKeys.dispatch(event)) return true
        return super.dispatchKeyEvent(event)
    }

    /**
     * TV control API v2 `key` (M6, CP117): one key press from the phone as down + up key events dispatched through
     * [dispatchKeyEvent], the same path as the remote's keys (TvKeys, then the focused Compose node). Main thread.
     */
    fun injectKey(code: Int) {
        val down = SystemClock.uptimeMillis()
        TvKeys.lastSource = "phone"
        try {
            dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0))
            dispatchKeyEvent(KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
        } finally {
            TvKeys.lastSource = "remote"
        }
    }

    /** singleTask: a notification tap while Ferry is open arrives here. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFrom(intent)
    }

    /** Extra `open = transfer | fromPc | remote` (from the notifications) pushes that screen (plan §4.2) [A24]. */
    private fun openFrom(i: Intent?) {
        if (AppGraph.isTv || i == null) return
        val open = i.getStringExtra(EXTRA_OPEN)
        if (open != null && (i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) {
            val action = when {
                i.getBooleanExtra(EXTRA_RESUME, false) -> "resume"
                i.getBooleanExtra(EXTRA_RETRY, false) -> "retry"
                i.getBooleanExtra(EXTRA_WRONG, false) -> "wrong"
                else -> "open"
            }
            val name = if (action == "resume") "tap_to_send" else open
            AppGraph.event("notif", "name" to name, "tapped" to 1, "action" to action)
        }
        when (open) {
            OPEN_TRANSFER -> {
                // Not when the task is reopened from Recents with the notification's old intent.
                val fromHistory = (i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
                if (i.getBooleanExtra(EXTRA_RETRY, false) && !fromHistory) retryFromNotification()
                if (i.getBooleanExtra(EXTRA_WRONG, false) && !fromHistory) AppGraph.wrongFromNotification.value = true
                if (i.getBooleanExtra(EXTRA_RESUME, false) && !fromHistory) resumeFromNotification()
                nav?.show(Screen.Transfer)
            }
            OPEN_FROM_PC -> nav?.show(Screen.FromPc)
            OPEN_REMOTE -> nav?.show(Screen.Controller) // 2.0 name kept as an alias: the cast notification opens the controller [PS17]
        }
    }

    /** Ph15 (H71): "<PC> is back — tap to send": the saved queue goes from this visible screen. */
    private fun resumeFromNotification() {
        Notifications.cancelQueued(this)
        try {
            ContextCompat.startForegroundService(
                this, Intent(this, TransferService::class.java).setAction(TransferService.ACTION_RESUME).putExtra(TransferService.EXTRA_SRC, "tap"),
            )
        } catch (e: Exception) {
            AppGraph.log("queue", "resume from the notification not started: $e")
        }
    }

    /** CS11: the saved queue goes now (`send.resume src=app`) when it has files and nothing is sending. */
    private fun resumeWaitingSend() {
        if (AppGraph.transfers.busy) return
        val q = AppGraph.sendQueue.queue.value ?: AppGraph.sendQueue.read() ?: return
        if (q.sendable.isEmpty()) return
        try {
            ContextCompat.startForegroundService(
                this, Intent(this, TransferService::class.java).setAction(TransferService.ACTION_RESUME).putExtra(TransferService.EXTRA_SRC, "app"),
            )
        } catch (e: Exception) {
            AppGraph.log("queue", "resume on open not started: $e")
        }
    }

    /**
     * Retry on the Results notification (audit O5). The queue lives in memory [H16]: if Ferry was closed since the
     * notification was posted there is nothing to retry, and the Transfer screen says so ("send the files again").
     */
    private fun retryFromNotification() {
        Notifications.cancelResults(this)
        val t = AppGraph.transfers
        if (!t.hasQueue) {
            AppGraph.log("transfer", "Retry from the notification, but the queue is gone (Ferry was closed since)")
            t.retryLost.value = true
            return
        }
        try {
            SendCoordinator.retry(this)
        } catch (e: Exception) { // a service start refused: the Transfer screen has its own Retry button
            AppGraph.log("transfer", "Retry from the notification not started: $e")
        }
    }

    override fun onResume() {
        super.onResume()
        AppGraph.connection.resetRetry() // M19: the fast first minute again
    }

    override fun onStart() {
        super.onStart()
        AppGraph.names.refresh() // a rename in the system settings while Ferry was away
        AppGraph.connection.start()
        if (AppGraph.castReceiverOn) TvRemoteBridge.attach(this) // the phone's keys reach this activity (Ph16)
        if (!AppGraph.isTv) app.ferry.queue.ResumeScheduler.rearmOnOpen(this) // C12/D2
    }

    /** TV: window focus changes are logged (Ph16, B170: keys that never reached the window in CI). */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        windowFocused = hasFocus
        if (AppGraph.isTv) AppGraph.log("tv", "window focus $hasFocus")
    }

    override fun onStop() {
        TvRemoteBridge.detach(this)
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) AppGraph.event("app.stop", "reason" to "finish")
        super.onDestroy()
    }

    companion object {
        /** Whether Ferry's window has input focus as its own view tree sees it (tests' key-loss diagnostics). */
        @Volatile var windowFocused = false
            private set

        const val EXTRA_OPEN = "open"
        /** With `open = transfer`: the Results notification's Retry was tapped. */
        const val EXTRA_RETRY = "retry"
        /** With `open = transfer`: the send notification's "Something's wrong" (L4, Ph14). */
        const val EXTRA_WRONG = "wrong"
        /** With `open = transfer`: "<PC> is back — tap to send" (Ph15, H71). */
        const val EXTRA_RESUME = "resume"
        const val OPEN_TRANSFER = "transfer"
        /** Debug only (plan §4.10): the 10-min foreground wait in ms (staged CI job: 5000). */
        const val EXTRA_WAIT_LIMIT_MS = "app.ferry.debug.WAIT_LIMIT_MS"
        /** Debug only (plan §4.10, Ph18): the cast idle limit in ms (`CastIdleTest`: 5000). */
        const val EXTRA_CAST_IDLE_MS = "app.ferry.debug.CAST_IDLE_MS"
        /** Debug only (CP207, CP223, Ph21b): the phone/TV servers refuse 127.0.0.1 like a foreign peer. */
        const val EXTRA_TREAT_LOOPBACK_AS_FOREIGN = "app.ferry.debug.TREAT_LOOPBACK_AS_FOREIGN"
        const val OPEN_FROM_PC = "fromPc"
        const val OPEN_REMOTE = "remote"
    }
}
