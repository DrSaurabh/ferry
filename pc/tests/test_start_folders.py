"""B7: CS201 (a saved folder that is not there now) and CX1 (an older Ferry got the port during an update)."""
import argparse
import json
import os
import shutil
import socket
import subprocess
import sys
import time

import pytest

import ferry
from helpers import ROOT


def args():
    return argparse.Namespace(inbox=None, outbox=None)


def test_missing_saved_folder_uses_the_default_and_says_so(tmp_path):
    blocker = tmp_path / "stick"
    blocker.write_text("not a folder")                          # like a drive letter that isn't there
    good = tmp_path / "out"
    conf = {"inbox": str(blocker / "Photos"), "outbox": str(good)}
    a, problems = args(), []
    ferry.folders_from_config(a, conf, problems)
    assert a.inbox is None and a.outbox == str(good) and good.is_dir()
    assert len(problems) == 1 and problems[0].startswith("Ferry can't use %s right now (" % conf["inbox"])
    assert "using the default folder" in problems[0]
    assert conf["inbox"] == str(blocker / "Photos")             # the setting is kept for when the drive is back


def test_saved_folders_that_work_are_used(tmp_path):
    conf = {"inbox": str(tmp_path / "in"), "outbox": str(tmp_path / "out")}
    a, problems = args(), []
    ferry.folders_from_config(a, conf, problems)
    assert (a.inbox, a.outbox, problems) == (conf["inbox"], conf["outbox"], [])
    assert os.listdir(conf["inbox"]) == []                      # no probe file left
    b = argparse.Namespace(inbox="/x", outbox=None)
    ferry.folders_from_config(b, conf, problems)
    assert b.inbox == "/x"                                      # --inbox wins


def installed(tmp_path, app, current):
    folder = tmp_path / "Ferry" / app
    folder.mkdir(parents=True)
    (tmp_path / "Ferry" / "current.json").write_text(json.dumps({"app": current, "previous": None, "pending": True}))
    return str(folder)


class Port:
    """What answers on Ferry's port: a version, or None once it was asked to quit (after ``slow`` looks)."""

    def __init__(self, version, slow=2, stays=False):
        self.version, self.slow, self.stays, self.quits = version, slow, stays, 0

    def fetch(self, port):
        if self.quits and not self.stays:
            self.slow -= 1
            return self.version if self.slow > 0 else None
        return self.version

    def quit(self, port):
        self.quits += 1
        return 200


def take(folder, p, version="2.2.1"):
    logs = []
    ok = ferry.take_over_older(8765, logs.append, folder=folder, version=version, fetch=p.fetch, post_quit=p.quit,
                               sleep=lambda s: None)
    return ok, logs


def test_new_version_takes_over_from_an_older_ferry(tmp_path):
    p = Port("2.2.0")
    assert take(installed(tmp_path, "app-2.2.1", "app-2.2.1"), p) == \
        (True, ["update step=take_over result=ok from=2.2.0 to=2.2.1"])
    assert p.quits == 1


def test_no_take_over_without_reason(tmp_path):
    folder = installed(tmp_path, "app-2.2.1", "app-2.2.1")
    for running in ("2.2.1", "2.2.2", None, "2.2.0-dev"):       # same, newer, nothing, unknown: open its window
        p = Port(running)
        assert take(folder, p) == (False, []) and p.quits == 0
    old = Port("2.2.0")
    assert take(installed(tmp_path / "b", "app-2.2.1", "app-2.2.0"), old) == (False, []) and old.quits == 0   # not current
    plain = tmp_path / "unzipped"
    plain.mkdir()
    assert take(str(plain), old) == (False, []) and old.quits == 0                  # not an installed copy


def test_older_ferry_that_does_not_quit_is_reported(tmp_path):
    p = Port("2.2.0", stays=True)
    ok, logs = take(installed(tmp_path, "app-2.2.1", "app-2.2.1"), p)
    assert not ok and logs == ["update step=take_over result=failed from=2.2.0 to=2.2.1"]


@pytest.mark.skipif(os.name == "nt", reason="starts real installed copies (tray, window); Windows: ci_win_check.py")
def test_two_real_copies_the_newer_one_ends_up_running(tmp_path):
    """CX1 with real processes: 2.2.0 has the port, 2.2.1 (the installed current one) starts: 2.2.0 quits, 2.2.1 runs and
    writes its good-start marker (which the launcher waits for)."""
    root = tmp_path / "Ferry"
    for v in ("2.2.0", "2.2.1"):
        app = root / ("app-" + v)
        app.mkdir(parents=True)
        for n in os.listdir(ROOT):
            if n.endswith(".py"):
                shutil.copy(os.path.join(ROOT, n), str(app))
        shutil.copytree(os.path.join(ROOT, "window"), str(app / "window"))
        (app / "version.json").write_text('{"version": "%s"}' % v)
    (root / "current.json").write_text('{"app": "app-2.2.1", "previous": "app-2.2.0", "pending": true}')
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    env = dict(os.environ, HOME=str(tmp_path))
    procs = []

    def start(v):
        cmd = [sys.executable, str(root / ("app-" + v) / "ferry.py"), "--port", str(port), "--discovery-port", "0",
               "--background", "--inbox", str(tmp_path / "in"), "--outbox", str(tmp_path / "out")]
        procs.append(subprocess.Popen(cmd, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                      stderr=subprocess.DEVNULL))
        return procs[-1]

    def wait(what, ok):
        t0 = time.time()
        while not ok():
            assert time.time() - t0 < 30, what
            time.sleep(0.2)
    try:
        old = start("2.2.0")
        wait("the older Ferry runs", lambda: ferry.local_info_version(port) == "2.2.0")
        new = start("2.2.1")
        wait("the newer Ferry runs", lambda: ferry.local_info_version(port) == "2.2.1")
        wait("the older one has quit", lambda: old.poll() is not None)
        assert old.returncode == 0 and new.poll() is None
        marker = root / "app-2.2.1" / ferry.START_OK_NAME       # on Windows: data\\start-ok.json
        wait("its good start", marker.exists)
        assert json.loads(marker.read_text())["version"] == "2.2.1"
        assert start("2.2.0").wait(30) == 0                     # an older start now only asks for the window
        assert ferry.local_info_version(port) == "2.2.1"
    finally:
        for p in procs:
            if p.poll() is None:
                p.terminate()
            p.wait(10)
