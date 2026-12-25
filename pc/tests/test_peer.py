"""2.3 Ph39 (plan 2.4, design 5.1; rule 0 clauses 1, 2, 3, 5, 8): peer.py against real Ferrys and against broken ones."""
import hashlib
import io
import json
import os
import socket
import threading
import time

import pytest

import ferry
import homenet
import peer
from fs_tree import guard_for
from helpers import await_log, start_ferry_process

A, B = "aaaaaaaaaaaaaaaa", "bbbbbbbbbbbbbbbb"
OWN = {"id": A, "name": "Mia’s PC"}
MTIME = 1700000000000


@pytest.fixture(autouse=True)
def quick(monkeypatch):
    monkeypatch.setattr(peer, "PAUSES_S", (0.05, 0.05, 0.05))
    monkeypatch.setattr(peer, "BUSY_S", 0.05)


def client(port, id_=B, find=None, host="127.0.0.1"):
    return peer.PeerClient(peer.Peer(id_, "Study", "pc", host, port, "", ()), OWN, lambda ip: ip == "127.0.0.1", find)


@pytest.fixture
def other(srv, tmp_path):
    """The other PC, with a drive T."""
    root = tmp_path / "root"
    (root / "Docs").mkdir(parents=True)
    (root / "Docs" / "a & b.txt").write_bytes(b"hello " * 100000)
    os.utime(str(root / "Docs" / "a & b.txt"), (1600000000, 1600000000))
    g = guard_for(tmp_path, root)
    g.system_drive = g.home = g.profiles_dir = None
    srv.app.fsguard = g
    srv.app.device_id = B
    return srv


@pytest.fixture
def ferrys(tmp_path, monkeypatch):
    """Real ferry.py processes, each with its own id (CP321)."""
    monkeypatch.setenv("FERRY_CI", "1")
    made = []

    def start(id_, *extra):
        d = tmp_path / ("ferry%d" % len(made))
        d.mkdir()
        p = start_ferry_process(d, "--port=0", "--discovery-port=off", "--test-id", id_, *extra)
        made.append(p)
        return p
    yield start
    for p in made:
        p.close()


def leftovers(folder):
    return [n for n in os.listdir(str(folder)) if n.startswith(".ferry-") or n.endswith(".part")]


# ------------------------------------------------------------------------------------------------- sending
def test_send_keeps_name_and_date(ferrys):
    """Rule 0, clause 3, between two real programs; the receiver sees X-Ferry-To, the batch and who sent it."""
    p = ferrys(B)
    data, seen = os.urandom(3 << 20), []
    res = client(p.port).send(io.BytesIO(data), len(data), "Été 海.jpg", MTIME, "ab12;1;1", on_bytes=seen.append)
    f = p.inbox / "Été 海.jpg"
    assert res["result"] == "saved" and res["saved_as"] == f.name and res["verified"] and res["loc"]["root"] == "inbox"
    assert f.read_bytes() == data and abs(f.stat().st_mtime - MTIME / 1000) < 2
    assert seen[-1] == len(data) and seen == sorted(seen)
    assert client(p.port).send(io.BytesIO(data), len(data), "Été 海.jpg", MTIME, "ab13;1;1")["result"] == "skipped"
    assert client(p.port).send(io.BytesIO(b""), 0, "Été 海.jpg", MTIME, "ab14;1;1")["result"] == "renamed"
    assert any("Mia’s PC" in ln and "saved" in ln for ln in await_log(p.port, p.log_path))


def test_every_request_says_whom_it_means(other, monkeypatch):
    got = []
    real = ferry.FerryHandler._dispatch

    def spy(h, method):
        got.append((h.path.partition("?")[0], h.headers.get("X-Ferry-To"), h.headers.get("X-Ferry-Batch"),
                    h.headers.get("X-Ferry-Device-Type")))
        real(h, method)
    monkeypatch.setattr(ferry.FerryHandler, "_dispatch", spy)
    c = client(other.port)
    c.send(io.BytesIO(b"abc"), 3, "a.txt", None, "ab12;1;2")
    c.get_json("fs/roots", None)
    assert [g[0] for g in got] == ["/api/v1/info", "/api/v1/upload", "/api/v1/fs/roots"]
    assert {g[1] for g in got} == {B} and got[1][2] == "ab12;1;2" and {g[3] for g in got} == {"pc"}


