"""2.2 Ph25b (X3, S3, design §8.3, M206, M212, M244; rule 0): where Ferry may write. dest_rule on real paths,
FsGuard.check_dest on locations, check_dest_name (program extensions, desktop.ini/autorun.inf) and POST fs/mkdir."""
import json
import os

import pytest

import fsguard
from fs_tree import guard_for, make_tree
from fsguard import FsError

W = dict(blocked=[r"C:\Windows", r"C:\Program Files", r"C:\Program Files (x86)", r"C:\ProgramData",
                  r"C:\Ferry\app-2.2.300"], profiles_dir=r"C:\Users", system_drive="C:\\", home=r"C:\Users\ann")


@pytest.mark.skipif(os.name != "nt", reason="Windows path rules (ntpath)")
@pytest.mark.parametrize("path,ok", [
    ("C:\\", False),                                     # system-drive root
    (r"C:\Windows", False), (r"C:\Windows\System32", False), (r"c:\windows\temp", False),
    (r"C:\Program Files", False), (r"C:\Program Files\App", False), (r"C:\Program Files (x86)\X", False),
    (r"C:\ProgramData\X", False), (r"C:\Ferry\app-2.2.300", False),
    (r"C:\Users\ann", False), (r"C:\Users\bob", False),              # a profile folder itself
    (r"C:\Users\ann\AppData", False), (r"C:\Users\ann\AppData\Roaming\X", False),
    (r"C:\Users\ann\AppData\Roaming\Microsoft\Windows\Start Menu\Programs\Startup", False),
    (r"C:\Users\ann\Documents\Startup", False), (r"D:\Startup", False),
    (r"C:\Users\ann\Documents\WindowsPowerShell", False), (r"C:\Users\ann\Documents\PowerShell", False),
    (r"C:\Users\ann\.ssh", False), (r"C:\Users\ann\Pictures\.secret\x", False),
    (r"C:\Users\ann\Pictures", True), (r"C:\Users\ann\Pictures\2024", True), (r"C:\Photos", True),
    ("E:\\", True), (r"E:\Holiday", True), (r"C:\Users\ann\Documents\Startup ideas", True),
])
def test_dest_rule_windows(path, ok):
    assert (fsguard.dest_rule(path, **W) is None) == ok


@pytest.mark.parametrize("path,ok", [
    ("/", False), ("/home/ann", False), ("/home/ann/.ssh", False), ("/home/ann/Pictures/.x", False),
    ("/home/ann/Startup", False), ("/home/ann/PowerShell/x", False), ("/home/ann/windowspowershell", False),
    ("/opt/ferry/app", False), ("/opt/ferry/app/sub", False),
    ("/home/ann/Pictures", True), ("/media/usb", True), ("/home/ann/Startup ideas", True),
])
def test_dest_rule_posix_shape(path, ok):
    if os.name == "nt":
        pytest.skip("posix paths")
    assert (fsguard.dest_rule(path, blocked=["/opt/ferry/app"], profiles_dir=None, system_drive="/",
                              home="/home/ann") is None) == ok


def test_dest_rule_gives_plain_words():
    why = fsguard.dest_rule(os.path.join(os.sep, "x", "Startup"), blocked=[], profiles_dir=None, system_drive=None,
                            home=None)
    assert why and "Startup" in why and "\\" not in why.split("called")[0]


def test_inbox_choice_in_startup_refused(tmp_path):
    """M244(2): the same rule refuses an inbox/outbox folder chosen as ...\\Startup (Ph26a uses dest_rule)."""
    p = tmp_path / "Start Menu" / "Programs" / "Startup"
    p.mkdir(parents=True)
    assert fsguard.dest_rule(str(p), blocked=[], profiles_dir=None, system_drive=None, home=None)
    assert fsguard.dest_rule(str(tmp_path / "Start Menu"), blocked=[], profiles_dir=None, system_drive=None,
                             home=None) is None


# ---- check_dest on locations ----------------------------------------------------------------------------------

@pytest.fixture
def g(tmp_path):
    root, _outside = make_tree(tmp_path)
    for d in ("Startup", "WindowsPowerShell", "PowerShell", "Photos/Startup"):
        (root / d).mkdir(parents=True, exist_ok=True)
    guard = guard_for(tmp_path, root)
    guard.system_drive = None
    guard.home = None
    guard.root = root
    return guard


@pytest.mark.parametrize("root,parts", [
    ("T", []), ("T", ["Photos"]), ("T", ["Photos", "2024"]), ("T", ["Users", "bob", "Pictures"]), ("inbox", []),
    ("outbox", []), ("T", ["Docs"])])
