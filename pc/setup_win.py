"""Ferry 2.2 install step (design §9.6 = M207, M248; plan Ph26c, CP228, CP230). Python standard library only.

Ferry.bat in the unzipped folder runs  runtime\\python.exe -I app-<ver>\\setup_win.py [--no-pause]  and this file
copies runtime\\, app-<ver>\\, launcher.pyw and LICENSES\\ into %LOCALAPPDATA%\\Ferry\\ (data in ...\\Ferry\\data\\,
never touched), removes the "downloaded from the internet" mark from the copies, makes the Start-menu and Desktop
shortcuts "Ferry", writes current.json (pending) LAST and starts Ferry through the launcher.

Safety (VISION rule 0): until current.json is replaced, the installed Ferry stays exactly as it was; a new app folder
is copied under a temporary name first; a newer zip first asks the running Ferry to quit (/local/quit, no token,
CP230) and only kills it when its process image is this install's runtime\\pythonw.exe. An older or equal zip
changes nothing (M248a). Every function takes its Windows pieces as arguments so pytest can pass fakes.

2.3 Ph43 (design 11.1): `Install Ferry on this PC.bat` on a pen drive made by drive.py calls it with --drive. The files
are then in <drive>\\Ferry, and ferry-drive.json there says which app-<ver> is whole; the rest is the same step.
"""
from __future__ import annotations

import http.client
import json
import os
import re
import shutil
import subprocess
import sys
import time
from typing import Callable, List, Optional

PORT = 8765
QUIT_WAIT_S = 10.0
LNK_SCRIPT = ("$s=New-Object -ComObject WScript.Shell; "
              "foreach($d in @([Environment]::GetFolderPath('Desktop'),[Environment]::GetFolderPath('Programs'))){"
              "$l=$s.CreateShortcut((Join-Path $d 'Ferry.lnk')); $l.TargetPath=$env:FERRY_LNK_TARGET; "
              "$l.Arguments=$env:FERRY_LNK_ARGS; $l.WorkingDirectory=$env:FERRY_LNK_DIR; $l.Description='Ferry'; "
              "$l.Save()}")
MSG_FOREIGN = "Quit Ferry from its tray icon, then run Ferry.bat again."
BAT, DRIVE_BAT = "Ferry.bat", "Install Ferry on this PC.bat"
MSG_DONE = "Ferry is set up. You can delete the folder you unzipped."
MSG_DONE_DRIVE = "Ferry is set up on this PC. You can take the drive out after Windows says it's safe."
MSG_DRIVE = ("Ferry isn't complete on this drive.\n"
             "On a PC with Ferry: open Settings, Put Ferry on a pen drive, and click Copy again.")
MSG_TEMP = ("Ferry can't be set up from this folder (it is a temporary folder or inside the zip).\n"
            "Right-click the zip, choose Extract All, then double-click Ferry.bat in the extracted folder.")


def version_key(app: Optional[str]) -> List[int]:
    """'app-2.2.262' -> [2, 2, 262]; anything else sorts lowest."""
    if not app or not app.startswith("app-"):
        return [-1]
    return [int(x) if x.isdigit() else -1 for x in app[4:].split(".")]


def read_json(path: str) -> Optional[dict]:
    try:
        with open(path, encoding="utf-8") as f:
            v = json.load(f)
    except (OSError, ValueError):
        return None
    return v if isinstance(v, dict) else None


def write_json(path: str, value: dict) -> None:   # M247(4): temp file + os.replace
    with open(path + ".tmp", "w", encoding="utf-8") as f:
        json.dump(value, f)
    os.replace(path + ".tmp", path)


def log_row(data: str, text: str) -> None:
    """A PC log EVENT row in data\\launcher.log (same format as launcher.pyw; tools/review_logs.py reads it)."""
    try:
        os.makedirs(data, exist_ok=True)
        with open(os.path.join(data, "launcher.log"), "a", encoding="utf-8") as f:
            f.write("\t".join([time.strftime("%Y-%m-%d %H:%M:%S.000"), "-", "-", "EVENT"] + ["-"] * 5 + [text, "-"])
                    + "\n")
    except OSError:
        pass


def is_temp_or_zip(folder: str, env=None) -> bool:
    """M207(1): refuse to run from a temp folder (Windows' "run from inside the zip" lands there) or a .zip path."""
    env = os.environ if env is None else env
    f = os.path.normcase(os.path.abspath(folder))
    if any(part.lower().endswith(".zip") for part in f.replace("/", "\\").split("\\")):
        return True
    for k in ("TEMP", "TMP"):
        t = env.get(k)
        if t:
            t = os.path.normcase(os.path.abspath(t))
            if f == t or f.startswith(t.rstrip("\\/") + os.sep):
                return True
    return False


