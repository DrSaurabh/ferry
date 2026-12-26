"""2.3 Ph40 (plan Ph40, D§15): the window's page Devices in a real Edge window on the Windows runner. Two Ferrys from the
repo; the first one's window sends to the second: one file chosen in Windows' own Open dialog with real mouse input, one
file dropped on the card over the debugging port, then 300 MB while the memory of the Ferry in between is measured.
The driving code comes from the Edge proof (branch proof-edge). Not in the zip. Called by ci_win_check.py.
"""
import base64
import ctypes
import hashlib
import http.client
import json
import os
import random
import socket
import struct
import subprocess
import sys
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import desktop  # noqa: E402

IDS = ("c2000000000040aa", "c2000000000040bb")
BIG = 300 << 20
BIG_MEMORY = 40 << 20                    # the Ferry in between may grow by this much at most (seen: 0.1 MB)


def fail(text):
    print("ci_win_devices: FAILED: " + text, flush=True)
    sys.exit(1)


class WS:
    """Small WebSocket client for Edge's debugging port."""

    def __init__(self, url):
        host, path = url[5:].split("/", 1)
        h, p = host.split(":")
        self.s = socket.create_connection((h, int(p)), 90)
        self.s.sendall(("GET /%s HTTP/1.1\r\nHost: %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: %s\r\n"
                        "Sec-WebSocket-Version: 13\r\n\r\n" % (path, host, base64.b64encode(os.urandom(16)).decode())).encode())
        self.f = self.s.makefile("rb")
        line = self.f.readline()
        if b" 101 " not in line:
            raise OSError("no websocket: %r" % line)
        while self.f.readline().strip():
            pass
        self.n = 0

    def frame(self, op, data):
        mask, n = os.urandom(4), len(data)
        head = bytes([0x80 | op]) + (bytes([0x80 | n]) if n < 126 else b"\xfe" + struct.pack(">H", n) if n < 65536
                                     else b"\xff" + struct.pack(">Q", n))
        self.s.sendall(head + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def recv(self):
        out = b""
        while True:
            a, b = self.f.read(2)
            n = b & 127
            n = struct.unpack(">H", self.f.read(2))[0] if n == 126 else struct.unpack(">Q", self.f.read(8))[0] if n == 127 else n
            d = self.f.read(n)
            if a & 15 == 9:
                self.frame(10, d)
            elif a & 15 == 8:
                raise OSError("closed")
            elif a & 15 < 3:
                out += d
                if a & 128:
                    return json.loads(out.decode("utf-8"))

    def call(self, method, **params):
        self.n += 1
        self.frame(1, json.dumps({"id": self.n, "method": method, "params": params}).encode())
        while True:
            m = self.recv()
            if m.get("id") == self.n:
                if "error" in m:
                    raise RuntimeError("%s: %s" % (method, m["error"]))
                return m["result"]

    def js(self, expr):
        r = self.call("Runtime.evaluate", expression=expr, awaitPromise=True, returnByValue=True)
        if "exceptionDetails" in r:
            raise RuntimeError(str(r["exceptionDetails"])[:400])
        return r["result"].get("value")


def wait(fn, secs, what):
    end = time.monotonic() + secs
    while time.monotonic() < end:
        try:
            r = fn()
        except (OSError, http.client.HTTPException):
            r = None
        if r:
            return r
        time.sleep(0.1)
    fail("timeout: " + what)


def make(folder, name, size, mtime):
    p = os.path.join(folder, name)
    r, left = random.Random(name), size
    with open(p, "wb") as f:
        while left:
            n = min(left, 1 << 20)
            f.write(r.getrandbits(8 * n).to_bytes(n, "little"))
            left -= n
    os.utime(p, (mtime, mtime))
    return p


def sha(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def _user32():
    from ctypes import wintypes as W
    u = ctypes.WinDLL("user32", use_last_error=True)
    enum = ctypes.WINFUNCTYPE(W.BOOL, W.HWND, W.LPARAM)
    for fn, res, args in (("SendMessageW", ctypes.c_ssize_t, [W.HWND, W.UINT, W.WPARAM, ctypes.c_void_p]),
                          ("PostMessageW", W.BOOL, [W.HWND, W.UINT, W.WPARAM, W.LPARAM]),
                          ("GetDlgItem", W.HWND, [W.HWND, ctypes.c_int]), ("SetForegroundWindow", W.BOOL, [W.HWND]),
                          ("MoveWindow", W.BOOL, [W.HWND] + [ctypes.c_int] * 4 + [W.BOOL]),
                          ("IsWindowVisible", W.BOOL, [W.HWND]), ("GetClassNameW", ctypes.c_int, [W.HWND, W.LPWSTR, ctypes.c_int]),
                          ("GetWindowTextW", ctypes.c_int, [W.HWND, W.LPWSTR, ctypes.c_int]),
                          ("EnumWindows", W.BOOL, [enum, W.LPARAM]), ("EnumChildWindows", W.BOOL, [W.HWND, enum, W.LPARAM])):
        f = getattr(u, fn)
        f.restype, f.argtypes = res, args
    return u, enum


class Windows:
    """Real windows and real mouse input."""

    def __init__(self):
        self.u, self.enum = _user32()

    def text(self, h, fn="GetWindowTextW"):
        b = ctypes.create_unicode_buffer(300)
        getattr(self.u, fn)(h, b, 300)
        return b.value

    def tops(self):
        out = []
        self.u.EnumWindows(self.enum(lambda h, _l: (out.append(h) if self.u.IsWindowVisible(h) else None, True)[1]), 0)
        return out

    def kids(self, h):
        out = []
        self.u.EnumChildWindows(h, self.enum(lambda c, _l: (out.append(c), True)[1]), 0)
        return out

    def click(self, x, y):
        self.u.SetCursorPos(int(x), int(y))
        for flags in (0, 2, 4):
            if flags:
                self.u.mouse_event(flags, 0, 0, 0, 0)
            time.sleep(0.05)

    def choose(self, ws, button, path):
        """A click on `button` (JS that gives the element), then the file typed into Windows' own Open dialog."""
        old = set(self.tops())
        x, y = ws.js("(()=>{const r=(%s).getBoundingClientRect(), b=(outerWidth-innerWidth)/2, d=devicePixelRatio; return "
                     "[(screenX+b+r.x+r.width/2)*d, (screenY+outerHeight-innerHeight-b+r.y+r.height/2)*d]})()" % button)
        self.click(x, y)
        dlg = wait(lambda: next((h for h in self.tops() if h not in old and self.text(h, "GetClassNameW") == "#32770"), None),
                   20, "Windows' Open dialog after a click on Send files")
        time.sleep(1.5)
        box = self.u.GetDlgItem(dlg, 0x47C)
        edit = next(c for c in ([box] + self.kids(box) if box else self.kids(dlg)) if self.text(c, "GetClassNameW") == "Edit")
        self.u.SendMessageW(edit, 0x000C, 0, ctypes.cast(ctypes.c_wchar_p(path), ctypes.c_void_p))
        time.sleep(0.3)
        self.u.PostMessageW(self.u.GetDlgItem(dlg, 1), 0x00F5, 0, 0)


def peak_private(p):
    """Highest private memory of a process so far."""
    from ctypes import wintypes as W

    class Counters(ctypes.Structure):
        _fields_ = [("cb", W.DWORD), ("faults", W.DWORD)] + [(n, ctypes.c_size_t) for n in (
            "peak_ws", "ws", "q1", "q2", "q3", "q4", "pagefile", "peak_pagefile")]
    c = Counters()
    c.cb = ctypes.sizeof(c)
    fn = ctypes.WinDLL("psapi").GetProcessMemoryInfo
    fn.argtypes = [W.HANDLE, ctypes.c_void_p, W.DWORD]
    if not fn(int(p._handle), ctypes.byref(c), c.cb):
        fail("GetProcessMemoryInfo")
    return c.peak_pagefile


def start_ferry(work, name, port, id_, *extra):
    data = os.path.join(work, name, "data")
    os.makedirs(data)
    with open(os.path.join(data, "ferry-config.json"), "w", encoding="utf-8") as f:
        json.dump({"schema": 1, "start_with_windows": False, "name": name}, f)
    inbox = os.path.join(work, name, "in")
    p = subprocess.Popen([sys.executable, os.path.join(os.path.dirname(HERE), "ferry.py"), "--background", "--no-open",
                          "--port", str(port), "--data-dir", data, "--discovery-port=off", "--test-id", id_, "--inbox", inbox,
                          "--outbox", os.path.join(work, name, "out")] + list(extra),
                         env=dict(os.environ, FERRY_CI="1", FERRY_NO_WAIT="1"), stdin=subprocess.DEVNULL,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def up():
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
        try:
            c.request("GET", "/api/v1/info")
            return c.getresponse().status == 200
        finally:
            c.close()
    wait(up, 30, "%s on port %d" % (name, port))
    return p, inbox, os.path.join(data, "logs", "ferry-log.txt")


def open_page(edge, url, profile, started):
    """The window as Ferry opens it, with a debugging port; its process goes onto `started`."""
    started.append(subprocess.Popen(desktop.edge_args(edge, url) + [
        "--remote-debugging-port=0", "--user-data-dir=" + profile, "--no-first-run"], close_fds=True))
    active = os.path.join(profile, "DevToolsActivePort")

    def debug_port():
        with open(active) as f:
            return f.readline().strip()
    port = wait(debug_port, 60, "Edge's debugging port")
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def page():
        with opener.open("http://127.0.0.1:%s/json/list" % port, timeout=10) as r:
            return next((t for t in json.loads(r.read().decode()) if t["type"] == "page" and t["url"] == url), None)
    ws = WS(wait(page, 40, "the window")["webSocketDebuggerUrl"])
    wait(lambda: ws.js("document.readyState") == "complete", 20, "page ready")
    time.sleep(1)
    return ws


CARD = "document.querySelector('.dev')"


def check(work, print_png=None):
    """`print_png(name, path)`: puts a picture into the job log."""
    edge = desktop.edge_path()
    if not edge:
        fail("no Edge on this runner")
    work = os.path.join(work, "devices")
    files = os.path.join(work, "files")
    os.makedirs(files)
    one = make(files, "Ünï'code & % #1 \u0928\u092e.jpg", 1234567, 1700000000.123)
    two = make(files, "dropped é.pdf", 345678, 1650000003.25)
    big = make(files, "big.bin", BIG, 1712345678.9)
    started, ws = [], None
    try:
        b, b_in, _log = start_ferry(work, "Study PC", 8802, IDS[1])
        started.append(b)
        a, a_in, a_log = start_ferry(work, "Front PC", 8801, IDS[0], "--test-peers", "127.0.0.1:8802")
        started.append(a)
        ws = open_page(edge, "http://127.0.0.1:8801/local/", os.path.join(work, "profile"), started)
        ws.js("document.getElementById('nav_devices').click()")
        wait(lambda: ws.js("!!%s" % CARD), 30, "a card for the second Ferry")
        if ws.js("%s.querySelector('.dev_name').textContent" % CARD) != "Study PC":
            fail("the card's name")

        def result(what, seconds=60):
            sent = wait(lambda: ws.js("(()=>{const c=%s; return c.querySelector('.dev_result').hidden ? '' : "
                                      "c.querySelector('.dev_result').innerText})()" % CARD), seconds, "a result for " + what)
            print("ci_win_devices: %s: %r" % (what, sent), flush=True)
            if "1 file sent and checked" not in sent:
                fail("%s: %r" % (what, sent))
            ws.js("%s.querySelector('.dev_ok').click()" % CARD)

        def arrived(p):
            q = os.path.join(b_in, os.path.basename(p))
            if not os.path.isfile(q) or sha(q) != sha(p) or abs(os.path.getmtime(q) - os.path.getmtime(p)) > 0.01:
                fail("not the same file with its date: %r in %r" % (q, os.listdir(b_in)))
        w = Windows()
        hwnd = wait(lambda: next((h for h in w.tops() if w.text(h, "GetClassNameW") == "Chrome_WidgetWin_1"
                                  and w.text(h).startswith("Ferry")), None), 20, "Edge's window")
        w.u.MoveWindow(hwnd, 0, 0, 900, 680, True)
        w.u.SetForegroundWindow(hwnd)
        time.sleep(1)
        w.choose(ws, "%s.querySelector('.dev_send')" % CARD, one)
        result("chosen in Windows' dialog")
        arrived(one)
        x, y = ws.js("(()=>{const r=%s.getBoundingClientRect(); return [r.x+60, r.y+r.height/2]})()" % CARD)
        for t in ("dragEnter", "dragOver", "drop"):
            ws.call("Input.dispatchDragEvent", type=t, x=x, y=y, data={"items": [], "files": [two], "dragOperationsMask": 1})
        result("dropped on the card")
        arrived(two)
        before, t0 = peak_private(a), time.monotonic()
        o = ws.call("Runtime.evaluate", expression="%s.querySelector('.dev_pick')" % CARD)["result"]["objectId"]
        ws.call("DOM.setFileInputFiles", files=[big], objectId=o)
        if print_png:
            time.sleep(0.4)
            png = os.path.join(work, "devices.png")
            with open(png, "wb") as f:
                f.write(base64.b64decode(ws.call("Page.captureScreenshot")["data"]))
            print_png("pc-window/devices.png", png)
        result("300 MB", 240)
        arrived(big)
        grown = peak_private(a) - before
        print("ci_win_devices: 300 MB in %.1f s; the Ferry in between grew by at most %.1f MB" % (
            time.monotonic() - t0, grown / (1 << 20)), flush=True)
        if grown > BIG_MEMORY:
            fail("the file was held in memory")
        # Ph41: look inside the other PC, into its inbox, and save the file that was dropped before
        click = "document.querySelectorAll('%s').forEach(b => { if (b.innerText.includes('%s')) b.click(); })"
        ws.js(click % (".dev_look", "Look inside"))
        wait(lambda: "Ferry inbox" in ws.js("document.getElementById('in_list').innerText"), 30, "the places of the other PC")
        ws.js(click % ("#in_list button", "Ferry inbox"))
        name = os.path.basename(two)
        wait(lambda: name in ws.js("document.getElementById('in_list').innerText"), 30, "the other PC's inbox")
        ws.js("document.querySelector('#in_list input[aria-label=\"Tick %s\"]').click()" % name)
        if print_png:
            with open(png, "wb") as f:
                f.write(base64.b64decode(ws.call("Page.captureScreenshot")["data"]))
            print_png("pc-window/look-inside.png", png)
        ws.js("document.getElementById('in_save').click()")
        got = wait(lambda: ws.js("(()=>{const r=%s.querySelector('.dev_result'); return r.hidden ? '' : r.innerText})()" % CARD),
                   60, "a result of Save to this PC")
        print("ci_win_devices: Save to this PC: %r" % got, flush=True)
        back = os.path.join(a_in, name)
        if "1 file saved to" not in got or a_in not in got or sha(back) != sha(two) \
                or abs(os.path.getmtime(back) - os.path.getmtime(two)) > 0.01:
            fail("Save to this PC")
        time.sleep(1)
        with open(a_log, encoding="utf-8") as f:
            log = f.read()
        if log.count("peer event=send result=ok type=pc n=1") != 3 or log.count("peer event=save result=ok type=pc n=1") != 1 or IDS[1] in log:
            print(log[-4000:])
            fail("the log of the sending Ferry")
        print("ci_win_devices: ALL OK", flush=True)
    finally:
        try:
            if ws is not None:
                ws.call("Browser.close")
        except Exception:
            pass
        for p in started:
            p.kill()
            p.wait(20)
