"""Ferry 2.3: this PC as the client of another Ferry (design 5.1, plan 2.4). Python standard library only.

Finds other devices, sends files to them and fetches files from them. Rule 0 as it holds here:
* only addresses of the home network, given as numbers (no name lookup), no proxy, no redirect;
* `info` must answer with the wanted id before anything is sent or fetched, and again after every lost connection;
  `X-Ferry-To` goes with every request;
* a sent file carries its SHA-256, a fetched one is compared with the device's `fs/hash` before it gets a name here.
Nothing in this module writes a file: fetched bytes go to the `receive` function that ferry.py gives (its Inbox).
"""
from __future__ import annotations

import collections
import concurrent.futures
import hashlib
import http.client
import io
import json
import re
import secrets
import select
import socket
import threading
import time
from typing import Callable, Dict, List, NamedTuple, Optional, Tuple
from urllib.parse import quote, urlencode

import names

DISCOVERY_PORT = 8765
DISCOVERY_SENDS = 3
DISCOVERY_GAP_S = 0.3
DISCOVERY_LISTEN_S = 2.0
MAX_FOUND = 64                          # addresses asked for `info` after one search
TYPES = ("pc", "phone", "tv")
CONNECT_S = 5.0
INFO_S = 5.0
JSON_S = 30.0                           # a list
STALL_S = 60.0                          # silence in the middle of a file
CHECKED_S = 10.0                        # so long an answer of `info` counts before the next file
NEW_TRIES = 3                           # after a lost connection, from the start of the file
PAUSES_S = (1.0, 2.0, 4.0)
BUSY_S = 5.0
CHUNK = 256 << 10
MAX_JSON = 8 << 20
SAVE_MAX_ITEMS = 2000
RX_SHA256 = re.compile(r"[0-9a-f]{64}")
# reasons after which the file is tried again; everything else ends it
AWAY = ("gone", "busy", "closed", "wrong_device")


class Peer(NamedTuple):
    id: str
    name: str
    type: str
    host: str
    port: int
    version: str
    capabilities: tuple


class PeerError(Exception):
    """reason: gone | busy | closed | wrong_device | hash_mismatch | disk_full | no_access | bad_reply | refused |
    cancelled | source (the file to send couldn't be read) | not_saved. `detail` is the device's own reason code, `text`
    its message; both come from the other device, so they are shown as text only."""

    def __init__(self, reason: str, detail: str = "", text: str = "", status: int = 0):
        super().__init__(reason if not detail else "%s (%s)" % (reason, detail))
        self.reason, self.detail, self.text, self.status = reason, detail, text, status


def hash_wait(size: int) -> float:
    """Seconds for a whole `fs/hash` call, and for the answer after an upload: the other side reads the file first."""
    return 30.0 + max(size, 0) // 10_000_000


def event_line(event: str, result: str, type_: str, n: int, ms: int, reason: str = "") -> str:
    """The `peer` row of the log catalogue; never a name or path of a file."""
    return "peer event=%s result=%s type=%s n=%d ms=%d%s" % (event, result, type_, n, ms, " reason=" + reason if reason else "")


