"""2.2 Ph26c (design M207, M248; plan CP228, CP230): the install step setup_win.py with a temp LOCALAPPDATA, a fake
PowerShell runner and fake process functions (no real processes)."""
import json
import os

import pytest

import setup_win as S


def make_zip_folder(tmp_path, ver="2.2.300", runtime=b"rt-1", name="unz"):
    root = tmp_path / name / "Ferry"
    app = root / ("app-" + ver)
    app.mkdir(parents=True)
    (app / "ferry.py").write_text("# ferry %s\n" % ver)
    (app / "version.json").write_text(json.dumps({"version": ver}))
    (root / "runtime").mkdir()
    (root / "runtime" / "python314.zip").write_bytes(runtime)
    (root / "launcher.pyw").write_text("# launcher\n")
    (root / "LICENSES").mkdir()
    (root / "LICENSES" / "Ferry-LICENSE.txt").write_text("MIT\n")
    return str(root), "app-" + ver


def run_install(tmp_path, src, app, stop=None, is_win=False, said=None, starts=None, lnk=None):
    said = [] if said is None else said
    starts = [] if starts is None else starts
    rc = S.install(src, app, str(tmp_path / "la"), is_win, say=said.append, stop=stop,
                   shortcuts=lambda d: (lnk.append(d) if lnk is not None else None) or "ok",
                   start=lambda d: starts.append(d) or 0)
    return rc, said, starts


def cur(tmp_path):
    with open(tmp_path / "la" / "Ferry" / "current.json") as f:
        return json.load(f)


def log(tmp_path):
    p = tmp_path / "la" / "Ferry" / "data" / "launcher.log"
    return p.read_text(encoding="utf-8") if p.exists() else ""


def test_first_install_copies_and_writes_current_last(tmp_path):
    src, app = make_zip_folder(tmp_path)
    rc, said, starts = run_install(tmp_path, src, app)
    dest = tmp_path / "la" / "Ferry"
    assert rc == 0 and starts == [str(dest)]
    assert (dest / app / "ferry.py").is_file() and (dest / "runtime" / "python314.zip").is_file()
    assert (dest / "launcher.pyw").is_file() and (dest / "LICENSES" / "Ferry-LICENSE.txt").is_file()
    assert (dest / "data").is_dir()
    assert cur(tmp_path) == {"app": app, "previous": None, "pending": True}
    assert "pc.setup step=install result=ok app=%s" % app in log(tmp_path)
    assert any("delete the folder you unzipped" in s for s in said)
    assert not [p for p in os.listdir(dest) if p.endswith((".new", ".old", ".tmp"))]


def test_rerun_same_or_older_changes_nothing(tmp_path):
    src, app = make_zip_folder(tmp_path, "2.2.300")
    run_install(tmp_path, src, app)
    S.write_json(str(tmp_path / "la" / "Ferry" / "current.json"), {"app": app, "previous": None, "pending": False})
    (tmp_path / "la" / "Ferry" / "data" / "keep.txt").write_text("mine")
    for ver in ("2.2.300", "2.2.299"):
        src2, app2 = make_zip_folder(tmp_path, ver, name="z" + ver)
        stops = []
        rc, said, starts = run_install(tmp_path, src2, app2, stop=lambda d: stops.append(d) or "quit")
        assert rc == 0 and stops == [] and len(starts) == 1          # starts/opens the installed one
        assert said == ["This Ferry is already installed (2.2.300). Nothing to do."]
        assert cur(tmp_path) == {"app": app, "previous": None, "pending": False}
    assert not (tmp_path / "la" / "Ferry" / "app-2.2.299").exists()
    assert (tmp_path / "la" / "Ferry" / "data" / "keep.txt").read_text() == "mine"
    assert "result=already_installed" in log(tmp_path)


def test_newer_zip_is_a_manual_update_keeping_data(tmp_path):
    src, app = make_zip_folder(tmp_path, "2.2.300")
    run_install(tmp_path, src, app)
    dest = tmp_path / "la" / "Ferry"
    S.write_json(str(dest / "current.json"), {"app": app, "previous": None, "pending": False})
    (dest / "data" / "ferry-config.json").write_text("{}")
    src2, app2 = make_zip_folder(tmp_path, "2.2.310", name="new")
    stops = []
    rc, said, starts = run_install(tmp_path, src2, app2, stop=lambda d: stops.append(d) or "quit")
    assert rc == 0 and stops == [str(dest)] and starts == [str(dest)]
    assert cur(tmp_path) == {"app": app2, "previous": app, "pending": True}
    assert (dest / app).is_dir() and (dest / app2 / "ferry.py").is_file()       # the old version stays (rollback)
    assert (dest / "data" / "ferry-config.json").read_text() == "{}"
    assert "pc.setup step=manual_update result=ok app=%s" % app2 in log(tmp_path)


