"""2.2 Ph25a: explorer endpoints, read side (design §8.4; X1, X2, S3; M209(2), M221): roots, list (sort, paging),
file (Range, If-Range, HEAD), hash, and the same 404 answer for everything the guard refuses."""
import hashlib
import json
import os
from urllib.parse import quote

import pytest

import fsguard
from fs_tree import IS_WIN, SECRET_NAMES, guard_for, make_tree


@pytest.fixture
def fs(srv, tmp_path):
    root, outside = make_tree(tmp_path / "t")
    srv.app.fsguard = guard_for(tmp_path / "t", root)
    srv.root, srv.outside = root, outside
    return srv


def url(endpoint, root="T", parts=(), **extra):
    q = ["root=" + quote(root, safe="")] + ["p=" + quote(p, safe="") for p in parts]
    q += ["%s=%s" % (k, quote(str(v), safe="")) for k, v in extra.items()]
    return "/api/v1/fs/%s?%s" % (endpoint, "&".join(q))


def test_capability(fs):
    st, j = fs.json("GET", "/api/v1/info")
    assert "fs" in j["capabilities"]


def test_roots(fs):
    r, d = fs.req("GET", "/api/v1/fs/roots")
    assert r.status == 200 and r.getheader("Cache-Control") == "no-store"
    roots = json.loads(d)["roots"]
    assert [(x["id"], x["label"], x["kind"]) for x in roots] == [
        ("inbox", "Ferry inbox", "inbox"), ("outbox", "Ferry outbox", "outbox"), ("T", "Test disk (T:)", "drive")]
    t = roots[-1]
    assert isinstance(t["free"], int) and isinstance(t["total"], int) and t["total"] >= t["free"]
    assert "free" not in roots[0]
    assert str(fs.tmp) not in d.decode("utf-8") and os.sep + "root" not in d.decode("utf-8")   # no paths


def test_roots_default_app_off_windows(srv):
    st, j = srv.json("GET", "/api/v1/fs/roots")
    assert st == 200 and [x["id"] for x in j["roots"]] == ["inbox", "outbox"]


def test_list(fs):
    st, j = fs.json("GET", url("list"))
    assert st == 200 and j["path"] == ["T:"] and j["total"] == 5
    assert [e["name"] for e in j["entries"]] == ["Docs", "Photos", "Users", "Alpha.txt", "zeta.txt"]
    e = j["entries"][3]
    assert set(e) == {"name", "kind", "size", "mtime_ms", "thumb", "online_only"}
    assert e["kind"] == "text" and e["size"] == 5 and e["thumb"] is False
    st, j = fs.json("GET", url("list", parts=["Photos", "2024"]))
    assert st == 200 and j["entries"][0]["name"] == "a.jpg" and j["path"] == ["T:", "Photos", "2024"]


def test_list_sort_and_paging(fs):
    d = fs.root / "Docs"
    for i, n in enumerate(["paper.pdf", "notes.txt", "book.epub", "Ferry.apk", "other.bin"]):
        os.utime(str(d / n), (1_600_000_000 + i * 100, 1_600_000_000 + i * 100))
    st, j = fs.json("GET", url("list", parts=["Docs"], sort="date"))
    assert [e["name"] for e in j["entries"]] == ["other.bin", "Ferry.apk", "book.epub", "notes.txt", "paper.pdf"]
    assert j["entries"][0]["mtime_ms"] == 1_600_000_400_000
    st, j = fs.json("GET", url("list", parts=["Docs"], sort="name", offset=1, limit=2))
    assert [e["name"] for e in j["entries"]] == ["Ferry.apk", "notes.txt"] and j["total"] == 5
    st, j = fs.json("GET", url("list", parts=["Docs"], sort="weird", limit=9999))
    assert st == 200 and len(j["entries"]) == 5
    st, j = fs.json("GET", url("list", parts=["Docs"], offset="x"))
    assert st == 400 and j["reason"] == "bad_request"


def test_list_500_per_page(fs):
    big = fs.root / "Big"
    big.mkdir()
    for i in range(620):
        (big / ("f%04d.jpg" % i)).write_bytes(b"x")
    st, j = fs.json("GET", url("list", parts=["Big"]))
    assert st == 200 and len(j["entries"]) == 500 and j["total"] == 620
    st, j = fs.json("GET", url("list", parts=["Big"], offset=500))
    assert len(j["entries"]) == 120 and j["entries"][0]["name"] == "f0500.jpg"


