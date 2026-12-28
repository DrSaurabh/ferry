# Ferry v2: live status

**CURRENT (28 Dec 2026, 12:30 UTC): 2.2 was delivered (2.2.371). Now 2.3, one delivery with the repairs in it. Code: 26 of 27 phases in main 11fd858 (Ph59 and Ph60 too, nothing slipped); Ph61, the finish, is nearly done. Main's android run 52282594387 is RED (time limit of `emulator-phone2`; one known flaky download test on Windows), pc green, so there is no zip of 11fd858. The repair and all of Ph61 and `sendruns` are merged on branch `ph61-browse` (code db4f073 = `ph61-all` a70174c plus B688), `[emu]` run android 52296055937: READ FIRST; also android 52293080813 and pc 52293080924 of `ph61-all`. Green: its id into `rule0.md`, fast-forward main to `ph61-browse`, wait for main's verified zip, `snapshot/v2.3-pre-audit`, then the code audit. Details: `docs/build/2.3/ph61.md` ("What is left"), `docs/v2.3-progress.md`. The log review of 2.2 and the owner's notes are private and not in this repo. Everything below is older.**

_Updated: 2026-12-23 ~07:00 IST (scheduled run 23 Dec 01:22 UTC). **Ferry 2.2 is DELIVERED: Ferry-2.2.371** (main 8f72b1c; android #371 = 51211282967 and pc #138 = 51211283020 green on attempt 1; zip on `dist` 3a05102, sha256 7c4e5801…, integrity and APK hash checked; user messaged 23 Dec 01:25 UTC). Run lock = DELIVERED, scheduled task switched off. **NEXT (needs the user):** install and use 2.2 for a few days → logs zip → review (F30, `tools/review_logs.py`); go through the decisions; two answers wanted: publish on GitHub Releases (PC self-update; turn on immutable releases first) and a remove button for files on the TV (H204). Free ids: **B423+, H205+**. Read `00-HANDOFF.md` first in a new session._

## Morning summary (for the user)
**28 Dec (afternoon, automatic run): 26 of 27 building steps of Ferry 2.3 are finished, and the last one is nearly done.** All of this was tested on test phones, a test Fire TV and test PCs, not yet on your own devices.
- **Ferry runs from a pen drive.** On another PC you start it from the drive, without installing. It ends when you close its window or pull the drive out, and leaves only the files you received, in that PC's Downloads. On other Wi-Fi its window tells you that anyone there with Ferry can look through that PC. Not yet tried with a real pen drive.
- **Music and saved web pages on the phone:** tap one on the PC to play or read it. Web pages are shown without scripts and never go to the internet. Text files with simple formatting (Markdown) are shown with headings and lists. Nothing had to be left out of 2.3.
- **A real fault found and repaired:** in rare cases a send could wait for ever although nothing else was being sent.
- **Also repaired:** some messages about failed sends were shown in green, as if all were well. Buttons and messages now use the same word for the same thing everywhere.
- **Not finished:** the last full test of the main version did not pass, mainly because one test ran out of time. The repair is built and in its own full test now; the next run reads the result.
- **Next:** that test, then the code check (2 to 3 runs) and the one delivery.
- **Nothing for you to do.** Please don't install or test anything yet.

**28 Dec (morning, automatic runs): 24 of 27 building steps of Ferry 2.3 are finished.** All of this was tested on test phones, a test Fire TV and test PCs, not yet on your own devices.
- **Delete sent photos from the phone:** after a send to the PC, the Done screen can offer to move the sent photos and videos to the phone's trash. Ferry first compares each one with the copy on the PC, and then Android itself asks you. It needs Android 11 or newer. Nothing is ever deleted on the PC.
- **Reading and previews on the phone:** tap a PDF, text file or book on the PC to read it on the phone, with page turns and Continue reading. The ⋮ beside a file has the other choices.
- **The TV joins in fully:** it can look inside your PC, phones and other TVs, open shortcuts, receive files from any device, and send a file it has received to another device. You can give it a name.
- **The new guide:** 11 short moving picture cards inside the phone app, with "Try it" buttons, plus a Help screen. It works without the PC.
- **A fault found and repaired:** a PDF page on the phone only turned after a very long swipe.
- **Next:** running Ferry from a pen drive, and showing music and web pages on the phone. Those two may be left out if they don't work well in one run. Then one finishing step, the code check (2 to 3 runs) and the one delivery.
- **Nothing for you to do.** Please don't install or test anything yet.

**27 Dec (afternoon, automatic run): 19 of 27 building steps of Ferry 2.3 are finished.** All of this was tested on test phones, a test Fire TV and test PCs, not yet on your own devices.
- **Books and text on the TV now turn real pages.** The tests first showed lines still being cut at the edge of the page; the cause was found and repaired. OK on the remote opens a reading bar with text size, chapters and "Go to". PDFs can be shown as a whole page or in full width.
- **One limit:** if your Fire TV stick has an old built-in browser part, a very long chapter (more than about 400 pages) scrolls instead of turning pages, and a line can be cut there. Your logs will show which version the stick has.
- **Send to any device:** on the phone you choose the PC, another phone or the TV before you send. Files go only to the device that was shown when you tapped Send.
- **The phone's PC tab is now called Devices.** You can look inside another PC, phone or TV there, and open shortcuts to files and folders on the PC.
- **Your phone's Downloads** can be looked at by other devices while Ferry is open, if you allow it. Ferry asks once.
- **Install from a pen drive:** the Ferry window can put Ferry on a drive, to install it on another PC.
- **Also repaired:** when you had scrolled to the end of your photos, closing a large preview made the list lose its place.
- **Next:** the button that deletes sent photos from the phone, and reading and previews on the phone. About 2 to 4 more building runs, then the code check (2 to 3 runs) and the one delivery.
- **Nothing for you to do.** Please don't install or test anything yet.

**26 Dec (morning, automatic run): 11 of 27 building steps of Ferry 2.3 are finished, and a twelfth is built and in its last test.** All of this was tested on test phones, a test Fire TV and test PCs, not yet on your own devices.
- **The Ferry window on the PC has a new page, Devices.** It shows the other Ferry devices at home. You can choose or drop files to send to them, look inside them, and save files from them to this PC, each one checked.
- **The phone answers while Ferry is open on it:** another device can look at its photos and videos and send files to it. A short notice says what arrived. Damaged or broken-off files are not kept.
- **Saving to the phone** now keeps the file's date, and also works on old phones (Android 7.1 to 9).
- **Shortcuts on the PC:** the PC part is ready, with programs, network places and Windows' own folders refused. The phone and TV get their part in later steps.
- **Built, not finished: one send belongs to one device.** Files go only to the device that was shown when you tapped Send; a second send waits as "Next: ...". It goes in only when every test has passed.
- **Next:** finish that step, installing from a pen drive, then choosing any device to send to on the phone. At this pace about 4 to 6 more building runs, then the code check and the one delivery.
- **Nothing for you to do.** Please don't install or test anything yet.

**26 Dec (early morning, automatic run): building Ferry 2.3 has started; 3 of 27 steps are finished and a fourth is nearly there.** Nothing new to see yet; this is the groundwork.
- **Your update is tested every time now:** each new build is installed over 2.2.371 on a test phone, a test Fire TV and a test PC. Settings, names, received files and the places where you stopped were all kept.
- **The part that will let phones and TVs receive files** is built and tested. A 2 GB file went through with very little memory and arrived identical; broken-off transfers left nothing behind. This was on test computers, not yet over real Wi-Fi.
- **The PC program knows itself** (a lasting identity, and a name you can choose in its window), so that a file can't land on the wrong device. Built, waiting for its last test on test phones and TVs.
- **Sending files from the Ferry window on the PC** by choosing or dropping them: tried out on a Windows test machine, it works.
- **Next:** finish that fourth step, then device-to-device sending. At the present pace about 7 to 10 more runs of building, then the code check and the one delivery.
- **Nothing for you to do.** Please don't install or test anything yet.

**23 Dec (morning, automatic run): Ferry 2.2 is delivered.** The final build **Ferry-2.2.371** passed every automatic test on phone, Fire TV and PC (not yet tried on your real devices). The message in the chat has the download link, the install steps, what's new and the decisions to review. The hourly automatic runs are switched off.
What's next for you: install it, use it for a few days, and send the logs zip. Two questions to answer when you like: may Ferry be published on GitHub Releases (so the PC can update itself), and do you want a remove button for files copied to the TV?

**23 Dec (night, automatic run; 20:22 UTC run):** the last build step and the code check are finished:
- **Play on TV from the phone**: the PC tab and the Send tab now have "Play on TV" / "Show on TV" for videos, photos, PDFs and books, and a slideshow for a folder.
- **Code check**: two independent reviewers went through Ferry 2.2, all confirmed faults were fixed, and a third check looked at the fixes. They reported no fault that could damage or overwrite your files on the PC or phone. Examples of what was fixed: showing more than about 340 photos at once on the TV used to be refused; now Ferry takes as many as fit and says how many; the TV shows folders with more than 500 files completely; Ferry starts even when a chosen folder is on an unplugged drive; an update that fails is not tried over and over.
- Every automatic test passed. Ferry 2.2 is now in the main version and the zip is being built and tested one last time; when that passes, the next automatic run sends you the message with the install steps.
Nothing for you to do.

**22 Dec (night, automatic run):** the last planned build step is finished and in the main version (test build **Ferry-2.2.359** passed all automatic tests on phone, Fire TV and PC; two phone tests passed only on their automatic second try, and the cause is looked into next):
- **The guide** is rewritten for 2.2 with 32 fresh pictures, in the order PC → phone → TV, and the messages in Ferry use plainer words.
- **Logs**: every new feature is now covered by the log review, so problems can be found from your logs.
- Buttons and texts were corrected for small phones with large text.
- **Something was missing:** from the phone's PC tab you can't yet send a video, photo or book straight to the TV ("Play on TV"). You asked for this, so it gets one extra build step before the code check. (Browsing the PC on the TV itself already works.)
Nothing for you to do. Left: that extra step, the code check, delivery.

**22 Dec (third day run, started by hand):** one more build step finished and in the main version (test build **Ferry-2.2.353** passed all automatic tests on phone, Fire TV and PC):
- **Set up another device** (in More): the phone itself hands out Ferry to a new phone or Fire TV, and the PC program (fetched from GitHub and checked by its fingerprint).
- **Copy a file to the TV** (APK, PDF, book) from the phone, checked to arrive intact; the TV shows a **From phones** row, and the phone can **update Ferry on the TV**.
- When there is more than one PC or TV, a small chip lets you choose; the choice is remembered.
Nothing for you to do. 25 of 26 build steps done; left: the final logging/guide step, then the code audit and delivery.

**22 Dec (second day run, started by hand):** one more build step finished and in the main version (test build **Ferry-2.2.339** passed all automatic tests on phone, Fire TV and PC), and the next one is started:
- **Books (EPUB) on the TV**: books open on the TV from Browse PC, the outbox, and from the phone, remember where you stopped, and show in the Continue row. Books are shown safely: they cannot fetch anything from the internet. The chapter menu inside a book is left for a later version (allowed by the plan).
- Started: the **Devices** step (setting up a new phone from your phone, copying files to the TV). The groundwork is built and passed its quick tests; nothing visible yet. Files sent from the phone to the TV are now checked to be intact.
Nothing for you to do. 24 of 26 build steps done; left: finishing Devices and the final logging/guide step, then the code audit and delivery.

**22 Dec (day run, started by hand):** two more build steps finished and in the main version (test build **Ferry-2.2.331** passed all automatic tests on phone, Fire TV and PC):
- **The phone remote for the new TV player controls** is finished: one Zoom | Volume slider, a "More controls" area (one frame back/forward, speed, A–B loop), and dragging along the video. The touch pad now stays big enough on small phones even with More controls open.
- **Ferry can open itself on the TV from the phone**: the TV keeps a small listener running after you leave Ferry (and after the TV restarts), and the phone's "Open Ferry on the TV" brings Ferry back to the screen. If the TV doesn't allow it, the phone shows the remote buttons to press once. A new switch in the TV's Menu turns this on or off.
- While Ferry is not on the TV screen, the TV refuses everything except "what are you showing" and "come to the front", so nothing can play on it unseen.
Nothing for you to do. 23 of 26 build steps done; left: books (EPUB) on the TV, the Devices tab (phone setup server, copy to TV), and the final logging/guide step, then the code audit and delivery.

**22 Dec (night):** one more build step finished and in the main version (test build **Ferry-2.2.321** passed all automatic tests on phone, Fire TV and PC), and the next one is mostly built:
- **New TV player controls** are finished on the TV side: set zoom and volume to an exact level, frame by frame forward and back (checked to move exactly one frame), playback speed, and an A–B loop. They are also in the TV's Menu.
- **The phone remote for these controls** is built and passed its own tests: one Zoom | Volume slider, a "More controls" area (frame, speed, loop), and dragging along the video. One phone test (the touch pad must stay big enough on small screens) was still being checked when the night ended, so it is kept aside until next night.
Nothing for you to do. 21 of 26 build steps done.

**21 Dec (night):** a very good night — three more build steps finished and in the main version (test build **Ferry-2.2.310** passed all automatic tests on phone, Fire TV and PC):
- **The new TV screens**: browse the whole PC from the TV, previous/next video in a folder, and the new TV home.
- **TV resume**: the TV remembers where you stopped a video (saved every 10 s and whenever playback stops); a new **Continue** row on the TV home, and the remote's Play button answers "Resume?".
- **Real thumbnails on the PC tab** for videos and pictures Windows can preview, made by a separate helper that can never freeze or crash Ferry (if it misbehaves, Ferry shows the plain icons).
- Started: the new TV player controls (zoom and volume levels, frame by frame, speed, A–B loop) — the groundwork is built and tested, nothing visible yet.
Nothing for you to do. 20 of 26 build steps done.

**20 Dec (night):** a good night — three build steps finished and in the main version, a fourth built and tested:
- **Choosing a PC folder to send to** from the phone is finished: a "To: PC › folder" chip, a folder chooser and New folder. Last night's failing phone test was the test reading too early, not a Ferry fault (fixed).
- **The new one-click PC install** is finished: the Ferry zip (test build **Ferry-2.2.291**) now brings its own Python, Ferry.bat sets everything up, never touches your received files or settings, and finds your old Ferry 2.1 folder to copy its settings (or lets you pick it).
- **Ferry on the PC can now update itself**: it checks for a newer version once a day, shows an Install button, and only installs a download whose fingerprint matches; your files and settings are never touched, and a failed update puts the old version back.
- **The new TV screens** (browse the whole PC from the TV, previous/next video, new TV home) are built and passed every automatic test; they go into the main version first thing next night. Searching on the TV is left for later (allowed by the plan).
Nothing for you to do. 17 of 26 build steps done. (The runs of 17–19 Dec did not start; nothing was lost.)

**16 Dec (night):** four build steps worked on, two at a time:
- **Phone's PC tab is now in the main version**: browse the whole PC from the phone (drives, folders, sort, search, preview) and save files to the phone, each checked to be intact. Last night's failing phone test was a fault in the test (it read an out-of-date copy of the screen), not in Ferry.
- **The PC package now brings its own Python** (Python 3.14, checked by its fingerprint), with a small starter that checks Ferry really started — tested on a real Windows machine in the cloud. Your current zip still installs the old way until the next step is finished.
- **Test build Ferry-2.2.264** passed all automatic tests on phone, Fire TV and PC.
- Started, not finished (kept aside, safe): **choosing a PC folder to send to** from the phone (a "To: PC › folder" chip, a folder chooser, New folder), and the **new one-click PC install** (Ferry.bat sets everything up, never touches your received files or settings, and copies your old settings from Ferry 2.1). The cloud tests already caught and fixed two real PC bugs in it.
Nothing for you to do. 14 of 26 build steps done.

**15 Dec (night):** two build steps worked on side by side:
- **The PC program** is finished and in the main version (test build Ferry-2.2.251 passed all automatic tests on phone, Fire TV and PC): a Ferry icon in the Windows tray, a small Ferry window with settings (start with Windows, port) and the address for adding a device, and a settings file Ferry never overwrites by itself.
- **The phone's PC tab** — browse the whole PC from the phone (drives, folders, sort, search, preview) and save files to the phone, each one checked to be intact before it is kept — is built and passed every automatic test except one of its own new phone tests (opening the Photos folder); that is fixed first next night, and only then does it go into the main version.
- The wobbly phone test from last night was a fault in the test (it read an out-of-date copy of the screen), not in Ferry; fixed.
Nothing for you to do. 12 of 26 build steps done (13 once the PC tab lands).

**14 Dec (night):** three more build steps finished and in the main version (test build Ferry-2.2.240 passed all automatic tests on phone, Fire TV and PC):
- the new **Send tab** on the phone: tap a photo to see it big, long-press and drag to pick many, pick a whole day, switch albums without losing picks; clearing picks with Back can be undone for 5 seconds;
- the PC side of **browsing the whole PC** from the phone and TV: Ferry lists folders and files, shows photo thumbnails and can search — read-only, and it never shows hidden or system places;
- choosing **which PC folder** to send to: Ferry refuses system folders and program files and never overwrites a file.
Nothing for you to do. One phone test was wobbly tonight (passed on re-run); it is checked first next time. 11 of 26 build steps done.

**8 Dec (evening):** all pop-up questions are now Ferry's own panels that work with the TV remote (first button already selected, Back always means the safe answer) — finished and in the main version (test build Ferry-2.2.220 passed all automatic tests on phone, Fire TV and PC). While fixing the last TV test, a real TV bug was found and fixed: after the "PC not found" card, the on-screen keyboard could stay open and swallow the remote's arrow keys. A wobbly TV test (it assumed the Documents row was always loaded) was also fixed. 7 of 26 build steps done; next is the new bottom bar on the phone (Send · PC · TV · More).

**8 Dec (night):** the new dark "Ferry Night" look is now finished and in the main version (test build Ferry-2.2.207 passed all automatic tests on phone, Fire TV and PC). The test that kept failing was a fault in the test itself (it looked at an out-of-date copy of the screen), not in Ferry. Next piece started: all pop-up questions (for example "Cancel the transfer?", "Resume?") are being rebuilt as Ferry's own panels that work well with the TV remote — first button already selected, Back always means the safe answer. It works on the phone; on the TV two tests still fail, so it is kept aside until fixed. 6 of 26 build steps done.

**Progress page** (Refresh button): artifact slug `78744174-8d8c-4112-8868-011037b3874b` (https://claude.ai/artifact/FshmiE6KVBbzWJcAmwkZVU). The page reads db doc `progress/current`; update it with ONE `db_write` (merge, ifVersion from `db_get`) as the last action of each run — see handoff §0.3. Never use publish/edit/declare artifact tools in a run (they wait for approval).

## Stage A (build 2.1)
- [x] A0 research → `docs/v2.1-00-research.md`
- [x] A1 requirements → `docs/v2.1-01-requirements.md` rev 1 (B2 wording per H70)
- [x] A2 design → `docs/v2.1-02-design.md` rev 0 (commit fd9395c); decisions H61–H76
- [x] A3 design audit (2026-11-24 day session, hands-free): brief `docs/v2.1-audit-brief.md`; Sonnet S1–S16 + Opus O1–O17 → 33 confirmed → design **rev 1 = §13 M1–M25**; independent re-check (Sonnet) C1–C15 + D1–D4 all fixed; requirements rev 3; decisions H77–H93; dispositions `docs/v2.1-03-design-audit.md`; snapshot branch `snapshot/v2.1-design-rev0` (tag pushes are blocked by the proxy — use branches). Original plan was: write `docs/v2.1-audit-brief.md` (who/priorities/non-goals + VISION.md + where things are); reviewer 1 **Sonnet** focus: Android/Fire OS platform feasibility, correctness, data safety, tests (→ `docs/v2.1-03a-design-audit-sonnet.md`); reviewer 2 **Opus** focus: vision alignment, simplicity/UX for a non-developer, scope/over-engineering, battery, logging usefulness (→ `docs/v2.1-03b-design-audit-opus.md`); run one after the other, independent; then dispositions → `docs/v2.1-03-design-audit.md` + design rev 1.
- [x] A4 plan → `docs/v2.1-04-code-plan.md` (rev 0, phases + CP101–CP130)
- [x] A5 plan audit: Sonnet PS1–PS21 + Opus PO1–PO18 → `docs/v2.1-05-plan-audit.md` (38 confirmed, PS19 deferred to real logs); independent re-check `docs/v2.1-05c-plan-recheck.md` (E1–E12 fixed, second check F1 fixed) → **plan rev 2**, requirements rev 4 (L6), design §14, decisions H94–H99, CP131–CP145, phase brief rewritten for 2.1; snapshot branch `snapshot/v2.1-plan-rev0`
- [x] **A6 code**: Ph11a ✅ (main run 45342133664), Ph11b ✅ (45446091957, Ferry-2.1.114), Ph12 ✅ (45459451664, Ferry-2.1.118), Ph13 ✅ (45508999413, Ferry-2.1.126), Ph14 ✅ (46286561241, Ferry-2.1.137), Ph15 ✅ (46294569939, Ferry-2.1.143; main 18b5d98 run 46300756313, Ferry-2.1.146), Ph16 ✅ (main 3e5bda1 run 46311373713, Ferry-2.1.149), Ph17a ✅ (main 06af7dd run 46319976825, Ferry-2.1.152), Ph17b ✅ (main e775459 run 46328216971, Ferry-2.1.155; records 4322273), Ph18 ✅ (main b9df5de run 46485266156, Ferry-2.1.166; records b538c76), Ph19 ✅ (main d38ef29 run 46532276383, Ferry-2.1.174). **A6 done.** Phases in order Ph11a → Ph11b → Ph12 → Ph13 → Ph14 → Ph15 → Ph16 → Ph17a → Ph17b → Ph18 → Ph19, each by one phase agent (Opus) following `docs/agents/phase-brief.md`, branch = phase id, CI green, fast-forward to main; record in `docs/v2.1-06-build-log.md` 
- [x] **A7 code audit** DONE. Brief `docs/v2.1-07-audit-brief.md`. ✅ Sonnet CS1–CS17 (`docs/v2.1-07a-code-audit-sonnet.md`, 1H/6M/10L). ✅ Opus CO1–CO22 (`docs/v2.1-07b-code-audit-opus.md`, 1H/11M/10L). ✅ Snapshot branch `snapshot/v2.1-pre-audit-fixes` (= 0687872). ✅ Opus fixer: triage `docs/v2.1-07-code-audit.md` (32 confirmed+fixed / 3 rejected / 4 deferred; main run 181). ✅ Re-check (Sonnet) `docs/v2.1-07c-code-recheck.md` R1–R6 → A7fix2 (B215–B219, main run 183). ✅ Second check (Sonnet) `docs/v2.1-07d-fix2-check.md` N1 → A7fix3 (B220, checked). ✅ **Delivered Ferry-2.1.185** (main 1b6c588, run 185).
- [ ] User uses 2.1 for a few days → logs zip → review (F30) ← NEXT (needs the user)

## Stage B (build 2.2)
- [x] B0 research → `docs/v2.2-00-research.md`
- [x] B1 requirements → `docs/v2.2-01-requirements.md` rev 2 (rev 1 approved 3 Dec; rev 2 from B3)
- [x] B2 design → `docs/v2.2-02-design.md` rev 0 + mockups `docs/design/v2.2/`; decisions H104–H138
- [x] B3 design audit: Sonnet `v2.2-03a`, Opus `v2.2-03b`, triage `v2.2-03-design-audit.md` → design **rev 1** (§17 M201–M242), re-check `v2.2-03c` (M243–M250); H139–H172; snapshot `snapshot/v2.2-design-rev0`
- [x] B4 plan → `docs/v2.2-04-code-plan.md` rev 0 (Ph21a–Ph34, CP201–CP223), phase brief for 2.2; H173–H177; snapshot `snapshot/v2.2-plan-rev0`
- [x] **B5 plan audit** (6 Dec): Sonnet `v2.2-05a` (PS201+), Opus `v2.2-05b` (PO201+), snapshot `snapshot/v2.2-plan-rev0-audited`; Opus triage `v2.2-05-plan-audit.md` (48 ids → 39 rows: 31 confirmed, 8 partly, 0 rejected) → plan rev 1 (CP224–CP242, H178–H186); Sonnet re-check `v2.2-05c-plan-recheck.md` (E201–E212: 2 major, 9 minor, 1 nit) → all fixed → **plan rev 2** (CP243–CP252, H187–H189, final 5cdbeae). Snapshot `snapshot/v2.1-final` = 1b6c588 pushed (CP204).
- [x] **B6 code** (Ph21a → Ph34, 26 phases, ~80–100 agent-hours) 
  - ✅ Ph21a PC safety foundations (main 491b9c7, android 47644199313 + pc 47644199314 green, Ferry-2.1.188 verified; B221–B224)
  - ✅ Ph21b Android server safety + version 2.2 (main f513868, android 47651091587 + pc 47651091592 green after 1 re-run, **Ferry-2.2.190** verified; B225–B227). Watch: phone `ControllerTest.tvGoneThenBackOnResume` and Windows 3.14 `test_loopback_answered` (WinError 10053) flaked once each.
  - ✅ Ph21c end-to-end integrity on the phone + Ferry-only APKs (code aa42835, main 0708062; [emu] 47702059123 green; main android 47705907337 green after 1 re-run (TV D-pad flake), **Ferry-2.2.194** verified, pc 47705907563 green; B228–B234 — deviations B229 hash while writing, B230 same version code accepted, B231 different-key case JVM-only)
  - ✅ Ph21d 2.1.185 → 2.2 update job + emulator-tv28 job (code 69654a6, main 6c66b5a; [emu] 47716773521 all green; main android 47718944690 **green on attempt 1** (package + dist, **Ferry-2.2.197** verified, confirmed by coordinator); B235–B238)
  - ✅ Ph24b shared photos keep their location (code 5bf9eec, main 7d8db3d + docs 5e4ff34; [emu] 47855319798 green; main android 47860194876 green attempt 1, **Ferry-2.2.199** verified, pc 47860195200 green; B239–B243; `ShareGpsTest` proves GPS kept for `external_primary/file/<id>`)
  - ✅ Ph22a "Ferry Night" design system (main 9a144dc; android 47922242582 + pc 47922242475 green attempt 1, **Ferry-2.2.207** verified; B244 = test-only fix: phone scroll misses were a stale UiAutomator cache, also explains old flake B194). Earlier notes: branch `ph22a` (code a845294, docs e8dfff2): theme/tokens/components/47 icons/reskin done; pc 47870008552 green; android 47887102700 ([emu] 4032f51) all green except emulator-phone `BackEverywhereTest` (Settings scroll to "About Ferry" after Back from About; failed in 47870883068, 47878900858 too — real regression, not B194); diagnostic run 47894512598 (`[emu:phone]`, saves `scroll-miss.png`). No B-rows used; next free **B244**.
  - ✅ Ph22b overlays (main 5a31985; [emu] 48121988092 green; main android 48129998159 green (emulator-tv suite attempt 2), **Ferry-2.2.220** verified; B245–B255: B252 TV home focus hold after overlays, B253 TV address keyboard hidden when the PC-not-found card closes = cause of `key_lost` (real-TV bug), B254 FromPcDownloadTest stale Open, B255 CI Big video without apt). Ph22b-fix (test-only, B256: TvReachabilityTest tv_home row assumed 4 rows; [emu] 48137552580 green; main 6b1cb4e run 48141525221: all test jobs green, package/dist still running at 20:03 UTC — next run verifies Ferry-2.2.222 on dist)
  - ✅ Ph23 bottom bar Send · PC · TV · More, per-tab stacks, More tab, phone Home removed, B19 10-s not-found rule, M232 (code 363bba3, main 5df13b0; [emu] 48173364800 green (api25 re-run once: adb hang before tests); main android 48184089017 + pc 48184089021 green attempt 1, **Ferry-2.2.227** on dist; B257–B259)
  - ✅ Ph24a Send tab Gallery picker (tap = preview, long-press/drag ranges, day Select, album chip, preview overlay, M233 Undo) (main 82004f4; [emu] 49141780720 green; first main run 230 red on Undo-bar timing → test hook B263; main android 49145530131 (run 235) + pc 49145530108 green, **Ferry-2.2.235** on dist; B260–B264)
  - ✅ Checkpoint CP234 (14 Dec, H190, no slips)
  - ✅ Ph25a PC explorer API, read-only (fsguard.py, fsapi.py: fs/roots|list|file|hash; same 404 for everything refused) (main 9b4b29a; android 49160810116 (run 237) + pc 49160810102 green attempt 1, **Ferry-2.2.237** on dist; B265–B267)
  - ✅ Ph25b destinations, mkdir, search, EXIF thumbnails, PC-F fixture (main e35f75e + records 77fa9fd; [emu] 49168291807 green; main android 49173208119 (run 240, one emulator-phone re-run) + pc 49173208107 green, **Ferry-2.2.240** on dist; B268–B272)
  - ✅ BackEverywhereTest line-101 flake: stale UiAutomation node cache (like B244), test helper fix B280 (11449a5, [emu:phone] 49384701135 green; main run 247 had api25 adb hang → zip UNVERIFIED, superseded by run 251)
  - ✅ Ph26a PC program: tray, Ferry window (/local), ferry-config.json, Run key (main db2a7a4 + records 1386f90; [emu] 49387361669 + pc 49387361653 green; main android 49398665531 (run 251) + pc 49398665674 green, **Ferry-2.2.251** on dist; B273–B279) — ran in parallel with Ph27a (H191)
  - ✅ Ph27a phone PC tab explorer + Save to phone: fix B289 (stale UiAutomation cache in `PcExplorerTest`, test helper `tapUntil`/`hasFresh`); [emu] 49647198684 green; main 54fc03d + records ab5b7c5; main run 264 (android 49657271766 + pc 49657271779) green incl. package-win, **Ferry-2.2.264** verified on dist; B280–B289
  - ✅ Ph26b bundled Python 3.14.10 embeddable (SHA-256 pinned), launcher.pyw, --selftest, start-ok.json/ferry.pid, `package.py --layout v22`/`--no-apk`, `package-win` job gating dist (code 6f4baae, main 027ac64; [emu] dispatch 49646292395 green; main run 262 android 49652131651 + pc 49652131381 green, Ferry-2.2.262 verified, package-win ran the v22 zip on bundled Python); B299–B306
  - ✅ Ph27b send to a chosen PC folder (chip, chooser, New folder, per-PC last folder, refused → inbox): code 58831ed, main f13c83e; [emu] 50535757639 green; main run 288 android 50538702161 green incl. package-win, **Ferry-2.2.288** verified; B311–B315 (B315: PcExplorerTest red was the preview probe setting `open` before `page` — fixed in the overlay, test unchanged)
  - ✅ Ph26c install step `setup_win.py` + `pc/Ferry.bat`, first-run page with 2.1-folder chooser (`POST /local/old-ferry`), **zip now only in the 2.2 layout** (bundled Python): [emu] 5de06fa green; main run 291 android 50541965280 + pc 50541965266 green, **Ferry-2.2.291** verified (first 2.2-layout zip); B321–B335
  - ✅ Ph31 PC self-update (`pc/updater.py`: https only, SHA256SUMS + GitHub digest, safe unzip, rollback via launcher; window banner + Settings › Updates; tray item; daily check) + `release.yml` (manual, dry run by default; dry run 50553442649 green, 0 releases): main 55c0685 + records ea8e439; main run 298 android 50553374501 + pc 50553374515 green incl. package-win, **Ferry-2.2.298** verified (coordinator); B336–B342. Left for Ph34: guide section, handoff line, `UPDATE_REPO` in friend-ready grep; turn on immutable releases before the first real release
  - ✅ Ph28a TV home, TV explorer, playlists: rebased onto 276b8e9, main a375f00 run 303 (android 50676819857 incl. package-win + pc 50676819722 after 1 flake re-run) green, **Ferry-2.2.303** verified; B316–B320, B343 (B320 TV explorer search slipped)
  - ✅ Ph33 Windows shell thumbnails worker (`pc/thumbs.py`: COM vtable worker process, manager queue 64 / 5 s kill / restart / 60 s idle exit, LRU 200 MB cache; real worker smoke on windows runner made 4/4 thumbnails): main 6cca980 run 307 (pc 50679230648 + android 50679230759 after 1 emulator-phone re-run) green, **Ferry-2.2.307** verified; B370–B374
  - ✅ Ph28b TV resume (B14, CS13, CO10) + Continue row (B319): [emu] 50681106880 green attempt 1; main 11d67ec run 310 (android 50685333323 incl. package-win attempt 1 + pc 50685333337 after 1 flake re-run) green, **Ferry-2.2.310** verified on dist 0edac86; records 630926f; B344–B348
  - ✅ Ph29a TV control API v3 + player features: main 9352380 (code a37012a), run 321 green, Ferry-2.2.321 (dist 9d63fb9); TV reports api:3, applies zoom/volume level, scrub, frame step, speed, loop (front → Ph29c). B349–B357.
  - ✅ Ph29b phone controller v3 (slider, More controls, scrub, loop marks, pinch): pad fix B365 (open 105 dp); [emu:phone] 50972464399 + [emu] dispatch 50976402755 green; main 98b8181 run 328 (android 50980916248 + pc 50980916348) green, **Ferry-2.2.328** on dist 52023f3; B358–B365
  - ✅ Ph29c TV standby listener + boot receiver (M243), `not_in_front` 409, `front` action, TV Menu switch, phone "Open Ferry on the TV" banner + remote steps: [emu] 50987801099 green; main 8dfd35b run 331 (50996525163) green, **Ferry-2.2.331** on dist 6e4c2c2; pc test race fix B380 (main 9fe5f80, pc #120 51001575567 green, android #333 51001575435 running at wind-up); B366–B369, B380. Slipped: Fire OS 8 overlay settings link (fallback in place)
  - ✅ Checkpoint CP234 after Ph29c (22 Dec, H197): no slips; Ph30 → Ph32 → Ph34 ≈ 2–3 runs, then B7 ≈ 1–2 runs
  - ✅ android #333 (51001575435, main 9fe5f80) confirmed green (22 Dec second day run, H198)
  - ✅ Ph30 EPUB books on the TV (`:core` EPUB checks, ZipLimits, TV book reader via WebView with network blocked; open from Browse PC, outbox, phone open/cast; Continue row; G15 review rule): [emu] 51026605459 green attempt 1; main 51fd3ce run 339 (android 51031972725 incl. package-win + pc 51031972717) green, **Ferry-2.2.339** on dist a552deb; B381–B385. Slipped: EPUB chapter menu (B382). Uncertain: Amazon WebView on Fire OS 6/7
  - ✅ Ph32 Devices (More › Set up another device = phone setup server with APK/PC zip (GitHub digest-checked B387); copy a file to the TV with hash check + From phones row + Update Ferry on the TV (FrontFirst); M3 PC/TV chooser chips; api-2 TV honest text): [emu] 51082568811 green on af84428; main af84428 run 353 (android 51089259196 incl. package-win + pc 51089259144) green, **Ferry-2.2.353** on dist 5bdf0ca; B386–B394 (B394 test-only EpubReaderTest wait). No slips
  - ✅ Ph34 log-review completeness, guide (32 pictures), friend-ready check, wording, `docs/v2.2-handoff.md`: main 7511f36 run 357, then 358d8f2 run 359 (android 51142970671) green, pc #130 green after one re-run, **Ferry-2.2.359** on dist d6c7c1c; B395–B399. #357's phone job was red until its re-run (SetupServerTest, fixed B399); #359's needed its built-in 2nd attempt
  - ✅ Ph35 "Play on TV" from the phone's PC tab (X2) and Send tab (B262): main 217677f run 363 (android 51179216452) green on attempt 1 incl. package-win, **Ferry-2.2.363** on dist; pc #132 green after one re-run (new start-up race CX1); B400–B405. No slips
- [x] **B7 code audit** (22 Dec run 20:22 UTC): Sonnet `v2.2-07a` (CS201–CS212) · Opus `v2.2-07b` (CO201–CO216) · coordinator CX1 · snapshot `snapshot/v2.2-pre-audit-fixes` · triage `docs/v2.2-07-code-audit.md` (23 confirmed and fixed, 1 rejected, 2 deferred → then CO214 and CO212 built after all, H202/H203; CO205 second half left out, H204) · re-check `v2.2-07c` (R201–R208 fixed; second check R209 fixed, B422). Proof: d5284f3 android 51195499121 + pc 51195499025 green; final tree 9d4e720 android #370 51206147584 [emu]: all suites green (attempt 1 run)
- [x] **Delivery** (23 Dec 01:25 UTC): Ferry-2.2.371, main 8f72b1c, android #371 + pc #138 green on attempt 1; note `docs/v2.2-delivery-note.md`.
- [ ] User uses 2.2 for a few days → logs zip → review; decisions review; Releases yes/no; TV remove button yes/no ← NEXT (needs the user)

Repo: https://github.com/DrSaurabh/ferry (public; signing passphrase backup in `v2-signing-key-BACKUP.md`).
