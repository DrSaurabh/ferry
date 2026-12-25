"""Edge proof of CP318: python edge_proof.py app|tab  (Windows runner, standard library only)."""
import base64, ctypes, hashlib, json, os, random, shutil, socket, struct, subprocess, sys, tempfile, threading, time
import urllib.request
from ctypes import wintypes as W

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "pc"))
import desktop  # noqa: E402  Ferry's own edge_path / edge_args

MODE = sys.argv[1]
TMP = tempfile.mkdtemp(prefix="edgeproof")
SRC, PROFILE = os.path.join(TMP, "files"), os.path.join(TMP, "profile")
u = ctypes.WinDLL("user32", use_last_error=True)
for fn, res, args in (("SendMessageW", ctypes.c_ssize_t, [W.HWND, W.UINT, W.WPARAM, ctypes.c_void_p]),
                      ("PostMessageW", W.BOOL, [W.HWND, W.UINT, W.WPARAM, W.LPARAM]),
                      ("GetDlgItem", W.HWND, [W.HWND, ctypes.c_int]), ("GetWindow", W.HWND, [W.HWND, W.UINT]),
                      ("MoveWindow", W.BOOL, [W.HWND] + [ctypes.c_int] * 4 + [W.BOOL]),
                      ("SetForegroundWindow", W.BOOL, [W.HWND]), ("IsWindowVisible", W.BOOL, [W.HWND]),
                      ("GetClassNameW", ctypes.c_int, [W.HWND, W.LPWSTR, ctypes.c_int]),
                      ("GetWindowTextW", ctypes.c_int, [W.HWND, W.LPWSTR, ctypes.c_int])):
    f = getattr(u, fn); f.restype = res; f.argtypes = args
ENUM = ctypes.WINFUNCTYPE(W.BOOL, W.HWND, W.LPARAM)
u.EnumWindows.argtypes = [ENUM, W.LPARAM]
u.EnumChildWindows.argtypes = [W.HWND, ENUM, W.LPARAM]


def say(tag, x):
    print("RESULT %s %s %s" % (MODE, tag, json.dumps(x, ensure_ascii=False)), flush=True)


class WS:
    """Small WebSocket client for the debugging port."""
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
                    return json.loads(out)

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
        r = self.call("Runtime.evaluate", expression=expr, awaitPromise=True, returnByValue=True, userGesture=False)
        if "exceptionDetails" in r:
            raise RuntimeError(str(r["exceptionDetails"])[:400])
        return r["result"].get("value")


def wait(fn, secs, what):
    end = time.monotonic() + secs
    while time.monotonic() < end:
        try:
            r = fn()
        except OSError:
            r = None
        if r:
            return r
        time.sleep(0.1)
    raise RuntimeError("timeout: " + what)


def text(h, fn=None):
    b = ctypes.create_unicode_buffer(300)
    (fn or u.GetWindowTextW)(h, b, 300)
    return b.value


def cls(h):
    return text(h, u.GetClassNameW)


def tops():
    out = []
    u.EnumWindows(ENUM(lambda h, l: (out.append(h) if u.IsWindowVisible(h) else None, True)[1]), 0)
    return out


def kids(h):
    out = []
    u.EnumChildWindows(h, ENUM(lambda c, l: (out.append(c), True)[1]), 0)
    return out


def make(name, size, mtime):
    p = os.path.join(SRC, name)
    r, left = random.Random(name), size
    with open(p, "wb") as f:
        while left:
            b = r.randbytes(min(left, 1 << 20)); f.write(b); left -= len(b)
    os.utime(p, (mtime, mtime))
    return p