def test_file_and_range(fs):
    data = (fs.root / "Docs" / "notes.txt").read_bytes()
    r, d = fs.req("GET", url("file", parts=["Docs", "notes.txt"]))
    assert r.status == 200 and d == data
    assert r.getheader("Content-Type").startswith("text/plain")
    assert r.getheader("Accept-Ranges") == "bytes" and r.getheader("Content-Disposition").startswith("attachment")
    etag = r.getheader("ETag")
    r, d = fs.req("GET", url("file", parts=["Docs", "notes.txt"]), headers={"Range": "bytes=2-4"})
    assert r.status == 206 and d == data[2:5] and r.getheader("Content-Range") == "bytes 2-4/%d" % len(data)
    r, d = fs.req("GET", url("file", parts=["Docs", "notes.txt"]), headers={"Range": "bytes=2-4", "If-Range": etag})
    assert r.status == 206
    r, d = fs.req("GET", url("file", parts=["Docs", "notes.txt"]), headers={"Range": "bytes=2-4", "If-Range": '"1-2"'})
    assert r.status == 200 and d == data
    r, d = fs.req("GET", url("file", parts=["Docs", "notes.txt"]), headers={"Range": "bytes=999-"})
    assert r.status == 416
    r, d = fs.req("HEAD", url("file", parts=["Docs", "notes.txt"]))
    assert r.status == 200 and d == b"" and r.getheader("Content-Length") == str(len(data))
    r, d = fs.req("GET", url("file", parts=["Photos", "2024", "a.jpg"], inline=1))
    assert r.status == 200 and r.getheader("Content-Type") == "image/jpeg"
    assert r.getheader("Content-Disposition").startswith("inline")


def test_hash(fs):
    p = fs.root / "Photos" / "b.mp4"
    st, j = fs.json("GET", url("hash", parts=["Photos", "b.mp4"]))
    assert st == 200
    assert j == {"sha256": hashlib.sha256(p.read_bytes()).hexdigest(), "size": p.stat().st_size,
                 "mtime_ns": p.stat().st_mtime_ns}
    p.write_bytes(b"changed")
    st, j2 = fs.json("GET", url("hash", parts=["Photos", "b.mp4"]))
    assert j2["sha256"] == hashlib.sha256(b"changed").hexdigest()


def test_hash_flip_down_counts_down(fs):
    """Ph27a (CI-only --test-flip-hash): the next n fs/hash answers carry a wrong digest (SaveToPhoneTest's
    "Couldn't copy intact" row); then the true one again; the file is never touched."""
    p = fs.root / "Photos" / "b.mp4"
    good = hashlib.sha256(p.read_bytes()).hexdigest()
    fs.app.inbox.flip_down = 2
    for _ in range(2):
        st, j = fs.json("GET", url("hash", parts=["Photos", "b.mp4"]))
        assert st == 200 and j["sha256"] != good and len(j["sha256"]) == 64 and j["size"] == p.stat().st_size
    st, j = fs.json("GET", url("hash", parts=["Photos", "b.mp4"]))
    assert j["sha256"] == good
    assert hashlib.sha256(p.read_bytes()).hexdigest() == good


def not_found_body(fs, endpoint, parts, root="T"):
    r, d = fs.req("GET", url(endpoint, root=root, parts=parts))
    assert r.status == 404, (endpoint, parts, r.status, d)
    return d


@pytest.mark.parametrize("endpoint", ["list", "file", "hash"])
def test_404_sameness(fs, endpoint):
    """Missing, hidden, blocked, system, symlink/junction, case variant, short name, profile AppData/.ssh and
    "below a file" all get byte-identical answers."""
    cases = [["missing"], ["docs"], ["DOCS~1"], ["Photos", "2024", "nope.jpg"], ["zeta.txt", "x"],
             ["Users", "bob", "AppData"], ["Users", "bob", ".ssh", "id"], ["Blocked", "inner", "x.txt"]]
    cases += [[n] for n in SECRET_NAMES]
    if endpoint == "list":
        cases.append(["zeta.txt"])                        # a file is not a folder
    else:
        cases.append(["Docs"])                            # a folder is not a file
    bodies = {not_found_body(fs, endpoint, c) for c in cases}
    assert len(bodies) == 1
    assert json.loads(bodies.pop()) == {"result": "error", "reason": "not_found", "message": fsguard.MSG_NOT_FOUND}


