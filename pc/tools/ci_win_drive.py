"""2.3 Ph43 (design 11.1): Ferry onto a virtual FAT32 disk on the Windows runner and from it onto a PC. Not in the zip.
Called by ci_win_check.py with the unzipped user zip:

1. the window's Settings in a real Edge window: Choose a drive, Copy; first with a foreign "Read me first.txt" in the way;
2. the drive's own .bat installs into an empty %LOCALAPPDATA%; the installed copy runs, and goes on without the disk;
3. the disk is detached three times in the middle of a copy: every file under a real name is a whole one, and the same
   copy again ends well.

Windows calls a virtual disk "fixed", so the window gets it by --test-drive; that switch works only without version.json,
which is why the first copy lacks this one file and the second one adds it.
"""
import base64
import hashlib
import http.client
import json
import os
import shutil
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.dirname(HERE))
import ci_win_devices as W  # noqa: E402
import desktop  # noqa: E402
import ci_win_portable  # noqa: E402  (2.3 Ph60)
import drive  # noqa: E402
import setup_win  # noqa: E402

BAT = drive.TOP[-1]                             # "Install Ferry on this PC.bat"
SIZE_MB = 600
COPY = ("import sys, time; sys.path.insert(0, sys.argv[1]); import drive\n"
        "def say(done, total):\n    print(done, total, flush=True); time.sleep(0.5 if done >= float(sys.argv[5]) * total else 0)\n"
        "try:\n    r = drive.copy_to(sys.argv[2], sys.argv[1], sys.argv[3], sys.argv[4], say)\n"
        "    print('OK %d files, %d bytes' % (r['files'], r['bytes']))\n"
        "except drive.DriveError as e:\n    print('STOPPED', e.reason, repr(e.__context__)); sys.exit(3)\n")


def fail(text):
    print("ci_win_drive: FAILED: " + text, flush=True)
    sys.exit(1)


def note(text):
    print("ci_win_drive: " + text, flush=True)


class Disk:
    """A virtual disk, formatted FAT32, at a free letter."""

    def __init__(self, path):
        self.path = path
        self.letter = next(c for c in "RSUVWXYZ" if not os.path.exists(c + ":\\"))
        self.root = self.letter + ":\\"

    def diskpart(self, *lines, may_fail=False):
        script = self.path + ".txt"
        with open(script, "w", encoding="ascii") as f:
            f.write("\n".join(lines) + "\n")
        r = subprocess.run(["diskpart", "/s", script], capture_output=True, text=True, errors="replace", timeout=120)
        if r.returncode and not may_fail:
            print(r.stdout[-2000:], r.stderr[-1000:])
            fail("diskpart %s" % (lines,))

    def make(self):
        self.diskpart('create vdisk file="%s" maximum=%d type=expandable' % (self.path, SIZE_MB), "attach vdisk",
                      "create partition primary", 'format fs=fat32 quick label="FERRY"', "assign letter=" + self.letter)
        W.wait(lambda: os.path.isdir(self.root), 30, "the virtual disk")

    def pull(self):
        self.diskpart('select vdisk file="%s"' % self.path, "detach vdisk")
        W.wait(lambda: not os.path.isdir(self.root), 30, "the disk to go")

    def plug(self):
        self.diskpart('select vdisk file="%s"' % self.path, "attach vdisk")
        for _ in range(20):
            if os.path.isdir(self.root):
                return
            time.sleep(0.5)
        self.diskpart('select vdisk file="%s"' % self.path, "select partition 1", "assign letter=" + self.letter, may_fail=True)
        W.wait(lambda: os.path.isdir(self.root), 30, "the disk to come back")


def files(folder):
    return {os.path.relpath(os.path.join(d, n), folder).replace(os.sep, "/"): os.path.join(d, n)
            for d, subs, names in os.walk(folder) if "System Volume Information" not in d for n in names}


