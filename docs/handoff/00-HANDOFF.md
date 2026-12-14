# Ferry: session handoff (READ THIS FIRST in a new session or night run)

_Last updated: 2026-12-14 ~05:50 IST (night run 14 Dec): **Stage B (Ferry 2.2) B6 code in progress** — 11 of 26 phases done: Ph21a–d, Ph24b, Ph22a, Ph22b, Ph23, Ph24a, Ph25a, **Ph25b** (main 77fa9fd, android run 240 + pc green, Ferry-2.2.240 verified on dist). Checkpoint after Ph24a done (H190, no slips). **Next: first check the `BackEverywhereTest` phone flake (carry-notes 'Watch', 3 of 4 attempts on 13 Dec), then Ph26a (PC lane) and Ph27a (Android lane)** — both depend only on done phases; run one after another (or as two lanes under the main lock, CP234). Next free B-number **B273**. Carry-notes live in `docs/agents/carry-notes.md`. Phase agents: one Opus agent (foreground) per phase; prompt = "follow `docs/agents/phase-brief.md`" + previous phase result + next B-number + carry-notes + known flakes + a hard stop (≥ 30 min before the slot end). Known CI flakes: emulator-tv D-pad key loss; phone `ControllerTest` (tvGoneThenBackOnResume, StaleObject); phone `BackEverywhereTest` line 101 (new); emulator-api25 adb hang before tests; Windows 3.14 `test_routes_v22` WinError 10053; Windows core-jvm `EngineAgainstFerryPyTest` 31/30 uploads; windows-latest has no `unzip` (B264) — one re-run of failed jobs. Note: `add_repo`/`register_repo_root` tools may be absent; the clone at /home/claude/ferry may already exist (fetch + reset). Requirements rev 2, design rev 1, plan rev 2. Stage A: delivered Ferry-2.1.185 (main 1b6c588)._

