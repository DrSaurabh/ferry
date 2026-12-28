"""2.3 Ph60 (design 11.2, G1, G3): Ferry run from a pen drive. Rule 0: on that PC nothing is left but the files sent to it,
and closing the window ends all access. The drives here are folders that drive.py itself filled with this source tree."""
import http.client
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import threading
import time

import pytest

import config
import drive as D
import ferry
import names
import portable as P
from helpers import ROOT, Srv, start_ferry_process, upload
from test_package_v22 import load_package

IS_WIN = os.name == "nt"
PAGE, PAGE2 = "aaaaaaaaaaaaaaaa", "bbbbbbbbbbbbbbbb"


# ------------------------------------------------------------------ when it ends (one step = 2 s)
@pytest.fixture
def run(tmp_path):
    root = tmp_path / "E" / "Ferry"
    root.mkdir(parents=True)
    (root / P.MARKER).write_text("{}")
    return P.Portable(str(root), "OFFICE", "0123456789abcdef")


def steps(run, n, busy=False):
    for i in range(n):
        why = run.step(lambda: busy)
        if why:
            return i + 1, why
    return n, None


def test_a_closed_window_ends_it_after_10_s(run):
    run.seen(PAGE)
    assert steps(run, 20) == (20, None) and not run.closing
    run.gone(PAGE)
    assert run.closing and steps(run, 20) == (6, "window")


def test_a_page_that_is_back_keeps_it(run):
    run.seen(PAGE)
    run.gone(PAGE)
    steps(run, 3)
    run.seen(PAGE)                               # a question it had asked before it went: not back
    assert run.closing
    run.seen(PAGE2)                              # loaded again
    assert not run.closing and steps(run, 20) == (20, None)


def test_two_windows(run):
    run.seen(PAGE)
    run.seen(PAGE2)
    run.gone(PAGE)
    assert not run.closing and steps(run, 20) == (20, None)
    run.gone(PAGE2)
    assert steps(run, 20) == (6, "window")


def test_a_running_transfer_is_waited_for(run):
    run.seen(PAGE)
    run.gone(PAGE)
    assert steps(run, 100, busy=True) == (100, None) and run.closing
    assert steps(run, 1) == (1, "window")


@pytest.mark.parametrize("ever", [False, True])
def test_no_sign_of_a_page_for_5_minutes(run, ever):
    if ever:
        run.seen(PAGE)
    n, why = steps(run, 1000)
    assert why == "window" and 150 <= n <= 152


def test_a_crashed_page_doesnt_keep_it_for_ever(run):
    run.seen(PAGE)
    for _ in range(200):
        run.seen(PAGE2)
        assert run.step(lambda: False) is None
    run.gone(PAGE2)
    assert steps(run, 20) == (6, "window")


@pytest.mark.parametrize("page", [None, "", "x", "A" * 16, "a" * 40, 5, ["aaaaaaaaaaaaaaaa"]])
def test_nonsense_is_no_page(run, page):
    run.seen(page)
    run.gone(page)
    assert run.pages == {} and not run.closing


def test_the_drive_pulled_out(run):
    run.seen(PAGE)
    os.rename(os.path.join(run.root, P.MARKER), os.path.join(run.root, "x"))
    assert steps(run, 2) == (2, None)            # a short hiccup is none
    os.rename(os.path.join(run.root, "x"), os.path.join(run.root, P.MARKER))
    assert steps(run, 5) == (5, None)
    os.remove(os.path.join(run.root, P.MARKER))
    assert steps(run, 5, busy=True) == (3, "pulled") and run.closing      # also with a transfer


def test_the_programs_code_is_held_in_memory():
    """Without it Windows ends Ferry at once when the drive is gone (ci_win_portable.py, part 2). A process of its own."""
    code = ("import sys, os; sys.path.insert(0, sys.argv[1]); import _ssl, _socket, portable\n"
            "print(portable.keep_loaded(os.path.dirname(os.path.abspath(sys.executable))), portable.keep_loaded(sys.argv[1]))")
    out = subprocess.run([sys.executable, "-c", code, ROOT], capture_output=True, text=True, timeout=60)
    held, none = [int(x) for x in out.stdout.split()]
    assert none == 0 and (held > 4 << 20 if IS_WIN else held == 0), (out.stdout, out.stderr)


