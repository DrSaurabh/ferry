"""2.2 S5 (design §7.5, §12, M220, [PS213]): 2 000 random, oversized and truncated requests against the live route
table; the PC never answers 500, never logs a traceback and keeps serving. Runs on Linux and Windows (pc.yml)."""
import random
import socket
from urllib.parse import quote

import pytest

import ferry

N_CASES = 2000
METHODS = ["GET", "HEAD", "POST", "PUT", "DELETE", "OPTIONS", "get", "G\x00T", "", "POST /x"]
HEADER_NAMES = ["Content-Length", "Range", "If-Range", "Host", "Origin", "Sec-Fetch-Site", "X-Ferry-Batch",
                "X-Ferry-Sha256", "X-Ferry-Device", "X-Ferry-Device-Id", "X-Ferry-Log-From", "X-Ferry-Taken",
                "X-Ferry-Gps", "X-Ferry-Original", "User-Agent", "Accept", "Transfer-Encoding", "Expect"]


def paths():
    out = sorted(ferry.ROUTES_EXACT)
    out += ["/api/v1/outbox/1", "/api/v1/outbox/1/a.txt", "/api/v1/outbox/1/hash", "/api/v1/outbox/999999999/x",
            "/api/v1/outbox/-1", "/api/v1/outbox/1/%2e%2e%2f%2e%2e", "/../../etc/passwd", "//", "*", ""]
    return out


def junk(rnd, n):
    return bytes(rnd.getrandbits(8) for _ in range(n))


def value(rnd):
    return rnd.choice([
        "", "0", "-1", "1", str(rnd.randint(0, 1 << 20)), str(1 << 62), "9" * 40, "bytes=0-", "bytes=-5",
        "bytes=5-1", "bytes=0-0,1-1", "trailer", "TRAILER", "abc;1;2", "ab12;0;1", "ab12;99;1", "x" * 3000,
        "192.168.1.23:8765", "evil.example", "http://evil", "cross-site", "none", "text/html", "chunked",
        "100-continue", "2025-01-02 03:04:05", "yes", "1", junk(rnd, 20).decode("latin-1")])


def query(rnd):
    keys = ["name", "size", "mtime", "p", "root", "x", ""]
    parts = []
    for _ in range(rnd.randint(0, 6)):
        k = rnd.choice(keys)
        v = rnd.choice([value(rnd), "IMG_%d.jpg" % rnd.randint(0, 9), "..%2f..%2fx", "CON", "a" * 300,
                        "%00", "%ff%fe", "न.jpg", "nul.txt", " .", "a/b\\c"])
        parts.append("%s=%s" % (k, quote(v, safe="%")))
    return "&".join(parts)


def case(rnd):
    kind = rnd.random()
    if kind < 0.1:
        return junk(rnd, rnd.randint(0, 300))
    method = rnd.choice(METHODS)
    path = rnd.choice(paths())
    q = query(rnd)
    line = "%s %s%s %s\r\n" % (method, path, ("?" + q) if q else "", rnd.choice(["HTTP/1.0", "HTTP/1.1", "HTTP/9", ""]))
    heads = "".join("%s: %s\r\n" % (rnd.choice(HEADER_NAMES), value(rnd)) for _ in range(rnd.randint(0, 8)))
    body = junk(rnd, rnd.choice([0, 0, 1, 10, 64, 100, 2000]))
    raw = (line + heads + "\r\n").encode("utf-8", "replace") + body
    if kind < 0.3:                                       # truncated anywhere
        raw = raw[:rnd.randint(0, len(raw))]
    return raw


def send(port, data):
    s = socket.create_connection(("127.0.0.1", port), timeout=10)
    try:
        try:
            s.sendall(data)
            s.shutdown(socket.SHUT_WR)
        except OSError:
            pass
        out = b""
        while True:
            try:
                b = s.recv(65536)
            except OSError:
                break
            if not b:
                break
            out += b
        return out
    finally:
        s.close()


@pytest.mark.parametrize("seed", [0, 1])
def test_fuzz_never_500_and_keeps_serving(srv, monkeypatch, seed):
    monkeypatch.setattr(ferry.FerryHandler, "timeout", 2)
    monkeypatch.setattr(ferry, "SOCKET_TIMEOUT", 2)
    rnd = random.Random(seed)
    statuses = {}
    for _ in range(N_CASES // 2):
        resp = send(srv.port, case(rnd))
        if resp.startswith(b"HTTP/"):
            st = resp.split(b" ", 2)[1][:3]
            statuses[st] = statuses.get(st, 0) + 1
    assert b"500" not in statuses, statuses
    r, _ = srv.req("GET", "/api/v1/info")
    assert r.status == 200
    out = srv.log()
    assert "error  " not in out and "Traceback" not in out and "connection 127.0.0.1" not in out, out[-2000:]
    assert len(statuses) >= 4                            # the cases really reached different answers
