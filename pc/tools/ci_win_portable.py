"""2.3 Ph60 (design 11.2, G1, G3): Ferry run from the virtual FAT32 disk on the Windows runner, as a person does it: the
drive's .bat, the real Edge window, the runner's own profile. Not in the zip. Called by ci_win_drive.py with the filled disk.

1. it runs, a file arrives in this PC's own Downloads\\Phone, the window is closed (WM_CLOSE) and Ferry ends by itself;
   what is new in the profile afterwards is listed, and nothing of it may be Ferry's but that file; nothing holds the drive;
2. the disk is detached in the middle of an upload: the process ends and leaves no unfinished file;
3. a write-protected disk; 4. a PC where a Ferry runs already.
"""
import base64
import ctypes
import faulthandler
import http.client
import json
import os
import socket
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.dirname(HERE))
import ci_win_devices as W  # noqa: E402
import desktop  # noqa: E402
import ferry  # noqa: E402
import names  # noqa: E402
import portable  # noqa: E402
import setup_win  # noqa: E402

BAT = "Run Ferry without installing.bat"
PORT = 8765


def suspicious(path):
    """A path in the profile that only Ferry could have touched here. The start-up folder by its whole name: Firefox's own
    background task on the runner writes a "startupCache" (28 Dec 2026)."""
    p = path.lower()
    return "\\startup\\" in p + "\\" or any(w in p for w in (
        "ferry", "\\desktop\\", "\\start menu\\", ".pyc", "\\downloads\\", "powershell", "thumbcache"))


def fail(text):
    print("ci_win_portable: FAILED: " + text, flush=True)
    sys.exit(1)


def note(text):
    print("ci_win_portable: " + text, flush=True)


def ask(method, path, body=None, headers=None):
    c = http.client.HTTPConnection("127.0.0.1", PORT, timeout=10)
    try:
        c.request(method, path, body=body, headers=headers or {})
        r = c.getresponse()
        return r.status, json.loads(r.read().decode("utf-8") or "{}")
    finally:
        c.close()


def answers():
    try:
        return ask("GET", "/api/v1/info")[0] == 200
    except (OSError, http.client.HTTPException):
        return False


class Process:
    """A handle taken while it runs: the name of its .exe can't be asked for once the disk is gone, so that says nothing
    about whether it still runs."""

    def __init__(self, pid):
        self.k = ctypes.WinDLL("kernel32", use_last_error=True)
        self.k.OpenProcess.restype = ctypes.c_void_p
        self.h = ctypes.c_void_p(self.k.OpenProcess(0x00100000 | 0x1000, False, pid))      # SYNCHRONIZE, QUERY_LIMITED
        if not self.h.value:
            fail("OpenProcess %s: %s" % (pid, ctypes.get_last_error()))

    def runs(self):
        return self.k.WaitForSingleObject(self.h, 0) == 0x102                              # WAIT_TIMEOUT

    def code(self):
        n = ctypes.c_ulong()
        self.k.GetExitCodeProcess(self.h, ctypes.byref(n))
        return n.value