def installed_app(dest: str) -> Optional[str]:
    """The installed version's folder name (current.json), only if that folder still holds ferry.py."""
    cur = read_json(os.path.join(dest, "current.json")) or {}
    app = cur.get("app")
    if isinstance(app, str) and os.path.isfile(os.path.join(dest, app, "ferry.py")):
        return app
    return None


def drive_app(root: str) -> Optional[str]:
    """2.3 Ph43: the version on a pen drive, as drive.py's ferry-drive.json names it (written last, when it is whole)."""
    app = (read_json(os.path.join(root, "ferry-drive.json")) or {}).get("app")
    if isinstance(app, str) and re.match(r"^app-[0-9A-Za-z][0-9A-Za-z.\-]*$", app) \
            and os.path.isfile(os.path.join(root, app, "ferry.py")):
        return app
    return None


def same_tree(a: str, b: str) -> bool:
    """Same files with the same sizes (the runtime is only replaced when its pinned version changed, M248b)."""
    def listing(root):
        out = set()
        for d, _, files in os.walk(root):
            for n in files:
                p = os.path.join(d, n)
                out.add((os.path.relpath(p, root).lower(), os.path.getsize(p)))
        return out
    return os.path.isdir(b) and listing(a) == listing(b)


def unblock(root: str, is_win: bool) -> None:
    """M207(2): remove the :Zone.Identifier stream ("this file came from the internet") from every copied file."""
    if not is_win:
        return
    for d, _, files in os.walk(root):
        for n in files:
            try:
                os.remove(os.path.join(d, n) + ":Zone.Identifier")
            except OSError:
                pass


def copy_in(src: str, dst: str, is_win: bool) -> None:
    """Copy a folder or file to dst under a temporary name, then put it in place (a half copy never counts)."""
    new, old = dst + ".new", dst + ".old"
    for p in (new, old):
        shutil.rmtree(p, ignore_errors=True) if os.path.isdir(p) else (os.remove(p) if os.path.exists(p) else None)
    if os.path.isdir(src):
        shutil.copytree(src, new)
    else:
        shutil.copy2(src, new)
    unblock(new, is_win) if os.path.isdir(new) else unblock_file(new, is_win)
    if os.path.exists(dst):
        os.replace(dst, old)
        try:
            os.replace(new, dst)
        except OSError:
            os.replace(old, dst)        # put the old one back: the install stays as it was
            raise
        shutil.rmtree(old, ignore_errors=True) if os.path.isdir(old) else os.remove(old)
    else:
        os.replace(new, dst)


def unblock_file(path: str, is_win: bool) -> None:
    if is_win:
        try:
            os.remove(path + ":Zone.Identifier")
        except OSError:
            pass


# ------------------------------------------------------------------ the running Ferry (M248b, CP230)
def _kernel32():
    import ctypes
    k = ctypes.WinDLL("kernel32", use_last_error=True)
    k.OpenProcess.restype = ctypes.c_void_p
    return ctypes, k


def win_alive(pid: int) -> bool:
    ctypes, k = _kernel32()
    code = ctypes.c_ulong()
    h = k.OpenProcess(0x1000, False, pid)
    ok = bool(h) and bool(k.GetExitCodeProcess(ctypes.c_void_p(h), ctypes.byref(code))) and code.value == 259
    if h:
        k.CloseHandle(ctypes.c_void_p(h))
    return ok


def win_image(pid: int) -> Optional[str]:
    """QueryFullProcessImageNameW: the process's exe path (None when it can't be read)."""
    ctypes, k = _kernel32()
    h = k.OpenProcess(0x1000, False, pid)
    if not h:
        return None
    try:
        buf, size = ctypes.create_unicode_buffer(1024), ctypes.c_ulong(1024)
        if k.QueryFullProcessImageNameW(ctypes.c_void_p(h), 0, buf, ctypes.byref(size)):
            return buf.value
        return None
    finally:
        k.CloseHandle(ctypes.c_void_p(h))


def win_kill(pid: int) -> bool:
    ctypes, k = _kernel32()
    h = k.OpenProcess(0x0001, False, pid)
    if not h:
        return False
    try:
        return bool(k.TerminateProcess(ctypes.c_void_p(h), 1))
    finally:
        k.CloseHandle(ctypes.c_void_p(h))


