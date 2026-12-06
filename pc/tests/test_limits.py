"""2.2 S5 / M220 / M250(3): request line, headers, timeouts, connection count, early 413."""
import json
import socket
import threading
import time

import ferry
import guard
from helpers import await_log
from test_refusal import raw, split


def test_limits_constants():
    assert guard.LIMITS["request_line"] == 8192 and guard.LIMITS["max_conns"] == 64
    assert ferry.HEADER_TIMEOUT == 15 and ferry.SOCKET_TIMEOUT == 60 and ferry.MAX_CONNS == 64
    assert ferry.LOG_UPLOAD_MAX == guard.LIMITS["json_logs"] and ferry.CHECK_BATCH_MAX_BODY == guard.LIMITS["json_default"]


def test_request_line_8192_ok_8193_refused(srv):
    base = b"GET /api/v1/info?x= HTTP/1.0\r\n"
    pad = 8192 - len(base)
    ok = b"GET /api/v1/info?x=" + b"a" * pad + b" HTTP/1.0\r\n"
    assert len(ok) == 8192
    head, _ = split(raw(srv.port, ok + b"\r\n"))
    assert head.startswith("HTTP/1.0 200")
    long = b"GET /api/v1/info?x=" + b"a" * (pad + 1) + b" HTTP/1.0\r\n\r\n"
    head, body = split(raw(srv.port, long))
    assert head.startswith("HTTP/1.0 414") and json.loads(body) == {"reason": "too_long"}
    assert any("reason=too_long" in ln for ln in await_log(srv))


def test_too_many_headers_431(srv):
    req = b"GET /api/v1/info HTTP/1.0\r\n" + b"".join(b"X-H%d: v\r\n" % i for i in range(101)) + b"\r\n"
    head, _ = split(raw(srv.port, req))
    assert head.startswith("HTTP/1.0 431")


def test_huge_json_body_413_before_reading(srv):
    n = ferry.DRAIN_LIMIT + 1
    for path in ("/api/v1/check-batch", "/api/v1/logs"):
        t0 = time.monotonic()
        head, body = split(raw(srv.port, b"POST %s HTTP/1.0\r\nContent-Length: %d\r\n\r\n" % (path.encode(), n)))
        assert head.startswith("HTTP/1.0 413") and json.loads(body) == {"reason": "too_large"}
        assert time.monotonic() - t0 < 3


def test_slow_header_dropped(srv, monkeypatch):
    monkeypatch.setattr(ferry.FerryHandler, "timeout", 0.5)
    s = socket.create_connection(("127.0.0.1", srv.port), timeout=5)
    s.sendall(b"GET /api/v1/info HTTP/1.0\r\n")                 # ... and the rest never comes
    t0 = time.monotonic()
    assert s.recv(100) == b"" and time.monotonic() - t0 < 4    # closed by the header timeout
    s.close()
    r, _ = srv.req("GET", "/api/v1/info")
    assert r.status == 200


def test_slow_body_dropped(srv, monkeypatch):
    monkeypatch.setattr(ferry, "SOCKET_TIMEOUT", 0.5)
    s = socket.create_connection(("127.0.0.1", srv.port), timeout=5)
    s.sendall(b"POST /api/v1/upload?name=slow.bin&size=100 HTTP/1.0\r\nContent-Length: 100\r\n\r\n" + b"x" * 10)
    t0 = time.monotonic()
    while True:                                                  # the PC gives up on the body
        b = s.recv(100)
        if not b:
            break
    assert time.monotonic() - t0 < 4
    s.close()
    assert not list(srv.inbox.iterdir())                         # no partial file left


def test_65th_connection_gets_503_busy(srv):
    held = []
    try:
        for _ in range(ferry.MAX_CONNS):
            held.append(socket.create_connection(("127.0.0.1", srv.port), timeout=5))
        time.sleep(0.3)                                          # all 64 accepted and waiting for headers
        head, body = split(raw(srv.port, b"GET /api/v1/info HTTP/1.0\r\n\r\n"))
        assert head.startswith("HTTP/1.0 503") and json.loads(body) == {"reason": "busy"}
    finally:
        for s in held:
            s.close()
    deadline = time.time() + 5
    while time.time() < deadline:                                # slots come back when the idle ones close
        r, _ = srv.req("GET", "/api/v1/info")
        if r.status == 200:
            break
        time.sleep(0.1)
    assert r.status == 200
    assert any("reason=busy" in ln for ln in await_log(srv))


def test_many_parallel_requests_all_answered(srv):
    res = []

    def one():
        r, _ = srv.req("GET", "/api/v1/info")
        res.append(r.status)
    ts = [threading.Thread(target=one) for _ in range(40)]
    for t in ts:
        t.start()
    for t in ts:
        t.join(20)
    assert res.count(200) == 40
