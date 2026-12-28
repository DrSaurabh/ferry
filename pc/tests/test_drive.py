"""2.3 Ph43 (design 11.1, G2): Ferry onto a pen drive and from there onto a PC. Rule 0: nobody else's file on the drive is
replaced, changed or removed, and a drive that is pulled out has no half file under a real name."""
import errno
import hashlib
import json
import os
import random
import re
import shutil
import sys
import time

import pytest

import drive as D
import setup_win as S
from helpers import ROOT, Srv, await_log
from test_package_v22 import load_package

BAT, RUN_BAT = "Install Ferry on this PC.bat", "Run Ferry without installing.bat"      # 2.3 Ph60


def put(path, data):
    os.makedirs(os.path.dirname(str(path)), exist_ok=True)
    with open(str(path), "wb") as f:
        f.write(data)


FEW = ["on-drive/Install Ferry on this PC.bat", "on-drive/Run Ferry without installing.bat", "on-drive/Read me first.txt", "window/app.js"]


class Pc:
    """The layout of an installed Ferry, with generated contents, and what may never go onto a drive."""

    def __init__(self, base, ver="2.3.500", runtime=b"rt1", launcher=b"launcher 1", modules=None):
        self.root, self.name = str(base), "app-" + ver
        self.app, self.runtime = os.path.join(self.root, self.name), os.path.join(self.root, "runtime")
        self.apk = os.path.join(self.app, "app", "Ferry.apk")
        v = ver.encode()
        for n in ("python.exe", "pythonw.exe", "python314.zip", "python314._pth"):
            put(os.path.join(self.runtime, n), runtime + n.encode())
        put(os.path.join(self.root, "launcher.pyw"), launcher)
        put(os.path.join(self.root, "LICENSES", "Ferry-LICENSE.txt"), b"MIT")
        for n in modules or load_package().USER_FILES:
            put(os.path.join(self.app, *n.split("/")), v + b" " + n.encode())
        for n in ("setup_win.py", "ferry.py"):
            shutil.copy(os.path.join(ROOT, n), os.path.join(self.app, n))
        for n in ("LICENSE", "Ferry-Guide.html", "app/Ferry.apk.json"):
            put(os.path.join(self.app, *n.split("/")), v + n.encode())
        put(os.path.join(self.app, "version.json"), json.dumps({"version": ver}).encode())
        put(self.apk, b"PK\x03\x04" + v * 400000)                # more than one block
        for n in ("data/ferry-config.json", "data/logs/ferry-log.txt", "current.json", "Ferry-PC.zip", self.name + "/ferry-state.json",
                  self.name + "/ferry-config.json", self.name + "/logs/ferry-log.txt", self.name + "/__pycache__/x.pyc",
                  self.name + "/temp-folders.json", self.name + "/data/secret.txt", self.name + "/ferry-selftest.txt"):
            put(os.path.join(self.root, *n.split("/")), b"PRIVATE " + n.encode())

    def copy(self, stick, say=lambda done, total: None):
        return D.copy_to(str(stick), self.app, self.runtime, self.apk, say)

    def plan(self):
        return dict(D.plan(self.app, self.runtime, self.apk))


def tree(folder):
    out = {}
    for d, subs, names in os.walk(str(folder)):
        for n in subs + names:
            p = os.path.join(d, n)
            if os.path.islink(p):
                out[os.path.relpath(p, str(folder)).replace(os.sep, "/")] = ("link", os.readlink(p))
            elif os.path.isfile(p):
                with open(p, "rb") as f:
                    out[os.path.relpath(p, str(folder)).replace(os.sep, "/")] = f.read()
    return out


def whole(stick, *pcs):
    """Every file on the drive under a real name is a whole one of one of these Ferrys (or Ferry's own marker)."""
    sources = [{place: open(src, "rb").read() for place, src in pc.plan().items()} for pc in pcs]
    for place, data in tree(stick).items():
        if place in ("Ferry/" + D.TMP, "Ferry/" + D.BROKEN):
            continue
        if place == "Ferry/" + D.MARKER:
            assert D.read_marker(os.path.join(str(stick), "Ferry", D.MARKER)), "a half marker"
            continue
        assert any(s.get(place) == data for s in sources), place