def test_update_over_a_never_good_version_keeps_the_last_good_previous(tmp_path):
    src, app = make_zip_folder(tmp_path, "2.2.300")
    run_install(tmp_path, src, app)
    dest = tmp_path / "la" / "Ferry"
    S.write_json(str(dest / "current.json"), {"app": app, "previous": "app-2.2.200", "pending": True})
    src2, app2 = make_zip_folder(tmp_path, "2.2.310", name="new")
    run_install(tmp_path, src2, app2, stop=lambda d: "not_running")
    assert cur(tmp_path)["previous"] == "app-2.2.200"


def test_runtime_copied_only_when_it_differs(tmp_path, monkeypatch):
    src, app = make_zip_folder(tmp_path, "2.2.300", runtime=b"rt-1")
    run_install(tmp_path, src, app)
    copied = []
    real = S.copy_in
    monkeypatch.setattr(S, "copy_in", lambda s, d, w: copied.append(os.path.basename(d)) or real(s, d, w))
    src2, app2 = make_zip_folder(tmp_path, "2.2.310", runtime=b"rt-1", name="same")
    run_install(tmp_path, src2, app2, stop=lambda d: "quit")
    assert "runtime" not in copied and app2 in copied
    src3, app3 = make_zip_folder(tmp_path, "2.2.320", runtime=b"rt-22", name="newrt")
    run_install(tmp_path, src3, app3, stop=lambda d: "quit")
    assert "runtime" in copied
    assert (tmp_path / "la" / "Ferry" / "runtime" / "python314.zip").read_bytes() == b"rt-22"


def test_running_foreign_process_blocks_the_update(tmp_path):
    src, app = make_zip_folder(tmp_path, "2.2.300")
    run_install(tmp_path, src, app)
    before = cur(tmp_path)
    src2, app2 = make_zip_folder(tmp_path, "2.2.310", name="new")
    rc, said, starts = run_install(tmp_path, src2, app2, stop=lambda d: "foreign")
    assert rc == 1 and starts == [] and said == [S.MSG_FOREIGN]
    assert cur(tmp_path) == before and not (tmp_path / "la" / "Ferry" / app2).exists()


def test_failed_copy_leaves_the_install_startable(tmp_path, monkeypatch):
    src, app = make_zip_folder(tmp_path, "2.2.300")
    run_install(tmp_path, src, app)
    before = cur(tmp_path)
    src2, app2 = make_zip_folder(tmp_path, "2.2.310", name="new")
    real = S.copy_in

    def boom(s, d, w):
        if os.path.basename(d) == "launcher.pyw":
            raise OSError(13, "locked")
        return real(s, d, w)
    monkeypatch.setattr(S, "copy_in", boom)
    rc, said, starts = run_install(tmp_path, src2, app2, stop=lambda d: "quit")
    assert rc == 1 and starts == [] and cur(tmp_path) == before
    assert "pc.setup step=manual_update result=failed" in log(tmp_path)


def test_copy_in_replaces_and_restores(tmp_path):
    a, b = tmp_path / "a", tmp_path / "b"
    a.mkdir()
    (a / "x").write_text("new")
    b.mkdir()
    (b / "x").write_text("old")
    S.copy_in(str(a), str(b), False)
    assert (b / "x").read_text() == "new" and not (tmp_path / "b.old").exists()


def test_shortcuts_through_powershell_env_only(tmp_path):
    seen = {}

    def run(cmd, **kw):
        seen["cmd"], seen["env"] = cmd, kw["env"]

        class R:
            returncode = 0
        return R()
    dest = str(tmp_path / "Ünï (x)" / "Ferry")
    assert S.make_shortcuts(dest, run=run) == "ok"
    assert seen["cmd"][:4] == ["powershell", "-NoProfile", "-NonInteractive", "-Command"]
    assert dest not in " ".join(seen["cmd"])                       # paths only through the environment
    assert seen["env"]["FERRY_LNK_TARGET"] == os.path.join(dest, "runtime", "pythonw.exe")
    assert seen["env"]["FERRY_LNK_ARGS"] == '-I "%s"' % os.path.join(dest, "launcher.pyw")
    assert "Desktop" in S.LNK_SCRIPT and "Programs" in S.LNK_SCRIPT

    def bad(cmd, **kw):
        raise OSError("no powershell")
    assert S.make_shortcuts(dest, run=bad) == "failed"


