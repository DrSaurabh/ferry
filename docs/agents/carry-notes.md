# Coordinator carry-over notes for later phases
## For Ph10 (wording / screenshot tour)
- TV "not found" message says "this phone" on the TV (Ph4).
- Toast "Sending 1 files" — singular (Ph5b).
- Location-choice dialog is wired but no instrumented test drives it; include it in the screenshot tour (Ph5b).
- New strings from B46/B53 need the wording pass.
## For Ph7
- Storage failure mid-download is treated as a dropped connection (3 tries → connection_kept_dropping); free-space check before each download is the guard (Ph3a).
- Update banner tap is a no-op until Ph7 (Ph4).
## For Ph8a
- TV focus memory (Ph4).
- TV APK cards + install dialog: APK folder files/apk and the install flow (ApkInstaller) are ready (Ph7, B59).
- Picker + permission strings (Ph6) need the wording pass; system permission dialogs belong in the screenshot tour (Ph6).
## For Ph9
- Update banner 'busy' rule must also count casting (Ph7).
- Picker's two cast modes exist but Play on TV button shows "Coming in this build" (Ph6).
## CI reliability (any phase touching run_instrumented.sh; else Stage 7)
- Ph6: on main run 63 the 2nd (cold-boot) phone attempt had no Wi-Fi route to 10.0.2.2 → every class "PC not found". Fix idea: wait for a Wi-Fi route before the first class. Also an earlier run's 2nd attempt failed ScreenOffUploadTest/CancelAndWaitingTest (1st attempt passed).
- CI: Ph7 added a Wi-Fi-route wait + dismissal of system/ANR dialogs in run_instrumented.sh.
- Ph10 wording: B60 strings.
## Added after Ph8a
- Ph8b: the temporary player screen (B68) is to be replaced; Photo and Slideshow cards show "Coming in this build".
- Ph9: a cast must keep the TV screen on (Ph8a keeps it on for 30 min after a key press and while the player is showing).
- Ph10: on the TV, the "Allow Ferry to install apps" dialog focuses Cancel first; `tv_storage_full` (B71) needs the wording pass. B72: on Fire OS 8, allowing unknown-app installs kills Ferry's process; the README should say "press OK on the APK again".
- CI flake: FromPcDownloadTest failed once on attempt 1 (10 s text wait); the build log has a suggested fix if it recurs.
## Added after Ph8b
- Ph9: player and viewer keep the TV screen on while showing; a cast must too. Update banner busy rule must count casting.
- Ph10: wording pass for B75 strings (`cant_play`, `resume_from`, `start_over`) and "Can't show this photo"; screenshot tour's "paused" shot of small.mp4 is at the very end — pause mid-video instead.
- Tests: the test tool's Back press can take several seconds during playback; read positions from what the app recorded, not from before the key press.
## Added after Ph9
- Ph10 wording: B81 strings; Remote pause/stop symbols render as colour emoji on Android 14 (use icons); casting notification uses the upload-arrow icon.
- Ph10 screenshot tour: Play on TV with several TVs / no TV, Remote "Starting…", each way a cast ends.
- Ph10 DEVICE-CHECKLIST (real devices, Stage 7 can't test): TV discovery by broadcast on the real LAN; Fire TV with UDP 8765 taken by another app (fallback to last-used TV); casting from the vivo with screen off; Fire TV playback of vivo HEVC/HDR video and HEIC photos on Fire OS 6/7.
- Tests: UiAutomator's view of Compose text can lag (B57, B82) — assert on app state; use text only for screenshots.
## Done in Ph10 (all Ph10 items above)
- Wording pass (B83), TV "this TV", plurals, install dialog focus, Remote icons, casting icon, screenshot tour (B84), README + DEVICE-CHECKLIST (B85), handoff `docs/v2-handoff.md`.
## For Stage 7 (code audit) / later
- CI flake: `ScreenOffUploadTest` "notification with MB/s" fails on some cold-boot attempt-2 runs (Ph6, Ph10 run 2); attempt 1 passes. Not investigated in Ph10 (run_instrumented.sh control flow untouched).
- UiAutomator's view of Compose text/buttons lags (B57, B82, B86): any remaining `SendHelpers.tap("<text>")`/`waitText` on a just-changed screen is a flake candidate.
- Test-only hooks in product code: `ConnectionManager.showForTest`, `Casting.showForTest`, `InstallFlow.mainFocused` (B84).
- Real-device items: `pc/DEVICE-CHECKLIST.txt` (user) and `docs/v2-handoff.md` §6.


# 2.1
## From Ph11a (for Ph11b and later)
- `EventLog` exists in `:core` but nothing writes through it yet: `AppGraph` still creates `RingLog` on
  `files/ferry-app-log.txt` (2.0 line format; rotation `.txt.1`). Ph11b: `EventLog(filesDir, …,
  LogStateStore(File(filesDir, EventLog.STATE_FILE_NAME)))` takes over the same file name; old 2.0 lines in it have
  no `#seq` and are skipped by `LogReader`/the PC; `SettingsScreen` share-log uses `ringLog.previousFile` (2.0
  name `ferry-app-log.txt.1`) → switch to `EventLog.previousFile` (`ferry-app-log.1.txt`). Decide `RingLog`'s fate (B106).
- `FerryHttp.newClient(…, deviceId, deviceType)`: `NetworkBinder` must pass `Prefs.installId` (4 hex) and
  `"phone"`/`"tv"` once Ph11b adds `installId`.
- Ship with `LogReader(filesDir).linesAfter(eventLog.shipped)` → `api.postLogs(chunk.fromSeq, chunk.body)` →
  `eventLog.markShipped(reply.lastSeq)`; `FerryException.LogsUnsupported` → off for the process; log
  `clock peer=pc offset_ms=` from `reply.timeMs` / `PcInfo.timeMs`.
- Host check for LogShippingTest / TV: suite "after" step `check_device_log A send.done` / `check_device_log T device_name`
  (wraps `verify_inbox.py device-log`, B104). Logs come out of CI with `python3 android/ci/shots_from_log.py --logs job.log OUT`.
- `EventLog` tail keeps `diag` as `diag <tag> <msg>` (B107), so 2.0 androidTests that search `ringLog.snapshot()`
  keep matching once the shim is in.

## From Ph11b (for Ph12 and later)
- Log through `AppGraph.event("<name>", "k" to v)` / `AppGraph.detailed(...)`; the name must be in
  `docs/v2.1-log-events.md` part 1 (`EventCatalogueTest`), and when a phase starts emitting a `PENDING` event it
  removes it from `EventCatalogueTest.PENDING` (Ph14 `share.resolve`; Ph15 `send.queued/resume`, `work.run`; Ph16
  `ctl.rx`, `caps`, `volume`; Ph17a `zoom`; Ph17b `doc`; Ph18 `ctl.tx/ack`, `poll.*`).
- Every new clickable: `onClick = onClickLogged("<screen>.<what>") { … }` (or `TapLog.tap`, `tvClickable(id = …)`,
  `// tap-id:`); `TapIdLintTest` fails otherwise. Dialogs: `LogDialog(name)` + `logDialog(name, choice)`; shown
  errors: `LogError(text)`. Intent ids from the catalogue are exact: `send`, `cast`, `tv` (Ph18 Home TV button → O5).
- `Navigator` logs `screen`/`back` itself (`Screen.logName`; add a name for every new `Screen`, e.g. `controller`
  for O5). `back result=discarded_picks` (Ph13, G5) goes through `Navigator.onBack` — extend `pop()` with a result.
- "Something's wrong": `WrongDialog(screen) { … }` (ui/common); Home has it in its ⋮ (Ph13 moves it into PhoneTopBar).
- Shipping: `AppGraph.shipper.afterSend()/afterPcCall()/onBackground()`; device folder on the PC is
  `<name> (<installId>)`; host check `check_device_log <PC> ev1,ev2`. Logs from a CI job: `shots_from_log.py --logs`.
- CI: the emulator's "Set a screen lock" notification can collapse Ferry's notifications in the shade — expand
  Ferry's row (see `ScreenOffUploadTest.expandFerryNotification`) before reading notification text (Ph14/Ph18 tests).
- Unexplained once (Ph11b run 45428801114, second attempt): `CancelAndWaitingTest` saw `Transfers.state` stay at
  Sending after the engine had finished. If it recurs, dump thread stacks in `SendHelpers.waitUntil`'s failure path.

- TV suite: in Ph11b runs the first attempt twice lost D-pad keys in `TvCastReceiveTest`/`TvScreenshotTour` (no `key`
  line in the app log); the retry passed. If a later phase sees it, check which window has focus
  (`dumpsys window | grep mCurrentFocus`) before those classes.

## From Ph12 (for Ph13 and later)
- PC readable lines (`saved NAME · … · GPS yes · from DEVICE`, `already on PC NAME · from …`, `batch ID: …`) are EVENT
  lines in `data/logs/ferry-log.txt`; host check `verify readable-line --log … --name … --expect "a,b"`
  (`verify_inbox.py readable-line`, used by `check_original`). Ph14 adds the phone headers `X-Ferry-Taken/-Gps/-Original`
  and `X-Ferry-Batch: <id>;<i>;<n>` (check-batch `<id>;0;<n>`); the PC side is ready (`phone_meta`, `BatchSummary`).
- PC file kinds now include `pdf` and `text` (`notes.txt` on PC-T is `text`): TV home shows them under "Other" until
  Ph17b adds the Documents row (and adapts `TvLaunchAndFocusTest`, E1).
- TV key flake: in Ph12's `main` run 45459451664 it hit **both** suite attempts (same two classes:
  `TvCastReceiveTest` OK-pauses, `TvScreenshotTour` Right). A job re-run is the current workaround; a later phase that
  touches TV input (Ph16 key injection) should find the cause (which window has focus when keys are injected).
- Windows pc job: `test_http.py::test_disk_full_reply` can fail with WinError 10053 (reply sent with the body unread);
  seen once in Ph12's main run, re-run green.

