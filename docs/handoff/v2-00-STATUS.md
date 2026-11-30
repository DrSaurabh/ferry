# Ferry v2: live status

_Updated: 2026-11-30 ~03:20 IST (night run 30 Nov: Ph16 + Ph17a + Ph17b done; Ph18 next). **Runs start as FRESH sessions** from one repeating scheduled task "Ferry hands-free work runs" (~20:52 and ~01:52 IST). Read `00-HANDOFF.md` §0 first, then `VISION.md`, `v2-field-test-feedback.md`, repo `docs/v2-decisions-log.md` (newest; project copy is old) and `docs/v2.1-06-build-log.md` (B-decisions). Mirrors of this file and the handoff: repo `docs/handoff/`._

## Morning summary (for the user — rewrite each run, covering the night's runs)
**29–30 Nov:** the evening run (29 Nov) finished **Ph14** and **Ph15**; the **night run (30 Nov, 01:52–06:15 IST)** did **Ph16, Ph17a and Ph17b**:
- **Ph14** — Gallery Share sends the original file (location included), "Done — N sent to <PC>" with thumbnails, photo/video preview with pinch zoom.
- **Ph15** — if the PC is off, sends **wait for it** instead of failing (card, banner, "tap to send" notification; checks only while something is waiting).
- **Ph16 done** — the TV now understands the full **phone-controller language** (keys, seek, zoom/pan, volume, typing into TV text boxes, open items) and reports what it can play (decoder limits for the "too large for this TV" message). The phone-side controller screens come in Ph17. Old 2.0 phones still work with the new TV (tested). Build **Ferry-2.1.149** green (not for you yet).
- **Ph17a done** — on the TV: **portrait videos now stand upright** (F17), **zoom and pan** on photos and videos, a TV **Menu** (with "Something's wrong"), the honest **"4K/8K — too large for this TV"** message, and no settings gear in the player. Build **Ferry-2.1.152** green.
- **Ph17b done** — the TV now shows **PDF and text files** (page numbers, ←/→ to turn pages, sharp when zoomed) with a new Documents row; with **no PC** the TV still opens and says "Ready for your phone"; slideshow **shuffle** and **date line** work. Build **Ferry-2.1.155** green, all tests first try.
- **9 of 11 build phases done** (Ph11a–Ph17b). Next: **Ph18** (phone controller), then Ph19 (wording, About, logs), then the code check.
Decisions so far: about **130** (H51–H101, B101–B179). Newest: B176 the TV's Documents row sits between Apps and Other (plan order); B177 the slideshow date line uses the file's modified date (the PC doesn't send date taken); B173 during a cast from the phone the TV Menu shows only "Something's wrong" (zoom from the phone still works); B171 the "too large" message needs a 4K/8K-class decoder limit *and* the video's long side over 2560 px; B164/B170 TV tests notice a lost remote key press, record why, and press again (a long-running test flake; the cause is still being watched); B165 a PDF/text sent to the TV is accepted and shown when Ph17 adds the viewer; B167 while the phone is casting, the TV takes every 2.0 command as before.
Nothing needs you. (Test flakes still watched: TV D-pad keys, CastLoopbackTest "CastService gone".)

**Progress page** (Refresh button): artifact slug `78744174-8d8c-4112-8868-011037b3874b` (https://claude.ai/artifact/FshmiE6KVBbzWJcAmwkZVU). The page reads db doc `progress/current`; update it with ONE `db_write` (merge, ifVersion from `db_get`) as the last action of each run — see handoff §0.3. Never use publish/edit/declare artifact tools in a run (they wait for approval).

## Stage A (build 2.1)
- [x] A0 research → `docs/v2.1-00-research.md`
- [x] A1 requirements → `docs/v2.1-01-requirements.md` rev 1 (B2 wording per H70)
- [x] A2 design → `docs/v2.1-02-design.md` rev 0 (commit fd9395c); decisions H61–H76
- [x] A3 design audit (2026-11-24 day session, hands-free): brief `docs/v2.1-audit-brief.md`; Sonnet S1–S16 + Opus O1–O17 → 33 confirmed → design **rev 1 = §13 M1–M25**; independent re-check (Sonnet) C1–C15 + D1–D4 all fixed; requirements rev 3; decisions H77–H93; dispositions `docs/v2.1-03-design-audit.md`; snapshot branch `snapshot/v2.1-design-rev0` (tag pushes are blocked by the proxy — use branches). Original plan was: write `docs/v2.1-audit-brief.md` (who/priorities/non-goals + VISION.md + where things are); reviewer 1 **Sonnet** focus: Android/Fire OS platform feasibility, correctness, data safety, tests (→ `docs/v2.1-03a-design-audit-sonnet.md`); reviewer 2 **Opus** focus: vision alignment, simplicity/UX for a non-developer, scope/over-engineering, battery, logging usefulness (→ `docs/v2.1-03b-design-audit-opus.md`); run one after the other, independent; then dispositions → `docs/v2.1-03-design-audit.md` + design rev 1.
- [x] A4 plan → `docs/v2.1-04-code-plan.md` (rev 0, phases + CP101–CP130)
- [x] A5 plan audit: Sonnet PS1–PS21 + Opus PO1–PO18 → `docs/v2.1-05-plan-audit.md` (38 confirmed, PS19 deferred to real logs); independent re-check `docs/v2.1-05c-plan-recheck.md` (E1–E12 fixed, second check F1 fixed) → **plan rev 2**, requirements rev 4 (L6), design §14, decisions H94–H99, CP131–CP145, phase brief rewritten for 2.1; snapshot branch `snapshot/v2.1-plan-rev0`
- [ ] **A6 code** ← IN PROGRESS: Ph11a ✅ (main run 45342133664), Ph11b ✅ (45446091957, Ferry-2.1.114), Ph12 ✅ (45459451664, Ferry-2.1.118), Ph13 ✅ (45508999413, Ferry-2.1.126), Ph14 ✅ (46286561241, Ferry-2.1.137), Ph15 ✅ (46294569939, Ferry-2.1.143; main 18b5d98 run 46300756313, Ferry-2.1.146), Ph16 ✅ (main 3e5bda1 run 46311373713, Ferry-2.1.149), Ph17a ✅ (main 06af7dd run 46319976825, Ferry-2.1.152), Ph17b ✅ (main e775459 run 46328216971, Ferry-2.1.155; records 4322273); **next Ph18**. Phases in order Ph11a → Ph11b → Ph12 → Ph13 → Ph14 → Ph15 → Ph16 → Ph17a → Ph17b → Ph18 → Ph19, each by one phase agent (Opus) following `docs/agents/phase-brief.md`, branch = phase id, CI green, fast-forward to main; record in `docs/v2.1-06-build-log.md` 
- [ ] A7 code audit → Opus fixer (snapshot) → independent re-check → deliver `Ferry-2.1.x.zip`
- [ ] User uses 2.1 for a few days → logs zip → review (F30)

## Stage B (build 2.2) — after Stage A logs review
F29, F32, F31, pairing (one-time Allow), F26, F27, F28 rest, F34, F33, F18.

Repo: https://github.com/DrSaurabh/ferry (public; signing passphrase backup in `v2-signing-key-BACKUP.md`).
