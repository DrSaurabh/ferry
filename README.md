# Ferry

Move photos, videos and files between an Android phone, a Fire TV and a Windows PC over home Wi-Fi.

- `pc/` — the Ferry PC program (Python, standard library only)
- `android/` — the Ferry Android app (phone + Fire TV), built by GitHub Actions
- `docs/` — requirements, design, audits and decisions
- `tools/` — `review_logs.py` (reads the logs zip the PC makes with **Z**: summary, distress signals G1–G11, facts to
  check) and `build_guide.py` (builds `Ferry-Guide.html` from `docs/guide/guide.md` + CI screenshots)

**Ferry 2.1**: requirements `docs/v2.1-01-requirements.md`, design `docs/v2.1-02-design.md`, plan
`docs/v2.1-04-code-plan.md`, build log `docs/v2.1-06-build-log.md`, and the hand-off (what CI does not prove, how to
review the user's logs) `docs/v2.1-handoff.md`. Licence: MIT (`LICENSE`).
