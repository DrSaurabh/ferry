"""2.3 Ph42 (D1, D2; design 6; rule 0, clause 10): GET fs/shortcut. A shortcut leads only where its reader could go by
himself; each reason once; nothing outside the known drives is ever looked at (counted)."""
import builtins
import os
import shutil
import tempfile
import threading

import pytest

import fsguard
import lnk
from fs_tree import IS_WIN, guard_for, make_tree
from lnk_maker import env_block, link_info, local, make
from lnk_windows import make_shortcuts
from test_fs_api import url
from test_lnk import damaged

HIDDEN = "Hidden" if IS_WIN else ".hidden"


@pytest.fixture
def fs(srv, tmp_path):
    root, outside = make_tree(tmp_path / "t")
    srv.app.fsguard = guard_for(tmp_path / "t", root)
    srv.root, srv.outside = root, outside
    return srv


def ask(fs, data, name="x.lnk"):
    (fs.root / name).write_bytes(data)
    return fs.json("GET", url("shortcut", parts=[name]))


def reason(fs, data):
    st, j = ask(fs, data)
    assert st == 409 and j["result"] == "error" and j["message"], j
    return j["reason"]


class Seen:
    """Every path that os, os.path and open are asked about while it is on, by this thread or by all of them (a request
    is answered in another one; other tests' servers may still look at their own folders)."""

    def __init__(self, monkeypatch, all_threads=False):
        self.paths, self.me = [], None if all_threads else threading.get_ident()
        for mod, names in ((os, ("stat", "lstat", "scandir", "listdir", "open", "readlink", "access")),
                           (os.path, ("realpath", "exists", "isdir", "isfile", "islink")), (builtins, ("open",))):
            for n in names:
                monkeypatch.setattr(mod, n, self.watch(getattr(mod, n)))

    def watch(self, real):
        def call(path, *a, **kw):
            if self.me in (None, threading.get_ident()):
                self.paths.append(path)
            return real(path, *a, **kw)
        return call

    def outside(self, root):
        """Neither in the tree nor one of the folders above it (realpath looks at those)."""
        root = os.path.normcase(os.path.realpath(str(root)))
        return [p for p in self.paths if isinstance(p, str) and not fsguard.inside(p, root) and not fsguard.inside(root, p)]


def fixed_table(g):
    """The table of places as it is now: looking for a new USB stick (an unknown letter) asks Windows for its drives and
    folders, never for the target; without that every call counted here is for the target."""
    now = g.roots.all()
    g.roots = fsguard.RootsTable(lambda: now)


# ------------------------------------------------------------------------------------------------- followed

def test_file_folder_and_drive(fs):
    st, j = ask(fs, local("T:\\Docs\\notes.txt"))
    assert (st, j) == (200, {"target": {"root": "T", "parts": ["Docs", "notes.txt"], "kind": "text", "name": "notes.txt"}})
    for t in ("T:\\Photos\\2024", "T:\\Photos\\2024\\"):
        assert ask(fs, local(t))[1]["target"] == {"root": "T", "parts": ["Photos", "2024"], "kind": "folder", "name": "2024"}
    assert ask(fs, local("T:\\"))[1]["target"] == {"root": "T", "parts": [], "kind": "folder", "name": "T:"}
    # what the app does next: the normal calls, with every rule
    assert fs.json("GET", url("list", parts=["Photos", "2024"]))[0] == 200
    assert fs.req("GET", url("file", parts=["Docs", "notes.txt"]))[1] == b"hello notes\n"


def test_case_is_ignored_and_the_listed_name_is_given(fs):
    assert ask(fs, local("t:\\DOCS\\Notes.TXT"))[1]["target"]["parts"] == ["Docs", "notes.txt"]


@pytest.mark.skipif(IS_WIN, reason="Windows can't have two such names in one folder")
def test_two_names_that_differ_in_case_only(fs):
    (fs.root / "Docs" / "NOTES.txt").write_bytes(b"other")
    assert ask(fs, local("T:\\Docs\\NOTES.txt"))[1]["target"]["parts"] == ["Docs", "NOTES.txt"]      # exact wins
    assert reason(fs, local("T:\\Docs\\Notes.txt")) == "unreadable"                                  # never guessed


def test_from_the_environment(fs, monkeypatch):
    monkeypatch.setenv("USERPROFILE", "T:\\Users\\bob")
    assert ask(fs, make(env=env_block("%USERPROFILE%\\Pictures")))[1]["target"]["parts"] == ["Users", "bob", "Pictures"]


# ------------------------------------------------------------------------------------------------- one per reason