def test_another_drive_at_this_letter(run):
    run.device = -1
    assert steps(run, 5) == (3, "pulled")


def test_the_hint_after_2_minutes(run):
    assert run.hint(False) == ""
    run.tick = 60
    assert run.hint(False) == "Windows may be blocking Ferry on this PC. Its administrator can allow it." and run.hint(True) == ""


# ------------------------------------------------------------------ id, settings, port
def test_id_per_pc_and_never_the_installed_one(tmp_path):
    a = P.device_id("0123456789abcdef", "OFFICE")
    assert names.id_ok(a) and a == P.device_id("0123456789abcdef", "office")
    assert len({a, P.device_id("0123456789abcdef", "HOME"), P.device_id("0123456789abcdee", "OFFICE")}) == 3
    s = ferry.State(str(tmp_path / "s.json"))
    assert names.device_id(s, "OFFICE", "machine-value-of-16", "me") != a


def test_only_the_log_detail_counts_from_the_drive():
    conf = dict(config.defaults(), _file="ok", inbox="D:\\x", outbox="D:\\y", name="Dad's PC", port=9000, start_with_windows=True,
                log_detail="normal", updates={"check": True, "auto_install": True})
    assert P.settings(conf, config.defaults()) == dict(config.defaults(), _file="ok", log_detail="normal")


def test_find_port():
    def find(taken, ferrys=(), also=()):
        return P.find_port(8765, lambda p: p not in taken, lambda p: p in ferrys, also)
    assert find([]) == (8765, None)
    assert find([8765, 8766]) == (8767, None)
    assert find([8765, 8767], [8767]) == (None, 8767)          # started twice, while the other program was there
    assert find([9000], [9000], (9000,)) == (None, 9000)       # the installed Ferry has its own port
    assert find([], [], (9000,)) == (8765, None)
    assert find(range(8765, 8775)) == (None, None)


def test_the_installed_port_is_only_read(tmp_path):
    env = {"LOCALAPPDATA": str(tmp_path)}
    assert P.installed_port(env) == () and P.installed_port({}) == () and os.listdir(str(tmp_path)) == []
    d = tmp_path / "Ferry" / "data"
    d.mkdir(parents=True)
    for text, want in (('{"port": 9000}', (9000,)), ('{"port": "x"}', ()), ('{"port": true}', ()), ("[]", ()), ("{", ())):
        (d / "ferry-config.json").write_text(text)
        assert P.installed_port(env) == want, text


# ------------------------------------------------------------------ the starter
class Child:
    def __init__(self, rc):
        self.rc = rc

    def poll(self):
        return self.rc


def starter(root, rc):
    runs, boxes = [], []
    got = P.start(str(root), exe="pythonw.exe", spawn=lambda cmd, cwd: runs.append((cmd, cwd)) or Child(rc), box=boxes.append,
                  sleep=lambda s: None)
    return got, runs, boxes


def make_root(tmp_path, app="app-2.3.500", id_="0123456789abcdef"):
    root = tmp_path / "Ferry"
    (root / "app-2.3.500").mkdir(parents=True)
    (root / "app-2.3.500" / "ferry.py").write_text("x")
    (root / P.MARKER).write_text(json.dumps({"app": app, "id": id_}))
    return root


@pytest.mark.parametrize("rc", [None, 0, 2])
def test_the_starter_starts_the_version_of_the_marker(tmp_path, rc):
    root = make_root(tmp_path)
    (root / "app-2.3.501").mkdir()               # half copied: not the one
    got, runs, boxes = starter(root, rc)
    assert got == (rc or 0) and boxes == []
    cmd, cwd = runs[0]
    assert cmd == ["pythonw.exe", "-I", "-B", str(root / "app-2.3.500" / "ferry.py"), "--portable"]
    assert not cwd.startswith(str(tmp_path)) and not (root / "data").exists()