## From Ph13 (for Ph14 and later)
- Every phone screen uses `ui/common/PhoneTopBar(title, showBack[, actions])` (Back → back dispatcher, ⋮ "Something's
  wrong"); new screens (Preview Ph14, Controller/Browse Ph18, About Ph19) use it too and get a line in
  `BackEverywhereTest` (helpers in `androidTest/PhoneNav.kt`: `waitScreen`, `tapTopBack`, `waitOverflow`).
- New phone suite lines go **above** `SetupFlowTest` (it must stay last: host step `fresh_install` reinstalls the APK).
  `idle_whitelist on|off` exists in `run_instrumented.sh` (Ph15 staged job).
- No permission pop-ups after setup (U2): the picker shows `MissingPermissionBanner(Media)`, Transfer shows
  `MissingPermissionBanner(Notifications)`; Ph15's battery banner on the waiting card should use the same composable
  (add a `MissingPermission.Battery` with Fix → `Battery.request`).
- Stop card: `StopCardView(where)` (Home, Transfer) from `AppGraph.interrupted` + `AppGraph.lastExit`.
- Discovery back-off: `ConnectionManager.retryIfNotFound()` is ticked every 1 s and `RetrySchedule` decides; Ph18's
  `TvPoller`/controller can reuse `RetrySchedule` for "TV not found" retries.
- Ph14: the finished Transfer title is "Done — N sent to <PC>" (U3); tests compute it with `SendHelpers.doneTitle()`,
  never the 2.0 "N saved". `SendHelpers.tap(text)` now retries stale nodes; for rows that stay stale (album list,
  top bar) use `SendHelpers.tapUntil(..) { result }` (B151). Photo preview zoom box is `clipToBounds()` (B150).

## From Ph15 (for Ph16 and later)
- Waiting sends: `AppGraph.sendQueue` (`SendQueueStore`, `files/send-queue.json` + `files/pending/`), kept in step by
  `QueueKeeper` inside `Transfers`; `Phase.Queued` / `StopReason.HandedOver` end a handed-over run — use
  `phase.ended` (not `== Phase.Finished`) wherever "the run is over" is meant. A saved queue is merged into the next
  run (`send.resume src=worker|tap|app|new_send`).
- Debug hooks: MainActivity extra `app.ferry.debug.WAIT_LIMIT_MS` (→ `AppGraph.debugWaitLimitMs`), debug receiver
  `app.ferry/.debug.ResumeWorkReceiver` (`RUN_RESUME_WORK`, one-time work without constraints, B155).
- Host steps for later staged jobs: `stop_pc NAME`, `start_pc_again NAME` (idempotent), `clear_inbox NAME`,
  `kill_app`, `run_resume_job`, `check_waiting_sent NAME`, `check_tap_notification`; `PC_PID`/`PC_PORT` maps.
- The waiting banner on Home is its own composable (`WaitingBanner`, Cancel + battery Fix), not
  `MissingPermissionBanner` (it has two actions).

## From Ph16 (for Ph17a and later)
- TV control API v2 is in place: `ControlRequest` v2 fields (all optional, `id`), `ControlValidation` (400 reasons),
  `ControlResult` (200 applied / 409 `ignored:<why>`), `TvStateV2` (`api` default 1; nulls omitted, B163),
  `CastClient.controlV2` → `Answer.Applied|Ignored(why)|OldTv` and `stateV2()` — Ph18's controller uses these.
- TV plumbing: a screen publishes its state with `TvStates.Publish(owner, TvStateV2(...))` (or `TvStates.hub.publish`
  in a loop for live values), registers what it takes with `ControlBus.Accept(...)` and collects
  `ControlBus.requests` (filter by action). Zoom (Ph17a): register `ControlRequest.ZOOM` on zoomable screens — until
  then `CastSinkImpl` answers `ignored:not_zoomable`; publish `zoom = ZoomInfo(true, level)`. Documents (Ph17b):
  `open kind:document` and cast `kind:document` are refused/ignored (`no_player`, B165) until `TvDocScreen` exists —
  route them in `TvRemoteBridge.open` / `CastSinkImpl.onCast`; publish `screen=doc`, `page`.
- Shuffle/date-line flags are stored in `TvViewerScreen` (`shuffle`, `dateLine` vars + `TvViewerState`), published in
  the state, not used by the slideshow yet (Ph17b).
- Text targets: `TvTextTargets.Register(label, value, set, submit)` while a field is shown (PC address today; the T9
  home card in Ph17b should register the same way).
- Caps: `TvCaps.info()` (computed once, logged `caps codec= max=`); on the x86 TV emulator there is **no hardware
  decoder** (`caps_case=software only`), so all caps are null there — Ph17a's `PlayerRules` 4K message must be tested
  with fake caps (JVM), not on the emulator.
- TV tests: press remote keys with `TvHelpers.pressRemote(key)` / `t.key(code)` / `t.press(...)` (never
  `UiDevice.press*` directly, B164/B170): they detect a key that never reached Ferry and retry after a refocus.
  The key flake hit attempt 2 of run 46307437942 with Ferry's window holding the WM focus; B170 now records
  `windowFocused` (ViewRootImpl's view) and `dumpsys input` on a loss — read the `key_lost` records if it recurs.
- `TvControlV2Test` is the loopback pattern for v2 actions: `CastClient(AppGraph.httpClient(), 127.0.0.1:8766)`.

## From Ph17a (for Ph17b and later)
- Menu: a screen registers its items with `TvMenu.Items(screen, TvMenuKind.X, label = { item -> … }) { item -> … }`
  (items from `TvMenuItems.forScreen`, M22; PDF/TEXT kinds exist already). Keys reach the Menu in
  `MainActivity.dispatchKeyEvent` before `TvKeys`; no Compose focus. Shuffle / Date in the viewer's Menu only toggle
  the stored flags (`shuffle`, `dateLine` in `TvViewerScreen`) — Ph17b makes the slideshow use them. About: Ph19
  adds `TvMenuItem.ABOUT` (CP145) and adapts `TvMenuItemsTest`/`MenuOverlayTest`.
- Zoom: `TvZoom(owner) { onZoomStart }` + `zoom.Shown()` + `ZoomBadge(zoom)` in the screen's Box, `zoom.key(e)` first in
  `TvKeys.Handle`, `BackHandler { if (zoom.mode) zoom.leaveMode() else onBack() }`, `ControlBus.Accept(…, ZOOM)` →
  `zoom.control(c)`, publish `zoom = zoom.info()`. The PDF page (Ph17b) should do the same; `TvZoom.state` is the
  shared `ZoomState` (call `setSizes(view, content)`).
- Evidence for tests: `TvZoomEvidence` (level, offsets, mode, badge), `TvMenu.open/openItems/selected/notedShown`,
  `PlayerHost.view` (the PlayerView), `PlayerHost.firstFrameRotation`.
- PC-D (port 18770, TV suite, `-e pcD`) serves only `portrait.mp4` so far; Ph17b adds `report.pdf`, `three-pages.pdf`,
  `notes-long.txt`, `broken.pdf` to its `start_pc D` line (`PortraitVideoTest` waits for `portrait.mp4` as the first
  video card: keep it the only video on PC-D).
- PC-T's photo1.jpg is the **last** photo in the viewer (6 photos, index 5): Right from it wraps to index 0.
- Ph19 wording: the zoom-mode badge's ⏪/⏩ (design text) render as colour emoji on the emulator (as the Remote's
  symbols did in Ph9); consider words or icons.
- `check_device_log` right after a class can race the background log ship (seen with `wrong`); assert in the app's own
  log instead, or ship explicitly first.

## From Ph17b (for Ph18 and later)
- Documents: `Screen.TvDoc(name, url, kind)` (`Screen.TvDoc.kindOf(name)`: `.pdf` → pdf, else text) opens
  `ui/tv/doc/TvDocScreen`; a cast `kind:document` (one item) shows it with Back = end the cast, and
  `open kind:document` pushes it (B165 lifted). State: `screen=doc|cast_doc`, `kind=document`, `page {n, of}`,
  `zoom` for PDFs. The doc screen accepts `zoom` (PDF), `next`/`prev` (PDF page; text scrolls a screen).
  Evidence for tests: `TvDocState` (pages, page, badge, renders, renderedScale, message, lines, firstLine).
- TV home rows: Videos, Photos, Apps, **Documents** (pdf/text), Other (B176). OK on an Other card: toast with the H96
  line + `TvViewModel.otherMessage`. No PC: header "Ready for your phone" (`tv_ready_title`) + one card holding the
  2.0 "PC not found" content (`tv-pc-card`); `pcNotFoundFocus` names unchanged.
- Slideshow: `SlideshowOrder` (shuffle rounds, B178), date line from `TvPhoto.dateMs` (outbox mtime, B177;
  `TvViewerState.dateShown`), `CROSSFADE_MS = 300`. The phone's `shuffle` / `date_line` actions act now.
- PC-D (port 18770) serves portrait.mp4, report.pdf, three-pages.pdf, notes-long.txt, broken.pdf;
  `DocHelpers.launchOnPcD/open` (in `PdfViewerTest.kt`) walk to a Documents card.

## From Ph18 (for Ph19)
- Phone TV screen is `Screen.Controller` (`ui/phone/controller/`); `Screen.Remote`/`PlayOnTv` are gone (B183).
  Browse = `ModalBottomSheet` (tabs "From this phone" / "From PC"); it opens by itself when the TV is idle.
- Loopback tests: `CastHelpers` (launch with `CAST_RECEIVER`, start a cast without the picker, read the cast
  notification), `CastSinkImpl.received` carries v2 values (`control key up`, `control open photos ×1 start=0`).
  In the loopback `key`/`open` don't act on the phone's screens (B184).
- Controller shots for the guide: `controller-idle-browse`, `controller-video-playing`, `controller-text-field`,
  `controller-tv-not-found` (ControllerTest), `controller-360x800-video` (ControllerLayoutTest), `controller-video`,
  `controller-photos`, `controller-browse` (CastLoopbackTest), `cast-notification-media` (CastNotificationTest).
- `EventCatalogueTest.PENDING` is empty since Ph18.

## From Ph19 (for 2.1.x)
- Review the user's logs with `python3 tools/review_logs.py <zip>`; read `docs/v2.1-handoff.md` first (what CI does
  not prove, where each fact shows in the report). A new intent → add its row in `docs/v2.1-log-events.md` part 2 (the
  script reads it; no code change).
