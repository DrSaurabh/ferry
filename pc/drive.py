"""Ferry 2.3 Ph43 (design 11.1, G2): "Put Ferry on a pen drive" in the window's Settings. Standard library only.

    Install Ferry on this PC.bat
    Run Ferry without installing.bat
    Ferry for phone.apk
    Read me first.txt
    Ferry\\  runtime\\  app-<ver>\\  launcher.pyw  LICENSES\\  ferry-drive.json

Rule 0: the drive is somebody's drive. Everything on it is looked at before the first byte is written, and a file is
replaced only when its content is one that Ferry wrote there itself: ferry-drive.json holds the hash of each. Anything
else of the same name stops the copy. Nothing on the drive is ever deleted but Ferry's own two helpers, TMP and BROKEN.
Every file is written as Ferry\\<TMP>, read back, compared and only then renamed, so a drive that is pulled out has no
half file under a real name; the same copy again goes on where it stopped. ``app`` in ferry-drive.json is the pointer to
the version to install or run (portable.py), written last; ``id`` is the drive's own, made once. Only Ferry's program is
copied, by a list of names: never data\\, settings or logs.
"""
from __future__ import annotations

import errno
import hashlib
import json
import os
import re
import secrets
import shutil
import stat
import threading
import time
from typing import Callable, Dict, List, Optional, Tuple

MARKER = "ferry-drive.json"
FOLDER = "Ferry"
TMP = "ferry-drive.tmp"
BROKEN = "copy-not-finished.txt"                # while files that the installer itself needs are exchanged
BROKEN_TEXT = b"Ferry wasn't copied to the end. Copy it to this drive once more.\r\n"
TOP = ("Ferry for phone.apk", "Read me first.txt", "Run Ferry without installing.bat", "Install Ferry on this PC.bat")      # the .bat files come last
ON_DRIVE = "on-drive"                           # the read-me and the .bat files inside app-<ver>
MIN_FREE = 150 << 20                            # design 11.1
CHUNK = 1 << 20
APP_RE = re.compile(r"^app-[0-9A-Za-z][0-9A-Za-z.\-]*$")
ID_RE = re.compile(r"^[0-9a-f]{16}$")
SHA_RE = re.compile(r"^[0-9a-f]{64}$")
# Ferry's own files in app-<ver>; a copy that isn't installed keeps its settings and logs in the same folder.
APP_FILE = re.compile(r"^(?:\w+\.py|LICENSE[\w.\-]*|ferry-icon\.svg|Ferry-Guide\.html|version\.json"
                      r"|window/\w+\.(?:html|js|css)|app/Ferry\.apk(?:\.json)?|on-drive/[\w ]+\.(?:bat|txt))$")
DRIVE_REMOVABLE = 2
MSG = {
    "foreign": "There is already something called %s on this drive. Ferry left it alone.",
    "full": "There isn't enough room on this drive. Ferry needs 150 MB free.",
    "newer": "This drive already has a newer Ferry (%s). Ferry left it as it is.",
    "gone": "The drive isn't there any more. Plug it in and click Copy again.",
    "no_access": "Ferry can't write to this drive. It may be write-protected.",
    "damaged": "This drive didn't keep what Ferry wrote. Try another drive.",
    "source": "Some of Ferry's own files are missing on this PC. Install Ferry again, then try once more.",
    "failed": "Ferry couldn't be copied to this drive. Try again, or use another drive.",
}
MSG_READY = "Ready. You can take the drive out after Windows says it's safe."


class DriveError(Exception):
    def __init__(self, reason: str, name: str = ""):
        super().__init__(reason)
        self.reason = reason
        self.text = MSG[reason] % name if "%s" in MSG[reason] else MSG[reason]


