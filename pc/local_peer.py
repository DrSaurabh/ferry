"""Ferry 2.3: the routes /local/peer/* of the Ferry window (design 5.2, 5.3; plan 2.5): other devices in the window.

local_api.py lets a request in here only after its own rules (loopback, Host, Origin, token on every POST). The page names
a device by its id only; peer.py checks that this very device answers. A file to send goes from the page to the device as it
comes in: nothing is stored here. Python standard library only.
"""
from __future__ import annotations

import collections
import re
import threading
import time
from typing import Callable, Dict, List, Optional
from urllib.parse import parse_qs, urlsplit

import names
import peer

PREFIX = "/local/peer/"
GET_ROUTES = {PREFIX + "devices"}
POST_ROUTES = {PREFIX + "send", PREFIX + "cancel"}            # all of them need the token (local_api.POST_TOKEN)
SEND = PREFIX + "send"                                        # the only POST whose body isn't a small JSON
LOOK_EVERY_S = 10.0                                           # design 1.2: while the page is on screen
STALE_S = 30.0                                                # an older list isn't shown any more
NAME_MAX = 1000
RX_BATCH = re.compile(r"[0-9A-Za-z]{1,16};[0-9]{1,7};[0-9]{1,7}")
# the other files of this send would fail the same way
STOP = ("gone", "busy", "closed", "wrong_device", "disk_full", "no_access", "cancelled")


def message(e: peer.PeerError, name: str, type_: str) -> str:
    """The sentence for the person. `e.text` comes from the other device: the page sets it as text only."""
    r = e.reason
    if r in ("gone", "wrong_device"):
        return "%s doesn't answer any more. Is Ferry open on it?" % name
    if r == "closed":
        return "Ferry was closed on %s. Open it there, then try again." % name
    if r == "busy":
        return "%s is busy. Try again in a moment." % name
    if r == "hash_mismatch":
        return "It didn't arrive intact, so it wasn't kept."
    if r == "disk_full":
        return "%s is full." % name
    if r == "no_access":
        return "That %s doesn't allow Ferry to save files." % {"tv": "TV", "pc": "PC"}.get(type_, "phone")
    if r == "source":
        return "Ferry couldn't read this file."
    if r == "cancelled":
        return "Cancelled."
    if r == "refused" and (e.status == 413 or e.detail == "too_big"):
        return "This file is too big for %s." % name
    if r == "refused" and e.detail == "bad_destination" and e.text:
        return e.text
    if r == "refused":
        return "%s didn't take it." % name
    return "%s gave an answer that Ferry doesn't understand. Is Ferry up to date on both?" % name


class _Body:
    """The file as the page sends it: it can only be read once."""

    def __init__(self, h):
        self.h, self.n = h, 0

    def read(self, n: int) -> bytes:
        b = self.h.rfile.read(n)
        self.n += len(b)
        self.h._nbytes += len(b)
        return b


