"""2.3 Ph38 (rule 0 clause 2, CP322, B454): X-Ferry-To, and refusals of a POST whose answer must arrive."""
import http.client
import json
import os
import socket
import time

import pytest

import ferry
import names
from helpers import ROOT, await_log, upload

OWN, OTHER = "0123456789abcdef", "00000000000000ff"

with open(os.path.join(ROOT, "..", "testdata", "v2.3", "ids.json"), encoding="utf-8") as _f:
    TO = json.load(_f)["to"]


@pytest.fixture
def own(srv):
    srv.app.device_id = OWN
    return srv


@pytest.mark.parametrize("case", TO, ids=[str(i) for i in range(len(TO))])
def test_vectors(srv, case):
    assert names.wrong_device(case["own"], case["header"]) == case["refused"]
    srv.app.device_id = case["own"]
    st, j = upload(srv, "a.txt", b"abc", headers={} if case["header"] is None else {"X-Ferry-To": case["header"]})
    if case["refused"]:
        assert (st, j["reason"]) == (409, "wrong_device") and os.listdir(str(srv.inbox)) == []
    else:
        assert (st, j["result"]) == (200, "saved")


def test_check_batch(own):
    body = json.dumps({"files": [{"name": "a", "size": 1, "mtime": None}]}).encode()
    st, j = own.json("POST", "/api/v1/check-batch", body, {"X-Ferry-To": OTHER})
    assert (st, j["reason"]) == (409, "wrong_device")
    assert own.json("POST", "/api/v1/check-batch", body, {"X-Ferry-To": OWN})[0] == 200


def head(port, path, length, **headers):
    lines = ["POST %s HTTP/1.1" % path, "Host: 127.0.0.1:%d" % port, "Content-Length: %d" % length]
    lines += ["%s: %s" % (k.replace("_", "-"), v) for k, v in headers.items()]
    s = socket.create_connection(("127.0.0.1", port), 10)
    s.sendall(("\r\n".join(lines) + "\r\n\r\n").encode())
    return s


def answer(s):
    got = b""
    while True:
        b = s.recv(65536)
        if not b:
            return got
        got += b


def test_refused_before_a_byte_of_the_body(own):
    """The answer is there while the sender hasn't sent anything yet; nothing touches the inbox."""
    s = head(own.port, "/api/v1/upload?name=a.bin&size=5000000000", 5000000000, X_Ferry_To=OTHER)
    try:
        assert b" 409 " in answer(s).split(b"\r\n")[0]
    finally:
        s.close()
    assert os.listdir(str(own.inbox)) == []
    lines = await_log(own)
    assert any("refused peer=127.0.0.1 server=pc reason=wrong_device" in ln for ln in lines)


@pytest.mark.parametrize("path,headers,status", [
    ("/api/v1/upload?name=a.bin&size=300000", {"X_Ferry_To": OTHER}, 409),
    ("/api/v1/check-batch", {"X_Ferry_To": OTHER}, 409),
    ("/local/settings", {}, 403), ("/api/v1/fs/list", {}, 405), ("/nothing", {}, 405)])
def test_the_answer_survives_a_body_that_comes_late(own, path, headers, status):
    """Closed with the body unread, the connection was reset and the answer lost (ph44.md, WinError 10053)."""
    s = head(own.port, path, 300000, **headers)
    try:
        time.sleep(0.3)                                     # the answer has gone out by now
        for _ in range(3):
            s.sendall(b"x" * 100000)
            time.sleep(0.05)
        assert (" %d " % status).encode() in answer(s).split(b"\r\n")[0]
    finally:
        s.close()


def test_the_answer_survives_a_large_body(own):
    n = ferry.DRAIN_LIMIT + (20 << 20)
    for _ in range(3):
        c = http.client.HTTPConnection("127.0.0.1", own.port, timeout=30)
        c.request("POST", "/api/v1/upload?name=big.bin&size=%d" % n, body=(b"\0" * (1 << 20) for _ in range(n >> 20)),
                  headers={"Content-Length": str(n), "X-Ferry-To": OTHER})
        r = c.getresponse()
        assert r.status == 409 and json.loads(r.read())["reason"] == "wrong_device"
        c.close()
    assert os.listdir(str(own.inbox)) == []


def test_a_silent_sender_is_let_go(own, monkeypatch):
    monkeypatch.setattr(ferry, "READ_OFF_SILENCE_S", 0.3)
    s = head(own.port, "/api/v1/upload?name=a&size=9", 9, X_Ferry_To=OTHER)
    try:
        answer(s)
        deadline = time.time() + 5
        with pytest.raises(OSError):                        # the PC has closed: sending fails sooner or later
            while time.time() < deadline:
                s.sendall(b"")
                s.sendall(b"x")
                time.sleep(0.4)
    finally:
        s.close()


def test_bad_upload_has_its_reason(own):
    for path, length in (("/api/v1/upload?size=3", 3), ("/api/v1/upload?name=a&size=9", 3), ("/api/v1/upload?name=a", -1)):
        st, j = own.json("POST", path, b"abc", {"Content-Length": str(length)})
        assert (st, j["reason"]) == (400, "bad_request")


def test_another_pc_is_not_the_first_phone():
    h = {"X-Ferry-Device": "Study", "X-Ferry-Device-Type": "pc"}
    assert not ferry.is_first_phone("192.168.1.9", h, "Ferry/2.3")
    assert ferry.is_first_phone("192.168.1.9", dict(h, **{"X-Ferry-Device-Type": "phone"}), "Ferry/2.3")