- The guide is `docs/guide/guide.md`; a renamed `Shots.take` name must be renamed there (the main build fails on a
  missing shot when all suites passed).


# 2.2
## From B4 (plan) for all 2.2 phases
- Plan `docs/v2.2-04-code-plan.md` §2 fixes the shared interfaces; change one only with a B-row and an edit of §2 in the same commit.
- The CI PC sees emulator requests from `127.0.0.1` (via 10.0.2.2), so S1 refusal paths are tested with injected interface lists and the debug switch `TREAT_LOOPBACK_AS_FOREIGN` (CP207), not with real foreign peers.
- New fixture PC-E (port 18771, `--fs-test-root`) from Ph25b; PC-A/PC-T/PC-D seeds stay unchanged so 2.1 tests keep their indices.
- `SetupFlowTest` stays the last 2.1 phone class; the 2.1.185 update step (Ph21d) runs after it and must stay last.

## From Ph21a (for Ph21b and later)
- Catalogue `docs/v2.2-log-events.md` is complete for 2.2 (CP213). Layouts `pc` (PC only) and `all` (phone, TV, PC)
  are new: Ph21b's `EventCatalogueTest` switch must skip `pc`-layout events (they are PC EVENT rows, never written by
  Kotlin) and put every not-yet-emitted phone/TV 2.2 event into `PENDING`; `RepoFiles` looks for the 2.2 file. The
  Kotlin test still asserts `signals.size == 12` — the 2.2 file has G1–G17.
- PC event rows now written: `net.ifaces …` (after "Ferry … started"), `refused peer= server=pc|discovery reason=
  [count=]`, `verify dir=up result=mismatch name= size=`. `review_logs.rule_pc_22` has G13/G14 for PC rows only;
  Ph21b (phone/TV `refused`) and Ph21c (phone `verify`) extend those rules to device lines.
- PC answers: upload `"verified": true|false`, `"gps": yes|no|zeroed|unknown`; `422 {"reason":"hash_mismatch"}`;
  capability `sha256_trailer`; `GET /api/v1/outbox/<id>/hash` (B224: not for a file literally named `hash`).
- Refusals from the PC: `403 {"reason":"not_home_network"|"origin"}`, `403` plain page for `host` (and for
  `not_home_network` when `Accept` has text/html), `503 {"reason":"busy"}`, `414/413 {"reason":"too_long"|"too_large"}`.
- Test hooks: `homenet.HomeNets(adapters=[...], loopback_home=False)` on `srv.app.homenets` makes the CI PC refuse
  127.0.0.1 (pytest only); `--test-adapters=none` (needs `FERRY_CI=1`) for the CP228 `used=none` window state.
- `test_routes_v22.py` builds its rows from `ferry.ROUTES_EXACT` + the `RX_OUTBOX*` regexes: a new regex route needs
  a sample path in `REGEX_SAMPLES` (the test fails otherwise).


## From Ph21b (for Ph21c and later)
- Every phone/TV server takes the S1 rule: `MiniHttpServer(…, peerFilter, guard, onRefused, log)`; `CastFileServer` /
  `CastReceiverServer` / `DiscoveryResponder` take `peerFilter`/`onRefused`. In the app always pass
  `AppGraph.homeNetworks::decide` and `homeNetworks.refusedBy("<server>")`, and wrap the server's life in
  `homeNetworks.acquire()`/`release()` (the NetworkCallback runs only while a server runs). Ph32's setup server
  (8767): server name `setup`. `:core` defaults are loopback only (discovery: everyone, B226).
- M202 (`RequestGuard`) refuses any `Host` that is not an IPv4 literal/localhost and any `Origin`: raw-socket tests
  must send `Host: 127.0.0.1`. Refusals answer through `RefusalAnswer.write` (M246).
- Debug switch `app.ferry.debug.TREAT_LOOPBACK_AS_FOREIGN` (extra) or `AppGraph.homeNetworks.treatLoopbackAsForeign`
  in a test (reset it in `@After`). Test helpers: `ServerSafetyHelpers.withFileServer`, `.raw(host, port, request)`.
- Version: APKs are `2.2.<run>` on main and `2.2.0-dev.<run>` (code `20000 + run`) on branches (CP225) — so the
  branch debug app's code equals the run's release APK's code; nothing offers an update for an equal code.
- Control `text` ≤ 1 000 on the TV; the phone sends ≤ `MAX_TEXT_SEND` (200) for 2.1 TVs.
- `EventCatalogueTest.PENDING` lists the not-yet-emitted 2.2 phone/TV events by phase; remove yours when you emit them.
  `review_logs.rule_device_22` is the place for device-line 2.2 rules (G13 phone `verify` in Ph21c).

## From Ph21c (for Ph21d and later)
- `ApkSignatureTest` exists (phone.txt, api25.txt in TV mode); Ph21d adds it to `tv28.txt`. It needs no PC.
- Every APK handed to the installer goes through `ApkCheck.check(ctx, file)` first (app update, TV outbox install,
  phone outbox APK via `files/apk/check.apk`); equal version codes pass (B230), older/other package/other key/
  unreadable are refused with "This isn't a Ferry update — not installed" + `update.apk` line. Ph32 (phone → TV
  update/copy) must call it on the TV side too.
- Outbox downloads are hash-checked (`DownloadQueue` → `FerryApi.outboxHash`, status `DownloadStatus.Checking`,
  fail codes `not_intact`, `not_checked`). Ph27a's `fs` downloads should reuse `VerifiedDownload.verify` +
  `HashingStream` (with `/api/v1/fs/hash`) and rewords `dl_failed_changed` (M209(2) text). Any new `when` over
  `DownloadStatus` must handle `Checking`; "busy" = `FromPcActions.active` (includes Checking).
- CI PCs: `FLIP=<n> start_pc NAME PORT` adds `--test-flip-hash`; all CI PCs run with `FERRY_CI=1`. Ports in use:
  18765–18770, 18772 (PC-I1, flip 1), 18773 (PC-I2, flip 2); 18771 = PC-F (Ph25b).
- `verify` lines: `dir=up|down result=ok|mismatch|retry_ok|failed [name=] [why=timeout]`; G13 device rule keys on
  (dir, name). Phone → TV copies (Ph32) use `dir=copy`.

## From Ph21d (for Ph23 and later)
- The phone and TV suites end with `app.ferry.HostUpdateStep | | update_from_21` (CP247): new classes go ABOVE it
  (phone: above `SetupFlowTest`); after it the debug app is gone. `test_ci_scripts.py` checks the order.
- **Ph23** adapts `update_from_21.py`'s post-update asserts (CP243): the Send tab instead of the 2.1 Home
  (`T_HOME` check after the update) and the PC tab naming PC-A; list it among the adapted checks. The 2.1 walk part
  (before the update) keeps the 2.1.185 wording constants — never change those.
- Ph28a: the TV step asserts only "Ferry's window shows"; if Ph28a wants a text assert, use the 2.2 TV home's text.
- `emulator-tv28` gates the verified zip (`EXPECTED_GATE_JOBS` in `test_ci_scripts.py`); Ph26b adds `package-win`
  there and to `package.needs`/the verified expression. M211 fallback (CP248) removes the job, the list entry and the
  needs/verified/guide entries in one commit. Ph29c/Ph30 add classes to `tv28.txt` (no tv_mode: real leanback image).

## From Ph24b (for Ph22a/Ph23 and later)
- Location loss is one rule: `core` `LocationLoss.lost(original, meta)` (phone `removed`, or sent without location by
  choice) and `LocationLoss.pcSaysLost(phoneGps, reply.gps)` (PC `zeroed`, or `no` for a phone `yes`); the engine
  lowers the row's `meta.gps` to `Removed` on such an answer. Any new row/finished text must use these, not
  `!row.original`. `Summary.sharedWithoutLocation` drives the shared-photo hint (`TransferText.sharedHint`).
- Ph22a/Ph23 restyle: the row text is still the 2.1 "Saved without location" (B242); design §6.2 wants the warning
  colour (and "Sent · without location" wording if Ph23 renames rows to "Sent"); the finished title already appends
  `· N without location` (`done_without_location`) and the hint line `shared_location_hint`.
- `share.resolve` fields now: 2.1 ones + `uri_shape typed require_original direct gps` (B239); `result` may be
  `original_direct` (the shared MediaStore URI opened with require-original). `step=typed_unavailable` is normal.
- Photo GPS is read from raw EXIF attributes on the file descriptor (`ItemMetaRules.gpsRaw`); never use
  `getLatLong()` for the yes/no decision (zeroed tags read as 0°, 0°).
- PC `BatchSummary.completed(..., no_location)` and `ferry.without_location(meta, probe)`; a new upload path (Ph25b
  `root`/`p` destinations) must pass `no_location` too.
- phone.txt: `ShareGpsTest` sits after `ShareOriginalTest` (needs ACCESS_MEDIA_LOCATION; its host step grants it again);
  photo `IMG_20250104_150000.jpg` (`SHARE_FILE_NAME`, arg `shareFileName`) goes to PC-A.

## From Ph22a (for Ph22b and every later UI phase)
- **Ph22a is not finished** (branch `ph22a`, resume there): phone `BackEverywhereTest` fails because Settings does
  not scroll to "About Ferry" after Back from About (build-log Ph22a "What is left"). `main` was not fast-forwarded.
