"""Ferry 2.3 Ph60 (design 11.2, G1, G3): Ferry run from the pen drive, without installing. Standard library only.

Two halves in one file:
- the STARTER (`Run Ferry without installing.bat` runs this file of any app-<ver> on the drive): starts the version that
  ferry-drive.json names, as `ferry.py --portable`, and says so when that one doesn't start. It imports nothing of Ferry.
- `Portable` (app.portable inside ferry.py): where everything lies, when Ferry ends, and what it doesn't do here.

Rule 0: on somebody's PC nothing is left but the files sent to it, in its own Downloads\\Phone. Settings, logs and the
outbox are on the drive; no start-up entry, no shortcut, no folder before the first file, no saved folder of another PC.
Ferry ends with its window: a page tells its going (`gone`); without a page for CLOSE_TICKS, or without any sign of one
for LOST_TICKS, and with no transfer running, Ferry quits. The drive pulled out: at once. The clock is counted in ticks
of the watching thread, so a PC that slept doesn't look like a closed window.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import sys
import threading
import time
from typing import Callable, Dict, List, Optional, Tuple

HERE = os.path.dirname(os.path.abspath(__file__))
MARKER = "ferry-drive.json"                     # as in drive.py, which the starter can't import
APP_RE = re.compile(r"^app-[0-9A-Za-z][0-9A-Za-z.\-]*$")
ID_RE = re.compile(r"^[0-9a-f]{16}$")
ID_WORD = "ferry drive id 1"                    # fixed: every id of a drive on a PC hangs on it
PAGE_RE = re.compile(r"^[0-9a-f]{8,32}$")
TICK_S = 2.0
CLOSE_TICKS = 5                                 # 10 s
LOST_TICKS = 150                                # 5 min
PULLED_TICKS = 3
BLOCKED_TICKS = 60                              # 2 min
PORTS = 10
PAGES_MAX = 32
START_WAIT_S = 20.0

MSG_NOT_COMPLETE = ("Ferry isn't complete on this drive.\n\nOn a PC with Ferry: open Settings, Put Ferry on a pen drive, "
                    "and click Copy again.")
MSG_NO_START = ("Ferry couldn't start from this drive. Please try again; if it still fails, copy Ferry to the drive "
                "once more.")
MSG_OTHER = "This PC already has Ferry; using that one."
MSG_NO_PORT = "Other programs on this PC use all the ports Ferry could take. Restart the PC, then try again."
MSG_READ_ONLY = "Ferry can't write to the pen drive, so it won't remember settings."
MSG_UPDATE = "Update the drive from your own PC."
MSG_NOT_HERE = "That can't be changed while Ferry runs from the drive."
MSG_CLOSED = "Ferry was closed on this PC."
HINT_BLOCKED = "Windows may be blocking Ferry on this PC. Its administrator can allow it."
# Settings that count here; every other one is the default, whatever the file says: folders, name and port are the PC's.
SETTINGS = ("log_detail",)
# The window's routes that would write to this PC, change its folders or need an installed Ferry.
NOT_HERE = {"/local/setup-done", "/local/old-ferry", "/local/folder", "/local/restart", "/local/check-updates",
            "/local/install-update", "/local/drive/copy"}


def read_marker(root: str) -> Optional[dict]:
    """{"app", "id"} of the drive's Ferry folder ``root``, or None: not made by the window, or not to the end."""
    try:
        with open(os.path.join(root, MARKER), encoding="utf-8") as f:
            m = json.load(f)
        if APP_RE.match(m["app"]) and ID_RE.match(m["id"]) and os.path.isfile(os.path.join(root, m["app"], "ferry.py")):
            return m
    except (OSError, ValueError, KeyError, TypeError):
        pass
    return None


def device_id(drive_id: str, computer: str) -> str:
    """Design 11.2 (PR5): the same on every start on this PC, another one on the next PC, never the installed Ferry's."""
    return hashlib.sha256("\n".join((ID_WORD, drive_id, computer.lower())).encode("utf-8", "surrogatepass")).hexdigest()[:16]


def settings(conf: dict, defaults: dict) -> dict:
    """The drive's ferry-config.json as it counts here. ``_file`` stays (config.load_config)."""
    out = dict(defaults, _file=conf.get("_file", "missing"))
    out.update({k: conf[k] for k in SETTINGS if k in conf})
    return out


def find_port(first: int, free: Callable[[int], bool], is_ferry: Callable[[int], bool],
              also: Tuple[int, ...] = ()) -> Tuple[Optional[int], Optional[int]]:
    """(a port for this Ferry, None) or (None, the port of a Ferry that runs already). ``also``: where the installed one
    listens by its own settings. (None, None) = nothing free."""
    best = None
    ports = [p for p in range(first, first + PORTS) if p <= 65535]
    for p in list(also) + ports:
        if free(p):
            if best is None and p in ports:
                best = p
        elif is_ferry(p):
            return None, p
    return best, None


