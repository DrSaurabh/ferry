"""2.2 Ph26b (design M208, M247): launcher.pyw - marker wait, rollback, stale PID by boot time, missing current.json,
first-start failure box. Fakes only (no real processes, no waiting)."""
import importlib.machinery
import importlib.util
import json
import os

from helpers import ROOT


def load_launcher():
    path = os.path.join(ROOT, "launcher.pyw")
    loader = importlib.machinery.SourceFileLoader("ferry_launcher", path)
    spec = importlib.util.spec_from_loader("ferry_launcher", loader)
    mod = importlib.util.module_from_spec(spec)
    loader.exec_module(mod)
    return mod


L = load_launcher()


class Clock:
    def __init__(self):
        self.t = 1000.0

    def now(self):
        return self.t

    def sleep(self, s):
        self.t += s


class Child:
    def __init__(self, rc=None):
        self.rc, self.killed = rc, False

    def poll(self):
        return self.rc

    def kill(self):
        self.killed, self.rc = True, -9


class Env:
    """An install folder with app-* folders and a fake spawn. `behaviour[app]` = 'ok' (writes the marker),
    'hang' (runs, no marker), ('exit', rc) (exits before the marker)."""

    def __init__(self, tmp_path, apps, current=None, behaviour=None):
        self.root = tmp_path / "Ferry"
        for a in apps:
            (self.root / a).mkdir(parents=True)
            (self.root / a / "ferry.py").write_text("# app\n")
        (self.root / "data").mkdir(parents=True, exist_ok=True)
        if current is not None:
            (self.root / "current.json").write_text(json.dumps(current))
        self.behaviour = behaviour or {}
        self.spawned, self.children, self.boxes = [], [], []
        self.clock = Clock()
        self.alive_pids = set()
        self.boot = 0.0

    def spawn(self, cmd, cwd):
        app = os.path.basename(os.path.dirname(cmd[2]))
        self.spawned.append((cmd, app))
        how = self.behaviour.get(app, "ok")
        child = Child()
        if how == "ok":
            self.write_marker(app[4:])
        elif isinstance(how, tuple):
            child.rc = how[1]
        self.children.append(child)
        return child

    def write_marker(self, version):
        (self.root / "data" / "start-ok.json").write_text(json.dumps({"version": version, "time_ms": 1}))

    def run(self, *argv):
        return L.run(list(argv), root=str(self.root), exe="pythonw.exe", spawn=self.spawn,
                     alive=lambda pid: pid in self.alive_pids, boot_time=lambda: self.boot, box=self.boxes.append,
                     timeout=30.0, now=self.clock.now, sleep=self.clock.sleep)

    def current(self):
        return json.loads((self.root / "current.json").read_text())

    def log(self):
        p = self.root / "data" / "launcher.log"
        return p.read_text(encoding="utf-8") if p.exists() else ""


def test_good_start_waits_for_the_marker_with_the_expected_version(tmp_path):
    e = Env(tmp_path, ["app-2.2.200"], {"app": "app-2.2.200", "previous": None, "pending": False})
    e.write_marker("2.2.199")                    # an old marker never counts: it is removed before the start
    assert e.run("--background") == 0
    cmd, app = e.spawned[0]
    assert cmd == ["pythonw.exe", "-I", os.path.join(str(e.root), "app-2.2.200", "ferry.py"), "--background"]
    assert "launcher result=ok app=app-2.2.200" in e.log()
    assert not e.boxes and not e.children[0].killed


def test_marker_of_another_version_is_waited_out(tmp_path):
    e = Env(tmp_path, ["app-2.2.200"], {"app": "app-2.2.200", "previous": None, "pending": True},
            behaviour={"app-2.2.200": "hang"})
    e.write_marker("2.2.200")
    os.utime(str(e.root / "data" / "start-ok.json"))
    assert e.run() == 1                          # the old marker was removed; no new one within 30 s
    assert e.clock.t - 1000.0 >= 30.0
    assert e.children[0].killed
    assert e.boxes == [L.MSG]                    # M247(5): first-ever start (no previous) → one box