def test_into_a_folder_of_the_other_pc(other):
    loc = {"root": "T", "parts": ["Docs"]}
    assert client(other.port).send(io.BytesIO(b"abc"), 3, "n.txt", MTIME, "a;1;1", loc)["loc"] == {
        "root": "T", "parts": ["Docs", "n.txt"]}
    with pytest.raises(peer.PeerError) as e:
        client(other.port).send(io.BytesIO(b"abc"), 3, "n.txt", MTIME, "a;1;1", {"root": "T", "parts": ["Gone"]})
    assert (e.value.reason, e.value.detail, e.value.status) == ("refused", "bad_destination", 409) and e.value.text


def test_another_device_at_the_old_address_gets_nothing(ferrys):
    """Rule 0, clause 2."""
    p = ferrys("cccccccccccccccc")
    body = io.BytesIO(b"secret")
    with pytest.raises(peer.PeerError) as e:
        client(p.port).send(body, 6, "a.txt", MTIME, "a;1;1")
    assert e.value.reason == "wrong_device" and body.tell() == 0 and os.listdir(str(p.inbox)) == []
    c = client(p.port)                                       # it took the address over after `info`
    c._checked = time.monotonic()
    with pytest.raises(peer.PeerError) as e:
        c.send(io.BytesIO(b"secret"), 6, "a.txt", MTIME, "a;1;1")
    assert e.value.reason == "wrong_device" and os.listdir(str(p.inbox)) == []
    with pytest.raises(peer.PeerError) as e:
        client(p.port).get_json("fs/roots", None)
    assert e.value.reason == "wrong_device"


def test_found_again_by_id_at_its_new_address(ferrys):
    """Its old address belongs to another device now: the file goes to the wanted one, wherever it is."""
    p, wrong = ferrys(B), ferrys("cccccccccccccccc")
    there = peer.Peer(B, "Study", "pc", "127.0.0.1", p.port, "", ())
    c = client(wrong.port, find=lambda i: there if i == B else None)
    assert c.send(io.BytesIO(b"abc"), 3, "a.txt", MTIME, "a;1;1")["result"] == "saved"
    assert os.listdir(str(p.inbox)) == ["a.txt"] and os.listdir(str(wrong.inbox)) == []


def test_a_damaged_send_is_sent_once_more(ferrys):
    ok, bad = ferrys(B, "--test-flip-hash=1"), ferrys(B, "--test-flip-hash=2")
    assert client(ok.port).send(io.BytesIO(b"abc"), 3, "a.txt", MTIME, "a;1;1")["result"] == "saved"
    with pytest.raises(peer.PeerError) as e:
        client(bad.port).send(io.BytesIO(b"abc"), 3, "a.txt", MTIME, "a;1;1")
    assert e.value.reason == "hash_mismatch" and os.listdir(str(bad.inbox)) == []


class Stream:
    """A body that can't go back, like the window's."""

    def __init__(self, data):
        self.f = io.BytesIO(data)

    def read(self, n):
        return self.f.read(n)


def test_a_body_that_cannot_go_back_is_sent_once(ferrys):
    bad = ferrys(B, "--test-flip-hash=1")
    with pytest.raises(peer.PeerError) as e:
        client(bad.port).send(Stream(b"abc"), 3, "a.txt", MTIME, "a;1;1")
    assert e.value.reason == "hash_mismatch" and os.listdir(str(bad.inbox)) == []


