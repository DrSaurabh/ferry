"""2.2 Ph25a: FsGuard (design §8.1-§8.2, §12 evil-parts table, M206(d), M212, M221, M226, M250(2); S3)."""
import os
import subprocess
from types import SimpleNamespace

import pytest

import fsguard
from fsguard import FsError
from fs_tree import IS_WIN, SECRET_NAMES, guard_for, make_tree

EVIL_SYNTAX = ["..", ".", "", "CON", "con", "con.txt", "CON .txt", "NUL ", "nul.tar.gz", "COM1", "com\u00b9", "LPT\u00b3",
               "lpt9.txt", "AUX", "PRN.log", "CONIN$", "conout$", "Clock$", "a:b", "x::$DATA", "file.txt:stream",
               "\\\\?\\C:\\", "\\\\.\\C:", "\\\\server\\x", "C:x", "C:", "a/b", "a\\b", "/", "\\", "Photos.",
               "Photos ", "a\x01b", "\x00", "a\x1f", "a\x7f", "x" * 256, "\U0001F600" * 128, "\udc80", "a\ud800b",
               "<a>", 'a"b', "a|b", "a?b", "a*b", "..."]


@pytest.fixture
def tree(tmp_path):
    root, outside = make_tree(tmp_path)
    return SimpleNamespace(tmp=tmp_path, root=root, outside=outside, guard=guard_for(tmp_path, root))


def status_of(fn):
    try:
        fn()
    except FsError as e:
        return e.status, e.reason
    return 200, "ok"


# -- §8.2.1 syntax ----------------------------------------------------------------------------------------------
@pytest.mark.parametrize("part", EVIL_SYNTAX)
def test_evil_part_is_bad_name(tree, part):
    assert not fsguard.part_syntax_ok(part)
    assert status_of(lambda: tree.guard.resolve("T", [part])) == (400, "bad_name")
    assert status_of(lambda: tree.guard.resolve("T", ["Photos", part])) == (400, "bad_name")


@pytest.mark.parametrize("part", ["Photos", "a.b", "con1", "CONSOLE", "COM10", "x" * 255, "\U0001F600" * 127, "é",
                                  "a b", "a.b.c", ".dotfirst", "$money", "COM"])
def test_good_syntax(part):
    assert fsguard.part_syntax_ok(part)


def test_not_a_string_is_bad_name(tree):
    for parts in (["Photos", 3], [None], "Photos"):
        assert status_of(lambda: tree.guard.resolve("T", parts)) == (400, "bad_name")


def test_too_many_parts_and_too_long(tree):
    assert status_of(lambda: tree.guard.resolve("T", ["a"] * 65)) == (400, "path_too_long")
    assert status_of(lambda: tree.guard.resolve("T", ["a" * 250] * 5)) == (400, "path_too_long")
    assert status_of(lambda: tree.guard.resolve("T", ["a"] * 64)) == (404, "not_found")    # 64 is allowed


# -- §8.2.2 membership ------------------------------------------------------------------------------------------
def test_listed_names_resolve(tree):
    real = os.path.realpath
    assert tree.guard.resolve("T", []) == real(str(tree.root))
    assert tree.guard.resolve("T", ["Photos", "2024", "a.jpg"]) == real(str(tree.root / "Photos" / "2024" / "a.jpg"))
    assert tree.guard.resolve("T", ["Users", "bob", "Pictures"]) == real(str(tree.root / "Users" / "bob" / "Pictures"))


@pytest.mark.parametrize("parts", [["photos"], ["PHOTOS"], ["Photos", "2024", "A.JPG"], ["PHOTOS~1"], ["PROGRA~1"],
                                   ["missing"], ["Photos", "nope"], ["zeta.txt", "x"], ["Photos", "b.mp4", "x"]])
def test_unlisted_is_not_found(tree, parts):
    assert status_of(lambda: tree.guard.resolve("T", parts)) == (404, "not_found")


def test_unknown_root(tree):
    for r in ("X", "c", "", "../T", None, "inbox/.."):
        assert status_of(lambda: tree.guard.resolve(r, [])) == (404, "no_such_root")