class LocalPeer:
    def __init__(self, app, size_speed: Callable[[int, float], str]):
        self.app, self.size_speed = app, size_speed
        self._lock = threading.Lock()
        self._sends: Dict[str, dict] = {}                     # device id -> its last send (one file)
        self._names: Dict[str, tuple] = {}                    # (name, type) as shown, for one that is gone meanwhile
        self._searching = False
        self._looked: Optional[float] = None

    def handle(self, h, path: str, body: Optional[dict]) -> None:
        """`body`: the JSON of a POST, None for the others. Neither names of another device's files nor a whole device id
        may get into the log, so the request is written there without its query."""
        query = parse_qs(urlsplit(h.path).query, keep_blank_values=True)
        h.path = path
        name = path[len(PREFIX):]
        return getattr(self, name)(h, query) if body is None else getattr(self, name)(h, query, body)

    # -- the list ---------------------------------------------------------------------------------------------
    def devices(self, h, q) -> None:
        """At once, from the last search. `look=1`: the list is on screen, so search again every 10 s."""
        if q.get("look") == ["1"]:
            self._look()
        with self._lock:
            looked = self._looked is not None and time.monotonic() - self._looked < STALE_S
            jobs = {i: {k: v for k, v in s.items() if not k.startswith("_")} for i, s in self._sends.items()}
        found = [p for p in self.app.peers.listed() if self._offers(p)] if looked else []
        self._names.update((p.id, (p.name, p.type)) for p in found)
        h.send_json(200, {"looked": looked, "devices": [
            {"id": p.id, "name": label, "type": p.type, "upload": self._takes(p)}
            for p, label in zip(found, self._labels(found))], "jobs": jobs})

    @staticmethod
    def _takes(p: peer.Peer) -> bool:
        return p.type == "pc" or "upload" in p.capabilities   # design 2.1: a PC always takes files

    def _offers(self, p: peer.Peer) -> bool:
        return self._takes(p)

    @staticmethod
    def _labels(found: List[peer.Peer]) -> List[str]:
        """Design 1.1: the type is on every card; two of one name and type also show the end of their address."""
        same = collections.Counter((p.name, p.type) for p in found)
        return [p.name if same[(p.name, p.type)] == 1 else "%s \u00b7 .%s" % (p.name, p.host.rpartition(".")[2]) for p in found]

    def _look(self) -> None:
        with self._lock:
            if self._searching or (self._looked is not None and time.monotonic() - self._looked < LOOK_EVERY_S):
                return
            self._searching = True
        try:
            threading.Thread(target=self._search, name="ferry-look", daemon=True).start()
        except BaseException:
            self._searching = False
            raise

    def _search(self) -> None:
        try:
            self.app.peers.refresh()
        except Exception as e:                                # the next search tries again
            self.app.console.error_once("looking for devices: %s: %s" % (type(e).__name__, e))
        finally:
            with self._lock:
                self._searching, self._looked = False, time.monotonic()

    # -- sending ------------------------------------------------------------------------------------------------
    @staticmethod
    def _bad(h, status: int = 400, text: str = "bad request") -> None:
        h.send_json(status, {"result": "error", "reason": "bad_request", "message": text})

    def _busy(self, device_id: str) -> bool:
        """One transfer per device. Called with the lock held."""
        s = self._sends.get(device_id)
        return (s is not None and s["state"] == "running") or any(
            j["device"] == device_id and j["state"] == "running" for j in self.app.peer_jobs.status())

    def send(self, h, q) -> None:
        """One file. The page posts it again when the answer has `retry` (its bytes are only there), and gives up the rest
        of its list when it has `stop`. A browser may read an answer only after it has sent everything, so the page also
        finds the result under `jobs` of the device list."""
        def one(key: str) -> str:
            return (q.get(key) or [""])[-1]
        size = h.content_length()
        if size is None:
            h.close_connection = True
            return self._bad(h, 411, "Content-Length required")
        device_id, name, batch, mtime, try_ = one("device"), one("name"), one("batch"), one("mtime"), one("try") or "0"
        if (size < 0 or not names.id_ok(device_id) or not name or len(name) > NAME_MAX or not RX_BATCH.fullmatch(batch)
                or not re.fullmatch(r"(-?[0-9]{1,16})?", mtime) or not re.fullmatch(r"[0-9]", try_)):
            return self._bad(h)
        job = {"kind": "send", "state": "running", "batch": batch, "try": int(try_), "bytes": 0, "total": size, "_stop": False}
        with self._lock:
            if self._busy(device_id):
                return h.send_json(409, {"result": "error", "reason": "busy", "stop": True, "retry": False,
                                         "message": "Ferry is already sending to this device, or saving from it."})
            self._sends[device_id] = job
        self.app.last_request = time.time()                   # no update by itself in the moment between two files
        self.app.tracker.begin()
        body, t0, who = _Body(h), time.monotonic(), self._names.get(device_id, ("The device", "?"))
        try:
            try:
                there = self.app.peers.get(device_id) or self.app.peers.find(device_id)
                if there is None:
                    raise peer.PeerError("gone", "not_found")
                who = (there.name, there.type)

                def on_bytes(n: int) -> None:
                    job["bytes"] = n
                res = self.app.peers.client(there).send(body, size, name, int(mtime) if mtime else None, batch,
                                                        on_bytes=on_bytes, cancelled=lambda: job["_stop"])
                out = {"result": res["result"], "saved_as": str(res.get("saved_as") or "")[:NAME_MAX]}
                job["state"] = "done"
            except peer.PeerError as e:
                if job["_stop"]:                              # Cancel also cuts the page's own request
                    e = peer.PeerError("cancelled")
                out = self._failed(e, who, int(try_), body.n)
                job.update(out, state="failed")
        finally:
            if job["state"] == "running":                     # never a device that stays busy for ever
                job.update(state="failed", reason="error", message="Something went wrong.", retry=False, stop=True)
            self.app.tracker.end()
            self.app.last_request = time.time()
        self._note(h, out, who, name, size, time.monotonic() - t0)
        h.send_json(200 if job["state"] == "done" else 409, out)

    @staticmethod
    def _failed(e: peer.PeerError, who: tuple, try_: int, read: int) -> dict:
        """peer.py tries again by itself as long as nothing of the file was read; after that only the page can."""
        limit = peer.NEW_TRIES if e.reason in peer.AWAY else 1 if e.reason == "hash_mismatch" else 0
        retry = read > 0 and try_ < limit
        return {"result": "error", "reason": e.reason, "retry": retry, "stop": not retry and e.reason in STOP,
                "message": message(e, *who)}

    def _note(self, h, out: dict, device: tuple, name: str, size: int, seconds: float) -> None:
        who, type_, ms = "to " + device[0], device[1], int(seconds * 1000)
        if out["result"] != "error":
            if out["result"] == "skipped":
                h.activity(who, "skipped", name, "already there")
            else:
                h.activity(who, "sent", name, self.size_speed(size, seconds))
            return self.app.reqlog_event(peer.event_line("send", "ok", type_, 1, ms))
        h._outcome = "peer send %s%s" % (out["reason"], " (again)" if out["retry"] else "")
        if out["retry"]:
            return
        cancelled = out["reason"] == "cancelled"
        if not cancelled:                                     # the outcome of the request stays the one above: one finding
            self.app.console.log(who, "FAILED", name, out["message"])
            self.app.recent.add(who, "FAILED", name, out["message"])
        self.app.reqlog_event(peer.event_line("send", "cancelled" if cancelled else "failed", type_, 0, ms,
                                              "" if cancelled else out["reason"]))

    def cancel(self, h, _q, body: dict) -> None:
        device_id = body.get("device")
        if not names.id_ok(device_id):
            return self._bad(h)
        with self._lock:
            job = self._sends.get(device_id)
            if job is not None:
                job["_stop"] = True
        self.app.peer_jobs.cancel(device_id)
        h.send_json(200, {"ok": True})