def test_the_reason_of_an_early_refusal_arrives(ferrys):
    """The answer comes while the file is still being sent; also on Windows (B454)."""
    p = ferrys(B, "--test-free-bytes=%d" % (70 << 20))
    for _ in range(3):
        with pytest.raises(peer.PeerError) as e:
            client(p.port).send(io.BytesIO(bytes(80 << 20)), 80 << 20, "big.bin", MTIME, "a;1;1")
        assert (e.value.reason, e.value.status) == ("disk_full", 507)
    assert os.listdir(str(p.inbox)) == []


def test_a_source_that_ends_early_leaves_nothing(ferrys):
    p = ferrys(B)
    with pytest.raises(peer.PeerError) as e:
        client(p.port).send(io.BytesIO(b"x" * 1000), 2000, "short.bin", MTIME, "a;1;1")
    assert e.value.reason == "source"
    await_log(p.port, p.log_path)
    deadline = time.time() + 5
    while os.listdir(str(p.inbox)) and time.time() < deadline:
        time.sleep(0.05)
    assert os.listdir(str(p.inbox)) == []


def test_cancel_while_sending(ferrys):
    p, sent = ferrys(B), []
    with pytest.raises(peer.PeerError) as e:
        client(p.port).send(io.BytesIO(bytes(8 << 20)), 8 << 20, "c.bin", MTIME, "a;1;1", on_bytes=sent.append,
                            cancelled=lambda: bool(sent))
    assert e.value.reason == "cancelled"
    deadline = time.time() + 5
    while os.listdir(str(p.inbox)) and time.time() < deadline:
        time.sleep(0.05)
    assert os.listdir(str(p.inbox)) == []


# ------------------------------------------------------------------------------------------------- broken devices
class Fake:
    """Answers with raw bytes per path; `info` is that of device B. Counts what was asked."""

    def __init__(self, answers):
        self.answers, self.asked = dict(answers), []
        self.answers.setdefault("info", lambda n: ok({"app": "ferry", "id": B, "device_type": "phone"}))
        self.s = socket.socket()
        self.s.bind(("127.0.0.1", 0))
        self.s.listen(16)
        self.port = self.s.getsockname()[1]
        threading.Thread(target=self.run, daemon=True).start()

    def run(self):
        while True:
            try:
                c, _ = self.s.accept()
            except OSError:
                return
            threading.Thread(target=self.one, args=(c,), daemon=True).start()

    def one(self, c):
        try:
            got = b""
            while b"\r\n\r\n" not in got:
                b = c.recv(65536)
                if not b:
                    return
                got += b
            what = got.split(b" ")[1].decode().partition("?")[0].replace("/api/v1/", "")
            self.asked.append(what)
            data = self.answers[what](self.asked.count(what))
            c.sendall(data)
            c.shutdown(socket.SHUT_WR)
            c.settimeout(2)
            while c.recv(65536):
                pass
        except OSError:
            pass
        finally:
            c.close()

    def close(self):
        try:
            self.s.shutdown(socket.SHUT_RDWR)                # Linux: closing alone doesn't end a waiting accept
        except OSError:
            pass
        self.s.close()


def raw(status, body=b"", **headers):
    head = ["HTTP/1.1 %d X" % status] + ["%s: %s" % (k.replace("_", "-"), v) for k, v in headers.items()]
    return "\r\n".join(head).encode() + b"\r\n\r\n" + body


def ok(j, status=200):
    body = json.dumps(j).encode()
    return raw(status, body, Content_Length=len(body))


@pytest.fixture
def fake():
    made = []

    def make(**answers):
        made.append(Fake({k.replace("fs_", "fs/"): v for k, v in answers.items()}))
        return made[-1]
    yield make
    for f in made:
        f.close()


def test_a_redirect_is_not_followed(fake):
    """Rule 0, clause 8."""
    trap = fake()
    to = "http://127.0.0.1:%d/api/v1/fs/roots" % trap.port
    f = fake(fs_roots=lambda n: raw(302, Location=to, Content_Length=0),
             fs_file=lambda n: raw(301, Location=to, Content_Length=0),
             upload=lambda n: raw(307, Location=to, Content_Length=0))
    for ask in (lambda c: c.get_json("fs/roots", None), lambda c: c.open("fs/file", {"root": "T", "parts": ["a"]}),
                lambda c: c.send(io.BytesIO(b"abc"), 3, "a", None, "a;1;1")):
        with pytest.raises(peer.PeerError) as e:
            ask(client(f.port))
        assert e.value.reason == "bad_reply"
    assert trap.asked == []