# -- §8.2.3-§8.2.5: reparse points, hidden/system, blocked, profiles (M206(d)) ---------------------------------
@pytest.mark.parametrize("name", SECRET_NAMES)
def test_secret_names_not_listed_or_resolvable(tree, name):
    names = {e["name"] for e in tree.guard.listing("T", [])["entries"]}
    assert name not in names
    assert status_of(lambda: tree.guard.resolve("T", [name])) == (404, "not_found")


def test_profile_appdata_and_dot_folders(tree):
    names = {e["name"] for e in tree.guard.listing("T", ["Users", "bob"])["entries"]}
    assert names == {"Pictures"}
    for n in ("AppData", ".ssh"):
        assert status_of(lambda: tree.guard.resolve("T", ["Users", "bob", n])) == (404, "not_found")
        assert status_of(lambda: tree.guard.resolve("T", ["Users", "bob", n, "x.txt"])) == (404, "not_found")


def test_blocked_inner_unreachable(tree):
    assert status_of(lambda: tree.guard.resolve("T", ["Blocked", "inner", "x.txt"])) == (404, "not_found")


@pytest.mark.skipif(IS_WIN, reason="Windows uses the hidden attribute, tested below")
def test_dot_names_hidden_off_windows(tree):
    names = {e["name"] for e in tree.guard.listing("T", [])["entries"]}
    assert not any(n.startswith(".") for n in names)


def test_symlinks_refused(tree):
    if not os.path.islink(str(tree.root / "link_out")):
        pytest.skip("no symlink permission here")
    for n in ("link_out", "link_in", "link_file.txt"):
        assert status_of(lambda: tree.guard.resolve("T", [n])) == (404, "not_found")
    assert status_of(lambda: tree.guard.resolve("T", ["link_out", "secret.txt"])) == (404, "not_found")
    assert status_of(lambda: tree.guard.resolve("T", ["link_in", "b.mp4"])) == (404, "not_found")


@pytest.mark.skipif(not IS_WIN, reason="junctions are Windows only")
def test_junction_refused(tree):
    j = tree.root / "junction_out"
    assert j.exists(), "mklink /J failed on the Windows runner"
    assert (j / "secret.txt").exists()
    assert status_of(lambda: tree.guard.resolve("T", ["junction_out"])) == (404, "not_found")
    assert status_of(lambda: tree.guard.resolve("T", ["junction_out", "secret.txt"])) == (404, "not_found")


@pytest.mark.skipif(not IS_WIN, reason="hidden attribute is Windows only")
def test_hidden_attribute(tree):
    names = {e["name"] for e in tree.guard.listing("T", [])["entries"]}
    assert "Hidden" not in names and "hiddenfile.txt" not in names
    assert status_of(lambda: tree.guard.resolve("T", ["Hidden", "h.txt"])) == (404, "not_found")


def fake_entry(name, attrs=0, tag=0, is_dir=False, symlink=False):
    st = SimpleNamespace(st_mode=0o040755 if is_dir else 0o100644, st_size=5, st_mtime_ns=10 ** 18,
                         st_file_attributes=attrs, st_reparse_tag=tag)
    return SimpleNamespace(name=name, path="/x/" + name, stat=lambda follow_symlinks=True: st,
                           is_symlink=lambda: symlink)


@pytest.mark.parametrize("attrs,tag,allowed,online", [
    (0, 0, True, False),
    (0x400, 0x9000001A, True, False),          # cloud files placeholder (OneDrive)
    (0x400, 0x9000601A, True, False),          # cloud files family (M226(3))
    (0x400 | 0x400000, 0x9000F01A, True, True),  # online only
    (0x400, 0xA0000003, False, False),         # junction / mount point
    (0x400, 0xA000000C, False, False),         # symlink
    (0x400, 0x8000001B, False, False),         # app exec link
    (0x400, 0x9000001B, False, False),         # unknown tag
    (0x2, 0, False, False),                    # hidden
    (0x4, 0, False, False),                    # system
])
def test_reparse_and_attribute_rules(tree, attrs, tag, allowed, online):
    e = tree.guard._entry(fake_entry("f.jpg", attrs, tag), "/x")
    assert e.allowed is allowed
    assert e.online_only is online


def test_lone_surrogate_and_trailing_dot_entries_omitted(tree):
    for n in ("bad.", "bad ", "\udcff.jpg", "con.txt", "NUL"):
        assert tree.guard._entry(fake_entry(n), "/x").allowed is False


