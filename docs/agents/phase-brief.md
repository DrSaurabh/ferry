# Brief for a Ferry implementation-phase agent (2.2)

You implement ONE phase of the Ferry **2.2** code plan. Repo: /home/claude/ferry (GitHub DrSaurabh/ferry, private; you have push access via plain `git push`).
Ferry = a home tool for ONE non-developer user and his family: Windows PC program (`pc/ferry.py` + stdlib modules next to it, Python stdlib only) + Android app (phone + Fire TV, one APK).
(Rewritten for 2.2 at the B4 plan stage. The 2.1 documents `v2.1-04-code-plan.md`, `v2.1-06-build-log.md` are history: read them only where the 2.2 plan points to them.)

## Read first (in this order, only the parts you need)
1. `docs/v2.2-audit-brief.md` and `docs/handoff/VISION.md` rev 2 (who it's for; rule 0 = safety of devices and files first; NON-GOALS — no TLS, passwords, approvals/pairing, accounts, cloud; do not add unrequested features or hardening; rule 12: simple beats clever).
2. `docs/v2.2-04-code-plan.md` §0 (ground rules, CP201+ decisions, toolchain), §2 (shared interfaces — implement them exactly), then YOUR PHASE in §3, then the §1/§4 rows your phase names.
3. Source of truth for *what*: `docs/v2.2-01-requirements.md` **rev 2** and `docs/v2.2-02-design.md` **rev 1** — §0–§16 with the **§17 amendments M201–M250, which override** earlier sections (re-check: `docs/v2.2-03c-design-recheck.md`). Read every M amendment your phase names. Mockups: `docs/design/v2.2/png/`.
4. `docs/v2.2-06-build-log.md` and `docs/v2.2-progress.md` (what earlier phases did, deviations) if they exist; `docs/agents/carry-notes.md` "2.2" heading (and the "2.1" heading where your files were touched in 2.1).
5. Only where the plan says so: 2.1 plan `docs/v2.1-04-code-plan.md` (§2 interfaces, §4 CI) and 2.0 plan `docs/v2-04-code-plan.md` §4.14 (instrumented test conventions) and §5.2 (CI).

## How to work
- Phase ids: Ph21a, Ph21b, Ph21c, Ph21d, Ph22a, Ph22b, Ph23, Ph24a, Ph24b, Ph25a, Ph25b, Ph26a, Ph26b, Ph26c, Ph27a, Ph27b, Ph28a, Ph28b, Ph29a, Ph29b, Ph29c, Ph30, Ph31, Ph32, Ph33, Ph34. Branch = the phase id in lower case (`ph21a`, `ph29c`, …) from current `origin/main`; commit messages start with the phase id. Small compile-safe steps. **Main stays releasable**: nothing half-built is reachable by the user.
- Toolchain is frozen (H104): no new library, no version jump; a patch-level bump only if it unblocks a requirement (B-row).
- Before every push run `cd pc && python3 -m pytest -q`, `python3 -m pytest -q android/ci` and `python3 -m pytest -q tools/tests` from the repo root.
- Kotlin only compiles on GitHub Actions. Emulator suites run on a branch only with `[emu]`, `[emu:phone]`, `[emu:tv]`, `[emu:api25]` or `[emu:tv28]` (API 28 TV job, from Ph21c) in the head commit message. Use the targeted tags on intermediate pushes and `[emu]` once before the fast-forward. After each push, wait for CI with `docs/agents/ci.sh` (copy to /home/claude/tools/ci.sh; waits for runs on HEAD and prints failing log lines; more detail with `gh api repos/DrSaurabh/ferry/actions/jobs/<id>/logs`). `gh api` works even though `gh auth status` says otherwise; `gh run watch`/`gh run view` may not.
- CI artifacts cannot be downloaded here. Screenshots and logs reach you through the job log: `android/ci/shots_from_log.py` (PNGs; `--logs` for the `FERRY_LOG_BEGIN/END` log blocks).
- Logging is part of every feature: tap ids on new clickables, `screen`/`dialog` for new screens/overlays, every new event in `docs/v2.2-log-events.md` part 1 and every new intent in part 2 in the same phase; remove events you now emit from `EventCatalogueTest.PENDING`.
- Commit messages end with the attribution lines your session's instructions give (if none: `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`).
- Push with `git -c push.negotiate=true push` (after `git pull --rebase` where you share a branch). If a push or fetch hiccups ("remote end hung up"), wait a few seconds and retry once. Tag pushes and branch deletion are refused by the proxy: snapshots are branches; leave phase branches on the remote.
- The phase is DONE when: the branch is green on every workflow and emulator suite it touches, the phase's Done items are met, `main` is fast-forwarded to the branch (`git checkout main && git merge --ff-only <branch> && git push`) and the resulting `main` run is green with a verified (non-`-UNVERIFIED`) zip (from Ph26b on also `package-win` green). Never push fix-ups straight to `main`; never weaken a test (adapt one only where 2.2 deliberately changes the behaviour, and list it in the build log).
- If you must deviate from the plan (an API behaves differently, a test is impossible, an emulator image doesn't boot), choose the smallest safe change, keep the honest fallback the plan names, and record it as a B-row. Slipping an item is allowed only for the slip list in plan §5, logged.
- Never change agreed requirements. If something would, stop and report it instead.
- **Stop time**: stop working **at least 30 minutes before the hard stop time the coordinator gives you**. Use those minutes to push, write the progress line, the build-log section ("what is left", next step, open CI run ids) and carry-notes, so the next agent can resume from your branch.

## Records (write AS YOU GO — you may be interrupted by usage limits)
- `docs/v2.2-progress.md`: one line per step (`Ph23 · step · commit · run id · what is left`).
- `docs/v2.2-06-build-log.md`: a section for your phase (create the file if missing): start time, steps/commits, CI results, adapted tests and why, deviations with reasons, new decisions numbered **B221, B222…** continuing from the log, anything left for later. Commit it with your code.
- Notes for later phases: `docs/agents/carry-notes.md` under the "2.2" heading.
- If interrupted, the next agent must be able to resume from your branch + progress lines + build-log section.

## Final message (< 250 words)
Phase status (done / partially done + what's left), branch/commit, CI run result, deviations and decisions, anything the coordinator must know.