def test_shortcuts_made_on_windows_install(tmp_path):
    src, app = make_zip_folder(tmp_path)
    lnk = []
    run_install(tmp_path, src, app, is_win=True, lnk=lnk)
    assert lnk == [str(tmp_path / "la" / "Ferry")]
    assert "pc.setup step=shortcuts result=ok" in log(tmp_path)


class Procs:
    def __init__(self, image, dies_on_quit=False, answer=200):
        self.answer = answer
        self.live, self.image, self.dies, self.killed, self.quits = True, image, dies_on_quit, [], 0
        self.t = 0.0

    def alive(self, pid):
        return self.live

    def quit(self):
        self.quits += 1
        if self.dies:
            self.live = False
        return self.answer                       # None = nothing answers on Ferry's port

    def kill(self, pid):
        self.killed.append(pid)
        self.live = False
        return True

    def sleep(self, s):
        self.t += s


def stop_with(tmp_path, procs, pid="4242"):
    dest = tmp_path / "Ferry"
    (dest / "data").mkdir(parents=True, exist_ok=True)
    if pid is not None:
        (dest / "data" / "ferry.pid").write_text(pid)
    return S.stop_running(str(dest), procs.alive, lambda p: procs.image, procs.kill, quit_=procs.quit,
                          sleep=procs.sleep, now=lambda: procs.t), dest


def test_stop_quit_without_token_is_enough(tmp_path):
    p = Procs(None, dies_on_quit=True)
    how, _ = stop_with(tmp_path, p)
    assert how == "quit" and p.quits == 1 and p.killed == []


def test_stop_kills_only_this_installs_pythonw(tmp_path):
    p = Procs(str(tmp_path / "Ferry" / "runtime" / "pythonw.exe"))
    how, _ = stop_with(tmp_path, p)
    assert how == "killed" and p.killed == [4242] and p.t >= S.QUIT_WAIT_S


@pytest.mark.parametrize("image", [None, r"C:\Windows\notepad.exe", "/other/Ferry/runtime/pythonw.exe"])
def test_stop_never_kills_a_foreign_image(tmp_path, image):
    p = Procs(image)
    how, _ = stop_with(tmp_path, p)
    assert how == "foreign" and p.killed == []


def test_stale_pid_of_another_program_does_not_block_the_update(tmp_path):
    """CS203: after a crash or power cut ferry.pid stays and its number may belong to another program."""
    p = Procs(r"C:\Windows\notepad.exe", answer=None)
    how, _ = stop_with(tmp_path, p)
    assert how == "not_running" and p.killed == [] and p.t == 0.0
    p = Procs(None, answer=None)                 # its program can't be read: stay careful
    assert stop_with(tmp_path, p)[0] == "foreign" and p.killed == []
    p = Procs(str(tmp_path / "Ferry" / "runtime" / "pythonw.exe"), answer=None)      # our own Ferry that hangs
    assert stop_with(tmp_path, p)[0] == "killed"


def test_quit_goes_to_the_port_in_the_settings(tmp_path):
    data = tmp_path / "data"
    data.mkdir()
    assert S.conf_port(str(data)) == 8765
    for text, port in (('{"port": 9100}', 9100), ('{"port": "x"}', 8765), ("{broken", 8765), ('{"port": true}', 8765)):
        (data / "ferry-config.json").write_text(text)
        assert S.conf_port(str(data)) == port


def test_quit_also_tries_the_old_port():
    """R204: the port was changed in the window, but Ferry was not restarted yet."""
    for answers, port, asked, want in (({8765: 200}, 9100, [9100, 8765], 200), ({9100: 200}, 9100, [9100], 200),
                                       ({}, 8765, [8765], None), ({}, 9100, [9100, 8765], None)):
        seen = []
        assert S.quit_by_ports(port, lambda p: (seen.append(p), answers.get(p))[1]) == want and seen == asked


def test_stop_without_pid_file_or_dead_pid(tmp_path):
    assert stop_with(tmp_path, Procs(None), pid=None)[0] == "not_running"
    p = Procs(None)
    p.live = False
    assert stop_with(tmp_path, p)[0] == "not_running" and p.quits == 0