def test_check_dest_allowed(g, root, parts):
    real = g.check_dest(root, parts)
    assert os.path.isdir(real)


@pytest.mark.parametrize("root,parts", [
    ("T", ["Users", "bob"]),                     # profile folder itself
    ("T", ["Users", "bob", "AppData"]), ("T", ["Users", "bob", ".ssh"]),
    ("T", ["Blocked"]), ("T", ["Blocked", "inner"]), ("T", ["Startup"]), ("T", ["Photos", "Startup"]),
    ("T", ["WindowsPowerShell"]), ("T", ["PowerShell"]), ("T", ["$Recycle.Bin"]), ("T", ["System Volume Information"]),
    ("T", ["Docs", "notes.txt"]),                # a file
    ("T", ["nope"]), ("Q", []), ("T", [".."]), ("T", ["link_out"]), ("T", ["link_in"]), ("T", ["junction_out"]),
    ("T", ["Hidden"]), ("T", [".hidden"]), ("T", "Photos"), ("T", [1]),
])
def test_check_dest_refused(g, root, parts):
    with pytest.raises(FsError) as e:
        g.check_dest(root, parts)
    assert e.value.status == 409 and e.value.reason == "bad_destination"


def test_check_dest_refuses_system_drive_root(g):
    g.system_drive = os.path.realpath(str(g.root))
    with pytest.raises(FsError):
        g.check_dest("T", [])
    g.forget_dest()
    g.system_drive = None
    assert g.check_dest("T", [])


def test_check_dest_cached_30s(tmp_path):
    t = [0.0]
    root, _ = make_tree(tmp_path)
    guard = guard_for(tmp_path, root, clock=lambda: t[0])
    guard.system_drive = guard.home = None
    (root / "New").mkdir()
    guard.check_dest("T", ["New"])
    (root / "New").rmdir()
    assert guard.check_dest("T", ["New"])           # cached: the upload's .part creation is the writable test
    t[0] = 31.0
    with pytest.raises(FsError):
        guard.check_dest("T", ["New"])


# ---- names ----------------------------------------------------------------------------------------------------

PROGRAMS = [".exe", ".dll", ".sys", ".scr", ".com", ".pif", ".cpl", ".msi", ".msp", ".bat", ".cmd", ".ps1", ".psm1",
            ".vbs", ".vbe", ".js", ".jse", ".wsf", ".hta", ".reg", ".inf", ".lnk", ".url", ".scf",
            ".py", ".pyw", ".jar", ".appx", ".msix", ".application", ".appref-ms", ".psd1", ".ws", ".wsc"]   # M244(1)


def test_program_list_is_exactly_m206_plus_m244():
    assert fsguard.PROGRAM_EXT == set(PROGRAMS)


@pytest.mark.parametrize("ext", PROGRAMS)
@pytest.mark.parametrize("variant", ["x{}", "X{}", "my file{}", "a.b{}"])
def test_programs_only_into_inbox_or_outbox(ext, variant):
    name = variant.format(ext if variant[0] != "X" else ext.upper())
    for kind in ("inbox", "outbox"):
        fsguard.FsGuard.check_dest_name(kind, name)
    for kind in ("drive", "link"):
        with pytest.raises(FsError) as e:
            fsguard.FsGuard.check_dest_name(kind, name)
        assert e.value.status == 409 and e.value.reason == "bad_name"
        assert e.value.message == "Ferry only puts programs and scripts into the Ferry inbox."


@pytest.mark.parametrize("name", ["desktop.ini", "Desktop.INI", "autorun.inf", "AUTORUN.INF", "desktop.ini.",
                                  " autorun.inf "])
@pytest.mark.parametrize("kind", ["inbox", "outbox", "drive", "link"])
def test_never_names_anywhere(name, kind):
    with pytest.raises(FsError) as e:
        fsguard.FsGuard.check_dest_name(kind, name)
    assert e.value.status == 409


@pytest.mark.parametrize("name", ["IMG_1.jpg", "movie.mp4", "report.pdf", "Ferry.apk", "book.epub", "notes.txt",
                                  "exe", "photo.jpg.txt", "desktop.ini.txt"])
def test_media_and_documents_go_anywhere(name):
    fsguard.FsGuard.check_dest_name("drive", name)
    fsguard.FsGuard.check_dest_name("link", name)


# ---- POST /api/v1/fs/mkdir ------------------------------------------------------------------------------------