- Theme: `FerryTheme(tv = …)` only (2.1 `TvTheme`, `FerryBlue`, `FerryAmber`, `Status*` are gone). Colours:
  `MaterialTheme.colorScheme.*` or `FerryTokens.*` (success, warning/onWarning, loop/onLoop, scrim, scrimStrong,
  `scrimTile` brush, `tvBackground` brush); a NEW colour = a `FerryPalette` constant + its pair in
  `FerryPalette.textPairs`/`uiPairs` (`TokenContrastTest`). `NoColorLiteralTest` fails on `Color(0x` outside
  `ui/theme`. Violet (`secondary`) = only "the TV / TV volume"; the loop is amber (`FerryTokens.loop`) with A/B letters.
- Components in `ui/common/FerryComponents.kt`: `FerryButton`, `FerryTonalButton` (TV: neutral until focused, then
  cyan + 1.04, M235 — use them for every new TV button), `FerryIconButton(onClick, icon, desc, size, filled)`,
  `FerryChip`, `FerrySegmented(options, selected, onSelect, tones = [SegmentTone.TvVolume…])`, `FerryCard`,
  `FerryListRow`, `FerryBanner(kind)`, `Thumb(selected = null|false|true)`, `Modifier.ferryFocus(shape, FocusKind)`.
  They log nothing: pass `onClickLogged("<id>") { … }` as before. `LocalFerryTv` tells TV from phone.
- Shapes/spacing/sizes/motion: `FerryTokens.shapeXs…shapeXl`, `space4…space32`, `iconButton/Primary/Play`,
  `springFast`, `enterOverlayMs`/`exitOverlayMs` (Ph22b `FerryOverlay`), `badgeHoldMs`.
- Icons: `R.drawable.ic_<material name>` (47; list in `tools/icons/`). New icon: drop the Material Symbols Rounded
  wght500 24px SVG (github google/material-design-icons `symbols/web/<n>/materialsymbolsrounded/<n>_wght500_24px.svg`)
  into `tools/icons/` and run `python3 tools/make_icons.py`; commit both.
- Still 2.1-styled on purpose (later phases): controller buttons with own padding/colours (`IconBtn`, `TextBtn`,
  `TvKeyButton`, Stop) — Ph29b; dialogs (AlertDialog) — Ph22b; the "Saved without location" row is still plain text
  colour (B242) — Ph23 should give it `FerryTokens.warning` when it restyles the rows.
- TV About notices fit one screen at 20 sp (an earlier draft note said 15 sp: wrong, no B-row); any new TV text
  follows the 20 sp floor.
- B244: UiAutomator can keep a stale view of a Compose screen after it scrolls (UiAutomation node cache). Use
  `PhoneNav.scrollToText` (accessibility scroll + `UiAutomation.clearCache()` before each check) for any phone screen
  that must scroll to reach a text; don't add D-pad presses or swipe-backs in a scroll helper (D-pad focused the
  Settings address field and opened the keyboard). If a text "is not on screen", check a shot before blaming the app.

## From Ph22b (for Ph23 and every later UI phase)
- Dialogs: use `FerryOverlay(name, title, body, buttons = listOf(OverlayButton(tapId, label, choice = …) { … }),
  dismiss = { … })` from `ui/overlay/`; never `AlertDialog`/`Dialog` (NoDialogGrepTest; also no `Popup`/
  `DropdownMenu`/`ModalBottomSheet` under `ui/tv/`). Show it by composing it, hide it by not composing it. The overlay
  logs `dialog shown=1`, the button's tap id and `choice=`, and the dismiss choice itself: callers pass plain actions
  (no `LogDialog`/`logDialog` around it). `content = { … }` slot for a text field / progress bar. Dismiss (Back,
  scrim tap) must be the safe answer (M233).
- Every window root is wrapped in `OverlayHost.Host { … }` (MainActivity phone + TV, ShareReceiverActivity); a new
  root (Ph23's tab host lives inside PhoneRoot, so nothing to do) must keep it outermost.
- TV: first button = default, focused; buttons stacked (Down/Up move, Left/Right stay); focus is trapped in the card
  and goes back to the screen's remembered element on close (`OverlayHost.closedTick`; the TV home re-places its
  focus memory, B251 — not a focusRestorer). The TV home's memory is held while an overlay is open and ≤ 1.5 s after
  (`OverlayHost.holdFocusMemory`, B252): a screen with its own focus memory should skip memory updates while it
  holds and call `releaseFocusMemory()` once it has placed its focus. While an overlay is open the Menu and the
  screens' `TvKeys` handlers get no keys (MainActivity).
- Any TV text field that opens the keyboard must take it down when its card/screen goes away while typing (B253:
  a keyboard left up over Home eats the remote's D-pad keys; the likely cause of the old emulator-tv "key loss" B164 after
  TvPcNotFoundTest). `key_lost` records now include `dumpsys input_method`.
- `OverlayHost.closeAll("cast"|"open"|"home")` runs before a cast / open / home replaces the screen; it also closes
  the TV Menu and About panel. New screens that open from the phone should call it too.
- Logs: `key code= src= focus=<overlay|tv_menu|tv_about|screen>` at key-down + one release line with `repeat=`.
- Tests: `PhoneRemote(t)` (androidTest) sends control-API `key`s as the phone does (no emulator key loss) and casts
  a photo; `OverlayHost.focusedButton` = tap id of the focused overlay button; `TvReachabilityTest.rows()` — each TV
  phase adds its screen/overlay rows (Ph28a TV home/explorer, Ph29a player overlays, Ph30 reader, …).
- Ph22b is DONE (main 5a31985, android main run 48129998159 = run 220, started 18:27 UTC 2026-12-08). The next
  phase first confirms that run green with a verified Ferry-2.2.220 zip (fix it first if red, PO219).
- Watch: TvReachabilityTest attempt 1 of 48121988092 — update banner kept the focus after the About row when the
  Documents row arrived late (build log §Ph22b). CI "Big video" no longer installs ffmpeg for a cached file (B255).
- Ph22b-fix (B256): the TvReachabilityTest banner "watch" item was the test itself (3 Downs/3 Ups with only 3 rows
  ends on the update banner). Rows that need a card focused must not assume the Documents row is there unless they
  wait for a doc in the outbox. Branch `ph22b-fix` (94de43d, android 48137552580 [emu]); main not fast-forwarded
  unless that run is green.
- Ph22b-fix DONE: [emu] 48137552580 green (emulator-tv attempt 1); main = 6b1cb4e, main run 48141525221 (run 222)
  started 19:24 UTC — the next phase confirms it green with a verified Ferry-2.2.222 zip. Next free B-id **B257**.

## From Ph23 (for Ph24a and every later phone phase)
- Phone navigation = `MainActivity.tabs: TabNavigator` (`ui/nav/TabNavigator.kt`): `Tab { Send, Pc, Tv, More }`, one
  2.1 `Navigator` per tab, `select(tab, from)`, `back(result)`, `barVisible`. `MainActivity.nav` is now the **current
  tab's** navigator (tests' `it.nav!!.push(…)` push onto the current tab). Tab roots: `TabNavigator.root(tab)` — Send =
  `Screen.Picker(Send)` (Ph24a replaces it with the Send tab), PC = `Screen.FromPc` (Ph27a: explorer root), TV =
  `Screen.Controller`, More = `Screen.More`. `Screen.Home` is gone.
- Back: a screen's own `BackHandler(enabled = nav.stack.size > 1) { nav.pop() }` pops inside a tab; at a tab root the
  `PhoneRoot` handler (registered first, lowest priority) does other tab → Send, Send root → `finish()`. A screen that
  always handles Back itself (the picker) must call `nav.back(result)` instead of `nav.pop()` when it leaves.
  Tab roots show no top Back (`showBack = nav.stack.size > 1`).
- The bar is hidden on Welcome, Transfer and Preview (`TabNavigator.barVisible`); Ph24a's preview overlay and any new
  full-screen layer must be added there. Per-tab saved state: `rememberSaveableStateHolder` keyed tab/depth/screen.
- Send header (`ui/phone/SendHeader.kt`): status line (tag `status`), waiting banner, running-send card, stop card;
  "Other files" (B257) is in the picker's top bar for `PickerMode.Send` — Ph24a must keep both in the new Send tab.
- More (`ui/phone/more/MoreScreen.kt`): Something's wrong · UpdateBanner (when available; dot on the More tab) ·
  Settings · Guide (PC `/guide` or "Connect to your PC to open the guide") · About. Ph32 adds "Set up another device".