def sha(p):
    with open(p, "rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def want(paths):
    return sorted(([os.path.basename(p), os.path.getsize(p), os.stat(p).st_mtime_ns // 10**6] for p in paths))


def check(ws, tag, paths, before):
    """The page got exactly these files, with date and size, and can send their contents."""
    wait(lambda: ws.js("S.got") > before, 15, "files on the page")
    last = ws.js("S.last")
    meta = sorted([f["name"], f["size"], f["date"]] for f in last["files"]) == want(paths)
    sent = ws.js("sendAll()")
    same = sorted(s.get("sha256", "?") for s in sent) == sorted(sha(p) for p in paths)
    say(tag, {"ok": meta and same, "name_date_size_equal": meta, "contents_equal": same, "event_trusted": last["trusted"],
              "how": last["how"], "files": last["files"]})
    return meta and same


def mouse(x, y, flags=0):
    u.SetCursorPos(int(x), int(y))
    if flags:
        u.mouse_event(flags, 0, 0, 0, 0)
    time.sleep(0.05)


def button_xy(ws, css):
    return ws.js("""(()=>{const r=document.querySelector(%s).getBoundingClientRect(), b=(outerWidth-innerWidth)/2, d=devicePixelRatio;
      return [(screenX+b+r.x+r.width/2)*d, (screenY+outerHeight-innerHeight-b+r.y+r.height/2)*d]})()""" % json.dumps(css))


def real_dialog(ws, hwnd, paths):
    """Real mouse input on the button, then Windows' own dialog filled in through its controls."""
    n, old = ws.js("S.got"), set(tops())
    x, y = button_xy(ws, "#send")
    mouse(x, y); mouse(x, y, 2); mouse(x, y, 4)
    try:
        dlg = wait(lambda: next((h for h in tops() if h not in old and cls(h) == "#32770"), None), 15, "dialog")
    except RuntimeError:
        say("windows", [[cls(h), text(h)] for h in tops()]); say("events", ws.js("S.events")); raise
    say("dialog", {"title": text(dlg), "owner_is_ferry_window": u.GetWindow(dlg, 4) == hwnd, "click": ws.js("S.events")})
    time.sleep(1.5)

    def enter(t):
        box = u.GetDlgItem(dlg, 0x47C)
        edit = next(c for c in ([box] + kids(box) if box else kids(dlg)) if cls(c) == "Edit")
        u.SendMessageW(edit, 0x000C, 0, ctypes.cast(ctypes.c_wchar_p(t), ctypes.c_void_p))
        time.sleep(0.3)
        u.PostMessageW(u.GetDlgItem(dlg, 1), 0x00F5, 0, 0)
        time.sleep(1.5)
    enter(SRC)
    enter(" ".join('"%s"' % os.path.basename(p) for p in paths))
    return check(ws, "a_real_click_and_dialog", paths, n)


DRAG_PS = r"""
Add-Type -AssemblyName System.Windows.Forms
$f = New-Object Windows.Forms.Form; $f.Text='dragsource'; $f.TopMost=$true; $f.StartPosition='Manual'
$f.Location = New-Object Drawing.Point 720,150; $f.Size = New-Object Drawing.Size 250,250
$f.Add_MouseDown({ $d = New-Object Windows.Forms.DataObject; $c = New-Object Collections.Specialized.StringCollection
  foreach ($p in $env:DRAG_FILES.Split('|')) { [void]$c.Add($p) }; $d.SetFileDropList($c)
  $r = $f.DoDragDrop($d, [Windows.Forms.DragDropEffects]::Copy); [Console]::Out.WriteLine("effect=$r"); [Console]::Out.Flush() })
[Windows.Forms.Application]::Run($f)
"""


def real_drop(ws, hwnd, paths):
    """A real Windows (OLE) drag of files from another program's window, moved by real mouse input."""
    n = ws.js("S.got")
    ps = os.path.join(TMP, "drag.ps1")
    with open(ps, "w") as f:
        f.write(DRAG_PS)
    p = subprocess.Popen(["powershell", "-NoProfile", "-STA", "-ExecutionPolicy", "Bypass", "-File", ps],
                         env=dict(os.environ, DRAG_FILES="|".join(paths)), stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    try:
        wait(lambda: any(text(h) == "dragsource" for h in tops()), 30, "drag source")
        time.sleep(1)
        x, y = button_xy(ws, "#card")
        x = min(x, 500)
        mouse(840, 280); mouse(840, 280, 2)
        for i in range(1, 31):
            mouse(840 + (x - 840) * i / 30, 280 + (y - 280) * i / 30, 1)
        time.sleep(0.5)
        mouse(x, y, 4)
        ok = check(ws, "b_real_ole_drop", paths, n)
    finally:
        p.kill(); say("drag_source", p.communicate()[0].decode(errors="replace")[:600])
    return ok


def edge_mb():
    o = subprocess.run(["powershell", "-NoProfile", "-Command",
                        "(Get-Process msedge | Measure-Object PrivateMemorySize64 -Sum).Sum"], capture_output=True).stdout
    return round(int(o or 0) / (1 << 20))


def main():
    os.makedirs(SRC)
    bad = []

    def step(name, fn):
        try:
            ok = fn()
        except Exception as e:
            ok = False
            say(name, {"ok": False, "error": repr(e)[:500]})
        if not ok:
            bad.append(name)

    three = [make("photo 1.jpg", 1234567, 1700000000.123), make("Ünï'code & % #2.mp4", 7654321, 1600000001.5), make("empty.txt", 0, 1500000002)]
    one, two = [make("dropped é.pdf", 345678, 1650000003.25)], [make("d1.bin", 1000, 1650000004), make("d2.bin", 2000, 1650000005)]
    big = make("big 300 MB.bin", 300 << 20, 1712345678.9)
    folder = os.path.join(SRC, "a folder"); os.mkdir(folder)

    srv = subprocess.Popen([sys.executable, os.path.join(HERE, "server.py")], stdout=subprocess.PIPE)
    url = "http://127.0.0.1:%d/" % int(srv.stdout.readline())
    edge = desktop.edge_path()
    args = desktop.edge_args(edge, url) if MODE == "app" else [edge, "--new-window", url]
    extra = ["--remote-debugging-port=0", "--user-data-dir=" + PROFILE, "--no-first-run"]   # not in Ferry: needed for driving
    subprocess.Popen(args + extra, close_fds=True)
    say("start", {"args": args[1:], "added": [extra[0], "--user-data-dir=<temp>", extra[2]]})
    port = wait(lambda: os.path.isfile(os.path.join(PROFILE, "DevToolsActivePort"))
                and open(os.path.join(PROFILE, "DevToolsActivePort")).readline().strip(), 40, "debugging port")
    get = lambda p: json.load(urllib.request.build_opener(urllib.request.ProxyHandler({})).open("http://127.0.0.1:%s%s" % (port, p), timeout=10))
    page = wait(lambda: next((t for t in get("/json/list") if t["type"] == "page" and t["url"] == url), None), 30, "page")
    ws = WS(page["webSocketDebuggerUrl"])
    wait(lambda: ws.js("document.readyState=='complete' && typeof S=='object'"), 20, "page ready")
    hwnd = wait(lambda: next((h for h in tops() if cls(h) == "Chrome_WidgetWin_1" and "Ferry edge proof" in text(h)), None), 20, "window")
    say("edge", {"version": get("/json/version")["Browser"], "window_title": text(hwnd), "display_mode_standalone":
                 ws.js("matchMedia('(display-mode: standalone)').matches"), "screen": [u.GetSystemMetrics(0), u.GetSystemMetrics(1)],
                 "outer_inner": ws.js("[outerWidth,outerHeight,innerWidth,innerHeight,devicePixelRatio]")})

    def pick(paths):
        ws.js("pick.value=''")          # the same file picked again fires no change event otherwise (first run)
        o = ws.call("Runtime.evaluate", expression="pick")["result"]["objectId"]
        ws.call("DOM.setFileInputFiles", files=paths, objectId=o)

    def drop(paths):
        x, y = ws.js("(()=>{const r=card.getBoundingClientRect();return [r.x+r.width/2,r.y+r.height/2]})()")
        for t in ("dragEnter", "dragOver", "drop"):
            ws.call("Input.dispatchDragEvent", type=t, x=x, y=y, data={"items": [], "files": paths, "dragOperationsMask": 1})

    def a():
        n = ws.js("S.got"); pick(three); return check(ws, "a_port_input", three, n)

    def b():
        n = ws.js("S.got"); drop(one); return check(ws, "b_port_drop", one, n)

    def b_folder():
        n = ws.js("S.got"); drop([folder]); wait(lambda: ws.js("S.got") > n, 10, "folder drop")
        r = ws.js("S.last"); say("b_folder", r); return r["dirs"] == [True]

    def c(tag, q):
        n = ws.js("S.got"); pick([big]); wait(lambda: ws.js("S.got") > n, 10, "big file")
        before, peak, stop = edge_mb(), [0], threading.Event()

        def watch():
            while not stop.is_set():
                peak[0] = max(peak[0], edge_mb())
        t = threading.Thread(target=watch); t.start()
        r = ws.js("sendAll(%s)" % json.dumps(q))[0]
        stop.set(); t.join()
        ok = (r.get("content_length") == str(300 << 20) and r.get("transfer_encoding") is None and r["sha256"] == sha(big))
        flat = ok and r["private_mb"]["peak"] - r["private_mb"]["before"] < 20
        r.update(hash_equal=r.get("sha256") == sha(big), flat=flat, edge_private_mb={"before": before, "peak_seen": peak[0]})
        say(tag, r)
        return ok and (flat or "whole" in q)

    step("a_port_input", a)
    step("b_port_drop", b)
    step("b_folder", b_folder)
    step("c_300mb", lambda: c("c_300mb", ""))
    step("c_300mb_slow", lambda: c("c_300mb_slow", "&slow=0.02"))
    step("c_control_whole", lambda: c("c_control_whole", "&whole=1"))
    u.MoveWindow(hwnd, 0, 0, 650, 650, True); u.SetForegroundWindow(hwnd); time.sleep(1)
    step("a_real_click_and_dialog", lambda: real_dialog(ws, hwnd, three))
    step("b_real_ole_drop", lambda: real_drop(ws, hwnd, two))
    try:
        ws.call("Browser.close")
    except Exception:
        pass
    srv.kill()
    say("failed", bad)
    return 1 if bad else 0


sys.exit(main())