def test_the_starter_says_when_it_did_not_start(tmp_path):
    root = make_root(tmp_path)
    got, _, boxes = starter(root, 1)
    assert got == 1 and boxes == [P.MSG_NO_START]
    assert "\tdrive event=portable result=failed reason=exited_1\t" in (root / "data" / "launcher.log").read_text()


@pytest.mark.parametrize("app,id_", [(None, "0123456789abcdef"), ("../x", "0123456789abcdef"), ("app-9", "0123456789abcdef"),
                                     ("app-2.3.500", None), ("app-2.3.500", "x")])
def test_a_drive_that_is_not_complete_starts_nothing(tmp_path, app, id_):
    got, runs, boxes = starter(make_root(tmp_path, app, id_), 0)
    assert got == 1 and runs == [] and boxes == [P.MSG_NOT_COMPLETE]


def test_the_starter_needs_nothing_of_ferry():
    """It may be the one of another version than the marker names."""
    with open(P.__file__, encoding="utf-8") as f:
        got = set(re.findall(r"^\s*(?:import|from) (\w+)", f.read(), re.M))
    assert got == {"__future__", "hashlib", "json", "os", "re", "subprocess", "sys", "threading", "time", "typing", "ctypes"}


def test_the_bat():
    with open(os.path.join(ROOT, "on-drive", "Run Ferry without installing.bat"), encoding="ascii") as f:
        bat = f.read()
    assert 'start "" /d "%SystemRoot%" "%~dp0Ferry\\runtime\\pythonw.exe" -I -B "%APP%\\portable.py"' in bat
    assert "Ferry\\%s" % D.BROKEN in bat and "Ferry\\%s" % D.MARKER in bat
    code = [ln for ln in bat.splitlines() if not ln.startswith(("rem", "echo"))]
    assert not [ln for ln in code if re.search(r"launcher|setup_win|\bdel\b|\brd\b|rmdir|copy |\breg\b|APPDATA", ln)]


# ------------------------------------------------------------------ a real Ferry on a real tree of the drive
def tree(folder):
    return sorted(os.path.relpath(os.path.join(d, n), str(folder)).replace(os.sep, "/")
                  for d, subs, files in os.walk(str(folder)) for n in subs + files)


@pytest.fixture(scope="module")
def filled(tmp_path_factory):
    """What the window's button writes, from this source tree."""
    base = tmp_path_factory.mktemp("pc")
    app = base / "app-2.3.900"
    for n in load_package().USER_FILES + ["LICENSE"]:
        os.makedirs(os.path.dirname(str(app / n)), exist_ok=True)
        shutil.copy(os.path.join(ROOT, n if n != "LICENSE" else "LICENSE.txt"), str(app / n))
    for n in ("runtime/python.exe", "runtime/pythonw.exe", "launcher.pyw", "LICENSES/x.txt", "app-2.3.900/app/Ferry.apk"):
        os.makedirs(os.path.dirname(str(base / n)), exist_ok=True)
        (base / n).write_bytes(b"x")
    stick = tmp_path_factory.mktemp("stick")
    D.copy_to(str(stick), str(app), str(base / "runtime"), str(app / "app" / "Ferry.apk"))
    return stick


def free_port():
    for _ in range(50):
        with socket.socket() as s:
            s.bind(("0.0.0.0", 0))
            p = s.getsockname()[1]
        if p < 65500 and all(ferry.port_free(p + i) for i in range(3)):
            return p
    raise AssertionError("no port")


