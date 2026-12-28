Status: open

# A send stood in line for ever (from Ph60, `SendToDeviceTest`)

Started 2026-12-28 11:12 UTC. Branch `sendruns` from `main` 11fd858. Not a phase; the coordinator merges it (`main` belongs to Ph61 now).

## Cause: confirmed, in `UploadEngine.publishLoop`, not in `SendRuns`
The publisher took its snapshot of the run under the engine's lock, but wrote it to `state` **after** leaving the lock:

1. publisher: lock, snapshot "Sending", unlock
2. worker: the last file ends → `finishLocked()`: `finishedFlag = true`, `state` = Finished
3. publisher: `state` = its old "Sending". It is cancelled now; nobody ever writes `state` again.

`SendRuns.settle()` ends a run only if `state` says ended **and** the engine isn't running. `isRunning` was false; it was the first half that never came true. So the run stayed `Running`: `next()` started nothing behind it, `busy` stayed true, the service never stopped (no `svc.stop`; the notification and the locks stay as well). Only another send to the same device or closing Ferry ended it. No file was lost or doubled: what stood in line was just never sent.

The first guess ("the engine still says `isRunning`, nobody calls `next()` again") was wrong on both points: `next()` ran at the Retry, and the service calls `busy`, which settles, every second.

## Evidence
- Log of android 52267909346, job `emulator-phone2`, attempt 1: 09:53:13.850 `finished: Summary(saved=1…)`, .857 the queue file deleted (`follow()` has seen the end), .864 `send.done`, no `svc.stop`; 09:53:41.352 `send.line event=wait type=phone n=7`, then nothing. After "finished" is logged, `isRunning` is false until a new `add` (which would be logged) or Retry of that run (there was none), so only a `state` that isn't "ended" can have kept `settle()` from ending the run. The old write must have come between .850 and the `settle()` after .857.
- The race itself isn't visible in that log. It is shown by the two tests, the second of which gives the same picture (`wait type=phone`, then nothing).

## Fix
`UploadEngine.publishLoop` writes `state` under the same lock (as `finishLocked` always did). Nothing else changed.

**Rule 0:** the fix starts nothing by itself and changes no rule of the line. `SendRuns` still starts a run only when no slot is `Running`, and a slot leaves `Running` only when `isRunning` is false and `state` says ended. `finishedFlag` is set and the end is written in one step under that lock, after all workers have ended, so "ended" can't be seen while a file of that run is still going: no two runs at once, nothing sent a second time.

## Tests
| Test | Before | After |
|---|---|---|
| `:core` `UploadEngineThreadsTest.aSnapshotFromBeforeTheEndNeverOverwritesTheEnd` | red 10 of 10 (`expected Finished but was Sending`) | green 10 of 10 (10 rounds each) |
| `:app` `SendRunsTest.aSendThatHasEndedNeverKeepsTheLineShut`: send to PC A ends, then a send to phone B; each device has its file, once | red 4 of 4 (`b1` never comes, `[wait type=phone n=1]`) | green 4 of 4 |

Both run on real threads and hold the monitor of the `StateFlow` to force the order. Before/after was run here with the Gradle jars and stubs (as in `ph49a.md`), not on CI. No existing test was adapted; `SendRunsTest.App` got a switch for real threads, its `Dev` a gate.

## Runs
| Run | Commit | Result |
|---|---|---|
| android 52284270614 `[emu:phone]` | a361bcf | `core-jvm` Linux and Windows, `app-build` (both new tests in them), `emulator-phone`: green. **`emulator-phone2` open at 12:12 UTC:** attempt 1 inside the job had `SendToDeviceTest` green and one red class, `NoDeleteButtonTest` (below); attempt 2 runs since 11:51 |

## Not the same thing
- "CastService gone": not shown to share this cause. Cast doesn't use `UploadEngine`, and there the service did stop (`svc.stop` is in the log).
- Seen while reading, not proven and not touched: `SendRuns.done()` ends with `publish()`, not `next()`, and drops the collector that would have called it. If Done is tapped in the few milliseconds between the end of a run and its last `follow()`, a run in line would wait until the next call. For the code audit.

## `NoDeleteButtonTest`, attempt 1
`NullPointerException` in `SendHelpers.doneTitle`: `AppGraph.transfers.state` had no summary yet although the test had just seen the run `Finished` in `runs`. Probable cause, from the code only: `SendRuns.publish()` writes `runs` first and `state` after it, and the test read in between. That code is the same as on `main`. Not repaired here; a `waitUntil` for the summary in `doneTitle()` would do.

## Left
The end of `emulator-phone2` (job 161694776818): is attempt 2 green, `SendToDeviceTest` included? Not to be merged before that. Then `Status: done`.
