# Ferry

Move photos, videos and files between an Android phone, a Fire TV and a Windows PC over home Wi-Fi.

- `pc/` — the Ferry PC program (Python, standard library only)
- `android/` — the Ferry Android app (phone + Fire TV), built by GitHub Actions
- `docs/` — requirements, design, audits and decisions
- `tools/` — `review_logs.py` (reads the logs zip made in the Ferry window under Logs: summary, distress signals G1–G17,
  facts to check) and `build_guide.py` (builds the help page `Ferry-Guide.html` from `docs/guide/guide.md` + CI screenshots)

Ferry runs on Windows 10 and 11 without installing anything else, either installed or straight from a pen drive that Ferry
makes itself (Settings > Put Ferry on a pen drive). The app is for Android 7.1 and later and for Fire TV. Phones, TVs and PCs
can send files to each other and look inside each other, read-only; nothing leaves the home network.

**Ferry 2.3**: requirements `docs/v2.3-02-requirements.md`, design `docs/v2.3-03-design.md`, plan
`docs/v2.3-04-code-plan.md`, records of the build `docs/build/2.3/`, and the hand-off (what CI does not prove, how to
review the user's logs) `docs/v2.3-handoff.md`. Licence: MIT (`LICENSE`).