def installed_port(env=None) -> Tuple[int, ...]:
    """The port in the settings of this account's installed Ferry (only read)."""
    env = os.environ if env is None else env
    try:
        with open(os.path.join(env["LOCALAPPDATA"], "Ferry", "data", "ferry-config.json"), encoding="utf-8-sig") as f:
            port = json.load(f)["port"]
        return (port,) if type(port) is int and 1 <= port <= 65535 else ()
    except (OSError, ValueError, KeyError, TypeError):
        return ()


class Portable:
    """Everything special about a Ferry that runs from ``root``, the drive's Ferry folder."""

    def __init__(self, root: str, computer: str, drive_id: str):
        self.root = root
        self.data, self.outbox = os.path.join(root, "data"), os.path.join(root, "outbox")
        self.device_id = device_id(drive_id, computer)
        self.temp_list = "temp-folders-%s.json" % self.device_id     # another PC's list is never looked at
        self.writable = self._can_write()
        self.lock = threading.Lock()
        self.tick = 0
        self.pages: Dict[str, int] = {}          # a page of the window -> the tick of its last sign
        self.gone_pages: List[str] = []
        self.last_sign = 0
        self.closed_at: Optional[int] = None     # the tick since which there is no page
        self.misses = 0
        self.why: Optional[str] = None           # window | pulled | tray: how it ended
        self.device = self._device()

    # -- the drive -----------------------------------------------------------------------------------------
    def _can_write(self) -> bool:
        probe = os.path.join(self.data, ".ferry-probe-%d" % os.getpid())
        try:
            for d in (self.data, self.outbox):
                os.makedirs(d, exist_ok=True)
            with open(probe, "wb") as f:
                f.write(b"x")
            os.unlink(probe)
            return True
        except OSError:
            return False

    def _device(self) -> Optional[int]:
        try:
            return os.stat(os.path.join(self.root, MARKER)).st_dev      # Windows: the volume's serial number
        except OSError:
            return None

    def blocked(self) -> List[str]:
        """What other devices neither see nor write into: Ferry's program, settings and logs on the drive."""
        try:
            return [e.path for e in os.scandir(self.root) if e.is_dir() and e.name.lower() != "outbox"] + [self.data]
        except OSError:
            return [self.data]

    # -- the window's pages --------------------------------------------------------------------------------
    def seen(self, page) -> None:
        if not isinstance(page, str) or not PAGE_RE.match(page):
            return
        with self.lock:
            if page in self.gone_pages:          # a question it asked just before it went
                return
            if page in self.pages or len(self.pages) < PAGES_MAX:
                self.pages[page] = self.tick
                self.last_sign, self.closed_at = self.tick, None

    def gone(self, page) -> None:
        if not isinstance(page, str) or not PAGE_RE.match(page):
            return
        with self.lock:
            self.gone_pages = (self.gone_pages + [page])[-PAGES_MAX:]
            self.pages.pop(page, None)
            if not self.pages:
                self.closed_at = self.tick

    @property
    def closing(self) -> bool:
        """True = only what runs already is served."""
        return self.closed_at is not None or self.why is not None

    # -- the end ------------------------------------------------------------------------------------------
    def step(self, busy: Callable[[], bool]) -> Optional[str]:
        """Once per TICK_S: None, or why Ferry has to quit now."""
        now = self._device()
        self.misses = 0 if now is not None and now == self.device else self.misses + 1
        with self.lock:
            self.tick += 1
            if self.misses >= PULLED_TICKS:
                self.why = "pulled"
                return self.why
            self.pages = {p: t for p, t in self.pages.items() if self.tick - t < LOST_TICKS}    # one that crashed
            if self.closed_at is None and self.tick - self.last_sign >= LOST_TICKS:
                self.closed_at = self.tick - CLOSE_TICKS
            due = self.closed_at is not None and self.tick - self.closed_at > CLOSE_TICKS
            if due and not busy():
                self.why = "window"
                return self.why
        return None

    def watch(self, stop: threading.Event, busy: Callable[[], bool], end: Callable[[str], None], tick_s: float = TICK_S) -> None:
        while not stop.wait(tick_s):
            why = self.step(busy)
            if why:
                return end(why)

    def hint(self, seen_any: bool) -> str:
        return HINT_BLOCKED if not seen_any and self.tick >= BLOCKED_TICKS else ""


