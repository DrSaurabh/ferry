"""2.3 Ph40 (design 5.2, 5.3; plan 2.5; rule 0 clauses 2, 3, 13): other devices in the Ferry window, /local/peer/*."""
import http.client
import json
import os
import re
import socket
import time
from urllib.parse import urlencode

import pytest

import ferry
import local_api
import local_peer
import peer
from helpers import ROOT, Srv, await_log

A, B = "aaaaaaaaaaaaaaaa", "bbbbbbbbbbbbbbbb"
MTIME = 1600000000000
HOSTILE = "<img src=x onerror=alert(1)>\u202e\t'\"&"


def window(name):
    with open(os.path.join(ROOT, "window", name), encoding="utf-8") as f:
        return f.read()


@pytest.fixture(autouse=True)
def quick(monkeypatch):
    monkeypatch.setattr(peer, "PAUSES_S", (0.05, 0.05, 0.05))
    monkeypatch.setattr(peer, "BUSY_S", 0.05)
    monkeypatch.setattr(peer, "DISCOVERY_LISTEN_S", 0.05)


@pytest.fixture
def pair(tmp_path):
    """This PC (its window is asked) and the other one, which a test gives by hand (CP320)."""
    made = []
    for name, id_ in (("one", A), ("two", B)):
        (tmp_path / name).mkdir()
        s = Srv(tmp_path / name)
        s.app.device_id = id_
        made.append(s)
    one, two = made
    two.app.pc_name = "Study"
    one.app.peers.test_peers = (("127.0.0.1", two.port),)
    yield one, two
    for s in made:
        s.close()


def tok(srv, **more):
    return dict({"X-Ferry-Local": srv.app.local.token}, **more)


def devices(srv, look=True):
    return srv.json("GET", "/local/peer/devices" + ("?look=1" if look else ""))[1]


def found(srv, n=1):
    end = time.time() + 10
    while time.time() < end:
        j = devices(srv)
        if j["looked"] and len(j["devices"]) >= n:
            return j["devices"]
        time.sleep(0.05)
    raise AssertionError(j)


def url(**q):
    q = dict({"device": B, "name": "a.jpg", "mtime": MTIME, "batch": "ab12;1;1"}, **q)
    return "/local/peer/send?" + urlencode({k: v for k, v in q.items() if v is not None})


def send(srv, data=b"hello", headers=None, **q):
    return srv.json("POST", url(**q), data, tok(srv) if headers is None else headers)


# ------------------------------------------------------------------------------------------------- the rules of /local
@pytest.mark.parametrize("path", sorted(local_peer.POST_ROUTES))
def test_every_post_needs_the_token(pair, path):
    one, _two = pair
    for h in ({}, {"X-Ferry-Local": "0" * 32}):
        assert one.json("POST", path, b"{}", h) == (403, {"reason": "token"})
    assert path in local_api.POST_TOKEN and path not in local_api.POST_NO_TOKEN


@pytest.mark.parametrize("method,path", [("GET", p) for p in sorted(local_peer.GET_ROUTES)]
                         + [("POST", p) for p in sorted(local_peer.POST_ROUTES)])
def test_foreign_pages_are_refused(pair, method, path):
    one, two = pair
    body = b"{}" if method == "POST" else None
    for bad, why in (({"Origin": "http://evil.example"}, "origin"), ({"Sec-Fetch-Site": "cross-site"}, "origin"),
                     ({"Host": "evil.example:%d" % one.port}, "host"), ({"Host": "192.168.1.9:%d" % one.port}, "host")):
        r, d = one.req(method, path, body, tok(one, **bad))
        assert r.status == 403 and (why == "host" or json.loads(d.decode())["reason"] == why), bad
    r, _ = one.req("GET" if method == "POST" else "POST", path, None if method == "POST" else b"{}", tok(one))
    assert r.status in (404, 405)
    assert not os.listdir(str(two.inbox))


def test_only_send_takes_a_big_body(pair):
    one, _two = pair
    r, _ = one.req("POST", "/local/peer/cancel", b"x" * 5000, tok(one))
    assert r.status == 413
    found(one)
    assert send(one, b"x" * 500000)[0] == 200


def test_a_big_body_without_the_token_gets_nowhere(pair):
    one, two = pair
    found(one)
    st, j = send(one, b"x" * 500000, headers={})
    assert (st, j) == (403, {"reason": "token"}) and not os.listdir(str(two.inbox)) and one.app.tracker.active == 0


# ------------------------------------------------------------------------------------------------- the list
def test_devices_by_id_once_and_without_this_pc(pair):
    one, _two = pair
    one.app.peers.test_peers += (("127.0.0.1", one.port),) + one.app.peers.test_peers
    j = devices(one, look=False)
    assert j == {"looked": False, "devices": [], "jobs": {}}                # nobody looks at the list: no search
    assert found(one) == [{"id": B, "name": "Study", "type": "pc", "upload": True}]


