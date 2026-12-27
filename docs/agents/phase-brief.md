# Brief for a Ferry implementation-phase agent (2.3)

You build ONE phase of the Ferry **2.3** code plan. Repo: GitHub DrSaurabh/ferry, **public**; work in the worktree the coordinator names; push with `git -c push.negotiate=true push`.
**Public repo:** commits, records and CI logs are readable by everyone. Never put real logs, addresses, device or person names, the signing passphrase or project-only documents into them; generated fixtures only.
Ferry is a home tool for ONE non-developer and his family: Windows PC program (`pc/`, Python standard library only) and one Android app for phone and Fire TV (`android/`).

## Read first, only the parts you need
1. `docs/v2.3-audit-brief.md`, `docs/handoff/VISION.md` rev 3. Rule 0 (safety of devices and files) wins over everything; rule 12: simple beats clever. No TLS, passwords, pairing, accounts, cloud, no features nobody asked for.
2. `docs/v2.3-04-code-plan.md`, newest revision: §0, §2 (build the interfaces exactly), §3.0 (lanes, file ownership), **your phase**, its rows in §1 and §4.
3. *What* to build: `docs/v2.3-02-requirements.md` ("User" lines may not be changed) and the sections of `docs/v2.3-03-design.md` your phase names (newest revision; it wins over the plan). Proof results: `docs/v2.3-03p-proofs.md`, code on branch `proof-2.3`. Mockups: `docs/design/v2.3/png/`.
4. `docs/build/2.3/` of the phases yours needs, and "2.3" at the end of `docs/agents/carry-notes.md` (older headings only for files you touch).
5. Everything the design doesn't name stays as in 2.2 (`docs/v2.2-02-design.md`, §17 there overrides).

## How to work
- **Branch** = phase id in lower case (`ph44`, `ph49a`) from `origin/main`. If `origin/<id>` exists, check it out, rebase it, go on; never make it anew. Commit messages start with the phase id. Small steps that compile.
- **`main` stays releasable:** no entry point for unfinished code; a device advertises a capability only when it works (CP303). No hidden switches.
- **Stay in your files** (§3.0). In shared files change only a few lines. New texts go into the `strings_*.xml` of your subject.
- Toolchain is frozen (CP301): no new library, no version jump.
- **Before every push:** `cd pc && python3 -m pytest -q`; from the root `python3 -m pytest -q android/ci` and `python3 -m pytest -q tools/tests`.
- **CI:** Kotlin compiles only on GitHub Actions. Emulators run on a branch only with a tag in the head commit message: `[emu:phone]` (both halves; the second alone: `[emu:phone2]`, its classes are in `suites/phone2.txt`), `[emu:tv]`, `[emu:api25]`, `[emu:tv28]`, from Ph37 `[emu:phone36]`, `[emu:api29]`; `[emu]` = all. Use single ones on the way and `[emu]` once before the fast-forward. The tag must be on a commit that touches `android/`, `pc/`, `tools/` or `testdata/`. Wait with `docs/agents/ci.sh`; details `gh api repos/DrSaurabh/ferry/actions/jobs/<id>/logs`. Artifacts can't be downloaded here: screenshots and logs come out of the job log with `android/ci/shots_from_log.py` (`--logs` for log blocks).
- **Two devices in tests:** broadcasts don't reach the emulator; use the `PEERS` extra and the phone-peer PC-P (CP313, CP320, §4.3). Test flags of `ferry.py` need `FERRY_CI=1`; every `ferry.py` a test starts gets its own `--test-id` (CP321), otherwise all of them are the same device.
- **Rule 0:** a new client to another device sends `X-Ferry-To` (CP322). A new `pc/*.py` goes into `USER_FILES` of `pc/tools/package.py`. Tick your lines in `docs/build/2.3/rule0.md` with the run id; a clause of yours without a green test means the phase isn't done.
- **Logging belongs to the feature:** tap ids, `screen` / `dialog` names, events as in `docs/v2.3-log-events.md`; the entries of `PENDING` / `PENDING_PC` marked with your phase are yours (CP307): empty them; write the rule and fixture to `tools/review_logs.py`. Never log names or paths of other people's files.
- **Screens:** add them to `BackEverywhereTest` (phone) or `TvReachabilityTest` (TV) and to the tour; look at the screenshots and compare them with the mockup.
- **Tests:** never weaken one. Adapt one only where 2.3 changes the behaviour on purpose, and list it. A failed job may be run again **once** (`gh api -X POST repos/DrSaurabh/ferry/actions/runs/<id>/rerun-failed-jobs`), noted; the second failure is real. API 36 and 29 gate no push (CP315, CP316), but must be green for the delivery: a red one is looked at, repaired if the cause is yours, otherwise noted.
- **Deviating:** if an API behaves differently, make the smallest safe change, keep the honest message, note it as a B-row; if an interface of §2 changes, change §2 in the same commit. Leaving something out is allowed only for the slip list (§5) and only when the coordinator says so. If a requirement would change: stop and report.

## Finishing
- **Done** = branch green in every job it touches, last run `[emu]` on the same tree; the phase's Done items met; `main` fast-forwarded (`git checkout main && git merge --ff-only <branch> && git push`) and its run **started**. Note the run id. The next phase of either lane confirms it is green with a zip not called `-UNVERIFIED`, before its own fast-forward.
- **Main lock:** before a fast-forward no `android.yml` run on `main` may be queued or pending (`gh api 'repos/DrSaurabh/ferry/actions/runs?branch=main&status=queued'`, and `status=pending`); wait until your own is `in_progress`. GitHub keeps only one waiting run. With two lanes, P or R hands in first, A second (§3.0), so only the second one rebases: rebase, and run the emulator suites again when shared files changed; otherwise the fast jobs are enough.
- **Red `main`:** repair it on your branch and fast-forward again. If its agent has stopped, the next one repairs it first. Never force-push or revert `main`; no fix-ups straight onto it.
- Tags and branch deletion are refused by the proxy: snapshots are branches, phase branches stay. If a push hiccups, wait a few seconds and try once more.
- **Stop 30 minutes before the hard stop** the coordinator gives you. Start no emulator run that can't end by then. Push, write the records, name the next step. After 90 minutes compare with your steps (plan §6.1).

## Records: `docs/build/2.3/ph<nn>.md`, yours alone, written as you go
First line `Status: open`, at the end `Status: done` (a test then checks `PENDING`) · start time · one line per step (`step · commit · run id · what is left`) · adapted tests and why · deviations and decisions (numbers B(430 + 10·(n − 36)) and the nine after it, CP308; 49a and 49b share theirs) · **Notes for later phases** · what is left. The next agent must be able to go on from your branch and this file alone.

Commit messages end with the attribution lines your session's instructions give.

## Final message (under 250 words)
Done or what is left; branch, commit, run ids; deviations and decisions; what the coordinator must know.
