#!/usr/bin/env python3
"""Build dist/Ferry-<version_name>.zip for the user (plan §2.11, [B25] [CP7]).

    python tools/package.py [--app-dir app] [--out dist] [--guide Ferry-Guide.html]

The zip holds the PC program and the app pair app/Ferry.apk + app/Ferry.apk.json (written by CI). It refuses
to build without a consistent pair. Deterministic: fixed timestamps, sorted entries, CRLF for .txt/.bat.
2.1 (Ph19, A1, A3): the zip also holds the MIT `LICENSE` (the repo root's file; `pc/LICENSE.txt` is the same text)
and, with `--guide`, `Ferry-Guide.html` (built by `tools/build_guide.py` in CI, served by the PC at /guide).

2.2 Ph26b (design §9.4, M207/M208, CP211/CP212/CP231): `--layout v22` builds the new layout instead
(`Ferry-<ver>-v22.zip`): Ferry/launcher.pyw, Ferry/runtime/ (the pinned embeddable Python, SHA-256 checked,
`python314._pth` = python314.zip + .), Ferry/app-<ver>/ (ferry.py, modules, window/, version.json, app/Ferry.apk),
Ferry/README.txt, Ferry/LICENSES/. The default layout stays the 2.1 one (with Ferry.bat) until Ph26c flips it.
`--no-apk` builds without the app pair (pc.yml's Windows packaging check on branches).
"""
import hashlib
import io
import json
import time
import urllib.request
import argparse
import os
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if ROOT not in sys.path:
    sys.path.insert(0, ROOT)
import ferry  # noqa: E402

FIXED = (2026, 11, 14, 12, 0, 0)
USER_FILES = ["Ferry.bat", "Ferry self-test.bat", "ferry.sh", "ferry.py", "fsapi.py", "fsguard.py",   # 2.2 (CP205)
              "guard.py", "homenet.py", "paths.py", "qrcodegen.py", "ferry-icon.svg", "README.txt", "LICENSE.txt", "LICENSE-qrcodegen.txt",
              "config.py", "desktop.py", "local_api.py", "tray.py",                                     # 2.2 Ph26a
              "window/page.html", "window/app.js", "window/style.css"]
CRLF = {"README.txt", "LICENSE.txt", "LICENSE-qrcodegen.txt", "Ferry.bat", "Ferry self-test.bat",
        "LICENSE", "install/Ferry.bat"}
REPO_LICENSE = os.path.join(os.path.dirname(ROOT), "LICENSE")
EXEC = {"ferry.sh", "ferry.py"}

# CP212 (B299): newest 3.14.x amd64 embeddable that was >= 2 weeks old when Ph26b started (15 Dec 2026): 3.14.10
# (released 25 Oct 2026; 3.14.11 of 8 Dec was too new). SHA-256 = python.org's published sha256_sum for this file
# (api/v2/downloads/release_file), equal to the hash of the download computed in CI.
EMBED_VERSION = "3.14.10"
EMBED_URL = "https://www.python.org/ftp/python/3.14.10/python-3.14.10-embed-amd64.zip"
EMBED_SHA256 = "90905e64a840557d8c1bc4f5b74db3d7ee85e3ffb217611cac1c7813acea4159"
EMBED_PTH = "python314._pth"
PTH_TEXT = b"python314.zip\r\n.\r\n"          # design §9.4: only the stdlib zip and the runtime folder
NOT_IN_APP = {"Ferry.bat", "Ferry self-test.bat", "ferry.sh", "README.txt"}   # v22: Ph26c writes the new Ferry.bat
LAUNCHER = "launcher.pyw"
SETUP = "setup_win.py"
NEW_BAT = "install/Ferry.bat"                     # Ph26c (M207): the 2.2 Ferry.bat (runs app-<ver>\\setup_win.py)