def test_an_old_list_is_not_shown(pair):
    one, _two = pair
    found(one)
    one.app.local.peer._looked -= local_peer.STALE_S
    assert devices(one, look=False)["looked"] is False and devices(one, look=False)["devices"] == []


def test_a_running_page_searches_every_ten_seconds_only(pair, monkeypatch):
    one, _two = pair
    n = []
    monkeypatch.setattr(one.app.peers, "refresh", lambda: n.append(1))
    for _ in range(5):
        devices(one)
        time.sleep(0.05)
    assert len(n) == 1
    one.app.local.peer._looked -= local_peer.LOOK_EVERY_S
    devices(one), time.sleep(0.1)
    assert len(n) == 2


def make(id_, name, type_, host, *caps):
    return peer.Peer(id_ * 16, name, type_, host, 8766, "2.3.1", caps)


def test_only_what_a_device_offers_and_equal_names(pair, monkeypatch):
    one, _two = pair
    monkeypatch.setattr(one.app.peers, "listed", lambda: [
        make("1", "Living room", "tv", "192.168.1.20", "upload"), make("2", "Living room", "pc", "192.168.1.21"),
        make("3", "Living room", "tv", "192.168.1.22", "upload"), make("4", "Old TV", "tv", "192.168.1.23")])
    one.app.local.peer._looked = time.monotonic()
    got = devices(one, look=False)["devices"]
    assert [(d["name"], d["type"], d["upload"]) for d in got] == [
        ("Living room \u00b7 .20", "tv", True), ("Living room", "pc", True), ("Living room \u00b7 .22", "tv", True)]


# ------------------------------------------------------------------------------------------------- sending
def test_send_keeps_name_and_date_and_is_checked(pair):
    one, two = pair
    found(one)
    name, data = "Mein Foto \u0928\u092e\u0938\u094d\u0924\u0947 & 100% #1.jpg", os.urandom(700000)
    before = one.app.last_request = 0
    assert send(one, data, name=name) == (200, {"result": "saved", "saved_as": name})
    p = os.path.join(str(two.inbox), name)
    with open(p, "rb") as f:
        assert f.read() == data
    assert int(os.path.getmtime(p) * 1000) == MTIME
    assert send(one, data, name=name)[1]["result"] == "skipped"
    assert send(one, b"other", name=name)[1] == {"result": "renamed", "saved_as": name.replace(".jpg", " (1).jpg")}
    assert send(one, b"", name="empty.txt")[1]["result"] == "saved"
    assert one.app.last_request > before and one.app.tracker.active == 0
    assert os.listdir(str(one.inbox)) == []                                  # nothing is stored on the way
    assert devices(one)["jobs"][B]["state"] == "done"
    lines = await_log(one)
    assert sum("peer event=send result=ok type=pc n=1" in ln for ln in lines) == 4
    assert not [ln for ln in lines if B in ln]                               # never a whole device id in the log
    assert one.app.recent.list()[0]["who"] == "to Study" and one.app.recent.list()[0]["verb"] == "sent"
    theirs = "\n".join(await_log(two))
    assert "verified" in theirs


def test_unknown_id_and_bad_requests(pair):
    one, two = pair
    found(one)
    st, j = send(one, device="c" * 16)
    assert st == 409 and j["reason"] == "gone" and j["stop"] is True and j["retry"] is False
    for q in ({"device": "127.0.0.1"}, {"device": None}, {"name": ""}, {"batch": "x"}, {"batch": "a;1;1\r\nX: y"},
              {"mtime": "soon"}, {"try": "x"}, {"name": "n" * 1001}):
        assert send(one, **q)[0] == 400, q
    c = http.client.HTTPConnection("127.0.0.1", one.port, timeout=10)
    c.putrequest("POST", url())
    c.putheader("X-Ferry-Local", one.app.local.token)
    c.endheaders()
    assert c.getresponse().status == 411
    c.close()
    assert not os.listdir(str(two.inbox)) and one.app.tracker.active == 0


def test_another_device_at_the_address_gets_nothing(pair):
    """Rule 0, clause 2: the id is checked before a byte goes out."""
    one, two = pair
    found(one)
    two.app.device_id = "d" * 16
    st, j = send(one, b"x" * 300000)
    assert st == 409 and j["reason"] in ("wrong_device", "gone") and j["stop"] is True
    assert "doesn't answer any more" in j["message"] and not os.listdir(str(two.inbox))


def open_send(srv, size, first, **q):
    s = socket.create_connection(("127.0.0.1", srv.port), 10)
    s.sendall(("POST %s HTTP/1.1\r\nHost: 127.0.0.1:%d\r\nX-Ferry-Local: %s\r\nContent-Length: %d\r\n\r\n"
               % (url(**q), srv.port, srv.app.local.token, size)).encode() + first)
    return s


def job_when(srv, ok, seconds=10):
    end = time.time() + seconds
    while time.time() < end:
        j = devices(srv, look=False)["jobs"].get(B)
        if j and ok(j):
            return j
        time.sleep(0.02)
    raise AssertionError(j)


