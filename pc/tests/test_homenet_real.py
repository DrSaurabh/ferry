"""2.2 S1 on the real network of the test machine (CP227, CP251): no fixtures. Windows: GetAdaptersAddresses sees
the runner's own address with a sane prefix. Windows + Linux: a request from the runner's LAN address to the
server's LAN address is answered; with an adapter list that lacks that subnet it is refused (403 + body + log)."""
import ipaddress
import json
import os
import socket

import pytest

import ferry
import homenet
from helpers import Srv, await_log


def primary_address():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))              # no packet is sent
        return s.getsockname()[0]
    except OSError:
        return None
    finally:
        s.close()


def ask_from(ip, port):
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.settimeout(10)
    try:
        s.bind((ip, 0))
        s.connect((ip, port))
        s.sendall(("GET /api/v1/info HTTP/1.0\r\nHost: %s:%d\r\n\r\n" % (ip, port)).encode())
        out = b""
        while True:
            b = s.recv(65536)
            if not b:
                break
            out += b
    finally:
        s.close()
    head, _, body = out.partition(b"\r\n\r\n")
    return int(head.split(b" ")[1]), body


@pytest.fixture
def lan_srv(tmp_path):
    ip = primary_address()
    if ip is None:
        pytest.fail("the test machine has no IPv4 route - this test needs a real network (CP227)")
    s = Srv(tmp_path)
    lan = ferry.FerryServer(("0.0.0.0", 0), ferry.FerryHandler, app=s.app, exclusive=False)
    import threading
    threading.Thread(target=lan.serve_forever, kwargs={"poll_interval": 0.1}, daemon=True).start()
    yield s, lan, ip
    lan.shutdown()
    lan.server_close()
    s.close()


@pytest.mark.skipif(os.name != "nt", reason="GetAdaptersAddresses is Windows only (Linux uses the /24 fallback)")
def test_windows_adapters_include_the_runner_address():
    ip = primary_address()
    adapters = homenet.read_adapters()
    assert adapters is not None and adapters, "GetAdaptersAddresses returned nothing"
    mine = [a for a in adapters if a.ipv4 == ip]
    assert mine, (ip, adapters)
    a = mine[0]
    assert a.up and 8 <= a.prefix <= 30, a
    lines = homenet.HomeNets().lines()
    assert any(ln.startswith("net.ifaces name=") for ln in lines), lines


def expected_home(ip):
    """(True, None) when the runner's adapter counts as home; otherwise (False, why) - excluded BY DESIGN (CP251)."""
    hn = homenet.HomeNets()
    st = hn.status()
    if hn.is_home(ip):
        return True, None
    if os.name == "nt":
        adapters = homenet.read_adapters() or []
        mine = [a for a in adapters if a.ipv4 == ip]
        assert mine, "the runner address must at least be read (CP251): %s %s" % (ip, adapters)
        why = homenet.why_not(mine[0], st["reason"] == "ok")
        assert why, (mine[0], st)
        assert any(("why=" + why) in ln for ln in hn.lines())
        return False, why
    assert not homenet.is_private_v4(ip), "Linux fallback must cover the machine's own private /24: %s %s" % (ip, st)
    return False, "not_private"


def test_real_lan_request_answered(lan_srv):
    s, lan, ip = lan_srv
    s.app.homenets = homenet.HomeNets()                 # the real rule, real adapters
    home, why = expected_home(ip)
    st, body = ask_from(ip, lan.server_address[1])
    if home:
        assert st == 200 and json.loads(body)["app"] == "ferry"
    else:
        print("runner adapter excluded by design: %s (%s) - B-row (CP251)" % (ip, why))
        assert st == 403 and json.loads(body) == {"reason": "not_home_network"}


def test_real_lan_request_refused_without_that_subnet(lan_srv):
    s, lan, ip = lan_srv
    other = "192.168.251.7" if not ip.startswith("192.168.251.") else "10.251.0.7"
    assert ipaddress.IPv4Address(ip) not in ipaddress.ip_network(other + "/24", strict=False)
    s.app.homenets = homenet.HomeNets(adapters=[homenet.Adapter("Wi-Fi", "fixture", 71, True, other, 24, True)])
    st, body = ask_from(ip, lan.server_address[1])
    assert st == 403 and json.loads(body) == {"reason": "not_home_network"}
    s.app.homenets = homenet.HomeNets(adapters=[])
    assert any("refused peer=%s server=pc reason=not_home_network" % ip in ln for ln in await_log(s))
