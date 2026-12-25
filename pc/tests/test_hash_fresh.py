"""2.3 Ph38 (rule 0 clause 7, D§7): fs/hash?fresh=1 reads the file and not the memory; `loc` leads from an upload or a
check-batch to exactly that file. Both together are what the phone's delete check stands on."""
import hashlib
import json
import os
from urllib.parse import quote

import pytest

import ferry
import fsapi
from fs_tree import guard_for, make_tree
from helpers import upload


def sha(b):
    return hashlib.sha256(b).hexdigest()


@pytest.fixture
def fsrv(srv, tmp_path, monkeypatch):
    root, _ = make_tree(tmp_path)
    guard = guard_for(tmp_path, root)
    guard.system_drive = guard.home = None
    srv.app.fsguard = guard
    srv.root = root
    monkeypatch.setattr(fsapi, "_hashes", type(fsapi._hashes)())
    return srv


def ask(srv, loc, fresh=None):
    q = "root=%s" % quote(loc["root"]) + "".join("&p=" + quote(p, safe="") for p in loc["parts"])
    return srv.json("GET", "/api/v1/fs/hash?" + q + ("&fresh=" + fresh if fresh is not None else ""))


def swap_unseen(path, data):
    """Other bytes, same size and same date: only reading the file shows it."""
    st = os.stat(str(path))
    assert len(data) == st.st_size
    with open(str(path), "r+b") as f:
        f.write(data)
    os.utime(str(path), ns=(st.st_atime_ns, st.st_mtime_ns))
    assert os.stat(str(path)).st_mtime_ns == st.st_mtime_ns


def test_fresh_reads_the_file_and_then_remembers_it(fsrv):
    st, j = upload(fsrv, "photo.jpg", b"first!", mtime=1700000000000)
    loc = j["loc"]
    assert ask(fsrv, loc)[1]["sha256"] == sha(b"first!")
    swap_unseen(fsrv.inbox / "photo.jpg", b"second")
    assert ask(fsrv, loc)[1]["sha256"] == sha(b"first!")                    # remembered: why fresh=1 is needed
    assert ask(fsrv, loc, "0")[1]["sha256"] == sha(b"first!")
    st, j = ask(fsrv, loc, "1")
    assert st == 200 and j == {"sha256": sha(b"second"), "size": 6,
                               "mtime_ns": os.stat(str(fsrv.inbox / "photo.jpg")).st_mtime_ns}
    assert ask(fsrv, loc)[1]["sha256"] == sha(b"second")                    # and remembered from then on


def test_changed_moved_or_gone_is_noticed_without_fresh(fsrv):
    loc = upload(fsrv, "a.jpg", b"one", mtime=1700000000000)[1]["loc"]
    first = ask(fsrv, loc, "1")[1]
    (fsrv.inbox / "a.jpg").write_bytes(b"other bytes")
    assert ask(fsrv, loc)[1]["sha256"] == sha(b"other bytes") != first["sha256"]
    os.rename(str(fsrv.inbox / "a.jpg"), str(fsrv.inbox / "b.jpg"))
    assert ask(fsrv, loc)[0] == 404 == ask(fsrv, loc, "1")[0]


def test_a_file_written_to_while_it_is_read_is_not_remembered(fsrv, monkeypatch):
    loc = upload(fsrv, "a.jpg", b"one", mtime=1700000000000)[1]["loc"]
    real, calls = os.fstat, []

    def fstat(fd):
        st = real(fd)
        calls.append(fd)
        if len(calls) == 1:                                # after the first look, before the reading
            (fsrv.inbox / "a.jpg").write_bytes(b"longer than one")
        return st
    monkeypatch.setattr(fsapi.os, "fstat", fstat)
    ask(fsrv, loc)
    monkeypatch.setattr(fsapi.os, "fstat", real)
    assert calls and len(fsapi._hashes) == 0