def test_pending_without_marker_rolls_back_once(tmp_path):
    e = Env(tmp_path, ["app-2.2.185", "app-2.2.214"], {"app": "app-2.2.214", "previous": "app-2.2.185", "pending": True},
            behaviour={"app-2.2.214": "hang", "app-2.2.185": "hang"})
    assert e.run("--background") == 1
    assert e.children[0].killed
    assert [a for _, a in e.spawned] == ["app-2.2.214", "app-2.2.185"]       # previous started once, not waited on
    assert e.current() == {"app": "app-2.2.185", "previous": None, "pending": False}
    assert "update step=launch result=rolled_back reason=no_marker from=app-2.2.214 to=app-2.2.185" in e.log()
    assert not e.boxes
    assert json.loads((e.root / "data" / "update-result.json").read_text()) == {"version": "2.2.214", "ok": False}


def test_hand_over_is_not_the_good_start_of_a_new_version(tmp_path):
    """CX1: an older Ferry kept the port; the new version never ran, so it stays pending (tried and checked again)."""
    cur = {"app": "app-2.2.214", "previous": "app-2.2.185", "pending": True}
    e = Env(tmp_path, ["app-2.2.100", "app-2.2.150", "app-2.2.185", "app-2.2.214"], cur,
            behaviour={"app-2.2.214": ("exit", 0)})
    assert e.run() == 0 and not e.boxes
    assert e.current() == cur and (e.root / "app-2.2.100").is_dir()
    assert "launcher result=handed_over app=app-2.2.214" in e.log()


def test_half_copied_folders_are_never_started(tmp_path):
    e = Env(tmp_path, ["app-2.2.299", "app-2.2.300.new", "app-2.2.298.old"])       # CS205: current.json is gone
    assert e.run() == 0
    assert e.spawned[0][1] == "app-2.2.299"


def test_crash_at_boot_rolls_back_and_does_not_loop(tmp_path):
    e = Env(tmp_path, ["app-2.2.185", "app-2.2.214"], {"app": "app-2.2.214", "previous": "app-2.2.185", "pending": True},
            behaviour={"app-2.2.214": ("exit", 1), "app-2.2.185": ("exit", 1)})
    assert e.run() == 1
    assert "reason=exited_1" in e.log()
    assert e.current()["previous"] is None
    e.spawned.clear()
    assert e.run() == 1                          # the previous one fails too: no rollback ping-pong
    assert [a for _, a in e.spawned] == ["app-2.2.185"]
    assert e.boxes == [L.MSG]


def test_first_good_start_clears_pending_and_keeps_three_folders(tmp_path):
    e = Env(tmp_path, ["app-2.2.100", "app-2.2.150", "app-2.2.185", "app-2.2.214"],
            {"app": "app-2.2.214", "previous": "app-2.2.185", "pending": True})
    assert e.run() == 0
    assert e.current() == {"app": "app-2.2.214", "previous": "app-2.2.185", "pending": False}
    assert sorted(os.listdir(str(e.root))) == ["app-2.2.150", "app-2.2.185", "app-2.2.214", "current.json", "data"]


def test_stale_pid_from_before_the_reboot_is_ignored(tmp_path):
    e = Env(tmp_path, ["app-2.2.200"], {"app": "app-2.2.200", "previous": None, "pending": False})
    pid = e.root / "data" / "ferry.pid"
    pid.write_text("4242")
    os.utime(str(pid), (100.0, 100.0))
    e.boot = 500.0                               # the PC started after the PID file was written
    e.alive_pids = {4242}                        # a reused PID of some other program
    assert e.run("--after-update") == 0
    assert e.clock.t < 1000.0 + 1.0              # no 30 s wait (M247(3))
    assert "launcher result=ok" in e.log()


def test_after_update_waits_for_the_old_ferry_to_quit(tmp_path):
    e = Env(tmp_path, ["app-2.2.200"], {"app": "app-2.2.200", "previous": None, "pending": False})
    (e.root / "data" / "ferry.pid").write_text("77")
    e.alive_pids = {77}
    sleeps = []

    def sleep(s):
        sleeps.append(s)
        e.clock.t += s
        if len(sleeps) == 4:
            e.alive_pids.clear()                 # the old Ferry has quit
    e.clock.sleep = sleep
    assert e.run("--after-update") == 0
    assert len(sleeps) == 4 and e.spawned


def test_running_ferry_gets_the_window_request_without_waiting(tmp_path):
    e = Env(tmp_path, ["app-2.2.200"], {"app": "app-2.2.200", "previous": None, "pending": False},
            behaviour={"app-2.2.200": ("exit", 0)})
    (e.root / "data" / "ferry.pid").write_text("77")
    e.alive_pids = {77}
    assert e.run() == 0
    assert len(e.spawned) == 1 and e.clock.t == 1000.0
    assert "launcher result=running" in e.log()


