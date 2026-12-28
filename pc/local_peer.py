"""Ferry 2.3: the routes /local/peer/* of the Ferry window (design 5.2, 5.3; plan 2.5): other devices in the window.

local_api.py lets a request in here only after its own rules (loopback, Host, Origin, token on every POST). The page names
a device by its id only; peer.py checks that this very device answers. What is saved here goes through PeerJobs. A file to send goes from the page to the device as it
comes in: nothing is stored here. Python standard library only.
"""
from __future__ import annotations

import collections
import http.client
import re
import threading
import time
from typing import Callable, Dict, List, Optional
from urllib.parse import parse_qs, urlsplit

import names
import peer

PREFIX = "/local/peer/"
GET_ROUTES = {PREFIX + n for n in ("devices", "roots", "list", "thumb", "file")}
POST_ROUTES = {PREFIX + n for n in ("send", "cancel", "save")}          # all of them need the token (local_api.POST_TOKEN)
SEND = PREFIX + "send"                                        # the only POST whose body isn't a small JSON
LOOK_EVERY_S = 10.0                                           # design 1.2: while the page is on screen
STALE_S = 30.0                                                # an older list isn't shown any more
NAME_MAX = 1000
SAVE = PREFIX + "save"
SAVE_BODY_MAX = 2 << 20                                       # 2000 ticked files with long names
LIST_LIMIT = 500                                              # as in fs/list of every device
THUMB_MAX = 1 << 20
CHUNK = 256 << 10
THUMB_TYPES = ("image/jpeg", "image/png", "image/webp")
# the only types a page may show; everything else of another device is an attachment without a type (design 5.3)
SHOWN = ("image/jpeg", "image/png", "image/gif", "image/webp", "video/mp4", "video/webm")
GUARDED = {"X-Content-Type-Options": "nosniff", "Content-Security-Policy": "sandbox"}
RX_BATCH = re.compile(r"[0-9A-Za-z]{1,16};[0-9]{1,7};[0-9]{1,7}")
BUSY_HERE = "Ferry is already sending to this device, or saving from it."
# the other files of this send would fail the same way
STOP = ("gone", "busy", "closed", "wrong_device", "disk_full", "not_saved", "no_access", "cancelled")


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
    if r == "not_saved":
        return "%s couldn't save the file. Check the folder Ferry saves to there, then try again." % name
    if r == "no_access":
        return "That %s doesn't allow Ferry to save files." % {"tv": "TV", "pc": "PC"}.get(type_, "phone")
    if r == "source":
        return "Ferry couldn't read this file."
    if r == "cancelled":
        return "Cancelled."
    if r == "refused" and (e.status == 413 or e.detail == "too_big"):
        return "This file is too large for %s." % name
    if r == "refused" and e.detail in ("bad_destination", "bad_name") and e.text:
        return e.text
    if r == "refused":
        return "%s didn't take it." % name
    return "%s gave an answer that Ferry doesn't understand. Is Ferry up to date on both?" % name


def look_message(e: peer.PeerError, name: str, type_: str) -> str:
    """The same for looking inside."""
    if e.reason == "no_access":
        return "%s doesn't allow Ferry to open this." % name
    if e.status == 404:
        return "This isn't there any more."
    return message(e, name, type_)


def save_message(reason: str, name: str) -> str:
    """Why a file of `PeerJobs` was not saved."""
    return {"disk_full": "This PC is full.", "not_saved": "This PC couldn't save the file.",
            "hash_mismatch": "It couldn't be checked, so it wasn't saved.", "refused": "This isn't there any more.",
            "no_access": "%s doesn't allow Ferry to open this." % name}.get(
                reason, message(peer.PeerError(reason), name, "") if reason in peer.AWAY + ("bad_reply",) else "Something went wrong.")