class Stick:
    def __init__(self, disk, wins):
        self.disk, self.wins = disk, wins
        self.root = disk.root + "Ferry"
        self.pid = None

    def run_bat(self):
        env = dict(os.environ)
        env.pop("FERRY_CI", None)
        r = subprocess.run('cmd /d /s /c ""%s" --no-pause"' % (self.disk.root + BAT), env=env, timeout=60, stdin=subprocess.DEVNULL,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, cwd=os.environ["SystemRoot"])
        if r.returncode:
            fail(".bat -> rc %s" % r.returncode)

    def start(self, writable=True):
        self.run_bat()
        t0 = time.monotonic()
        W.wait(answers, 60, "Ferry from the drive")
        if writable:
            W.wait(lambda: os.path.isfile(os.path.join(self.root, "data", "ferry.pid")), 20, "ferry.pid")
            with open(os.path.join(self.root, "data", "ferry.pid")) as f:
                self.pid = int(f.read())
        else:
            self.pid = self.pids()[0]
        self.process = Process(self.pid)
        image = setup_win.win_image(self.pid) or ""
        if not image.lower().startswith(self.disk.root.lower()):
            fail("runs from %r" % image)
        win = W.wait(self.window, 60, "the Edge window")
        if writable:
            W.wait(lambda: "window action=page" in self.log().rpartition("drive event=portable result=ok\t")[2], 60, "the page")
        time.sleep(3)
        note("runs after %.1f s, pid %s, window %r" % (time.monotonic() - t0, self.pid, self.wins.text(win)))

    def pids(self):
        """pythonw.exe of the drive."""
        out = subprocess.run(["powershell", "-NoProfile", "-Command", "Get-CimInstance Win32_Process -Filter \"Name='pythonw.exe'\" | "
                              "ForEach-Object { '' + $_.ProcessId + '|' + $_.CommandLine }"], capture_output=True, text=True, timeout=60).stdout
        return [int(ln.split("|", 1)[0]) for ln in out.splitlines() if "--portable" in ln]

    def window(self):
        return next((h for h in self.wins.tops() if self.wins.text(h, "GetClassNameW") == "Chrome_WidgetWin_1"
                     and self.wins.text(h).startswith("Ferry")), None)

    def log(self):
        p = os.path.join(self.root, "data", "logs", "ferry-log.txt")
        if not os.path.isfile(p):
            return ""
        with open(p, encoding="utf-8", errors="replace") as f:
            return f.read()

    def no_windows(self):
        """Windows that the installed Ferry of the steps before left open."""
        n, end = 0, time.monotonic() + 30
        while self.window():
            if time.monotonic() > end:
                fail("a Ferry window doesn't close")
            self.close_window()
            time.sleep(1)
            n += 1
        return n

    def close_window(self):
        self.wins.u.PostMessageW(self.window(), 0x0010, 0, 0)       # WM_CLOSE: the X

    def ended(self, secs, what):
        t0 = time.monotonic()
        W.wait(lambda: not self.process.runs(), secs, what)
        note("%s: the process ended after %.1f s, exit code %#x" % (what, time.monotonic() - t0, self.process.code()))
        if self.process.code():
            fail("it didn't end by itself")


def snapshot(folder):
    """Every file and folder below, junctions not followed. The size and time come with the listing (seconds);
    os.walk with os.stat of each file hadn't ended after 13 minutes in the runner's profile."""
    out, todo = {}, [folder]
    while todo:
        try:
            with os.scandir(todo.pop()) as it:
                for e in it:
                    try:
                        st = e.stat(follow_symlinks=False)
                        if e.is_dir(follow_symlinks=False):
                            out[e.path] = None
                            if getattr(st, "st_reparse_tag", 0) not in (0xA0000003, 0xA000000C):     # junction, link
                                todo.append(e.path)
                        else:
                            out[e.path] = (st.st_size, st.st_mtime_ns)
                    except OSError:
                        pass
        except OSError:
            pass
    return out


def run_values():
    import winreg
    out = {}
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, desktop.RUN_KEY) as k:
            for i in range(200):
                n, v, _ = winreg.EnumValue(k, i)
                out[n] = v
    except OSError:
        pass
    return out


def slow_upload(name, size):
    s = socket.create_connection(("127.0.0.1", PORT), timeout=30)
    s.sendall(("POST /api/v1/upload?name=%s&size=%d HTTP/1.0\r\nHost: 127.0.0.1:%d\r\nContent-Length: %d\r\n\r\n"
               % (name, size, PORT, size)).encode() + b"x" * (size - 1))
    return s


def parts(inbox):
    return [n for n in (os.listdir(inbox) if os.path.isdir(inbox) else []) if n.endswith(".part")]


