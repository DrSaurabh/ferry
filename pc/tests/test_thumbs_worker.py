"""2.2 Ph33 (design §8.4 (2)-(3), M205, M239; rule 0): the Windows shell thumbnail worker and its manager.

A FAKE worker (a real child process running thumbs.worker_main with a scripted thumbnail function) proves the
manager's safety on every OS: a hang is killed after the item timeout, a crash is restarted on the next item, the
worker exits after the idle time, the queue drops the oldest, repeated failures switch it off, and the worker is
never asked for programs, shortcuts or documents. The real COM part is only exercised by the non-gating
Windows-runner smoke step in pc.yml (tools/thumbs_smoke.py)."""
import ast
import io
import json
import os
import struct
import sys
import threading
import time
import zlib

import pytest

import fsapi
import fsguard
import thumbs
from fs_tree import guard_for, make_tree
from helpers import ROOT

FAKE = r'''
import os, sys, time
sys.path.insert(0, %(root)r)
import thumbs
LOG = sys.argv[1]

def fake(path, size):
    with open(LOG, "a", encoding="utf-8") as f:
        f.write(os.path.basename(path) + "\n")
    name = os.path.basename(path)
    if "hang" in name:
        time.sleep(120)
    if "crash" in name:
        os._exit(3)
    if "nothumb" in name:
        raise OSError("no thumbnail")
    if "slow" in name:
        time.sleep(0.4)
    return thumbs.png_from_bgra(2, 2, b"\x10\x20\x30\xff" * 4)

sys.exit(thumbs.worker_main(thumbnail=fake))
'''


@pytest.fixture
def fake(tmp_path):
    script = tmp_path / "fake_worker.py"
    script.write_text(FAKE % {"root": ROOT}, encoding="utf-8")
    log = tmp_path / "fake-calls.txt"
    made = []

    def make(**kw):
        kw.setdefault("timeout_s", 5.0)
        st = thumbs.ShellThumbs([sys.executable, "-I", str(script), str(log)], **kw)
        made.append(st)
        return st
    make.log = log
    make.calls = lambda: log.read_text(encoding="utf-8").split() if log.exists() else []
    yield make
    for st in made:
        st.stop()


def media(tmp_path, *names):
    d = tmp_path / "media"
    d.mkdir(exist_ok=True)
    for n in names:
        (d / n).write_bytes(b"not really a picture")
    return {n: str(d / n) for n in names}


def unpng(data):
    """(w, h, colour type, raw pixel rows without filter bytes) of a PNG written by png_from_bgra."""
    assert data[:8] == thumbs.PNG_SIG
    i, idat, ihdr = 8, b"", None
    while i < len(data):
        n, kind = struct.unpack(">I4s", data[i:i + 8])
        body = data[i + 8:i + 8 + n]
        assert struct.unpack(">I", data[i + 8 + n:i + 12 + n])[0] == zlib.crc32(kind + body) & 0xFFFFFFFF
        if kind == b"IHDR":
            ihdr = struct.unpack(">IIBBBBB", body)
        elif kind == b"IDAT":
            idat += body
        i += 12 + n
    w, h, _bits, ctype = ihdr[:4]
    raw = zlib.decompress(idat)
    stride = w * (3 if ctype == 2 else 4)
    rows = [raw[y * (stride + 1):(y + 1) * (stride + 1)] for y in range(h)]
    assert all(r[0] == 0 for r in rows)
    return w, h, ctype, b"".join(r[1:] for r in rows)


# -- PNG -----------------------------------------------------------------------------------------------------------

def test_png_opaque_and_zero_alpha_become_rgb():
    for a in (0, 255):
        w, h, ctype, px = unpng(thumbs.png_from_bgra(2, 1, bytes([1, 2, 3, a, 4, 5, 6, a])))
        assert (w, h, ctype, px) == (2, 1, 2, bytes([3, 2, 1, 6, 5, 4]))