def test_program(fs, monkeypatch):
    (fs.root / "Docs" / "setup.exe").write_bytes(b"MZ")
    for n in ("setup.exe", "Setup.EXE", "missing.bat", "a.lnk.cmd"):
        assert reason(fs, local("T:\\Docs\\" + n)) == "program"
    assert reason(fs, local("T:\\Blocked\\inner\\app.exe")) == "program"          # judged before the walk
    assert reason(fs, local("Q:\\tool.ps1")) == "program"


def test_a_folder_named_like_an_ending_is_no_program(fs):
    """CO307: only what stands after a dot is an ending."""
    for n in ("py", "reg", "com", "lnk", "url"):
        (fs.root / "Photos" / n).mkdir()
        st, j = ask(fs, local("T:\\Photos\\" + n))
        assert (st, j["target"]["parts"], j["target"]["kind"]) == (200, ["Photos", n], "folder"), j


def test_no_other_letter_turns_into_a_program(fs):
    """Letters that only some ways of ignoring case take for s or k: the ending was judged, so the match must be the same."""
    (fs.root / "Docs" / "x.scr").write_bytes(b"MZ")
    assert reason(fs, local("T:\\Docs\\x.?cr", wide="T:\\Docs\\x.\u017fcr")) == "missing"
    assert reason(fs, local("T:\\Docs\\x.ln?", wide="T:\\Docs\\x.ln\u212a")) == "chain"


def test_network(fs):
    for data in (local("\\\\server\\share\\a.txt"), make(link_info(None, "a.txt", net="\\\\server\\share")),
                 local("Z:\\a.txt", drive_type=4), make(env=env_block("\\\\server\\share\\a.exe"))):
        assert reason(fs, data) == "network"


def test_no_drive(fs):
    st, j = ask(fs, local("e:\\Photos"))
    assert st == 409 and j["reason"] == "no_drive" and j["drive"] == "E"
    assert j["message"] == "This shortcut points to drive E:, which isn't connected now."


def test_drive_pulled_out_since_the_table_was_made(fs, tmp_path):
    (fs.inbox / "x.lnk").write_bytes(local("U:\\Docs\\notes.txt"))
    gone = fsguard.Root("U", "USB (U:)", "drive", str(tmp_path / "gone"))
    fs.app.fsguard.roots = fsguard.RootsTable(
        lambda: [fsguard.Root("inbox", "Ferry inbox", "inbox", os.path.realpath(str(fs.inbox))), gone])
    st, j = fs.json("GET", url("shortcut", root="inbox", parts=["x.lnk"]))
    assert st == 409 and (j["reason"], j["drive"]) == ("no_drive", "U")


def test_missing(fs):
    for t in ("T:\\Docs\\gone.txt", "T:\\Gone\\a.txt", "T:\\Docs\\notes.txt\\x"):
        assert reason(fs, local(t)) == "missing"


def test_closed(fs):
    names = ["Blocked", "blocked", "BLOCKED\\inner", "Blocked\\inner\\x.txt", "Users\\bob\\AppData", "users\\BOB\\appdata\\x.txt",
             "Users\\bob\\.ssh\\id", "$Recycle.Bin", "System Volume Information", "recovery", "desktop.ini", "THUMBS.DB",
             "~$draft.docx", HIDDEN, HIDDEN + "\\h.txt", ("hiddenfile.txt" if IS_WIN else ".hiddenfile.txt")]
    names += [n for n in ("link_out", "link_out\\secret.txt", "link_in\\b.mp4", "link_file.txt", "junction_out\\secret.txt")
              if os.path.lexists(str(fs.root / n.split("\\")[0]))]
    for n in names:
        assert reason(fs, local("T:\\" + n)) == "closed", n


def test_closed_when_windows_does_not_let_ferry_in(fs, monkeypatch):
    real = os.scandir

    def scandir(p):
        if str(p).endswith("Docs"):
            raise PermissionError(13, "no")
        return real(p)
    monkeypatch.setattr(os, "scandir", scandir)
    assert reason(fs, local("T:\\Docs\\notes.txt")) == "closed"


def test_web_is_never_opened(fs, monkeypatch):
    seen = Seen(monkeypatch, all_threads=True)
    for n in ("page.url", "Other.URL"):
        (fs.root / n).write_bytes(b"[InternetShortcut]\r\nURL=file:///T:/Docs/notes.txt\r\n")
        seen.paths.clear()
        st, j = fs.json("GET", url("shortcut", parts=[n]))
        assert st == 409 and j["reason"] == "web"
        opened = [p for p in seen.paths if isinstance(p, str) and p.lower().endswith(".url")]
        assert all(p in (str(fs.root / n), os.path.realpath(str(fs.root / n))) for p in opened)
        assert open_calls(monkeypatch, fs, n) == 0
    assert reason(fs, local("T:\\page.url")) == "web"


