# Ferry v2: live status

_Updated: 2026-12-07 ~06:00 IST (night run). **Stage B (Ferry 2.2), B6 code**: Ph21a, Ph21b, Ph21c, Ph21d done (safety block complete). **Next: Ph24b (shared-photo location, CP240), then Ph22a.** Read `00-HANDOFF.md` first in a new session._

## Morning summary (for the user)
**7 Dec (night):** the safety part of Ferry 2.2 is now built and tested. Every file sent from the phone to the PC, and every file copied from the PC to the phone or TV, is now checked end to end; a damaged copy is sent again once and, if still wrong, is not kept and Ferry says "Couldn't send intact — try again". Ferry now installs only its own updates ("This isn't a Ferry update — not installed" for anything else). The automatic tests now also prove that a phone and TV with today's Ferry 2.1 update to 2.2 without losing their setup, and an extra TV test runs on the same Fire OS level as your TV stick. 4 of 26 build steps done; next comes the new look.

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

## Stage B (build 2.2)
- [x] B0 research → `docs/v2.2-00-research.md`
- [x] B1 requirements → `docs/v2.2-01-requirements.md` rev 2 (rev 1 approved 3 Dec; rev 2 from B3)
- [x] B2 design → `docs/v2.2-02-design.md` rev 0 + mockups `docs/design/v2.2/`; decisions H104–H138
- [x] B3 design audit: Sonnet `v2.2-03a`, Opus `v2.2-03b`, triage `v2.2-03-design-audit.md` → design **rev 1** (§17 M201–M242), re-check `v2.2-03c` (M243–M250); H139–H172; snapshot `snapshot/v2.2-design-rev0`
- [x] B4 plan → `docs/v2.2-04-code-plan.md` rev 0 (Ph21a–Ph34, CP201–CP223), phase brief for 2.2; H173–H177; snapshot `snapshot/v2.2-plan-rev0`
- [x] **B5 plan audit** (6 Dec): Sonnet `v2.2-05a` (PS201+), Opus `v2.2-05b` (PO201+), snapshot `snapshot/v2.2-plan-rev0-audited`; Opus triage `v2.2-05-plan-audit.md` (48 ids → 39 rows: 31 confirmed, 8 partly, 0 rejected) → plan rev 1 (CP224–CP242, H178–H186); Sonnet re-check `v2.2-05c-plan-recheck.md` (E201–E212: 2 major, 9 minor, 1 nit) → all fixed → **plan rev 2** (CP243–CP252, H187–H189, final 5cdbeae). Snapshot `snapshot/v2.1-final` = 1b6c588 pushed (CP204).
- [ ] **B6 code** (Ph21a → Ph34, 26 phases, ~80–100 agent-hours) 
  - ✅ Ph21a PC safety foundations (main 491b9c7, android 47644199313 + pc 47644199314 green, Ferry-2.1.188 verified; B221–B224)
  - ✅ Ph21b Android server safety + version 2.2 (main f513868, android 47651091587 + pc 47651091592 green after 1 re-run, **Ferry-2.2.190** verified; B225–B227). Watch: phone `ControllerTest.tvGoneThenBackOnResume` and Windows 3.14 `test_loopback_answered` (WinError 10053) flaked once each.
  - ✅ Ph21c end-to-end integrity on the phone + Ferry-only APKs (code aa42835, main 0708062; [emu] 47702059123 green; main android 47705907337 green after 1 re-run (TV D-pad flake), **Ferry-2.2.194** verified, pc 47705907563 green; B228–B234 — deviations B229 hash while writing, B230 same version code accepted, B231 different-key case JVM-only)
  - ✅ Ph21d 2.1.185 → 2.2 update job + emulator-tv28 job (code 69654a6, main 6c66b5a; [emu] 47716773521 all green; main android 47718944690 **green on attempt 1** (package + dist, **Ferry-2.2.197** verified, confirmed by coordinator); B235–B238)
  - ✅ Ph24b shared photos keep their location (code 5bf9eec, main 7d8db3d + docs 5e4ff34; [emu] 47855319798 green; main android 47860194876 green attempt 1, **Ferry-2.2.199** verified, pc 47860195200 green; B239–B243; `ShareGpsTest` proves GPS kept for `external_primary/file/<id>`)
  - ☐ Next: **Ph22a** ← NOW → Ph22b → Ph22b → Ph23 … Ph34 → B7 code audit → delivery (handoff §0a)

Repo: https://github.com/DrSaurabh/ferry (public; signing passphrase backup in `v2-signing-key-BACKUP.md`).
