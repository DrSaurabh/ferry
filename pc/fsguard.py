"""Ferry 2.2 PC explorer guard (design §8.1-§8.3, M206, M212, M221, M226, M244, M250(2); requirements S3, X3, X5).

A location is {root, parts}: a root id from the roots table and the names, exactly as Ferry listed them, from the
root down. `FsGuard.resolve` is the only way from a location to a real path. Everything the guard would refuse is
answered with the same 404 `not_found` (hidden, blocked, missing, symlink/junction) or 400 `bad_name` (syntax).
This module only reads: it never writes, renames or deletes anything (test_fs_readonly_grep.py). Destinations for
sending (§8.3) are checked here too (`dest_rule`, `FsGuard.check_dest`, `FsGuard.check_dest_name`); the writing
itself is done by ferry.py (upload) and fsapi.mkdir.
"""
from __future__ import annotations

import os
import re
import stat
import threading
import time
from collections import OrderedDict
from typing import Callable, Dict, List, NamedTuple, Optional

import lnk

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
MSG_PROGRAMS = "Ferry only puts programs and scripts into the Ferry inbox."   # M206(a) / M244(3) (exact words)
MSG_NEVER_NAME = "Ferry never puts a file with this name on the PC."        # M206(b)
MSG_BAD_DEST = "Ferry can't put files in that folder."

DEST_CACHE_S = 30.0            # M212: destination checks cached 30 s per (root, parts)
SEARCH_MAX_RESULTS = 200       # fs/search (design §8.4, X5): limits of one search
SEARCH_MAX_FOLDERS = 5000
SEARCH_MAX_S = 5.0
SEARCH_MAX_QUERY = 100

# M206(a) + M244(1): program and script files go only into the Ferry inbox or outbox.
PROGRAM_EXT = {".exe", ".dll", ".sys", ".scr", ".com", ".pif", ".cpl", ".msi", ".msp", ".bat", ".cmd", ".ps1",
               ".psm1", ".vbs", ".vbe", ".js", ".jse", ".wsf", ".hta", ".reg", ".inf", ".lnk", ".url", ".scf",
               ".py", ".pyw", ".jar", ".appx", ".msix", ".application", ".appref-ms", ".psd1", ".ws", ".wsc"}
NEVER_NAMES = {"desktop.ini", "autorun.inf"}                                # M206(b): refused everywhere
REFUSED_FOLDER_NAMES = {"startup", "windowspowershell", "powershell"}       # M206(c)

PHOTO_EXT = {".jpg", ".jpeg", ".png", ".gif", ".webp", ".heic", ".heif", ".dng", ".bmp"}
SHORTCUT_EXT = {".lnk", ".url"}                       # 2.3 (design 6): kind "shortcut", followed by FsGuard.follow
VIDEO_EXT = {".mp4", ".m4v", ".webm", ".mkv", ".mov", ".avi", ".3gp", ".ts", ".wmv", ".flv"}


class FsError(Exception):
    """404 not_found | 404 no_such_root | 400 bad_name | 400 path_too_long | 403 no_access | 409 bad_destination |
    409 bad_name (M206 write rules) | 409 with a reason of SHORTCUT_MESSAGES (2.3: a shortcut isn't followed)."""

    MESSAGES = {"not_found": MSG_NOT_FOUND, "bad_name": MSG_BAD_NAME, "path_too_long": MSG_TOO_LONG,
                "no_such_root": MSG_NO_ROOT, "no_access": MSG_NO_ACCESS, "bad_destination": MSG_BAD_DEST}

    def __init__(self, status: int, reason: str, message: Optional[str] = None, extra: Optional[dict] = None):
        super().__init__(reason)
        self.extra = extra or {}
        self.status = status
        self.reason = reason
        self.message = message or self.MESSAGES.get(reason, reason)

    def to_json(self) -> dict:
        return {"result": "error", "reason": self.reason, "message": self.message, **self.extra}


def not_found() -> FsError:
    return FsError(404, "not_found")