def visit(stick, inbox, work, print_png):
    """1. A whole visit, and what is left of it."""
    profile = os.environ["USERPROFILE"]
    t0 = time.monotonic()
    before, run_before = snapshot(profile), run_values()
    note("%d entries in the profile, listed in %.1f s" % (len(before), time.monotonic() - t0))
    stick.start()
    marker = portable.read_marker(stick.root)
    st, info = ask("GET", "/api/v1/info")
    if info.get("id") != portable.device_id(marker["id"], names.computer_name()):
        fail("the id %r" % info.get("id"))
    st, status = ask("GET", "/local/status")
    if status["problems"] or not status.get("portable") or os.path.normcase(status["folders"]["inbox"]) != os.path.normcase(inbox):
        fail("status %r %r" % (status["problems"], status["folders"]))
    if os.path.exists(inbox):
        fail("the inbox folder is there before the first file")
    st, r = ask("POST", "/api/v1/upload?name=ferry-ci-visit.jpg&size=5", b"visit")
    if st != 200 or r["result"] != "saved" or r.get("loc") != {"root": "inbox", "parts": ["ferry-ci-visit.jpg"]}:
        fail("upload %s %r" % (st, r))
    st, roots = ask("GET", "/api/v1/fs/roots")
    note("roots: %s" % [x["id"] for x in roots["roots"]])
    letter = stick.disk.letter
    st, top = ask("GET", "/api/v1/fs/list?root=%s" % letter)
    st, inner = ask("GET", "/api/v1/fs/list?root=%s&p=Ferry" % letter)
    shown = [e["name"] for e in inner.get("entries", [])]
    if {n.lower() for n in shown} & {"data", "runtime", marker["app"].lower()} or "outbox" not in shown:
        fail("others see of the drive: %r" % shown)

    started = []                                 # a second page, only to look at: a normal window with a debugging port
    ws = W.open_page(desktop.edge_path(), "http://127.0.0.1:%d/local/" % PORT, os.path.join(work, "profile-look"), started)
    for sec, name in (("status", "portable-status.png"), ("folders", "portable-folders.png"), ("settings", "portable-settings.png")):
        ws.js("document.getElementById('nav_%s').click()" % sec)
        time.sleep(0.5)
        png = os.path.join(work, name)
        with open(png, "wb") as f:
            f.write(base64.b64decode(ws.call("Page.captureScreenshot")["data"]))
        print_png("pc-window/" + name, png)
    if ws.js("document.getElementById('drive_run_box').hidden"):
        fail("the two lines aren't shown")
    ws.js("location.href = 'about:blank'")       # it goes as a page does; Browser.close would end it without a word
    W.wait(lambda: "/local/gone" in stick.log(), 20, "the second page's goodbye")
    try:
        ws.call("Browser.close")
    except Exception:
        pass
    started[0].wait(20)
    time.sleep(14)
    if not stick.process.runs():
        fail("ended although its first window is open")
    stick.close_window()
    stick.ended(40, "the window closed")
    if answers():
        fail("still answers")
    log = stick.log()
    if "drive event=portable result=ok quit=window" not in log or "window action=open via=edge" not in log or "runkey" in log:
        fail("the log:\n" + log[-3000:])
    time.sleep(3)
    os.rename(os.path.join(stick.root, "runtime"), os.path.join(stick.root, "runtime-x"))       # fails while anything holds it
    os.rename(os.path.join(stick.root, "runtime-x"), os.path.join(stick.root, "runtime"))
    note("nothing holds the drive")

    after = snapshot(profile)
    new = sorted(p for p, v in after.items() if before.get(p, 0) != v)
    edge = os.path.normcase(os.path.join(os.environ["LOCALAPPDATA"], "Microsoft", "Edge"))
    others = [p for p in new if not os.path.normcase(p).startswith((edge, os.path.normcase(work)))]
    note("new or changed in the profile outside Edge's own folder (%d):\n  %s" % (len(others), "\n  ".join(others[:80])))
    ours = [inbox, os.path.join(inbox, "ferry-ci-visit.jpg")]
    lost = [p for p in before if p not in after and "Downloads" in p]
    if lost or [p for p in ours if p not in others]:
        fail("Downloads: %r %r" % (lost, others))
    foreign = [p for p in others if p not in ours and suspicious(p)]
    if foreign:
        fail("left on the PC: %r" % foreign)
    if run_values() != run_before:
        fail("the start-up entries: %r" % run_values())
    if os.path.exists(os.path.join(os.environ["LOCALAPPDATA"], "Ferry")):
        fail("%LOCALAPPDATA%\\Ferry")
    traces = []
    for p in new:
        if p not in ours and after[p]:
            try:
                with open(p, "rb") as f:
                    data = f.read(64 << 20)
            except OSError:
                continue
            if b"127.0.0.1:%d/local" % PORT in data or ("127.0.0.1:%d/local" % PORT).encode("utf-16-le") in data:
                traces.append(p)
    note("the window's address in any of these or Edge's own files: %r" % traces)
    if traces:
        fail("the PC remembers Ferry's window")
    on_drive = snapshot(stick.root)
    if [p for p in on_drive if p.endswith(".pyc") or os.path.basename(p) == "thumbs"]:
        fail(".pyc or pictures on the drive")
    os.remove(ours[1])
    os.rmdir(inbox)


def pulled(stick, inbox):
    """2. The disk goes in the middle of an upload."""
    stick.start()
    s = slow_upload("ferry-ci-film.mp4", 3000000)
    W.wait(lambda: parts(inbox), 10, "the upload")
    stick.disk.pull()
    stick.ended(30, "the disk detached")
    s.close()
    if os.listdir(inbox):
        fail("left in the inbox: %r" % os.listdir(inbox))
    os.rmdir(inbox)
    stick.close_window()
    W.wait(lambda: not stick.window(), 20, "the window to go")


