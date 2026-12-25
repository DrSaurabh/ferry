"""Receiver of the proof, a process of its own: threading http.server, HTTP/1.0 and 1 MiB reads like pc/ferry.py."""
import ctypes, hashlib, json, os, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

HERE = os.path.dirname(os.path.abspath(__file__))
CSP = "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'self'; frame-ancestors 'none'"
MB = 1 << 20


class PMC(ctypes.Structure):
    _fields_ = [("cb", ctypes.c_ulong), ("faults", ctypes.c_ulong)] + [(n, ctypes.c_size_t) for n in (
        "peak_ws", "ws", "a", "b", "c", "d", "pagefile", "peak_pagefile")]


def mem():
    """(working set, private commit) of this process, in bytes."""
    k = ctypes.WinDLL("kernel32")
    k.GetCurrentProcess.restype = ctypes.c_void_p
    k.K32GetProcessMemoryInfo.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_ulong]
    p = PMC(); p.cb = ctypes.sizeof(PMC)
    if not k.K32GetProcessMemoryInfo(k.GetCurrentProcess(), ctypes.byref(p), p.cb):
        raise OSError("GetProcessMemoryInfo")
    return p.ws, p.pagefile


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"

    def log_message(self, *a): pass

    def reply(self, body, ctype):
        self.send_response(200)
        for k, v in (("Content-Type", ctype), ("Content-Length", str(len(body))), ("Cache-Control", "no-store"),
                     ("X-Frame-Options", "DENY"), ("Content-Security-Policy", CSP)):
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        name = {"/": "page.html", "/page.js": "page.js"}.get(self.path)
        if not name:
            return self.send_error(404)
        with open(os.path.join(HERE, name), "rb") as f:
            self.reply(f.read(), "text/html; charset=utf-8" if name == "page.html" else "text/javascript")

    def do_POST(self):
        q = parse_qs(urlsplit(self.path).query)
        slow, whole = float(q.get("slow", ["0"])[0]), "whole" in q
        cl = self.headers.get("Content-Length")
        base, top, stop, marks = mem(), [0, 0], threading.Event(), []

        def watch():
            while not stop.is_set():
                m = mem(); top[0] = max(top[0], m[0]); top[1] = max(top[1], m[1]); time.sleep(0.01)
        w = threading.Thread(target=watch, daemon=True); w.start()
        t0, got, h, next_mark = time.monotonic(), 0, hashlib.sha256(), 0
        if whole:                                       # control: shows that the meter would see a buffered body
            data = self.rfile.read(int(cl)); got = len(data); h.update(data); time.sleep(0.05); del data
        while not whole and got < int(cl or 0):
            b = self.rfile.read(min(MB, int(cl) - got))
            if not b:
                break
            h.update(b); got += len(b)
            if got >= next_mark:
                m = mem()
                marks.append([round((time.monotonic() - t0) * 1000), got // MB, round(m[0] / MB, 1), round(m[1] / MB, 1)])
                next_mark += 50 * MB
            if slow:
                time.sleep(slow)
        ms = round((time.monotonic() - t0) * 1000)
        stop.set(); w.join()
        r = lambda x: round(x / MB, 1)
        self.reply(json.dumps({
            "name": q["name"][0], "content_length": cl, "transfer_encoding": self.headers.get("Transfer-Encoding"),
            "content_type": self.headers.get("Content-Type"), "expect": self.headers.get("Expect"),
            "origin": self.headers.get("Origin"), "token": self.headers.get("X-Ferry-Local"),
            "got": got, "sha256": h.hexdigest(), "ms": ms,
            "ws_mb": {"before": r(base[0]), "peak": r(top[0])}, "private_mb": {"before": r(base[1]), "peak": r(top[1])},
            "marks_ms_mb_ws_private": marks}).encode(), "application/json")


if __name__ == "__main__":
    s = ThreadingHTTPServer(("127.0.0.1", 0), H)
    print(s.server_address[1], flush=True)
    s.serve_forever()