def test_a_foreign_address_is_never_contacted(monkeypatch):
    """Rule 0, clause 8: numbers of the home network only, no names, and no proxy."""
    calls = []
    monkeypatch.setattr(socket, "create_connection", lambda *a, **k: calls.append(a))
    hn = homenet.HomeNets(adapters=[homenet.Adapter("Wi-Fi", "", 71, True, "192.168.1.20", 24, True)])
    peers = peer.Peers(lambda: OWN, hn)
    for host in ("8.8.8.8", "192.168.2.5", "169.254.1.1", "100.64.0.9", "example.com", "127.0.0.1", "::1", ""):
        with pytest.raises(peer.PeerError) as e:
            peers.client(peer.Peer(B, "x", "pc", host, 8765, "", ())).info()
        assert (e.value.reason, e.value.detail) == ("refused", "not_home_network"), host
    assert calls == []


def test_no_proxy(other, monkeypatch):
    for k in ("http_proxy", "HTTP_PROXY", "all_proxy"):
        monkeypatch.setenv(k, "http://127.0.0.1:9")
    assert client(other.port).info()["id"] == B


@pytest.mark.parametrize("answer", [
    raw(200, b"[1]", Content_Length=3), raw(200, b"{", Content_Length=1), b"nonsense\r\n\r\n", ok({"app": "other", "id": B}),
    raw(200, b"\xff", Content_Length=1), ok({}, 500)])
def test_strange_answers(fake, answer):
    with pytest.raises(peer.PeerError) as e:
        client(fake(info=lambda n: answer).port).info()
    assert e.value.reason == "bad_reply"


def test_a_list_without_end_is_cut(fake, monkeypatch):
    monkeypatch.setattr(peer, "MAX_JSON", 1000)
    with pytest.raises(peer.PeerError) as e:
        client(fake(fs_list=lambda n: raw(200, b" " * 5000)).port).get_json("fs/list", None)
    assert (e.value.reason, e.value.detail) == ("bad_reply", "too_long")


def test_an_answer_that_drips_is_not_waited_for(monkeypatch):
    """The limit is for the whole call: a byte now and then doesn't stretch it."""
    monkeypatch.setattr(peer, "INFO_S", 0.5)
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    s.listen(1)

    def drip():
        c, _ = s.accept()
        try:
            for b in b"HTTP/1.1 200 OK\r\nContent-Length: 500\r\n\r\n" + b" " * 500:
                c.sendall(bytes([b]))
                time.sleep(0.05)
        except OSError:
            pass
        c.close()
    threading.Thread(target=drip, daemon=True).start()
    t0 = time.monotonic()
    with pytest.raises(peer.PeerError) as e:
        client(s.getsockname()[1]).info()
    s.close()
    assert (e.value.reason, e.value.detail) == ("gone", "timeout") and time.monotonic() - t0 < 2


def test_nobody_there():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    with pytest.raises(peer.PeerError) as e:
        client(port).send(io.BytesIO(b"abc"), 3, "a", None, "a;1;1")
    assert e.value.reason == "gone"


def test_an_upload_answered_with_nonsense_does_not_count(fake):
    f = fake(upload=lambda n: ok({"result": "fine"}))
    with pytest.raises(peer.PeerError) as e:
        client(f.port).send(io.BytesIO(b"abc"), 3, "a", None, "a;1;1")
    assert e.value.reason == "bad_reply"