@pytest.fixture
def pc(tmp_path):
    return Pc(tmp_path / "pc")


@pytest.fixture
def stick(tmp_path):
    p = tmp_path / "stick"
    p.mkdir()
    return p


# ------------------------------------------------------------------ the copy
def test_layout_of_design_11_1(pc, stick):
    seen = []
    r = pc.copy(stick, lambda done, total: seen.append((done, total)))
    got = tree(stick)
    assert sorted(os.listdir(str(stick))) == ["Ferry", "Ferry for phone.apk", BAT, "Read me first.txt", RUN_BAT]
    assert sorted(os.listdir(str(stick / "Ferry"))) == sorted(["LICENSES", pc.name, D.MARKER, "launcher.pyw", "runtime"])
    assert set(got) == set(pc.plan()) | {"Ferry/" + D.MARKER}
    assert got["Ferry for phone.apk"] == got["Ferry/%s/app/Ferry.apk" % pc.name] == open(pc.apk, "rb").read()
    whole(stick, pc)
    assert r["app"] == pc.name and D.read_marker(str(stick / "Ferry" / D.MARKER))["app"] == pc.name
    assert seen[0][0] == 0 and seen[-1] == (r["bytes"], r["bytes"]) and seen == sorted(seen)


def test_data_settings_and_logs_never_go_along(pc, stick):
    pc.copy(stick)
    assert not [n for n, d in tree(stick).items() if d.startswith(b"PRIVATE")]


def test_every_file_of_the_zip_belongs_to_the_copy():
    """A new module must match drive.APP_FILE, or the Ferry installed from a drive would lack it."""
    names = load_package().USER_FILES + ["version.json", "LICENSE", "Ferry-Guide.html", "app/Ferry.apk", "app/Ferry.apk.json"]
    assert [n for n in names if not D.APP_FILE.match(n)] == []
    for n in ("ferry-state.json", "ferry-config.json", "data/ferry.py", "logs/ferry-log.txt", "ferry-log.txt", "temp-folders.json"):
        assert not D.APP_FILE.match(n), n


def test_again_writes_nothing_new(pc, stick):
    pc.copy(stick)
    before = {n: os.stat(str(stick / n)).st_mtime_ns for n in tree(stick) if not n.endswith(D.MARKER)}
    assert pc.copy(stick)["files"] == 0
    assert before == {n: os.stat(str(stick / n)).st_mtime_ns for n in tree(stick) if not n.endswith(D.MARKER)}


def test_a_ferry_that_is_not_whole_is_not_copied(pc, stick):
    os.remove(os.path.join(pc.app, "on-drive", BAT))
    with pytest.raises(D.DriveError) as e:
        pc.copy(stick)
    assert e.value.reason == "source" and os.listdir(str(stick)) == []


# ------------------------------------------------------------------ rule 0: other people's files
@pytest.mark.parametrize("place", ["Ferry for phone.apk", "Read me first.txt", BAT, "Ferry", "Ferry/notes.txt", "Ferry/runtime/python.exe",
                                   "Ferry/" + D.MARKER, "Read me first.txt/photo.jpg"])
def test_a_foreign_file_of_the_same_name_is_left_alone(pc, stick, place):
    put(stick / "holiday.jpg", b"mine")
    put(stick / place, b"somebody's")
    before = tree(stick)
    with pytest.raises(D.DriveError) as e:
        pc.copy(stick)
    assert e.value.reason == "foreign" and tree(stick) == before
    assert e.value.text == "There is already something called %s on this drive. Ferry left it alone." % place.split("/")[0]


@pytest.mark.skipif(os.name != "nt" and sys.platform != "darwin", reason="names differ by case here")
def test_a_foreign_file_in_other_letters(pc, stick):
    put(stick / "READ ME FIRST.TXT", b"somebody's")
    with pytest.raises(D.DriveError):
        pc.copy(stick)
    assert tree(stick) == {"READ ME FIRST.TXT": b"somebody's"}