def post_quit(port: int = PORT) -> Optional[int]:
    """POST /local/quit on 127.0.0.1 (loopback + Host rules, no token: M248, CP230)."""
    try:
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=3.0)
        try:
            c.request("POST", "/local/quit", body=b"",
                      headers={"Host": "127.0.0.1:%d" % port, "Content-Length": "0"})
            return c.getresponse().status
        finally:
            c.close()
    except (OSError, http.client.HTTPException):
        return None


def conf_port(data: str) -> int:
    """The port in data\\ferry-config.json (the window's setting), else 8765."""
    p = (read_json(os.path.join(data, "ferry-config.json")) or {}).get("port")
    return p if isinstance(p, int) and not isinstance(p, bool) and 1 <= p <= 65535 else PORT


def quit_by_ports(port: int, post: Callable[[int], Optional[int]] = None) -> Optional[int]:
    """/local/quit on the port in the settings, then on 8765: a port changed in the window counts only after a restart,
    so the running Ferry may still be on the old one (R204)."""
    post = post or post_quit
    answer = post(port)
    return post(PORT) if answer is None and port != PORT else answer


def same_program(a: str, b: str) -> bool:
    try:
        return os.path.samefile(a, b)        # also a short (8.3) and a long spelling of one path
    except OSError:
        return os.path.normcase(os.path.abspath(a)) == os.path.normcase(os.path.abspath(b))


def stop_running(dest: str, alive: Callable[[int], bool], image: Callable[[int], Optional[str]],
                 kill: Callable[[int], bool], quit_=None, sleep=time.sleep, now=time.time,
                 wait_s: float = QUIT_WAIT_S) -> str:
    """Make sure no Ferry of this install runs. Returns not_running | quit | killed | foreign.
    The PID fallback kills only this install's runtime\\pythonw.exe (CP230): never another program that got the PID."""
    try:
        with open(os.path.join(dest, "data", "ferry.pid"), encoding="ascii") as f:
            pid = int(f.read().strip())
    except (OSError, ValueError):
        pid = 0
    if not pid or not alive(pid):
        return "not_running"
    want = os.path.join(dest, "runtime", "pythonw.exe")
    answer = quit_() if quit_ else quit_by_ports(conf_port(os.path.join(dest, "data")))
    img = image(pid) if answer is None else None
    if img and not same_program(img, want) and alive(pid):
        return "not_running"                 # CS203: a stale ferry.pid; another program got the number since
    t0 = now()
    while alive(pid) and now() - t0 < wait_s:
        sleep(0.25)
    if not alive(pid):
        return "quit"
    img = image(pid)
    if not img or not same_program(img, want):
        return "foreign"
    kill(pid)
    t0 = now()
    while alive(pid) and now() - t0 < 5.0:
        sleep(0.25)
    return "foreign" if alive(pid) else "killed"


# ------------------------------------------------------------------ a 2.1 Ferry still running (M207(5))
MSG_OLD = "An older Ferry is running - close its black window. Setup continues by itself once it is closed."
OLD_WAIT_S = 600.0


def get_info_version(port: int = PORT) -> Optional[str]:
    """The version /api/v1/info answers on 127.0.0.1 (None: nothing answers, or not a Ferry)."""
    try:
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=2.0)
        try:
            c.request("GET", "/api/v1/info", headers={"Host": "127.0.0.1:%d" % port})
            r = c.getresponse()
            v = json.loads(r.read().decode("utf-8")).get("version") if r.status == 200 else None
            return v if isinstance(v, str) else None
        finally:
            c.close()
    except (OSError, ValueError, AttributeError, http.client.HTTPException):
        return None


def older_than_22(ver: Optional[str]) -> bool:
    parts = [int(x) if x.isdigit() else -1 for x in (ver or "").split(".")]
    return bool(ver) and parts[:2] < [2, 2]


def wait_old_ferry(data: str, info=get_info_version, say: Callable[[str], None] = print, sleep=time.sleep,
                   now=time.time, wait_s: float = OLD_WAIT_S, bat: str = BAT) -> bool:
    """M207(5): a 2.1 Ferry holds the port -> ask the person to close its window and wait (no port fight).
    True = the port is free of a 2.1 Ferry (at once or after waiting); False = still running after wait_s."""
    old = info()
    if not older_than_22(old):
        return True
    say(MSG_OLD)
    t0 = now()
    while now() - t0 < wait_s:
        sleep(2.0)
        if not older_than_22(info()):
            log_row(data, "pc.setup step=old_running result=closed found=%s" % old)
            return True
    log_row(data, "pc.setup step=old_running result=failed found=%s" % old)
    say("The older Ferry is still running. Close its black window, then double-click %s again." % bat)
    return False


