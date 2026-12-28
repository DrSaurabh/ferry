"""2.3 Ph40, Ph41 (design 5.2, 5.3; plan 2.5; rule 0 clauses 2, 3, 13): other devices in the Ferry window, /local/peer/*."""
import http.client
import json
import os
import re
import socket
import sys
import time
from urllib.parse import urlencode

import pytest

import ferry
import local_api
import local_peer
import peer
from exif_maker import jpeg_with_thumb
from fs_tree import guard_for
from helpers import ROOT, Srv, await_log, start_ferry_process

sys.path.insert(0, os.path.join(ROOT, "tools"))
import phone_peer  # noqa: E402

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
    assert j == {"looked": False, "devices": [], "jobs": {}, "saves": {}}                # nobody looks at the list: no search
    assert found(one) == [{"id": B, "name": "Study", "type": "pc", "upload": True, "fs": True}]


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


def test_a_pc_that_cannot_save_says_so_and_the_send_stops(pair):
    """CS305: its folder is a plain file now; that is no question of versions."""
    one, two = pair
    found(one)
    os.rmdir(str(two.inbox))
    with open(str(two.inbox), "wb") as f:
        f.write(b"x")
    st, j = send(one)
    assert st == 409 and j["reason"] == "not_saved" and j["stop"] is True and j["retry"] is False
    assert j["message"] == "Study couldn't save the file. Check the folder Ferry saves to there, then try again."


def test_malformed_save_list_is_refused(pair):
    one, _ = pair                                                            # CO312
    assert one.json("POST", "/local/peer/save", b"[" * 100000, tok(one))[0] == 400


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
    ("no_access", "no_access", 403, "That phone doesn't allow Ferry to save files."), ("refused", "too_big", 413, "This file is too large for Mia."),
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


# ------------------------------------------------------------------------------------------------- Ph41: looking inside
ODD = "a&b=c #1 100%+\u6d77 \u0928\u092e\u0938\u094d\u0924\u0947.jpg"
PAGE = b"<script>alert(1)</script>"


@pytest.fixture
def inside(pair, tmp_path):
    """The other PC has a drive T."""
    one, two = pair
    root = tmp_path / "root"
    (root / "Docs" / "Deep").mkdir(parents=True)
    for name, data in ((ODD, jpeg_with_thumb()), ("page.html", PAGE), ("drawing.svg", b"<svg onload='alert(1)'/>"),
                       ("setup.exe", b"MZ not a program"), ("game.apk", b"PK\x03\x04 not an app"), ("film.mp4", bytes(range(256)) * 4000)):
        (root / "Docs" / name).write_bytes(data)
        os.utime(str(root / "Docs" / name), (1600000000, 1600000000))
    g = guard_for(tmp_path, root)
    g.system_drive = g.home = g.profiles_dir = None
    two.app.fsguard = g
    found(one)
    return one, two


def look(srv, what, *p, root="T", headers=None, **q):
    pairs = [("device", q.pop("device", B))] + ([("root", root)] if root else []) + [("p", x) for x in p] + sorted(q.items())
    return srv.req("GET", "/local/peer/%s?%s" % (what, urlencode(pairs)), headers=headers)


def saved(srv, items, **more):
    st, j = srv.json("POST", "/local/peer/save", json.dumps(dict({"device": B, "items": items}, **more)).encode(), tok(srv))
    if st != 200:
        return st, j
    end = time.time() + 15
    while time.time() < end:
        s = devices(srv, look=False)["saves"][B]
        if s["job"] == j["job"] and s["state"] != "running":
            return st, s
        time.sleep(0.03)
    raise AssertionError(s)


def item(*parts, name=None, root="T"):
    return {"root": root, "parts": list(parts), "name": name or parts[-1], "size": 10, "mtime_ms": MTIME}


def test_places_folders_and_small_pictures(inside):
    one, _two = inside
    r, d = look(one, "roots", root=None)
    assert r.status == 200 and "T" in [x["id"] for x in json.loads(d.decode())["roots"]]
    r, d = look(one, "list", "Docs")
    j = json.loads(d.decode())
    assert r.status == 200 and j["path"][-1] == "Docs" and j["total"] == 7 and ODD in [e["name"] for e in j["entries"]]
    assert json.loads(look(one, "list", "Docs", offset="6")[1].decode())["entries"].__len__() == 1
    r, d = look(one, "thumb", "Docs", ODD)
    assert r.status == 200 and d[:2] == b"\xff\xd8" and r.getheader("Content-Type") == "image/jpeg"
    assert r.getheader("X-Content-Type-Options") == "nosniff"
    r, d = look(one, "thumb", "Docs", "page.html")
    assert r.status == 404 and json.loads(d.decode())["message"] == "This isn't there any more."
    lines = await_log(one)
    assert not [ln for ln in lines if "Docs" in ln or "page.html" in ln or B in ln]      # nothing of the other device