@pytest.fixture
def fsrv(srv, tmp_path):
    root, _ = make_tree(tmp_path)
    (root / "Startup").mkdir()
    guard = guard_for(tmp_path, root)
    guard.system_drive = guard.home = None
    srv.app.fsguard = guard
    srv.root = root
    return srv


def mkdir(s, body, raw=None):
    data = raw if raw is not None else json.dumps(body).encode("utf-8")
    r, d = s.req("POST", "/api/v1/fs/mkdir", body=data, headers={"Content-Type": "application/json"})
    return r.status, json.loads(d.decode("utf-8")) if d else None


def test_mkdir_new_then_existing(fsrv):
    st, j = mkdir(fsrv, {"root": "T", "parts": ["Photos"], "name": "Holiday 2025"})
    assert st == 200 and j == {"parts": ["Photos", "Holiday 2025"], "existed": False}
    assert (fsrv.root / "Photos" / "Holiday 2025").is_dir()
    st, j = mkdir(fsrv, {"root": "T", "parts": ["Photos"], "name": "Holiday 2025"})
    assert st == 200 and j["existed"] is True
    st, j = fsrv.json("GET", "/api/v1/fs/list?root=T&p=Photos")
    assert "Holiday 2025" in [e["name"] for e in j["entries"]]


def test_mkdir_in_inbox_for_per_phone_folder(fsrv):
    """M3: <inbox>/<phone name> is made with mkdir, then used as the destination."""
    st, j = mkdir(fsrv, {"root": "inbox", "parts": [], "name": "Pixel 8"})
    assert st == 200 and j["parts"] == ["Pixel 8"]
    assert (fsrv.inbox / "Pixel 8").is_dir()


@pytest.mark.parametrize("name", ["", ".", "..", "a/b", "a\\b", "x:y", "CON", "nul.txt", "trail.", "trail ", "a*",
                                  "\x01x", "a" * 256, 5, None, ".hidden", "Startup", "PowerShell"])
def test_mkdir_bad_names(fsrv, name):
    before = sorted(os.listdir(str(fsrv.root / "Photos")))
    st, j = mkdir(fsrv, {"root": "T", "parts": ["Photos"], "name": name})
    assert st == 400 and j["reason"] == "bad_name" and j["message"]
    assert sorted(os.listdir(str(fsrv.root / "Photos"))) == before


@pytest.mark.parametrize("parts", [["Blocked"], ["Users", "bob"], ["Users", "bob", "AppData"], ["Startup"],
                                   ["nope"], ["Docs", "notes.txt"], ["..", "outside"], ["link_out"]])
def test_mkdir_refused_parent(fsrv, parts, tmp_path):
    st, j = mkdir(fsrv, {"root": "T", "parts": parts, "name": "new"})
    assert st in (409, 400) and j["reason"] in ("bad_destination", "bad_name")
    assert not (tmp_path / "outside" / "new").exists()
    assert not (fsrv.root / "Blocked" / "new").exists() and not (fsrv.root / "Users" / "bob" / "new").exists()


@pytest.mark.parametrize("body", [{"root": ["T"], "parts": [], "name": "n"}, {"root": "T", "parts": [["Photos"]], "name": "n"},
                                  {"root": "T", "parts": [{}], "name": "n"}, {"root": "T", "parts": [1], "name": "n"}])
def test_mkdir_malformed_places_are_400(fsrv, body):
    assert mkdir(fsrv, body)[0] == 400                                       # CO312


def test_mkdir_name_of_existing_file(fsrv):
    st, j = mkdir(fsrv, {"root": "T", "parts": ["Docs"], "name": "notes.txt"})
    assert st == 409 and j["reason"] == "bad_name"
    assert (fsrv.root / "Docs" / "notes.txt").read_bytes() == b"hello notes\n"


@pytest.mark.parametrize("raw", [b"", b"{", b"[]", b'"x"', b'{"root":5}', b'{"root":"T","parts":"Photos","name":"a"}',
                                 b"\xff\xfe"])
def test_mkdir_bad_bodies(fsrv, raw):
    st, j = mkdir(fsrv, None, raw=raw)
    assert 400 <= st < 500 and st != 404


def test_mkdir_body_limit(fsrv):
    st, j = mkdir(fsrv, {"root": "T", "parts": ["Photos"], "name": "x", "pad": "y" * 5000})
    assert st == 413


def test_mkdir_get_not_allowed(fsrv):
    r, _ = fsrv.req("GET", "/api/v1/fs/mkdir")
    assert r.status == 405