# ------------------------------------------------------------------ migration from 2.1 (M207(6), §9.4, CP233)
OLD_MARKS = ("ferry.py", "ferry-state.json")         # a 2.1 folder holds both
MIGRATE_FILES = ("ferry-state.json", "ferry-config.json")
FOUND_NAME = "migrate-found.json"                   # for the window's first-run question (Copy / Skip)


def is_old_ferry(folder: str) -> bool:
    return all(os.path.isfile(os.path.join(folder, n)) for n in OLD_MARKS)


def _subdirs(folder: str) -> List[str]:
    try:
        return sorted(os.path.join(folder, n) for n in os.listdir(folder) if os.path.isdir(os.path.join(folder, n)))
    except OSError:
        return []


def find_old_ferry(src_root: str, user_dirs: List[str], beside: bool = True) -> List[str]:
    """M207(6): 2.1 folders next to the unzipped 2.2 folder, and Ferry* folders (one level) in Documents, Desktop,
    Downloads. Read only. Returns every one found (the window asks only when exactly one is found).
    ``beside`` False: a pen drive, where an old Ferry is likely another PC's."""
    cands = []
    for parent in (os.path.dirname(src_root), os.path.dirname(os.path.dirname(src_root))) if beside else ():
        for d in _subdirs(parent):
            cands += [d, os.path.join(d, "Ferry")]
    for base in user_dirs:
        for d in _subdirs(base):
            if os.path.basename(d).lower().startswith("ferry"):
                cands += [d] + _subdirs(d)
    out, seen = [], {os.path.normcase(os.path.realpath(src_root))}
    for c in cands:
        key = os.path.normcase(os.path.realpath(c))
        if key not in seen and is_old_ferry(c):
            seen.add(key)
            out.append(os.path.abspath(c))
    return out


def copy_old_ferry(old: str, data: str) -> int:
    """Copy (never move) the 2.1 state, settings and logs into data\\; nothing already in data\\ is overwritten.
    The copied ferry-config.json's folders are checked when Ferry loads it (config.load_config + check_dest, CP233).
    Returns the number of files copied (log: migrate result=ok items=<n>)."""
    n = 0
    os.makedirs(data, exist_ok=True)
    for name in MIGRATE_FILES:
        s, d = os.path.join(old, name), os.path.join(data, name)
        if os.path.isfile(s) and not os.path.exists(d):
            shutil.copy2(s, d)
            n += 1
    logs = os.path.join(old, "logs")
    for dirpath, _, files in os.walk(logs):
        for f in files:
            s = os.path.join(dirpath, f)
            d = os.path.join(data, "logs", os.path.relpath(s, logs))
            if not os.path.exists(d):
                os.makedirs(os.path.dirname(d), exist_ok=True)
                shutil.copy2(s, d)
                n += 1
    log_row(data, "migrate result=ok items=%d" % n)
    return n