def test_only_a_listed_device_and_home_addresses(inside):
    one, two = inside
    for dev in ("c" * 16, "127.0.0.1", ""):
        r, d = look(one, "list", "Docs", device=dev)
        assert r.status == 409 and json.loads(d.decode())["reason"] == "gone"
    assert one.req("GET", "/local/peer/list?device=" + B)[0].status == 400
    assert look(one, "list", "Docs", offset="-1")[0].status == 400
    two.app.device_id = "d" * 16                                    # another device at the address now
    one.app.local.peer._checked.clear()
    r, d = look(one, "list", "Docs")
    assert r.status == 409 and json.loads(d.decode())["reason"] == "wrong_device"
    assert saved(one, [item("Docs", "film.mp4")])[1]["done"] == 0


def test_html_and_svg_stay_attachments(inside):
    """Rule 0, clause 13: a page of another device never runs in the window."""
    one, _two = inside
    for name in ("page.html", "drawing.svg", "setup.exe", "game.apk"):
        r, _d = look(one, "file", "Docs", name, inline="1")
        assert r.status == 200 and r.getheader("Content-Type") == "application/octet-stream"
        assert r.getheader("Content-Disposition") == "attachment"
        assert r.getheader("X-Content-Type-Options") == "nosniff" and r.getheader("Content-Security-Policy") == "sandbox"
    r, d = look(one, "file", "Docs", ODD)
    assert r.getheader("Content-Type") == "image/jpeg" and r.getheader("Content-Disposition") == "inline"
    assert r.getheader("X-Content-Type-Options") == "nosniff" and r.getheader("Content-Security-Policy") == "sandbox"
    assert d == jpeg_with_thumb()


@pytest.mark.parametrize("theirs", ["text/html", "image/svg+xml", "application/xhtml+xml", "text/html; image/png", "", "IMAGE/PNG, text/html"])
def test_type_the_device_names_is_not_believed(inside, monkeypatch, theirs):
    one, _two = inside
    monkeypatch.setattr(ferry, "guess_type", lambda name: theirs)
    r, _d = look(one, "file", "Docs", ODD)
    assert r.getheader("Content-Type") == "application/octet-stream" and r.getheader("Content-Disposition") == "attachment"


def test_film_with_ranges(inside):
    one, _two = inside
    whole = bytes(range(256)) * 4000
    r, d = look(one, "file", "Docs", "film.mp4", headers={"Range": "bytes=1000-1999"})
    assert r.status == 206 and d == whole[1000:2000] and r.getheader("Content-Range") == "bytes 1000-1999/%d" % len(whole)
    assert r.getheader("Content-Type") == "video/mp4" and r.getheader("Accept-Ranges") == "bytes"
    r, d = look(one, "file", "Docs", "film.mp4", headers={"Range": "bytes=0-1,5-6"})
    assert r.status == 200 and d == whole
    assert one.app.tracker.active == 0


# ------------------------------------------------------------------------------------------------- Ph41: saving
def test_save_program_files_are_only_files(inside):
    """Rule 0, clause 9: they lie in the inbox under their names, nothing opens them."""
    one, _two = inside
    names_ = [ODD, "setup.exe", "game.apk"]
    st, s = saved(one, [item("Docs", n) for n in names_])
    assert st == 200 and s["state"] == "done" and s["done"] == 3 and s["failed"] == [] and s["folder"] == "Downloads \u203a Phone"
    assert sorted(os.listdir(str(one.inbox))) == sorted(names_)
    assert (one.inbox / "setup.exe").read_bytes() == b"MZ not a program"
    assert int(os.path.getmtime(str(one.inbox / "game.apk")) * 1000) == MTIME
    assert one.req("GET", "/local/peer/file?device=%s" % B)[0].status in (404, 409)
    assert any("peer event=save result=ok type=pc n=3" in ln for ln in await_log(one))


def test_save_with_a_wrong_hash_keeps_nothing(inside, monkeypatch):
    one, _two = inside
    monkeypatch.setattr(peer.PeerClient, "file_hash", lambda self, loc, size: {"sha256": "0" * 64, "size": size})
    _st, s = saved(one, [item("Docs", "film.mp4")])
    assert s["state"] == "failed" and s["failed"][0]["message"] == "It couldn't be checked, so it wasn't saved."
    assert os.listdir(str(one.inbox)) == []


def test_name_of_the_entry_and_never_its_key_or_a_path(inside):
    one, _two = inside
    _st, s = saved(one, [item("Docs", "setup.exe", name="..\\..\\evil/../x<y>.txt"), item("Docs", "gone.txt")])
    assert s["done"] == 1 and s["failed"][0]["message"] == "This isn't there any more." and s["failed"][0]["i"] == 1
    assert os.listdir(str(one.inbox)) == ["x_y_.txt"]


def test_save_bad_requests_and_many_files(inside):
    one, _two = inside
    for items in (None, [], "x", [{"root": "T"}], [item("Docs", "a")] * 2001):
        assert saved(one, items)[0] == 400
    r, _ = one.req("POST", "/local/peer/save", b"x" * (local_peer.SAVE_BODY_MAX + 1), tok(one))
    assert r.status == 413
    many = [item("Docs", "%04d %s.txt" % (i, "\u0928" * 80)) for i in range(2000)]
    assert len(json.dumps(many, ensure_ascii=False).encode("utf-8")) < local_peer.SAVE_BODY_MAX
    assert saved(one, [item("Docs", "film.mp4")], device="c" * 16)[1]["reason"] == "gone"


