"""Ferry 2.2 PC explorer guard (design §8.1-§8.2, M212, M221, M226, M250(2); requirement S3).

A location is {root, parts}: a root id from the roots table and the names, exactly as Ferry listed them, from the
root down. `FsGuard.resolve` is the only way from a location to a real path. Everything the guard would refuse is
answered with the same 404 `not_found` (hidden, blocked, missing, symlink/junction) or 400 `bad_name` (syntax).
This module only reads: it never writes, renames or deletes anything (test_fs_readonly_grep.py).
"""
from __future__ import annotations

import os
import stat
import threading
import time
from collections import OrderedDict
from typing import Callable, Dict, List, NamedTuple, Optional

IS_WIN = os.name == "nt"

MAX_PARTS = 64                 # guard.LIMITS["max_parts"] (design §7.5)
MAX_PART_UNITS = 255           # UTF-16 units per name
MAX_PATH_CHARS = 1024          # whole location, parts joined by one separator each
LIST_LIMIT = 500               # entries per fs/list page
ROOTS_TTL_S = 30.0             # roots table rebuilt every 30 s (§8.1)
CACHE_FOLDERS = 256            # M212: LRU of folder listings
CACHE_TTL_S = 10.0

FILE_ATTRIBUTE_HIDDEN = 0x2
FILE_ATTRIBUTE_SYSTEM = 0x4
FILE_ATTRIBUTE_REPARSE_POINT = 0x400
FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS = 0x400000

BAD_CHARS = set('<>:"/\\|?*')
DEVICE_NAMES = ({"CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$", "CLOCK$"}
                | {"COM%s" % c for c in "0123456789\u00b9\u00b2\u00b3"}
                | {"LPT%s" % c for c in "0123456789\u00b9\u00b2\u00b3"})
HIDDEN_NAMES = {"system volume information", "recovery", "perflogs", "config.msi", "desktop.ini", "thumbs.db"}

MSG_NOT_FOUND = "That file or folder isn't there."
MSG_BAD_NAME = "That name can't be used."
MSG_TOO_LONG = "That folder path is too long."
MSG_NO_ROOT = "That place isn't on this PC."
MSG_NO_ACCESS = "Windows doesn't let Ferry open this folder"        # M221 (exact words)

PHOTO_EXT = {".jpg", ".jpeg", ".png", ".gif", ".webp", ".heic", ".heif", ".dng", ".bmp"}
VIDEO_EXT = {".mp4", ".m4v", ".webm", ".mkv", ".mov", ".avi", ".3gp", ".ts", ".wmv", ".flv"}


class FsError(Exception):
    """404 not_found | 404 no_such_root | 400 bad_name | 400 path_too_long | 403 no_access (| 409 Ph25b)."""

    MESSAGES = {"not_found": MSG_NOT_FOUND, "bad_name": MSG_BAD_NAME, "path_too_long": MSG_TOO_LONG,
                "no_such_root": MSG_NO_ROOT, "no_access": MSG_NO_ACCESS}

    def __init__(self, status: int, reason: str, message: Optional[str] = None):
        super().__init__(reason)
        self.status = status
        self.reason = reason
        self.message = message or self.MESSAGES.get(reason, reason)

    def to_json(self) -> dict:
        return {"result": "error", "reason": self.reason, "message": self.message}


def not_found() -> FsError:
    return FsError(404, "not_found")


class Root(NamedTuple):
    id: str
    label: str
    kind: str          # drive | link | inbox | outbox
    path: str          # real path (os.path.realpath at build time)


def entry_kind(name: str) -> str:
    """fs/list `kind` (design §8.4): the 2.1 file_kind groups + book (.epub) + apk."""
    ext = os.path.splitext(name)[1].lower()
    if ext in PHOTO_EXT:
        return "photo"
    if ext in VIDEO_EXT:
        return "video"
    return {".pdf": "pdf", ".txt": "text", ".epub": "book", ".apk": "apk"}.get(ext, "other")


# ---------------------------------------------------------------------------------------------------------------
# §8.2.1 syntax
# ---------------------------------------------------------------------------------------------------------------

def utf16_units(s: str) -> int:
    return len(s.encode("utf-16-le", "surrogatepass")) // 2


def part_syntax_ok(part) -> bool:
    """§8.2.1 + M226(1): 1-255 UTF-16 units, no control characters, none of < > : " / \\ | ? *, not . or ..,
    no trailing dot or space, no lone surrogate, not a DOS device name (part before the first dot, trailing
    spaces ignored, any case)."""
    if not isinstance(part, str) or not part:
        return False
    if utf16_units(part) > MAX_PART_UNITS:
        return False
    for ch in part:
        o = ord(ch)
        if o < 0x20 or o == 0x7F or ch in BAD_CHARS or 0xD800 <= o <= 0xDFFF:
            return False
    if part in (".", "..") or part[-1] in ". ":
        return False
    if part.split(".", 1)[0].rstrip(" ").upper() in DEVICE_NAMES:
        return False
    return True