# -- §8.2.6 containment (M226(2), M250(2)) ---------------------------------------------------------------------
def test_inside_uses_commonpath(tmp_path):
    root = str(tmp_path / "root")
    assert fsguard.inside(root, root)
    assert fsguard.inside(os.path.join(root, "a", "b"), root)
    assert not fsguard.inside(root + "x", root)                     # startswith would say yes
    assert not fsguard.inside(str(tmp_path), root)
    assert not fsguard.inside("relative", root)                     # commonpath ValueError → outside


@pytest.mark.skipif(not IS_WIN, reason="drive letters")
def test_inside_other_drive_is_outside():
    assert not fsguard.inside("D:\\x", "C:\\")
    assert fsguard.inside("c:\\Users\\x", "C:\\")


def test_realpath_escape_refused(tree, monkeypatch):
    real = fsguard._real
    target = os.path.realpath(str(tree.root / "zeta.txt"))
    monkeypatch.setattr(fsguard, "_real",
                        lambda p: os.path.realpath(str(tree.outside / "secret.txt")) if real(p) == target else real(p))
    assert status_of(lambda: tree.guard.resolve("T", ["zeta.txt"])) == (404, "not_found")
    assert status_of(lambda: tree.guard.resolve("T", ["Alpha.txt"])) == (200, "ok")


# -- M221: listed but can't be opened → 403 no_access ------------------------------------------------------------
def test_no_access_folder(tree, monkeypatch):
    locked = os.path.realpath(str(tree.root / "Docs"))
    scandir = os.scandir

    def fake(p):
        if os.path.normcase(str(p)) == os.path.normcase(locked):
            raise PermissionError(13, "denied")
        return scandir(p)
    monkeypatch.setattr(fsguard.os, "scandir", fake)
    assert status_of(lambda: tree.guard.listing("T", ["Docs"])) == (403, "no_access")
    assert status_of(lambda: tree.guard.resolve("T", ["Docs", "notes.txt"])) == (403, "no_access")
    assert status_of(lambda: tree.guard.resolve("T", ["Docs"])) == (200, "ok")      # listed: resolvable
    assert status_of(lambda: tree.guard.listing("T", ["NotThere"])) == (404, "not_found")
    assert fsguard.MSG_NO_ACCESS == "Windows doesn't let Ferry open this folder"


