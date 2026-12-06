"""2.2 S2 / M209(2): GET /api/v1/outbox/<id>/hash -> {"sha256","size","mtime_ns"} of the file as it is now."""
import hashlib
import os
import time


def test_hash_of_outbox_file(srv):
    of = srv.add_out("movie.mp4", b"m" * 100000)
    st, j = srv.json("GET", "/api/v1/outbox/%d/hash" % of.id)
    assert st == 200 and j == {"sha256": hashlib.sha256(b"m" * 100000).hexdigest(), "size": 100000,
                               "mtime_ns": os.stat(of.path).st_mtime_ns}


def test_hash_follows_a_changed_file(srv):
    of = srv.add_out("notes.txt", b"one")
    _, j1 = srv.json("GET", "/api/v1/outbox/%d/hash" % of.id)
    with open(of.path, "wb") as f:
        f.write(b"two!")
    t = time.time() + 5
    os.utime(of.path, (t, t))
    _, j2 = srv.json("GET", "/api/v1/outbox/%d/hash" % of.id)
    assert j2["size"] == 4 and j2["sha256"] == hashlib.sha256(b"two!").hexdigest() and j2["sha256"] != j1["sha256"]
    assert j2["mtime_ns"] != j1["mtime_ns"]          # the phone compares with the download's size/mtime (M209(2))


def test_unknown_id_404_and_file_download_unchanged(srv):
    st, j = srv.json("GET", "/api/v1/outbox/999/hash")
    assert st == 404
    of = srv.add_out("a.pdf", b"%PDF-1.4 x")
    r, d = srv.req("GET", "/api/v1/outbox/%d/a.pdf" % of.id)
    assert r.status == 200 and d == b"%PDF-1.4 x"


def test_file_really_called_hash_still_downloads(srv):
    """B224: /api/v1/outbox/<id>/hash is the file itself when the outbox file is named "hash" (2.1 URL)."""
    of = srv.add_out("hash", b"not json")
    r, d = srv.req("GET", "/api/v1/outbox/%d/hash" % of.id)
    assert r.status == 200 and d == b"not json"


def test_hash_post_405(srv):
    of = srv.add_out("b.txt", b"b")
    r, _ = srv.req("POST", "/api/v1/outbox/%d/hash" % of.id, body=b"")
    assert r.status == 405
