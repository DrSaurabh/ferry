# Rule 0 in 2.3: clause → test → phase → run

VISION rule 0 as the design splits it (D§14), one line per test. **The phase in the line writes the test and puts the
android or pc run id into the last column when it is green**; until then the column is empty. An empty line of a phase
means that phase isn't done (`tools/tests/test_rule0.py` checks it against the phase records). A phase may add lines; it
may not take one out. The coordinator reads this table at the checkpoints (plan §6.1); after Ph54 none may be empty.

| Clause | How it holds | Test | Phase | Run |
|---|---|---|---|---|
| 1 Originals arrive identical, verified | hash trailer required on phone and TV; peer downloads compared with `fs/hash` before placing | `FsServerTest`: no trailer → 400; wrong trailer → 422 and `abort` | 44 | android 51843146598 |
| 1 Originals arrive identical, verified | hash trailer required on phone and TV; peer downloads compared with `fs/hash` before placing | `test_peer.py`: a wrong `fs/hash` keeps nothing | 39 | pc 51860726555 |
| 1 Originals arrive identical, verified | hash trailer required on phone and TV; peer downloads compared with `fs/hash` before placing | `ReceiverContractTest`: flipped byte (API 25, 29, 34, 36) | 46 | android 51867719877 |
| 1 Originals arrive identical, verified | hash trailer required on phone and TV; peer downloads compared with `fs/hash` before placing | `IntegrityTest` phone→phone: flipped byte | 47 | android 51896725111 |
| 1 Originals arrive identical, verified | hash trailer required on phone and TV; peer downloads compared with `fs/hash` before placing | `IntegrityTest` phone→TV: flipped byte | 53 | android 52163478247 |
| 1 Originals arrive identical, verified | hash trailer required on phone and TV; peer downloads compared with `fs/hash` before placing | `TvSendTest`: a copy from the TV is compared by the phone that takes it; the TV keeps its own | 54 | android 52196511945 |
| 1 Originals arrive identical, verified | hash trailer required on phone and TV; peer downloads compared with `fs/hash` before placing | `PhonePreviewTest`: two wrong `fs/hash`: nothing is shown or kept | 57 | android 52188281368 |
| 2 Files reach only the device that was shown | D§1.7: id fixed at Send; `/info` and `X-Ferry-To` checked | `test_wrong_device.py`: another id → 409 before the body | 38 | pc 51853984951 |
| 2 Files reach only the device that was shown | D§1.7: id fixed at Send; `/info` and `X-Ferry-To` checked | `test_peer.py`: wrong id at the old address gets nothing | 39 | pc 51860726555 |
| 2 Files reach only the device that was shown | D§1.7: id fixed at Send; `/info` and `X-Ferry-To` checked | `FsServerTest`: wrong `X-Ferry-To` → 409 before a byte is read | 44 | android 51843146598 |
| 2 Files reach only the device that was shown | D§1.7: id fixed at Send; `/info` and `X-Ferry-To` checked | `EngineAgainstFsServerTest`: another device at the old address gets nothing | 45 | android 51861326839 |
| 2 Files reach only the device that was shown | D§1.7: id fixed at Send; `/info` and `X-Ferry-To` checked | `SendStaysWithItsPcTest` (emulator): the PC is changed while sending; each PC has only its own files | 45 | android 51861326839 |
| 2 Files reach only the device that was shown | D§1.7: id fixed at Send; `/info` and `X-Ferry-To` checked | `SendRunsTest`: two targets by content, queues, Retry after the default changed | 49a | android 51914152971 |
| 2 Files reach only the device that was shown | D§1.7: id fixed at Send; `/info` and `X-Ferry-To` checked | `ChoicesTest` + a broken-off download never goes on from another device | 49b | android 51923679750 |
| 2 Files reach only the device that was shown | D§1.7: id fixed at Send; `/info` and `X-Ferry-To` checked | `SendToDeviceTest`: the phone-peer as target; the share sheet still sends to the chosen PC | 50 | android 52082137369 |
| 2 Files reach only the device that was shown | D§1.7: id fixed at Send; `/info` and `X-Ferry-To` checked | `TvSendTest`: from the TV to the picked device only; another device at its address gets nothing (the host counts) | 54 | android 52196511945 |
| 3 Name, dates, location are kept | D§3.2 date; `setRequireOriginal` | `test_peer.py`: name and date of a window send | 39 | pc 51860726555 |
| 3 Name, dates, location are kept | D§3.2 date; `setRequireOriginal` | date tests of the receiver on API 25, 29, 34, 36 | 46 | android 51867719877 |
| 3 Name, dates, location are kept | D§3.2 date; `setRequireOriginal` | `IntegrityTest`: photo with location, phone→phone, byte for byte | 47 | android 51896725111 |
| 3 Name, dates, location are kept | D§3.2 date; `setRequireOriginal` | `TvShareTest`: date test of the TV receiver on API 28, 30 | 53 | android 52163478247 |
| 4 Same name → new name, never replaced, never mixed | unique temp file, one lock, reserved free name (D§3.2) | `FsServerTest`: 20 uploads at once, nothing mixed | 44 | android 51843146598 |
| 4 Same name → new name, never replaced, never mixed | unique temp file, one lock, reserved free name (D§3.2) | `ReceiverContractTest`: same name with other content; 20 at once; 40 of one name | 46 | android 51867719877 |
| 4 Same name → new name, never replaced, never mixed | unique temp file, one lock, reserved free name (D§3.2) | `ReceivedPlaceTest`, `TvShareTest`: the same cases against the TV's receiver | 53 | android 52163478247 |
| 4 Same name → new name, never replaced, never mixed | unique temp file, one lock, reserved free name (D§3.2) | `test_portable.py`: from a pen drive, files that are in `Downloads\Phone` already stay as they are | 60 | pc 52265887185 |
| 5 No partial files | pending rows, `.part` files, cleaned at start | `test_peer.py`: connection cut mid-file on the PC | 39 | pc 51860726555 |
| 5 No partial files | pending rows, `.part` files, cleaned at start | `StreamRouteTest`: cut at 1 GB → `abort`; `FsServerTest`: cut at any point, a failing receiver | 44 | android 51843146598 |
| 5 No partial files | pending rows, `.part` files, cleaned at start | `ReceiverContractTest`: cut; process ended between reserving and renaming | 46 | android 51867719877 |
| 5 No partial files | pending rows, `.part` files, cleaned at start | `ReceivedPlaceTest`, `TvShareTest`: connection cut mid-file on the TV | 53 | android 52163478247 |
| 5 No partial files | pending rows, `.part` files, cleaned at start | `test_drive.py`: drive pulled out leaves no half file under a real name | 43 | pc 51924716044 |
| 5 No partial files | pending rows, `.part` files, cleaned at start | `test_portable.py`, `ci_win_portable.py`: Ferry on a drive that is quit or pulled out in mid-upload leaves no part file | 60 | pc 52265887185 |
| 6 No device deletes or changes files of another | no such route; the Downloads class is read-only | `fs-contract.json`: no route that deletes, renames or writes, on the PC (`test_fs_contract.py`) | 36 | pc 51830450217 |
| 6 No device deletes or changes files of another | no such route; the Downloads class is read-only | `FsContractTest`: the same list against `FsRoutes` | 44 | android 51843146598 |
| 6 No device deletes or changes files of another | no such route; the Downloads class is read-only | `RoutesTest`: phone and TV have exactly the known routes (code audit) | 61 | android 52313453546 |
| 6 No device deletes or changes files of another | no such route; the Downloads class is read-only | source test: only `DeleteOriginals.kt` may name `createTrashRequest` | 52 | android 52154440634 |
| 6 No device deletes or changes files of another | no such route; the Downloads class is read-only | `DownloadsSourceReadOnlyTest` | 48 | android 51957533761 |
| 7 The phone deletes only its own, verified, by Android's question | D§7: both files read now, looked at again before each question | `test_hash_fresh.py`: `fresh=1` reads the file, not the memory | 38 | pc 51853984951 |
| 7 The phone deletes only its own, verified, by Android's question | D§7: both files read now, looked at again before each question | `DeleteRuleTest`: every reason once; every id asked for was compared equal in the last look | 52 | android 52154440634 |
| 7 The phone deletes only its own, verified, by Android's question | D§7: both files read now, looked at again before each question | `DeleteOriginalsTest`: 1, 1000, 1500, Deny, Undo; photo or PC file changed in between | 52 | android 52154440634 |
| 7 The phone deletes only its own, verified, by Android's question | D§7: both files read now, looked at again before each question | `NoDeleteButtonTest` on API 25; none after a send to a phone or without `loc` | 52 | android 52154440634 |
| 8 Only the home network | same rules in every new server and client | `test_peer.py`: foreign address and redirect refused | 39 | pc 51860726555 |
| 8 Only the home network | same rules in every new server and client | `RefusedPeerTest` for the phone's server | 47 | android 51896725111 |
| 8 Only the home network | same rules in every new server and client | `RefusedPeerTest` for the TV's new routes | 53 | android 52163478247 |
| 8 Only the home network | same rules in every new server and client | `WebPreviewTest`: a hostile saved web page asks nobody and leads nowhere; `MusicPreviewTest`: a list of addresses under a music name is not followed | 59 | android 52264629940 |
| 8 Only the home network | same rules in every new server and client | `HomeOnlyClientTest`: the app follows no redirect, calls no foreign address and hears no foreign answer (code audit CO306) | 61 | android 52313453546 |
| 9 Nothing received is run or installed | no open or install action for received files; TV: Ferry only | `ReceiveNoticeTest`: an APK and an EXE have no open button | 47 | android 51896725111 |
| 9 Nothing received is run or installed | no open or install action for received files; TV: Ferry only | `TvShareTest`: an EXE and a foreign APK stay files | 53 | android 52163478247 |
| 9 Nothing received is run or installed | no open or install action for received files; TV: Ferry only | `test_local_peer.py`: an APK and an EXE saved to the PC are only files | 41 | pc 51892838601 |
| 9 Nothing received is run or installed | no open or install action for received files; TV: Ferry only | `WebPreviewTest`: no script of a saved web page runs; `MarkdownTest`: hostile Markdown is only text | 59 | android 52264629940 |
| 10 Paths can't get out | keys looked up in the listing's own query (D§3.3); canonical path under `Download`; `lnk.py` text through the guard | `fs-contract.json`: `..`, absolute paths, separators, hidden names on the PC (`test_fs_contract.py`) | 36 | pc 51830450217 |
| 10 Paths can't get out | keys looked up in the listing's own query (D§3.3); canonical path under `Download`; `lnk.py` text through the guard | `test_lnk.py`, `test_shortcut.py`: 18,000 damaged files, blocked and hidden targets | 42 | pc 51906837748 |
| 10 Paths can't get out | keys looked up in the listing's own query (D§3.3); canonical path under `Download`; `lnk.py` text through the guard | `FsContractTest` and `FsFuzzTest` against `FsRoutes` | 44 | android 51843146598 |
| 10 Paths can't get out | keys looked up in the listing's own query (D§3.3); canonical path under `Download`; `lnk.py` text through the guard | `PhoneSourcesTest`: trashed, pending, foreign ids → 404 | 46 | android 51867719877 |
| 10 Paths can't get out | keys looked up in the listing's own query (D§3.3); canonical path under `Download`; `lnk.py` text through the guard | `PhoneSourcesTest` for Downloads: `..`, links, hidden names | 48 | android 51957533761 |
| 10 Paths can't get out | keys looked up in the listing's own query (D§3.3); canonical path under `Download`; `lnk.py` text through the guard | `TvLookInsideTest`: on the TV a shortcut to a program, a missing drive or a web page is only a sentence | 54 | android 52196511945 |
| 10 Paths can't get out | keys looked up in the listing's own query (D§3.3); canonical path under `Download`; `lnk.py` text through the guard | `PartialAllFilesTest`: selected photos only together with All files access: no photo is shown to others (code audit CO303) | 61 | android 52313453546 |
| 11 Browsing is read-only | as 6 and 10 | `test_fs_contract.py`: a listed and read tree is byte for byte the same afterwards | 36 | pc 51830450217 |
| 11 Browsing is read-only | as 6 and 10 | `PhoneShareTest`: the host lists and fetches; the photos are unchanged | 47 | android 51896725111 |
| 11 Browsing is read-only | as 6 and 10 | `TvShareTest`: only the copied files are listed, nothing changes | 53 | android 52163478247 |
| 12 Bad requests are refused, never crash | stream limits, 411, 413, 503, 507 | `StreamRouteTest`: 411, limits per address and in all, stall | 44 | android 51843146598 |
| 12 Bad requests are refused, never crash | stream limits, 411, 413, 503, 507 | `FsFuzzTest`: fuzz list of 2.2 against `FsRoutes` | 44 | android 51843146598 |
| 12 Bad requests are refused, never crash | stream limits, 411, 413, 503, 507 | `TvShareTest`: above 2 GB → 413; `ReceivedPlaceTest`: full → 507, above 2 GB → 413 | 53 | android 52163478247 |
| 13 Pages from other devices can't act in the window | D§5.3 headers and inline list | `test_inline_headers.py`: `nosniff` and `sandbox` on `fs/file` and outbox | 38 | pc 51853984951 |
| 13 Pages from other devices can't act in the window | D§5.3 headers and inline list | `test_local_peer.py`: hostile device name is only text | 40 | pc 51891687669 |
| 13 Pages from other devices can't act in the window | D§5.3 headers and inline list | `test_local_peer.py`: `.html` and `.svg` from a peer stay attachments | 41 | pc 51892838601 |