def _error(status: int, body: bytes) -> PeerError:
    try:
        j = json.loads(body.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        j = None
    j = j if isinstance(j, dict) else {}
    detail = j.get("reason") if isinstance(j.get("reason"), str) else ""
    text = j.get("message") if isinstance(j.get("message"), str) else ""
    detail, text = detail[:40], text[:300]
    if status == 409 and detail == "wrong_device":
        reason = "wrong_device"
    elif status == 422:
        reason = "hash_mismatch"
    elif status == 503:
        reason = "closed" if detail == "closed" else "busy"
    elif status == 507:
        reason = "disk_full"
    elif status == 403 and detail == "no_access":
        reason = "no_access"
    elif 400 <= status < 500:
        reason = "refused"
    elif status == 500 and j.get("result") == "error":      # the PC took the bytes but its disk or folder didn't
        reason = "not_saved"
    else:                                                   # also every 3xx: a redirect is never followed
        reason = "bad_reply"
    return PeerError(reason, detail, text, status)


# ----------------------------------------------------------------------------------------- finding devices
def _replies(broadcasts, timeout: float, port: int, name: str = "") -> List[Tuple[str, int]]:
    """(address, port) of every Ferry that answered a search from this PC's home adapters. Its id is asked by `info`."""
    nonce = secrets.token_hex(8)
    ask = json.dumps({"app": "ferry", "q": "discover", "protocol": 2, "nonce": nonce, "device_type": "pc", "name": name},
                     ensure_ascii=False).encode("utf-8", "replace")
    socks, found = [], []
    try:
        for own, broadcast in broadcasts:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            try:
                s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
                s.bind((own, 0))
                s.setblocking(False)
            except OSError:
                s.close()
                continue
            socks.append((s, broadcast))
        start, sent = time.monotonic(), 0
        while socks:
            now = time.monotonic() - start
            if now >= timeout:
                break
            if sent < DISCOVERY_SENDS and now >= sent * DISCOVERY_GAP_S:
                sent += 1
                for s, broadcast in socks:
                    for to in dict.fromkeys((broadcast, "255.255.255.255")):
                        try:
                            s.sendto(ask, (to, port))
                        except OSError:
                            pass
            wait = min(timeout - now, 0.05 if sent < DISCOVERY_SENDS else 0.25)
            for s in select.select([s for s, _b in socks], [], [], wait)[0]:
                try:
                    data, addr = s.recvfrom(2048)
                    j = json.loads(data.decode("utf-8"))
                except (OSError, ValueError):                # also Windows' 10054 after a closed port
                    continue
                if not isinstance(j, dict) or j.get("app") != "ferry" or j.get("nonce") != nonce:
                    continue
                p = j.get("port")
                if type(p) is int and 0 < p < 65536 and (addr[0], p) not in found and len(found) < MAX_FOUND:
                    found.append((addr[0], p))
    finally:
        for s, _b in socks:
            s.close()
    return found


def discover(own_id: Optional[str], adapters, timeout: float = DISCOVERY_LISTEN_S, is_home: Callable[[str], bool] = None,
             own: Optional[dict] = None, also: Tuple[Tuple[str, int], ...] = (), port: int = DISCOVERY_PORT) -> List[Peer]:
    """Every 2.3 device that answers, once per id, without this PC. `adapters`: (own address, broadcast address) pairs
    of HomeNets.broadcasts(). A 2.2 device has no id and is left out: nobody could tell it from another one later.
    `also`: addresses given by hand (CP320, tests only)."""
    is_home = is_home or (lambda ip: False)
    addresses = [a for a in dict.fromkeys(tuple(also) + tuple(_replies(adapters, timeout, port, (own or {}).get("name", "")))) if is_home(a[0])]
    if not addresses:
        return []

    def ask(a):
        try:
            return PeerClient(Peer("", "", "", a[0], a[1], "", ()), own or {"id": own_id}, is_home).look()
        except PeerError:
            return None
    with concurrent.futures.ThreadPoolExecutor(min(16, len(addresses)), "ferry-find") as pool:
        found = list(pool.map(ask, addresses))
    out: Dict[str, Peer] = {}
    for p in found:
        if p is not None and p.id != own_id:
            out.setdefault(p.id, p)
    return list(out.values())


def _peer_of(j: dict, host: str, port: int) -> Peer:
    if j.get("app") != "ferry" or not names.id_ok(j.get("id")) or j.get("device_type") not in TYPES:
        raise PeerError("bad_reply", "info")
    caps = j.get("capabilities")
    caps = tuple(c for c in caps if isinstance(c, str))[:40] if isinstance(caps, list) else ()
    kind = j["device_type"]
    return Peer(j["id"], names.clean_name(j.get("name")) or {"pc": "PC", "phone": "Phone", "tv": "TV"}[kind], kind,
                host, port, str(j.get("version") or "")[:40], caps)


class Peers:
    """The devices of the last search, by id. `own` gives this PC's {"id","name"} at the moment it is needed."""

    def __init__(self, own: Callable[[], dict], homenets, test_peers=()):
        self.own, self.homenets, self.test_peers = own, homenets, tuple(test_peers)
        self._lock = threading.Lock()
        self._searching = threading.Lock()
        self._list: "collections.OrderedDict[str, Peer]" = collections.OrderedDict()

    def is_home(self, ip: str) -> bool:
        """This PC itself is no other device: loopback only for the addresses that a test gave by hand."""
        if any(ip == h for h, _p in self.test_peers):
            return True
        return not ip.startswith("127.") and self.homenets.is_home(ip)

    def refresh(self, timeout: float = DISCOVERY_LISTEN_S) -> List[Peer]:
        """Searches now. Who was listed before keeps its place, new ones come at the end."""
        with self._searching:
            own = self.own()
            found = {p.id: p for p in discover(own.get("id"), self.homenets.broadcasts(), timeout, self.is_home, own,
                                               self.test_peers)}
            with self._lock:
                order = [i for i in self._list if i in found] + [i for i in found if i not in self._list]
                self._list = collections.OrderedDict((i, found[i]) for i in order)
                return list(self._list.values())

    def listed(self) -> List[Peer]:
        with self._lock:
            return list(self._list.values())

    def get(self, device_id: str) -> Optional[Peer]:
        with self._lock:
            return self._list.get(device_id)

    def find(self, device_id: str) -> Optional[Peer]:
        self.refresh()
        return self.get(device_id)

    def client(self, peer: Peer) -> "PeerClient":
        return PeerClient(peer, self.own(), self.is_home, self.find)


# ----------------------------------------------------------------------------------------- one device
class _Wire:
    """The socket under http.client. Every wait ends when `stopped()` says so, after `silence` seconds without a byte, or
    at `end` however slowly the bytes come. (Shutting a socket from another thread wakes a waiting one on Linux only.)"""

    def __init__(self, sock, stopped: Callable[[], bool]):
        sock.setblocking(False)
        self.s, self.stopped, self.silence, self.end = sock, stopped, CONNECT_S, None
        self.files, self.closed = 0, False

    def _wait(self, write: bool) -> None:
        quiet = time.monotonic() + self.silence
        while True:
            if self.stopped():
                raise ConnectionAbortedError("stopped")
            if any(select.select([] if write else [self.s], [self.s] if write else [], [], 0.1)):
                return
            now = time.monotonic()
            if now > quiet or (self.end is not None and now > self.end):
                raise socket.timeout("timed out")

    def something_there(self) -> bool:
        return bool(select.select([self.s], [], [], 0)[0])

    def recv_into(self, b) -> int:
        while True:
            self._wait(False)
            if self.end is not None and time.monotonic() > self.end:
                raise socket.timeout("timed out")
            try:
                return self.s.recv_into(b)
            except (BlockingIOError, InterruptedError):
                pass

    def sendall(self, data) -> None:
        view = memoryview(data)
        while view:
            self._wait(True)
            try:
                view = view[self.s.send(view[:CHUNK]):]
            except (BlockingIOError, InterruptedError):
                pass

    def makefile(self, *_a, **_k):
        self.files += 1
        return io.BufferedReader(_WireFile(self), 64 << 10)

    def close(self) -> None:                                # http.client closes it while the answer is still being read
        self.closed = True
        if self.files <= 0:
            self.s.close()


class _WireFile(io.RawIOBase):
    def __init__(self, wire: _Wire):
        super().__init__()
        self.wire = wire

    def readable(self) -> bool:
        return True

    def readinto(self, b) -> int:
        return self.wire.recv_into(b)

    def close(self) -> None:
        if not self.closed:
            super().close()
            self.wire.files -= 1
            if self.wire.closed:
                self.wire.close()


class PeerClient:
    """Talks to one device, used by one thread at a time. `cancelled` of `send` and `fetch` ends every wait within a moment."""

    def __init__(self, peer: Peer, own: dict, is_home: Callable[[str], bool],
                 find: Optional[Callable[[str], Optional[Peer]]] = None):
        self.peer, self.own, self.is_home, self.find = peer, own, is_home, find
        self._checked: Optional[float] = None
        self._cancelled: Callable[[], bool] = lambda: False

    # -- one request ---------------------------------------------------------------------------------------
    def _headers(self) -> Dict[str, str]:
        h = {"User-Agent": "Ferry", "X-Ferry-Device-Type": "pc", "Connection": "close"}
        if self.own.get("name"):
            h["X-Ferry-Device"] = quote(self.own["name"], safe="")
        if self.own.get("id"):
            h["X-Ferry-Device-Id"] = self.own["id"][:4]
        if self.peer.id:
            h["X-Ferry-To"] = self.peer.id
        return h

    @staticmethod
    def _path(path: str, loc, q) -> str:
        pairs = list(q)
        if loc:
            pairs = [("root", loc["root"])] + [("p", p) for p in loc["parts"]] + pairs
        text = urlencode(pairs, quote_via=quote, safe="", errors="surrogatepass")
        return "/api/v1/" + path + ("?" + text if text else "")

    def _connect(self, silence: float, end: Optional[float] = None) -> http.client.HTTPConnection:
        if not self.is_home(self.peer.host):
            raise PeerError("refused", "not_home_network")
        if self._cancelled():
            raise PeerError("cancelled")
        try:                                                # an address in numbers: no name lookup, and never a proxy
            sock = socket.create_connection((self.peer.host, self.peer.port), CONNECT_S)
        except OSError as e:
            raise self._lost(e)
        try:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except OSError:
            pass
        conn = http.client.HTTPConnection(self.peer.host, self.peer.port)
        conn.sock = _Wire(sock, self._cancelled)
        conn.sock.silence, conn.sock.end = silence, end
        return conn

    def _lost(self, e: Exception) -> PeerError:
        if self._cancelled():
            return PeerError("cancelled")
        if isinstance(e, socket.timeout):
            return PeerError("gone", "timeout")
        if isinstance(e, http.client.HTTPException) and not isinstance(e, (OSError, http.client.IncompleteRead)):
            return PeerError("bad_reply", type(e).__name__)
        return PeerError("gone", type(e).__name__)

    def _answer(self, resp) -> bytes:
        body = resp.read(MAX_JSON + 1)
        if len(body) > MAX_JSON:
            raise PeerError("bad_reply", "too_long")
        if resp.length:                                     # cut before its end
            raise PeerError("gone", "cut")
        return body

    def _get(self, path: str, loc, q, seconds: float) -> dict:
        conn = self._connect(seconds, time.monotonic() + seconds)      # `seconds` for all of it
        try:
            try:
                conn.request("GET", self._path(path, loc, q), headers=self._headers())
                with conn.getresponse() as resp:
                    body, status = self._answer(resp), resp.status
            except (OSError, http.client.HTTPException) as e:
                raise self._lost(e)
            if status != 200:
                raise _error(status, body)
            try:
                j = json.loads(body.decode("utf-8"))
            except (ValueError, UnicodeDecodeError, RecursionError):
                raise PeerError("bad_reply", "json")
            if not isinstance(j, dict):
                raise PeerError("bad_reply", "json")
            return j
        finally:
            conn.close()

    # -- looking ----------------------------------------------------------------------------------------------
    def look(self) -> Peer:
        """Who answers at this address, whoever it is."""
        return _peer_of(self._get("info", None, (), INFO_S), self.peer.host, self.peer.port)

    def info(self) -> dict:
        self._checked = None
        j = self._get("info", None, (), INFO_S)
        if j.get("app") != "ferry":
            raise PeerError("bad_reply", "info")
        if j.get("id") != self.peer.id:
            raise PeerError("wrong_device")
        self._checked = time.monotonic()
        return j

    def ready(self) -> None:
        """The wanted device answers at this address, now or a moment ago."""
        if self._checked is None or time.monotonic() - self._checked > CHECKED_S:
            self.info()

    def get_json(self, path: str, loc, **q) -> dict:
        self.ready()
        return self._get(path, loc, [(k, str(v)) for k, v in q.items() if v is not None], JSON_S)

    def open(self, path: str, loc, rng: Optional[str] = None, **q) -> http.client.HTTPResponse:
        """The open answer (200, or 206 for `rng`, a Range header); the caller reads and closes it."""
        self.ready()
        conn = self._connect(STALL_S)
        try:
            headers = self._headers()
            if rng:
                headers["Range"] = rng
            try:
                conn.request("GET", self._path(path, loc, [(k, str(v)) for k, v in q.items() if v is not None]),
                             headers=headers)
                resp = conn.getresponse()
                if resp.status == 200 or (rng and resp.status == 206):
                    return resp
                with resp:
                    raise _error(resp.status, self._answer(resp))
            except (OSError, http.client.HTTPException) as e:
                raise self._lost(e)
        except BaseException:
            conn.close()
            raise

    def file_hash(self, loc, size: int) -> dict:
        """{"sha256","size","mtime_ns"}. The other side may have to read the whole file first; no answer in time: asked
        once more."""
        for last in (False, True):
            try:
                self.ready()
                j = self._get("fs/hash", loc, (), hash_wait(size))
                if not isinstance(j.get("sha256"), str) or not RX_SHA256.fullmatch(j["sha256"]):
                    raise PeerError("bad_reply", "hash")
                return j
            except PeerError as e:
                if last or e.detail != "timeout":
                    raise
        raise AssertionError

    # -- again after a loss -------------------------------------------------------------------------------------
    def again(self, once: Callable[[], dict], cancelled: Callable[[], bool], may_repeat: Callable[[], bool]) -> dict:
        """`once` for one file: 3 new tries when the device is away or busy, one when the file arrived damaged."""
        away = damaged = 0
        self._cancelled = cancelled
        while True:
            try:
                if self._cancelled():
                    raise PeerError("cancelled")
                self.ready()
                return once()
            except PeerError as e:
                if e.reason == "hash_mismatch":
                    damaged += 1
                    if damaged > 1 or not may_repeat():
                        raise
                    continue
                if e.reason not in AWAY:
                    raise
                self._checked = None
                away += 1
                if away > NEW_TRIES or not may_repeat() or (e.reason == "wrong_device" and self.find is None):
                    raise
                self._pause(BUSY_S if e.reason == "busy" else PAUSES_S[min(away, len(PAUSES_S)) - 1])
                if e.reason != "busy" and self.find is not None:
                    there = self.find(self.peer.id)          # by id only: never another device instead
                    if there is not None and there.id == self.peer.id:
                        self.peer = there

    def _pause(self, seconds: float) -> None:
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if self._cancelled():
                raise PeerError("cancelled")
            time.sleep(min(0.1, max(0.0, end - time.monotonic())))

    # -- sending ------------------------------------------------------------------------------------------------
    def send(self, body, size: int, name: str, mtime_ms: Optional[int], batch: str, loc=None,
             on_bytes: Optional[Callable[[int], None]] = None, cancelled: Optional[Callable[[], bool]] = None) -> dict:
        """One file: `body` is read to `size` bytes. {"result": saved|renamed|skipped, "saved_as", …} or PeerError.
        New tries need a body that can go back (`seek`), unless nothing of it was read yet. `on_bytes`: bytes sent in the
        running try. `loc`: a folder, on PCs only."""
        try:
            start = body.tell() if body.seekable() else None
        except (AttributeError, OSError, ValueError):
            start = None
        used = []

        def once():
            if used:
                body.seek(start)
                used.clear()
            return self._send_once(body, used, size, name, mtime_ms, batch, loc, on_bytes)
        return self.again(once, cancelled or (lambda: False), lambda: start is not None or not used)

    def _send_once(self, body, used, size, name, mtime_ms, batch, loc, on_bytes) -> dict:
        q = [("name", name), ("size", str(size))] + ([("mtime", str(int(mtime_ms)))] if mtime_ms is not None else [])
        headers = dict(self._headers(), **{"X-Ferry-Sha256": "trailer", "X-Ferry-Batch": batch,
                                           "Content-Type": "application/octet-stream", "Content-Length": str(size + 64)})
        conn = self._connect(STALL_S)
        try:
            sha, sent, early = hashlib.sha256(), 0, None
            try:
                conn.request("POST", self._path("upload", loc, q), headers=headers)
                while sent < size:
                    if conn.sock.something_there():                  # an answer before the end is a refusal
                        early = True
                        break
                    if not used:
                        used.append(True)
                    try:
                        b = body.read(min(CHUNK, size - sent))
                    except (OSError, ValueError) as e:
                        raise PeerError("source", type(e).__name__)
                    if not b:
                        raise PeerError("source", "short")
                    sha.update(b)
                    conn.sock.sendall(b)
                    sent += len(b)
                    if on_bytes is not None:
                        on_bytes(sent)
                if not early:
                    conn.sock.sendall(sha.hexdigest().encode("ascii"))
            except OSError as e:                                     # refused and closed: its reason may still be there
                early = e
            return self._sent_answer(conn, early, 5.0 if early else hash_wait(size))
        finally:
            conn.close()

    def _sent_answer(self, conn, early, seconds: float) -> dict:
        conn.sock.silence, conn.sock.end = seconds, time.monotonic() + seconds
        try:
            with conn.getresponse() as resp:
                body, status = self._answer(resp), resp.status
        except (OSError, http.client.HTTPException) as e:
            raise self._lost(early if isinstance(early, OSError) else e)
        if status != 200:
            raise _error(status, body)
        try:
            j = json.loads(body.decode("utf-8"))
        except (ValueError, UnicodeDecodeError, RecursionError):
            j = None
        if early or not isinstance(j, dict) or j.get("result") not in ("saved", "renamed", "skipped"):
            raise PeerError("bad_reply", "upload")
        return j


# ----------------------------------------------------------------------------------------- fetching to this PC
class _Download:
    """What Inbox.receive reads: a lost connection is an OSError, Cancel a PeerError."""

    def __init__(self, resp, on_bytes, lost):
        self.resp, self.on_bytes, self.lost, self.n = resp, on_bytes, lost, 0

    def read(self, n: int) -> bytes:
        try:
            b = self.resp.read(min(n, CHUNK))
        except (OSError, http.client.HTTPException) as e:
            raise self.lost(e)
        self.n += len(b)
        self.on_bytes(self.n)
        return b


def fetch(client: PeerClient, item: dict, receive: Callable, on_bytes: Callable[[int], None],
          cancelled: Callable[[], bool]) -> dict:
    """One file of a device into this PC's inbox. `receive(reader, length, name, mtime_ms, expected)` keeps nothing
    unless `expected()` gives the hash of the bytes that arrived; it raises PeerError."""
    loc = {"root": item["root"], "parts": item["parts"]}

    def once() -> dict:
        with client.open("fs/file", loc) as resp:
            length = resp.length
            if resp.getheader("Content-Length") is None or length is None:
                raise PeerError("bad_reply", "length")

            def expected() -> str:
                try:
                    h = client.file_hash(loc, length)
                except PeerError as e:
                    if e.reason in AWAY or e.reason == "cancelled":
                        raise
                    raise PeerError("hash_mismatch", "no_hash")
                if h.get("size") != length:
                    raise PeerError("hash_mismatch", "size")
                return h["sha256"]
            return receive(_Download(resp, on_bytes, client._lost), length, item["name"], item.get("mtime_ms"),
                           expected)
    return client.again(once, cancelled, lambda: True)


def _item_ok(it) -> bool:
    return (isinstance(it, dict) and isinstance(it.get("root"), str) and isinstance(it.get("name"), str) and bool(it["name"])
            and isinstance(it.get("parts"), list) and bool(it["parts"]) and all(isinstance(p, str) for p in it["parts"])
            and (it.get("size") is None or type(it["size"]) is int)
            and (it.get("mtime_ms") is None or type(it["mtime_ms"]) is int))


class PeerJobs:
    """Fetches files in the background: one job per device, the last one of each stays in `status`."""

    def __init__(self, client: Callable[[Peer], PeerClient], receive: Callable, tracker, log: Callable[[str], None]):
        self.client, self.receive, self.tracker, self.log = client, receive, tracker, log
        self._lock = threading.Lock()
        self._jobs: Dict[str, dict] = {}

    def save(self, peer: Peer, items) -> str:
        if not isinstance(items, list) or not 0 < len(items) <= SAVE_MAX_ITEMS or not all(_item_ok(i) for i in items):
            raise PeerError("refused", "bad_request")
        client = self.client(peer)
        job = {"job": secrets.token_hex(4), "device": peer.id, "kind": "save", "state": "running", "n": len(items), "done": 0,
               "bytes": 0, "total": sum(max(i.get("size") or 0, 0) for i in items), "name": items[0]["name"], "failed": [],
               "_client": client, "_stop": False}
        with self._lock:
            old = self._jobs.get(peer.id)
            if old is not None and old["state"] == "running":
                raise PeerError("busy", "job")
            self._jobs[peer.id] = job
        self.tracker.begin()                                # no sleep and no self-update meanwhile
        try:
            threading.Thread(target=self._run, args=(job, peer, items), name="ferry-peer", daemon=True).start()
        except BaseException:
            self.tracker.end()
            job["state"] = "failed"
            raise
        return job["job"]

    def _run(self, job: dict, peer: Peer, items: List[dict]) -> None:
        t0, before = time.monotonic(), 0
        try:
            for i, it in enumerate(items):
                job["name"] = it["name"]

                def on_bytes(n, base=before):
                    job["bytes"] = base + n
                try:
                    res = fetch(job["_client"], it, self.receive, on_bytes, lambda: job["_stop"])
                    job["done"] += 1
                    before += res.get("bytes") or 0
                except PeerError as e:
                    if e.reason == "cancelled":
                        break
                    job["failed"].append({"name": it["name"], "reason": e.reason, "i": i})
                    if e.reason in ("gone", "closed", "wrong_device", "disk_full"):     # the rest would fail the same way
                        job["failed"] += [{"name": x["name"], "reason": e.reason, "i": k}
                                          for k, x in enumerate(items[i + 1:], i + 1)]
                        break
        except Exception as e:                              # never a job that runs for ever
            job["failed"].append({"name": job["name"], "reason": type(e).__name__, "i": -1})
        finally:
            self.tracker.end()
            result = "cancelled" if job["_stop"] else "failed" if job["failed"] else "ok"
            job["state"] = {"ok": "done"}.get(result, result)
            self.log(event_line("save", result, peer.type, job["done"], int((time.monotonic() - t0) * 1000),
                                job["failed"][0]["reason"] if result == "failed" else ""))

    def cancel(self, device_id: str) -> None:
        with self._lock:
            job = self._jobs.get(device_id)
        if job is not None and job["state"] == "running":
            job["_stop"] = True

    def status(self) -> List[dict]:
        with self._lock:
            jobs = list(self._jobs.values())
        return [dict({k: v for k, v in j.items() if not k.startswith("_")}, failed=list(j["failed"])) for j in jobs]