# 2.3 (design 6): why a shortcut isn't followed. The app has the same sentences.
MSG_SHORTCUT = "Ferry can't follow this shortcut."
SHORTCUT_MESSAGES = {
    "program": "This shortcut starts a program. Ferry never opens programs.",
    "network": "This shortcut points to another computer. Ferry only opens what is on this PC.",
    "no_drive": "This shortcut points to drive %s:, which isn't connected now.",
    "missing": "What this shortcut points to isn't there any more.",
    "closed": "This shortcut points to a place Ferry keeps closed.",
    "web": "This is a link to a web page on the internet. Ferry only opens files.",
    "chain": MSG_SHORTCUT, "windows_item": MSG_SHORTCUT, "unreadable": MSG_SHORTCUT}


def not_followed(reason: str, drive: str = "") -> FsError:
    msg = SHORTCUT_MESSAGES[reason]
    return FsError(409, reason, msg % drive, {"drive": drive}) if drive else FsError(409, reason, msg)


def code_page(b: bytes) -> str:
    """Bytes in this PC's code page, strictly (UnicodeDecodeError is a ValueError)."""
    return b.decode("mbcs" if IS_WIN else "cp1252", "strict")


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
    if ext in SHORTCUT_EXT:
        return "shortcut"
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
    only the inbox, the outbox and (CI) a configured test root as drive "T" (design §8.2 "Non-Windows"); the CI
    test root is added on Windows too (B272)."""
    roots: List[Root] = []
    if is_win and known is not None:
        for rid, label in LINK_LABELS:
            p = known(FOLDERID[rid])
            if p and os.path.isdir(p):
                roots.append(Root(rid, label, "link", _real(p)))
    roots.append(Root("inbox", "Ferry inbox", "inbox", _real(inbox)))
    roots.append(Root("outbox", "Ferry outbox", "outbox", _real(outbox)))
    test = test_root and os.path.isdir(test_root)
    if is_win:                     # CI only (--fs-test-root): the test root replaces a real drive T: [B272]
        roots.extend(r for r in (drives or win_drives)() if not (test and r.id == "T"))
    if test:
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
# Destination rule (§8.3, M206(c), M244(2); CP246): on a real path, without the roots table
# ---------------------------------------------------------------------------------------------------------------

def default_system_drive(env=None) -> Optional[str]:
    env = os.environ if env is None else env
    if not IS_WIN:
        return os.sep
    d = env.get("SystemDrive") or "C:"
    return d.rstrip("\\/") + "\\"


def _home(env=None) -> Optional[str]:
    env = os.environ if env is None else env
    h = env.get("USERPROFILE") if IS_WIN else env.get("HOME")
    return os.path.normpath(h) if h else None


def dest_rule(path: str, blocked: Optional[List[str]] = None, profiles_dir: Optional[str] = "default",
              system_drive: Optional[str] = "default", home: Optional[str] = "default") -> Optional[str]:
    """Why ``path`` (a real folder path) can't be a place Ferry writes into, in plain words; None = allowed.
    Refused: the system drive's root, inside %SystemRoot% / Program Files / ProgramData / Ferry's own folder, a
    user profile folder itself (its subfolders are fine), inside a profile's AppData, and any folder on the way
    named Startup, WindowsPowerShell or PowerShell or starting with "." (M206(c)). Used by FsGuard.check_dest
    (phone destinations), fsapi.mkdir and, from Ph26a, the inbox/outbox choice in the PC window (M244(2))."""
    if blocked is None:
        blocked = default_blocked(os.path.dirname(os.path.abspath(__file__)))
    if profiles_dir == "default":
        profiles_dir = default_profiles_dir()
    if system_drive == "default":
        system_drive = default_system_drive()
    if home == "default":
        home = _home()
    try:
        p = os.path.normpath(os.path.abspath(path))
    except (TypeError, ValueError):
        return "That isn't a folder Ferry can use."
    n = os.path.normcase(p)
    if system_drive and n == os.path.normcase(os.path.normpath(system_drive)):
        return "Ferry doesn't put files straight into the main drive (%s). Choose a folder on it." % system_drive
    for b in blocked:
        if b and inside(n, os.path.normcase(os.path.normpath(b))):
            return "That folder belongs to Windows or to programs. Choose one of your own folders."
    if profiles_dir:
        pd = os.path.normcase(os.path.normpath(profiles_dir))
        if os.path.normcase(os.path.dirname(p)) == pd:
            return "Ferry doesn't put files straight into a user folder. Choose a folder inside it."
        if inside(n, pd):
            rel = os.path.relpath(n, pd).split(os.sep)
            if len(rel) >= 2 and rel[1] == os.path.normcase("appdata"):
                return "That folder belongs to programs. Choose one of your own folders."
    if home and n == os.path.normcase(home):
        return "Ferry doesn't put files straight into a user folder. Choose a folder inside it."
    drive, rest = os.path.splitdrive(p)
    for name in re.split(r"[\\/]", rest):
        if not name:
            continue
        if name.lower() in REFUSED_FOLDER_NAMES:
            return "Ferry doesn't put files into a folder called %s (Windows could run them)." % name
        if name.startswith("."):
            return "Ferry doesn't put files into folders whose name starts with a dot."
    return None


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


# M205: thumbnails for media files only. Ph25b serves the EXIF thumbnail embedded in JPEGs; the Windows shell
# worker (Ph33) is called only for SHELL_THUMB_EXT. Every other file: thumb false and a type icon on the phone/TV.
EXIF_THUMB_EXT = {".jpg", ".jpeg"}
SHELL_THUMB_EXT = (".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".heic", ".heif", ".mp4", ".m4v", ".mov",
                   ".mkv", ".webm", ".avi", ".3gp")


def thumb_possible(e: "Entry", media: bool = False) -> bool:
    """fs/list `thumb`: a JPEG (with the shell worker, Ph33: any SHELL_THUMB_EXT media file) that is on the disk
    (not online-only: opening one downloads it, §8.2.3). The thumbnail may still be missing; fs/thumb then answers
    404 and the client shows the type icon."""
    return (not e.is_dir and not e.online_only and e.allowed
            and os.path.splitext(e.name)[1].lower() in (SHELL_THUMB_EXT if media else EXIF_THUMB_EXT))


class _OneFile:
    """The part of os.DirEntry that FsGuard._entry reads, for one known path."""

    def __init__(self, name: str, path: str):
        self.name, self.path = name, path

    def stat(self, follow_symlinks: bool = True) -> os.stat_result:
        return os.stat(self.path, follow_symlinks=follow_symlinks)

    def is_symlink(self) -> bool:
        return os.path.islink(self.path)


class FsGuard:
    def __init__(self, roots: RootsTable, blocked: List[str], clock=time.monotonic):
        self.roots = roots
        self.clock = clock
        self.is_win = IS_WIN
        self.profiles_dir: Optional[str] = default_profiles_dir()
        self.system_drive: Optional[str] = default_system_drive()
        self.home: Optional[str] = _home()
        self._dest_cache: Dict[tuple, tuple] = {}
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

    # -- shortcuts (2.3, design 6) ------------------------------------------------------------------------------
    def follow(self, root: str, parts) -> dict:
        """Where the shortcut file at root/parts leads: {"root","parts","kind","name"}, or FsError. The answer opens
        nothing: the app asks for it with the normal calls, and every rule is checked again there."""
        _r, entry, real = self.resolve_entry(root, parts)
        if entry is None or entry.is_dir or entry_kind(entry.name) != "shortcut":
            raise not_found()
        if entry.name.lower().endswith(".url"):
            raise not_followed("web")                                    # never read
        if entry.size > lnk.MAX_BYTES:
            raise not_followed("unreadable")
        try:
            with open(real, "rb") as f:
                data = f.read(lnk.MAX_BYTES + 1)
        except OSError:
            raise not_followed("unreadable")
        try:
            text = lnk.target(data, os.environ, code_page)
        except lnk.LnkError as e:
            raise not_followed(e.reason)
        return self._follow_text(text)

    def _follow_text(self, text: str) -> dict:
        """The steps of design 6 in their order. Until the drive was found in the table of places, ``text`` is only
        text: no file or network call may see it."""
        if text.startswith("\\\\") and text[2:3] not in ("?", "."):
            raise not_followed("network")
        if not re.match(r"[A-Za-z]:\\", text):
            raise not_followed("unreadable")
        letter, rest = text[0].upper(), text[3:]
        try:
            wanted = self.check_parts(rest[:-1].split("\\") if rest.endswith("\\") else rest.split("\\") if rest else [])
        except FsError:                                                  # "..", ":", "/", an empty part, too long …
            raise not_followed("unreadable")
        ext = "." + wanted[-1].lower().rpartition(".")[2] if wanted and "." in wanted[-1] else ""   # a folder "py" is none
        if ext in PROGRAM_EXT:                                           # .lnk and .url are in it, too
            raise not_followed({".lnk": "chain", ".url": "web"}.get(ext, "program"))
        try:
            r = self.roots.get(letter)
        except FsError:
            raise not_followed("no_drive", letter)
        path, found, entry = r.path, [], None
        for part in wanted:
            if entry is not None and not entry.is_dir:
                raise not_followed("missing")
            try:
                entries = self._listing(path, want=part)
            except FsError as e:
                if not found and e.status == 404:                        # pulled out since the table was made
                    raise not_followed("no_drive", letter)
                raise not_followed("missing" if e.status == 404 else "closed")
            entry = entries.get(part)
            if entry is None:                    # Windows ignores case; lower() on both sides keeps the ending's meaning
                same = [e for e in entries.values() if e.name.lower() == part.lower()]
                if len(same) > 1:
                    raise not_followed("unreadable")
                entry = same[0] if same else None
            if entry is None:
                raise not_followed("missing")
            if not entry.allowed:
                raise not_followed("closed")
            found.append(entry.name)
            path = entry.path
        try:
            _r, entry, _real_path = self.resolve_entry(r.id, found)
        except FsError:
            raise not_followed("closed")
        return {"root": r.id, "parts": found, "kind": "folder" if entry is None or entry.is_dir else entry_kind(entry.name),
                "name": entry.name if entry is not None else letter + ":"}

    def loc(self, root: str, parts, folder: str, name: str) -> Optional[dict]:
        """2.3 (plan 2.1): {"root","parts"} of the file ``name`` in ``folder``, which root/parts led to; None when
        fs/hash wouldn't find it there (a hidden name, or the root is another folder by now). Looks at this one file
        only: no folder scan per arriving photo."""
        try:
            full = self.check_parts(list(parts) + [name])
            if not parts and os.path.normcase(self.roots.get(root).path) != os.path.normcase(_real(folder)):
                return None
        except FsError:
            return None
        entry = self._entry(_OneFile(name, os.path.join(folder, name)), folder)
        return {"root": root, "parts": full} if entry is not None and entry.allowed and not entry.is_dir else None

    # -- fs/list ----------------------------------------------------------------------------------------------
    def listing(self, root, parts, sort="name", offset=0, limit=LIST_LIMIT, media: bool = False) -> dict:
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
                             "thumb": thumb_possible(e, media), "online_only": e.online_only} for e in page],
                "total": len(ordered)}

    # -- destinations (§8.3, M206, M212, M244) -------------------------------------------------------------------
    def dest_rule(self, real: str) -> Optional[str]:
        return dest_rule(real, blocked=sorted(self._blocked), profiles_dir=self.profiles_dir,
                         system_drive=self.system_drive, home=self.home)

    def check_dest(self, root, parts) -> str:
        """The real folder path of a destination for sending, or FsError 409 bad_destination (unknown root, not
        listed, not a folder, or refused by dest_rule). Cached 30 s per (root, parts) (M212); the upload's .part
        file is the writable test."""
        try:
            key = (root, tuple(parts)) if isinstance(parts, (list, tuple)) else None
        except TypeError:
            key = None
        now = self.clock()
        if key is not None:
            with self._lock:
                hit = self._dest_cache.get(key)
            if hit is not None and now - hit[0] < DEST_CACHE_S:
                if isinstance(hit[1], FsError):
                    raise hit[1]
                return hit[1]
        try:
            r, entry, real = self.resolve_entry(root, parts)
            if entry is not None and not entry.is_dir:
                raise FsError(409, "bad_destination")
            why = self.dest_rule(real)
            if why:
                raise FsError(409, "bad_destination", why)
            result = real
        except FsError as e:
            result = e if e.status == 409 else FsError(409, "bad_destination")
        if key is not None:
            with self._lock:
                if len(self._dest_cache) > 256:
                    self._dest_cache.clear()
                self._dest_cache[key] = (now, result)
        if isinstance(result, FsError):
            raise result
        return result

    def forget_dest(self) -> None:
        with self._lock:
            self._dest_cache.clear()

    @staticmethod
    def check_dest_name(dest_root_kind: str, filename: str) -> None:
        """M206(a)/(b), M244(1): desktop.ini and autorun.inf never; program and script files only into the Ferry
        inbox or outbox (and their subfolders). FsError 409 bad_name with the sentence the phone shows."""
        if not isinstance(filename, str):
            raise FsError(400, "bad_name")
        name = filename.strip().rstrip(". ").lower()
        if name in NEVER_NAMES:
            raise FsError(409, "bad_name", MSG_NEVER_NAME)
        if dest_root_kind not in ("inbox", "outbox"):
            ext = os.path.splitext(name)[1]
            if ext in PROGRAM_EXT:
                raise FsError(409, "bad_name", MSG_PROGRAMS)

    # -- fs/search (design §8.4, X5) ------------------------------------------------------------------------------
    def search(self, root, parts, q, max_results: int = SEARCH_MAX_RESULTS, max_folders: int = SEARCH_MAX_FOLDERS,
               max_s: float = SEARCH_MAX_S) -> dict:
        """Case-insensitive substring match on names below a folder. The walk only goes through entries the guard
        allows (so hidden, blocked, symlinked and junction folders are skipped exactly as in fs/list), breadth
        first, and stops at max_results / max_folders / max_s with "truncated": true. Folders Windows won't open
        are skipped."""
        if not isinstance(q, str) or not q.strip() or len(q) > SEARCH_MAX_QUERY:
            raise FsError(400, "bad_request", "Type what to look for (up to %d letters)." % SEARCH_MAX_QUERY)
        needle = q.strip().casefold()
        r, entry, real = self.resolve_entry(root, parts)
        if entry is not None and not entry.is_dir:
            raise not_found()
        start = time.monotonic()
        base = list(parts)
        queue = [(real, base)]
        results: List[dict] = []
        folders = 0
        truncated = False
        while queue:
            if folders >= max_folders or time.monotonic() - start > max_s:
                truncated = True
                break
            folder, fparts = queue.pop(0)
            folders += 1
            try:
                entries = self._listing(folder)
            except FsError:
                continue
            for e in sorted(entries.values(), key=lambda x: (x.name.casefold(), x.name)):
                if not e.allowed:
                    continue
                eparts = fparts + [e.name]
                if needle in e.name.casefold():
                    if len(results) >= max_results:
                        truncated = True
                        queue = []
                        break
                    results.append({"parts": eparts, "name": e.name,
                                    "kind": "folder" if e.is_dir else entry_kind(e.name),
                                    "size": e.size, "mtime_ms": e.mtime_ns // 1_000_000})
                if e.is_dir and len(eparts) < MAX_PARTS:
                    queue.append((e.path, eparts))
        return {"results": results, "truncated": truncated}
