# Ferry v2: live status

_Updated: 2026-12-02 ~02:40 IST (night run 2 Dec): **Stage A DELIVERED — Ferry-2.1.185** (main 1b6c588, android run 185 green, zip on branch `dist`). The scheduled task "Ferry hands-free work runs" is switched off until the user returns with logs. Read `00-HANDOFF.md` first in a new session. Mirrors of this file and the handoff: repo `docs/handoff/`._

## Morning summary (for the user)
**Ferry 2.1 is ready: Ferry-2.1.185.** Download: https://github.com/DrSaurabh/ferry/raw/dist/Ferry-2.1.185.zip
What happened over the last two runs (1 Dec evening + 2 Dec night):
- **Code check (A7) finished.** Two independent reviewers (Sonnet, then Opus) found 39 points. 32 were fixed, 3 rejected with reasons, 4 small ones left for a later 2.1.x. Every point about losing or keeping files was fixed — none deferred.
- Most important fixes: a send waiting for the PC now keeps its rows and file copies when you tap Retry or "Send anyway"; opening Ferry sends a waiting send at once; phone backup of Ferry's data is off; PC log folder stays within its size cap; honest "Not all sent" title; crash lines and battery use logged better.
- A second independent check found 6 more small points (all fixed) and a third check found one more: the clean-up of leftover copies now keeps everything if it can't read the waiting-send list (fixed and checked).
- Final build **Ferry-2.1.185**: all phone, TV, old-Android and PC tests green.
Decisions: about **172** (H51–H103, B101–B220) — list in `docs/v2-decisions-log.md` and `docs/v2.1-06-build-log.md`, to review with you. Newest: H102 audit outcome; B220 keep copies when the list can't be read; B216 Retry rows not confused with old states; B215 leftover copies swept at app start; H103 delivered.
**Needs you:** install 2.1 (README §6 "Updating Ferry": unzip over the old folder, start Ferry.bat; phone and TV then offer "Update"), use it normally for a few days, tap "Something's wrong" when something is off, then press **Z** in the Ferry window and send the logs zip.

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

## Stage B (build 2.2) — after Stage A logs review
F29, F32, F31, pairing (one-time Allow), F26, F27, F28 rest, F34, F33, F18.

Repo: https://github.com/DrSaurabh/ferry (public; signing passphrase backup in `v2-signing-key-BACKUP.md`).
