"""2.2 CP237 / CP250: CI-only PC switches need FERRY_CI=1 and never work in a packaged copy (version.json)."""
import json
import os
import subprocess
import sys

import pytest

import ferry
from helpers import ROOT, FerryProcess


def test_allowed_only_with_ferry_ci(tmp_path):
    assert ferry.ci_flags_allowed({"FERRY_CI": "1"}, str(tmp_path))
    assert not ferry.ci_flags_allowed({}, str(tmp_path))
    assert not ferry.ci_flags_allowed({"FERRY_CI": "true"}, str(tmp_path))
    (tmp_path / "version.json").write_text('{"version":"2.2.214"}')
    assert not ferry.ci_flags_allowed({"FERRY_CI": "1"}, str(tmp_path))       # packaged copy: never


def test_parse_args_refuses_without_ci(monkeypatch):
    monkeypatch.delenv("FERRY_CI", raising=False)
    with pytest.raises(SystemExit):
        ferry.parse_args(["--test-adapters=none"])
    monkeypatch.setenv("FERRY_CI", "1")
    assert ferry.parse_args(["--test-adapters=none"]).test_adapters == "none"


def test_flag_hidden_from_help():
    out = subprocess.run([sys.executable, os.path.join(ROOT, "ferry.py"), "--help"], capture_output=True, text=True)
    assert "--test-adapters" not in out.stdout


def test_refused_message_in_a_real_start(tmp_path):
    env = dict(os.environ)
    env.pop("FERRY_CI", None)
    out = subprocess.run([sys.executable, os.path.join(ROOT, "ferry.py"), "--test-adapters=none",
                          "--data-dir", str(tmp_path)], capture_output=True, text=True, env=env, timeout=30)
    assert out.returncode != 0 and "test switch" in out.stderr


def test_test_adapters_none_logs_used_none(tmp_path, monkeypatch):
    monkeypatch.setenv("FERRY_CI", "1")
    p = FerryProcess(tmp_path, "--test-adapters=none", "--discovery-port=0")
    try:
        from helpers import await_log
        lines = await_log(p.port, p.log_path)
        assert "Ferry %s started" % ferry.VERSION in lines[0]
        assert any("net.ifaces used=none" in ln for ln in lines)
    finally:
        p.close()


def test_version_json_wins(tmp_path):
    (tmp_path / "version.json").write_text(json.dumps({"version": "2.2.214"}))
    assert ferry._version_json("2.2.0", str(tmp_path)) == "2.2.214"
    (tmp_path / "version.json").write_text('{"version":"evil<script>"}')
    assert ferry._version_json("2.2.0", str(tmp_path)) == "2.2.0"
    assert ferry._version_json("2.2.0", str(tmp_path / "nowhere")) == "2.2.0"


def test_fs_test_root_needs_ferry_ci(monkeypatch, tmp_path):
    """Ph25b (CP217, CP237): --fs-test-root (PC-F's explorer drive "T") is a CI-only switch."""
    monkeypatch.delenv("FERRY_CI", raising=False)
    with pytest.raises(SystemExit):
        ferry.parse_args(["--fs-test-root", str(tmp_path)])
    monkeypatch.setenv("FERRY_CI", "1")
    assert ferry.parse_args(["--fs-test-root", str(tmp_path)]).fs_test_root == str(tmp_path)


def test_fs_test_root_hidden_and_refused_in_a_real_start(tmp_path):
    out = subprocess.run([sys.executable, os.path.join(ROOT, "ferry.py"), "--help"], capture_output=True, text=True)
    assert "--fs-test-root" not in out.stdout
    env = dict(os.environ)
    env.pop("FERRY_CI", None)
    out = subprocess.run([sys.executable, os.path.join(ROOT, "ferry.py"), "--fs-test-root", str(tmp_path),
                          "--data-dir", str(tmp_path / "d")], capture_output=True, text=True, env=env, timeout=30)
    assert out.returncode != 0 and "test switch" in out.stderr