def test_missing_current_json_uses_the_last_good_version(tmp_path):
    e = Env(tmp_path, ["app-2.2.9", "app-2.2.10", "app-2.2.11"])
    e.write_marker("2.2.10")
    assert e.run() == 0
    assert e.spawned[0][1] == "app-2.2.10"
    assert "launcher current=missing using=app-2.2.10" in e.log()


def test_unparsable_current_json_uses_the_highest_folder(tmp_path):
    e = Env(tmp_path, ["app-2.2.9", "app-2.2.10"])
    (e.root / "current.json").write_text("{not json")
    assert e.run() == 0
    assert e.spawned[0][1] == "app-2.2.10"       # numeric order: 10 > 9


def test_handed_over_exit_is_not_a_failure(tmp_path):
    e = Env(tmp_path, ["app-2.2.200"], {"app": "app-2.2.200", "previous": None, "pending": False},
            behaviour={"app-2.2.200": ("exit", 0)})
    assert e.run() == 0 and not e.boxes
    assert "launcher result=handed_over" in e.log()


def test_ferry_own_box_is_not_doubled(tmp_path):
    e = Env(tmp_path, ["app-2.2.200"], {"app": "app-2.2.200", "previous": "app-2.2.185", "pending": False},
            behaviour={"app-2.2.200": ("exit", L.BOXED)})
    assert e.run() == 1 and not e.boxes
    assert "launcher result=failed reason=exited_2" in e.log()


def test_no_app_folder_shows_the_box(tmp_path):
    e = Env(tmp_path, [])
    assert e.run() == 1 and e.boxes == [L.MSG] and not e.spawned


def test_not_pending_and_no_marker_leaves_ferry_running(tmp_path):
    """A slow start at boot (e.g. no taskbar yet) is never killed when no new version is being tried."""
    e = Env(tmp_path, ["app-2.2.200"], {"app": "app-2.2.200", "previous": "app-2.2.185", "pending": False},
            behaviour={"app-2.2.200": "hang"})
    assert e.run("--background") == 1
    assert not e.children[0].killed and not e.boxes
    assert "launcher result=failed reason=no_marker" in e.log()


def test_launcher_is_a_small_stub():
    with open(os.path.join(ROOT, "launcher.pyw"), encoding="utf-8") as f:
        lines = [ln for ln in f.read().splitlines() if ln.strip()]
    assert len(lines) <= 90                      # plan: ≤ 80 code lines (B302)


def test_log_lines_are_pc_event_rows(tmp_path):
    e = Env(tmp_path, ["app-2.2.200"], {"app": "app-2.2.200", "previous": None, "pending": False})
    e.run()
    cols = e.log().splitlines()[0].split("\t")
    assert len(cols) == 11 and cols[3] == "EVENT" and cols[9].startswith("launcher ")


def test_update_swap_then_launcher_good_start_and_rollback(tmp_path):
    """Ph31 (M208 swap): updater.swap() writes current.json pending and starts launcher.pyw --after-update; the
    launcher then keeps the new version on a good start, or goes back to the running one without its marker."""
    import updater
    for how, want_app in (("ok", "app-2.2.300"), ("hang", "app-2.2.291")):
        base = tmp_path / how
        e = Env(base, ["app-2.2.291", "app-2.2.300"], {"app": "app-2.2.291", "previous": None, "pending": False},
                behaviour={"app-2.2.300": how})
        (e.root / "data" / "ferry-config.json").write_text('{"schema": 1}')
        started = []
        updater.swap(str(e.root), "2.2.300", "app-2.2.291", spawn=lambda cmd, **kw: started.append(cmd))
        assert started[0][-1] == "--after-update" and started[0][-2].endswith("launcher.pyw")
        assert e.current() == {"app": "app-2.2.300", "previous": "app-2.2.291", "pending": True}
        rc = e.run("--after-update")
        assert e.current()["app"] == want_app and e.current()["pending"] is False
        assert rc == (0 if how == "ok" else 1)
        assert sorted(os.listdir(str(e.root))) == ["app-2.2.291", "app-2.2.300", "current.json", "data"]
        assert (e.root / "data" / "ferry-config.json").read_text() == '{"schema": 1}'
        if how == "hang":
            assert "update step=launch result=rolled_back reason=no_marker from=app-2.2.300 to=app-2.2.291" in e.log()