class Guest:
    """Somebody's PC (its home folder) and Ferry run on it from the drive."""

    def __init__(self, tmp_path, filled):
        self.stick, self.home = tmp_path / "stick", tmp_path / "home"
        shutil.copytree(str(filled), str(self.stick))
        for d in ("Downloads", "Desktop", "AppData/Local"):
            (self.home / d).mkdir(parents=True)
        (self.home / "Downloads" / "own.txt").write_text("theirs")
        self.before = tree(self.home)
        self.root, self.data = self.stick / "Ferry", self.stick / "Ferry" / "data"
        self.inbox = self.home / "Downloads" / "Phone"
        self.port, self.p = free_port(), None

    def start(self, *extra, ready=True):
        env = dict(os.environ, HOME=str(self.home), USERPROFILE=str(self.home), LOCALAPPDATA=str(self.home / "AppData" / "Local"),
                   PYTHONIOENCODING="utf-8", XDG_CONFIG_HOME=str(self.home / "none"))
        env.pop("PYTHONDONTWRITEBYTECODE", None)
        args = [sys.executable, "-I", "-B", str(self.root / "app-2.3.900" / "ferry.py"), "--portable", "--port", str(self.port),
                "--discovery-port", "off"] + list(extra)
        if IS_WIN:                               # there the Downloads folder is Windows' own answer: never the runner's
            args += ["--inbox", str(self.inbox)]
        self.out = open(str(self.home.parent / "out.txt"), "a+", encoding="utf-8")
        self.p = subprocess.Popen(args, stdout=self.out, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, env=env, cwd=str(self.stick))
        end = time.time() + 20
        while ready:
            m = re.search(r"FERRY_READY port=(\d+)", self.text())
            if m:
                self.port = int(m.group(1))
                break
            assert self.p.poll() is None and time.time() < end, self.text()
            time.sleep(0.05)
        return self

    def text(self):
        with open(str(self.home.parent / "out.txt"), encoding="utf-8") as f:
            return f.read()

    def json(self, method, path, body=None, headers=None):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            c.request(method, path, body=body, headers=headers or {})
            r = c.getresponse()
            return r.status, json.loads(r.read().decode("utf-8") or "{}")
        finally:
            c.close()

    def token(self):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        c.request("GET", "/local/")
        page = c.getresponse().read().decode("utf-8")
        c.close()
        return re.search(r'name="ferry-token" content="([0-9a-f]+)"', page).group(1)

    def post(self, path, body):
        return self.json("POST", path, json.dumps(body).encode(), {"Content-Type": "application/json", "X-Ferry-Local": self.token()})

    def slow_upload(self, name, size):
        """An upload whose last byte is still to come; returns its socket."""
        s = socket.create_connection(("127.0.0.1", self.port), timeout=30)
        s.sendall(("POST /api/v1/upload?name=%s&size=%d HTTP/1.0\r\nHost: 127.0.0.1:%d\r\nContent-Length: %d\r\n\r\n"
                   % (name, size, self.port, size)).encode() + b"x" * (size - 1))
        end = time.time() + 10
        while not [n for n in tree(self.home) if "/.ferry-" in n]:
            assert time.time() < end, "no upload"
            time.sleep(0.05)
        return s

    def log(self):
        with open(str(self.data / "logs" / "ferry-log.txt"), encoding="utf-8") as f:
            return f.read()

    def left(self):
        return [n for n in tree(self.home) if n not in self.before]

    def close(self):
        if self.p is not None:
            if self.p.poll() is None:
                self.p.kill()
            self.p.wait(10)
            self.out.close()


@pytest.fixture
def guest(tmp_path, filled):
    g = Guest(tmp_path, filled)
    yield g
    g.close()