def read_only(stick):
    """3. A write-protected drive."""
    path = stick.disk.path
    stick.disk.diskpart('select vdisk file="%s"' % path, "attach vdisk readonly")
    for _ in range(20):
        if os.path.isdir(stick.root):
            break
        time.sleep(0.5)
    else:
        stick.disk.diskpart('select vdisk file="%s"' % path, "select partition 1", "assign letter=" + stick.disk.letter, may_fail=True)
    W.wait(lambda: os.path.isdir(stick.root), 30, "the protected disk")
    try:
        with open(stick.disk.root + "x", "wb"):
            fail("the disk isn't protected")
    except OSError:
        pass
    stick.start(writable=False)
    st, status = ask("GET", "/local/status")
    if status["problems"] != [portable.MSG_READ_ONLY]:
        fail("problems %r" % status["problems"])
    stick.close_window()
    stick.ended(40, "the protected drive, window closed")
    stick.disk.pull()


def already(stick, work):
    """4. This PC has a Ferry that runs."""
    own = W.start_ferry(work, "own", PORT, "c3000000000060aa")
    try:
        W.wait(answers, 40, "this PC's Ferry")
        old = set(stick.wins.tops())
        stick.run_bat()
        box = W.wait(lambda: next((h for h in stick.wins.tops() if h not in old and stick.wins.text(h, "GetClassNameW") == "#32770"
                                   and stick.wins.text(h) == "Ferry"), None), 40, "the message")
        said = [stick.wins.text(c) for c in stick.wins.kids(box)]
        note("the message: %r" % said)
        if portable.MSG_OTHER not in said:
            fail("the message")
        stick.wins.u.PostMessageW(box, 0x0010, 0, 0)
        W.wait(lambda: not stick.pids(), 30, "the one from the drive to go")
        if ask("GET", "/api/v1/info")[1].get("id") != "c3000000000060aa":
            fail("this PC's own Ferry")
    finally:
        try:
            ask("POST", "/local/quit")
        except (OSError, http.client.HTTPException):
            pass
        try:
            own[0].wait(15)
        except subprocess.TimeoutExpired:
            own[0].kill()
        stick.no_windows()


def check(work, disk, print_png):
    work = os.path.join(work, "portable")
    os.makedirs(work)
    inbox = os.path.join(ferry.win_known_folder(ferry.FOLDERID_DOWNLOADS), "Phone")
    if answers():
        fail("something runs on port %d" % PORT)
    # The selftest and the "used-none" Ferry of ci_win_check.py, which aren't portable, made this folder on the runner
    # before. It is only renamed and put back: a visit must begin on a PC without it, or "no folder before the first
    # file" would prove nothing.
    aside, was = inbox + " (before ci_win_portable)", None
    if os.path.exists(inbox):
        was = {os.path.relpath(p, inbox): v for p, v in snapshot(inbox).items()}
        note("%s is there from an earlier step (%d entries), set aside: %r" % (inbox, len(was), sorted(was)[:20]))
        os.rename(inbox, aside)
    if os.path.exists(inbox):
        fail("%s is still there" % inbox)
    stick = Stick(disk, W.Windows())
    faulthandler.dump_traceback_later(480, exit=True)       # where it hangs, before the job's own limit hides it
    try:
        note("%d windows from before closed: Ferry's is Edge's only one now" % stick.no_windows())
        visit(stick, inbox, work, print_png)
        pulled(stick, inbox)
        read_only(stick)
        disk.plug()
        already(stick, work)
        if os.path.exists(inbox):
            fail("the last two parts made %s" % inbox)
        if was is not None and {os.path.relpath(p, aside): v for p, v in snapshot(aside).items()} != was:
            fail("the folder set aside has changed")
    finally:
        faulthandler.cancel_dump_traceback_later()
        if was is not None and not os.path.exists(inbox):
            os.rename(aside, inbox)
        if os.path.isdir(stick.root):
            for n in (os.path.join("logs", "ferry-log.txt"), os.path.join("logs", "console.txt"), "launcher.log", "ferry-error.log"):
                p = os.path.join(stick.root, "data", n)
                if os.path.isfile(p):
                    with open(p, encoding="utf-8", errors="replace") as f:
                        print("---- run from the drive: %s\n%s" % (n, f.read()[-6000:]))
    note("ALL OK")
