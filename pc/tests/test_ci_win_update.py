"""2.3 Ph37 (CP314): pc/tools/ci_win_update.py's own logic (the update itself runs on Windows: pc.yml, package-win)."""
import os
import sys

from helpers import ROOT

sys.path.insert(0, os.path.join(ROOT, "tools"))
import ci_win_update as u  # noqa: E402


def test_the_old_zip_is_the_pinned_one():
    assert u.OLD_SHA256 == "7c4e580197d29fc82d4da146719cc9734359247bb7b3ec3d858e737d5819bfd1"
    assert u.OLD_REF == "refs/heads/snapshot/dist-2.2.371" and u.OLD_ZIP == "Ferry-2.2.371.zip"


def test_every_kind_of_change_to_a_file_is_seen(tmp_path):
    for n in ("a", "b", "c"):
        (tmp_path / n).write_bytes(b"1")
        os.utime(str(tmp_path / n), (1, 1))
    before = u.tree(str(tmp_path))
    assert u.tree_diff(before, u.tree(str(tmp_path))) == []
    (tmp_path / "a").write_bytes(b"2")
    os.utime(str(tmp_path / "a"), (1, 1))          # same size, same date, other content
    (tmp_path / "b").unlink()
    os.utime(str(tmp_path / "c"), (2, 2))
    (tmp_path / "d").write_bytes(b"1")
    assert u.tree_diff(before, u.tree(str(tmp_path))) == ["changed a", "gone b", "changed c", "new d"]


def test_settings_may_gain_keys_but_not_lose_or_change_one():
    old = {"log_detail": "normal", "updates": {"check": False, "auto_install": False}}
    assert u.settings_diff(old, dict(old, new=1, updates={"check": False, "auto_install": False, "x": 1})) == []
    assert u.settings_diff(old, {"log_detail": "detailed", "updates": {"auto_install": False}}) == [
        "log_detail: 'normal' -> 'detailed'", "updates.check: False -> None"]


def test_the_id_is_asked_for_once_ph38_is_done(tmp_path):
    d = tmp_path / "docs" / "build" / "2.3"
    d.mkdir(parents=True)
    assert u.id_needed(str(tmp_path)) is False
    (d / "ph38.md").write_text("Status: open\n")
    assert u.id_needed(str(tmp_path)) is False
    (d / "ph38.md").write_text("Status: done\n")
    assert u.id_needed(str(tmp_path)) is True