def test_png_with_alpha_is_rgba():
    w, h, ctype, px = unpng(thumbs.png_from_bgra(1, 2, bytes([1, 2, 3, 0, 4, 5, 6, 128])))
    assert (w, h, ctype, px) == (1, 2, 6, bytes([3, 2, 1, 0, 6, 5, 4, 128]))
    assert thumbs.png_size(thumbs.png_from_bgra(3, 5, b"\x00" * 60)) == (3, 5)
    with pytest.raises(ValueError):
        thumbs.png_from_bgra(2, 2, b"\x00" * 15)


def test_extension_list_is_fsguards():
    assert thumbs.SHELL_THUMB_EXT == fsguard.SHELL_THUMB_EXT


# -- the worker loop (in memory) -----------------------------------------------------------------------------------

def run_worker(lines, fn):
    out = io.BytesIO()
    assert thumbs.worker_main(io.BytesIO(b"".join(lines)), out, thumbnail=fn) == 0     # EOF ends it
    return [json.loads(x) for x in out.getvalue().splitlines()]


def test_worker_refuses_anything_but_absolute_media_paths(tmp_path):
    asked = []
    fn = lambda p, s: asked.append(p) or thumbs.png_from_bgra(1, 1, b"\0\0\0\xff")    # noqa: E731
    good = str(tmp_path / "x.PNG")
    reqs = [{"id": 1, "path": good}] + [{"id": i + 2, "path": str(tmp_path / ("x" + e))}
                                        for i, e in enumerate([".lnk", ".url", ".scf", ".exe", ".pdf", ".docx"])]
    reqs += [{"id": 9, "path": "rel.jpg"}, {"id": 10, "path": str(tmp_path / "a\x00.jpg")}]
    replies = run_worker([json.dumps(r).encode() + b"\n" for r in reqs] + [b"garbage\n"], fn)
    assert asked == [good]
    assert [r["ok"] for r in replies] == [True] + [False] * 9
    assert replies[-1]["id"] is None


def test_worker_survives_a_failing_item():
    def fn(p, s):
        raise OSError("boom")
    line = json.dumps({"id": 1, "path": os.path.abspath("a.mp4")}).encode() + b"\n"
    replies = run_worker([line, line], fn)
    assert [(r["id"], r["ok"]) for r in replies] == [(1, False), (1, False)] and "boom" in replies[0]["why"]


# -- the cache ------------------------------------------------------------------------------------------------------

def test_cache_is_lru_by_size(tmp_path):
    png = thumbs.png_from_bgra(8, 8, os.urandom(256))
    c = thumbs.ThumbCache(str(tmp_path / "thumbs"), max_bytes=len(png) * 3, trim_to=len(png) * 2)
    for i, k in enumerate(("a", "b", "c")):
        c.put(k, png)
        os.utime(os.path.join(c.folder, c.name(k)), (1000 + i, 1000 + i))
    assert c.get("a") == png                     # a is now the most recently used
    c.put("d", png)                              # 4 > 3 -> trimmed to 2: b and c go
    assert [k for k in "abcd" if c.get(k)] == ["a", "d"]
    assert sorted(os.listdir(c.folder)) == sorted([c.name("a"), c.name("d")])
    (tmp_path / "thumbs" / c.name("x")).write_bytes(b"not a png")
    assert c.get("x") is None and c.get("missing") is None


def test_cache_folder_unwritable_is_ignored(tmp_path):
    (tmp_path / "file").write_bytes(b"")
    c = thumbs.ThumbCache(str(tmp_path / "file" / "thumbs"))
    c.put("k", thumbs.png_from_bgra(1, 1, b"\0\0\0\xff"))
    assert c.get("k") is None


# -- the manager with the fake worker ---------------------------------------------------------------------------------

def test_served_then_cached(fake, tmp_path):
    f = media(tmp_path, "a.png", "b.mp4")
    st = fake(cache=thumbs.ThumbCache(str(tmp_path / "cache")))
    png, result = st.get(f["a.png"], 256, "k-a")
    assert result == "shell" and thumbs.png_size(png) == (2, 2)
    assert st.get(f["a.png"], 256, "k-a") == (png, "cache")
    assert st.get(f["b.mp4"], 256, "k-b")[1] == "shell"
    assert st.starts == 1 and st.asked == 2 and fake.calls() == ["a.png", "b.mp4"]