def inside(path: str, root: str) -> bool:
    """§8.2.6 / M226(2) / M250(2): containment by os.path.commonpath on normcase'd paths; a ValueError (other
    drive, mixed absolute/relative) means outside."""
    try:
        a, b = os.path.normcase(path), os.path.normcase(root)
        return os.path.commonpath([a, b]) == os.path.commonpath([b])
    except ValueError:
        return False


# ---------------------------------------------------------------------------------------------------------------
# Roots table (§8.1)
# ---------------------------------------------------------------------------------------------------------------

FOLDERID = {"desktop": "{B4BFCC3A-DB2C-424C-B029-7FE99A87C641}",
            "downloads": "{374DE290-123F-4565-9164-39C4925E467B}",
            "pictures": "{33E28130-4E1E-4676-835A-98395C3BC3BB}",
            "videos": "{18989B1D-99B5-455B-841C-AB7C74E4DDFC}",
            "documents": "{FDD39AD0-238F-46AF-ADB4-6C85480369C7}"}
LINK_LABELS = [("desktop", "Desktop"), ("downloads", "Downloads"), ("pictures", "Pictures"), ("videos", "Videos"),
               ("documents", "Documents")]          # M236(f) order, then Ferry inbox, Ferry outbox, drives
DRIVE_REMOVABLE, DRIVE_FIXED = 2, 3


def _real(p: str) -> str:
    return os.path.realpath(p)


def win_drives(windll=None) -> List[Root]:
    """Fixed and removable drives only (GetLogicalDrives + GetDriveTypeW): network, CD-ROM, RAM and unknown
    drives can hang or aren't "this PC". An empty card reader (no volume) is left out."""
    out: List[Root] = []
    try:
        import ctypes
        k = (windll or ctypes.windll).kernel32
        mask = k.GetLogicalDrives()
        for i in range(26):
            if not mask & (1 << i):
                continue
            letter = chr(ord("A") + i)
            root = letter + ":\\"
            t = k.GetDriveTypeW(ctypes.c_wchar_p(root))
            if t not in (DRIVE_FIXED, DRIVE_REMOVABLE):
                continue
            buf = ctypes.create_unicode_buffer(261)
            if not k.GetVolumeInformationW(ctypes.c_wchar_p(root), buf, 261, None, None, None, None, 0):
                continue                                # no media: nothing to browse
            name = buf.value or ("Local Disk" if t == DRIVE_FIXED else "USB")
            out.append(Root(letter, "%s (%s:)" % (name, letter), "drive", root))
    except Exception:
        pass
    return out


def build_roots(inbox: str, outbox: str, is_win: bool = IS_WIN, known: Optional[Callable] = None,
                drives: Optional[Callable] = None, test_root: Optional[str] = None) -> List[Root]:
    """The roots table: quick links (Windows known folders), Ferry inbox and outbox, then the drives. Off Windows
    only the inbox, the outbox and (CI) a configured test root as drive "T" (design §8.2 "Non-Windows")."""
    roots: List[Root] = []
    if is_win and known is not None:
        for rid, label in LINK_LABELS:
            p = known(FOLDERID[rid])
            if p and os.path.isdir(p):
                roots.append(Root(rid, label, "link", _real(p)))
    roots.append(Root("inbox", "Ferry inbox", "inbox", _real(inbox)))
    roots.append(Root("outbox", "Ferry outbox", "outbox", _real(outbox)))
    if is_win:
        roots.extend((drives or win_drives)())
    elif test_root and os.path.isdir(test_root):
        roots.append(Root("T", "Test disk (T:)", "drive", _real(test_root)))
    return roots


class RootsTable:
    def __init__(self, builder: Callable[[], List[Root]], clock=time.monotonic, ttl: float = ROOTS_TTL_S):
        self._builder, self._clock, self._ttl = builder, clock, ttl
        self._lock = threading.Lock()
        self._roots: List[Root] = []
        self._at: Optional[float] = None

    def _fresh(self) -> List[Root]:
        with self._lock:
            now = self._clock()
            if self._at is None or now - self._at >= self._ttl:
                try:
                    self._roots = list(self._builder())
                except Exception:
                    pass
                self._at = now
            return self._roots

    def refresh(self) -> None:
        with self._lock:
            self._at = None

    def all(self) -> List[Root]:
        return list(self._fresh())

    def get(self, root_id) -> Root:
        for r in self._fresh():
            if r.id == root_id:
                return r
        if self._at is not None and isinstance(root_id, str):      # "on demand": a new USB stick
            self.refresh()
            for r in self._fresh():
                if r.id == root_id:
                    return r
        raise FsError(404, "no_such_root")