def test_cancel_one_at_a_time_and_no_sleep_meanwhile(pair):
    one, two = pair
    found(one)
    s = open_send(one, 5000000, b"x" * 1000000)
    j = job_when(one, lambda j: j["bytes"] >= 700000)
    assert j["state"] == "running" and j["total"] == 5000000 and j["batch"] == "ab12;1;1" and one.app.tracker.active == 1
    st, other = send(one, name="b.jpg")
    assert st == 409 and other["reason"] == "busy"
    t0 = time.monotonic()
    assert one.json("POST", "/local/peer/cancel", json.dumps({"device": B}).encode(), tok(one)) == (200, {"ok": True})
    s.close()
    j = job_when(one, lambda j: j["state"] != "running")
    assert j["reason"] == "cancelled" and j["stop"] is True and time.monotonic() - t0 < 5
    time.sleep(0.2)
    assert os.listdir(str(two.inbox)) == [] and one.app.tracker.active == 0
    assert any("peer event=send result=cancelled type=pc n=0" in ln for ln in await_log(one))
    assert send(one)[0] == 200                                               # and the next one goes


def test_result_is_in_the_list_before_the_page_has_sent_everything(pair, monkeypatch):
    """A browser reads an early answer only at the end of its own sending."""
    one, two = pair
    found(one)
    monkeypatch.setattr(ferry.FerryHandler, "api_upload", lambda h: h.send_json(507, {"reason": "disk_full"}))   # at once, as phones do
    s = open_send(one, 50000000, b"x" * 1000000)
    for _ in range(4):
        s.sendall(b"x" * 300000)
        time.sleep(0.1)
    j = job_when(one, lambda j: j["state"] == "failed")
    assert j["reason"] == "disk_full" and j["message"] == "Study is full." and j["stop"] is True
    s.close()


def test_page_is_asked_to_post_a_broken_off_file_again(pair, monkeypatch):
    one, two = pair
    found(one)
    real = peer.PeerClient._send_once
    lost = []

    def flaky(self, body, used, *a):
        if len(lost) < 2:
            used.append(True)
            body.read(1000)
            lost.append(1)
            raise peer.PeerError("gone", "cut")
        return real(self, body, used, *a)
    monkeypatch.setattr(peer.PeerClient, "_send_once", flaky)
    data = os.urandom(200000)
    for t in ("0", "1"):
        st, j = send(one, data, **{"try": t})
        assert st == 409 and j["retry"] is True and j["stop"] is False
    assert send(one, data, **{"try": "2"})[1]["result"] == "saved"
    lost.clear()
    st, j = send(one, data, name="c.jpg", **{"try": "3"})
    assert j["retry"] is False and j["stop"] is True
    lines = await_log(one)
    assert sum("peer event=send result=failed" in ln for ln in lines) == 1   # only what the person sees as failed
    assert not [ln for ln in lines if "FAILED" in ln.split("\t")[-1]]


@pytest.mark.parametrize("reason,detail,status,text", [
    ("closed", "closed", 503, "Ferry was closed on Mia. Open it there, then try again."), ("busy", "busy", 503, "Mia is busy. Try again in a moment."),
    ("no_access", "no_access", 403, "That phone doesn't allow Ferry to save files."), ("refused", "too_big", 413, "This file is too big for Mia."),
    ("refused", "x", 400, "Mia didn't take it."), ("hash_mismatch", "", 422, "It didn't arrive intact, so it wasn't kept."),
    ("bad_reply", "json", 200, "Mia gave an answer that Ferry doesn't understand. Is Ferry up to date on both?")])
def test_sentences(reason, detail, status, text):
    assert local_peer.message(peer.PeerError(reason, detail, "<b>theirs</b>", status), "Mia", "phone") == text


# ------------------------------------------------------------------------------------------------- the page
def test_hostile_device_name_is_only_text(pair):
    """Rule 0, clause 13: names from other devices reach the page as JSON and are set as text only."""
    one, two = pair
    two.app.pc_name = HOSTILE
    name = found(one)[0]["name"]
    assert "\u202e" not in name and "\t" not in name and name.startswith("<img")
    r, _ = one.req("GET", "/local/peer/devices")
    assert r.getheader("Content-Type").startswith("application/json")
    js = window("app.js")
    html_sinks = re.findall(r"^.*(?:innerHTML|outerHTML|insertAdjacentHTML|document\.write).*$", js, re.M)
    assert len(html_sinks) == 2 and all("qr_svg" in ln for ln in html_sinks)


def test_devices_page_texts():
    html, js = window("page.html"), window("app.js")
    assert html.index('id="nav_status"') < html.index('id="nav_devices"') < html.index('id="nav_folders"')
    for t in ("Phones show up while Ferry is open on their screen.", "To let a phone fetch something later, put it into Ferry outbox.",
              "Keep this window open until it's done.", 'id="tray_line"'):
        assert t in html, t
    for t in ("No other device found. Is Ferry open on it, and is it on the same Wi-Fi?", "Choose the files inside the folder instead.",
              " sent and checked", "Try again", "beforeunload"):
        assert t in js or t in html, t
