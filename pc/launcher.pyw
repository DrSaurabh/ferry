"""Ferry launcher (2.2, design M208/M247): starts app-<current>\\ferry.py and checks that it started well. A fixed stub."""
import ctypes, json, os, shutil, subprocess, sys, time
ROOT = os.path.dirname(os.path.abspath(__file__))
MSG = ("Ferry couldn't start. Please try again; if it still fails, send the file Ferry\\data\\launcher.log "
       "to the person who gave you Ferry.")
BOXED = 2                                   # ferry.py's exit code after it showed its own message box


def read_json(path):
    try:
        with open(path, encoding="utf-8") as f:
            v = json.load(f)
    except (OSError, ValueError):
        v = None
    return v if isinstance(v, dict) else None


def write_json(path, value):                # M247(4): temp file + os.replace
    with open(path + ".tmp", "w", encoding="utf-8") as f:
        json.dump(value, f)
    os.replace(path + ".tmp", path)


def alive(pid):                             # Windows: OpenProcess + GetExitCodeProcess == STILL_ACTIVE (259)
    k, code = ctypes.WinDLL("kernel32"), ctypes.c_ulong()
    k.OpenProcess.restype = ctypes.c_void_p
    h = k.OpenProcess(0x1000, False, pid)
    ok = bool(h) and bool(k.GetExitCodeProcess(ctypes.c_void_p(h), ctypes.byref(code))) and code.value == 259
    if h:
        k.CloseHandle(ctypes.c_void_p(h))
    return ok


def boot_time():                            # M247(3): a ferry.pid older than this is from before the reboot
    ctypes.windll.kernel32.GetTickCount64.restype = ctypes.c_uint64
    return time.time() - ctypes.windll.kernel32.GetTickCount64() / 1000.0


def run(argv, root=ROOT, exe=sys.executable, spawn=subprocess.Popen, alive=alive, boot_time=boot_time,
        box=lambda text: ctypes.windll.user32.MessageBoxW(None, text, "Ferry", 0x10), timeout=30.0, now=time.time,
        sleep=time.sleep):
    data, cur_path = os.path.join(root, "data"), os.path.join(root, "current.json")
    os.makedirs(data, exist_ok=True)
    ok_path, pid_path = os.path.join(data, "start-ok.json"), os.path.join(data, "ferry.pid")

    def log(text):                          # a PC log EVENT row (tools/review_logs.py reads it)
        with open(os.path.join(data, "launcher.log"), "a", encoding="utf-8") as f:
            f.write("\t".join([time.strftime("%Y-%m-%d %H:%M:%S.000"), "-", "-", "EVENT"] + ["-"] * 5 + [text, "-"]) + "\n")
    apps = sorted((d for d in os.listdir(root) if d.startswith("app-") and not d.endswith((".new", ".old"))
                   and os.path.isdir(os.path.join(root, d))),
                  key=lambda d: [int(x) if x.isdigit() else -1 for x in d[4:].split(".")])
    cur = read_json(cur_path)
    if not cur or cur.get("app") not in apps:   # M247(4): the last good version, else the highest one
        good = "app-%s" % (read_json(ok_path) or {}).get("version")
        cur = {"app": good if good in apps else (apps[-1] if apps else None), "previous": None, "pending": False}
        log("launcher current=missing using=%s" % cur["app"])
    args, marker = [a for a in argv if a == "--background"], lambda: (read_json(ok_path) or {}).get("version")
    start = lambda app: spawn([exe, "-I", os.path.join(root, app, "ferry.py")] + args, cwd=os.path.join(root, app))
    try:
        pid = int(open(pid_path).read().strip()) if os.path.getmtime(pid_path) >= boot_time() else 0
    except (OSError, ValueError):
        pid = 0
    if cur["app"] is None or (pid and alive(pid) and "--after-update" not in argv):
        log("launcher result=%s" % ("running" if cur["app"] else "failed reason=no_app"))
        if cur["app"] is None:
            box(MSG)
            return 1
        start(cur["app"])                   # Ferry runs already: this copy asks it to open its window (§9.1)
        return 0
    t0 = now()
    while pid and alive(pid) and now() - t0 < timeout:  # --after-update: the old Ferry is still quitting
        sleep(0.5)
    os.remove(ok_path) if os.path.exists(ok_path) else None
    child, t0, want, pending, prev = start(cur["app"]), now(), cur["app"][4:], cur.get("pending"), cur.get("previous")
    while now() - t0 < timeout and child.poll() is None and marker() != want:
        sleep(0.25)
    rc = child.poll()
    if marker() == want or rc == 0:         # rc 0 before the marker: it handed over to a running Ferry
        if pending and marker() == want:    # the first good start of a new version (a hand-over is none: CX1)
            write_json(cur_path, dict(cur, pending=False))
            for old in [a for a in apps if a not in (cur["app"], prev)][:-1]:
                shutil.rmtree(os.path.join(root, old), ignore_errors=True)
        log("launcher result=%s app=%s" % ("ok" if marker() == want else "handed_over", cur["app"]))
        return 0
    reason = "no_marker" if rc is None else "exited_%s" % rc
    child.kill() if pending and rc is None else None    # M208: a new version without its marker is stopped …
    if pending and prev in apps:            # … and the previous one starts again (once: no loop)
        write_json(cur_path, {"app": prev, "previous": None, "pending": False})
        write_json(os.path.join(data, "update-result.json"), {"version": want, "ok": False})   # for the window (M208)
        start(prev)
        log("update step=launch result=rolled_back reason=%s from=%s to=%s" % (reason, cur["app"], prev))
        return 1
    log("launcher result=failed reason=%s app=%s" % (reason, cur["app"]))
    box(MSG) if pending or rc not in (None, BOXED) else None   # M247(5): no silent nothing
    return 1


if __name__ == "__main__":
    sys.exit(run(sys.argv[1:]))
