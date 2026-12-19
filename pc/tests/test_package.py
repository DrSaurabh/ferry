"""tools/package.py builds the user zip with the app pair [B25] [CP7] (plan §2.11). Contents of the (2.2-layout)
zip: test_package_v22.py (Ph26c flip, B333: the 2.1-layout contents tests moved there)."""
import os
import subprocess
import sys

from helpers import ROOT, write_app

APK = b"PK\x03\x04" + os.urandom(5000)


def build(tmp_path, app_dir, out="dist"):
    return subprocess.run([sys.executable, os.path.join(ROOT, "tools", "package.py"), "--app-dir", str(app_dir),
                           "--out", str(tmp_path / out)], capture_output=True, text=True, timeout=60)


def test_missing_apk_fails(tmp_path):
    app = tmp_path / "app"
    write_app(app, APK)
    os.unlink(str(app / "Ferry.apk"))
    r = build(tmp_path, app)
    assert r.returncode == 1 and "missing" in r.stderr
    assert not (tmp_path / "dist").exists() or not os.listdir(str(tmp_path / "dist"))


def test_sha_mismatch_fails(tmp_path):
    app = tmp_path / "app"
    write_app(app, APK, sha256="0" * 64)
    r = build(tmp_path, app)
    assert r.returncode == 1 and "does not match" in r.stderr


def test_pc_licence_is_the_repo_licence():
    """A1: pc/LICENSE.txt is the MIT text of the repo root's LICENSE (same bytes)."""
    root_lic = os.path.join(os.path.dirname(ROOT), "LICENSE")
    if not os.path.exists(root_lic):  # the user's zip has no repo root
        return
    with open(root_lic, "rb") as a, open(os.path.join(ROOT, "LICENSE.txt"), "rb") as b:
        assert a.read() == b.read()