# ------------------------------------------------------------------ the drives
def drives(windll=None, usage=shutil.disk_usage) -> List[dict]:
    """Removable drives with something in them: {"id": "E", "name": "KINGSTON (E:)", "free": bytes, "path"}."""
    out: List[dict] = []
    try:
        import ctypes
        k = (windll or ctypes.windll).kernel32
        mask = k.GetLogicalDrives()
    except Exception:
        return out                               # not Windows
    for i in range(26):
        letter = chr(ord("A") + i)
        root = letter + ":\\"
        try:
            if not mask & (1 << i) or k.GetDriveTypeW(ctypes.c_wchar_p(root)) != DRIVE_REMOVABLE:
                continue
            buf = ctypes.create_unicode_buffer(261)
            if not k.GetVolumeInformationW(ctypes.c_wchar_p(root), buf, 261, None, None, None, None, 0):
                continue                         # an empty card reader
            out.append({"id": letter, "name": "%s (%s:)" % (buf.value or "Pen drive", letter),
                        "free": usage(root).free, "path": root})
        except Exception:
            continue                             # pulled out just now
    return out


# ------------------------------------------------------------------ what belongs on the drive
def plan(src_app: str, runtime: str, apk: str) -> List[Tuple[str, str]]:
    """[(place on the drive with "/", file of this PC)] in the order of writing."""
    app, root = os.path.basename(os.path.normpath(src_app)), os.path.dirname(os.path.normpath(runtime))
    out: List[Tuple[str, str]] = []

    def tree(folder: str, place: str, wanted: Callable[[str], bool] = lambda rel: True) -> None:
        for d, subs, names in os.walk(folder):
            subs.sort()
            for n in sorted(names):
                rel = os.path.relpath(os.path.join(d, n), folder).replace(os.sep, "/")
                if wanted(rel):
                    out.append(("%s/%s/%s" % (FOLDER, place, rel), os.path.join(d, n)))
    tree(runtime, "runtime", lambda rel: "__pycache__" not in rel)
    tree(os.path.join(root, "LICENSES"), "LICENSES")
    out.append((FOLDER + "/launcher.pyw", os.path.join(root, "launcher.pyw")))
    tree(src_app, app, lambda rel: bool(APP_FILE.match(rel)))
    out += [(TOP[0], apk)] + [(n, os.path.join(src_app, ON_DRIVE, n)) for n in TOP[1:]]
    have = {place for place, _ in out}
    need = ["%s/%s" % (FOLDER, n) for n in ("runtime/python.exe", "runtime/pythonw.exe", app + "/ferry.py",
                                            app + "/setup_win.py")]
    if not APP_RE.match(app) or not have.issuperset(need) or not all(os.path.isfile(p) for _, p in out):
        raise DriveError("source")
    return out


def version_key(app: Optional[str]) -> List[int]:
    return [int(x) if x.isdigit() else -1 for x in (app or "")[4:].split(".")]


def _hash(path: str) -> Tuple[str, int]:
    h, n = hashlib.sha256(), 0
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(CHUNK), b""):
            h.update(b)
            n += len(b)
    return h.hexdigest(), n


def _kind(path: str) -> str:
    """none | file | folder | other. A link or junction is "other": it could lead away from the drive."""
    try:
        st = os.lstat(path)
    except (FileNotFoundError, NotADirectoryError):
        return "none"
    if getattr(st, "st_file_attributes", 0) & 0x400:       # FILE_ATTRIBUTE_REPARSE_POINT
        return "other"
    return "folder" if stat.S_ISDIR(st.st_mode) else "file" if stat.S_ISREG(st.st_mode) else "other"


def read_marker(path: str) -> Optional[dict]:
    """{"app": name or None, "files": {place: [hashes Ferry wrote there]}}; None = not made by this button."""
    try:
        with open(path, encoding="utf-8") as f:
            m = json.loads(f.read(4 << 20))
        if m["ferry_drive"] != 1 or not (m["app"] is None or APP_RE.match(m["app"])):
            return None
        if m.get("id") is not None and not ID_RE.match(m["id"]):
            return None
        if not all(isinstance(v, list) and all(SHA_RE.match(h) for h in v) for v in m["files"].values()):
            return None
        return m
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        return None


