Status: open

# Ph49a · One send = one device: runs and queues

Started 2026-12-26 05:42 UTC, hard stop 07:20 UTC. Branch `ph49a` (from `main` 7e8ce22). Decisions B560 to B564.
**All or nothing:** nothing of this branch goes to `main` before the whole phase is finished.

## Steps
| Step | Commit | Run | Left |
|---|---|---|---|
| 1, 2, 3 core: `SendRuns`, `SendQueues`, keeper per run; `SendRunsTest` (23 cases, by content; one of them 60 random orders) | fc9462b | with the next one | |
| app wiring, screens, take-over, update walk, `PrefsCompat22Test`, grep test | f82aa3a | android 51906587995: `app-build` green (all JVM tests of `:app`), emulator stopped by the next push | |
| any order of steps, copies of a finished run; `[emu]` on the tree **before** the merge | 7c956c1 | android 51907595199: `core-jvm` (both), `app-build`, TV, API 25, TV 28, API 29, API 36 green; **`emulator-phone` attempt 1 red** (two points, below), attempt 2 not awaited | |
| merged with `main` (Ph42, 5c1c9ee), text check of the walk repaired, records | head of the branch | fast jobs only, no emulator (it could not have ended by the hard stop) | **the `[emu]` run on this tree** |

## `emulator-phone`, attempt 1 of 51907595199
- **Green in it:** `SendStaysWithItsPcTest` (two PCs, "Next: 1 file to …"), all four `WaitForPc*`, and in the update walk: the three photos that 2.2.371 left waiting are in the chosen folder, once each (`saved` once per name in PC-N's log).
- **Red 1, `update_from_22`:** my own check before the update expected "Waiting for <PC-N>…"; 2.2.371 said "Waiting for your PC… Ferry carries on by itself." All other checks were OK. The check now takes that sentence with any name. **The repair has not run on an emulator yet.**
- **Red 2, `SendToFolderTest.chooseNewFolderSendAndRefusedScript`:** "Send here row" not found in 10 s, before anything was sent. The screenshot shows both "Send here" (row and button), the same class is green on API 36 in this run: it looks like the stale node cache of B244/B280, not like this phase. Not proven. If it comes again it is real.

## What is left, in this order
1. `[emu]` on the merged tree (the tag must be on a commit that touches `android/`, `pc/` or `tools/`; the cards below are such a change). `emulator-phone` takes 34 min per attempt. It must be green, with `update_from_22 (phone): PASS`.
2. Two-target tests twice in a row (checkpoint): `SendRunsTest` is green in 51907007598 (21 cases) and 51907595199 (23 cases); `SendStaysWithItsPcTest` once (51907595199), **the second time is still to come**.
3. Small, seen on the screenshots: the older send's card stands between the title and the files of the current one and looks as if they were its files. Better below the rows (`TransferBody`: swap the two `items(…)`).
4. Run id into the 49a line of `rule0.md`, "Status: done" here, then `main`: main run 51910295831 (Ph42) must be green first.

## Adapted tests
| Test | Change | Why |
|---|---|---|
| `QueueKeeperTest.finishedWithProblems…` | the kept copies go at `done()` instead of at the next `newRun()` | plan step 2: they belong to the run and go with its Done |
| `OneClientMakerTest` | engines are made in `SendRuns.kt` | the class has moved |
| `WaitForPcTest`, `LaunchHelpers`, `run_instrumented.sh` (`check_waiting_sent`) | look for `send-queue-<key>.json` instead of `send-queue.json`; all asserts as before, plus "one queue file at most" | one file per PC |
| `SendToFolderTest`, `SendStaysWithItsPcTest` | `add` gets the target (`AppGraph.pcTarget()`); the second one also checks "Next: …" and the older card | the target is fixed by the caller |

## Decisions
| # | Decision |
|---|---|
| B560 | **A name and an id are never taken for the same device while a send is in line**, even with the same name: two PCs may be called alike. They become one run when the name's PC has told its id (run, file and what waits under the id, each file once). |
| B561 | **Cancel frees the queue file at once**, not when the engine has ended (up to 10 s): files sent right after a Cancel are a run of their own. In 2.2 they were cancelled, too. |
| B562 | A 2.2 queue made while no PC was known (2.2 wrote "your PC") becomes a queue without a name: it goes to the first PC that answers, as B520 says for such a send. |
| B563 | The service has to stop (time limit, stopped by the user): what is in line for a PC waits on in its queue, for a phone or TV it ends "Not sent" with Retry. |
| B564 | A Retry whose device has another send running joins that one; the old card keeps only its other rows. Of several sends one Results notification is shown: the last one with something left over, else the last one. Its Retry is for that run only. |

## Notes for later phases
- **Ph49b:** the two exceptions in `OneClientMakerTest.noRunReadsTheChosenPc` are `service/Downloads.kt` and `Notifications.downloadProgress`: take them out. `SendTarget.resolve` still asks the PC in use for the folder; `SendFlow` drops the folder if that is another PC than the one of the tap.
- **Ph50:** give the chosen device's `UploadTarget` to `SendCoordinator.start(…, target)`; `SendFlow.send` sets `flow.target` at the tap (now `AppGraph.pcTarget()`): that line is the only one to change. `AppGraph.apiFor` and `findAgain` work for phones and TVs, too (`Devices.find`). `Run.state` Parked = a silent phone or TV; the screen shows it as "Next: …".
- **Ph52:** the Done screen's data is `Run` (`target`, `engine.items` with `loc`), it lives until `SendRuns.done(id)`.
- A queue that was put aside because something else was in line goes at the next check (15 min) or when Ferry is opened or finds a PC again, not at the moment its PC comes back.
- **JVM tests here without Maven:** `SendRuns`, the queue classes and their tests compile and run in 20 s with the jars of `/opt/gradle-8.14.9/lib` and small stubs for `PreparedItem`, `SendEvents`, the JSON codec and `runTest`.
- The "Waiting for …" notification goes when any queue is sent or cancelled, also if another PC's still waits; the banner on the Send tab has a line for each.
- Not checked anywhere: several real devices, a real search by broadcast for a second PC, the service being stopped by Android while something is in line (JVM test only), two waiting queues on an emulator (JVM test only).