def test_no_thumbnail_is_none_and_not_asked_again(fake, tmp_path):
    f = media(tmp_path, "nothumb.jpg")
    st = fake()
    assert st.get(f["nothumb.jpg"], 256, "k") == (None, "none")
    assert st.get(f["nothumb.jpg"], 256, "k") == (None, "none")
    assert st.asked == 1 and st.running()


def test_hang_is_killed_and_never_asked_again(fake, tmp_path):
    f = media(tmp_path, "ok.jpg", "hang.mp4", "next.png")
    st = fake(timeout_s=2.0)
    assert st.get(f["ok.jpg"], 256, "k-ok")[1] == "shell"               # warm: the worker is up
    proc = st._proc
    t0 = time.monotonic()
    assert st.get(f["hang.mp4"], 256, "k-hang") == (None, "timeout")
    assert time.monotonic() - t0 < 2.0 + 3.0
    assert proc.poll() is not None and not st.running()                  # killed
    assert st.get(f["hang.mp4"], 256, "k-hang") == (None, "bad")         # not asked again
    assert st.get(f["next.png"], 256, "k-next")[1] == "shell" and st.starts == 2
    assert fake.calls() == ["ok.jpg", "hang.mp4", "next.png"]


def test_crash_is_restarted_on_the_next_item(fake, tmp_path):
    f = media(tmp_path, "crash.heic", "after.webp")
    st = fake()
    assert st.get(f["crash.heic"], 256, "k-c") == (None, "crash")
    assert not st.running()
    assert st.get(f["crash.heic"], 256, "k-c") == (None, "bad")
    assert st.get(f["after.webp"], 256, "k-a")[1] == "shell" and st.starts == 2


def test_idle_exit_and_restart_on_demand(fake, tmp_path):
    f = media(tmp_path, "a.gif", "b.bmp")
    st = fake(idle_s=0.5)
    assert st.get(f["a.gif"], 256, "k-a")[1] == "shell"
    proc = st._proc
    deadline = time.monotonic() + 10
    while proc.poll() is None and time.monotonic() < deadline:
        time.sleep(0.1)
    assert proc.poll() is not None and not st.running()                  # M239: gone after the idle time
    assert st.get(f["b.bmp"], 256, "k-b")[1] == "shell" and st.starts == 2


def test_queue_drops_the_oldest(fake, tmp_path):
    names = ["slow%d.jpg" % i for i in range(6)]
    f = media(tmp_path, *names)
    st = fake(queue_max=2)
    results = {}

    def ask(n):
        results[n] = st.get(f[n], 256, n)[1]
    threads = []
    for n in names:
        t = threading.Thread(target=ask, args=(n,))
        t.start()
        threads.append(t)
        time.sleep(0.05)
    for t in threads:
        t.join(30)
    assert "busy" in results.values() and "shell" in results.values()
    assert set(results.values()) <= {"busy", "shell"}
    assert results[names[-1]] == "shell"                                 # the newest is never the one dropped


def test_too_many_failures_switch_it_off(fake, tmp_path):
    names = ["crash%d.mov" % i for i in range(thumbs.FAILS_MAX)] + ["fine.jpg"]
    f = media(tmp_path, *names)
    lines = []
    st = fake(log=lines.append)
    for n in names[:-1]:
        assert st.get(f[n], 256, n)[1] == "crash"
    assert st.get(f["fine.jpg"], 256, "fine") == (None, "off")
    assert "thumb ms=0 result=off" in lines and lines.count("thumb ms=0 result=crash") == thumbs.FAILS_MAX


def test_stop_kills_and_refuses(fake, tmp_path):
    f = media(tmp_path, "a.jpg")
    st = fake()
    st.get(f["a.jpg"], 256, "k")
    proc = st._proc
    st.stop()
    assert proc.poll() is not None and st.get(f["a.jpg"], 256, "k2") == (None, "off")


def test_start_failure_is_a_crash_not_an_exception(tmp_path):
    st = thumbs.ShellThumbs([str(tmp_path / "no-such-python")], timeout_s=1)
    try:
        assert st.get(str(tmp_path / "a.jpg"), 256, "k") == (None, "crash")
    finally:
        st.stop()