class _Copy:
    def __init__(self, root: str, files: List[Tuple[str, str]], app: str, say: Callable[[int, int], None]):
        self.root, self.files, self.app, self.say = root, files, app, say
        self.base = os.path.join(root, FOLDER)
        self.tmp, self.marker = os.path.join(self.base, TMP), os.path.join(self.base, MARKER)
        self.broken = os.path.join(self.base, BROKEN)
        self.known: Dict[str, List[str]] = {}
        self.id = secrets.token_hex(8)           # 2.3 Ph60: names the drive, so that a Ferry run from it has its own device id
        self.written = b""                       # what the marker holds now
        self.total = self.done = 0

    def at(self, place: str) -> str:
        return os.path.join(self.root, *place.split("/"))

    def on_drive(self, place: str, new: str) -> bool:
        """True = this very file is there already, False = it may be written; anything else is somebody's."""
        parts = place.split("/")
        for i in range(1, len(parts)):
            if _kind(self.at("/".join(parts[:i]))) not in ("none", "folder"):
                raise DriveError("foreign", "\\".join(parts[:i]))
        kind = _kind(self.at(place))
        if kind == "none":
            return False
        have = _hash(self.at(place))[0] if kind == "file" else ""
        if have == new:
            return True
        if have not in self.known.get(place, []):
            raise DriveError("foreign", "\\".join(parts))
        return False

    def look(self, new: Dict[str, str]) -> Tuple[Optional[str], List[str]]:
        """Before anything is written: (the version on the drive, the places to write)."""
        kind, old = _kind(self.base), None
        if kind not in ("none", "folder"):
            raise DriveError("foreign", FOLDER)
        if kind == "folder":
            m = read_marker(self.marker) if _kind(self.marker) == "file" else None
            if m is None and set(os.listdir(self.base)) - {TMP}:       # only TMP: pulled out right at the start
                raise DriveError("foreign", FOLDER)
            if m:
                old, self.known, self.id = m["app"], m["files"], m.get("id") or self.id
                if old and version_key(old) > version_key(self.app):
                    raise DriveError("newer", old[4:])
            for path, ours in ((self.tmp, None), (self.broken, BROKEN_TEXT)):
                if _kind(path) == "none":
                    continue
                if _kind(path) != "file" or ours is not None and open_read(path, len(ours) + 1) != ours:
                    raise DriveError("foreign", "%s\\%s" % (FOLDER, os.path.basename(path)))
        return old, [place for place, _ in self.files if not self.on_drive(place, new[place])]

    # -- writing ----------------------------------------------------------------------------------------
    def put(self, path: str, blocks, sha: str, over: bool = True) -> None:
        """TMP, read back, compared, renamed. The place itself was looked at just before; without ``over`` Windows
        refuses the rename when something is there after all."""
        with open(self.tmp, "wb") as f:
            for b in blocks:
                f.write(b)
            f.flush()
            os.fsync(f.fileno())
        if _hash(self.tmp)[0] != sha:
            raise DriveError("damaged")
        for i in range(10):                      # a virus scanner may still hold the new file for a moment
            try:
                return os.replace(self.tmp, path) if over else os.rename(self.tmp, path)
            except PermissionError:
                if i == 9 or not os.path.exists(self.tmp):
                    raise
                time.sleep(0.3)

    def put_marker(self, app: Optional[str]) -> None:
        data = json.dumps({"ferry_drive": 1, "app": app, "id": self.id, "files": self.known}, indent=0, sort_keys=True).encode("utf-8")
        self.put(self.marker, [data], hashlib.sha256(data).hexdigest())
        self.written = data

    def blocks(self, src: str):
        try:
            f = open(src, "rb")
        except OSError:
            raise DriveError("source")
        with f:
            while True:
                try:
                    b = f.read(CHUNK)
                except OSError:
                    raise DriveError("source")
                if not b:
                    return
                yield b
                self.done += len(b)
                self.say(self.done, self.total)

    def run(self) -> dict:
        new, size = {}, {}
        try:
            for place, src in self.files:
                new[place], size[place] = _hash(src)
        except OSError:
            raise DriveError("source")
        if not os.path.isdir(self.root):
            raise DriveError("gone")
        old, todo = self.look(new)
        if todo and shutil.disk_usage(self.root).free < MIN_FREE:
            raise DriveError("full")
        self.total = sum(size[p] for p in todo)
        self.say(0, self.total)
        exchanged = any(p.startswith(FOLDER + "/runtime/") and _kind(self.at(p)) != "none" for p in todo)
        os.makedirs(self.base, exist_ok=True)
        for place, sha in new.items():           # both contents count as Ferry's until the end
            self.known[place] = [h for h in self.known.get(place, []) if h != sha] + [sha]
        self.put_marker(old)
        if exchanged:
            self.put(self.broken, [BROKEN_TEXT], hashlib.sha256(BROKEN_TEXT).hexdigest())
        for place, src in self.files:
            if place not in todo:
                continue
            if open_read(self.marker, len(self.written) + 1) != self.written:      # another drive at this letter
                raise DriveError("gone")
            if self.on_drive(place, new[place]):
                continue
            os.makedirs(os.path.dirname(self.at(place)), exist_ok=True)
            self.put(self.at(place), self.blocks(src), new[place], over=_kind(self.at(place)) == "file")
        self.put_marker(self.app)
        if _kind(self.broken) == "file":
            os.remove(self.broken)
        return {"app": self.app, "files": len(todo), "bytes": self.total}