## Checked in Ph61 (28 Dec 2026)

- **61 lines, none empty** (64 since the code audit)**.** Every one of the 21 runs named above was asked for at GitHub: all ended green (51923679750 on its second
  attempt, for a test of another clause, `ph49b.md`). Every test class or file named exists, and the emulator classes are in a suite.
- **Final tree:** the runs above are those of the phases, each on its own tree. The tests aren't taken out since, so an `[emu]` run and
  a pc run of the final tree repeat all lines. Final tree before the code audit = db4f073: android 52296055937 `[emu]` green in every job, first run; pc 52293080924 green on a70174c
  (`pc/`, `tools/`, `testdata/` identical to db4f073). After the repairs of the code audit: 5ac1498: android 52320465971 `[emu]` green in every job; pc 52311364861 green on 06bd310 (`pc/` identical).

**Gaps, honestly:**

- Clause 1 to 5: everything between two **real** devices; our own Python program or the app itself is always one of the two sides (plan §4.3)
- Clause 1: the flipped byte from the TV **to a PC or another TV** (from the TV to a phone it is; the engine is the same)
- Clause 1, phone to TV: in `IntegrityTest` the "TV" is the phone's own receiver on loopback, not a second device
- Clause 2: two waiting queues, and Android stopping the service while something is in line: JVM tests only (`ph49a.md`). A send that stood in line for ever (`ph60.md`) lost and misdirected nothing, but didn't arrive: branch `sendruns`
- Clause 3: the date and location of photos on Android 12, 13 and 17 (no CI job)
- Clause 5: a real pen drive pulled out (a virtual disk was); a stick without power
- Clause 7: vivo's own trash question; Android 12, 13 and 17
- Clause 8: a real foreign network; the tests use made-up addresses