# ------------------------------------------------------------------ shortcuts (M207(2))
def make_shortcuts(dest: str, run=subprocess.run) -> str:
    """Start-menu and Desktop "Ferry" -> runtime\\pythonw.exe -I launcher.pyw (paths through the environment, so
    no path text is ever part of the PowerShell command). Returns ok | failed."""
    env = dict(os.environ, FERRY_LNK_TARGET=os.path.join(dest, "runtime", "pythonw.exe"),
               FERRY_LNK_ARGS='-I "%s"' % os.path.join(dest, "launcher.pyw"), FERRY_LNK_DIR=dest)
    try:
        r = run(["powershell", "-NoProfile", "-NonInteractive", "-Command", LNK_SCRIPT], env=env,
                capture_output=True, text=True, timeout=60, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        return "ok" if r.returncode == 0 else "failed"
    except Exception:
        return "failed"


# ------------------------------------------------------------------ the install step
def install(src_root: str, app: str, local_appdata: str, is_win: bool, say: Callable[[str], None] = print,
            stop: Callable[[str], str] = None, shortcuts: Callable[[str], str] = make_shortcuts,
            start: Callable[[str], int] = None, old_ok: Callable[[str], bool] = lambda data: True,
            user_dirs: Optional[List[str]] = None, from_drive: bool = False) -> int:
    """Install or update from the unzipped folder src_root (which holds runtime\\, launcher.pyw and app). 0 = Ferry
    is installed and was started; 1 = nothing was changed (a message says why)."""
    dest = os.path.join(local_appdata, "Ferry")
    data = os.path.join(dest, "data")
    ver = app[4:]
    have = installed_app(dest)
    step = "manual_update" if have else "install"
    if have and version_key(app) <= version_key(have):          # M248a: never a downgrade, nothing changes
        say("This Ferry is already installed (%s). Nothing to do." % have[4:])
        log_row(data, "pc.setup step=manual_update result=already_installed have=%s zip=%s" % (have, app))
        return start(dest) if start else 0
    if not old_ok(data):                                         # M207(5): a 2.1 Ferry on the port
        return 1
    if have:
        how = (stop or (lambda d: "not_running"))(dest)
        if how == "foreign":
            say(MSG_FOREIGN.replace(BAT, DRIVE_BAT) if from_drive else MSG_FOREIGN)
            log_row(data, "pc.setup step=manual_update result=failed reason=still_running")
            return 1
    say("Setting up Ferry %s in %s ..." % (ver, dest))
    try:
        os.makedirs(data, exist_ok=True)
        if not same_tree(os.path.join(src_root, "runtime"), os.path.join(dest, "runtime")):
            copy_in(os.path.join(src_root, "runtime"), os.path.join(dest, "runtime"), is_win)
        copy_in(os.path.join(src_root, app), os.path.join(dest, app), is_win)
        copy_in(os.path.join(src_root, "launcher.pyw"), os.path.join(dest, "launcher.pyw"), is_win)
        if os.path.isdir(os.path.join(src_root, "LICENSES")):
            copy_in(os.path.join(src_root, "LICENSES"), os.path.join(dest, "LICENSES"), is_win)
        old = read_json(os.path.join(dest, "current.json")) or {}
        prev = (old.get("previous") if old.get("pending") else have) if have else None
        write_json(os.path.join(dest, "current.json"), {"app": app, "previous": prev, "pending": True})   # LAST
    except OSError as e:
        say("Ferry couldn't be set up: %s" % e)
        log_row(data, "pc.setup step=%s result=failed reason=%s" % (step, type(e).__name__))
        return 1
    log_row(data, "pc.setup step=%s result=ok app=%s" % (step, app))
    if step == "install" and user_dirs is not None:     # M207(6): the window asks Copy/Skip from this list
        try:
            found = find_old_ferry(src_root, user_dirs, beside=not from_drive)
            write_json(os.path.join(data, FOUND_NAME), {"found": found})
            log_row(data, "pc.setup step=migrate result=found count=%d" % len(found))
        except OSError:
            log_row(data, "pc.setup step=migrate result=failed")
    if is_win:
        r = shortcuts(dest)
        log_row(data, "pc.setup step=shortcuts result=%s" % r)
    say(MSG_DONE_DRIVE if from_drive else MSG_DONE)
    return start(dest) if start else 0


def start_launcher(dest: str, run=subprocess.run) -> int:
    """Start Ferry through its launcher (opens the window) and wait until the launcher has seen a good start."""
    exe = os.path.join(dest, "runtime", "pythonw.exe")
    try:
        return run([exe, "-I", os.path.join(dest, "launcher.pyw")], cwd=dest, timeout=120).returncode
    except Exception:
        return 1


def main(argv: Optional[List[str]] = None, env=None) -> int:
    env = os.environ if env is None else env
    from_drive = "--drive" in (argv or [])
    try:
        sys.stdout.reconfigure(errors="replace")      # a path with characters the console code page lacks
    except (AttributeError, ValueError):
        pass
    here = os.path.dirname(os.path.abspath(__file__))
    src_root, app = os.path.dirname(here), os.path.basename(here)
    is_win = os.name == "nt"
    if from_drive:
        app = drive_app(src_root)
        if app is None:
            print(MSG_DRIVE)
            return 1
    if is_temp_or_zip(src_root, env):
        print(MSG_TEMP)
        return 1
    la = env.get("LOCALAPPDATA")
    if not la or not app.startswith("app-"):
        print("Ferry can't find where to install (LOCALAPPDATA) or its app folder.")
        return 1
    if os.path.normcase(os.path.abspath(src_root)) == os.path.normcase(os.path.join(os.path.abspath(la), "Ferry")):
        return start_launcher(src_root)          # run from the install itself: just start it
    stop = (lambda d: stop_running(d, win_alive, win_image, win_kill)) if is_win else None
    home = env.get("USERPROFILE") or os.path.expanduser("~")
    return install(src_root, app, la, is_win, stop=stop, start=start_launcher, from_drive=from_drive,
                   old_ok=(lambda data: wait_old_ferry(data, bat=DRIVE_BAT)) if from_drive else wait_old_ferry,
                   user_dirs=[os.path.join(home, n) for n in ("Documents", "Desktop", "Downloads")])


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