def test_a_visit_leaves_only_the_files(guest):
    """The whole of it: start, a file arrives, the window closes while another one runs, the end."""
    on_drive = tree(guest.stick)
    guest.start()
    st, info = guest.json("GET", "/api/v1/info")
    marker = P.read_marker(str(guest.root))
    assert st == 200 and info["id"] == P.device_id(marker["id"], names.computer_name())
    st, status = guest.json("GET", "/local/status?page=" + PAGE)
    assert status["portable"] is True and status["first_run"] is False and status["problems"] == []
    assert not status["can_start_with_windows"] and not status["can_restart"] and not status["drive"]["can"]
    assert status["update"]["message"] == "Update the drive from your own PC."
    assert os.path.realpath(status["folders"]["inbox"]) == os.path.realpath(str(guest.inbox))
    assert os.path.realpath(status["folders"]["outbox"]) == os.path.realpath(str(guest.root / "outbox"))
    assert guest.left() == []                    # not even the folder
    roots = [r["id"] for r in guest.json("GET", "/api/v1/fs/roots")[1]["roots"]]
    assert "inbox" not in roots and "outbox" in roots
    body = b"holiday" * 1000
    st, r = guest.json("POST", "/api/v1/upload?name=holiday.jpg&size=%d" % len(body), body)
    assert st == 200 and r["result"] == "saved" and r["loc"] == {"root": "inbox", "parts": ["holiday.jpg"]}
    assert guest.left() == ["Downloads/Phone", "Downloads/Phone/holiday.jpg"]

    s = guest.slow_upload("film.mp4", 300000)
    assert guest.post("/local/gone", {"page": PAGE})[0] == 200
    st, r = guest.json("POST", "/api/v1/upload?name=late.jpg&size=4", b"late")
    assert (st, r["reason"]) == (503, "closed")
    assert guest.json("GET", "/api/v1/fs/roots")[0] == 503 and guest.json("GET", "/api/v1/outbox")[0] == 503
    time.sleep(14)
    assert guest.p.poll() is None                # the one that ran before goes on
    s.sendall(b"x")
    assert b'"saved"' in s.makefile("rb").read()
    s.close()
    assert guest.p.wait(15) == 0
    assert guest.left() == ["Downloads/Phone", "Downloads/Phone/film.mp4", "Downloads/Phone/holiday.jpg"]
    assert (guest.home / "Downloads" / "own.txt").read_text() == "theirs"
    log = guest.log()
    assert "\tdrive event=portable result=ok\t" in log and "\tdrive event=portable result=ok quit=window\t" in log
    assert "runkey" not in log and "update" not in log.replace("update.start_check", "")
    new = [n for n in tree(guest.stick) if n not in on_drive]
    assert not [n for n in new if not n.startswith(("Ferry/data", "Ferry/outbox"))], new      # no .pyc, no settings elsewhere
    assert not [n for n in new if "thumbs" in n or n.endswith(".pyc")]


def test_the_files_of_this_pc_stay_as_they_are(guest):
    """Rule 0: somebody who has a Downloads\\Phone already keeps everything in it; the same name gets a new one."""
    guest.inbox.mkdir()
    (guest.inbox / "holiday.jpg").write_bytes(b"theirs")
    (guest.inbox / "film.part").write_bytes(b"another program's")
    guest.before = tree(guest.home)
    guest.start()
    st, r = guest.json("POST", "/api/v1/upload?name=holiday.jpg&size=4", b"mine")
    assert st == 200 and guest.left() == ["Downloads/Phone/holiday (1).jpg"]
    s = guest.slow_upload("holiday.jpg", 300000)
    guest.json("POST", "/local/quit")
    assert guest.p.wait(15) == 0
    s.close()
    assert guest.left() == ["Downloads/Phone/holiday (1).jpg"]
    assert (guest.inbox / "holiday.jpg").read_bytes() == b"theirs" and (guest.inbox / "film.part").read_bytes() == b"another program's"


def test_the_page_loaded_again_keeps_it(guest):
    guest.start()
    guest.json("GET", "/local/status?page=" + PAGE)
    guest.post("/local/gone", {"page": PAGE})
    assert guest.json("GET", "/api/v1/outbox")[0] == 503
    guest.json("GET", "/local/status?page=" + PAGE2)
    assert guest.json("GET", "/api/v1/outbox")[0] == 200


def test_pulled_out_in_the_middle_of_an_upload(guest):
    guest.start()
    guest.json("GET", "/local/status?page=" + PAGE)
    s = guest.slow_upload("film.mp4", 300000)
    os.rename(str(guest.root / P.MARKER), str(guest.stick / "away"))
    t0 = time.time()
    assert guest.p.wait(25) == 0 and time.time() - t0 < 20
    s.close()
    assert guest.left() == ["Downloads/Phone"]   # no half file


def test_quit_in_the_middle_of_an_upload(guest):
    guest.start()
    s = guest.slow_upload("film.mp4", 300000)
    guest.json("POST", "/local/quit")
    assert guest.p.wait(15) == 0
    s.close()
    assert guest.left() == ["Downloads/Phone"] and "quit=tray" in guest.log()