- Tests: `PhoneNav.sendRoot`, `waitSend(sc)`, `tab(sc)`, `select(sc, tab)` (no tap), `tapTab(sc, tab)` (taps the
  lowest node with the label: the Send/More titles have the same text), `tabLabel(tab)`. `TabsBackTest` is in
  phone.txt after PickerDiscardTest. The tour shot names `tour-home-*` are kept until Ph34 rewrites the guide (the
  guide's captions still say "Home": Ph34).
- B19: `core` `net/UnreachableTimer` (PC: `AppGraph.connection.unreachable`; TV controller: its own). "not found" only
  after 10 s of failed probes; held failures show `ConnectionState.Looking` ("Looking for <PC>…", pref `last_pc_name`).
  Debug extra `app.ferry.debug.UNREACHABLE_S` (seconds). `not_found kind=pc|tv name= unreachable_s=` is written once
  per change to "not found"; `review_logs` flags one with `unreachable_s` < 10 (G12).
- M232: `ConnectionState.NotHome(base, name)` (from `LocateResult.NotHome`, `FerryException.NotHome`); any new
  exhaustive `when (ConnectionState)` must handle it. The TV shows its PC-not-found screen for it (unchanged).
- Ph23 DONE: branch `ph23` [emu] 48173364800 green; main fast-forwarded (main run id in `docs/v2.2-progress.md`).
  The next phase confirms that main run green with a verified zip first. Next free B-id **B260**. Watch:
  emulator-api25 attempt 1 once hung 43 min in adb before any test (re-run green).

## From Ph24a (for Ph27a/Ph27b and every later phone phase)
- The Send tab is `ui/phone/send/SendScreen.kt` (also the cast pickers, `Screen.Picker(mode)`); state in
  `PickerViewModel` (`ui/phone/send/SendState.kt`, activity-scoped, key `picker-<mode>`): `selection` (PickSet =
  library order, not pick order), `album` (null = All photos), `preview` (open item id), `undo`. `PickerScreen` /
  `PreviewScreen` / `Screen.Preview` are gone.
- Gestures: one detector on the grid (`PickerGrid`, M216): tap = preview (toggle in selection mode), long-press =
  select + range drag. Tests pick cells with `SendHelpers.pick(name)` (long-press outside selection mode, tap inside;
  `SendProbe.selecting`); a plain `clickDesc` on a cell now opens the preview. `PhoneNav.tapPickerSend()` taps
  "Send N"; `PhoneNav.waitSelection` compares as a set. Compose drags: see `PickerGestureTest`.
- Preview overlay (`PreviewOverlay(items, startIndex, sel, dayLabel, onToggle, actionLabel, actionTap, onAction,
  onClose)`) is a layer, not a screen: `PreviewProbe.open/page/videoPlaying/photoScale`; it hides the bar through
  `TabNavigator.setLayer(tab, open)` (`SendScreen(onLayer = …)`). Ph27a's PC-URL preview (M236b) should reuse it
  (it takes `MediaItem`s from MediaStore today: generalise the item source, keep one player).
- Back in selection mode clears with a 5 s Undo (M233, `pick op=clear src=back` / `op=undo`); the "Discard N picks?"
  overlay is gone from the picker (B261). The album chip stays in selection mode (B260).
- Ph27b: the destination chip goes into the row with the album chip (`SendScreen`, `Row` under the top bar).
- B262: done in Ph35 ("Play on TV" in the Send tab's selection bar and preview).
- Ph24a DONE: branch `ph24a` [emu] 49141780720 green (attempt 1) after a red first main run (Undo-bar timing in
  tests, fixed with the B263 `UndoTime.ms` hook); main fast-forwarded again (main run id in `docs/v2.2-progress.md`).
  Next phase confirms that main run green with a verified zip first. Next free B-id **B264**.
- Tests that tap "Undo" set `app.ferry.ui.phone.send.UndoTime.ms` (60 s) in `@Before` and reset it in `@After` (B263).
  Watch: `ControllerTest` attempt 1 once hit a StaleObjectException in `setText` on the TV text field (attempt 2 green).
- Open: after a send from the preview overlay, `PreviewProbe.open` stayed true (build log Ph24a) — check the overlay
  and its player are disposed when Transfer replaces the Send screen (Ph27a reuses the overlay; diag lines
  `diag preview overlay shown|disposed` exist since a6380f1).

## From Ph25a (for Ph25b, Ph26a, Ph27a, Ph28a)
- `pc/fsguard.py` + `pc/fsapi.py` exist; `app.fsguard = FsGuard(RootsTable(builder), default_blocked(HERE))` in
  `make_app`. Tests swap it: `srv.app.fsguard = fs_tree.guard_for(tmp, root)` (`pc/tests/fs_tree.py` makes a generated
  tree with hidden/blocked/profile/symlink/junction entries and an `outside/` that must never be served).
- Only `FsGuard.resolve_entry(root, parts)` → `(Root, Entry|None, real path)` leads to a path; `Entry.allowed` holds
  every §8.2 rule. Ph25b's `check_dest`/`dest_rule`/`mkdir`/`search` must go through it (search: walk with
  `_listing(...)` and skip `not e.allowed`). New fs modules/handlers must keep `test_fs_readonly_grep.py` green: mkdir
  and the upload `.part` are the only writers allowed, so Ph25b will need to extend that test deliberately (mkdir in
  `fsapi.py` only, listed in the build log).
- Ph25b wires `--fs-test-root` (CI-only, CP237) into `build_roots(test_root=…)`: the test root appears as drive `T`
  ("Test disk (T:)"); off Windows the other roots are only inbox and outbox (B265). Dot-names are hidden off Windows.
- Error body: `{"result":"error","reason","message"}`; `not_found` body is byte-identical for every refusal (B266);
  `fs/list` entries have `thumb:false` until Ph25b's `fs/thumb` sets it.
- Routes live in `ROUTES_EXACT` (GET/HEAD); `test_routes_v22.py` and `test_fuzz.py` cover them automatically.
- Watch: Windows `test_routes_v22` WinError 10053 flake — the row count grew by 12 (4 fs routes × 3 methods).

## From Ph25b (for Ph26a, Ph27a, Ph27b, Ph28a, Ph31, Ph32, Ph33)
- PC capability `dest`. Upload/check-batch take `root` + repeated `p` (no root = Ferry inbox, 2.1). Answers:
  409 `{"reason":"bad_destination","message"}` (unknown/refused/missing folder, or its `.part` can't be made — never a
  redirect, nothing written) and 409 `{"reason":"bad_name","message","text"}` (M206: programs/scripts outside the
  inbox/outbox — exact text "Ferry only puts programs and scripts into the Ferry inbox."; desktop.ini/autorun.inf
  everywhere). Ph27b's "Send to Ferry inbox instead" re-sends without `root`.
- `POST /api/v1/fs/mkdir {root, parts, name}` → `{"parts","existed"}`; 400 `bad_name` (syntax, sanitize change,
  Startup/PowerShell/dot names), 409 `bad_destination` (parent), 409 `bad_name` (a file has that name), 413 > 4 KB.
  M3 per-phone folder = mkdir in `{root:"inbox", parts:[]}` then send with `root=inbox&p=<phone>`.
- `GET fs/search?root&p…&q` → `{"results":[{"parts","name","kind","size","mtime_ms"}],"truncated"}`; q 1–100 chars,
  ≤ 200 results / 5 000 folders / 5 s. `GET fs/thumb?root&p…` → `image/jpeg` EXIF thumbnail or 404 (show the type
  icon); fs/list `thumb` is true for every on-disk JPEG (B269), so a 404 on a `thumb:true` entry is normal.
- `fsguard.dest_rule(path, …)` returns plain words or None — Ph26a's `load_config(path, dest_check=fsguard.dest_rule)`
  can show the string as is (M244(2)). `fsguard.SHELL_THUMB_EXT` is the M205 constant for the Ph33 worker.
- `paths.data_dir()` exists (Ph26a imports it); `ferry.DATA_DIR` follows it and `--data-dir`. `data/temp-folders.json`
  lists chosen folders; start-up cleans their `.ferry-*.part` (`ferry.TempFolders`).
- `/api/v1/pc-bundle` serves `Ferry-PC.zip` beside ferry.py or in its parent (install folder) (B270) — Ph26c/Ph31
  must put the release zip there under that name for Ph32.
- **PC-F** (port 18771, `-e pcF 10.0.2.2:18771`) runs in the phone and TV suites with drive `T` = a generated tree
  (`make_fixtures.py fs-tree`): `Photos/Holiday 600/IMG_0001..0600.jpg` (320×240, EXIF thumbnail 160×120, taken
  2024-06-…), `Photos/2024/Beach 1..5.jpg`, `Videos/clip.mp4`, `Documents/report.pdf`, `Documents/notes.txt`,
  `Books/Sample book.epub`, `Apps/Test.apk` (fake), `Shortcut to notes.lnk`, `Send here/`, `Empty folder/`, plus hidden
  `.hidden-file.txt` and `.config/` (never listed). Its roots: inbox, outbox, T.
- Tests that need a chosen folder on the Windows pytest cells must not use the pytest temp folder (it is inside
  AppData → refused, correctly); use `fs_tree.guard_for` (own profiles_dir) or the CI workspace (B272).
- Ph25b DONE: main e35f75e, run 240 green (one emulator-phone re-run), Ferry-2.2.240 verified on `dist`. Next free
  B-id **B273**.
- Watch: `BackEverywhereTest` failed 3 of 4 phone attempts on 13 Dec at line 101 (`tap("All photos ▾")` right after
  `tapTopBack { album == null }`); not seen before Ph25b, no Android change in Ph25b. Idea to check first: whether a
  second top-Back tap (tapUntil retry / stale_retry path) reaches the Send root and leaves Ferry (Ph23 exit rule) —
  the probe shows `stale_retry=top Back #1` in the failing run.

## From Ph26a (for Ph26b, Ph26c, Ph31, Ph34)
- Settings: `data\ferry-config.json` via `config.load_config(path, fsguard.dest_rule)` → `app.config` (+ `_file`
  missing|ok|invalid) and `app.config_problems`; `config.save_config` atomic. CLI `--port/--inbox/--outbox` win over
  the file. Ph26c's first-run setup should write the file (that also turns the Run key on, B275) and its migration
  must pass inbox/outbox through `dest_rule` (CP233).
- Run key: `desktop.run_command(ferry.py)` = running pythonw + `ferry.py --background`; **Ph26c** changes it to the
  launcher form `"<Ferry>\runtime\pythonw.exe" -I "<Ferry>\launcher.pyw" --background` (design §9.1) in
  `ferry.sync_runkey`. Sync runs at start and on a window change, only when the file exists.
- Window: `app.local` (`local_api.LocalWindow`), hooks in `make_app`/`main` (`open_window`, `quit`, `restart`, …).
  `/local/quit` and `/local/open` need no token (Ph26c's `Ferry.bat` uses `/local/quit`, then the PID fallback);
  everything else POSTs with `X-Ferry-Local`. New `/local` routes: add them to `local_api.GET_ROUTES`/`POST_TOKEN`
  (test_routes_v22's `/local` rows follow those sets). Ph31 adds `/local/check-updates`, the tray "Check for
  updates" item, the update banner and shows `updates.*`/`log_detail` (B274). The page polls `/local/status` every 2 s
  while visible; `status_extra` rereads a hand-edited config.
- CP228 headless-Edge texts that only `app.js` fills: `#status_title` ("Ready" / "Not on the home Wi-Fi"),
  `#net_text` (M245 sentence), `#tv_address`, `#inbox_path`; the M245 state = `--test-adapters=none`.
- Without a console (pythonw) the console goes to `logs/console.txt`; start failures show a MessageBoxW; harness runs
  (`--data-dir`) get no tray/window/Run key (Ph26b's launcher test must not pass `--data-dir` if it wants the tray).
- `ferry.ask_running_to_open(port)` = the second-start path; `FatalError.running` marks "Ferry already runs".
- Review rule `rule_pc_program`: `tray|window|runkey … result=failed|via=failed` → G12.
## From Ph26b (for Ph26c, Ph31, Ph34)
- Layout: `package.py --layout v22` → `dist-v22/Ferry-<ver>-v22.zip` (`Ferry/launcher.pyw`, `runtime/` = embeddable
  3.14.10 pinned in `package.py` `EMBED_*`, `app-<ver>/` with `version.json` + `app/Ferry.apk`, `README.txt`,
  `LICENSES/`). **Ph26c**: add the new `Ferry.bat` + `setup_win.py` to the v22 entries (`v22_entries`; today it has no
  .bat), make v22 the default, remove `--layout` (and the 2.1 entries/`stamp`), change `android.yml` `package` (one zip)
  and `test_ci_scripts.test_package_win_gates_dist`/`test_package_v22.test_default_layout_unchanged`.
- `pc/tools/ci_win_check.py` simulates the install (unzip to `<tmp>\Ferry`, `LOCALAPPDATA=<tmp>`, writes
  `current.json` pending) — Ph26c replaces that part with the real `Ferry.bat` run and adds the CP228 Edge steps; it
  runs in the pc.yml Windows 3.13 cell and in `package-win` (same script, CP244).
- Launcher contract: `current.json` `{"app","previous","pending"}` (install step writes `pending:true` for a new
  version); `data\start-ok.json` written by ferry.py (`good_start_check`) once `/api/v1/info` answers with its version and
  the tray icon is added; `data\ferry.pid`; `data\launcher.log` (PC EVENT rows; in the log zip). Kill/rollback only while
  `pending` (B302). **Ph31** adds the swap: write `current.json` pending, start `launcher.pyw --after-update`, exit (the
  launcher already waits for `ferry.pid` with `--after-update`). Exit code 2 = ferry.py showed its own box.
- Run key (Ph26c): `"<Ferry>\runtime\pythonw.exe" -I "<Ferry>\launcher.pyw" --background`.
- `--selftest` checks `SELFTEST_MODULES` (= the real imports, `test_selftest_imports.py` fails when a module adds an
  import: add it to the list) and HTTPS to api.github.com.
- Review: an installed PC's logs (`…\Ferry\data\…`) are named "PC"; `launcher`/rollback/start-check failures are G12.
## From Ph26c (for Ph31, Ph32, Ph34)
- **Layout flipped (B333)**: `package.py` builds only the 2.2 layout, named `Ferry-<ver>.zip` (no `--layout`, no
  VERSION stamp: version.json). `android.yml` `package` uploads ONE artifact (`Ferry-<ver>[-UNVERIFIED]`); `package-win`
  downloads that same artifact (`needs.package.outputs.name`) and `dist` publishes it. Ph31/Ph32's `Ferry-PC.zip`
  for `/api/v1/pc-bundle` is still to be placed (B270). `pc/Ferry.bat` = the installer; the 2.1 `Ferry.bat`/`Ferry
  self-test.bat` are gone; `ferry.sh` stays for Linux dev runs only (not zipped).
- Old-Ferry question (B335): `POST /local/old-ferry {root, parts}` (first run only) adds a chosen 2.1 folder to
  `data\migrate-found.json`; `/local/setup-done copy_from` still accepts only folders in that list.
- `ferry.port_hint` (B334): installed copies point to `"port"` in `data\ferry-config.json`.
- Install step = `pc/setup_win.py` (in `app-<ver>\`), started by `pc/Ferry.bat` (B322). Contract: everything copied under `.new` names first, `current.json` written last (pending:true);
  `data\` never touched; `stop_running` kills only `<install>\runtime\pythonw.exe` (CP230).
- `data\migrate-found.json` `{"found":[paths]}` is written on the first install for the window's Copy/Skip question;
  `setup_win.copy_old_ferry(old, data)` copies state/config/logs without overwriting (run by /local/setup-done, B326/B330).
- `desktop.run_command` returns the launcher form for installed copies (Ph31's swap keeps it valid).
- `ci_win_check.py` runs the real Ferry.bat 3× (install, re-run, bumped copy) + headless Edge `edge_window_check(work,
  state, ids)`; add states there. Shots: `android/ci/shots_from_log.py <job log> <dir>` → `pc-window/<state>.png`.
- Window CSS: `[hidden]` now really hides (B327) — any hidden-by-attribute box relies on it.
- First run = no `ferry-config.json`: `/local/status.first_run`; the page shows only `sec_setup`; `POST
  /local/setup-done {start_with_windows, copy_from?}` ends it (writes the config → Run key). `net_hint` in status
  (M207(4)); `app.setup_done_at` starts the 10-min rule.
- Watch: on the Windows pytest cells some settings tests (Srv with a real `winreg`?) seem to leave a real
  `HKCU\…\Run\Ferry` value on the runner (ci_win_check saw `runkey result=fixed` at the first-run Done); harmless on
  a runner, but check before anyone runs the suite on a family PC. Run key writes now use `CreateKeyEx` (B332).
## From Ph27a (for Ph27b, Ph28a and every later phone phase)
- BackEverywhere line-101 flake = UiAutomation's node cache on API 34 kept the album chip's old text (B280; probe
  `cache_retry='All photos ▾' found only after clearCache` in the fixed run). `SendHelpers.tap(text)` (via
  `findText`) and `waitText` now drop the cache after 3 s. A Compose text that changes in place without a window change
  is the pattern; use these helpers (or `tapUntil`, which taps by bounds) for such texts and for chips above a grid
  that is loading thumbnails (they went stale 3× for `tap()`).
- B289: the same cache also hides a node that appeared in place (a PC folder's rows after top Back) and keeps a
  removed one (the search field after Back). `tapUntil` now drops the cache after 3 s; for "is X gone/there" checks use
  `SendHelpers.hasFresh(sel)` instead of `device.hasObject`.
- PC tab root = `Screen.PcRoot` (log `pc`), folders = `Screen.PcFolder(loc: FsLoc)` (log `pc_folder`); the tab's
  stack is the folder path (`PcExplorer.openDeep(nav, loc)` pushes every parent). `Screen.FromPc` stays only behind the
  2.1-PC row (B282). `PcProbe` (loc, listing, grid, searchHits, selected, sheetFor) for tests.
- `:core` `fs/FsModels.kt`, `FerryApi.fs*` (+ `FsUrls.path` in `net/FerryClient.kt`), `PcCaps.fs/dest`;
  `DownloadQueue.enqueue(file, Source.Fs(loc), sink)`; app `Downloads.enqueueFs`, `Downloads.fsId(loc)` (B284),
  `TransferService.ACTION_SAVE_FS` with JSON `FsSaveItem`s; `DownloadSinks.forPhoneFs` / `Place` (Pictures/Movies/
  Download `Ferry`). Ph27b's `fsMkdir` and `upload(dest)` are not written yet (shared interfaces list them).
- `PreviewOverlay(remote = { item -> absolute URL })` shows PC files (no tick, no MediaStore query); Ph28a's TV play
  from the explorer adds its action there and in the `pc_file` sheet (B281).
- CI-only `--test-flip-hash=<n>` now also flips the next n `fs/hash` answers (`Inbox.flip_down`); SaveToPhoneTest's
  not-intact row uses PC-I2's inbox (IntegrityTest only uses its trailer flips).
- Look vs mockup `phone-pc`: quick links are list rows, not tiles; no "Saved to phone" banner, the rows sit at the
  end of the root list (polish for Ph34's tour/guide pass if wanted).
## From Ph27b (for Ph28a, Ph32, Ph34 and every later phone phase)
- Destination: `UploadItem.dest` / `PreparedItem.dest` / `QueueItem.dest` (`FsLoc?`, null = Ferry inbox = 2.1 request);
  `FerryApi.checkBatch(files, batch, dest)`, `fsMkdir(loc, name)`, `PcCaps.dest`. 409s → `FerryException.BadDestination`
  / `ProgramRefused(text)` → `FailReason.BadDestination` / `ProgramRefused`; `UploadEngine.sendToInbox(ids)` /
  `SendCoordinator.sendToInbox` (row button "Send to Ferry inbox instead").
- `core/fs/SendDest.kt` (pure): per-PC-name memory (`Prefs.sendDest` JSON map), `target(...)` (M3 per-phone folder only
  for the inbox, `Prefs.perPhoneFolder`), chip text, M234 prefill. Ph32's PC chooser (M3) should keep the per-PC key.
- UI: `ui/phone/send/DestinationChip.kt` — `SendTarget` (resolve = check remembered folder, fallback inbox, per-phone
  mkdir), `DestinationChip` (Send mode only, hidden for a 2.1 PC), `FolderChooser` layer (`DestProbe.chooserOpen/At`),
  `NewFolderField`. Only the Send tab passes `rememberSendFlow(dest = …)`; shares and Other files still go to the inbox.
- Not done yet (Ph27b open items): a chip on the PC tab header
  (design §6.6, Ph32); tour/mockup comparison for `phone-folder-chooser`.
## From Ph31 (for Ph32, Ph33, Ph34)
- `pc/updater.py` = the PC self-update: `check_latest(opener)` / `download_verify(release, dest, opener)` /
  `stage(zip, install_dir, ver)` / `swap(...)` + `Updater` (`app.updater`; state via `/local/status.update`,
  actions `POST /local/check-updates`, `/local/install-update`). Constants `UPDATE_REPO = "DrSaurabh/ferry"` (M227:
  Ph34's friend-ready grep must allow-list it in `pc/updater.py`), release assets `Ferry-PC-<ver>.zip`, `Ferry.apk`,
  `SHA256SUMS` (Ph32's `PcZipFetchTest` should use the same names; digest = asset `digest` `sha256:<hex>`).
- `/api/v1/pc-bundle` (B270): a self-updated install keeps the verified zip as `<install>\Ferry-PC.zip` (B338); a
  fresh Ferry.bat install has none yet → Ph32 decides (phone falls back to the GitHub release, CP241).
- `release.yml`: dispatch only; inputs `run` (green android.yml run NUMBER on main with a verified zip) and
  `dry_run` (default true; always dry on a branch: draft under `v2.2.<run>-dryrun-<id>`, checked through the API
  with `pc/tools/release_check.py`, deleted). A real release = dispatch on `main` with `dry_run=false` — only by
  the coordinator/owner after the delivery checks; turn on "immutable releases" in the repo settings first (design
  §9.3, delivery notes). No release exists yet, so every PC logs `update step=check result=no_release` and the
  window shows "No update information yet." (CP220).
- Review: `update step=verify result≠ok` = G16; `update step=stage|swap result=failed` = G12 (Ph34: already done).
- Guide/handoff (Ph34): Settings › Updates (Check daily, Check now, Install updates automatically — only with the
  API digest, idle 10 min, no transfer), banner "Ferry <ver> is ready — Install", tray "Check for updates".
## From Ph28a (for Ph28b, Ph29a–c, Ph30, Ph32, Ph34)
- Playlists (B17): `ui/tv/Playlist.kt` (`PlayItem`, pure `Playlist.next/prev/afterEnd`), `Screen.TvPlayer(…, list,
  index)`; `TvRoot` shows `TvPlaylistPlayer(s)` = one `TvPlayerScreen` per item (`key(index)`), so each video has its
  own resume key and leaving one runs its dispose (Ph28b's "save on every stop path" includes next/prev for free).
  `PlaylistControl.rememberControl(owner, count, {index}) { go }` handles the phone's `next`/`prev` and the remote's
  ⏮/⏭ (`TvPlayerScreen(onSkip=, badge=)`), badge "First video"/"Last video" (`TvPlayerState.playlistBadge`). The
  cast video uses it too (auto-advance at the end kept for casts only). State v2 index/count = the playlist.
- TV explorer: `ui/tv/explorer/TvExplorerScreen.kt`, `Screen.TvExplorer` (log `tv_explorer`, state
  `screen:"explorer"`), folder + focus in the `TvExplorer` object (reset when opened from Home), `TvExplorerProbe`
  (roots, loc, listing, focused = `root:<id>` | `item:<name>`, message) for tests. Menu kind `EXPLORER` = Sort,
  Slideshow, Something's wrong, About (`TvMenuItem.SORT`/`SLIDESHOW`). EPUB tiles show the "TV can show…" line until
  **Ph30** wires `FsKind.BOOK` → the reader in `open()`. Ph29a's v3 `path` should come from `listing.path`.
- TV home: header "Ferry" + status chip + clock; first row `pc` (titled with the PC name) with **Browse PC**
  (`CardKind.Browse`, tap `tv_home.browse`), then the 2.1 outbox rows. First focus = Browse PC: TV tests reach Videos
  / Photos with `TvHelpers.focusCard` (Down until the row) or `toRow`; never assume `RowFocus("videos", 0)` first.
  `TvHelpers.push(screen)` opens a screen directly. `card.ok kind= opened=|shown=` on every home/explorer OK.
- Not built (B319/B320): Continue row (→ Ph28b, needs a resume store that knows the item), From phones (→ Ph32),
  category tiles in the PC row (B318), TV explorer search (slip).

## From Ph33 (for Ph34 and 2.2.x)
- `pc/thumbs.py` = the Windows shell thumbnail worker (`python -I thumbs.py`, JSON lines) + `ShellThumbs` manager
  (`app.thumbs`, Windows only, created in `main()`; `None` in `make_app`/test servers/Linux) + `ThumbCache`
  (`data_dir()\thumbs\`, LRU 200 MB). `fsapi.thumb` = EXIF first, then `app.thumbs.get`, else 404 (icon); on Windows
  fs/list `thumb:true` for every M205 extension. Request outcome `thumb ms= result=exif|shell|cache|none|busy|
  timeout|crash|bad|off`; EVENT lines `thumb ms= result=timeout|crash|off` (only `off` is a review signal, G12).
- Ph34 guide: thumbnails of photos AND videos in the PC tab come from Windows itself (first view of a folder can be
  slow; a file Windows can't picture shows its icon). Handoff: shell thumbnails on real family files (HEIC needs
  the HEIF extension from the Store; MP4 thumbnails on the CI runner: see Ph33 build log) are not provable on CI.
- Friend-ready grep (Ph34): `pc/tools/thumbs-smoke.mp4` is a generated 5 KB ffmpeg testsrc clip (no metadata).
## From Ph28b (for Ph29a–c, Ph30, Ph32, Ph34)
- Resume (B14): `ResumeRule.keepAfterStop/watched/answersResume/TICK_MS`; `TvPlayerScreen.savePosition(why)` runs on
  dispose, `ON_STOP`, the playing→not-playing edge and the 10 s tick. Ph29a's player changes must keep these paths.
  Ph30 books: design says books appear in the Continue row too — `ResumeStore.save(key, …, item = Item(name, path))`
  + `continueList()`; the row's cards are `CardKind.Continue` (opens `Screen.TvPlayer`; a book needs its own kind).
- `FerryOverlay(onKey = { e -> … })`: a key the overlay takes before its buttons (TV only; used by "Resume?").
- TV home rows now: `continue` (only when something to resume) · `pc` · outbox rows. With saved positions the first
  focus is the Continue row — tests that leave a video > 30 s in should clear `AppGraph.resume` (cleanPrefs does).
- `OpenPdf` (doc/PdfPageRenderer.kt): one open PDF; Ph30's book reader can follow the same owner pattern.
- CO10: `CastItem.takenMs`, `TvStateV2.dateAvailable` (null = older TV), `DateLine.photoOf/available`.
- Main lock: a `main` run waiting behind another shows `status=pending` (not `queued`) — check both before a ff.
- Ph29a (partial): `ControlV3` (core cast) = v3 action names/rules/whys; `typealias TvStateV3 = TvStateV2` (v3 fields
  optional); pure `FrameStep`/`SpeedRules`/`LoopRules` in `cast/PlayerRules.kt`; frozen 2.1 TV `LegacyCastReceiverV2`
  (+ `LegacyTvStateV2`) in core/src/test for Ph29b's `ControllerApi2Test`. `CastSinkImpl.route` has an interim
  `NEW_ACTIONS → ignored:no_player` guard (zoom/volume `level` already applied) to remove when the TV applies the
  rest; switch state `api` to 3 only then. Frame step log: `frame dir=-1|1 ms=` (review_logs facts read it).


## From Ph29a (for Ph29b, Ph29c, Ph30, Ph34)
- The TV reports `api:3` (`TvStates` globals use `ControlV3.API`; `TvStateV2.API` stays 2 for the 2.1 shapes/tests).
  Phone tests that waited for `api == 2` must accept ≥ 2 (ControllerTest adapted).
- v3 player actions (`scrub`, `frame`, `speed`, `loop`) are answered synchronously from the main thread
  (`CastSinkImpl.playerV3`, ≤ 2 s; B355): `ignored:loop_too_short`, `ignored:passthrough`, `no_player`. `front` still
  answers `no_player` and `foreground` is null — Ph29c replaces both (M201).
- `PlayerHost` owns the v3 player state: `frames` (FrameStep), `loop` (LoopRules), `speed`, `frameMode`, `stepSlow`,
  `loopMarks`; `userSeekTo()` is the user-seek path (clears a loop outside [A, B]). Tests read `stepPts` /
  `lastFramePtsUs()` (PTS from the metadata listener).
- B356: EXACT shows the first frame with PTS ≥ target on ExoPlayer; `FrameStep(atOrAfter = true)` targets
  `+0.5 / −1.5 × interval` (M210's `+1.5 / −0.5` kept behind `false`).
- TV Menu `Reg` has `adjust(item, dir)` for ←/→ on a row (video Speed). Video Menu order: zoom, frame, play_speed,
  loop_start, loop_end, loop_clear, wrong, about (Ph30 books: add Text size the same way).
- State v3 filled by Ph29a: speed / loop / frame_ms (video on show), zoom min/max/kind (views: 1–4, "view"),
  playlist {index,count} (outbox player), overlay "menu"|"about", `path` (explorer breadcrumb). Not filled: `book` (Ph30),
  `foreground` (Ph29c).
- Fixture `android/ci/fixtures/frame-counter.mp4` (PC-D outbox, 30 fps, 20 s, GOP 1 s); `PlayerV3Helpers.withClip`
  opens it with the phone's `open`.

## From Ph29b (for Ph29c, Ph30, Ph34)
- Phone controller v3 parts are gated by `ControllerStateMap.v3(st)` (state `api ≥ 3`); a 2.1 TV keeps the 2.1 rows.
  Ph29c's "Open Ferry on the TV" banner belongs in `ControllerScreen` above the card (design §5.2.1: replaces 2–4 when
  `foreground == false`); `ControllerApi2Test` is the place for its "hidden on a 2.1 TV" row.
- All phone commands go through `ControllerViewModel.send` (serial `CommandChannel`, CS12) or `sendLatest`
  (conflated slot per action). Ph29c's `front` should use `send` too.
- `ZoomVolumeControl` already reads `zoom.kind == "text"` (label "Text size 130 %", range 0.8–2.0, Fit = 100 %):
  Ph30 only has to fill `zoom {kind:"text", min, max, level}` in the TV state for books.
- New tap ids: `controller.slider_mode_zoom|volume`, `controller.slider_drag`, `controller.slider_tap`,
  `controller.more_open|more_close`, `controller.frame_back|frame_fwd`, `controller.speed`, `controller.speed_<v>`,
  `controller.speed_chip`, `controller.loop`, `controller.loop_chip`, `controller.loop_set_a|set_b|clear`,
  `controller.pad_pinch`, `controller.mute`, `controller.zoom_fit`. Event `slider mode= start= end=` (one per gesture).

## From Ph29c (for Ph30, Ph32, Ph34)
- The TV's cast receiver is holder-counted: `CastReceiverHost.hold(ctx, holder)` / `release(holder)` (holders
  `activity`, `standby`). On a **real** TV (`DeviceMode.isTv` without the debug UI override) `TvStandbyService`
  (FGS `specialUse`) holds it from the first `onStart` (or `BOOT_COMPLETED` with `tv_opened_once` + switch on) until
  the process dies; the API 25 tv_mode suite and the phone loopback keep the 2.1 activity-only lifetime (B368).
- `CastReceiverHost.listening` = server up **and** Ferry in front (tests keep waiting on it); `serverRunning` = server
  up; `inFront` = activity started; `resumed`. Not in front: `state` = `{api:3, app, device, foreground:false}`,
  `front` → `TvFront.front()`, everything else → 409 `not_in_front` (`CastReceiverServer(inFront=)`).
- Ph32 "front before cast": `cast/FrontFirst.ensure(client)` (front → wait ≤ 5 s for `foreground:true`) is already
  called by `CastService` before `cast` and by `ControllerViewModel` before an `open`; copy-to-TV should call it too.
- Phone: `ControllerView.notInFront` hides card / slider / pad; `FrontBanner` in `ControllerScreen`; blocked TVs in
  `Prefs.frontBlockedTvs` (by host). Tap ids `controller.front`, `controller.front_blocked_ok`; TV `tv_menu.standby`.
- TV Home menu = wrong, about, **standby** (B366) — tests that list the Home menu must expect three rows.
- Host step `front_check ok|any` and `appops_overlay allow|deny` in `run_instrumented.sh` (B369); Ph34 guide: the
  phone can open Ferry on the TV; on Fire OS 8 sticks that block it the phone shows the remote steps once (M242).

## From Ph30 (for Ph32, Ph34 and 2.2.x)
- Books: `Screen.TvBook(name, url, key?, fsLoc?, outboxId?, size, mtimeMs, cast)`; `Screen.TvDoc.of(name, url)` picks
  the reader for `.epub`. `BookLoader` keeps verified books as `cacheDir/books/<sha256>.epub` (newest 5); a known
  `key` opens the cached copy, else re-downloads and must hash to it. Phone casts are unverified (B381): **Ph32**
  should hand the phone's `X-Ferry-Sha256` into `TvBook.key` (or verify in `BookLoader` like `fsHash`) and open
  "From phones" PDFs/EPUBs with `Screen.TvDoc.of`.
- Positions: `AppGraph.books` (`BookStore`, prefs `books` / `book_items`); Continue row cards with keys
  `book:<sha256>` (CardKind.Continue, `card.ok kind=book opened=tv_book`). Tests clear it in `cleanPrefs`.
- TV state for a book: `screen` doc|cast_doc (B384), `book {title, percent}`, `zoom {kind:"text", 0.8–2.0}`,
  `page {chapter, chapters}`. Menu kind `BOOK` = Text size, Something's wrong, About (Chapters slipped, B382).
- Test evidence: `TvBookState` (ready, spine, fraction, textZoom, footer, message, settings, requests), `BookProbe`.
  `EpubFixtures` (androidTest; a copy of core's test builder) + `install(bytes)` puts a book straight into the cache.
- Ph34 guide: EPUB books open on the TV from Browse PC / the outbox / the phone; ←/→ turn pages, Menu › Text size;
  the place is remembered (Continue row). Locked (DRM) books say so. Handoff: Amazon WebView on Fire OS 6/7 is judged
  from `book event=open|page` lines (review facts "EPUB books on the TV").
## From Ph32 — PARTIAL (for the Ph32 resume, Ph34)
- Ph32 is **not done**: branch `ph32` (head 1a1703f, fast jobs green) holds pieces nothing reaches yet; resume from it
  (rebase onto origin/main), read the build-log Ph32 section "What is left". No `[emu]` run yet, main not touched.
- Built (unwired): `core/setup/SetupServer.kt` (+ `SetupPage`, `FileRangeSource`), `core/setup/PcZipFetch.kt`
  (`fromGitHub`, `fromPc`, `PcZipStore`, `HttpGetter`/`Got`), `core/setup/OkHttpGetter.kt`, `core/cast/ReceivedFiles.kt`
  (TV copy download, hash required; `list`/`kindOf` for From phones), `core/discovery/ChooserDefault.kt` (M3),
  `CastRequest.COPY`, app `setup/SetupHost.kt`, `ui/phone/more/SetupDeviceScreen.kt`, `CastFiles.copy`.
  `HttpResponder.html/redirect/file(extra)` are live API additions (defaults keep old callers unchanged).
- GitHub calls from the phone use a plain OkHttp client (`SetupHost.getPcZipFromGitHub`): never `AppGraph.httpClient()`
  there, it adds the device name/id headers.
- Live behaviour change already on the branch (needs the `[emu]` proof before ff): phone document/book casts are hashed
  first and the TV verifies cast books (`EpubReaderTest` phone-cast rows, if any, should now log `verify result=ok`).
- B386: `CastFile.sha256` → `X-Ferry-Sha256: <hex>` on the phone's cast answers; `CastFiles.document` hashes
  documents/books ≤ 200 MB; the TV `BookLoader` verifies cast books against it (B381 closed for 2.2 phones). The copy
  path must build its `CastFile` with `sha256` too (ReceivedFiles refuses a copy without it).
- `CastFileServer` and `SetupServer` both default to port 8767 (CastFileServer falls back over 9 ports). If the setup
  screen and a cast can run at once, give SetupServer `portFallback` too and show the bound port in the address.
- Ph34 friend-ready grep: `core/setup/PcZipFetch.kt` holds `REPO = "DrSaurabh/ferry"` (M227, like `pc/updater.py`):
  allow-list it.
- Next free B-id **B388**.

## From Ph32 — resume (for Ph34 and 2.2.x)
- Handoff lines for `docs/v2.2-handoff.md` (Ph34 writes the file; Ph32's Done item, CP249): **What CI does not prove
  (Ph32)**: (1) "Get the PC program" from the real GitHub release (CI uses fake HTTP; the release must carry the API
  `digest`, B387); (2) the Fire TV installer confirm after "Update Ferry on the TV" (system window, remote OK, M242);
  (3) the M3 choosers with two real PCs / TVs (the emulators answer no broadcast from the host PCs, so the chips never
  show in CI; `ChooserDefaultTest` covers the rule); (4) copies of several GB on a real stick (storage, time).
- New events: `copy` (both; Ph32 review rule G12 on `result=failed`), `remote_needed` is now `both` (phone:
  `reason=installer`). New outcome O17. New taps: `more.setup`, `setup.pc|tv|phone|get_pc_zip`, `browse.copy`,
  `controller.update_tv`, `controller.choose_tv`, `send.choose_pc`, `pc.choose_pc`, `pc_chooser.pick`,
  `tv_chooser.pick`, `tv_copy.hide|ok`, `tv_update.hide|ok`, `tv_home.received`. Overlays: `tv_copy`, `tv_update`,
  `pc_chooser`, `tv_chooser`.
- TV state `accepts` / `copy` (B388): a phone must check `TvFeatures.canCopy/canInstall`, never `api` alone.
- `SetupHost` now gives the setup server `portFallback = 9` (B393): the address on screen carries the bound port.
- Shots for the guide/tour: `setup-device` (phone, SetupServerTest), `tv-home-from-phones`, `tv-copy-overlay` (TV,
  TvReachabilityTest). The guide uses `setup-device`.

## From Ph34 (for the code audit and 2.2.x)
- **Read `docs/v2.2-handoff.md` first**: unproven items, slips, release steps (the X2 gap B396 was built in Ph35).
- Friend-ready check: `tools/tests/test_friend_ready_grep.py`. New user-visible text must pass it; a new example address
  goes into `EXAMPLE_ADDRESSES`; a new guide picture must be taken by an androidTest `Shots.take`.
- A new signal or outcome row in `docs/v2.2-log-events.md` needs a rule and, for a signal, a case in `SIGNAL_CASES`
  (`test_review_logs.py`); outcome rows are tested from the table itself.
- `hasObject` waits for text that appears in place are the B289 flake (now also `SetupServerTest`, B399): use
  `SendHelpers.hasFresh`.
- Next free B-id **B422**.
- Ph35: anything another tab wants on the TV goes through `CastViewModel.pending` (`TvPending`); the controller hands it over.
  `TvOpen` builds every `open` for PC files (body limit, resume date). A test that pushes a screen and then presses Back must
  wait until that screen is drawn (B400).
- B7: every list sent to a TV goes through `TvOpen.window` / `fit` (64 KB limit). In `AppGraph` a value is named `app`: use
  imports there, not `app.ferry…` paths. Phase branches need `git push -u origin <branch>` the first time.

# 2.3

## From R2 (for the 2.3 feature phases)
- `PreviewOverlay(resumeKey = …)`: any viewer of another device's files gets "Continued from" by passing
  `ResumeRule.key(name, size, mtimeMs)` from the entry itself. Never save a place by asking the shown page for its key:
  `PreviewPlace` holds the key of what the player has.
- Tests on a playing video: set `Configurator.waitForIdleTimeout` low (see `PreviewResumeTest`), or a line that lives 8 s is gone
  before UiAutomator looks. `PreviewProbe.player` gives the player (main thread).
- PC-F has `Photos/Films` (two 2-minute videos). `Videos` stays a one-video folder for the TV tests.
- The build machine's ffmpeg may replace the asked x264 preset; read its output and write the settings really used.
- A docs-only push starts no android run: the `[emu]` tag must be on a commit that touches `android/`, `pc/` or `tools/`.
- Next free B-id **B428**.