@pytest.mark.parametrize("raw", ["%2e%2e", "..", ".", "CON", "a%3Ab", "x%3A%3A%24DATA", "%5C%5Cserver%5Cx",
                                 "%5C%5C%3F%5CC%3A%5C", "C%3Ax", "a%2Fb", "Docs.", "Docs%20", "%00", "%ff", "%ed%b2%80",
                                 ""])
def test_bad_name_answers(fs, raw):
    for ep in ("list", "file", "hash"):
        r, d = fs.req("GET", "/api/v1/fs/%s?root=T&p=%s" % (ep, raw))
        assert r.status == 400 and json.loads(d)["reason"] == "bad_name", (ep, raw)


def test_parts_limits(fs):
    r, d = fs.req("GET", "/api/v1/fs/list?root=T" + "&p=a" * 65)
    assert r.status == 400 and json.loads(d)["reason"] == "path_too_long"
    r, d = fs.req("GET", "/api/v1/fs/list?root=T" + ("&p=" + "a" * 250) * 5)
    assert r.status == 400 and json.loads(d)["reason"] == "path_too_long"


def test_unknown_root(fs):
    for q in ("root=Q", "root=", "", "root=..%2F", "root=c"):
        r, d = fs.req("GET", "/api/v1/fs/list?" + q)
        assert r.status == 404 and json.loads(d)["reason"] == "no_such_root"


def test_no_access_answer(fs, monkeypatch):
    locked = os.path.realpath(str(fs.root / "Docs"))
    scandir = os.scandir

    def fake(p):
        if os.path.normcase(str(p)) == os.path.normcase(locked):
            raise PermissionError(13, "denied")
        return scandir(p)
    monkeypatch.setattr(fsguard.os, "scandir", fake)
    r, d = fs.req("GET", url("list", parts=["Docs"]))
    assert r.status == 403
    assert json.loads(d) == {"result": "error", "reason": "no_access",
                             "message": "Windows doesn't let Ferry open this folder"}


def test_file_no_access(fs, monkeypatch):
    import fsapi
    real_open = os.open

    def fake(p, flags, *a):
        if os.path.basename(p) == "notes.txt":
            raise PermissionError(13, "locked")
        return real_open(p, flags, *a)
    monkeypatch.setattr(fsapi.os, "open", fake)
    for ep in ("file", "hash"):
        r, d = fs.req("GET", url(ep, parts=["Docs", "notes.txt"]))
        assert r.status == 403 and json.loads(d)["reason"] == "no_access"


def test_files_opened_read_only(fs, monkeypatch):
    import fsapi
    seen = []
    real_open = os.open

    def spy(p, flags, *a):
        seen.append(flags)
        return real_open(p, flags, *a)
    monkeypatch.setattr(fsapi.os, "open", spy)
    fs.req("GET", url("file", parts=["Docs", "notes.txt"]))
    fs.req("GET", url("hash", parts=["Docs", "notes.txt"]))
    assert len(seen) == 2
    for f in seen:
        assert f & (os.O_WRONLY | os.O_RDWR | os.O_CREAT | os.O_TRUNC | os.O_APPEND) == 0


@pytest.mark.parametrize("ep", ["roots", "list", "file", "hash"])
def test_post_refused(fs, ep):
    r, d = fs.req("POST", url(ep, parts=["Docs", "notes.txt"]), body=b"{}",
                  headers={"Content-Type": "application/json"})
    assert r.status == 405


def test_outside_never_served(fs):
    """Nothing in tmp/outside is reachable by any spelling."""
    for parts in (["..", "outside", "secret.txt"], ["link_out", "secret.txt"], ["link_file.txt"],
                  ["junction_out", "secret.txt"]):
        r, d = fs.req("GET", url("file", parts=parts))
        assert r.status in (400, 404) and b"outside secret" not in d
    r, d = fs.req("GET", "/api/v1/fs/file?root=T&p=%2e%2e%2foutside%2fsecret.txt")
    assert r.status == 400 and b"outside secret" not in d


@pytest.mark.skipif(not IS_WIN, reason="Windows ADS")
def test_ads_not_reachable(fs):
    with open(str(fs.root / "zeta.txt") + ":hidden", "wb") as f:
        f.write(b"stream secret")
    r, d = fs.req("GET", "/api/v1/fs/file?root=T&p=zeta.txt%3Ahidden")
    assert r.status == 400 and b"stream secret" not in d
    r, d = fs.req("GET", url("file", parts=["zeta.txt"]))
    assert r.status == 200 and d == b"z"