def test_another_program_has_the_port(guest):
    with socket.socket() as other:
        other.bind(("0.0.0.0", guest.port))
        other.listen(5)
        was = guest.port
        guest.start()
        assert guest.port == was + 1 and guest.json("GET", "/api/v1/info")[0] == 200


def test_this_pc_has_ferry_already(guest, tmp_path):
    (tmp_path / "own").mkdir()
    own = start_ferry_process(tmp_path / "own", "--port", str(guest.port), "--discovery-port", "off")
    try:
        guest.start(ready=False)
        assert guest.p.wait(20) == 0
        assert P.MSG_OTHER in guest.text() and "FERRY_READY" not in guest.text()
        assert guest.left() == [] and own.p.poll() is None
        assert "instance found=" in open(own.log_path, encoding="utf-8").read()       # its window opened
    finally:
        own.close()


def test_started_twice_opens_the_window_again(guest):
    guest.start()
    first = guest.p
    guest.json("GET", "/local/status?page=" + PAGE)
    guest.post("/local/gone", {"page": PAGE})    # also in the seconds after it was closed
    guest.start(ready=False)
    assert guest.p.wait(20) == 0 and P.MSG_OTHER not in guest.text() and first.poll() is None
    first.kill()
    first.wait(10)


def test_a_drive_that_cannot_be_written(guest):
    (guest.root / "outbox").write_text("in the way")     # chmod means nothing to root and to Windows; a write-protected disk: ci_win_portable.py
    before = tree(guest.stick)
    guest.start()
    st, status = guest.json("GET", "/local/status?page=" + PAGE)
    assert status["problems"] == ["Ferry can't write to the pen drive, so it won't remember settings."]
    st, r = guest.post("/local/settings", {"log_detail": "normal"})
    assert st == 200 and guest.json("GET", "/local/status")[1]["settings"]["log_detail"] == "normal"
    assert guest.json("POST", "/api/v1/upload?name=a.txt&size=1", b"a")[0] == 200
    guest.post("/local/gone", {"page": PAGE})
    assert guest.p.wait(25) == 0
    assert guest.left() == ["Downloads/Phone", "Downloads/Phone/a.txt"]
    assert "drive event=portable result=ok reason=read_only" in guest.log()
    assert not [n for n in tree(guest.stick) if n not in before and "config" in n]


def test_nothing_saved_on_another_pc_is_used(guest):
    """The settings and the list of unfinished files name folders of the PC where the drive was before."""
    other = guest.home / "Documents"
    other.mkdir()
    (other / ".ferry-abc.part").write_text("of this PC's own Ferry")
    guest.before = tree(guest.home)
    guest.data.mkdir()
    (guest.data / "temp-folders.json").write_text(json.dumps({"folders": [str(other)]}))
    (guest.data / "temp-folders-0000000000000000.json").write_text(json.dumps({"folders": [str(other)]}))
    (guest.data / "ferry-config.json").write_text(json.dumps({"schema": 1, "inbox": str(other), "outbox": str(other), "name": "Dad's PC",
                                                              "port": 9, "start_with_windows": True}))
    guest.start()
    st, status = guest.json("GET", "/local/status")
    assert str(other) not in json.dumps(status["folders"]) and status["pc_name"] == names.default_name()
    assert guest.left() == [] and (other / ".ferry-abc.part").exists()


# ------------------------------------------------------------------ the window's routes
@pytest.fixture
def srv(tmp_path, run):
    s = Srv(tmp_path)
    s.app.portable = run
    yield s
    s.close()


def post(srv, path, body):
    return srv.json("POST", path, json.dumps(body).encode(), {"X-Ferry-Local": srv.app.local.token, "Content-Type": "application/json"})


@pytest.mark.parametrize("path", sorted(P.NOT_HERE))
def test_what_the_window_cant_do_here(srv, path):
    st, r = post(srv, path, {"start_with_windows": True, "which": "inbox", "drive": "E"})
    assert st == 409 and r["message"] in (P.MSG_UPDATE, P.MSG_NOT_HERE)
    assert not os.path.exists(srv.app.config_path)