def only_whole(disk, want, mine, complete=False):
    """`want`: place -> hash of Ferry's files; `mine`: the same for foreign ones."""
    got, extra = files(disk.root), {"Ferry/" + n for n in (drive.MARKER, drive.TMP, drive.BROKEN)}
    for place, path in got.items():
        if place not in extra and W.sha(path) != dict(want, **mine).get(place):
            fail("not a whole file of Ferry: %s (%d bytes)" % (place, os.path.getsize(path)))
    if set(mine) - set(got):
        fail("foreign files are gone: %r" % (set(mine) - set(got)))
    if "Ferry/" + drive.MARKER in got and drive.read_marker(got["Ferry/" + drive.MARKER]) is None:
        fail("a half marker")
    if complete and (set(want) - set(got) or {"Ferry/" + drive.TMP, "Ferry/" + drive.BROKEN} & set(got)):
        fail("not complete: %r" % sorted(set(want) ^ set(got))[:20])
    return len(got)


def copy(src, app, disk, slow_from=9):
    """`slow_from`: from this share of the bytes on, half a second after every block (time to pull the disk)."""
    a = os.path.join(src, app)
    return subprocess.Popen([os.path.join(src, "runtime", "python.exe"), "-I", "-B", "-c", COPY, a, disk.root,
                             os.path.join(src, "runtime"), os.path.join(a, "app", "Ferry.apk"), str(slow_from)],
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, stdin=subprocess.DEVNULL)


def http_json(method, path, port):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
    try:
        c.request(method, path, body=b"" if method == "POST" else None)
        r = c.getresponse()
        return json.loads(r.read().decode("utf-8") or "{}") if r.status == 200 else None
    finally:
        c.close()


def in_the_window(work, src, app, disk, print_png):
    port, data = 8803, os.path.join(work, "data")
    os.makedirs(data)
    with open(os.path.join(data, "ferry-config.json"), "w", encoding="utf-8") as f:
        json.dump({"schema": 1, "start_with_windows": False}, f)
    started, ws = [], None

    def picture(name):
        png = os.path.join(work, name)
        with open(png, "wb") as f:
            f.write(base64.b64decode(ws.call("Page.captureScreenshot")["data"]))
        print_png("pc-window/" + name, png)

    def end_of_copy(secs):
        ws.js("document.getElementById('btn_drive').click()")
        W.wait(lambda: "FERRY TEST" in ws.js("document.getElementById('drive_list').innerText"), 30, "the drive in the list")
        ws.js("document.getElementById('drive_list').scrollIntoView({block: 'center'})")
        picture("drive-list.png")
        ws.js("document.querySelector('#drive_list button').click()")
        W.wait(lambda: ws.js("!document.getElementById('drive_run').hidden"), 10, "the bar")
        return W.wait(lambda: ws.js("(()=>{const m=document.getElementById('drive_msg'); return m.hidden ? '' : m.innerText})()"),
                      secs, "the end of the copy")
    try:
        started.append(subprocess.Popen(
            [os.path.join(src, "runtime", "python.exe"), "-I", os.path.join(src, app, "ferry.py"), "--background", "--no-open",
             "--port", str(port), "--data-dir", data, "--discovery-port=off", "--test-id", "c3000000000043aa", "--test-drive",
             disk.root, "--inbox", os.path.join(work, "in"), "--outbox", os.path.join(work, "out")],
            env=dict(os.environ, FERRY_CI="1", FERRY_NO_WAIT="1"), stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL))
        W.wait(lambda: http_json("GET", "/api/v1/info", port), 40, "the unzipped Ferry")
        ws = W.open_page(desktop.edge_path(), "http://127.0.0.1:%d/local/" % port, os.path.join(work, "profile"), started)
        ws.js("document.getElementById('nav_settings').click()")
        read_me = disk.root + "Read me first.txt"
        with open(read_me, "wb") as f:
            f.write(b"somebody's own notes")
        got = end_of_copy(60)
        note("with a foreign file in the way: %r" % got)
        with open(read_me, "rb") as f:
            if f.read() != b"somebody's own notes" or "Ferry left it alone" not in got or os.path.exists(disk.root + "Ferry"):
                fail("a foreign Read me first.txt")
        os.remove(read_me)
        t0 = time.monotonic()
        got = end_of_copy(240)
        note("in the window: %r after %.1f s" % (got, time.monotonic() - t0))
        if got != drive.MSG_READY:
            fail("the copy from the window")
        picture("drive-ready.png")
        time.sleep(1)
        with open(os.path.join(data, "logs", "ferry-log.txt"), encoding="utf-8") as f:
            log = f.read()
        if "drive event=copy result=failed reason=foreign" not in log or "drive event=copy result=ok" not in log:
            fail("the log rows")
    finally:
        if ws:
            try:
                ws.call("Browser.close")
            except Exception:
                pass
        try:
            http_json("POST", "/local/quit", port)
        except (OSError, http.client.HTTPException):
            pass
        for p in started:
            try:
                p.wait(15)
            except subprocess.TimeoutExpired:
                p.kill()


