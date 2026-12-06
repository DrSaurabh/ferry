"""2.2 S2 / M209: phone -> PC uploads carry a SHA-256 trailer; the hash decides before skip/rename/placing."""
import hashlib
import os
from urllib.parse import quote

import pytest

from helpers import await_log

T = {"X-Ferry-Sha256": "trailer"}


def put(srv, name, data, trailer=None, size=None, mtime=None, headers=T, length=None):
    tail = hashlib.sha256(data).hexdigest().encode() if trailer is None else trailer
    body = data + tail
    q = "name=%s&size=%d" % (quote(name), len(data) if size is None else size)
    if mtime is not None:
        q += "&mtime=%d" % mtime
    h = {"Content-Length": str(len(body) if length is None else length)}
    h.update(headers or {})
    return srv.json("POST", "/api/v1/upload?" + q, body=body, headers=h)


def flip(hexdigest):
    return (("0" if hexdigest[:1] != b"0" else "1").encode() + hexdigest[1:])


def files(srv):
    return sorted(p.name for p in srv.inbox.iterdir())


def test_good_trailer_saved_verified(srv):
    st, j = put(srv, "a.bin", b"hello world")
    assert st == 200 and j["result"] == "saved" and j["verified"] is True and j["bytes"] == 11
    assert (srv.inbox / "a.bin").read_bytes() == b"hello world"          # the 64 hex are not in the file
    lines = await_log(srv)
    assert any(ln.split("\t")[9].startswith("saved a.bin") and "· verified · from" in ln for ln in lines)


def test_uppercase_hex_accepted(srv):
    st, j = put(srv, "u.bin", b"abc", trailer=hashlib.sha256(b"abc").hexdigest().upper().encode())
    assert st == 200 and j["verified"] is True


def test_flipped_byte_422_nothing_kept(srv):
    data = b"photo bytes" * 1000
    good = hashlib.sha256(data).hexdigest().encode()
    st, j = put(srv, "b.jpg", data, trailer=flip(good))
    assert st == 422 and j["reason"] == "hash_mismatch"
    assert files(srv) == []                                              # no file, no .part
    lines = await_log(srv)
    assert any("verify dir=up result=mismatch name=b.jpg" in ln for ln in lines)


def test_garbage_trailer_422(srv):
    st, j = put(srv, "g.bin", b"data", trailer=b"z" * 64)
    assert st == 422 and files(srv) == []


def test_truncated_trailer_no_file(srv):
    """The phone dies while sending the trailer: connection lost, nothing placed."""
    data = b"12345"
    tail = hashlib.sha256(data).hexdigest().encode()[:30]
    import socket
    s = socket.create_connection(("127.0.0.1", srv.port), timeout=5)
    s.sendall(b"POST /api/v1/upload?name=t.bin&size=5 HTTP/1.0\r\nX-Ferry-Sha256: trailer\r\nContent-Length: 69\r\n\r\n"
              + data + tail)
    s.shutdown(socket.SHUT_WR)
    while s.recv(1000):
        pass
    s.close()
    await_log(srv)
    assert files(srv) == []


def test_size_must_be_content_length_minus_64(srv):
    st, _ = put(srv, "s.bin", b"abcdef", size=7)
    assert st == 400
    st, _ = put(srv, "s.bin", b"abcdef", size=None, length=6 + 64)
    assert st == 200
    # trailer header but no size at all
    body = b"abcdef" + hashlib.sha256(b"abcdef").hexdigest().encode()
    st, _ = srv.json("POST", "/api/v1/upload?name=n.bin", body=body,
                     headers=dict(T, **{"Content-Length": str(len(body))}))
    assert st == 400 and files(srv) == ["s.bin"]


def test_size_zero_file(srv):
    st, j = put(srv, "empty.txt", b"")
    assert st == 200 and j["verified"] is True and (srv.inbox / "empty.txt").read_bytes() == b""
    st, j = put(srv, "empty2.txt", b"", trailer=b"0" * 64)
    assert st == 422 and not (srv.inbox / "empty2.txt").exists()


def test_old_phone_without_trailer_unchanged(srv):
    """2.1 clients: Content-Length == size, no header -> saved, verified false, NOT verified line."""
    st, j = put(srv, "old.bin", b"old phone", trailer=b"", headers={})
    assert st == 200 and j["result"] == "saved" and j["verified"] is False
    assert any("NOT verified (old phone)" in ln for ln in await_log(srv))


@pytest.mark.parametrize("good", [True, False])
def test_identical_file_present(srv, good):
    data = b"same content"
    st, _ = put(srv, "dup.bin", data)
    assert st == 200
    tail = None if good else flip(hashlib.sha256(data).hexdigest().encode())
    st, j = put(srv, "dup.bin", data, trailer=tail)
    if good:
        assert st == 200 and j["result"] == "skipped" and j["verified"] is True
    else:
        assert st == 422                                                 # never reported "already on PC"
    assert files(srv) == ["dup.bin"]


@pytest.mark.parametrize("good", [True, False])
def test_same_name_different_content(srv, good):
    st, _ = put(srv, "pic.jpg", b"first")
    assert st == 200
    tail = None if good else flip(hashlib.sha256(b"second").hexdigest().encode())
    st, j = put(srv, "pic.jpg", b"second", trailer=tail)
    if good:
        assert st == 200 and j["result"] == "renamed" and j["saved_as"] == "pic (1).jpg"
        assert files(srv) == ["pic (1).jpg", "pic.jpg"]
    else:
        assert st == 422 and files(srv) == ["pic.jpg"]                   # nothing renamed or placed
    assert (srv.inbox / "pic.jpg").read_bytes() == b"first"


def test_mismatch_counts_as_failed_in_batch(srv):
    st, _ = put(srv, "x.bin", b"xx", trailer=b"f" * 64, headers=dict(T, **{"X-Ferry-Batch": "ab12;0;1"}))
    assert st == 422
    assert os.listdir(str(srv.inbox)) == []


def test_test_flip_hash_counts_down(srv):
    """Ph21c (CP223): CI-only --test-flip-hash=<n> answers the next n good trailers as a mismatch."""
    srv.app.inbox.flip_hash = 1
    st, j = put(srv, "f.bin", b"flip me")
    assert st == 422 and j["reason"] == "hash_mismatch" and files(srv) == []
    st, j = put(srv, "f.bin", b"flip me")
    assert st == 200 and j["verified"] is True and files(srv) == ["f.bin"]
    st, j = put(srv, "g.bin", b"plain", trailer=b"", headers={})         # no trailer: never flipped
    assert st == 200 and j["verified"] is False


def test_test_flip_hash_needs_ferry_ci(monkeypatch):
    import ferry
    monkeypatch.delenv("FERRY_CI", raising=False)
    with pytest.raises(SystemExit):
        ferry.parse_args(["--test-flip-hash=2"])
    monkeypatch.setenv("FERRY_CI", "1")
    assert ferry.parse_args(["--test-flip-hash=2"]).test_flip_hash == 2
    with pytest.raises(SystemExit):
        ferry.parse_args(["--test-flip-hash=3"])
