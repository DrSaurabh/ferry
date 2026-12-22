"""Ferry 2.2: web pages can't use Ferry's servers (M202), refusals that arrive (M246), input limits (S5, M220).
Python standard library only."""
from __future__ import annotations

import json
import re
import select
import socket
import threading
import time
from typing import Dict, Optional, Tuple

LIMITS = dict(request_line=8192, json_default=1 << 20, json_logs=512 << 10, json_mkdir=4096, max_conns=64,
              header_timeout_s=15, idle_timeout_s=60, max_parts=64, max_part_units=255, max_path_chars=1024)
DRAIN_BYTES = 8192            # M246: after a refusal, read and discard at most this much ...
DRAIN_SECONDS = 0.2           # ... for at most this long, then close
REFUSED_LOG_EVERY_S = 3600.0  # design §7.1: first refusal per peer per hour is logged, then a count

RX_HOST_IPV4 = re.compile(r"^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?::\d{1,5})?$")
RX_REFERER_HOST = re.compile(r"^https?://(?:[^/?#]*@)?([^/?#:]*)")
RX_HOST_LOCAL = re.compile(r"^localhost(?::\d{1,5})?$")
HOME_ONLY_TEXT = ("Ferry answers only on the home Wi-Fi, by its number address. "
                  "Open it like 192.168.1.23:8765.")
REFUSAL_TEXT = {"not_home_network": HOME_ONLY_TEXT, "host": HOME_ONLY_TEXT,
                "origin": "Ferry doesn't answer web pages.", "busy": "Ferry is busy. Try again in a moment.",
                "too_long": "That request is too long.", "too_large": "That request is too large."}
STATUS_TEXT = {403: "Forbidden", 413: "Payload Too Large", 414: "URI Too Long", 503: "Service Unavailable"}


def host_ok(host: Optional[str]) -> bool:
    """M202 (1): an IPv4 literal (optional port) or localhost. A missing Host (HTTP/1.0 tools) is fine: browsers
    always send one, and DNS rebinding needs a browser."""
    if host is None:
        return True
    h = host.strip().lower()
    m = RX_HOST_IPV4.match(h)
    if m:
        return all(int(g) <= 255 for g in m.groups())
    return bool(RX_HOST_LOCAL.match(h))


def host_origin_refusal(headers, path: str, local_origin: Optional[str] = None) -> Optional[str]:
    """M202: "host" | "origin" | None. ``local_origin`` = the Ferry window's own origin; only ``/local/*``
    requests from it may carry an Origin header. No CORS headers anywhere."""
    if not host_ok(headers.get("Host")):
        return "host"
    origin = headers.get("Origin")
    fetch_site = (headers.get("Sec-Fetch-Site") or "").strip().lower()
    local_ok = (local_origin is not None and path.startswith("/local/") and origin is not None
                and origin.strip().lower() == local_origin.lower())
    if origin is not None and not local_ok:
        return "origin"
    if fetch_site in ("cross-site", "same-site") and not local_ok:
        return "origin"
    if foreign_referer(headers.get("Referer"), headers.get("Host")):
        return "origin"
    return None


def foreign_referer(referer: Optional[str], host: Optional[str]) -> bool:
    """H202: a web page of another host asked (a picture request carries no Origin). Only http(s) addresses are judged:
    no Referer (typed address, Downloader, QR code), an app's (android-app:) or Ferry's own page pass."""
    m = RX_REFERER_HOST.match((referer or "").strip().lower())
    return bool(m) and m.group(1) != (host or "").strip().lower().split(":")[0]


def wants_html(head: bytes) -> bool:
    """A browser navigation: an ``Accept`` header line that names text/html (bytes peeked, never parsed further)."""
    for line in head.split(b"\n")[1:]:
        k, _, v = line.partition(b":")
        if k.strip().lower() == b"accept" and b"text/html" in v.lower():
            return True
    return False


def refusal_bytes(status: int, reason: str, html: bool) -> bytes:
    text = REFUSAL_TEXT.get(reason, "Refused.")
    if html:
        body = ('<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Ferry</title></head>'
                '<body><p>%s</p></body></html>' % text).encode("utf-8")
        ctype = "text/html; charset=utf-8"
    else:
        body = json.dumps({"reason": reason}).encode("utf-8")
        ctype = "application/json; charset=utf-8"
    head = ("HTTP/1.0 %d %s\r\nContent-Type: %s\r\nContent-Length: %d\r\nCache-Control: no-store\r\n"
            "Connection: close\r\n\r\n" % (status, STATUS_TEXT.get(status, "Error"), ctype, len(body)))
    return head.encode("ascii") + body


def drain(sock, max_bytes: int = DRAIN_BYTES, seconds: float = DRAIN_SECONDS) -> bytes:
    """Read and keep what already arrived, at most ``max_bytes`` / ``seconds``."""
    got = b""
    deadline = time.monotonic() + seconds
    try:
        while len(got) < max_bytes:
            left = deadline - time.monotonic()
            if left <= 0:
                break
            r, _, _ = select.select([sock], [], [], left)
            if not r:
                break
            b = sock.recv(max_bytes - len(got))
            if not b:
                break
            got += b
    except (OSError, ValueError):
        pass
    return got


def write_refusal(sock, status: int, reason: str, html: Optional[bool] = None, close: bool = True) -> None:
    """M246: write the fixed answer, SHUT_WR, read-and-discard ≤ 8 KB / 0.2 s, close. Never raises.
    ``html=None``: peek at what the peer already sent (≤ 8 KB / 0.2 s) and answer a browser navigation with
    the tiny page; the request itself is never parsed."""
    try:
        if html is None:
            html = wants_html(drain(sock))
        sock.sendall(refusal_bytes(status, reason, bool(html)))
        try:
            sock.shutdown(socket.SHUT_WR)
        except OSError:
            pass
        drain(sock)
    except (OSError, ValueError):
        pass
    finally:
        if close:
            try:
                sock.close()
            except OSError:
                pass


class RefusedLog:
    """Rate limit for ``refused`` lines: the first per (peer, reason) per hour, then one with ``count=`` of the
    refusals in between (design §7.1)."""

    def __init__(self, emit, clock=time.monotonic, every_s: float = REFUSED_LOG_EVERY_S):
        self.emit = emit
        self.clock = clock
        self.every_s = every_s
        self._seen: Dict[Tuple[str, str], Tuple[float, int]] = {}
        self._lock = threading.Lock()

    def note(self, peer: str, server: str, reason: str) -> bool:
        now = self.clock()
        key = (peer, reason)
        with self._lock:
            last, count = self._seen.get(key, (None, 0))
            if last is not None and now - last < self.every_s:
                self._seen[key] = (last, count + 1)
                return False
            self._seen[key] = (now, 0)
            if len(self._seen) > 4096:                     # a flood of addresses can't grow this without end
                self._seen = {k: v for k, v in self._seen.items() if now - v[0] < self.every_s}
        line = "refused peer=%s server=%s reason=%s" % (peer, server, reason)
        if count:
            line += " count=%d" % count
        try:
            self.emit(line)
        except Exception:
            pass
        return True