@pytest.mark.parametrize("body", [{"start_with_windows": True}, {"name": "x"}, {"port": 9000}, {"updates": {"check": True}},
                                  {"log_detail": "normal", "name": "x"}])
def test_settings_of_the_pc_are_refused(srv, body):
    assert post(srv, "/local/settings", body)[0] == 409 and not os.path.exists(srv.app.config_path)


def test_no_start_up_entry_ever(srv):
    srv.app.config = dict(config.defaults(), _file="ok")
    assert ferry.sync_runkey(srv.app, is_win=True, reg=None) is None


def test_a_window_of_an_earlier_start_can_say_goodbye(srv, run):
    """Quit in the tray leaves the window open; Ferry started again hears of it, but its token is the old one."""
    run.seen(PAGE)
    st, _ = srv.json("POST", "/local/gone", json.dumps({"page": PAGE}).encode(), {"Content-Type": "application/json", "X-Ferry-Local": "0" * 32})
    assert st == 200 and run.closing


def test_gone_from_a_web_page_is_refused(srv, run):
    run.seen(PAGE)
    for h in ({"Origin": "http://evil.example"}, {"Host": "evil.example"}):
        r, _ = srv.req("POST", "/local/gone", json.dumps({"page": PAGE}).encode(), dict({"Content-Type": "application/json"}, **h))
        assert r.status == 403 and not run.closing, h


def test_closing_answers_only_this_window(srv, run):
    run.seen(PAGE)
    run.gone(PAGE)
    assert upload(srv, "a.txt", b"a")[0] == 503
    r, page = srv.req("GET", "/")
    assert r.status == 503 and b"Ferry was closed on this PC." in page
    assert srv.json("GET", "/api/v1/info")[0] == 200          # this PC itself: a second start finds it
    assert srv.json("GET", "/local/status?page=" + PAGE2)[0] == 200
    assert upload(srv, "a.txt", b"a")[0] == 200


def test_a_closed_ferry_is_not_found(tmp_path):
    asked = []
    r = ferry.DiscoveryResponder(0, lambda: {"name": "x", "port": 1}, None, None, silent=lambda: asked.append(1) or True)

    class Sock:
        def recvfrom(self, n):
            if asked:
                r._stop.set()
                raise socket.timeout()
            return json.dumps({"app": "ferry", "q": "discover", "nonce": "12345678"}).encode(), ("192.168.1.9", 5)

        def sendto(self, *a):
            raise AssertionError("answered")
    r.sock = Sock()
    t = threading.Thread(target=r._loop, daemon=True)
    t.start()
    t.join(5)
    assert asked and not t.is_alive()


def test_an_installed_ferry_knows_nothing_of_this(tmp_path):
    s = Srv(tmp_path)
    try:
        assert s.app.portable is None and "portable" not in s.json("GET", "/local/status?page=" + PAGE)[1]
        assert post(s, "/local/gone", {"page": PAGE})[0] == 200 and upload(s, "a.txt", b"a")[0] == 200
    finally:
        s.close()


# ------------------------------------------------------------------ what the drive needs for it
def test_the_drives_id_stays(tmp_path, filled):
    stick = tmp_path / "s"
    shutil.copytree(str(filled), str(stick))
    m = D.read_marker(str(stick / "Ferry" / D.MARKER))
    assert re.fullmatch(r"[0-9a-f]{16}", m["id"])
    c = D._Copy(str(stick), [], m["app"], lambda a, b: None)
    c.run()
    assert D.read_marker(str(stick / "Ferry" / D.MARKER))["id"] == m["id"]


def test_the_texts_of_the_window():
    with open(os.path.join(ROOT, "window", "page.html"), encoding="utf-8") as f:
        page = f.read()
    assert "Anyone on this Wi-Fi with Ferry can look through this PC while Ferry is open. Close this window to stop." in page
    assert "Close Ferry before you take out the drive." in page
    assert P.MSG_OTHER == "This PC already has Ferry; using that one."