# ---------------------------------------------------------------------------------------------------------------
# Blocked folders (§8.2.5) and profile folders (M206(d))
# ---------------------------------------------------------------------------------------------------------------

def default_blocked(app_folder: Optional[str] = None, env=None, windll=None) -> List[str]:
    """%SystemRoot%, Program Files, Program Files (x86), ProgramData and Ferry's own folder (each profile's
    AppData is a rule in FsGuard, not a path)."""
    env = os.environ if env is None else env
    out: List[str] = []
    if IS_WIN:
        try:
            import ctypes
            buf = ctypes.create_unicode_buffer(261)
            if (windll or ctypes.windll).kernel32.GetWindowsDirectoryW(buf, 261):
                out.append(buf.value)
        except Exception:
            pass
        for k in ("SystemRoot", "windir", "ProgramFiles", "ProgramFiles(x86)", "ProgramW6432", "ProgramData"):
            if env.get(k):
                out.append(env[k])
    if app_folder:
        out.append(app_folder)
    return out


def default_profiles_dir(env=None) -> Optional[str]:
    """The folder that holds the user profiles (C:\\Users), from %USERPROFILE%; None off Windows."""
    env = os.environ if env is None else env
    if not IS_WIN or not env.get("USERPROFILE"):
        return None
    return os.path.dirname(os.path.normpath(env["USERPROFILE"]))


# ---------------------------------------------------------------------------------------------------------------
# The guard
# ---------------------------------------------------------------------------------------------------------------

class Entry(NamedTuple):
    name: str
    path: str
    is_dir: bool
    size: int
    mtime_ns: int
    online_only: bool
    allowed: bool      # every §8.2 rule on the entry itself (syntax, reparse, hidden/system, blocked)