def folder_label(label: str) -> str:
    """"Downloads/Phone" -> "Downloads \u203a Phone"; a folder the person chose is a whole path and stays one."""
    return label if re.match(r"([A-Za-z]:)?[\\/]", label) else re.sub(r"[\\/]", " \u203a ", label)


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
        self._checked: Dict[tuple, float] = {}                # (id, host, port) -> when `info` there gave this id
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
            {"id": p.id, "name": label, "type": p.type, "upload": self._takes(p), "fs": "fs" in p.capabilities}
            for p, label in zip(found, self._labels(found))], "jobs": jobs, "saves": self._saves()})

    def _saves(self) -> Dict[str, dict]:
        """The last save of every device (PeerJobs), with the sentences for the person."""
        out = {}
        for j in self.app.peer_jobs.status():
            name = self._names.get(j["device"], ("The device", "?"))[0]
            out[j["device"]] = dict(j, failed=[dict(f, message=save_message(f["reason"], name)) for f in j["failed"]],
                                    folder=folder_label(self.app.cfg.inbox_label))
        return out

    @staticmethod
    def _takes(p: peer.Peer) -> bool:
        return p.type == "pc" or "upload" in p.capabilities   # design 2.1: a PC always takes files

    def _offers(self, p: peer.Peer) -> bool:
        return self._takes(p) or "fs" in p.capabilities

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

    # -- looking inside -------------------------------------------------------------------------------------------
    def _open(self, h, q, use) -> None:
        """`use(client, loc)` with the device that the page names; its errors go to the page as a sentence."""
        device_id = (q.get("device") or [""])[-1]
        who = self._names.get(device_id, ("The device", "?"))
        try:
            there = self.app.peers.get(device_id) if names.id_ok(device_id) else None
            if there is None:                                 # only a device of the last search
                raise peer.PeerError("gone", "not_found")
            who, key = (there.name, there.type), (there.id, there.host, there.port)
            client = self.app.peers.client(there)
            client._checked = self._checked.get(key)          # 50 small pictures don't need 50 times `info` (B462: 10 s)
            root = (q.get("root") or [""])[-1]
            loc = {"root": root, "parts": q.get("p", [])} if root else None
            try:
                use(client, loc)
            finally:
                if client._checked is not None:
                    self._checked[key] = client._checked
                else:
                    self._checked.pop(key, None)
        except peer.PeerError as e:
            h._outcome = "peer look %s" % e.reason
            status = 404 if e.status == 404 else 409
            h.send_json(status, {"result": "error", "reason": "not_found" if status == 404 else e.reason,
                                 "message": look_message(e, *who)})

    def roots(self, h, q) -> None:
        self._open(h, q, lambda client, _loc: h.send_json(200, client.get_json("fs/roots", None)))

    def list(self, h, q) -> None:
        sort = "date" if q.get("sort") == ["date"] else "name"
        offset = (q.get("offset") or ["0"])[-1]
        if not re.fullmatch(r"[0-9]{1,9}", offset) or not q.get("root"):
            return self._bad(h)
        self._open(h, q, lambda client, loc: h.send_json(200, client.get_json("fs/list", loc, sort=sort, offset=offset,
                                                                             limit=LIST_LIMIT)))

    def thumb(self, h, q) -> None:
        def use(client, loc):
            with client.open("fs/thumb", loc, size=128) as resp:
                kind, data = (resp.getheader("Content-Type") or "").split(";")[0].strip().lower(), self._read(resp, THUMB_MAX + 1)
            if kind not in THUMB_TYPES or len(data) > THUMB_MAX:
                raise peer.PeerError("bad_reply", "thumb")
            h.send_bytes(200, data, kind, dict(GUARDED, **{"Cache-Control": "private, max-age=300"}))
        self._open(h, q, use)

    @staticmethod
    def _read(resp, n: int) -> bytes:
        try:
            return resp.read(n)
        except (OSError, http.client.HTTPException):
            raise peer.PeerError("gone", "cut")

    def file(self, h, q) -> None:
        """A picture or film for the window, passed on as it comes. The type that the device names decides, never the
        content: with `nosniff` the browser keeps to it."""
        rng = h.headers.get("Range")
        rng = rng if rng and re.fullmatch(r"bytes=[0-9]*-[0-9]*", rng) else None

        def use(client, loc):
            with client.open("fs/file", loc, rng) as resp:
                kind, length = (resp.getheader("Content-Type") or "").split(";")[0].strip().lower(), resp.length
                shown = kind in SHOWN
                h.send_response(resp.status)
                h.send_header("Content-Type", kind if shown else "application/octet-stream")
                h.send_header("Content-Disposition", "inline" if shown else "attachment")
                for k, v in GUARDED.items():
                    h.send_header(k, v)
                h.send_header("Cache-Control", "no-store")
                h.send_header("Accept-Ranges", "bytes")
                if length is not None:
                    h.send_header("Content-Length", str(length))
                span = resp.getheader("Content-Range") or ""
                if resp.status == 206 and re.fullmatch(r"bytes [0-9]+-[0-9]+/([0-9]+|\*)", span):
                    h.send_header("Content-Range", span)
                h.end_headers()
                if h._head:
                    return
                self.app.tracker.begin()                      # no sleep while a film is running
                try:
                    while True:
                        b = resp.read(CHUNK)
                        if not b:
                            break
                        h.wfile.write(b)
                        h._nbytes += len(b)
                    if resp.length:
                        raise ConnectionError("cut")
                except (OSError, http.client.HTTPException) as e:      # the device or the page went away: the head is out
                    h._error = "connection lost: %s" % type(e).__name__
                    h.abort_connection()
                finally:
                    self.app.tracker.end()
        self._open(h, q, use)

    # -- saving here ------------------------------------------------------------------------------------------------
    def save(self, h, _q, body: dict) -> None:
        device_id = body.get("device")
        there = self.app.peers.get(device_id) if names.id_ok(device_id) else None
        if there is None:
            return h.send_json(409, {"result": "error", "reason": "gone", "message": message(
                peer.PeerError("gone"), *self._names.get(device_id if names.id_ok(device_id) else "", ("The device", "?")))})
        try:
            with self._lock:
                if self._busy(device_id):
                    raise peer.PeerError("busy", "job")
                job = self.app.peer_jobs.save(there, body.get("items"))
        except peer.PeerError as e:
            if e.reason != "busy":
                return self._bad(h)
            return h.send_json(409, {"result": "error", "reason": "busy", "message": BUSY_HERE})
        h.send_json(200, {"job": job})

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
                                         "message": BUSY_HERE})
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
                loc = {"root": one("root"), "parts": q.get("p", [])} if one("root") else None
                if loc and there.type != "pc":                # CP312: no folders to choose on a phone or TV
                    raise peer.PeerError("refused", "folder")

                def on_bytes(n: int) -> None:
                    job["bytes"] = n
                res = self.app.peers.client(there).send(body, size, name, int(mtime) if mtime else None, batch, loc,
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
        return {"result": "error", "reason": e.reason, "retry": retry, "stop": not retry and (e.reason in STOP or e.detail in ("bad_destination", "folder")),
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