def open_calls(monkeypatch, fs, name):
    """How often the file is opened (not only looked at) for one request."""
    n = []
    with monkeypatch.context() as m:
        for mod in (builtins, os):
            real = mod.open
            m.setattr(mod, "open", lambda p, *a, _r=real, **kw: (n.append(p) if str(p).endswith(name) else None, _r(p, *a, **kw))[1])
        fs.json("GET", url("shortcut", parts=[name]))
    return len(n)


def test_chain(fs, monkeypatch):
    (fs.root / "two.lnk").write_bytes(local("T:\\Docs\\notes.txt"))
    assert reason(fs, local("T:\\two.lnk")) == reason(fs, local("T:\\TWO.LNK")) == "chain"
    (fs.root / "one.lnk").write_bytes(local("T:\\two.lnk"))
    assert open_calls(monkeypatch, fs, "one.lnk") == 1 and open_calls(monkeypatch, fs, "two.lnk") == 1      # the counter counts
    seen = Seen(monkeypatch, all_threads=True)
    assert fs.json("GET", url("shortcut", parts=["one.lnk"]))[1]["reason"] == "chain"
    assert not [p for p in seen.paths if isinstance(p, str) and p.endswith("two.lnk")]


def test_windows_item_and_unreadable(fs):
    assert reason(fs, make(id_list=b"\x14\0" + b"\x2e" * 18)) == "windows_item"
    bad = ["T:\\Docs\\..\\..\\secret.txt", "T:\\Docs\\.\\notes.txt", "T:\\Docs\\notes.txt:stream", "T:\\Docs\\notes.txt::$DATA",
           "T:/Docs/notes.txt", "T:\\Docs/notes.txt", "T:Docs\\notes.txt", "T:", "\\Docs\\notes.txt", "Docs\\notes.txt",
           "\\\\?\\T:\\Docs\\notes.txt", "\\\\.\\PhysicalDrive0", "//server/share", "T:\\Docs\\\\notes.txt", "T:\\Docs\\notes.txt.",
           "T:\\Docs \\notes.txt", "T:\\Docs\\NUL", "T:\\COM1.txt", "T:\\Docs\\a\tb", "T:\\" + "a\\" * 70 + "b", "T:\\" + "a" * 256,
           "http://example.org/", "file:///T:/Docs/notes.txt", "::{20D04FE0-3AEA-1069-A2D8-08002B30309D}"]
    for t in bad:
        assert reason(fs, local(t)) == "unreadable", t
    assert reason(fs, b"L\0\0\0 fake shortcut") == "unreadable"
    assert reason(fs, b"") == "unreadable"


def test_big_file_is_not_read(fs, monkeypatch):
    (fs.root / "big.lnk").write_bytes(local("T:\\Docs") + bytes(lnk.MAX_BYTES))
    assert open_calls(monkeypatch, fs, "big.lnk") == 0
    assert fs.json("GET", url("shortcut", parts=["big.lnk"]))[1]["reason"] == "unreadable"


# ------------------------------------------------------------------------------------------------- the shortcut itself

def test_the_shortcut_must_be_reachable_itself(fs):
    """Step 1: the same answers as every other call; what isn't a shortcut is "not there"."""
    good = local("T:\\Docs\\notes.txt")
    for d in ("Blocked/inner", "Users/bob/AppData", HIDDEN):
        (fs.root / d / "x.lnk").write_bytes(good)
        assert fs.json("GET", url("shortcut", parts=d.split("/") + ["x.lnk"]))[1]["reason"] == "not_found"
    (fs.root / "Folder.lnk").mkdir()
    for p in (["Docs", "notes.txt"], ["Folder.lnk"], ["gone.lnk"], ["Docs"], []):
        st, j = fs.json("GET", url("shortcut", parts=p))
        assert st == 404 and j["reason"] == "not_found", p
    assert fs.json("GET", url("shortcut", root="Q", parts=["x.lnk"]))[1]["reason"] == "no_such_root"
    assert fs.json("GET", url("shortcut", parts=["..", "x.lnk"]))[1]["reason"] == "bad_name"
    assert fs.req("POST", url("shortcut", parts=["x.lnk"]), body=b"")[0].status in (404, 405)


def test_in_lists_and_search(fs):
    (fs.root / "To notes.lnk").write_bytes(b"x")
    (fs.root / "Page.URL").write_bytes(b"x")
    rows = {e["name"]: e for e in fs.json("GET", url("list"))[1]["entries"]}
    for n in ("To notes.lnk", "Page.URL"):
        assert rows[n]["kind"] == "shortcut" and rows[n]["thumb"] is False
        assert set(rows[n]) == set(rows["Alpha.txt"])                             # nothing new for a 2.2 app but the word
    hits = fs.json("GET", url("search", q="to notes"))[1]["results"]
    assert [h["kind"] for h in hits] == ["shortcut"]
    assert fs.req("GET", url("file", parts=["To notes.lnk"]))[1] == b"x"          # 2.2: Save to phone still works