def open_read(path: str, n: int) -> bytes:
    with open(path, "rb") as f:
        return f.read(n)


def copy_to(drive: str, src_app: str, runtime: str, apk: str, say: Callable[[int, int], None] = lambda done, total: None) -> dict:
    """Ferry onto the drive whose top folder is ``drive``; ``say(done, total)`` in bytes. DriveError says why not."""
    app = os.path.basename(os.path.normpath(src_app))
    c = _Copy(drive, plan(src_app, runtime, apk), app, say)
    try:
        return c.run()
    except OSError as e:
        code, win = e.errno, getattr(e, "winerror", None)
        if code == errno.ENOSPC or win in (39, 112):
            raise DriveError("full")
        if not os.path.isdir(drive) or code == errno.ENOENT:
            raise DriveError("gone")
        if win == 19 or code in (errno.EROFS, errno.EACCES, errno.EPERM):
            raise DriveError("no_access")
        raise DriveError("failed")
    finally:
        try:
            if c.written and _kind(c.tmp) == "file":       # written = this drive's Ferry folder is ours
                os.remove(c.tmp)
        except OSError:
            pass


class DriveJob:
    """app.drive: the one copy that may run, for the window. ``folder`` = the running app-<ver>."""

    def __init__(self, folder: str, bundle_ok: Callable[[], bool], log: Callable[[str], None],
                 find: Callable[[], List[dict]] = drives):
        self.app = os.path.normpath(folder)
        self.runtime = os.path.join(os.path.dirname(self.app), "runtime")
        self.bundle_ok, self.log, self.find = bundle_ok, log, find
        self.lock = threading.Lock()
        self.state: dict = {"state": "idle"}

    def can(self) -> bool:
        """Only an unzipped or installed Ferry has all parts beside it."""
        return bool(APP_RE.match(os.path.basename(self.app))) and os.path.isfile(os.path.join(self.runtime, "python.exe"))

    def busy(self) -> bool:
        return self.state["state"] == "copying"

    def status(self) -> dict:
        with self.lock:
            return dict(self.state, can=self.can())

    def list(self) -> List[dict]:
        return [{k: d[k] for k in ("id", "name", "free")} for d in self.find()] if self.can() else []

    def start(self, id_) -> Optional[str]:
        """None = the copy has begun (see status), else the sentence why not."""
        d = next((d for d in self.find() if d["id"] == id_), None) if self.can() else None
        if d is None:
            return MSG["gone"]
        with self.lock:
            if self.busy():
                return "Ferry is already copying to a drive."
            self.state = {"state": "copying", "id": d["id"], "name": d["name"], "done": 0, "total": 0}
        threading.Thread(target=self._run, args=(d,), name="ferry-drive", daemon=True).start()
        return None

    def _run(self, d: dict) -> None:
        def say(done: int, total: int) -> None:
            with self.lock:
                self.state.update(done=done, total=total)
        try:
            if not self.bundle_ok():             # the phone app as it came with this version, whole
                raise DriveError("source")
            copy_to(d["path"], self.app, self.runtime, os.path.join(self.app, "app", "Ferry.apk"), say)
            end, reason, text = "done", "", MSG_READY
        except DriveError as e:
            end, reason, text = "failed", e.reason, e.text
        except Exception:
            end, reason, text = "failed", "failed", MSG["failed"]
        self.log("drive event=copy result=" + ("ok" if end == "done" else "failed reason=" + reason))
        with self.lock:
            self.state = {"state": end, "id": d["id"], "name": d["name"], "message": text}
