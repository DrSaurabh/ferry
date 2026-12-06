"""2.2 M232 / M246: a refused peer gets a short honest answer that actually arrives, even after a POST body."""
import json
import socket
import time

import homenet
from helpers import await_log


def foreign(srv):
    """CP207: the CI PC sees only 127.0.0.1; treat it as a foreign peer for the refusal paths."""
    srv.app.homenets = homenet.HomeNets(adapters=[], loopback_home=False)


def home_again(srv):
    srv.app.homenets = homenet.HomeNets(adapters=[])


def raw(port, data, read_timeout=5.0):
    s = socket.create_connection(("127.0.0.1", port), timeout=read_timeout)
    try:
        if data:
            s.sendall(data)
        out = b""
        while True:
            try:
                b = s.recv(65536)
            except socket.timeout:
                break
            if not b:
                break
            out += b
        return out
    finally:
        s.close()


def split(resp):
    head, _, body = resp.partition(b"\r\n\r\n")
    return head.decode("latin-1"), body


def test_post_body_unread_answer_still_arrives(srv):
    foreign(srv)
    body = b"x" * 4000
    req = (b"POST /api/v1/upload?name=a.jpg&size=4000 HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 4000\r\n"
           b"Content-Type: application/octet-stream\r\n\r\n" + body)
    for _ in range(5):                                           # several times: no RST race
        head, b = split(raw(srv.port, req))
        assert head.startswith("HTTP/1.0 403") and json.loads(b) == {"reason": "not_home_network"}
    assert not list(srv.inbox.iterdir())


def test_refused_without_sending_anything(srv):
    foreign(srv)
    head, b = split(raw(srv.port, b""))
    assert head.startswith("HTTP/1.0 403") and json.loads(b) == {"reason": "not_home_network"}


def test_browser_navigation_gets_a_page(srv):
    foreign(srv)
    req = b"GET / HTTP/1.1\r\nHost: 192.168.1.23:8765\r\nAccept: text/html,application/xhtml+xml\r\n\r\n"
    head, b = split(raw(srv.port, req))
    assert head.startswith("HTTP/1.0 403") and "text/html" in head and b"Open it like 192.168.1.23:8765." in b


def test_refused_logged_once_per_hour_with_count(srv):
    foreign(srv)
    for _ in range(3):
        raw(srv.port, b"GET /api/v1/info HTTP/1.0\r\n\r\n")
    home_again(srv)
    lines = [ln for ln in await_log(srv) if "refused peer=" in ln]
    assert len(lines) == 1 and "refused peer=127.0.0.1 server=pc reason=not_home_network" in lines[0]


def test_refused_log_count_after_an_hour():
    out, t = [], [0.0]
    rl = __import__("guard").RefusedLog(out.append, clock=lambda: t[0])
    for _ in range(4):
        rl.note("192.168.9.9", "pc", "not_home_network")
    t[0] = 3601
    rl.note("192.168.9.9", "pc", "not_home_network")
    assert out == ["refused peer=192.168.9.9 server=pc reason=not_home_network",
                   "refused peer=192.168.9.9 server=pc reason=not_home_network count=3"]


def test_discovery_silent_to_refused_peer():
    import ferry

    class Con:
        def note(self, *a): pass
        def error_once(self, *a): pass
    refused = []
    d = ferry.DiscoveryResponder(0, lambda: {"name": "PC", "port": 8765}, Con(), None,
                                 is_home=lambda ip: False, on_refused=refused.append)
    assert d.start()
    try:
        c = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        c.settimeout(1.0)
        c.sendto(b'{"app":"ferry","q":"discover","nonce":"0123456789abcdef"}', ("127.0.0.1", d.bound_port))
        try:
            got = c.recvfrom(2048)
        except socket.timeout:
            got = None
        c.close()
        assert got is None
        deadline = time.time() + 2
        while not refused and time.time() < deadline:
            time.sleep(0.02)
        assert refused == ["127.0.0.1"]
    finally:
        d.stop()