def test_a_file_of_ferry_that_somebody_changed_is_theirs(pc, stick, tmp_path):
    pc.copy(stick)
    put(stick / "Read me first.txt", b"my own notes")
    before = tree(stick)
    with pytest.raises(D.DriveError) as e:
        Pc(tmp_path / "pc2", "2.3.501").copy(stick)
    assert e.value.reason == "foreign" and tree(stick) == before


def test_foreign_files_stay_what_they_are_through_updates(pc, stick, tmp_path):
    mine = {"holiday.jpg": b"1", "Ferry notes.txt": b"2", "Photos/a.jpg": b"3"}
    inside = {"Ferry/my.txt": b"4", "Ferry/runtime/mine.dll": b"5", "Ferry/%s/window/x.js" % pc.name: b"6", "Ferry/data/ferry-config.json": b"7"}
    for n, d in mine.items():
        put(stick / n, d)
    pc.copy(stick)
    for n, d in inside.items():
        put(stick / n, d)
    Pc(tmp_path / "pc2", "2.3.501", runtime=b"rt2", launcher=b"launcher 2").copy(stick)
    got = tree(stick)
    assert {n: got[n] for n in list(mine) + list(inside)} == dict(mine, **inside)


@pytest.mark.skipif(not hasattr(os, "symlink") or os.name == "nt", reason="links need rights on Windows")
@pytest.mark.parametrize("place", ["Ferry", "Ferry/runtime", "Ferry/launcher.pyw", "Read me first.txt"])
def test_a_link_is_never_followed(pc, stick, tmp_path, place):
    away = tmp_path / "away"
    pc.copy(stick)
    os.rename(str(stick / place), str(away))
    os.symlink(str(away), str(stick / place))
    before, there = tree(stick), tree(tmp_path / "away") if away.is_dir() else away.read_bytes()
    with pytest.raises(D.DriveError) as e:
        Pc(tmp_path / "pc2", "2.3.501", runtime=b"rt2", launcher=b"launcher 2").copy(stick)
    assert e.value.reason == "foreign" and tree(stick) == before
    assert there == (tree(away) if away.is_dir() else away.read_bytes())


@pytest.mark.parametrize("marker", [b"", b"{", b"[]", b"null", b'{"ferry_drive": 1}', b'{"ferry_drive": 1, "app": "..", "files": {}}',
                                    b'{"ferry_drive": 1, "app": null, "files": {"a": "b"}}', b'{"ferry_drive": 1, "app": 5, "files": {}}',
                                    b'{"ferry_drive": 1, "app": null, "files": []}', b"\xff\xfe"])
def test_a_marker_ferry_did_not_write(pc, stick, marker):
    put(stick / "Ferry" / D.MARKER, marker)
    before = tree(stick)
    with pytest.raises(D.DriveError) as e:
        pc.copy(stick)
    assert e.value.reason == "foreign" and tree(stick) == before


def test_random_drives(stick, tmp_path):
    """Any mix of foreign files on places of Ferry: every one of them is there afterwards, byte for byte."""
    pc, new = Pc(tmp_path / "pc", modules=FEW), Pc(tmp_path / "pc2", "2.3.501", runtime=b"rt2", modules=FEW)
    places = sorted(pc.plan())
    rnd = random.Random(43)
    for i in range(40):
        shutil.rmtree(str(stick))
        stick.mkdir()
        if i % 2:
            pc.copy(stick)
        foreign = {}
        for n in rnd.sample(places + sorted(new.plan()), rnd.randrange(0, 3)):
            put(stick / n, b"foreign %d" % i)
            foreign[n] = b"foreign %d" % i
        try:
            new.copy(stick)
        except D.DriveError as e:
            assert e.reason == "foreign" and foreign
        got = tree(stick)
        assert {n: got[n] for n in foreign} == foreign