class FsGuard:
    def __init__(self, roots: RootsTable, blocked: List[str], clock=time.monotonic):
        self.roots = roots
        self.clock = clock
        self.is_win = IS_WIN
        self.profiles_dir: Optional[str] = default_profiles_dir()
        self._blocked = set()
        for p in blocked or []:
            if p:
                self._blocked.add(os.path.normcase(os.path.normpath(p)))
                try:
                    self._blocked.add(os.path.normcase(_real(p)))
                except (OSError, ValueError):
                    pass
        self._cache: "OrderedDict[str, tuple]" = OrderedDict()
        self._lock = threading.Lock()
        self.scans = 0              # fresh scandir calls (tests)

    # -- entry rules -----------------------------------------------------------------------------------------
    def _is_blocked_dir(self, path: str, name: str, parent: str) -> bool:
        n = os.path.normcase(path)
        if n in self._blocked:
            return True
        pd = self.profiles_dir
        if pd and os.path.normcase(os.path.dirname(parent)) == os.path.normcase(pd):
            # parent is a user profile (C:\Users\<name>): its AppData and its dot-folders (M206(d))
            if name.lower() == "appdata" or name.startswith("."):
                return True
        return False

    def _entry(self, de, folder: str) -> Optional[Entry]:
        try:
            st = de.stat(follow_symlinks=False)
        except OSError:
            return None
        name = de.name
        allowed = part_syntax_ok(name)
        attrs = getattr(st, "st_file_attributes", 0) or 0
        if de.is_symlink():
            allowed = False
        if attrs & FILE_ATTRIBUTE_REPARSE_POINT:
            tag = getattr(st, "st_reparse_tag", 0) or 0
            if (tag & 0xFFFF0FFF) != 0x9000001A:                         # M226(3): only cloud-files placeholders
                allowed = False
        if attrs & (FILE_ATTRIBUTE_HIDDEN | FILE_ATTRIBUTE_SYSTEM):
            allowed = False
        if not self.is_win and name.startswith("."):                     # no hidden attribute off Windows
            allowed = False
        if name.startswith("$") or name.startswith("~$") or name.lower() in HIDDEN_NAMES:
            allowed = False
        is_dir = stat.S_ISDIR(st.st_mode)
        if is_dir and allowed and self._is_blocked_dir(de.path, name, folder):
            allowed = False
        if not is_dir and not stat.S_ISREG(st.st_mode) and not (attrs & FILE_ATTRIBUTE_REPARSE_POINT):
            allowed = False                                              # fifo, socket, device
        return Entry(name, de.path, is_dir, 0 if is_dir else st.st_size, st.st_mtime_ns,
                     bool(attrs & FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS), allowed)

    # -- folder listings (M212 cache) -------------------------------------------------------------------------
    def _scan(self, folder: str) -> Dict[str, Entry]:
        """A fresh listing. FileNotFoundError/NotADirectoryError → 404; any other OSError (permission, locked,
        too long) → 403 no_access (M221)."""
        self.scans += 1
        out: Dict[str, Entry] = {}
        try:
            with os.scandir(folder) as it:
                for de in it:
                    e = self._entry(de, folder)
                    if e is not None:
                        out[e.name] = e
        except (FileNotFoundError, NotADirectoryError):
            raise not_found()
        except OSError:
            raise FsError(403, "no_access")
        return out

    def _dir_mtime(self, folder: str) -> int:
        try:
            st = os.stat(folder)
        except (FileNotFoundError, NotADirectoryError):
            raise not_found()
        except OSError:
            raise FsError(403, "no_access")
        if not stat.S_ISDIR(st.st_mode):
            raise not_found()
        return st.st_mtime_ns

    def _listing(self, folder: str, want: Optional[str] = None) -> Dict[str, Entry]:
        """The folder's entries, from the cache when it is < 10 s old, the folder's mtime is unchanged and (for a
        lookup) the wanted name is in it; otherwise one fresh scandir."""
        mtime = self._dir_mtime(folder)
        key = os.path.normcase(folder)
        now = self.clock()
        with self._lock:
            hit = self._cache.get(key)
            if hit is not None:
                at, mt, entries = hit
                if now - at < CACHE_TTL_S and mt == mtime and (want is None or want in entries):
                    self._cache.move_to_end(key)
                    return entries
        entries = self._scan(folder)
        with self._lock:
            self._cache[key] = (now, mtime, entries)
            self._cache.move_to_end(key)
            while len(self._cache) > CACHE_FOLDERS:
                self._cache.popitem(last=False)
        return entries

    # -- resolve -----------------------------------------------------------------------------------------------
    def check_parts(self, parts) -> List[str]:
        if not isinstance(parts, (list, tuple)):
            raise FsError(400, "bad_name")
        if len(parts) > MAX_PARTS:
            raise FsError(400, "path_too_long")
        for p in parts:
            if not part_syntax_ok(p):
                raise FsError(400, "bad_name")
        if sum(utf16_units(p) + 1 for p in parts) > MAX_PATH_CHARS:
            raise FsError(400, "path_too_long")
        return list(parts)

    def resolve_entry(self, root: str, parts) -> tuple:
        """(Root, Entry or None for the root itself, real path). Raises FsError."""
        parts = self.check_parts(parts)
        r = self.roots.get(root)
        path = r.path
        entry: Optional[Entry] = None
        for i, part in enumerate(parts):
            if entry is not None and not entry.is_dir:
                raise not_found()
            entries = self._listing(path, want=part)
            entry = entries.get(part)
            if entry is None or not entry.allowed:
                raise not_found()
            path = entry.path
        real = _real(path)
        if not inside(real, r.path):
            raise not_found()
        return r, entry, real

    def resolve(self, root: str, parts) -> str:
        return self.resolve_entry(root, parts)[2]

    # -- fs/list ----------------------------------------------------------------------------------------------
    def listing(self, root, parts, sort="name", offset=0, limit=LIST_LIMIT) -> dict:
        r, entry, real = self.resolve_entry(root, parts)
        if entry is not None and not entry.is_dir:
            raise not_found()
        entries = [e for e in self._listing(real).values() if e.allowed]
        folders = [e for e in entries if e.is_dir]
        files = [e for e in entries if not e.is_dir]
        if sort == "date":
            key = lambda e: (-e.mtime_ns, e.name.casefold(), e.name)      # noqa: E731
        else:
            key = lambda e: (e.name.casefold(), e.name)                   # noqa: E731
        ordered = sorted(folders, key=key) + sorted(files, key=key)
        offset = max(0, int(offset))
        limit = max(1, min(LIST_LIMIT, int(limit)))
        page = ordered[offset:offset + limit]
        head = r.id + ":" if r.kind == "drive" else r.label
        return {"path": [head] + list(parts),
                "entries": [{"name": e.name, "kind": "folder" if e.is_dir else entry_kind(e.name),
                             "size": e.size, "mtime_ms": e.mtime_ns // 1_000_000,
                             "thumb": False, "online_only": e.online_only} for e in page],
                "total": len(ordered)}