@pytest.mark.parametrize("folder,env,refused", [
    (r"/home/u/Downloads/Ferry", {"TEMP": "/tmp/t"}, False),
    (r"/tmp/t/Rar$EX/Ferry", {"TEMP": "/tmp/t"}, True),
    (r"/tmp/t", {"TMP": "/tmp/t"}, True),
    (r"/home/u/Ferry-2.2.300.zip/Ferry", {}, True),
    (r"/tmp/tother/Ferry", {"TEMP": "/tmp/t"}, False),
])
def test_temp_or_zip_folders_refused(folder, env, refused):
    assert S.is_temp_or_zip(folder, env) is refused


def test_version_key_orders_numerically():
    assert S.version_key("app-2.2.99") < S.version_key("app-2.2.100")
    assert S.version_key(None) < S.version_key("app-2.2.1")


def test_main_refuses_temp_and_missing_localappdata(tmp_path, capsys, monkeypatch):
    here = tmp_path / "Ferry" / "app-2.2.300"
    here.mkdir(parents=True)
    monkeypatch.setattr(S, "__file__", str(here / "setup_win.py"))
    assert S.main([], env={"TEMP": str(tmp_path), "LOCALAPPDATA": str(tmp_path / "la")}) == 1
    assert "temporary folder" in capsys.readouterr().out
    assert S.main([], env={}) == 1
    assert not (tmp_path / "la").exists()


def test_new_ferry_bat_calls_the_install_step():
    from helpers import ROOT
    with open(os.path.join(ROOT, "Ferry.bat"), encoding="ascii") as f:
        bat = f.read()
    assert 'runtime\\python.exe" -I "%APP%\\setup_win.py"' in bat
    assert "--no-pause" in bat and "Extract All" in bat
    assert "(" not in bat.split("for /d", 1)[1].split("\n", 1)[1]     # no ( ) blocks: paths may hold ( )


# ------------------------------------------------------------------ M207(5): a 2.1 Ferry still running
def test_old_ferry_running_waits_until_closed(tmp_path):
    answers = iter(["2.1.200", "2.1.200", "2.1.200", None])
    said, t = [], [0.0]
    ok = S.wait_old_ferry(str(tmp_path), info=lambda: next(answers), say=said.append,
                          sleep=lambda s: t.__setitem__(0, t[0] + s), now=lambda: t[0])
    assert ok and said == [S.MSG_OLD]
    assert "pc.setup step=old_running result=closed found=2.1.200" in (tmp_path / "launcher.log").read_text()


def test_old_ferry_never_closed_gives_up_without_installing(tmp_path):
    said, t = [], [0.0]
    ok = S.wait_old_ferry(str(tmp_path), info=lambda: "2.1.200", say=said.append,
                          sleep=lambda s: t.__setitem__(0, t[0] + s), now=lambda: t[0], wait_s=10)
    assert not ok and len(said) == 2
    src, app = make_zip_folder(tmp_path)
    rc = S.install(src, app, str(tmp_path / "la"), False, say=said.append, old_ok=lambda d: False,
                   start=lambda d: 0)
    assert rc == 1 and not (tmp_path / "la" / "Ferry" / "current.json").exists()


@pytest.mark.parametrize("ver,old", [(None, False), ("2.2.300", False), ("2.1.250", True), ("2.0.9", True),
                                     ("3.0", False)])
def test_only_a_pre_22_ferry_counts_as_old(tmp_path, ver, old):
    assert S.older_than_22(ver) is old
    said = []
    assert S.wait_old_ferry(str(tmp_path), info=lambda: ver, say=said.append, sleep=lambda s: None,
                            now=lambda: 0.0, wait_s=0) is (not old)


@pytest.mark.skipif(os.name != "nt", reason="NTFS alternate data streams: Windows only")
def test_zone_identifier_removed_on_windows(tmp_path):
    """M207(2): the copies lose the "downloaded from the internet" mark (no SmartScreen/MOTW prompt per start)."""
    src = tmp_path / "s"
    src.mkdir()
    f = src / "a.txt"
    f.write_text("x")
    with open(str(f) + ":Zone.Identifier", "w") as z:
        z.write("[ZoneTransfer]\nZoneId=3\n")
    assert os.path.exists(str(f) + ":Zone.Identifier")
    S.copy_in(str(src), str(tmp_path / "d"), True)
    assert (tmp_path / "d" / "a.txt").read_text() == "x"
    assert not os.path.exists(str(tmp_path / "d" / "a.txt") + ":Zone.Identifier")
