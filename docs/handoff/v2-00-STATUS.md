# Ferry v2: live status

_Updated: 2026-12-01 ~04:55 IST (night run 1 Dec: Ph19 done, main d38ef29, main run 174 green, Ferry-2.1.174; A6 complete; A7 code audit next). **Runs start as FRESH sessions** from one repeating scheduled task "Ferry hands-free work runs" (~20:52 and ~01:52 IST). Read `00-HANDOFF.md` §0 first, then `VISION.md`, `v2-field-test-feedback.md`, repo `docs/v2-decisions-log.md` (newest; project copy is old) and `docs/v2.1-06-build-log.md` (B-decisions). Mirrors of this file and the handoff: repo `docs/handoff/`._

## Morning summary (for the user — rewrite each run, covering the night's runs)
**1 Dec night run (01:52 IST – ~06:30 IST):** **Ph19 done — all 11 build phases are finished.**
- **About Ferry** on the phone (Settings › About Ferry) and on the TV (Menu › About): version, "© 2026 Saurabh Sawhney · MIT Licence · Built with Claude (Anthropic)", and the third-party notices. MIT `LICENSE` added.
- **Guide with screenshots** (`Ferry-Guide.html`, 26 screenshots) is now built automatically into the delivery zip.
- **Log-review script** (`tools/review_logs.py`): reads the logs zip you will send, merges phone/TV/PC by time, gives a daily summary and flags trouble signs.
- Small wording: TV zoom badge says "Rewind / Fast-forward"; TV home hint "On the phone, open Ferry and tap TV."
- Build **Ferry-2.1.174** green on the first try (not for you yet). Next: the **code check (A7)** — two independent reviewers (Sonnet, then Opus), then a fixer and a re-check, then delivery.
Decisions so far: about **145** (H51–H101, B101–B194). Newest: B188 "tap cast → first frame" check split into video (first frame on TV) and photo (TV cast screen); B189 on the Fire TV a crash is detected as "restarted while busy, no clean stop"; B191 TV About is a panel inside the Menu; B192 notices list each component + licence name + link; B194 test-only scroll fix.
Nothing needs you.

**Progress page** (Refresh button): artifact slug `78744174-8d8c-4112-8868-011037b3874b` (https://claude.ai/artifact/FshmiE6KVBbzWJcAmwkZVU). The page reads db doc `progress/current`; update it with ONE `db_write` (merge, ifVersion from `db_get`) as the last action of each run — see handoff §0.3. Never use publish/edit/declare artifact tools in a run (they wait for approval).

## Stage A (build 2.1)
- [x] A0 research → `docs/v2.1-00-research.md`
- [x] A1 requirements → `docs/v2.1-01-requirements.md` rev 1 (B2 wording per H70)
- [x] A2 design → `docs/v2.1-02-design.md` rev 0 (commit fd9395c); decisions H61–H76
- [x] A3 design audit (2026-11-24 day session, hands-free): brief `docs/v2.1-audit-brief.md`; Sonnet S1–S16 + Opus O1–O17 → 33 confirmed → design **rev 1 = §13 M1–M25**; independent re-check (Sonnet) C1–C15 + D1–D4 all fixed; requirements rev 3; decisions H77–H93; dispositions `docs/v2.1-03-design-audit.md`; snapshot branch `snapshot/v2.1-design-rev0` (tag pushes are blocked by the proxy — use branches). Original plan was: write `docs/v2.1-audit-brief.md` (who/priorities/non-goals + VISION.md + where things are); reviewer 1 **Sonnet** focus: Android/Fire OS platform feasibility, correctness, data safety, tests (→ `docs/v2.1-03a-design-audit-sonnet.md`); reviewer 2 **Opus** focus: vision alignment, simplicity/UX for a non-developer, scope/over-engineering, battery, logging usefulness (→ `docs/v2.1-03b-design-audit-opus.md`); run one after the other, independent; then dispositions → `docs/v2.1-03-design-audit.md` + design rev 1.
- [x] A4 plan → `docs/v2.1-04-code-plan.md` (rev 0, phases + CP101–CP130)
- [x] A5 plan audit: Sonnet PS1–PS21 + Opus PO1–PO18 → `docs/v2.1-05-plan-audit.md` (38 confirmed, PS19 deferred to real logs); independent re-check `docs/v2.1-05c-plan-recheck.md` (E1–E12 fixed, second check F1 fixed) → **plan rev 2**, requirements rev 4 (L6), design §14, decisions H94–H99, CP131–CP145, phase brief rewritten for 2.1; snapshot branch `snapshot/v2.1-plan-rev0`
- [x] **A6 code**: Ph11a ✅ (main run 45342133664), Ph11b ✅ (45446091957, Ferry-2.1.114), Ph12 ✅ (45459451664, Ferry-2.1.118), Ph13 ✅ (45508999413, Ferry-2.1.126), Ph14 ✅ (46286561241, Ferry-2.1.137), Ph15 ✅ (46294569939, Ferry-2.1.143; main 18b5d98 run 46300756313, Ferry-2.1.146), Ph16 ✅ (main 3e5bda1 run 46311373713, Ferry-2.1.149), Ph17a ✅ (main 06af7dd run 46319976825, Ferry-2.1.152), Ph17b ✅ (main e775459 run 46328216971, Ferry-2.1.155; records 4322273), Ph18 ✅ (main b9df5de run 46485266156, Ferry-2.1.166; records b538c76), Ph19 ✅ (main d38ef29 run 46532276383, Ferry-2.1.174). **A6 done.** Phases in order Ph11a → Ph11b → Ph12 → Ph13 → Ph14 → Ph15 → Ph16 → Ph17a → Ph17b → Ph18 → Ph19, each by one phase agent (Opus) following `docs/agents/phase-brief.md`, branch = phase id, CI green, fast-forward to main; record in `docs/v2.1-06-build-log.md` 
- [ ] **A7 code audit** ← IN PROGRESS. Brief `docs/v2.1-07-audit-brief.md`. ✅ Sonnet CS1–CS17 (`docs/v2.1-07a-code-audit-sonnet.md`, 1H/6M/10L). ✅ Opus CO1–CO22 (`docs/v2.1-07b-code-audit-opus.md`, 1H/11M/10L). ✅ Snapshot branch `snapshot/v2.1-pre-audit-fixes` (= 0687872). ⏳ Opus fixer: triage → `docs/v2.1-07-code-audit.md`, fixes on branch `a7-fixes` (progress in `docs/v2.1-progress.md`). Then independent re-check (Sonnet) → `docs/v2.1-07c-code-recheck.md` → merge → deliver `Ferry-2.1.x.zip`
- [ ] User uses 2.1 for a few days → logs zip → review (F30)

## Stage B (build 2.2) — after Stage A logs review
F29, F32, F31, pairing (one-time Allow), F26, F27, F28 rest, F34, F33, F18.

Repo: https://github.com/DrSaurabh/ferry (public; signing passphrase backup in `v2-signing-key-BACKUP.md`).