def install(work, app, disk):
    """The drive's .bat; then the drive is taken away under the running Ferry."""
    la = os.path.join(work, "LocalAppData")
    os.makedirs(la)
    os.makedirs(disk.root + "Ferry\\data")
    with open(disk.root + "Ferry\\data\\ferry-config.json", "w") as f:
        json.dump({"schema": 1, "name": "THE DRIVE"}, f)
    env = dict(os.environ, LOCALAPPDATA=la, FERRY_NO_WAIT="1")
    env.pop("FERRY_CI", None)
    r = subprocess.run('cmd /d /s /c ""%s" --no-pause"' % (disk.root + BAT), env=env, capture_output=True, text=True,
                       errors="replace", timeout=240, stdin=subprocess.DEVNULL, cwd=disk.root)
    note(".bat on the drive -> rc %s\n%s%s" % (r.returncode, r.stdout[-2000:], r.stderr[-2000:]))
    dest = os.path.join(la, "Ferry")
    try:
        if r.returncode or setup_win.MSG_DONE_DRIVE not in r.stdout:
            fail("the .bat on the drive")
        cur = setup_win.read_json(os.path.join(dest, "current.json"))
        if cur != {"app": app, "previous": None, "pending": False}:
            fail("current.json %r" % cur)
        with open(os.path.join(dest, "data", "ferry.pid")) as f:
            image = setup_win.win_image(int(f.read()))
        if not image or not setup_win.same_program(image, os.path.join(dest, "runtime", "pythonw.exe")):
            fail("the running Ferry is %r" % image)
        if os.path.exists(os.path.join(dest, "data", "ferry-config.json")):
            fail("the drive's data came along")
        if (http_json("GET", "/api/v1/info", 8765) or {}).get("version") != app[4:]:
            fail("/api/v1/info of the installed Ferry")
        disk.pull()
        time.sleep(1)
        if not http_json("GET", "/api/v1/info", 8765) or not http_json("GET", "/local/status", 8765)["drive"]["can"]:
            fail("the installed Ferry without the drive")
        note("the installed Ferry runs from %s and goes on without the drive" % image)
    finally:
        try:
            http_json("POST", "/local/quit", 8765)
        except (OSError, http.client.HTTPException):
            pass
        for _ in range(40):
            if not os.path.exists(os.path.join(dest, "data", "ferry.pid")):
                break
            time.sleep(0.25)
        for n in ("launcher.log", os.path.join("logs", "ferry-log.txt")):
            p = os.path.join(dest, "data", n)
            if os.path.isfile(p):
                with open(p, encoding="utf-8", errors="replace") as f:
                    print("---- installed from the drive: %s\n%s" % (n, f.read()[-3000:]))