def keep_loaded(folder: str) -> int:
    """Windows reads a program's code from its file when it is needed, not at the start. With the drive pulled out the
    next such read ends the process on the spot (0xC0000006, seen in CI), before it can take an unfinished file away.
    So the code of every loaded .exe, .dll and .pyd below ``folder`` is held in memory (about 20 MB). -> bytes held."""
    if os.name != "nt":
        return 0
    try:
        return _keep_loaded(os.path.normcase(os.path.join(os.path.abspath(folder), "")))
    except Exception:                            # then Ferry runs as well, only a pulled drive may leave a .ferry-*.part
        return 0


def _keep_loaded(folder: str) -> int:
    import ctypes
    from ctypes import byref, c_size_t, c_ulong, c_void_p, sizeof

    class Region(ctypes.Structure):              # MEMORY_BASIC_INFORMATION
        _fields_ = [("base", c_void_p), ("alloc", c_void_p), ("alloc_protect", c_ulong), ("partition", ctypes.c_ushort),
                    ("size", c_size_t), ("state", c_ulong), ("protect", c_ulong), ("type", c_ulong)]

    class Info(ctypes.Structure):                # MODULEINFO
        _fields_ = [("base", c_void_p), ("size", c_ulong), ("entry", c_void_p)]
    k = ctypes.WinDLL("kernel32")
    k.GetCurrentProcess.restype = c_void_p
    me = c_void_p(k.GetCurrentProcess())
    mods, need = (c_void_p * 1024)(), c_ulong()
    if not k.K32EnumProcessModules(me, mods, sizeof(mods), byref(need)):
        return 0
    ours = []
    for m in mods[:min(1024, need.value // sizeof(c_void_p))]:
        name, info = ctypes.create_unicode_buffer(1024), Info()
        if (k.GetModuleFileNameW(c_void_p(m), name, 1024) and os.path.normcase(name.value).startswith(folder)
                and k.K32GetModuleInformation(me, c_void_p(m), byref(info), sizeof(info))):
            ours.append((info.base, info.size))
    room = sum(size for _, size in ours) + (16 << 20)            # a process may hold only as much as its least working set
    low, high = c_size_t(), c_size_t()
    k.GetProcessWorkingSetSize(me, byref(low), byref(high))
    k.SetProcessWorkingSetSize(me, c_size_t(low.value + room), c_size_t(high.value + 2 * room))
    held = 0
    for base, size in ours:
        at = base
        while at < base + size:
            r = Region()
            if not k.VirtualQuery(c_void_p(at), byref(r), c_size_t(sizeof(r))) or not r.size:
                break
            n = min(r.base + r.size, base + size) - at
            if r.state == 0x1000 and not r.protect & 0x101 and k.VirtualLock(c_void_p(at), c_size_t(n)):     # MEM_COMMIT; not NOACCESS, GUARD
                held += n
            at += n
    return held


# ------------------------------------------------------------------------------------------------ the starter
def _box(text: str) -> None:
    import ctypes
    ctypes.windll.user32.MessageBoxW(None, text, "Ferry", 0x10 | 0x40000)      # MB_ICONERROR | MB_TOPMOST


def start(root: str, exe: str = sys.executable, spawn=subprocess.Popen, box: Callable[[str], None] = _box,
          wait_s: float = START_WAIT_S, sleep=time.sleep) -> int:
    m = read_marker(root)
    if m is None:
        box(MSG_NOT_COMPLETE)
        return 1
    # Not from the drive's folder: a program that Ferry opens (Edge) would inherit it and hold the drive.
    child = spawn([exe, "-I", "-B", os.path.join(root, m["app"], "ferry.py"), "--portable"],
                  cwd=os.environ.get("SystemRoot") or os.sep)
    t = 0.0
    while t < wait_s and child.poll() is None:
        sleep(0.25)
        t += 0.25
    rc = child.poll()
    if rc in (None, 0, 2):                       # 2 = ferry.EXIT_BOXED: it said why itself
        return rc or 0
    try:                                         # an EVENT row like the launcher's (tools/review_logs.py)
        os.makedirs(os.path.join(root, "data"), exist_ok=True)
        with open(os.path.join(root, "data", "launcher.log"), "a", encoding="utf-8") as f:
            f.write("\t".join([time.strftime("%Y-%m-%d %H:%M:%S.000"), "-", "-", "EVENT"] + ["-"] * 5 +
                              ["drive event=portable result=failed reason=exited_%s" % rc, "-"]) + "\n")
    except OSError:
        pass
    box(MSG_NO_START)
    return 1


if __name__ == "__main__":
    sys.exit(start(os.path.dirname(HERE)))