# -- through the server: media only (M205) ---------------------------------------------------------------------------

@pytest.fixture
def wsrv(srv, tmp_path, fake):
    root, _ = make_tree(tmp_path)
    pics = root / "Pics"
    pics.mkdir()
    for n in ("picture.png", "clip.mp4", "x.lnk", "x.url", "x.scf", "x.exe", "x.pdf", "x.docx", "photo.jpg.lnk",
              "notes.txt"):
        (pics / n).write_bytes(b"\x89PNG not really")
    srv.app.fsguard = guard_for(tmp_path, root)
    srv.app.thumbs = fake(cache=thumbs.ThumbCache(str(tmp_path / "cache")))
    return srv


def test_list_flags_with_the_worker(wsrv):
    st, j = wsrv.json("GET", "/api/v1/fs/list?root=T&p=Pics")
    flags = {e["name"]: e["thumb"] for e in j["entries"]}
    assert {n for n, v in flags.items() if v} == {"picture.png", "clip.mp4"}


@pytest.mark.parametrize("name", ["x.lnk", "x.url", "x.scf", "x.exe", "x.pdf", "x.docx", "photo.jpg.lnk", "notes.txt"])
def test_worker_never_called_for_non_media(wsrv, name, fake):
    st, j = wsrv.json("GET", "/api/v1/fs/thumb?root=T&p=Pics&p=%s" % name)
    assert st == 404 and j["reason"] == "not_found"
    assert wsrv.app.thumbs.starts == 0 and wsrv.app.thumbs.asked == 0 and fake.calls() == []


def test_online_only_never_reaches_the_worker():
    e = fsguard.Entry("a.mp4", "/x/a.mp4", False, 10, 0, True, True)
    assert fsguard.thumb_possible(e, True) is False
    assert fsguard.thumb_possible(e._replace(online_only=False), True) is True
    assert fsguard.thumb_possible(e._replace(online_only=False, name="a.exe"), True) is False


def test_png_served_through_the_route(wsrv, fake):
    r, d = wsrv.req("GET", "/api/v1/fs/thumb?root=T&p=Pics&p=clip.mp4&size=256")
    assert r.status == 200 and r.getheader("Content-Type") == "image/png" and thumbs.png_size(d) == (2, 2)
    assert fake.calls() == ["clip.mp4"]


# -- static safety checks ------------------------------------------------------------------------------------------

WRITERS = {"remove", "unlink", "rename", "replace", "rmdir", "rmtree", "makedirs", "mkdir", "utime", "write"}


def _calls(fn_node):
    for c in ast.walk(fn_node):
        if isinstance(c, ast.Call):
            f = c.func
            yield (f.attr if isinstance(f, ast.Attribute) else getattr(f, "id", "")), c


def test_only_the_cache_writes_files_and_only_the_manager_starts_processes():
    tree = ast.parse(open(os.path.join(ROOT, "thumbs.py"), encoding="utf-8").read())
    where = {}
    for top in tree.body:
        nodes = [top] if not isinstance(top, ast.ClassDef) else top.body
        for fn in nodes:
            if isinstance(fn, (ast.FunctionDef, ast.ClassDef)):
                owner = (top.name + "." if isinstance(top, ast.ClassDef) else "") + fn.name
                for name, call in _calls(fn):
                    where.setdefault(name, set()).add(owner)
    file_writes = set().union(*(where.get(n, set()) for n in WRITERS - {"write"}))
    assert file_writes <= {"ThumbCache.get", "ThumbCache.put", "ThumbCache._trim"}, file_writes
    assert where.get("write", set()) <= {"ThumbCache.put", "worker_main", "ShellThumbs._ask"}
    assert where.get("popen", set()) == {"ShellThumbs._start"}
    assert not {"startfile", "system", "Popen", "run", "call", "ShellExecuteW"} & set(where)


def test_server_side_reaches_the_worker_only_through_app_thumbs():
    for mod in ("fsapi.py", "fsguard.py"):
        src = open(os.path.join(ROOT, mod), encoding="utf-8").read()
        assert "import thumbs" not in src
    assert fsapi.shell_thumbs.__doc__