def test_one_transfer_per_device_and_cancel_a_save(inside, monkeypatch):
    one, _two = inside
    real = peer.PeerClient.file_hash

    def slow(self, loc, size):
        for _ in range(100):
            if self._cancelled():
                raise peer.PeerError("cancelled")
            time.sleep(0.05)
        return real(self, loc, size)
    monkeypatch.setattr(peer.PeerClient, "file_hash", slow)
    body = json.dumps({"device": B, "items": [item("Docs", "film.mp4")]}).encode()
    assert one.json("POST", "/local/peer/save", body, tok(one))[0] == 200
    assert one.json("POST", "/local/peer/save", body, tok(one))[1]["reason"] == "busy"
    assert send(one)[1]["reason"] == "busy"
    assert one.json("POST", "/local/peer/cancel", json.dumps({"device": B}).encode(), tok(one))[0] == 200
    end = time.time() + 5
    while devices(one, look=False)["saves"][B]["state"] == "running" and time.time() < end:
        time.sleep(0.02)
    assert devices(one, look=False)["saves"][B]["state"] == "cancelled" and os.listdir(str(one.inbox)) == []


@pytest.mark.parametrize("label,shown", [("Downloads/Phone", "Downloads \u203a Phone"), ("Downloads\\Phone", "Downloads \u203a Phone"),
                                         ("D:\\Family\\In", "D:\\Family\\In"), ("/home/me/in", "/home/me/in")])
def test_real_folder_in_the_message(label, shown):
    assert local_peer.folder_label(label) == shown


# ------------------------------------------------------------------------------------------------- Ph41: Send files here
def test_send_into_a_folder_of_the_other_pc(inside, tmp_path):
    one, two = inside
    st, j = one.json("POST", url(name="new.txt", root="T") + "&p=Docs&p=Deep", b"hello", tok(one))
    assert (st, j["result"]) == (200, "saved") and (tmp_path / "root" / "Docs" / "Deep" / "new.txt").read_bytes() == b"hello"
    assert os.listdir(str(two.inbox)) == []
    st, j = one.json("POST", url(name="new.txt", root="T") + "&p=nowhere", b"hello", tok(one))
    assert st == 409 and j["stop"] is True and j["reason"] == "refused"
    assert j["message"] == ferry.fsguard.MSG_BAD_DEST or "folder" in j["message"]             # the other PC's own words


def test_a_phone_has_no_folders_to_choose(inside, monkeypatch):
    one, two = inside
    there = one.app.peers.get(B)._replace(type="phone", capabilities=("upload", "fs"))
    monkeypatch.setattr(one.app.peers, "get", lambda _id: there)
    st, j = one.json("POST", url(root="T") + "&p=Docs", b"hello", tok(one))
    assert st == 409 and j["stop"] is True and os.listdir(str(two.inbox)) == []


def test_keys_of_a_phone(tmp_path, monkeypatch):
    """PC-P: photos have keys, two have the same name; the page sends the key back and saves under the name."""
    monkeypatch.setenv("FERRY_CI", "1")
    (tmp_path / "me").mkdir()
    (tmp_path / "phone").mkdir()
    me = Srv(tmp_path / "me")
    me.app.device_id = A
    p = start_ferry_process(tmp_path / "phone", "--port=0", "--discovery-port=off", "--test-id", B, "--device-type", "phone",
                            "--fs-test-root", phone_peer.phone_tree(tmp_path / "tree"), "--test-note", "partial")
    try:
        me.app.peers.test_peers = (("127.0.0.1", p.port),)
        d = found(me)[0]
        assert d["type"] == "phone" and d["fs"] is True and d["upload"] is True
        j = json.loads(look(me, "list", "all", root="photos")[1].decode())
        assert j["note"] == "partial" and all(e["key"] != e["name"] for e in j["entries"])
        twins = [e for e in j["entries"] if e["name"] == "IMG_0001.jpg"]
        assert len(twins) == 2
        _st, s = saved(me, [{"root": "photos", "parts": ["all", e["key"]], "name": e["name"], "size": e["size"],
                             "mtime_ms": e["mtime_ms"]} for e in twins])
        assert s["done"] == 2 and sorted(os.listdir(str(me.inbox))) == ["IMG_0001 (1).jpg", "IMG_0001.jpg"]
    finally:
        p.close()
        me.close()


def test_inside_page_texts():
    html, js = window("page.html"), window("app.js")
    for t in ("Look inside", "Save to this PC", "Send files here"):
        assert ">%s<" % t in html, t
    assert "Tick it and choose Save to this PC." in js and "e.key != null ? e.key : e.name" in js
    for note in ("no_access", "partial", "own_files_only", "no_location"):
        assert "    %s: \"" % note in js