def pulled_out(src, app, disk, want, mine, share):
    """A new drive; pulled when `share` of the bytes is written."""
    for n in os.listdir(disk.root):
        if n in drive.TOP:
            os.remove(disk.root + n)
        elif n == "Ferry":
            shutil.rmtree(disk.root + n)
    p = copy(src, app, disk, slow_from=share)
    for line in p.stdout:
        done, _, total = line.strip().partition(" ")
        if not done.isdigit():
            fail("before the disk was pulled: %r" % line)
        if int(done) >= share * int(total):
            break
    disk.pull()
    rest = p.stdout.read()
    if p.wait(60) != 3:
        fail("the copy noticed nothing: %s" % rest[-500:])
    disk.plug()
    n = only_whole(disk, want, mine)
    note("pulled out at %d %%: %r; %d whole files, no other" % (share * 100, rest.splitlines()[-1], n))
    if os.path.exists(disk.root + BAT):
        fail("the .bat is there before the rest")
    p = copy(src, app, disk)
    out = p.communicate(timeout=240)[0].splitlines()[-1]
    only_whole(disk, want, mine, complete=True)
    note("copied again: %s" % out)


def check(work, root, app, print_png):
    work = os.path.join(work, "drive")
    src = os.path.join(work, "unzipped", "Ferry")
    shutil.copytree(root, src, ignore=shutil.ignore_patterns("__pycache__", "ferry-selftest.txt"))     # of ci_win_check.py's selftest
    a = os.path.join(src, app)
    if not os.path.isfile(os.path.join(a, "app", "Ferry.apk")):        # pc.yml builds the zip without the app
        os.makedirs(os.path.join(a, "app"))
        W.make(os.path.join(a, "app"), "Ferry.apk", 12 << 20, 1700000000)
        with open(os.path.join(a, "app", "Ferry.apk.json"), "w", encoding="utf-8") as f:
            json.dump({"version_code": 1, "version_name": app[4:], "size": 12 << 20,
                       "sha256": W.sha(os.path.join(a, "app", "Ferry.apk"))}, f)
    plan = drive.plan(a, os.path.join(src, "runtime"), os.path.join(a, "app", "Ferry.apk"))
    want, total = {place: W.sha(p) for place, p in plan}, sum(os.path.getsize(p) for _, p in plan)
    note("%d files, %.1f MB for the drive" % (len(plan), total / 1048576.0))
    if total + (10 << 20) > drive.MIN_FREE:
        fail("Ferry needs more than the 150 MB the window asks for")
    lacks = {n for n in files(a)} - {p[len("Ferry/" + app) + 1:] for p in want if p.startswith("Ferry/" + app)}
    if lacks:
        fail("files of the zip that would not go onto a drive: %r" % sorted(lacks))
    disk = Disk(os.path.join(work, "stick.vhd"))
    disk.make()
    try:
        holiday = b"somebody's photo" * 5000
        with open(disk.root + "holiday.jpg", "wb") as f:
            f.write(holiday)
        mine = {"holiday.jpg": hashlib.sha256(holiday).hexdigest()}
        os.rename(os.path.join(a, "version.json"), os.path.join(work, "version.json"))
        try:
            in_the_window(work, src, app, disk, print_png)
        finally:
            os.rename(os.path.join(work, "version.json"), os.path.join(a, "version.json"))
        only_whole(disk, want, mine)
        p = copy(src, app, disk)
        out = p.communicate(timeout=240)[0]
        if p.returncode or "OK 1 files" not in out:
            fail("the same Ferry again: %s" % out[-800:])
        only_whole(disk, want, mine, complete=True)
        install(work, app, disk)
        disk.plug()
        os.remove(disk.root + "Ferry\\data\\ferry-config.json")
        ci_win_portable.check(work, disk, print_png)       # 2.3 Ph60: run from this disk; it is plugged in afterwards
        for share in (0.1, 0.5, 0.8):
            pulled_out(src, app, disk, want, mine, share)
    finally:
        try:
            disk.diskpart('select vdisk file="%s"' % disk.path, "detach vdisk", may_fail=True)
        except Exception as e:
            note("detach at the end: %r" % e)
    note("ALL OK")