def sha256_of(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def get_embeddable(cache_dir, local=None, sha=None, url=None, opener=None, tries=3, pause=5.0):
    """CP211/CP239: the pinned embeddable, from `local`, else the cache (file named by its SHA-256), else
    downloaded (2 retries). The hash is always checked; a wrong file is never used or cached."""
    sha, url, opener = sha or EMBED_SHA256, url or EMBED_URL, opener or urllib.request.urlopen
    if local:
        with open(local, "rb") as f:
            data = f.read()
        if sha256_of(data) != sha:
            raise SystemExit("package.py: %s is not the pinned embeddable (SHA-256 differs)" % local)
        return data
    cached = os.path.join(cache_dir, "%s.zip" % sha)
    if os.path.isfile(cached):
        with open(cached, "rb") as f:
            data = f.read()
        if sha256_of(data) == sha:
            return data
    last = None
    for i in range(tries):
        try:
            with opener(url, timeout=120) as r:
                data = r.read()
            if sha256_of(data) != sha:
                raise SystemExit("package.py: the download of %s has the wrong SHA-256 (%s)" % (url, sha256_of(data)))
            os.makedirs(cache_dir, exist_ok=True)
            with open(cached + ".part", "wb") as f:
                f.write(data)
            os.replace(cached + ".part", cached)
            return data
        except OSError as e:
            last = e
            if i + 1 < tries:
                time.sleep(pause)
    raise SystemExit("package.py: couldn't download %s: %s" % (url, last))


def runtime_entries(embed: bytes):
    """Ferry/runtime/*: the embeddable as published, with python314._pth replaced (no Tcl/Tk in it, H126)."""
    out = []
    with zipfile.ZipFile(io.BytesIO(embed)) as zf:
        names = [i.filename for i in zf.infolist() if not i.is_dir()]
        assert EMBED_PTH in names, "no %s in the embeddable" % EMBED_PTH
        for n in names:
            assert "tcl" not in n.lower() and "tkinter" not in n.lower(), n
            out.append(("Ferry/runtime/" + n, PTH_TEXT if n == EMBED_PTH else zf.read(n), False))
        psf = zf.read("LICENSE.txt") if "LICENSE.txt" in names else None
    return out, psf


def v22_entries(version_name, embed, app_dir=None, guide=None):
    """Design §9.4 / M207 / M208 layout (Ph26b: opt-in, CP231)."""
    app = "Ferry/app-%s/" % version_name
    entries = [(app + n, read(n), n in EXEC) for n in USER_FILES if n not in NOT_IN_APP]
    entries.append((app + ferry.VERSION_JSON, json.dumps({"version": version_name}).encode(), False))   # CP203
    lic = REPO_LICENSE if os.path.isfile(REPO_LICENSE) else os.path.join(ROOT, "LICENSE.txt")
    entries.append((app + "LICENSE", read("LICENSE", lic), False))
    if guide:
        with open(guide, "rb") as f:
            entries.append((app + ferry.GUIDE_NAME, f.read(), False))
    if app_dir:
        for n in (ferry.APK_NAME, ferry.APK_JSON):
            with open(os.path.join(app_dir, n), "rb") as f:
                entries.append((app + "app/" + n, f.read(), False))
    entries.append((app + SETUP, read(SETUP), False))                    # Ph26c: the install step (M207)
    entries.append(("Ferry/Ferry.bat", read(NEW_BAT), False))
    entries.append(("Ferry/" + LAUNCHER, read(LAUNCHER), False))
    entries.append(("Ferry/README.txt", read("README.txt"), False))
    rt, psf = runtime_entries(embed)
    entries += rt
    if psf is not None:
        entries.append(("Ferry/LICENSES/Python-LICENSE.txt", psf, False))
    entries.append(("Ferry/LICENSES/Ferry-LICENSE.txt", read("LICENSE", lic), False))
    return entries


def add(zf, arcname, data, executable=False):
    zi = zipfile.ZipInfo(arcname, FIXED)
    zi.create_system = 3
    zi.external_attr = ((0o100755 if executable else 0o100644) << 16)
    zi.compress_type = zipfile.ZIP_DEFLATED
    zf.writestr(zi, data)


def read(name, path=None):
    with open(path or os.path.join(ROOT, name), "rb") as f:
        data = f.read()
    if name in CRLF:
        data = data.replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
    elif name.endswith((".py", ".sh")):          # (.gitattributes keeps these LF on every checkout)
        assert b"\r\n" not in data, name
    return data


def stamp(src, version_name):
    """A7 (CO5): the zipped ferry.py carries the same version number as the app (2.1.<run>), so the PC window,
    the /info answer, the logs and the phone/TV About all show one number."""
    old = ('VERSION = "%s"' % ferry.VERSION).encode()
    assert src.count(old) == 1, "VERSION line not found in ferry.py"
    return src.replace(old, ('VERSION = "%s"' % version_name).encode(), 1)


def main(argv=None):
    p = argparse.ArgumentParser(description="Build the user zip Ferry-<version>.zip")
    p.add_argument("--app-dir", default=os.path.join(ROOT, "app"), help="folder with Ferry.apk + Ferry.apk.json")
    p.add_argument("--out", default=os.path.join(ROOT, "dist"), help="output folder")
    p.add_argument("--guide", help="Ferry-Guide.html to put next to ferry.py (A3)")
    p.add_argument("--layout", choices=["v21", "v22"], default="v21", help="v22: the 2.2 layout (Ph26b, opt-in)")
    p.add_argument("--no-apk", action="store_true", help="build without Ferry.apk (branch packaging check)")
    p.add_argument("--version-name", default=None, help="with --no-apk: the version (default ferry.VERSION)")
    p.add_argument("--embed-zip", default=None, help="v22: a local copy of the pinned embeddable zip")
    p.add_argument("--embed-cache", default=os.environ.get("FERRY_EMBED_CACHE") or
                   os.path.join(os.path.expanduser("~"), ".cache", "ferry-embed"), help="v22: download cache")
    p.add_argument("--print-embed-sha", action="store_true", help="print the pinned SHA-256 (CI cache key)")
    a = p.parse_args(argv)
    if a.print_embed_sha:
        print(EMBED_SHA256)
        return 0
    assert ferry.VERSION.startswith("2."), ferry.VERSION
    if a.no_apk:
        state, meta = "ok", {"version_name": a.version_name or ferry.VERSION}
    else:
        state, meta, _ = ferry.AppBundle(a.app_dir).status()
    if state != "ok":
        why = {"missing": "Ferry.apk or Ferry.apk.json is missing",
               "invalid": "Ferry.apk.json is not valid",
               "copying": "Ferry.apk does not match Ferry.apk.json (size or sha256)"}[state]
        print("package.py: can't build the zip: %s in %s" % (why, a.app_dir), file=sys.stderr)
        return 1
    os.makedirs(a.out, exist_ok=True)
    if a.layout == "v22":
        entries = v22_entries(meta["version_name"], get_embeddable(a.embed_cache, a.embed_zip),
                              None if a.no_apk else a.app_dir, a.guide)
        return write_zip(os.path.join(a.out, "Ferry-%s-v22.zip" % meta["version_name"]), entries)
    out = os.path.join(a.out, "Ferry-%s.zip" % meta["version_name"])
    entries = [("Ferry/" + n, stamp(read(n), meta["version_name"]) if n == "ferry.py" else read(n), n in EXEC)
               for n in USER_FILES]
    lic = REPO_LICENSE if os.path.isfile(REPO_LICENSE) else os.path.join(ROOT, "LICENSE.txt")  # same text (A1)
    entries.append(("Ferry/LICENSE", read("LICENSE", lic), False))
    if a.guide:
        with open(a.guide, "rb") as f:
            entries.append(("Ferry/" + ferry.GUIDE_NAME, f.read(), False))
    for n in () if a.no_apk else (ferry.APK_NAME, ferry.APK_JSON):
        with open(os.path.join(a.app_dir, n), "rb") as f:
            entries.append(("Ferry/app/" + n, f.read(), False))      # binary: no line-ending changes
    return write_zip(out, entries)


def write_zip(out, entries):
    names = [e[0] for e in entries]
    assert len(names) == len(set(names)), "duplicate zip entries"
    with zipfile.ZipFile(out, "w") as zf:
        for arcname, data, ex in sorted(entries, key=lambda e: e[0]):
            add(zf, arcname, data, ex)
    print("%s  %d bytes" % (out, os.path.getsize(out)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