@pytest.mark.skipif(not IS_WIN, reason="Windows ACL (M221 on the Windows runner)")
def test_no_access_real_acl(tree):
    d = tree.root / "Docs"
    user = os.environ.get("USERNAME") or os.getlogin()
    r = subprocess.run(["icacls", str(d), "/deny", "%s:(RD)" % user], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    assert r.returncode == 0, r.stdout
    try:
        assert status_of(lambda: tree.guard.listing("T", ["Docs"])) == (403, "no_access")
    finally:
        subprocess.run(["icacls", str(d), "/remove:d", user], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


@pytest.mark.skipif(IS_WIN or not hasattr(os, "geteuid") or os.geteuid() == 0, reason="needs a non-root POSIX user")
def test_no_access_real_chmod(tree):
    d = tree.root / "Docs"
    os.chmod(str(d), 0)
    try:
        assert status_of(lambda: tree.guard.listing("T", ["Docs"])) == (403, "no_access")
    finally:
        os.chmod(str(d), 0o755)


# -- Windows: the real system folders on C: ----------------------------------------------------------------------
@pytest.mark.skipif(not IS_WIN, reason="real Windows folders")
def test_windows_system_folders_blocked():
    table = fsguard.RootsTable(lambda: [fsguard.Root("C", "Local Disk (C:)", "drive", "C:\\")])
    g = fsguard.FsGuard(table, fsguard.default_blocked())
    names = {e["name"].lower() for e in g.listing("C", [])["entries"]}
    for n in ("windows", "program files", "program files (x86)", "programdata", "$recycle.bin",
              "system volume information", "recovery", "perflogs", "pagefile.sys", "documents and settings"):
        assert n not in names, n
    assert "users" in names
    for n in ("Windows", "Program Files", "Program Files (x86)", "ProgramData", "$Recycle.Bin"):
        assert status_of(lambda: g.resolve("C", [n])) in ((404, "not_found"), (400, "bad_name")), n
    me = os.path.basename(os.environ["USERPROFILE"])
    assert status_of(lambda: g.resolve("C", ["Users", me])) == (200, "ok")
    assert status_of(lambda: g.resolve("C", ["Users", me, "AppData"])) == (404, "not_found")


@pytest.mark.skipif(not IS_WIN, reason="Windows drive table")
def test_real_drive_table_has_system_drive():
    drives = fsguard.win_drives()
    sysdrive = os.environ.get("SystemDrive", "C:")[0].upper()
    assert any(d.id == sysdrive and d.kind == "drive" and d.label.endswith("(%s:)" % sysdrive) for d in drives)


# -- roots table ------------------------------------------------------------------------------------------------
def test_build_roots_off_windows(tmp_path):
    (tmp_path / "in").mkdir()
    (tmp_path / "out").mkdir()
    (tmp_path / "t").mkdir()
    r = fsguard.build_roots(str(tmp_path / "in"), str(tmp_path / "out"), is_win=False)
    assert [(x.id, x.label, x.kind) for x in r] == [("inbox", "Ferry inbox", "inbox"),
                                                    ("outbox", "Ferry outbox", "outbox")]
    r = fsguard.build_roots(str(tmp_path / "in"), str(tmp_path / "out"), is_win=False, test_root=str(tmp_path / "t"))
    assert r[-1].id == "T" and r[-1].kind == "drive" and r[-1].path == os.path.realpath(str(tmp_path / "t"))


def test_build_roots_windows_order(tmp_path):
    for d in ("desk", "dl", "pics", "docs", "in", "out"):
        (tmp_path / d).mkdir()
    paths = {fsguard.FOLDERID["desktop"]: "desk", fsguard.FOLDERID["downloads"]: "dl",
             fsguard.FOLDERID["pictures"]: "pics", fsguard.FOLDERID["documents"]: "docs",
             fsguard.FOLDERID["videos"]: "missing"}
    r = fsguard.build_roots(str(tmp_path / "in"), str(tmp_path / "out"), is_win=True,
                            known=lambda g: str(tmp_path / paths[g]),
                            drives=lambda: [fsguard.Root("C", "Local Disk (C:)", "drive", "C:\\")])
    assert [x.id for x in r] == ["desktop", "downloads", "pictures", "documents", "inbox", "outbox", "C"]
    assert [x.label for x in r][:4] == ["Desktop", "Downloads", "Pictures", "Documents"]


def test_win_drives_filter():
    class K:
        types = {"C": 3, "D": 5, "E": 2, "F": 2, "Z": 4}

        def GetLogicalDrives(self):
            return sum(1 << (ord(c) - 65) for c in self.types)

        def GetDriveTypeW(self, root):
            return self.types[root.value[0]]

        def GetVolumeInformationW(self, root, buf, n, *a):
            letter = root.value[0]
            if letter == "E":
                return 0                                   # empty card reader
            buf.value = {"F": "STICK"}.get(letter, "")
            return 1

    r = fsguard.win_drives(SimpleNamespace(kernel32=K()))
    assert [(d.id, d.label) for d in r] == [("C", "Local Disk (C:)"), ("F", "STICK (F:)")]


def test_roots_table_ttl_and_on_demand(tmp_path):
    t = [0.0]
    calls = []
    extra = []

    def build():
        calls.append(1)
        return [fsguard.Root("inbox", "Ferry inbox", "inbox", str(tmp_path))] + extra
    table = fsguard.RootsTable(build, clock=lambda: t[0])
    assert [r.id for r in table.all()] == ["inbox"]
    table.all()
    assert len(calls) == 1
    t[0] = 31
    table.all()
    assert len(calls) == 2
    extra.append(fsguard.Root("E", "USB (E:)", "drive", str(tmp_path)))
    assert table.get("E").id == "E"                       # unknown id → one rebuild (a new stick)
    assert len(calls) == 3
    with pytest.raises(FsError) as e:
        table.get("Q")
    assert e.value.status == 404 and e.value.reason == "no_such_root"


# -- M212 cache --------------------------------------------------------------------------------------------------
def test_cache_hits_and_refreshes(tmp_path):
    root, _ = make_tree(tmp_path)
    t = [100.0]
    g = guard_for(tmp_path, root, clock=lambda: t[0])
    g.resolve("T", ["Docs", "notes.txt"])
    n = g.scans
    for _ in range(5):
        g.resolve("T", ["Docs", "notes.txt"])
    assert g.scans == n                                    # cached
    (root / "Docs" / "new.txt").write_bytes(b"n")
    assert g.resolve("T", ["Docs", "new.txt"])             # not in the cached set → one fresh scan
    assert g.scans > n
    n = g.scans
    t[0] += 11                                             # older than 10 s → fresh scan
    g.resolve("T", ["Docs", "notes.txt"])
    assert g.scans > n


def test_cache_sees_removed_file(tmp_path):
    root, _ = make_tree(tmp_path)
    g = guard_for(tmp_path, root)
    g.resolve("T", ["Docs", "notes.txt"])
    os.remove(str(root / "Docs" / "notes.txt"))
    st = os.stat(str(root / "Docs"))
    os.utime(str(root / "Docs"), ns=(st.st_atime_ns, st.st_mtime_ns + 5_000_000_000))   # mtime changes
    assert status_of(lambda: g.resolve("T", ["Docs", "notes.txt"])) == (404, "not_found")


def test_cache_is_bounded(tmp_path):
    base = tmp_path / "many"
    for i in range(fsguard.CACHE_FOLDERS + 20):
        (base / ("d%03d" % i)).mkdir(parents=True)
    table = fsguard.RootsTable(lambda: [fsguard.Root("T", "T", "drive", os.path.realpath(str(base)))])
    g = fsguard.FsGuard(table, [])
    for i in range(fsguard.CACHE_FOLDERS + 20):
        g.listing("T", ["d%03d" % i])
    assert len(g._cache) <= fsguard.CACHE_FOLDERS


# -- listing ----------------------------------------------------------------------------------------------------
def test_listing_order_kinds_and_paging(tree):
    res = tree.guard.listing("T", [])
    names = [e["name"] for e in res["entries"]]
    assert names == ["Docs", "Photos", "Users", "Alpha.txt", "zeta.txt"]
    assert res["path"] == ["T:"] and res["total"] == 5
    docs = tree.guard.listing("T", ["Docs"])
    assert {e["name"]: e["kind"] for e in docs["entries"]} == {
        "book.epub": "book", "notes.txt": "text", "Ferry.apk": "apk", "paper.pdf": "pdf", "other.bin": "other"}
    assert docs["path"] == ["T:", "Docs"]
    ph = tree.guard.listing("T", ["Photos"])
    assert [(e["name"], e["kind"]) for e in ph["entries"]] == [("2024", "folder"), ("b.mp4", "video")]
    e = tree.guard.listing("T", ["Photos", "2024"])["entries"][0]
    assert e["kind"] == "photo" and e["size"] == 11 and e["thumb"] is True and e["online_only"] is False   # Ph25b: JPEG
    p2 = tree.guard.listing("T", [], offset=1, limit=2)
    assert [x["name"] for x in p2["entries"]] == ["Photos", "Users"] and p2["total"] == 5
    assert len(tree.guard.listing("T", [], limit=10 ** 6)["entries"]) == 5


def test_listing_by_date(tree):
    d = tree.root / "Docs"
    for i, n in enumerate(["paper.pdf", "notes.txt", "book.epub", "Ferry.apk", "other.bin"]):
        os.utime(str(d / n), (1_600_000_000 + i * 100, 1_600_000_000 + i * 100))
    res = tree.guard.listing("T", ["Docs"], sort="date")
    assert [e["name"] for e in res["entries"]] == ["other.bin", "Ferry.apk", "book.epub", "notes.txt", "paper.pdf"]


def test_listing_a_file_is_not_found(tree):
    assert status_of(lambda: tree.guard.listing("T", ["zeta.txt"])) == (404, "not_found")


def test_link_root_label(tree):
    res = tree.guard.listing("inbox", [])
    assert res["path"] == ["Ferry inbox"]


def test_entry_kind_matches_ferry_file_kind():
    import ferry
    groups = {"image": "photo", "video": "video", "video_playable": "video", "pdf": "pdf", "text": "text",
              "apk": "apk"}
    for ext in sorted(ferry.IMAGE_EXT | ferry.VIDEO_EXT | {".pdf", ".txt", ".apk"}):
        assert fsguard.entry_kind("a" + ext) == groups[ferry.file_kind("a" + ext)], ext
    assert fsguard.entry_kind("b.EPUB") == "book" and fsguard.entry_kind("c.docx") == "other"
