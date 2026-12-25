"""Ph31 (plan §4.7, design §9.3): release.yml is dispatch-only with a draft dry run, and its check script accepts a
good release and refuses a bad one (the same updater code a PC runs)."""
import hashlib
import importlib.util
import json
import os

import pytest

from helpers import ROOT
from test_updater import make_zip

YML = os.path.join(ROOT, "..", ".github", "workflows", "release.yml")


def load_check():
    spec = importlib.util.spec_from_file_location("release_check", os.path.join(ROOT, "tools", "release_check.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


RC = load_check()


def test_release_workflow_is_dispatch_only_with_a_dry_run():
    text = open(YML, encoding="utf-8").read()
    on = text.split("\non:", 1)[1].split("\npermissions:", 1)[0]
    assert "workflow_dispatch:" in on and "push" not in on and "pull_request" not in on and "schedule" not in on
    assert "default: true" in on                                   # dry_run is the default
    assert "inputs.dry_run || github.ref != 'refs/heads/main'" in text   # a branch is always a dry run
    assert "--draft" in text and "gh release delete" in text
    assert 'select(.name == "Ferry-2.3.$RUN")' not in text and 'grep -qx "Ferry-2.3.$RUN"' in text   # never -UNVERIFIED
    assert "status=success" in text and "branch=main" in text
    assert "pc/tools/release_check.py" in text and "SHA256SUMS" in text


def write_assets(tmp_path, version="2.2.300", z=None):
    a = tmp_path / "assets"
    a.mkdir()
    z = z or make_zip(version)
    name = "Ferry-PC-%s.zip" % version
    (a / name).write_bytes(z)
    (a / "Ferry.apk").write_bytes(b"apk")
    (a / "SHA256SUMS").write_text("%s  %s\n%s  Ferry.apk\n" % (hashlib.sha256(z).hexdigest(), name,
                                                               hashlib.sha256(b"apk").hexdigest()))
    rel = {"tag_name": "v%s-dryrun-1" % version, "draft": True, "assets": [
        {"name": n, "size": (a / n).stat().st_size, "digest": "sha256:" + hashlib.sha256((a / n).read_bytes()).hexdigest(),
         "browser_download_url": "https://github.com/o/r/releases/download/untagged-1/" + n}
        for n in (name, "Ferry.apk", "SHA256SUMS")]}
    (tmp_path / "rel.json").write_text(json.dumps(rel))
    return str(a), str(tmp_path / "rel.json")


def test_release_check_accepts_a_good_release(tmp_path):
    assets, api = write_assets(tmp_path)
    notes = RC.check(assets, "2.2.300", api)
    assert notes[0].startswith("stage ok") and "digest from the API: yes" in notes and "download_verify ok" in notes


def test_release_check_refuses_bad_ones(tmp_path):
    assets, api = write_assets(tmp_path, z=make_zip(extra={"../evil": "x"}))
    with pytest.raises(Exception):
        RC.check(assets, "2.2.300")
    tmp2 = tmp_path / "b"
    tmp2.mkdir()
    assets, api = write_assets(tmp2)
    rel = json.load(open(api))
    rel["assets"][0]["digest"] = "sha256:" + "0" * 64            # the API's digest differs from the bytes
    json.dump(rel, open(api, "w"))
    with pytest.raises(Exception):
        RC.check(assets, "2.2.300", api)


def test_release_needs_green_windows_tests_too():
    """CS212: the Windows / Python 3.14 tests are only in pc.yml, which android.yml's green run says nothing about."""
    with open(YML, encoding="utf-8") as f:
        find = f.read().split("- name: Find the android.yml run", 1)[1].split("- name:", 1)[0]
    line = next(ln for ln in find.splitlines() if "workflows/pc.yml/runs" in ln)
    assert "head_sha=$SHA" in line and "status=success" in line
    assert 'if [ -z "$PC" ]' in find and "exit 1" in find.split('if [ -z "$PC" ]', 1)[1].splitlines()[0]


# Files of pc/ that are not in the app folder of the user's zip, each with its reason. Everything else must be listed
# in USER_FILES of package.py, or the installed program would miss a module (2.3 Ph36).
NOT_IN_USER_FILES = {"launcher.pyw": "goes beside the app folders", "Ferry.bat": "goes to the top of the zip"}


def user_files():
    spec = importlib.util.spec_from_file_location("package_py", os.path.join(ROOT, "tools", "package.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod.USER_FILES


def test_every_module_and_window_file_is_in_the_zip():
    have = {n for n in os.listdir(ROOT) if n.endswith((".py", ".pyw", ".bat"))}
    for folder, dirs, names in os.walk(os.path.join(ROOT, "window")):
        dirs[:] = [d for d in dirs if d != "__pycache__"]
        have |= {os.path.relpath(os.path.join(folder, n), ROOT).replace(os.sep, "/") for n in names}
    listed = set(user_files())
    assert {"ferry.py", "updater.py", "window/page.html"} <= have
    assert have - listed - set(NOT_IN_USER_FILES) == set(), "add it to USER_FILES in pc/tools/package.py"
    assert not listed & set(NOT_IN_USER_FILES) and set(NOT_IN_USER_FILES) <= have
    assert [n for n in listed if not os.path.isfile(os.path.join(ROOT, *n.split("/")))] == []
