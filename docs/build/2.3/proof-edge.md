Status: done

# Edge proof of CP318 (Ph38 step 1)
25 Dec 2026. Branch `proof-edge` (never merged), code in `proof-edge/`, workflow `.github/workflows/proof-edge.yml`.
**The proof holds: (a), (b), (c) pass in the `--app=` window. No normal tab is needed.**

Runs: **51852641849** green (job 160308844976 `app`, 160308845248 `tab`). First run 51852440122 was red only in two extra checks, because the driver picked the same file twice (see notes).
Runner `windows-latest`, Edge 159.0.4402.55, Python 3.14. Edge started with `desktop.edge_path()` and `desktop.edge_args()`; added for the driving: `--remote-debugging-port=0`, `--user-data-dir=<temp>`, `--no-first-run`. `display-mode: standalone` was true. The `tab` job (`--new-window <url>`) gave the same results.

| | How | Result (`app`, run 51852641849) |
|---|---|---|
| a | 3 files put into `<input type=file multiple>` over the port | name, size, date (ms) equal; contents read back by `fetch`, SHA-256 equal |
| a | mouse input on **Send files**, Windows' own **Open** dialog, 3 names typed in | same, equal; dialog belongs to the app window |
| b | 1 file dropped over the port (`Input.dispatchDragEvent`) | name, size, date, contents equal |
| b | 2 files dragged from another program's window (Windows drag and drop, mouse input) | equal; the source got `Copy` |
| c | 300 MB `fetch`, body = the `File` | below |

Names tried: spaces, umlaut, `'`, `&`, `%`, `#`; also an empty file.

(c) `Content-Length: 314572800`, no `Transfer-Encoding`, 314572800 bytes received, SHA-256 equal. Memory of the receiving Python process, sampled every 10 ms:

| Case | Time | Working set before → peak | Private before → peak |
|---|---|---|---|
| full speed | 1.0 s | 24.6 → 26.9 MB | 14.5 → 16.6 MB |
| slow receiver (20 ms pause per MB) | 7.1 s | 24.8 → 27.3 MB | 14.5 → 16.6 MB |
| control: body read whole on purpose | 3.5 s | 25.3 → 325.3 MB | 14.5 → 315.1 MB |

At every 50 MB mark private memory was 15.5–15.6 MB. All Edge processes together: 288 → 296 MB with the slow receiver, sampled roughly, so Edge showed no sign of holding the file either.

## What this proves, and what not
- The debugging port alone proves only that the page gets the files: it skips the button, the dialog and Windows' drag and drop. That is why the second (a) and (b) rows exist: they use mouse input injected into Windows, the real dialog and a real Windows drag.
- Still not a person: the dialog was filled in by window messages, and the drag came from a small test window, **not from Explorer**. Design §15 already leaves dropping from Explorer to his PC; it stays there.
- Edge had a fresh profile of its own. Ferry uses the person's normal profile, where Edge may already be running, with extensions or company rules. Not tested.
- The receiver was a small `http.server` (HTTP/1.0, threads, 1 MiB reads, as in `ferry.py`), **not Ferry**, over loopback, and it only hashed. Passing the body on to a second Ferry is not covered: measure again in Ph39/Ph40.
- The page had the window's CSP, except that inline styles were allowed.

## Notes for Ph40
- Set `input.value = ""` before each choice: without it, choosing the same file again fired no `change` event (first run red, green with it).
- A dropped **folder** arrives in `dataTransfer.files` like a file of size 0. Tell it by `items[i].webkitGetAsEntry().isDirectory`, read inside the `drop` handler, before any `await`.
- `dragover` needs `preventDefault()`. Send names encoded (`encodeURIComponent`). A header of our own on `fetch` (`X-Ferry-Local` here) works.
- The drivers `real_dialog` and `real_drop` in `proof-edge/edge_proof.py` worked in both runs and both modes; they can be reused in `ci_win_check.py`.