# ------------------------------------------------------------------------------------------------- fetching
def fetching(tmp_path, c, name="a & b.txt", mtime_ms=1600000000000, parts=("Docs", "a & b.txt"), **kw):
    """fetch() into an inbox of its own through ferry.receive_from_peer; -> (inbox folder, call)."""
    folder = tmp_path / "mine"
    folder.mkdir(exist_ok=True)
    app = ferry.AppContext(inbox=ferry.Inbox(str(folder), **kw))
    item = {"root": "T", "parts": list(parts), "name": name, "size": 1, "mtime_ms": mtime_ms}
    return folder, lambda: peer.fetch(c, item, lambda *a: ferry.receive_from_peer(app, *a), lambda n: None, lambda: False)


def test_fetch(other, tmp_path):
    folder, go = fetching(tmp_path, client(other.port))
    assert go()["result"] == "saved"
    f = folder / "a & b.txt"
    assert f.read_bytes() == b"hello " * 100000 and abs(f.stat().st_mtime - 1600000000) < 2
    assert go()["result"] == "skipped" and os.listdir(str(folder)) == ["a & b.txt"]


def test_a_wrong_hash_keeps_nothing(other, tmp_path):
    """Rule 0, clause 1: wrong once -> fetched once more; wrong twice -> not saved."""
    folder, go = fetching(tmp_path, client(other.port))
    other.app.inbox.flip_down = 2
    with pytest.raises(peer.PeerError) as e:
        go()
    assert e.value.reason == "hash_mismatch" and os.listdir(str(folder)) == []
    other.app.inbox.flip_down = 1
    assert go()["result"] == "saved"


def test_compared_before_the_duplicate_check(other, tmp_path):
    """The same bytes are here already; a hash that doesn't fit is still no "already there"."""
    folder, go = fetching(tmp_path, client(other.port))
    go()
    other.app.inbox.flip_down = 2
    with pytest.raises(peer.PeerError):
        go()
    assert os.listdir(str(folder)) == ["a & b.txt"]


def test_a_device_without_a_hash_is_not_trusted(fake, tmp_path):
    f = fake(fs_file=lambda n: raw(200, b"abc", Content_Length=3), fs_hash=lambda n: ok({"reason": "not_found"}, 404))
    folder, go = fetching(tmp_path, client(f.port))
    with pytest.raises(peer.PeerError) as e:
        go()
    assert e.value.reason == "hash_mismatch" and os.listdir(str(folder)) == [] and f.asked.count("fs/file") == 2


def test_a_cut_in_the_middle_of_a_file(fake, tmp_path):
    """Rule 0, clause 5: tried from the start 3 times, then nothing is left here."""
    f = fake(fs_file=lambda n: raw(200, b"x" * 300000, Content_Length=1000000))
    folder, go = fetching(tmp_path, client(f.port))
    with pytest.raises(peer.PeerError) as e:
        go()
    assert e.value.reason == "gone" and os.listdir(str(folder)) == [] and f.asked.count("fs/file") == 4
    data = b"y" * 1000000
    sha = hashlib.sha256(data).hexdigest()
    f = fake(fs_file=lambda n: raw(200, data[:300000] if n == 1 else data, Content_Length=len(data)),
             fs_hash=lambda n: ok({"sha256": sha, "size": len(data), "mtime_ns": 1}))
    folder, go = fetching(tmp_path, client(f.port))
    assert go()["result"] == "saved" and leftovers(folder) == []


def test_a_slow_hash(fake, tmp_path, monkeypatch):
    """Slow is fine within the limit; no answer in time is asked once more, then nothing is kept."""
    sha = hashlib.sha256(b"abc").hexdigest()

    def slow(first_only):
        def answer(n):
            if n == 1 or not first_only:
                time.sleep(0.8)
            return ok({"sha256": sha, "size": 3, "mtime_ns": 1})
        return answer
    files = {"fs_file": lambda n: raw(200, b"abc", Content_Length=3)}
    folder, go = fetching(tmp_path, client(fake(fs_hash=slow(False), **files).port))
    assert go()["result"] == "saved"
    (folder / "a & b.txt").unlink()
    monkeypatch.setattr(peer, "hash_wait", lambda size: 0.3)
    f = fake(fs_hash=slow(True), **files)
    folder, go = fetching(tmp_path, client(f.port))
    assert go()["result"] == "saved" and f.asked.count("fs/hash") == 2 and f.asked.count("fs/file") == 1
    (folder / "a & b.txt").unlink()
    monkeypatch.setattr(peer, "NEW_TRIES", 1)
    folder, go = fetching(tmp_path, client(fake(fs_hash=slow(False), **files).port))
    with pytest.raises(peer.PeerError) as e:
        go()
    assert e.value.reason == "gone" and os.listdir(str(folder)) == []


