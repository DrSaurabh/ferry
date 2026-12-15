"""2.2 Ph26b (design M208, M247): ferry.py's side of the launcher contract - data/ferry.pid, data/start-ok.json only
after /api/v1/info answers locally (and the tray icon was added where Ferry has one), launcher.log in the log zip,
and a real start writing both files."""
import json
import os
import subprocess
import sys
import time
import zipfile

import ferry
from helpers import ROOT


def test_marker_after_info_answers_with_this_version(tmp_path):
    lines, answers = [], iter([None, "2.1.185", ferry.VERSION])
    assert ferry.good_start_check(8765, "ok", "ok", lines.append, str(tmp_path), fetch=lambda port: next(answers),
                                  wait=0)
    marker = json.loads((tmp_path / ferry.START_OK_NAME).read_text())
    assert marker["version"] == ferry.VERSION and marker["time_ms"] > 0
    assert lines == ["update.start_check info=ok udp=ok tray=ok"]


def test_no_marker_when_info_never_answers(tmp_path):
    lines = []
    assert not ferry.good_start_check(8765, "ok", "ok", lines.append, str(tmp_path), fetch=lambda p: None, tries=3,
                                      wait=0)
    assert not (tmp_path / ferry.START_OK_NAME).exists()
    assert lines == ["update.start_check info=failed udp=ok tray=ok"]


def test_no_marker_when_the_tray_icon_failed(tmp_path):
    lines = []
    assert not ferry.good_start_check(8765, "ok", "failed", lines.append, str(tmp_path),
                                      fetch=lambda p: ferry.VERSION, wait=0)
    assert not (tmp_path / ferry.START_OK_NAME).exists()


def test_busy_udp_port_is_logged_but_not_a_failed_start(tmp_path):
    lines = []
    assert ferry.good_start_check(8765, "failed", "none", lines.append, str(tmp_path), fetch=lambda p: ferry.VERSION,
                                  wait=0)
    assert lines == ["update.start_check info=ok udp=failed tray=none"]


def test_pid_file_is_ours_only(tmp_path):
    ferry.write_pid(str(tmp_path))
    pid = tmp_path / ferry.PID_NAME
    assert pid.read_text() == str(os.getpid())
    ferry.remove_pid(str(tmp_path))
    assert not pid.exists()
    pid.write_text("12345678")                   # another Ferry's file stays
    ferry.remove_pid(str(tmp_path))
    assert pid.exists()


def test_log_zip_has_launcher_log(tmp_path):
    (tmp_path / "logs").mkdir()
    (tmp_path / "logs" / "ferry-log.txt").write_bytes(b"pc\n")
    (tmp_path / "launcher.log").write_bytes(b"launcher line\n")
    with zipfile.ZipFile(ferry.zip_logs(str(tmp_path / "logs"))) as z:
        assert sorted(z.namelist()) == ["ferry-log.txt", "launcher.log"]
        assert z.read("launcher.log") == b"launcher line\n"


def test_real_start_writes_pid_and_marker(tmp_path):
    data = tmp_path / "data"
    env = dict(os.environ, FERRY_NO_WAIT="1", PYTHONIOENCODING="utf-8")
    p = subprocess.Popen([sys.executable, os.path.join(ROOT, "ferry.py"), "--port", "0", "--data-dir", str(data),
                          "--discovery-port", "off", "--no-open", "--inbox", str(tmp_path / "in"),
                          "--outbox", str(tmp_path / "out")],
                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, env=env)
    try:
        deadline = time.time() + 30
        while time.time() < deadline and not (data / ferry.START_OK_NAME).exists():
            time.sleep(0.1)
        marker = json.loads((data / ferry.START_OK_NAME).read_text())
        assert marker["version"] == ferry.VERSION
        assert (data / ferry.PID_NAME).read_text() == str(p.pid)
    finally:
        p.terminate()
        out = p.communicate(timeout=20)[0].decode("utf-8", "replace")
    log = (data / "logs" / "ferry-log.txt").read_text(encoding="utf-8")
    assert "update.start_check info=ok udp=off tray=none" in log, out