def test_the_memory_drops_the_oldest_and_not_all(fsrv, monkeypatch):
    assert fsapi.HASH_MEMORY == 5000
    monkeypatch.setattr(fsapi, "HASH_MEMORY", 3)
    locs = [upload(fsrv, "%d.jpg" % i, b"%d" % i)[1]["loc"] for i in range(5)]
    for i in (0, 1, 2, 0, 3):                              # 0 was asked again, so 1 is the oldest
        ask(fsrv, locs[i])
    assert [os.path.basename(k[0]) for k in fsapi._hashes] == ["2.jpg", "0.jpg", "3.jpg"]


def test_loc_of_every_kind_of_answer(fsrv):
    a = upload(fsrv, "x.jpg", b"aaa", mtime=1700000000000)[1]
    b = upload(fsrv, "x.jpg", b"bbb", mtime=1700000000000)[1]
    c = upload(fsrv, "x.jpg", b"bbb", mtime=1700000000000)[1]
    assert [r["result"] for r in (a, b, c)] == ["saved", "renamed", "skipped"]
    assert a["loc"] == {"root": "inbox", "parts": ["x.jpg"]}
    assert b["loc"] == c["loc"] == {"root": "inbox", "parts": ["x (1).jpg"]}
    for r, data in ((a, b"aaa"), (b, b"bbb"), (c, b"bbb")):
        assert ask(fsrv, r["loc"], "1")[1]["sha256"] == sha(data)


def test_loc_in_a_chosen_folder_and_with_odd_names(fsrv):
    (fsrv.root / "Fotos & más").mkdir()
    q = "/api/v1/upload?name=%s&size=3&root=T&p=%s" % (quote("Käse #1 100%.jpg"), quote("Fotos & más"))
    st, j = fsrv.json("POST", q, b"abc", {"Content-Length": "3"})
    assert st == 200 and j["loc"] == {"root": "T", "parts": ["Fotos & más", "Käse #1 100%.jpg"]}
    assert ask(fsrv, j["loc"], "1")[1]["sha256"] == sha(b"abc")


def test_no_loc_when_the_file_cannot_be_asked_for(fsrv):
    st, j = upload(fsrv, "$x.jpg", b"abc")                                   # never listed, so fs/hash says 404
    assert st == 200 and "loc" not in j
    assert upload(fsrv, "ok.jpg", b"abc")[1]["loc"]["parts"] == ["ok.jpg"]


def test_no_loc_while_the_place_is_another_folder(fsrv, tmp_path):
    """The inbox was changed while the file was on its way: a wrong place is worse than none."""
    (tmp_path / "new").mkdir()
    fsrv.app.inbox = ferry.Inbox(str(tmp_path / "new"))
    st, j = upload(fsrv, "a.jpg", b"abc")
    assert st == 200 and (tmp_path / "new" / "a.jpg").exists() and "loc" not in j


def test_an_error_in_loc_never_spoils_the_answer(fsrv, monkeypatch):
    def boom(*a):
        raise RuntimeError("x")
    monkeypatch.setattr(fsrv.app.fsguard, "loc", boom)
    st, j = upload(fsrv, "a.jpg", b"abc")
    assert (st, j["result"]) == (200, "saved") and "loc" not in j


def test_check_batch_says_where_the_file_is(fsrv):
    upload(fsrv, "a.jpg", b"abc", mtime=1700000000000)
    body = json.dumps({"files": [{"name": "a.jpg", "size": 3, "mtime": 1700000000000},
                                 {"name": "b.jpg", "size": 3, "mtime": 1700000000000}]}).encode()
    st, j = fsrv.json("POST", "/api/v1/check-batch", body)
    assert st == 200 and j["results"] == [{"duplicate": "a.jpg", "loc": {"root": "inbox", "parts": ["a.jpg"]}},
                                          {"duplicate": None}]


def test_loc_needs_no_folder_scan(fsrv):
    """One look at one file per arriving photo, however full the inbox is."""
    upload(fsrv, "a.jpg", b"abc")
    before = fsrv.app.fsguard.scans
    assert "loc" in upload(fsrv, "b.jpg", b"abcd")[1] and fsrv.app.fsguard.scans == before
