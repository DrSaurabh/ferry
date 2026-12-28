"""2.2 (design §9.4, M207/M208, CP211/CP212/CP231): `package.py` builds the 2.2 layout with the pinned embeddable
Python (opt-in `--layout v22` in Ph26b; the only layout since Ph26c's flip, B333)."""
import hashlib
import importlib.util
import io
import json
import os
import zipfile

import pytest

from helpers import ROOT, write_app

APK = b"PK\x03\x04" + b"apk" * 2000


def load_package():
    spec = importlib.util.spec_from_file_location("ferry_package", os.path.join(ROOT, "tools", "package.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def fake_embed():
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        for n, d in (("python.exe", b"MZ1"), ("pythonw.exe", b"MZ2"), ("python314.dll", b"dll"),
                     ("python314.zip", b"PK-stdlib"), ("python314._pth", b"python314.zip\r\n.\r\n\r\n#import site\r\n"),
                     ("_ssl.pyd", b"ssl"), ("_ctypes.pyd", b"ctypes"), ("LICENSE.txt", b"PSF LICENSE")):
            zf.writestr(n, d)
    return buf.getvalue()


@pytest.fixture
def pkg(tmp_path, monkeypatch):
    mod = load_package()
    data = fake_embed()
    path = tmp_path / "embed.zip"
    path.write_bytes(data)
    monkeypatch.setattr(mod, "EMBED_SHA256", hashlib.sha256(data).hexdigest())
    mod.test_embed = str(path)
    return mod


def build_v22(pkg, tmp_path, *extra):
    app = tmp_path / "app"
    write_app(app, APK, code=20214, name="2.2.214")
    out = tmp_path / "dist"
    assert pkg.main(["--app-dir", str(app), "--out", str(out), "--embed-zip", pkg.test_embed] + list(extra)) == 0
    return out / "Ferry-2.2.214.zip"


def test_v22_layout(pkg, tmp_path):
    z = build_v22(pkg, tmp_path)
    with zipfile.ZipFile(str(z)) as zf:
        names = zf.namelist()
        assert names == sorted(names)
        app = "Ferry/app-2.2.214/"
        for n in ("ferry.py", "fsapi.py", "fsguard.py", "guard.py", "homenet.py", "paths.py", "qrcodegen.py", "config.py",
                  "desktop.py", "local_api.py", "tray.py", "window/page.html", "window/app.js", "window/style.css",
                  "ferry-icon.svg", "LICENSE.txt", "LICENSE-qrcodegen.txt", "LICENSE", "version.json",
                  "app/Ferry.apk", "app/Ferry.apk.json"):
            assert app + n in names, n
        assert json.loads(zf.read(app + "version.json")) == {"version": "2.2.214"}      # CP203
        assert zf.read(app + "app/Ferry.apk") == APK
        for n in ("Ferry/launcher.pyw", "Ferry/README.txt", "Ferry/runtime/python.exe", "Ferry/runtime/pythonw.exe",
                  "Ferry/runtime/python314.zip", "Ferry/runtime/_ssl.pyd", "Ferry/LICENSES/Python-LICENSE.txt",
                  "Ferry/LICENSES/Ferry-LICENSE.txt"):
            assert n in names, n
        assert zf.read("Ferry/runtime/python314._pth").split() == [b"python314.zip", b"."]   # design §9.4
        assert zf.read("Ferry/LICENSES/Python-LICENSE.txt") == b"PSF LICENSE"
        # Ph26c (M207): the one .bat is the new installer Ferry/Ferry.bat (CRLF) next to app-<ver>/setup_win.py;
        # never the 2.1 Ferry.bat / "Ferry self-test.bat" / ferry.sh, never Tcl/Tk (H126).
        assert [n for n in names if n.endswith((".bat", ".sh"))] == [
            "Ferry/Ferry.bat", app + "on-drive/Install Ferry on this PC.bat",        # 2.3 Ph43: for a pen drive
            app + "on-drive/Run Ferry without installing.bat"]                                       # 2.3 Ph60
        assert b"setup_win.py" in zf.read("Ferry/Ferry.bat") and b"\r\n" in zf.read("Ferry/Ferry.bat")
        assert app + "setup_win.py" in names
        assert not any("tcl" in n.lower() or "tkinter" in n.lower() for n in names)
        assert not any("/tools/" in n or "/tests/" in n for n in names)
        assert all(n.startswith(("Ferry/runtime/", app, "Ferry/LICENSES/")) or n in ("Ferry/launcher.pyw", "Ferry/README.txt", "Ferry/Ferry.bat")
                   for n in names)


def test_v22_is_deterministic(pkg, tmp_path):
    a = build_v22(pkg, tmp_path).read_bytes()
    b = build_v22(pkg, tmp_path).read_bytes()
    assert a == b


def test_v22_no_apk(pkg, tmp_path):
    out = tmp_path / "noapk"
    assert pkg.main(["--no-apk", "--out", str(out), "--embed-zip", pkg.test_embed]) == 0
    z = out / ("Ferry-%s.zip" % pkg.ferry.VERSION)
    with zipfile.ZipFile(str(z)) as zf:
        names = zf.namelist()
    assert not any(n.endswith("Ferry.apk") for n in names)
    assert "Ferry/app-%s/ferry.py" % pkg.ferry.VERSION in names


def test_wrong_embeddable_is_refused(pkg, tmp_path, monkeypatch):
    monkeypatch.setattr(pkg, "EMBED_SHA256", "0" * 64)
    with pytest.raises(SystemExit) as e:
        build_v22(pkg, tmp_path)
    assert "SHA-256" in str(e.value)


def test_download_is_cached_by_sha_and_retried(pkg, tmp_path):
    data = open(pkg.test_embed, "rb").read()
    calls = []

    class Resp(io.BytesIO):
        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False

    def opener(url, timeout):
        calls.append(url)
        if len(calls) == 1:
            raise OSError("network hiccup")
        return Resp(data)
    cache = tmp_path / "cache"
    assert pkg.get_embeddable(str(cache), opener=opener, pause=0) == data
    assert len(calls) == 2 and calls[0] == pkg.EMBED_URL                                 # one retry (CP239)
    assert (cache / ("%s.zip" % pkg.EMBED_SHA256)).read_bytes() == data
    assert pkg.get_embeddable(str(cache), opener=lambda *a, **k: pytest.fail("no download when cached")) == data


def test_bad_download_is_not_cached(pkg, tmp_path):
    class Resp(io.BytesIO):
        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False
    cache = tmp_path / "cache"
    with pytest.raises(SystemExit):
        pkg.get_embeddable(str(cache), opener=lambda url, timeout: Resp(b"not the zip"), pause=0)
    assert not cache.exists() or not os.listdir(str(cache))


def test_pinned_embeddable_constants():
    mod = load_package()
    assert mod.EMBED_VERSION.startswith("3.14.")                                          # CP212
    assert mod.EMBED_URL == "https://www.python.org/ftp/python/%s/python-%s-embed-amd64.zip" % ((mod.EMBED_VERSION,) * 2)
    assert len(mod.EMBED_SHA256) == 64 and int(mod.EMBED_SHA256, 16) >= 0


def test_layout_switch_is_gone(pkg, tmp_path):
    """CP231 flip (Ph26c, B333): one layout; `--layout` is refused, nothing is written."""
    with pytest.raises(SystemExit):
        pkg.main(["--layout", "v21", "--no-apk", "--out", str(tmp_path / "d"), "--embed-zip", pkg.test_embed])
    assert not (tmp_path / "d").exists()


def test_line_endings_guide_and_licence(pkg, tmp_path):
    """2.1 rules kept in the 2.2 layout (Ph19 A1/A3): CRLF for README/.bat/licences, LF for .py; the guide beside
    ferry.py (served at /guide); LICENSE = the repo root's MIT text = LICENSE.txt."""
    guide = tmp_path / "Ferry-Guide.html"
    guide.write_bytes(b"<!doctype html><title>Ferry guide</title>")
    z = build_v22(pkg, tmp_path, "--guide", str(guide))
    app = "Ferry/app-2.2.214/"
    with zipfile.ZipFile(str(z)) as zf:
        for n in ("Ferry/README.txt", "Ferry/Ferry.bat", app + "LICENSE.txt", app + "on-drive/Read me first.txt",
                  app + "on-drive/Install Ferry on this PC.bat", app + "on-drive/Run Ferry without installing.bat"):
            d = zf.read(n)
            assert b"\r\n" in d and b"\n" not in d.replace(b"\r\n", b""), n
        for n in (app + "ferry.py", app + "setup_win.py"):      # (.pyw has no eol rule: CRLF on a Windows checkout)
            assert b"\r\n" not in zf.read(n), n
        assert zf.read(app + "Ferry-Guide.html") == guide.read_bytes()
        lic = zf.read(app + "LICENSE").replace(b"\r\n", b"\n")
        assert b"MIT License" in lic and b"Copyright (c) 2026 Saurabh Sawhney" in lic
        assert zf.read(app + "LICENSE") == zf.read(app + "LICENSE.txt") == zf.read("Ferry/LICENSES/Ferry-LICENSE.txt")
        assert "Ferry/DEVICE-CHECKLIST.txt" not in zf.namelist()                 # A7 (CO13)
