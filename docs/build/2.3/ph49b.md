Status: done

# Ph49b · Choices by id, Save to phone bound

Started 2026-12-26 08:25 UTC; the first agent was cut off at about 09:30, taken up again 13:25 UTC. Branch `ph49b` (from `main` 95923f4, merged with `main` d3bb728 = Ph43). Decisions B565 to B569.
**All or nothing:** nothing of this branch goes to `main` before the whole phase is finished.

## Steps
| Step | Commit | Run | Left |
|---|---|---|---|
| choices by id, downloads bound, tests | 7ce4b53 | android 51922950785: red (`PcFolderStatesTest` still passed names, didn't compile; next commit) | |
| folder states by device key | ff61d1e | android 51923679750, full `[emu]`: green on attempt 2 | |
| merged with `main` (Ph43, `pc/` and docs only), read again against the plan, records | the merge commit | full `[emu]` run on it, see "Runs" | |

**Attempt 1 of 51923679750:** only `core-jvm (windows-latest)` was red: `FsServerTest.twentyAtOnceNothingMixed` (Ph44), a `connect()` of the test itself to 127.0.0.1 was timed out by Windows ("Connection timed out: getsockopt"), before a byte was sent. Not code of this phase, and the same job was green on attempt 2 and in 51925414720 (`ph48`). No cause found in our server; if it comes again it is real.

## What the plan asks for, and where it is
| Plan | Test |
|---|---|
| choices by id, moved at the first contact | `PcLocatorTest` (8 new cases), `DestPrefsTest.theFolderMovesFromTheNameToTheId`, `PrefsCompat22Test.theChoicesOf22MoveToTheId`, `ChoicesTest` (Ph45) |
| a broken-off download never goes on from another device | `DownloadQueueTest` (7 new cases, by content), `DownloadAgainstFerryPyTest.aBrokenOffDownloadNeverGoesOnFromAnotherPc` (two real `ferry.py`), `SaveStaysWithItsPcTest` (emulator: the line is cut in mid-file, then another PC answers at that address) |
| two PCs of the same name | `PcLocatorTest.twoPcsOfOneNameAreToldApartByTheId`, `DownloadQueueTest` (both are "Home PC"), `ChooserDefaultTest.equalNamesGetTheEndOfTheAddress`, `PcFolderStatesTest`; all PCs of the CI have one name, too |
| the exception in Ph49a's grep test is gone | `OneClientMakerTest.noRunReadsTheChosenPc` reads every file of `send/`, `queue/`, `service/` whole; new: `everyDownloadNamesItsDevice` |
| the update job's "same folder" | unchanged, green |

## Adapted tests
| Test | Change | Why |
|---|---|---|
| `DownloadQueueTest`, `VerifiedDownloadTest`, `DownloadAgainstFerryPyTest`, `FsClientTest`, `FromPcDownloadTest`, `SaveToPhoneTest` | `enqueue` and `fsId` get the device | nothing can be loaded without saying from whom; all asserts as before |
| `PcFolderStatesTest` | key instead of name | another PC of the same name starts clean; a renamed PC keeps its picks |
| `SendToFolderTest` | asks by key; the "Gone folder" entry is still written under the name | so it also shows the move to the id |
| `PcExplorerTest` | `lastFolder(pc)` | the folder belongs to a PC |

## Decisions
| # | Decision |
|---|---|
| B565 | **`info` is asked before every attempt of a download**, and only an answer as the right device counts. Anything else is "not there": the queue waits and looks for the device by its key. A name (2.2 PC) becomes the id at the first answer. |
| B566 | **A silent device doesn't hold up another one's files:** after 1 minute they go first; the 30 minutes count over all turns. As the line of sends does. |
| B567 | **Another PC at the known address is used only after the chosen one was looked for** by broadcast. If the chosen one isn't there, that PC is shown and used as in 2.2, but doesn't become the choice. The search costs one broadcast more in this case only. |
| B568 | **Typing an address is a new choice:** the chosen name and id go, whoever answers there is it. Later, if another PC has that address, the known one is looked for and the typed address is forgotten. |
| B569 | Where a PC was never picked, `chosen_pc_id` alone (no name) means "used last". A phone or TV that answers at a PC's address is no PC. Rows of equal names in the choosers show the end of the address. A folder kept by 2.2 (`fs_last_folder`, without a device) is taken for the PC that is there. |

## Notes for later phases
- **Ph50:** `UploadTarget` as in Ph49a's notes; `ChooserDefault.labels` gives the row names with equal names told apart. `Prefs.choosePc(key, address)` is the only way to make a PC the default.
- **Ph51:** `PcExplorer.device(conn)` says whose files the screen shows; every `save` needs it. `Downloads` works for phones and TVs: `AppGraph.findAgain` finds any `DeviceKey`. `fs_last_device` is there.
- `OutboxList.from` = whose list it is; a list of another PC is not shown.
- Not checked anywhere: two real PCs with the same name, a real router that gives an address to another PC.

## Runs
| Run | Commit | Result |
|---|---|---|
| android 51923679750 | ff61d1e | green (attempt 2; `SaveStaysWithItsPcTest`, `SendStaysWithItsPcTest`, `SendRunsTest`, update walk) |
| android 51954462463 `[emu]`, pc 51954462483 | 71cdfed (with Ph43) | all six emulator suites and pc green, first attempt; `core-jvm (windows-latest)` red: `twentyAtOnceNothingMixed` (the test's own connect timed out) and `silentStallIsNoticedAndRecovered` |
| wincheck 51955687382 | throw-away branch `ph49b-wincheck` | seven times this tree: all green; seven times the tree before this phase: 3 red, each time another test. So the Windows runner, not this phase |
| android 51957533761 `[emu]` | 80d308e (with Ph48) | green, all jobs |

**Checkpoint §6.1 / CP304 (coordinator, 27 Dec):** yes. `SendStaysWithItsPcTest`, `SaveStaysWithItsPcTest` green in 51923679750, 51954462463 and 51957533761; the three photos waiting in 2.2.371 arrive after the update (`update_from_22` PASS on the phone, 51957533761).