def test_hash_wait():
    assert peer.hash_wait(0) == 30 and peer.hash_wait(2_000_000_000) == 230


def test_this_pc_is_full(other, tmp_path):
    folder, go = fetching(tmp_path, client(other.port), free_override=1000)
    with pytest.raises(peer.PeerError) as e:
        go()
    assert e.value.reason == "disk_full" and os.listdir(str(folder)) == []


def test_a_name_from_another_device_stays_inside(other, tmp_path):
    folder, go = fetching(tmp_path, client(other.port), name="..\\..\\evil/../x.txt")
    res = go()
    assert os.listdir(str(folder)) == [res["saved_as"]] and not set("/\\") & set(res["saved_as"])


def test_open_with_a_range(other):
    with client(other.port).open("fs/file", {"root": "T", "parts": ["Docs", "a & b.txt"]}, "bytes=0-4") as r:
        assert (r.status, r.read()) == (206, b"hello")
    with pytest.raises(peer.PeerError) as e:
        client(other.port).open("fs/file", {"root": "T", "parts": ["gone"]})
    assert (e.value.reason, e.value.detail) == ("refused", "not_found")


# ------------------------------------------------------------------------------------------------- jobs
class Tracker:
    n = most = 0

    def begin(self):
        self.n += 1
        self.most = max(self.most, self.n)

    def end(self):
        self.n -= 1


def jobs_for(tmp_path, port):
    folder = tmp_path / "mine"
    folder.mkdir(exist_ok=True)
    app, log, t = ferry.AppContext(inbox=ferry.Inbox(str(folder))), [], Tracker()
    j = peer.PeerJobs(lambda p: client(port), lambda *a: ferry.receive_from_peer(app, *a), t, log.append)
    return j, folder, log, t


def item(*parts, name=None):
    return {"root": "T", "parts": list(parts), "name": name or parts[-1], "size": 600000, "mtime_ms": None}


def finished(jobs):
    deadline = time.time() + 20
    while time.time() < deadline:
        if all(j["state"] != "running" for j in jobs.status()):
            return jobs.status()
        time.sleep(0.02)
    raise AssertionError(jobs.status())


PEER_B = peer.Peer(B, "Study", "pc", "127.0.0.1", 1, "", ())


def test_a_job(other, tmp_path):
    jobs, folder, log, t = jobs_for(tmp_path, other.port)
    id_ = jobs.save(PEER_B, [item("Docs", "a & b.txt"), item("Docs", "gone.txt")])
    s, = finished(jobs)
    assert (s["job"], s["state"], s["done"], s["n"], s["bytes"]) == (id_, "failed", 1, 2, 600000)
    assert s["failed"] == [{"name": "gone.txt", "reason": "refused", "i": 1}]
    assert os.listdir(str(folder)) == ["a & b.txt"] and (t.n, t.most) == (0, 1)
    assert len(log) == 1 and log[0].startswith("peer event=save result=failed type=pc n=1 ms=") and "gone.txt" not in log[0]
    jobs.save(PEER_B, [item("Docs", "a & b.txt")])
    assert [s["state"] for s in finished(jobs)] == ["done"] and " result=ok " in log[1]