## User's instructions for Stage B (2026-12-03)
- **Hands-free, don't wait for approvals.** Decide, record every decision (engineering/taste) in `docs/v2-decisions-log.md` (new IDs: **H104+** for stage decisions, **B221+** for build decisions) for review with the user after delivery.
- **One big delivery (2.2.0)**, tested as well as possible.
- Look: Claude picks — prevailing best practice, somewhat of a gaming look and feel. Fixed bottom bar on the phone: Send · PC · TV · More.
- **Safety of devices and files is the top priority** (VISION rule 0, requirements §1a S1–S6), assuming only trusted people use the Wi-Fi: no approvals, passwords or encryption.
- The TV also browses the whole PC (driven from the phone's remote).

## 0. Night-run routine (do this every run, in this order)
1. **Each run is a FRESH session**: the repeating scheduled task "Ferry hands-free work runs" fires at ~20:52 and ~01:52 IST. Never book or re-arm anything; never use send_later. Set up the workspace first: `add_repo` owner DrSaurabh repo ferry access push → `git clone --depth 50 https://github.com/DrSaurabh/ferry /home/claude/ferry` (10-min timeout; if it already exists, `git fetch` + `git reset --hard origin/main`) → `register_repo_root` → `git config user.name Claude; git config user.email noreply@anthropic.com`. Recreate `/home/claude/ferry-docs/` by `project_read` of the docs you edit (handoff, status). If the Projects tool is unavailable, read `docs/handoff/00-HANDOFF.md` and `docs/handoff/v2-00-STATUS.md` in the repo (mirrors; keep them updated too — the repo status is the most current record of phase progress, together with `docs/v2.2-progress.md`). When 2.2 is delivered → `update_trigger enabled=false` on "Ferry hands-free work runs" (find it with list_triggers; id trig_015VnrZcVyJSvRM3ZNqf5CnW).
2. Read: this file → `v2-00-STATUS.md` (current step) → `VISION.md` rev 2 (give to every reviewer) → `v2.2-01-requirements.md` (scope) → `v2.1-08-log-review-1.md` (evidence for the §1 fixes) → repo `docs/v2-decisions-log.md`. Older scope sources if needed: `v2-field-test-feedback.md` (F1–F36), `v2.1-01/02` docs in the repo.
3. Work the next step. **After every step**: write its output to the project + repo `docs/`, update `v2-00-STATUS.md`, and rewrite the **"Morning summary"** at the top of `v2-00-STATUS.md` in plain words. **Progress page** (artifact slug `78744174-8d8c-4112-8868-011037b3874b`, reads db doc `progress/current`): as the LAST action of each run, ONE `db_write` (op merge, path `progress/current`, ifVersion from `db_get`; fields: updated (IST), pill done|now|todo|blocked, pillText, headline, next, steps[{name,state}], decisionsCount, decisions[3–5 plain lines], attention). Set steps for Stage B: B0 research, B1 requirements, B2 design, B3 design audit, B4 plan, B5 plan audit, B6 code, B7 code audit, delivery. Never use publish_files/publish_version/edit_version/declare_capabilities in a run (they always wait for approval). If a db_write waits for approval, stop using it and note that in the Morning summary.
4. **Stop by the end of the slot** (evening run ~20:52 IST: stop by ~01:45 IST = 20:15 UTC; night run ~01:52 IST: stop by ~07:00 IST = 01:30 UTC) at a clean point (commit, docs, progress page) — check `date -u` regularly. If tokens run out: just stop; the next run resumes.
5. Local copies of project docs in `/home/claude/ferry-docs/`. At the END of each run copy handoff + status into repo `docs/handoff/` and commit (edit there, upload with `project_write local_path`).

## 0a. Stage B steps (same process as Stage A, IDs B0–B7)
- **B0 research** ✅ → `docs/v2.2-00-research.md`.
- **B2 design** ✅ → `docs/v2.2-02-design.md` rev 1, mockups `docs/design/v2.2/`.
- **B3 design audit** ✅ (Sonnet + Opus, triage, re-check).
- **B4 plan** ✅ → `docs/v2.2-04-code-plan.md` (phases Ph21a…Ph34). **B5 plan audit** ✅ → plan rev 2.
- **B6 code** (NOW): one phase agent (Opus, foreground) per phase, branch = phase id, CI green, fast-forward to main; record in `docs/v2.2-progress.md` and `docs/v2.2-06-build-log.md`. Give each agent a hard stop ≥ 30 min before the slot ends. After each phase: check main run green, then at once update status + Morning summary + progress page. Order (plan §3): Ph21a ✅ Ph21b ✅ Ph21c ✅ Ph21d ✅ → Ph24b ✅ → Ph22a ✅ → Ph22b ✅ → Ph23 ✅ → Ph24a ✅ (checkpoint H190) → Ph25a ✅ → Ph25b ✅ → Ph26a → Ph26b → Ph26c → Ph27a → Ph27b → Ph28a → Ph28b → Ph29a → Ph29b → Ph29c → Ph30 → Ph31 → Ph32 → Ph33 → Ph34 (a PC lane Ph25a→…→Ph33 may run in parallel with the "main lock", plan CP234).
- **B7 code audit**: Sonnet then Opus (independent, different focus incl. safety), snapshot branch `snapshot/v2.2-pre-audit-fixes`, Opus fixer triages (confirmed/rejected/deferred) and fixes with tests, independent re-check by a different model, re-run all tests.
- **Delivery**: zip on branch `dist`; message the user (SendUserMessage) what's new, how to install, decisions list to review; disable the scheduled task.
- Keep coordinator context small: agents do the work; read only their final reports and progress tails. **Git tags cannot be pushed** through the proxy: snapshots are branches `snapshot/<name>`.

## 2. Process (user's standing rules)
- requirements → design → design audit → plan → plan audit → code → code audit.
- Each audit: **≥2 independent reviewers, Opus and Sonnet**, different focus areas, they must not see each other's findings; each gets `VISION.md` + a short context brief (who, priorities, non-goals) and names the vision rule a finding relates to; verify by experiment where cheap, mark unverified "uncertain". Run them **one after another**, each writing findings to a file as it goes (token budget).
- Fixing: snapshot branch first; **Opus** final reviewer triages combined findings and fixes confirmed ones with tests; then an independent check (re-run all tests, review diff vs snapshot) by a different agent/model. Never let the fixer judge its own fixes alone.
- Record every stage's output, audit log (each finding + disposition) and decisions. Requirement changes go into the requirements doc.
- Hands-free: no pauses between stages; the user reviews decisions after delivery.

## 3. Who the user is
- **Saurabh Sawhney**, non-developer, sole owner; family uses Ferry too. Simplicity and speed, zero-to-no typing. Short clear answers, step-by-step with screenshots when guiding. "**context-it**" = update this handoff doc. Testing = normal use + log review (F30).

## 4. His setup
- **PC**: Windows, **Saurabhs-PC**, **192.168.1.5**, Python 3.11.9 (MS Store). Inbox `C:\Users\Saurabh\Downloads\Phone`, outbox `C:\Users\Saurabh\Desktop\Ferry outbox`. Logs in `<Ferry folder>\logs\`.
- **Phone**: vivo X200 Pro, **V2413**, **API 36**, now 192.168.1.3, three-button nav. Records 4K/8K. vivo Gallery shares photos as `content://media/external_primary/file/<id>` (L1).
- **Fire TV**: Fire TV Stick HD (1st gen), **Fire OS 7.7.1.7** (API 28), "Saurabh's FireTVStick", now 192.168.1.9 (DHCP changes). MTK hardware decoders (AVC/HEVC…). Developer options on; Downloader installed.
- Wi-Fi phone→PC ≈ 12–24 MB/s.

## 6. Environment facts
- Repo **DrSaurabh/ferry** (PUBLIC). Push with `git -c push.negotiate=true push`. In a fresh container: re-attach + clone + `register_repo_root`.
- Signing key: encrypted `android/signing/ferry-release.jks.enc`; CI secret `FERRY_SIGNING_PASS`; passphrase backup only in project doc `v2-signing-key-BACKUP.md`.
- Builds/tests only on GitHub Actions (`android.yml`, `pc.yml`). Local: `cd pc && python3 -m pytest -q`, `python3 -m pytest -q android/ci`, `python3 -m pytest -q tools/tests`. Dispatch: `gh workflow run android.yml -R DrSaurabh/ferry --ref <branch> -f emulators=all`. Secrets API, branch deletion and artifact download are blocked by the proxy → screenshots via job logs (`android/ci/shots_from_log.py`); delivery zip is committed by CI to branch `dist` on green main runs. Since Ph21d the android workflow also has `emulator-tv28` (API 28, like the user's stick) and the 2.1.185 → 2.2 update step at the end of the phone and TV suites.
- Code pointers: picker `ui/phone/PickerScreen.kt` (L4); share resolve `media/ShareResolver.kt` + `media/UploadItemFactory.kt` (L1); TV player `ui/tv/TvPlayerScreen.kt` (L3); controller `ui/phone/controller/ControllerScreen.kt`; TV home `ui/tv/TvHomeScreen.kt`; PC `pc/ferry.py` (+ `homenet.py`, `guard.py` since 2.2); log review script `tools/review_logs.py`.
- Unreviewed decisions to go through with the user at 2.2 delivery: H30, H31, H38, D6/H42, D7, B72, H39–H103, B101–B220, plus the new H104+/B221+ (H104–H190, B221–B272 so far).
- User uploads arrive under `/mnt/user-data/uploads/`.