# ------------------------------------------------------------------ pulled out
class Pulled:
    """After ``n`` steps of writing the drive is gone: a half block is on it, and nothing more reaches it."""

    def __init__(self, monkeypatch, n):
        self.left = n
        self.gone = False
        real = {k: getattr(os, k) for k in ("replace", "rename", "fsync", "makedirs", "remove")}

        def step(k):
            def call(*a, **kw):
                self.tick()
                return real[k](*a, **kw)
            return call
        for k in real:
            monkeypatch.setattr(D.os, k, step(k))
        blocks = D._Copy.blocks

        def torn(copy, src):
            for b in blocks(copy, src):
                self.left -= 1
                if self.left < 0 and not self.gone:
                    yield b[:len(b) // 2]
                    self.gone = True
                    raise OSError(errno.EIO, "gone")
                yield b
        monkeypatch.setattr(D._Copy, "blocks", torn)

    def tick(self):
        self.left -= 1
        if self.left < 0 or self.gone:
            self.gone = True
            raise OSError(errno.EIO, "gone")


def pull_everywhere(stick, tmp_path, new, start):
    """Pulled out after every single step; yields after each, then the same copy again must end well."""
    n = 0
    while True:
        shutil.rmtree(str(stick))
        start()
        with pytest.MonkeyPatch.context() as m:
            p = Pulled(m, n)
            try:
                new.copy(stick)
            except D.DriveError:
                pass
        if not p.gone:
            assert n > 50
            return
        yield n
        new.copy(stick)
        assert D.read_marker(str(stick / "Ferry" / D.MARKER))["app"] == new.name and not (stick / "Ferry" / D.BROKEN).exists()
        assert not (stick / "Ferry" / D.TMP).exists()
        n += 1


def test_pulled_out_leaves_no_half_file_under_a_real_name(stick, tmp_path):
    pc, seen = Pc(tmp_path / "pc", modules=FEW), set()
    for _ in pull_everywhere(stick, tmp_path, pc, stick.mkdir):
        whole(stick, pc)
        seen.add((stick / BAT).exists())
        if (stick / BAT).exists():                         # the .bat comes last: everything it needs is there
            assert set(pc.plan()) <= set(tree(stick))
        assert set(pc.plan()) >= {n for n in tree(stick) if "/ferry-drive." not in n}
    assert seen == {True, False}


def test_pulled_out_while_updating_keeps_a_ferry_to_install(stick, tmp_path):
    pc = Pc(tmp_path / "pc", modules=FEW)
    new = Pc(tmp_path / "pc2", "2.3.501", runtime=b"rt2", launcher=b"launcher 2", modules=FEW)
    old = {n for n in pc.plan() if n.startswith("Ferry/%s/" % pc.name)}
    apps = set()
    for _ in pull_everywhere(stick, tmp_path, new, lambda: (stick.mkdir(), pc.copy(stick))):
        whole(stick, pc, new)
        app = D.read_marker(str(stick / "Ferry" / D.MARKER))["app"]
        got = tree(stick)
        apps.add(app)
        assert old <= set(got) and (app == pc.name or set(new.plan()) <= set(got))
        mixed = {got["Ferry/runtime/" + n][:3] for n in ("python.exe", "pythonw.exe", "python314.zip")} == {b"rt1", b"rt2"}
        assert not mixed or "Ferry/" + D.BROKEN in got     # the .bat stops at it
    assert apps == {pc.name, new.name}


def test_then_a_newer_ferry_finishes_what_an_older_one_began(pc, stick, tmp_path):
    with pytest.MonkeyPatch.context() as m:
        Pulled(m, 150)
        with pytest.raises(D.DriveError):
            pc.copy(stick)
    new = Pc(tmp_path / "pc2", "2.3.501", runtime=b"rt2", launcher=b"launcher 2")
    assert new.copy(stick)["app"] == new.name
    whole(stick, pc, new)


def test_what_the_drive_did_not_keep_gets_no_real_name(pc, stick, monkeypatch):
    real, n = D._hash, [0]

    def flipped(path):
        if path.endswith(D.TMP):
            n[0] += 1
            if n[0] == 5:
                with open(path, "r+b") as f:
                    f.write(b"\x00")
        return real(path)
    monkeypatch.setattr(D, "_hash", flipped)
    with pytest.raises(D.DriveError) as e:
        pc.copy(stick)
    assert e.value.reason == "damaged"
    whole(stick, pc)
    assert not (stick / "Ferry" / D.TMP).exists()


def test_another_drive_at_the_same_letter(pc, stick, tmp_path):
    """Pulled out and another one plugged in between two files: nothing is written to the second."""
    other = tmp_path / "other"
    put(other / "Ferry" / "photo.jpg", b"mine")
    before, done = tree(other), []

    def swap(d, total):
        if d and not done:
            done.append(1)
            os.rename(str(stick), str(tmp_path / "first"))
            os.rename(str(other), str(stick))
    if os.name == "nt":
        pytest.skip("an open file holds its folder here")
    with pytest.raises(D.DriveError) as e:
        pc.copy(stick, swap)
    assert e.value.reason == "gone" and tree(stick) == before


# ------------------------------------------------------------------ update, reasons
def test_update_beside_the_old_version_then_the_pointer(pc, stick, tmp_path, monkeypatch):
    pc.copy(stick)
    new = Pc(tmp_path / "pc2", "2.3.1000")
    order, real = [], os.replace
    monkeypatch.setattr(D.os, "replace", lambda a, b: (order.append(os.path.relpath(b, str(stick)).replace(os.sep, "/")), real(a, b))[1])
    new.copy(stick)
    assert order[-1] == "Ferry/" + D.MARKER and D.read_marker(str(stick / "Ferry" / D.MARKER))["app"] == "app-2.3.1000"
    assert (stick / "Ferry" / pc.name / "ferry.py").is_file()
    assert tree(stick)["Ferry for phone.apk"] == open(new.apk, "rb").read()
    before = tree(stick)
    with pytest.raises(D.DriveError) as e:                 # 1000 is more than 999: compared as numbers
        Pc(tmp_path / "pc3", "2.3.999").copy(stick)
    assert e.value.reason == "newer" and "2.3.1000" in e.value.text and tree(stick) == before


def test_150_mb_are_needed(pc, stick, monkeypatch):
    usage = shutil.disk_usage(str(stick))
    monkeypatch.setattr(D.shutil, "disk_usage", lambda p: usage._replace(free=(150 << 20) - 1))
    with pytest.raises(D.DriveError) as e:
        pc.copy(stick)
    assert e.value.reason == "full" and "150 MB" in e.value.text and os.listdir(str(stick)) == []


@pytest.mark.parametrize("err,reason", [(errno.ENOSPC, "full"), (errno.EROFS, "no_access"), (errno.EACCES, "no_access"),
                                        (errno.EIO, "failed"), (errno.ENOENT, "gone")])
def test_reasons(pc, stick, monkeypatch, err, reason):
    def no(fd):
        raise OSError(err, "x")
    monkeypatch.setattr(D.os, "fsync", no)
    with pytest.raises(D.DriveError) as e:
        pc.copy(stick)
    assert e.value.reason == reason
    assert set(tree(stick)) <= {"Ferry/" + D.TMP}


def test_a_drive_that_is_gone(pc, tmp_path):
    with pytest.raises(D.DriveError) as e:
        pc.copy(tmp_path / "nowhere")
    assert e.value.reason == "gone" and not (tmp_path / "nowhere").exists()


# ------------------------------------------------------------------ Windows' list of drives
class FakeKernel:
    TYPES = {"C": 3, "D": 5, "E": 2, "F": 2, "N": 4, "S": 2}

    def GetLogicalDrives(self):
        return sum(1 << (ord(c) - 65) for c in self.TYPES)

    def GetDriveTypeW(self, root):
        return self.TYPES[root.value[0]]

    def GetVolumeInformationW(self, root, buf, *a):
        letter = root.value[0]
        assert letter in "EFS", "only removable drives are asked"
        buf.value = {"E": "KINGSTON", "S": ""}.get(letter, "")
        return letter != "F"                               # F: an empty card reader


def test_only_removable_drives_with_something_in_them():
    fake = type("W", (), {"kernel32": FakeKernel()})()
    usage = type("U", (), {"free": 7})()
    assert D.drives(fake, lambda p: usage) == [{"id": "E", "name": "KINGSTON (E:)", "free": 7, "path": "E:\\"},
                                               {"id": "S", "name": "Pen drive (S:)", "free": 7, "path": "S:\\"}]


# ------------------------------------------------------------------ from the drive onto a PC
def install_from(stick, tmp_path, monkeypatch, app=None):
    app = app or D.read_marker(str(stick / "Ferry" / D.MARKER))["app"]
    monkeypatch.setattr(S, "__file__", str(stick / "Ferry" / app / "setup_win.py"))
    starts = []
    monkeypatch.setattr(S, "start_launcher", lambda dest: starts.append(dest) or 0)
    monkeypatch.setattr(S, "wait_old_ferry", lambda data, bat=None: True)
    monkeypatch.setattr(S, "make_shortcuts", lambda dest: "ok")
    monkeypatch.setattr(S, "stop_running", lambda *a, **k: "not_running")
    rc = S.main(["--drive", "--no-pause"], env={"LOCALAPPDATA": str(tmp_path / "la"), "USERPROFILE": str(tmp_path / "home")})
    return rc, starts


def test_install_from_the_drive(pc, stick, tmp_path, monkeypatch, capsys):
    pc.copy(stick)
    put(stick / "Ferry" / "data" / "ferry-config.json", b"PRIVATE of the drive")
    put(stick / "OldFerry" / "ferry.py", b"x")
    put(stick / "OldFerry" / "ferry-state.json", b"{}")    # an old Ferry of some other PC
    before = tree(stick)
    rc, starts = install_from(stick, tmp_path, monkeypatch)
    dest = tmp_path / "la" / "Ferry"
    assert rc == 0 and starts == [str(dest)]               # the installed copy is started, never the one on the drive
    assert json.loads((dest / "current.json").read_text()) == {"app": pc.name, "previous": None, "pending": True}
    assert not (dest / "data" / "ferry-config.json").exists()
    assert json.loads((dest / "data" / "migrate-found.json").read_text()) == {"found": []}
    assert (dest / pc.name / "on-drive" / BAT).is_file()   # that Ferry can make a drive itself
    out = capsys.readouterr().out
    assert S.MSG_DONE_DRIVE in out and "unzipped" not in out and tree(stick) == before


def test_the_pointer_says_which_version(pc, stick, tmp_path, monkeypatch):
    """A half copied newer version stands beside the old one: the .bat may start either, the pointer decides."""
    pc.copy(stick)
    half = stick / "Ferry" / "app-2.3.501"
    half.mkdir()
    shutil.copy(str(stick / "Ferry" / pc.name / "setup_win.py"), str(half / "setup_win.py"))
    rc, _ = install_from(stick, tmp_path, monkeypatch, app="app-2.3.501")
    assert rc == 0 and json.loads((tmp_path / "la" / "Ferry" / "current.json").read_text())["app"] == pc.name


@pytest.mark.parametrize("marker", [None, {"app": None}, {"app": "../x"}, {"app": "app-9.9.9"}, {"app": 5}])
def test_a_drive_that_is_not_complete_installs_nothing(pc, stick, tmp_path, monkeypatch, capsys, marker):
    pc.copy(stick)
    if marker is None:
        os.remove(str(stick / "Ferry" / D.MARKER))
    else:
        put(stick / "Ferry" / D.MARKER, json.dumps(marker).encode())
    rc, starts = install_from(stick, tmp_path, monkeypatch, app=pc.name)
    assert rc == 1 and not starts and "isn't complete" in capsys.readouterr().out and not (tmp_path / "la").exists()


def test_the_bat():
    with open(os.path.join(ROOT, "on-drive", BAT), encoding="ascii") as f:
        bat = f.read()
    assert '"%~dp0Ferry\\runtime\\python.exe" -I -B "%APP%\\setup_win.py" --drive %*' in bat
    assert "Ferry\\%s" % D.BROKEN in bat and "Ferry\\%s" % D.MARKER in bat
    code = [ln for ln in bat.splitlines() if not ln.startswith(("rem", "echo"))]
    assert not [ln for ln in code if re.search(r"ferry\.py|launcher|\bdel\b|\brd\b|rmdir|copy |\bdata\b", ln)]
    assert S.DRIVE_BAT == BAT == D.TOP[-1]


def test_the_read_me():
    with open(os.path.join(ROOT, "on-drive", "Read me first.txt"), encoding="ascii") as f:
        text = f.read()
    assert all(len(ln) <= 88 for ln in text.splitlines())
    flat = " ".join(text.split())
    for must in (BAT, "Ferry for phone.apk", "A pen drive in the Fire TV stick doesn't work.", "Vega OS can't run Ferry",
                 "Downloader", "Private networks", "Put Ferry on a pen drive", '"%s"' % RUN_BAT,
                 "anyone on the same Wi-Fi with Ferry can look through that PC"):
        assert must in flat, must


# ------------------------------------------------------------------ the window
@pytest.fixture
def srv(tmp_path, stick, pc):
    s = Srv(tmp_path)
    s.app.drive = D.DriveJob(pc.app, lambda: True, s.app.reqlog_event,
                             find=lambda: [{"id": "E", "name": "KINGSTON (E:)", "free": 1 << 33, "path": str(stick)}])
    yield s
    s.close()


def post(srv, body):
    return srv.json("POST", "/local/drive/copy", json.dumps(body).encode(),
                    {"X-Ferry-Local": srv.app.local.token, "Content-Type": "application/json"})


def end_of(srv):
    for _ in range(200):
        d = srv.json("GET", "/local/status")[1]["drive"]
        if d["state"] != "copying":
            return d
        time.sleep(0.05)
    raise AssertionError("still copying")


def test_window_copies_and_says_so(srv, stick, pc):
    assert srv.json("GET", "/local/drive/list") == (200, {"drives": [{"id": "E", "name": "KINGSTON (E:)", "free": 1 << 33}]})
    assert srv.json("GET", "/local/status")[1]["drive"] == {"state": "idle", "can": True}
    assert post(srv, {"drive": "E"}) == (200, {"ok": True})
    d = end_of(srv)
    assert d["state"] == "done" and d["message"] == "Ready. You can take the drive out after Windows says it's safe."
    whole(stick, pc)
    assert any("drive event=copy result=ok" in ln for ln in await_log(srv))


def test_window_says_why_not(srv, stick):
    put(stick / "Read me first.txt", b"mine")
    post(srv, {"drive": "E"})
    d = end_of(srv)
    assert d["state"] == "failed" and "something called Read me first.txt" in d["message"]
    lines = await_log(srv)
    assert any("drive event=copy result=failed reason=foreign" in ln for ln in lines)
    assert not any("KINGSTON" in ln or "Read me first" in ln for ln in lines)          # no names of the drive in the log
    srv.app.drive.bundle_ok = lambda: False                # the phone app isn't whole
    post(srv, {"drive": "E"})
    assert end_of(srv)["message"] == D.MSG["source"]


@pytest.mark.parametrize("body", [{}, {"drive": "C"}, {"drive": "C:\\Users"}, {"drive": ["E"]}, {"drive": None}])
def test_only_a_listed_drive(srv, stick, body):
    st, j = post(srv, body)
    assert st == 409 and j["message"] == D.MSG["gone"] and os.listdir(str(stick)) == []


def test_one_copy_at_a_time_and_no_update_meanwhile(srv):
    srv.app.drive.state = {"state": "copying", "id": "E", "name": "x", "done": 1, "total": 2}
    assert srv.app.updater.busy()
    st, j = post(srv, {"drive": "E"})
    assert st == 409 and "already copying" in j["message"]


def test_a_ferry_without_its_parts_offers_nothing(tmp_path):
    s = Srv(tmp_path)                                      # from the repo: no runtime beside it
    try:
        assert s.json("GET", "/local/status")[1]["drive"] == {"state": "idle", "can": False}
        assert s.json("GET", "/local/drive/list") == (200, {"drives": []})
        assert post(s, {"drive": "E"})[0] == 409
    finally:
        s.close()


def test_the_test_drive_flag_is_for_ci_only(monkeypatch):
    import ferry
    monkeypatch.delenv("FERRY_CI", raising=False)
    with pytest.raises(SystemExit):
        ferry.parse_args(["--test-drive", "x"])
    monkeypatch.setenv("FERRY_CI", "1")
    assert ferry.parse_args(["--test-drive", "x"]).test_drive == "x"