def test_one_job_per_device_and_cancel(fake, tmp_path):
    f = fake(fs_file=lambda n: time.sleep(5) or b"")
    jobs, folder, log, t = jobs_for(tmp_path, f.port)
    jobs.save(PEER_B, [item("a"), item("b")])
    with pytest.raises(peer.PeerError) as e:
        jobs.save(PEER_B, [item("c")])
    assert e.value.reason == "busy"
    deadline = time.time() + 5
    while "fs/file" not in f.asked and time.time() < deadline:
        time.sleep(0.02)
    t0 = time.time()
    jobs.cancel("nobody")
    jobs.cancel(B)
    s, = finished(jobs)
    assert s["state"] == "cancelled" and time.time() - t0 < 3 and os.listdir(str(folder)) == [] and t.n == 0
    assert " result=cancelled " in log[0]


@pytest.mark.parametrize("items", [None, [], [{}], [dict(item("a"), parts=[])], [dict(item("a"), parts="a")],
                                   [dict(item("a"), size="1")], [dict(item("a"), name="")], [item("a")] * 2001])
def test_bad_items(tmp_path, items):
    jobs, _folder, _log, t = jobs_for(tmp_path, 1)
    with pytest.raises(peer.PeerError):
        jobs.save(PEER_B, items)
    assert jobs.status() == [] and t.n == 0


# ------------------------------------------------------------------------------------------------- finding
def test_search_over_real_datagrams(other):
    """Loopback instead of a home network: the replies of the real responder, `info` of the real server."""
    r = ferry.DiscoveryResponder(0, lambda: {"name": "Study", "port": other.port, "id": B}, other.console, None)
    assert r.start()
    try:
        def look(own_id):
            return peer.discover(own_id, [("127.0.0.1", "127.0.0.1")], 0.8, lambda ip: ip == "127.0.0.1", port=r.bound_port)
        p, = look(A)
        assert (p.id, p.type, p.host, p.port) == (B, "pc", "127.0.0.1", other.port) and "upload" in p.capabilities
        assert look(B) == []                                 # its own reply
        assert peer.discover(A, [("127.0.0.1", "127.0.0.1")], 0.5, lambda ip: False, port=r.bound_port) == []
        other.app.device_id = None                           # as 2.2 answers: no id, so not listed
        assert look(A) == []
    finally:
        r.stop()


def test_peers_keep_their_order(fake):
    def device(id_, name):
        return fake(info=lambda n: ok({"app": "ferry", "id": id_, "device_type": "tv", "name": name, "capabilities": ["fs", 3]}))
    one, two = device(B, "One"), device("cccccccccccccccc", "  T‮wo  ")
    hn = homenet.HomeNets(adapters=[])
    peers = peer.Peers(lambda: OWN, hn, [("127.0.0.1", two.port)])
    assert [p.name for p in peers.refresh()] == ["Two"] and peers.listed()[0].capabilities == ("fs",)
    peers.test_peers = (("127.0.0.1", one.port), ("127.0.0.1", two.port))
    assert [p.name for p in peers.refresh()] == ["Two", "One"]
    assert peers.find(B).name == "One" and peers.get("0" * 16) is None
    one.close()
    assert [p.name for p in peers.refresh()] == ["Two"] and peers.get(B) is None


def test_broadcast_addresses():
    ad = homenet.Adapter
    hn = homenet.HomeNets(adapters=[ad("Wi-Fi", "", 71, True, "192.168.1.20", 24, True), ad("LAN", "", 6, True, "10.1.2.3", 8, True),
                                    ad("WireGuard", "", 6, True, "10.9.0.2", 24, True), ad("Old", "", 6, False, "192.168.7.2", 24, True)])
    assert hn.broadcasts() == [("192.168.1.20", "192.168.1.255"), ("10.1.2.3", "10.1.2.255")]
    assert homenet.HomeNets(reader=lambda: None, own_addresses=lambda: ["192.168.1.20"]).broadcasts() == [
        ("192.168.1.20", "192.168.1.255")]
    assert homenet.HomeNets(adapters=[]).broadcasts() == []


def test_the_app_has_its_peers(srv):
    srv.app.device_id = A
    assert srv.app.peers.own()["id"] == A and srv.app.peers.listed() == [] and srv.app.peer_jobs.status() == []
    assert not srv.app.peers.is_home("127.0.0.1")