def test_capability(fs):
    assert "shortcuts" in fs.json("GET", "/api/v1/info")[1]["capabilities"]


def test_log_has_the_result_and_never_the_target(fs):
    ask(fs, local("T:\\Docs\\notes.txt"))
    ask(fs, local("Q:\\Private\\letter.txt"))
    fs.json("GET", url("shortcut", parts=["gone.lnk"]))
    log = "\n".join(fs.log_lines())
    for r in ("ok", "no_drive", "not_found"):
        assert "shortcut result=" + r in log
    assert "Private" not in log and "letter" not in log and "notes.txt" not in log


# ------------------------------------------------------------------------------------------------- nothing outside

@pytest.mark.parametrize("target", ["E:\\Photos\\a.jpg", "Z:\\a", "\\\\server\\share\\a.txt", "\\\\?\\UNC\\server\\a", "\\\\.\\pipe\\x",
                                    "//server/share", "T:\\..\\secret.txt", "T:\\Docs\\x.exe"])
def test_no_disk_call_for_the_target(fs, monkeypatch, target):
    fixed_table(fs.app.fsguard)
    seen = Seen(monkeypatch)
    with pytest.raises(fsguard.FsError):
        fs.app.fsguard._follow_text(target)
    assert seen.paths == []


def test_damaged_shortcuts_never_look_outside(fs, monkeypatch):
    """The texts of 20,000 damaged files go through the guard: an answer inside the tree or a reason."""
    texts, n = set(), 0
    for data in damaged():
        n += 1
        if n > 20000:
            break
        try:
            texts.add(lnk.target(data, {"USERPROFILE": "T:\\Users\\bob"}, lambda b: b.decode("cp1252")))
        except lnk.LnkError:
            pass
    assert len(texts) > 100
    g = fs.app.fsguard
    fixed_table(g)
    seen = Seen(monkeypatch)
    ok = 0
    for t in texts:
        try:
            ok += os.path.normcase(g.resolve("T", g._follow_text(t)["parts"])).startswith(
                os.path.normcase(os.path.realpath(str(fs.root))))
        except fsguard.FsError as e:
            assert e.status == 409 and e.reason in fsguard.SHORTCUT_MESSAGES
    assert ok and seen.paths and seen.outside(fs.root) == []


# ------------------------------------------------------------------------------------------------- made by Windows

@pytest.mark.skipif(not IS_WIN, reason="WScript.Shell")
def test_shortcuts_made_by_windows(tmp_path):
    """Real drives, real blocked folders: the table and the rules of the installed program."""
    top = tempfile.mkdtemp(prefix="ferry-lnk-", dir=os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
    try:
        places = lambda: fsguard.build_roots(str(tmp_path), str(tmp_path), is_win=True)      # noqa: E731
        g = fsguard.FsGuard(fsguard.RootsTable(places), fsguard.default_blocked())
        letter, rest = os.path.splitdrive(os.path.realpath(top))
        base = rest.strip("\\").split("\\")
        os.mkdir(os.path.join(top, "Sub"))
        for n in ("notes.txt", "Été.txt", "नमस्ते.txt", "gone.txt"):
            with open(os.path.join(top, n), "wb") as f:
                f.write(b"hello")
        windir = os.environ["SystemRoot"]
        want = {"sub": (os.path.join(top, "Sub"), ["Sub"]), "file": (os.path.join(top, "NOTES.TXT"), ["notes.txt"]),
                "accent": (os.path.join(top, "Été.txt"), ["Été.txt"]), "hindi": (os.path.join(top, "नमस्ते.txt"), ["नमस्ते.txt"]),
                "gone": (os.path.join(top, "gone.txt"), "missing"), "program": (os.path.join(windir, "notepad.exe"), "program"),
                "windows": (os.path.join(windir, "Fonts"), "closed"), "appdata": (os.environ["LOCALAPPDATA"], "closed"),
                "share": ("\\\\localhost\\C$\\Windows", ("network", "windows_item"))}
        make_shortcuts([(os.path.join(top, n + ".lnk"), t) for n, (t, _w) in want.items()], tmp_path)
        os.remove(os.path.join(top, "gone.txt"))
        for n, (_t, w) in want.items():
            try:
                got = g.follow(letter[0], base + [n + ".lnk"])
                assert got["root"] == letter[0] and got["parts"] == base + (w if isinstance(w, list) else ["?"]), n
                assert g.resolve(got["root"], got["parts"])
            except fsguard.FsError as e:
                assert not isinstance(w, list) and e.reason in (w if isinstance(w, tuple) else (w,)), (n, e.reason)
    finally:
        shutil.rmtree(top, ignore_errors=True)
