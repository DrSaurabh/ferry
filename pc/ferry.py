#!/usr/bin/env python3
# Ferry - move files between your phone / Fire TV and this PC over Wi-Fi.
# Version: see VERSION below.
#
# MIT License
# Copyright (c) 2026 Saurabh
# Permission is hereby granted, free of charge, to any person obtaining a copy of this
# software and associated documentation files (the "Software"), to deal in the Software
# without restriction, including without limitation the rights to use, copy, modify, merge,
# publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons
# to whom the Software is furnished to do so, subject to the following conditions: the above
# copyright notice and this permission notice shall be included in all copies or substantial
# portions of the Software. THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND.
#
# Requires Python 3.8+ and nothing else (standard library only). The QR code is drawn with
# the bundled qrcodegen.py (Project Nayuki, MIT). If that file is missing Ferry still works.
#
# Windows users install it with Ferry.bat (setup_win.py); developers: ferry.sh (Linux) or  python ferry.py

from __future__ import annotations

import argparse
import collections
import errno
import hashlib
import io
import ipaddress
import json
import os
import queue
import re
import shutil
import socket
import socketserver
import subprocess
import sys
import tempfile
import threading
import time
import traceback
import unicodedata
import zipfile
from dataclasses import dataclass
from email.utils import formatdate
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Callable, Dict, List, Optional, Tuple
from urllib.parse import parse_qs, quote, unquote, urlsplit

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))   # 2.2 (M247, CP205): modules next to ferry.py
import config  # noqa: E402
import desktop  # noqa: E402
import fsapi  # noqa: E402
import fsguard  # noqa: E402
import guard  # noqa: E402
import homenet  # noqa: E402
import local_api  # noqa: E402
import names  # noqa: E402
import paths  # noqa: E402
import peer  # noqa: E402
import thumbs  # noqa: E402
import updater  # noqa: E402
import drive  # noqa: E402  (2.3 Ph43)
import portable  # noqa: E402  (2.3 Ph60)

try:  # bundled QR generator (optional)
    import qrcodegen  # type: ignore
except Exception:  # missing, or incompatible: run without a QR code
    qrcodegen = None

# =============================================================================================
# Constants
# =============================================================================================

VERSION = "2.3.0"
VERSION_JSON = "version.json"    # 2.2 (CP203): package.py writes {"version":"2.3.<run>"} next to ferry.py
PROTOCOL = 2
CAPABILITIES = ["receive", "outbox", "check_batch", "app_update", "discovery", "logs", "sha256_trailer",
                "fs", "dest",                               # 2.2: explorer (Ph25a), send to any folder (Ph25b, X3)
                "upload", "loc", "shortcuts"]               # 2.3 (Ph38, Ph42)
DEFAULT_PORT = 8765
CHUNK = 1 << 20                  # 1 MiB
SOCKET_TIMEOUT = 60              # seconds of silence before a connection is dropped
HEADER_TIMEOUT = guard.LIMITS["header_timeout_s"]   # 2.2 (M220): request line + headers must arrive in 15 s
MAX_CONNS = guard.LIMITS["max_conns"]               # 2.2 (M220(4), M250(3)): the 65th connection gets 503 busy
MAX_REQUEST_LINE = guard.LIMITS["request_line"]
TRAILER_HEADER = "X-Ferry-Sha256"                   # 2.2 (S2, M209): "trailer" = 64 hex SHA-256 after the bytes
TRAILER_LEN = 64
DISK_MARGIN = 64 << 20           # keep this much free space on the PC
DRAIN_LIMIT = 64 << 20           # max bytes read-and-discarded before an error reply
MAX_NAME_BYTES = 200
WIN_MAX_PATH = 250
STABLE_SECONDS = 2.0             # outbox: file unchanged this long before it is offered
WATCH_INTERVAL = 1.0
IS_WIN = os.name == "nt"
HERE = os.path.dirname(os.path.abspath(__file__))


def _version_json(default: str, folder: str = HERE) -> str:
    """CP203: a packaged 2.2 PC carries app-<ver>/version.json; it wins over the VERSION line when valid."""
    try:
        with open(os.path.join(folder, VERSION_JSON), encoding="utf-8") as f:
            v = json.load(f).get("version")
        if isinstance(v, str) and re.match(r"^2\.\d{1,4}\.\d{1,9}$", v):
            return v
    except (OSError, ValueError, AttributeError):
        pass
    return default


VERSION = _version_json(VERSION)
DATA_DIR = paths.data_dir()      # ferry-state.json, ferry-error.log, ferry-selftest.txt, logs/ (2.1), temp-folders.json
                                 # (2.2 CP229); beside ferry.py unless installed (paths.py); main() applies --data-dir
STATE_NAME = "ferry-state.json"
ERROR_LOG_NAME = "ferry-error.log"
SELFTEST_NAME = "ferry-selftest.txt"
# 2.2 (CP242, M222, PS208): --selftest imports every standard-library module the PC program imports
# (test_selftest_imports.py keeps this list equal to the real imports) plus the compiled ones it relies on.
SELFTEST_MODULES = ["__future__", "argparse", "base64", "collections", "collections.abc", "concurrent.futures", "copy", "ctypes", "dataclasses",
                    "email.utils", "errno", "hashlib", "hmac", "http.client", "http.server", "importlib", "io", "ipaddress",
                    "itertools", "json", "mimetypes", "msvcrt", "os", "platform", "queue", "re", "secrets", "select",
                    "shutil", "socket", "socketserver", "ssl", "stat", "struct", "subprocess", "sys", "tempfile",
                    "threading", "time", "traceback", "typing", "unicodedata", "urllib.error", "urllib.parse",
                    "urllib.request", "uuid", "webbrowser",
                    "winreg", "zipfile", "zlib"]
SELFTEST_COMPILED = ["_ctypes", "_socket", "_ssl", "select", "zlib", "winreg"]
SELFTEST_WIN_ONLY = {"msvcrt", "winreg"}
SELFTEST_HTTPS_HOST = "api.github.com"
START_OK_NAME = "start-ok.json"   # 2.2 (M208): {"version","time_ms"} after a good start; the launcher waits for it
PID_NAME = "ferry.pid"
LAUNCHER_LOG_NAME = "launcher.log"  # 2.2 (M247(5)): written by launcher.pyw into data\           # 2.2 (M208): this Ferry's PID (the launcher waits for it after an update)
EXIT_BOXED = 2                   # 2.2 (M247(5)): exit code after Ferry showed its own "couldn't start" box
TEMP_FOLDERS_NAME = "temp-folders.json"   # 2.2 (CP229): chosen folders that may hold a .ferry-*.part
DEST_INBOXES = 16                # 2.2 (§8.3): one Inbox object per destination folder, LRU
PC_BUNDLE_NAME = "Ferry-PC.zip"  # 2.2 (M1): the PC's own release zip, served by /api/v1/pc-bundle when present

DISCOVERY_PORT = 8765            # UDP; independent of --port (the app always asks on 8765)
DISCOVERY_MAX_DATAGRAM = 512
DISCOVERY_MAX_REPLIES_PER_S = 20
CHECK_BATCH_MAX_ITEMS = 2000
CHECK_BATCH_MAX_BODY = 1 << 20
LOG_NAME = "ferry-log.txt"
LOG_OLD_NAME = "ferry-log.1.txt"
LOG_MAX_BYTES = 5 << 20
LOG_RETRY_STEP = 1 << 20
LOG_HARD_CAP = 10 << 20
LOG_QUEUE_MAX = 10000
LOG_POLL_FLUSH_S = 600
LOG_DISCOVERY_EVERY_S = 60
LOGS_DIR_NAME = "logs"           # 2.1 (M12, CP110): <data-dir>/logs holds ferry-log*.txt and the device logs
DEVICE_LOG_NAME = "app-log.txt"
DEVICE_LOG_OLD_NAME = "app-log.1.txt"
DEVICE_LOG_SEQ_NAME = ".last-seq"
DEVICE_LOG_MAX = 20 << 20        # per device, x2 with the rotated file
LOGS_TOTAL_CAP = 200 << 20       # whole logs folder
LOG_UPLOAD_MAX = 512 << 10       # one POST /api/v1/logs body
DEVICE_ID_HEADER = "X-Ferry-Device-Id"
DEVICE_TYPE_HEADER = "X-Ferry-Device-Type"
LOG_FROM_HEADER = "X-Ferry-Log-From"
APP_DIR = os.path.join(HERE, "app")
APK_NAME = "Ferry.apk"
APK_JSON = "Ferry.apk.json"
APK_MIME = "application/vnd.android.package-archive"
APK_JSON_MAX = 64 << 10
DEVICE_HEADER = "X-Ferry-Device"
DEVICE_NAME_MAX = 60
# H203: with "Log detail" = Normal, these reading requests are not logged when they succeed (failures always are).
ROUTINE_PATHS = {"/api/v1/info", "/api/v1/fs/roots", "/api/v1/fs/list", "/api/v1/fs/thumb", "/local/", "/local/status",
                 "/local/folders", "/local/app.js", "/local/style.css", "/favicon.svg",
                 "/local/peer/roots", "/local/peer/list", "/local/peer/thumb"}
POLL_PATHS = {"/api/v1/outbox", "/api/v1/info", "/local/peer/devices"}
# 2.1 (Ph12)
ABOUT_LINE = "Ferry %s \u00b7 \u00a9 2026 Saurabh Sawhney \u00b7 MIT Licence \u00b7 Built with Claude (Anthropic)" % VERSION
NOTICES_LINE = "Third-party: AndroidX and Media3 (Apache 2.0), Nayuki QR code generator (MIT)"
GUIDE_NAME = "Ferry-Guide.html"
TV_PATH = "/tv"
RX_FIRE_TV_UA = re.compile(r"\bAFT[A-Z0-9]+\b")
TAKEN_HEADER = "X-Ferry-Taken"
GPS_HEADER = "X-Ferry-Gps"
ORIGINAL_HEADER = "X-Ferry-Original"
BATCH_HEADER = "X-Ferry-Batch"
TO_HEADER = "X-Ferry-To"                            # 2.3 (CP322): the id of the device the sender means
READ_OFF_SILENCE_S = 5.0                            # 2.3 (B454): a refused body is read until the sender is silent this long
RX_BATCH = re.compile(r"^([0-9A-Za-z]{1,16});(\d{1,7});(\d{1,7})$")
BATCH_IDLE_S = 60.0
EXIF_PROBE_BYTES = 128 << 10
JPEG_EXT = {".jpg", ".jpeg"}
KEY_POLL_S = 0.1


def data_path(name: str) -> str:
    return os.path.join(DATA_DIR, name)


TEMP_PREFIX = ".ferry-"
TEMP_SUFFIX = ".part"
IGNORE_NAMES = {"desktop.ini", "thumbs.db", ".ds_store"}
IGNORE_SUFFIXES = (".part", ".crdownload", ".tmp", ".partial", ".!ut", ".download")
SHORTCUT_SUFFIXES = (".lnk", ".url")
FILE_ATTRIBUTE_HIDDEN = 0x2
FILE_ATTRIBUTE_SYSTEM = 0x4
FILE_ATTRIBUTE_OFFLINE = 0x1000
FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS = 0x400000

MIME_OVERRIDES = {
    ".apk": APK_MIME,
    ".mp4": "video/mp4", ".m4v": "video/mp4", ".mkv": "video/x-matroska",
    ".mov": "video/quicktime", ".webm": "video/webm", ".avi": "video/x-msvideo",
    ".3gp": "video/3gpp", ".ts": "video/mp2t",
    ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png", ".gif": "image/gif",
    ".webp": "image/webp", ".heic": "image/heic", ".heif": "image/heif", ".dng": "image/x-adobe-dng",
    ".pdf": "application/pdf", ".zip": "application/zip", ".txt": "text/plain; charset=utf-8",
    ".mp3": "audio/mpeg", ".m4a": "audio/mp4", ".srt": "application/x-subrip",
}
PLAYABLE_EXT = {".mp4", ".m4v", ".webm"}
VIDEO_EXT = PLAYABLE_EXT | {".mkv", ".mov", ".avi", ".3gp", ".ts", ".wmv", ".flv"}
IMAGE_EXT = {".jpg", ".jpeg", ".png", ".gif", ".webp", ".heic", ".heif", ".dng", ".bmp"}

RESERVED_NAMES = {"CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$"} | \
    {"COM" + c for c in "0123456789¹²³"} | {"LPT" + c for c in "0123456789¹²³"}
INVALID_CHARS = set('<>:"/\\|?*')


class FatalError(Exception):
    """A startup problem with a friendly message for the user."""


class UploadAborted(Exception):
    """The phone stopped sending (cancelled, screen off, Wi-Fi drop)."""


class DiskFull(Exception):
    def __init__(self, remaining: int):
        super().__init__("disk full")
        self.remaining = remaining


class WriteError(Exception):
    def __init__(self, message: str, remaining: int):
        super().__init__(message)
        self.remaining = remaining


class TempCreateError(WriteError):
    """2.2 (M212): the upload's .part file could not be created - for a chosen folder that means 409 bad_destination."""


class HashMismatch(Exception):
    """2.2 (S2): the bytes that arrived don't match the sender's SHA-256 trailer; nothing was kept."""


class ZipAbort(Exception):
    """A file changed or vanished while being zipped."""


class ShortRead(Exception):
    """A file shrank while being sent."""


# =============================================================================================
# Small helpers
# =============================================================================================

def fmt_size(n: float) -> str:
    n = float(n)
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1000 or unit == "GB":
            if unit == "B":
                return "%d B" % n
            return "%.1f %s" % (n, unit)
        n /= 1000.0
    return "%.1f GB" % n


def fmt_speed(nbytes: int, seconds: float) -> str:
    if seconds <= 0.05 or nbytes < 256 * 1024:
        return ""
    return "%.1f MB/s" % (nbytes / seconds / 1e6)


def mid_trunc(s: str, width: int) -> str:
    if len(s) <= width:
        return s
    keep = width - 1
    head = (keep + 1) // 2
    return s[:head] + "…" + s[len(s) - (keep - head):]


def safe_ts(t: float) -> float:
    try:
        t = float(t)
    except (TypeError, ValueError):
        return 0.0
    return min(max(t, 0.0), 32503680000.0)


def parse_int(v: Optional[str]) -> Optional[int]:
    if v is None or v == "":
        return None
    try:
        return int(v)
    except (TypeError, ValueError):
        return None


def unlink_quiet(path: str) -> None:
    try:
        os.unlink(path)
    except OSError:
        pass


def utf16_len(s: str) -> int:
    return len(s.encode("utf-16-le")) // 2


def file_kind(name: str) -> str:
    ext = os.path.splitext(name)[1].lower()
    if ext in PLAYABLE_EXT:
        return "video_playable"
    if ext in VIDEO_EXT:
        return "video"
    if ext in IMAGE_EXT:
        return "image"
    if ext == ".apk":
        return "apk"
    if ext == ".pdf":
        return "pdf"
    if ext == ".txt":
        return "text"
    return "other"


def guess_type(name: str) -> str:
    ext = os.path.splitext(name)[1].lower()
    if ext in MIME_OVERRIDES:
        return MIME_OVERRIDES[ext]
    import mimetypes
    t = mimetypes.guess_type(name)[0]
    return t or "application/octet-stream"


def content_disposition(kind: str, name: str) -> str:
    ascii_name = "".join(c if 32 <= ord(c) < 127 and c not in '"\\' else "_" for c in name)
    return "%s; filename=\"%s\"; filename*=UTF-8''%s" % (kind, ascii_name, quote(name, safe=""))


def device_type(ua: str) -> str:
    ua = ua or ""
    if "AFT" in ua or "Silk" in ua:
        return "Fire TV"
    if "Android" in ua or "iPhone" in ua or "iPad" in ua:
        return "phone"
    return "browser"


_CONTROL_CHARS = re.compile("[\x00-\x1f\x7f-\x9f]")


def device_label(headers, ua: str) -> str:
    """The app's device name (X-Ferry-Device, percent-encoded UTF-8) [B10], else the User-Agent class."""
    raw = headers.get(DEVICE_HEADER) if headers is not None else None
    if raw:
        s = _CONTROL_CHARS.sub(" ", unquote(raw, errors="replace"))
        s = " ".join(s.split())[:DEVICE_NAME_MAX].strip()
        if s:
            return s
    return device_type(ua)


# =============================================================================================
# Console: the ONLY writer to stdout (a stuck console must never block a transfer)
# =============================================================================================

class Console:
    def __init__(self, ansi: bool = False, stream=None):
        self.ansi = ansi
        self.stream = stream if stream is not None else sys.stdout
        self.q: "queue.Queue[Optional[str]]" = queue.Queue()
        self._errors_seen: set = set()
        self.t = threading.Thread(target=self._run, name="ferry-console", daemon=True)
        self.t.start()

    def _run(self) -> None:
        while True:
            item = self.q.get()
            if item is None:
                break
            try:
                self.stream.write(item + "\n")
                self.stream.flush()
            except Exception:
                pass

    def print(self, text: str = "") -> None:
        for line in str(text).split("\n"):
            self.q.put(line)

    def log(self, area: str, verb: str, name: str = "", detail: str = "") -> None:
        ts = time.strftime("%H:%M:%S")
        line = "  [%s] %-14s%-10s%s" % (ts, area, verb, mid_trunc(name, 36))
        if detail:
            line += "  " + detail
        self.q.put(line.rstrip())

    def note(self, text: str) -> None:
        self.q.put("  [%s] %s" % (time.strftime("%H:%M:%S"), text))

    def error_once(self, text: str) -> None:
        if text not in self._errors_seen:
            self._errors_seen.add(text)
            self.note("error  " + text)

    def stop(self, timeout: float = 1.0) -> None:
        self.q.put(None)
        self.t.join(timeout)


class ConsoleFile:
    """2.2 (design §9.1): with pythonw there is no console (sys.stdout is None); the console lines go to
    logs/console.txt instead (rotated at 1 MB to console.1.txt, so the logs zip has them)."""
    MAX = 1 << 20

    def __init__(self, path: str):
        self.path = path
        self.f = None

    def write(self, text: str) -> int:
        try:
            if self.f is None:
                os.makedirs(os.path.dirname(self.path), exist_ok=True)
                self.f = open(self.path, "a", encoding="utf-8")
            self.f.write(text)
            if self.f.tell() > self.MAX:
                self.f.close()
                self.f = None
                os.replace(self.path, os.path.splitext(self.path)[0] + ".1.txt")
        except OSError:
            self.f = None
        return len(text)

    def flush(self) -> None:
        try:
            if self.f is not None:
                self.f.flush()
        except OSError:
            pass


# =============================================================================================
# Windows platform helpers (every function degrades silently; failure never stops Ferry)
# =============================================================================================

FOLDERID_DOWNLOADS = "{374DE290-123F-4565-9164-39C4925E467B}"
FOLDERID_DESKTOP = "{B4BFCC3A-DB2C-424C-B029-7FE99A87C641}"


def _get_windll(windll=None):
    if windll is not None:
        return windll
    import ctypes
    return ctypes.windll  # type: ignore[attr-defined]


def win_console_setup(windll=None) -> Dict[str, bool]:
    """Enable ANSI colours, turn OFF QuickEdit (a click would freeze output), set title."""
    result = {"ansi": False, "quickedit_off": False}
    try:
        import ctypes
        k = _get_windll(windll).kernel32
        try:
            k.GetStdHandle.restype = ctypes.c_void_p
        except Exception:
            pass
        mode = ctypes.c_uint32()
        hout = k.GetStdHandle(-11)
        if hout and k.GetConsoleMode(ctypes.c_void_p(hout), ctypes.byref(mode)):
            if k.SetConsoleMode(ctypes.c_void_p(hout), mode.value | 0x0004):
                result["ansi"] = True
        hin = k.GetStdHandle(-10)
        mode_in = ctypes.c_uint32()
        if hin and k.GetConsoleMode(ctypes.c_void_p(hin), ctypes.byref(mode_in)):
            new = (mode_in.value | 0x0080) & ~0x0040   # EXTENDED_FLAGS on, QUICK_EDIT off
            if k.SetConsoleMode(ctypes.c_void_p(hin), new):
                result["quickedit_off"] = True
        try:
            k.SetConsoleTitleW("Ferry")
        except Exception:
            pass
    except Exception:
        pass
    return result


def win_console_modes(windll=None) -> Optional[Tuple[int, int]]:
    try:
        import ctypes
        k = _get_windll(windll).kernel32
        k.GetStdHandle.restype = ctypes.c_void_p
        a, b = ctypes.c_uint32(), ctypes.c_uint32()
        hout, hin = k.GetStdHandle(-11), k.GetStdHandle(-10)
        if not (k.GetConsoleMode(ctypes.c_void_p(hout), ctypes.byref(a)) and
                k.GetConsoleMode(ctypes.c_void_p(hin), ctypes.byref(b))):
            return None
        return a.value, b.value
    except Exception:
        return None


def win_known_folder(guid: str, windll=None) -> Optional[str]:
    try:
        import ctypes
        import uuid

        class GUID(ctypes.Structure):
            _fields_ = [("data", ctypes.c_ubyte * 16)]

        g = GUID()
        ctypes.memmove(ctypes.byref(g), uuid.UUID(guid).bytes_le, 16)
        dll = _get_windll(windll)
        p = ctypes.c_wchar_p()
        hr = dll.shell32.SHGetKnownFolderPath(ctypes.byref(g), 0, None, ctypes.byref(p))
        if hr != 0:
            return None
        try:
            return p.value or None
        finally:
            dll.ole32.CoTaskMemFree(p)
    except Exception:
        return None


def win_message_box(text: str, windll=None, icon: int = 0x10) -> bool:
    """2.2 (design §9.1): a start-up problem when there is no console (pythonw)."""
    try:
        w = _get_windll(windll)
        w.user32.MessageBoxW(None, text, "Ferry", icon | 0x40000)    # MB_ICONERROR | MB_TOPMOST
        return True
    except Exception:
        return False


def win_no_error_boxes(windll=None) -> bool:
    """M221: SEM_FAILCRITICALERRORS | SEM_NOOPENFILEERRORBOX, so an empty drive never pops up a Windows box."""
    try:
        _get_windll(windll).kernel32.SetErrorMode(0x0001 | 0x8000)
        return True
    except Exception:
        return False


def win_keep_awake(on: bool, windll=None) -> bool:
    try:
        ES_CONTINUOUS, ES_SYSTEM_REQUIRED = 0x80000000, 0x00000001
        flags = ES_CONTINUOUS | ES_SYSTEM_REQUIRED if on else ES_CONTINUOUS
        return bool(_get_windll(windll).kernel32.SetThreadExecutionState(flags))
    except Exception:
        return False


def parse_network_category(out: str) -> Optional[str]:
    for line in (out or "").splitlines():
        s = line.strip()
        if s in ("Public", "Private", "DomainAuthenticated"):
            return s
    return None


def win_network_category(ip: str, run=subprocess.run) -> Optional[str]:
    try:
        ipaddress.ip_address(ip)  # validates; nothing else reaches the command line
        script = ("$i=(Get-NetIPAddress -IPAddress '%s' -ErrorAction Stop).InterfaceIndex; "
                  "(Get-NetConnectionProfile -InterfaceIndex $i -ErrorAction Stop).NetworkCategory" % ip)
        r = run(["powershell", "-NoProfile", "-NonInteractive", "-Command", script],
                capture_output=True, text=True, timeout=8,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        return parse_network_category(r.stdout)
    except Exception:
        return None


def open_folder(path: str) -> None:
    try:
        if IS_WIN:      # S4: explorer on a folder only, never the shell "open" verb (test_no_startfile.py)
            subprocess.Popen(["explorer.exe", os.path.normpath(path)])
        else:
            subprocess.Popen(["xdg-open", path], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except Exception:
        pass


def linux_user_dir(kind: str, home: Optional[str] = None, env=None) -> Optional[str]:
    """Read XDG_<KIND>_DIR from user-dirs.dirs (no subprocess)."""
    env = os.environ if env is None else env
    home = home or os.path.expanduser("~")
    cfg = env.get("XDG_CONFIG_HOME") or os.path.join(home, ".config")
    try:
        with open(os.path.join(cfg, "user-dirs.dirs"), encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                m = re.match(r'XDG_%s_DIR\s*=\s*"(.*)"\s*$' % kind, line)
                if m:
                    val = m.group(1).replace("$HOME", home)
                    if os.path.isabs(val) and os.path.normpath(val) != os.path.normpath(home):
                        return val
    except OSError:
        pass
    return None


def onedrive_roots(env=None) -> List[str]:
    env = os.environ if env is None else env
    roots = []
    for k in ("OneDrive", "OneDriveConsumer", "OneDriveCommercial"):
        v = env.get(k)
        if v:
            roots.append(os.path.normcase(os.path.normpath(v)))
    return roots


def is_under(path: str, root: str) -> bool:
    p = os.path.normcase(os.path.normpath(path))
    r = os.path.normcase(os.path.normpath(root))
    return p == r or p.startswith(r.rstrip("\\/") + os.sep)


# =============================================================================================
# Folders and persistent state
# =============================================================================================

@dataclass
class Config:
    port: int
    inbox: str
    outbox: str
    inbox_label: str
    outbox_label: str
    outbox_created: bool = False
    first_run: bool = False
    onedrive_outbox: bool = False
    no_open: bool = False


class State:
    def __init__(self, path: Optional[str] = None):
        self.path = path or data_path(STATE_NAME)
        self.data = {"last_ip": None, "first_run_done": False, "first_phone_seen": False,
                     "device_id": None, "device_id_machine": None}         # 2.3 (H248): names.device_id
        self.on_error: Callable[[str], None] = lambda text: None
        self._told = False

    @classmethod
    def load(cls, path: Optional[str] = None) -> "State":
        s = cls(path)
        path = s.path
        try:
            with open(path, encoding="utf-8") as f:
                d = json.load(f)
            if isinstance(d, dict):
                s.data.update({k: d[k] for k in s.data if k in d})
        except Exception:
            pass
        return s

    def save(self) -> bool:
        """True = safely stored. A failure is told once per start (``on_error``)."""
        try:
            tmp = self.path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(self.data, f)
                f.flush()
                os.fsync(f.fileno())
            os.replace(tmp, self.path)
            return True
        except Exception as e:
            if not self._told:
                self._told = True
                self.on_error("Ferry can't save %s (%s)" % (STATE_NAME, type(e).__name__))
            return False


def _label(base: str, leaf: str) -> str:
    return os.path.join(os.path.basename(os.path.normpath(base)) or base, leaf)


def folder_problem(p: str, write: bool) -> Optional[str]:
    """Why Ferry can't use folder ``p`` right now (made when missing; ``write``: a file can be saved), else None."""
    try:
        os.makedirs(p, exist_ok=True)
        if write:
            probe = os.path.join(p, ".ferry-probe-%d" % os.getpid())
            with open(probe, "wb") as f:
                f.write(b"x")
            os.unlink(probe)
    except OSError as e:
        return e.strerror or str(e)
    return None


def folders_from_config(args, conf: dict, problems: List[str]) -> None:
    """The settings file's inbox / outbox for this start. One that is missing now (a USB stick or second drive that
    isn't plugged in) must not stop Ferry: default folder + plain words; the setting itself stays (CS201)."""
    for which in ("inbox", "outbox"):
        want = conf.get(which)
        if getattr(args, which) or not want:
            continue
        why = folder_problem(want, which == "inbox")
        if why is None:
            setattr(args, which, want)
        else:
            problems.append("Ferry can't use %s right now (%s) - using the default folder. When it is back, restart "
                            "Ferry." % (want, why))


def resolve_folders(args, state: State, is_win: bool = IS_WIN, env=None,
                    known=win_known_folder, home: Optional[str] = None, make: bool = True) -> Config:
    """``make`` False (2.3 Ph60, from a pen drive): nothing is written now; the inbox is made with its first file."""
    env = os.environ if env is None else env
    home = home or os.path.expanduser("~")

    def base_for(win_guid: str, xdg: str, fallback: str) -> str:
        if is_win:
            return known(win_guid) or os.path.join(env.get("USERPROFILE") or home, fallback)
        return linux_user_dir(xdg, home, env) or os.path.join(home, fallback)

    if getattr(args, "inbox", None):
        inbox, inbox_label = os.path.abspath(args.inbox), os.path.abspath(args.inbox)
    else:
        b = base_for(FOLDERID_DOWNLOADS, "DOWNLOAD", "Downloads")
        inbox, inbox_label = os.path.join(b, "Phone"), _label(b, "Phone")
    if getattr(args, "outbox", None):
        outbox, outbox_label = os.path.abspath(args.outbox), os.path.abspath(args.outbox)
    else:
        b = base_for(FOLDERID_DESKTOP, "DESKTOP", "Desktop")
        outbox, outbox_label = os.path.join(b, "Ferry outbox"), _label(b, "Ferry outbox")

    if os.path.normcase(os.path.realpath(inbox)) == os.path.normcase(os.path.realpath(outbox)):
        raise FatalError("The inbox and outbox can't be the same folder (%s)." % inbox)

    outbox_existed = os.path.isdir(outbox)
    for p in (inbox, outbox) if make else ():
        try:
            os.makedirs(p, exist_ok=True)
        except OSError as e:
            raise FatalError("Can't use %s: %s." % (p, e.strerror or e))
    probe = os.path.join(inbox, ".ferry-probe-%d" % os.getpid())
    try:
        if make:
            with open(probe, "wb") as f:
                f.write(b"x")
            os.unlink(probe)
    except OSError as e:
        raise FatalError("Can't save files in %s: %s." % (inbox, e.strerror or e))

    onedrive = is_win and any(is_under(outbox, r) for r in onedrive_roots(env))
    cfg = Config(port=getattr(args, "port", DEFAULT_PORT) or DEFAULT_PORT,
                 inbox=inbox, outbox=outbox, inbox_label=inbox_label, outbox_label=outbox_label,
                 outbox_created=not outbox_existed,
                 first_run=(not state.data.get("first_run_done")) or not outbox_existed,
                 onedrive_outbox=onedrive, no_open=bool(getattr(args, "no_open", False)))
    return cfg


# =============================================================================================
# Network address detection
# =============================================================================================

def _is_lan(a: str) -> bool:
    try:
        ip = ipaddress.ip_address(a)
    except ValueError:
        return False
    return ip.version == 4 and ip.is_private and not ip.is_loopback and not ip.is_link_local


def rank_addresses(candidates, default_route: Optional[str]) -> List[str]:
    lan = sorted({a for a in candidates if _is_lan(a)})

    def key(a: str):
        if a.startswith("192.168."):
            cls = 0
        elif a.startswith("10."):
            cls = 1
        elif ipaddress.ip_address(a) in ipaddress.ip_network("172.16.0.0/12"):
            cls = 2
        else:
            cls = 3
        return (0 if a == default_route else 1, cls, a)

    return sorted(lan, key=key)


def default_route_ip() -> Optional[str]:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))   # UDP connect sends nothing; it just picks a route
        return s.getsockname()[0]
    except OSError:
        return None
    finally:
        s.close()


def detect_addresses() -> Tuple[Optional[str], List[str]]:
    cands = set()
    dr = default_route_ip()
    if dr:
        cands.add(dr)
    try:
        for ai in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            cands.add(ai[4][0])
    except OSError:
        pass
    ranked = rank_addresses(cands, dr)
    if not ranked:
        return None, []
    return ranked[0], ranked[1:]


# =============================================================================================
# QR code
# =============================================================================================

def qr_matrix(text: str) -> Optional[List[List[bool]]]:
    if qrcodegen is None:
        return None
    try:
        q = qrcodegen.QrCode.encode_text(text, qrcodegen.QrCode.Ecc.LOW)
        n = q.get_size()
        return [[q.get_module(x, y) for x in range(n)] for y in range(n)]
    except Exception:
        return None


def qr_console_lines(url: str, ansi: bool, indent: str = "      ") -> List[str]:
    m = qr_matrix(url)  # exact URL: phone cameras only treat lower-case "http://" as a link
    if m is None:
        return []
    border = 2
    size = len(m) + 2 * border

    def dark(x: int, y: int) -> bool:
        x -= border
        y -= border
        return 0 <= y < len(m) and 0 <= x < len(m) and m[y][x]

    glyph = {(True, True): "█", (True, False): "▀", (False, True): "▄", (False, False): " "}
    lines = []
    for y in range(0, size, 2):
        row = []
        for x in range(size):
            top, bot = dark(x, y), (dark(x, y + 1) if y + 1 < size else False)
            if not ansi:  # unknown colours: assume light text on dark, draw the light modules
                top, bot = not top, (not bot) if y + 1 < size else False
            row.append(glyph[(top, bot)])
        line = "".join(row)
        if ansi:
            line = "\x1b[30;107m" + line + "\x1b[0m"
        lines.append(indent + line)
    return lines


# =============================================================================================
# File names (uploads)
# =============================================================================================

def split_ext(name: str) -> Tuple[str, str]:
    stem, dot, ext = name.rpartition(".")
    if not dot or not stem or len(ext) > 20 or not ext:
        return name, ""
    return stem, "." + ext


def _fit_bytes(stem: str, ext: str, limit: int) -> str:
    room = limit - len(ext.encode("utf-8"))
    b = stem.encode("utf-8")
    if len(b) > room:
        stem = b[:max(room, 1)].decode("utf-8", "ignore")
    return stem


def sanitize_name(raw: str, dest_dir: str = "", is_win: bool = IS_WIN) -> str:
    s = unicodedata.normalize("NFC", raw or "")
    s = re.split(r"[\\/]", s)[-1]
    s = "".join("_" if (unicodedata.category(ch) in ("Cc", "Cf") or ch in INVALID_CHARS) else ch
                for ch in s)
    # Windows drops trailing spaces and dots; a leading dot is part of the original name (".nomedia") and is
    # kept (audit S4). A name made only of dots and spaces has nothing left.
    s = s.strip(" ").rstrip(" .") or "file"
    if s.lower().startswith(TEMP_PREFIX):     # never a name that the start-up temp cleanup could match
        s = "_" + s
    stem, ext = split_ext(s)
    stem = _fit_bytes(stem, ext, MAX_NAME_BYTES).rstrip(" .") or "file"
    if is_win and dest_dir:
        over = utf16_len(dest_dir) + 1 + utf16_len(stem + ext) + 8 - WIN_MAX_PATH  # 8: " (NNNN)"
        while over > 0 and len(stem) > 1:
            over -= utf16_len(stem[-1])
            stem = stem[:-1]
        stem = stem.rstrip(" .") or "f"
    s = stem + ext
    if s.split(".")[0].rstrip(" ").upper() in RESERVED_NAMES:
        s = "_" + s
    return s


def family_rx(name: str, is_win: bool):
    """`name`, `name (1)`, `name (2)`… (same stem and extension). The ONE rule for "same family"."""
    stem, ext = split_ext(name)
    flags = re.IGNORECASE if is_win else 0
    return re.compile(r"^%s(?: \((\d+)\))?%s$" % (re.escape(stem), re.escape(ext)), flags)


RX_NUMBERED_STEM = re.compile(r"^(.*) \(\d+\)$", re.DOTALL)


def coarse_key(name: str, is_win: bool) -> str:
    """Index key that only NARROWS the candidates; family_rx decides [PB3]. Must be a superset of
    re.IGNORECASE: non-ASCII characters and the ASCII letters with non-ASCII case partners (i: İ ı,
    k: Kelvin sign, s: ſ) all become one placeholder."""
    if not is_win:
        return name
    return "".join("\0" if (ord(c) > 127 or c in "iksIKS") else c.lower() for c in name)


def family_keys(fname: str, is_win: bool) -> List[str]:
    """Keys under which an inbox file is indexed: its own name and, if numbered, its base name."""
    keys = [coarse_key(fname, is_win)]
    stem, ext = split_ext(fname)
    for s, e in ((stem, ext), (fname, "")):
        m = RX_NUMBERED_STEM.match(s)
        if m:
            k = coarse_key(m.group(1) + e, is_win)
            if k not in keys:
                keys.append(k)
    return keys


def numbered(name: str, n: int) -> str:
    if n == 0:
        return name
    stem, ext = split_ext(name)
    return "%s (%d)%s" % (stem, n, ext)


# =============================================================================================
# Inbox: receiving files from the phone
# =============================================================================================

def _read_umask() -> int:
    if IS_WIN:
        return 0
    old = os.umask(0)
    os.umask(old)
    return old


WIN_RENAME_DELAYS = (0.2, 0.3, 0.5, 1.0, 2.0, 4.0)   # about 8 s in total


class Inbox:
    def __init__(self, path: str, log: Optional[Callable] = None, is_win: bool = IS_WIN,
                 umask: Optional[int] = None, free_override: Optional[int] = None,
                 before_temp: Optional[Callable[[str], None]] = None, recreate: bool = True):
        self.path = path
        self.before_temp = before_temp              # 2.2 (CP229): a chosen folder is listed before its first .part
        self.recreate = recreate                    # only the Ferry inbox is re-created when it went missing
        self.free_override = free_override          # hidden --test-free-bytes [B11]
        self.log = log or (lambda *a, **k: None)
        self.is_win = is_win
        self.umask = _read_umask() if umask is None else umask
        self.lock = threading.Lock()
        self._hashes: Dict[Tuple[str, int, int], str] = {}
        self._hlock = threading.Lock()
        self.flip_hash = 0                          # CI-only --test-flip-hash=<n> (CP223/CP237): next n trailers "mismatch"
        self.flip_down = 0                          # the same flag, Ph27a: next n fs/hash answers are a wrong digest

    # -- housekeeping --------------------------------------------------------------------
    def cleanup_temps(self) -> int:
        n = 0
        try:
            with os.scandir(self.path) as it:
                for e in it:
                    if e.name.startswith(TEMP_PREFIX) and e.name.endswith(TEMP_SUFFIX):
                        try:
                            if not e.is_file(follow_symlinks=False):
                                continue
                            os.unlink(e.path)
                            n += 1
                        except OSError:
                            pass
        except OSError:
            pass
        return n

    # -- duplicate helpers -----------------------------------------------------------------
    def free_bytes(self) -> Optional[int]:
        if self.free_override is not None:
            return self.free_override
        try:
            return shutil.disk_usage(self.path if os.path.isdir(self.path) else os.path.dirname(self.path)).free
        except OSError:
            return None

    def family(self, name: str) -> List[Tuple[str, str, os.stat_result]]:
        rx = family_rx(name, self.is_win)
        out = []
        try:
            with os.scandir(self.path) as it:
                for e in it:
                    if rx.match(e.name):
                        try:
                            if e.is_file(follow_symlinks=False):
                                out.append((e.name, e.path, e.stat(follow_symlinks=False)))
                        except OSError:
                            pass
        except OSError:
            pass
        return out

    def file_hash(self, path: str) -> Optional[str]:
        try:
            st = os.stat(path)
        except OSError:
            return None
        key = (path, st.st_size, st.st_mtime_ns)
        with self._hlock:
            if key in self._hashes:
                return self._hashes[key]
        h = hashlib.sha256()
        try:
            with open(path, "rb") as f:
                while True:
                    b = f.read(CHUNK)
                    if not b:
                        break
                    h.update(b)
        except OSError:
            return None
        d = h.hexdigest()
        with self._hlock:
            self._hashes[key] = d
        return d

    def _seed_hash(self, path: str, digest: str) -> None:
        try:
            st = os.stat(path)
            with self._hlock:
                self._hashes[(path, st.st_size, st.st_mtime_ns)] = digest
        except OSError:
            pass

    # -- pre-flight --------------------------------------------------------------------------
    def precheck(self, raw_name: str, size: Optional[int], mtime_ms: Optional[int]) -> dict:
        size = max(size or 0, 0)
        name = sanitize_name(raw_name, self.path, self.is_win)
        if mtime_ms is not None:      # a resend is "already on PC" even when the disk is full [H30] (audit S2)
            for fname, _p, st in self.family(name):
                if st.st_size == size and abs(st.st_mtime - mtime_ms / 1000.0) <= 2.0:
                    return {"ok": True, "duplicate": fname, "name": name}
        free = self.free_bytes()
        if free is not None and free < size + DISK_MARGIN:
            return {"ok": False, "reason": "disk_full", "free_bytes": free}
        return {"ok": True, "name": name}

    def check_batch(self, files: List[Tuple[str, int, Optional[int]]]) -> dict:
        """Duplicate check for many files: ONE folder scan and ONE free-space call [B4]. Same answers as
        precheck() per file; never refuses for space (the app decides) [B3]."""
        index: Dict[str, List[os.DirEntry]] = {}
        try:
            with os.scandir(self.path) as it:
                for e in it:
                    for k in family_keys(e.name, self.is_win):
                        index.setdefault(k, []).append(e)
        except OSError:
            pass
        free = self.free_bytes()
        results, needed = [], 0
        for raw, size, mtime_ms in files:
            dup = None
            if mtime_ms is not None:
                name = sanitize_name(raw, self.path, self.is_win)
                cands = index.get(coarse_key(name, self.is_win))
                if cands:
                    rx = family_rx(name, self.is_win)
                    for e in cands:
                        if not rx.match(e.name):
                            continue
                        try:
                            if not e.is_file(follow_symlinks=False):
                                continue
                            st = e.stat(follow_symlinks=False)
                        except OSError:
                            continue
                        if st.st_size == size and abs(st.st_mtime - mtime_ms / 1000.0) <= 2.0:
                            dup = e.name
                            break
            if dup is None:
                needed += size
            results.append({"duplicate": dup})
        return {"ok": True, "results": results, "needed_bytes": needed,
                "free_bytes": None if free is None else max(0, free - DISK_MARGIN)}

    def _take_flip(self) -> bool:
        """CI only (--test-flip-hash): answer the next ``flip_hash`` trailer uploads as a mismatch (Ph21c IntegrityTest)."""
        with self.lock:
            if self.flip_hash <= 0:
                return False
            self.flip_hash -= 1
            return True

    def take_flip_down(self) -> bool:
        """CI only (--test-flip-hash, Ph27a SaveToPhoneTest): answer the next ``flip_down`` fs/hash asks with a wrong
        digest, so the phone sees a download that is not intact (S2: deleted, fetched once more, then refused)."""
        with self.lock:
            if self.flip_down <= 0:
                return False
            self.flip_down -= 1
            return True

    # -- receive -----------------------------------------------------------------------------
    def receive(self, rfile, length: int, raw_name: str, mtime_ms: Optional[int], trailer: bool = False,
                expected: Optional[Callable[[], str]] = None) -> dict:
        """Save ``length`` body bytes. ``trailer`` (2.2, S2/M209): the body is the file followed by its 64-hex
        SHA-256; the hash decides BEFORE the duplicate check and before anything is placed or renamed. ``expected``
        (2.3, a file fetched from another device): called when all bytes are there, gives that hash; what it raises ends
        the call with nothing kept."""
        name = sanitize_name(raw_name, self.path, self.is_win)
        tail = b""
        if trailer:
            length -= TRAILER_LEN
        try:
            if self.recreate and not os.path.isdir(self.path):   # moved or deleted while Ferry was running
                os.makedirs(self.path, exist_ok=True)
                self.log("inbox", "", "", "Inbox folder was missing - recreated")
            if self.before_temp is not None:
                self.before_temp(self.path)
            fd, tmp = tempfile.mkstemp(prefix=TEMP_PREFIX, suffix=TEMP_SUFFIX, dir=self.path)
        except OSError as e:                         # nothing read yet: the caller drains the body
            raise TempCreateError(e.strerror or str(e), length) from e
        h = hashlib.sha256()
        f = os.fdopen(fd, "wb", buffering=0)
        try:
            remaining = length
            while remaining > 0:
                try:
                    buf = rfile.read(min(CHUNK, remaining))
                except (socket.timeout, OSError) as e:
                    raise UploadAborted("connection lost") from e
                if not buf:
                    raise UploadAborted("connection lost")
                try:
                    view = memoryview(buf)
                    while view:
                        n = f.write(view)
                        view = view[n:]
                except OSError as e:
                    left = remaining - len(buf)
                    if e.errno in (errno.ENOSPC, getattr(errno, "EDQUOT", -1)):
                        raise DiskFull(left) from e
                    raise WriteError(e.strerror or str(e), left) from e
                h.update(buf)
                remaining -= len(buf)
            if trailer:
                while len(tail) < TRAILER_LEN:
                    try:
                        b = rfile.read(TRAILER_LEN - len(tail))
                    except (socket.timeout, OSError) as e:
                        raise UploadAborted("connection lost") from e
                    if not b:
                        raise UploadAborted("connection lost")
                    tail += b
                if tail.decode("ascii", "replace").lower() != h.hexdigest() or self._take_flip():
                    raise HashMismatch()
            if expected is not None and expected() != h.hexdigest():
                raise HashMismatch()
            try:
                os.fsync(f.fileno())                 # on disk before we report "saved"
            except OSError as e:
                if e.errno in (errno.ENOSPC, getattr(errno, "EDQUOT", -1)):
                    raise DiskFull(0) from e
                if e.errno == errno.EIO:
                    raise WriteError(e.strerror or str(e), 0) from e
                # other errors: this file system can't fsync - carry on as before
            f.close()
        except BaseException:
            try:
                f.close()
            except Exception:
                pass
            unlink_quiet(tmp)
            raise
        try:
            if not self.is_win:
                try:
                    os.chmod(tmp, 0o666 & ~self.umask)
                except OSError:
                    pass
            if mtime_ms is not None:
                t = mtime_ms / 1000.0
                if 631152000 <= t <= time.time() + 86400:   # 1990-01-01 .. tomorrow
                    try:
                        os.utime(tmp, (time.time(), t))
                    except OSError:
                        pass
            digest = h.hexdigest()
            for _n, p, st in self.family(name):      # hash candidates OUTSIDE the lock
                if st.st_size == length:
                    self.file_hash(p)
            with self.lock:
                for fname, p, st in self.family(name):
                    if st.st_size == length and self.file_hash(p) == digest:
                        unlink_quiet(tmp)
                        return {"result": "skipped", "saved_as": fname, "bytes": length}
                final = self._place(tmp, name)
                self._seed_hash(os.path.join(self.path, final), digest)
            return {"result": "saved" if final == name else "renamed", "saved_as": final, "bytes": length}
        except OSError as e:                         # body fully read: reply with a clear message
            unlink_quiet(tmp)
            raise WriteError(e.strerror or str(e), 0) from e
        except BaseException:
            unlink_quiet(tmp)
            raise

    def _place(self, tmp: str, name: str) -> str:
        """Move tmp to the first free name; never overwrite an existing file."""
        for n in range(0, 10000):
            cand = numbered(name, n)
            dst = os.path.join(self.path, cand)
            if os.path.lexists(dst):
                continue
            if self.is_win:
                placed = False
                for delay in WIN_RENAME_DELAYS + (None,):
                    try:
                        os.rename(tmp, dst)          # fails if dst exists (Windows)
                        placed = True
                        break
                    except FileExistsError:
                        break
                    except PermissionError as e:     # antivirus / indexer holding the file
                        if delay is None:
                            raise WriteError("another program (antivirus?) is still using it - "
                                             "send it again in a moment", 0) from e
                        time.sleep(delay)
                if placed:
                    return cand
                continue
            try:
                os.link(tmp, dst)                    # atomic, fails if dst exists
            except FileExistsError:
                continue
            except OSError as e:
                if e.errno in (errno.EPERM, errno.ENOTSUP, getattr(errno, "EOPNOTSUPP", -1),
                               errno.EXDEV, errno.EMLINK, getattr(errno, "ENOSYS", -1), errno.EACCES):
                    if os.path.lexists(dst):
                        continue
                    os.rename(tmp, dst)              # no hard links here (e.g. exFAT)
                    return cand
                raise
            unlink_quiet(tmp)
            return cand
        raise OSError("too many files named %s" % name)


# =============================================================================================
# Outbox: offering PC files to the phone / Fire TV
# =============================================================================================

@dataclass
class OutFile:
    id: int
    name: str
    path: str
    size: int
    mtime_ns: int
    kind: str

    def to_json(self) -> dict:
        return {"id": self.id, "name": self.name, "size": self.size,
                "mtime": self.mtime_ns // 1000000, "kind": self.kind,
                "url": "/api/v1/outbox/%d/%s" % (self.id, quote(self.name, safe=""))}


def _arrival_time(st: os.stat_result, is_win: bool) -> float:
    if is_win:
        return getattr(st, "st_birthtime", None) or st.st_ctime
    return st.st_mtime


class Outbox:
    def __init__(self, path: str, log: Optional[Callable] = None, is_win: bool = IS_WIN,
                 clock: Callable[[], float] = time.monotonic, url_base: Callable[[], str] = lambda: "",
                 readable: Optional[Callable[[str], bool]] = None):
        self.path = path
        self.log = log or (lambda *a, **k: None)
        self.is_win = is_win
        self.clock = clock
        self.url_base = url_base
        self._readable = readable or self._default_readable
        self.lock = threading.Lock()
        self.ready: Dict[str, OutFile] = {}
        self.by_id: Dict[int, OutFile] = {}
        self.pending: Dict[str, Tuple[tuple, float]] = {}
        self.next_id = 1
        self.folders: set = set()
        self._noted: set = set()
        self._last_error: Optional[str] = None
        self._stop = threading.Event()

    def _default_readable(self, path: str) -> bool:
        if not self.is_win:
            return True
        try:
            with open(path, "rb"):
                return True
        except OSError:
            return False

    def _classify(self, name: str, st: os.stat_result, is_dir: bool, is_link: bool) -> Optional[str]:
        low = name.lower()
        attrs = getattr(st, "st_file_attributes", 0)
        if is_link:
            return "link"
        if name.startswith(".") or attrs & (FILE_ATTRIBUTE_HIDDEN | FILE_ATTRIBUTE_SYSTEM):
            return "hidden"
        if is_dir:
            return "folder"
        if low in IGNORE_NAMES or low.startswith("~$") or low.endswith(IGNORE_SUFFIXES):
            return "temp"
        if low.endswith(SHORTCUT_SUFFIXES):
            return "shortcut"
        try:
            name.encode("utf-8")
        except UnicodeEncodeError:                   # undecodable name: can't be sent as JSON or in a URL
            return "badname"
        if attrs & (FILE_ATTRIBUTE_OFFLINE | FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS):
            return "placeholder"
        return None

    def _scan(self) -> Dict[str, Tuple[int, int, float]]:
        files: Dict[str, Tuple[int, int, float]] = {}
        folders = set()
        with os.scandir(self.path) as it:
            for e in it:
                try:
                    is_link = e.is_symlink()
                    st = e.stat(follow_symlinks=False)
                    is_dir = e.is_dir(follow_symlinks=False)
                except OSError:
                    continue
                why = self._classify(e.name, st, is_dir, is_link)
                if why is None:
                    files[e.name] = (st.st_size, st.st_mtime_ns, _arrival_time(st, self.is_win))
                elif why == "folder":
                    folders.add(e.name)
                    self._note_once(("folder", e.name), "outbox", "-", e.name,
                                    "is a folder - folders aren't sent; put files in directly or zip it")
                elif why == "shortcut":
                    self._note_once(("shortcut", e.name), "outbox", "-", e.name,
                                    "is a shortcut - copy the real file in instead")
                elif why == "badname":
                    self._note_once(("badname", e.name), "outbox", "-", e.name.encode("utf-8", "replace").decode("utf-8"),
                                    "has an unusual name - rename it to send it")
                elif why == "placeholder":
                    self._note_once(("ph", e.name), "outbox", "-", e.name,
                                    "is online-only (OneDrive) - right-click > Always keep on this device")
        self.folders = folders
        return files

    def _note_once(self, key, *args) -> None:
        if key not in self._noted:
            self._noted.add(key)
            self.log(*args)

    def _add(self, name: str, sig: Tuple[int, int, float], quiet: bool = False) -> OutFile:
        of = OutFile(self.next_id, name, os.path.join(self.path, name), sig[0], sig[1], file_kind(name))
        self.next_id += 1
        self.ready[name] = of
        self.by_id[of.id] = of
        if not quiet:
            self.log("outbox", "+ #%d" % of.id, name, fmt_size(of.size))
        return of

    def start_scan(self) -> None:
        """Initial scan: files already present are offered at once, numbered in arrival order."""
        try:
            files = self._scan()
        except OSError:
            files = {}
        with self.lock:
            for name in sorted(files, key=lambda n: (files[n][2], n)):
                self._add(name, files[name], quiet=True)

    def poll(self, now: Optional[float] = None) -> None:
        now = self.clock() if now is None else now
        try:
            files = self._scan()
        except FileNotFoundError:
            try:
                os.makedirs(self.path, exist_ok=True)
                self.log("outbox", "", "", "Outbox folder was missing - recreated")
            except OSError:
                pass
            files = {}
        with self.lock:
            for name in list(self.ready):
                of = self.ready[name]
                sig = files.get(name)
                if sig is None or (sig[0], sig[1]) != (of.size, of.mtime_ns):
                    del self.ready[name]
                    del self.by_id[of.id]
                    if sig is None:
                        self.log("outbox", "-", name, "removed")
            for name in sorted(files, key=lambda n: (files[n][2], n)):   # arrival order, then name
                sig = files[name]
                if name in self.ready:
                    continue
                p = self.pending.get(name)
                s2 = (sig[0], sig[1])
                if p is None or p[0] != s2:
                    self.pending[name] = (s2, now)
                    continue
                if now - p[1] >= STABLE_SECONDS and self._readable(os.path.join(self.path, name)):
                    del self.pending[name]
                    self._add(name, sig)
            for name in list(self.pending):
                if name not in files:
                    del self.pending[name]

    def run(self) -> None:
        while not self._stop.wait(WATCH_INTERVAL):
            self.poll_safe()

    def poll_safe(self) -> None:
        try:
            self.poll()
            self._last_error = None
        except Exception as e:  # never let the watcher die; say it once, not every second
            msg = "%s: %s" % (type(e).__name__, e)
            if msg != self._last_error:
                self._last_error = msg
                self.log("outbox", "error", "", msg)

    def start(self) -> None:
        self.start_scan()
        threading.Thread(target=self.run, name="ferry-outbox", daemon=True).start()

    def stop(self) -> None:
        self._stop.set()

    def snapshot(self) -> List[OutFile]:
        with self.lock:
            return sorted(self.by_id.values(), key=lambda o: -o.id)

    def get(self, id_: int) -> Optional[OutFile]:
        with self.lock:
            return self.by_id.get(id_)

    def newest(self) -> Optional[OutFile]:
        with self.lock:
            return self.by_id[max(self.by_id)] if self.by_id else None

    def contains(self, path: str) -> bool:
        root = os.path.normcase(os.path.realpath(self.path))
        p = os.path.normcase(os.path.realpath(path))
        return p.startswith(root.rstrip("\\/") + os.sep) and os.path.isfile(path) and not os.path.islink(path)


# =============================================================================================
# Zip (streamed, uncompressed, exact length known in advance)
# =============================================================================================

class GuardedWriter:
    """Write-only wrapper (no tell/seek keeps zipfile in streaming mode). After an abort it
    silently swallows writes, so ZipFile.close()/__del__ can never finish a broken archive."""

    def __init__(self, raw):
        self.raw, self.n, self.aborted = raw, 0, False

    def write(self, b) -> int:
        if self.aborted:
            return len(b)
        self.raw.write(b)
        self.n += len(b)
        return len(b)

    def flush(self) -> None:
        if not self.aborted:
            try:
                self.raw.flush()
            except Exception:
                pass


class CountingSink:
    def __init__(self):
        self.n, self.aborted = 0, False

    def write(self, b) -> int:
        self.n += len(b)
        return len(b)

    def flush(self) -> None:
        pass


class CollectSink(CountingSink):
    def __init__(self):
        super().__init__()
        self.parts: List[bytes] = []

    def write(self, b) -> int:
        self.parts.append(bytes(b))
        return super().write(b)

    def getvalue(self) -> bytes:
        return b"".join(self.parts)


def make_zinfo(of: OutFile) -> zipfile.ZipInfo:
    t = time.localtime(safe_ts(of.mtime_ns / 1e9))
    if t.tm_year < 1980:
        dt = (1980, 1, 1, 0, 0, 0)
    elif t.tm_year > 2107:
        dt = (2107, 12, 31, 23, 59, 58)
    else:
        dt = tuple(t[:6])
    zi = zipfile.ZipInfo(of.name, dt)
    zi.compress_type = zipfile.ZIP_STORED
    zi.file_size = of.size
    zi.external_attr = 0o644 << 16
    return zi


def zip_pairs(files: List[OutFile]):
    return [(of, make_zinfo(of)) for of in files]     # fresh ZipInfo objects every call


def file_source(of: OutFile):
    with open(of.path, "rb") as f:
        if os.fstat(f.fileno()).st_size != of.size:
            raise ZipAbort("%s changed" % of.name)
        left = of.size
        while left > 0:
            b = f.read(min(CHUNK, left))
            if not b:
                raise ZipAbort("%s shrank" % of.name)
            left -= len(b)
            yield b


_ZEROS = bytes(CHUNK)


def zero_source(of: OutFile):
    left = of.size
    while left > 0:
        k = min(CHUNK, left)
        yield _ZEROS if k == CHUNK else memoryview(_ZEROS)[:k]
        left -= k


def _can_fake(zf, w) -> bool:
    return hasattr(w, "_file_size") and hasattr(w, "_compress_size") and hasattr(zf.fp, "offset")


def zip_write(out, pairs, source, dry: bool = False) -> None:
    zf = zipfile.ZipFile(out, "w", zipfile.ZIP_STORED, strict_timestamps=False)
    try:
        for of, zi in pairs:
            w = zf.open(zi, "w")             # no `with`: on error w.close() must not run
            if dry and _can_fake(zf, w):
                w._file_size = w._compress_size = of.size   # skip the data bytes entirely
                zf.fp.offset += of.size
                out.n += of.size
            else:
                for chunk in (zero_source(of) if dry else source(of)):
                    w.write(chunk)
            w.close()
        zf.close()
    except BaseException:
        out.aborted = True
        raise


_zip_len_cache: Dict[tuple, int] = {}
_zip_len_lock = threading.Lock()


def zip_length(files: List[OutFile]) -> int:
    key = tuple((o.name, o.size, o.mtime_ns) for o in files)
    with _zip_len_lock:
        if key in _zip_len_cache:
            return _zip_len_cache[key]
    sink = CountingSink()
    zip_write(sink, zip_pairs(files), zero_source, dry=True)
    with _zip_len_lock:
        if len(_zip_len_cache) > 32:
            _zip_len_cache.clear()
        _zip_len_cache[key] = sink.n
    return sink.n


# =============================================================================================
# Transfers: keep-PC-awake, first-connection messages, "no phone yet" watchdog
# =============================================================================================

class TransferTracker:
    def __init__(self, log_note: Callable[[str], None], is_win: bool = IS_WIN):
        self.note = log_note
        self.is_win = is_win
        self.active = 0
        self.lock = threading.Lock()
        self.changed = threading.Event()
        self.clients: set = set()
        self.last_seen: Dict[str, Tuple[str, float]] = {}     # 2.2 window Status: ip -> (label, time)
        self.any_client = False
        self.played: set = set()
        if is_win:
            threading.Thread(target=self._awake_loop, name="ferry-awake", daemon=True).start()

    on_change: Optional[Callable[[int], None]] = None      # 2.2: the tray tooltip

    def begin(self) -> None:
        with self.lock:
            self.active += 1
            n = self.active
        self.changed.set()
        self._notify(n)

    def end(self) -> None:
        with self.lock:
            self.active = max(0, self.active - 1)
            n = self.active
        self.changed.set()
        self._notify(n)

    def _notify(self, n: int) -> None:
        cb = self.on_change
        if cb is not None:
            try:
                cb(n)
            except Exception:
                pass

    def _awake_loop(self) -> None:
        on = False
        while True:
            self.changed.wait()
            self.changed.clear()
            with self.lock:
                want = self.active > 0
            if want != on:
                win_keep_awake(want)
                on = want

    def seen_client(self, ip: str, label: str) -> None:
        with self.lock:
            self.last_seen[ip] = (label or "browser", time.time())
            if len(self.last_seen) > 64:
                del self.last_seen[min(self.last_seen, key=lambda k: self.last_seen[k][1])]
            if ip in self.clients:
                return
            self.clients.add(ip)
            self.any_client = True
        label = label or "browser"
        self.note("%s connected (%s)" % (label[0].upper() + label[1:], ip))

    def last_seen_copy(self) -> Dict[str, Tuple[str, float]]:
        with self.lock:
            return dict(self.last_seen)

    def first_play(self, key) -> bool:
        with self.lock:
            if key in self.played:
                return False
            self.played.add(key)
            return True


# =============================================================================================
# EXIF GPS check (test helper)
# =============================================================================================

def exif_gps_status(data: bytes) -> str:
    """'present', 'zeroed', 'none', or 'unknown' for the first bytes of a JPEG."""
    try:
        if data[:2] != b"\xff\xd8":
            return "unknown"
        i = 2
        while i + 4 <= len(data):
            if data[i] != 0xFF:
                return "none"
            marker = data[i + 1]
            if marker in (0xD9, 0xDA):
                return "none"
            seglen = int.from_bytes(data[i + 2:i + 4], "big")
            seg = data[i + 4:i + 2 + seglen]
            if marker == 0xE1 and seg[:6] == b"Exif\x00\x00":
                return _tiff_gps(seg[6:])
            i += 2 + seglen
        return "unknown"
    except Exception:
        return "unknown"


def _tiff_gps(t: bytes) -> str:
    bo = "little" if t[:2] == b"II" else "big"

    def u16(o): return int.from_bytes(t[o:o + 2], bo)

    def u32(o): return int.from_bytes(t[o:o + 4], bo)

    ifd = u32(4)
    for k in range(u16(ifd)):
        e = ifd + 2 + 12 * k
        if u16(e) == 0x8825:
            g = u32(e + 8)
            if g <= 0 or g + 2 > len(t):
                return "unknown"
            for j in range(u16(g)):
                ge = g + 2 + 12 * j
                if u16(ge) in (2, 4):  # latitude / longitude
                    off = u32(ge + 8)
                    nums = [u32(off + 8 * r) for r in range(3)]
                    return "present" if any(nums) else "zeroed"
            return "zeroed"
    return "none"


# =============================================================================================
# 2.1 EXIF probe (L5, M12): date taken + GPS of a JPEG from its first 128 KB, bounds-checked
# =============================================================================================

RX_EXIF_DATE = re.compile(r"^(\d{4}):(\d{2}):(\d{2}) (\d{2}):(\d{2}):(\d{2})$")
_GPS_WORD = {"present": "yes", "none": "no", "zeroed": "zeroed", "unknown": "unknown"}


def exif_summary(data: bytes) -> dict:
    """{"taken": "YYYY-MM-DD HH:MM:SS" or None, "gps": "yes"|"no"|"zeroed"|"unknown"} for a JPEG's first bytes.
    Never raises; anything unexpected gives taken None / gps "unknown"."""
    out = {"taken": None, "gps": "unknown"}
    try:
        if data[:2] != b"\xff\xd8":
            return out
        i = 2
        while i + 4 <= len(data):
            if data[i] != 0xFF:
                out["gps"] = "no"
                return out
            marker = data[i + 1]
            if marker in (0xD9, 0xDA):
                out["gps"] = "no"
                return out
            seglen = int.from_bytes(data[i + 2:i + 4], "big")
            if seglen < 2:
                return out
            seg = data[i + 4:i + 2 + seglen]
            if marker == 0xE1 and seg[:6] == b"Exif\x00\x00":
                return _tiff_summary(seg[6:])
            i += 2 + seglen
        return out
    except Exception:
        return out


def _tiff_summary(t: bytes) -> dict:
    out = {"taken": None, "gps": "unknown"}
    if t[:4] not in (b"II*\x00", b"MM\x00*"):
        return out
    bo = "little" if t[:2] == b"II" else "big"
    n = len(t)

    def u16(o: int) -> int:
        if o < 0 or o + 2 > n:
            raise ValueError("out of range")
        return int.from_bytes(t[o:o + 2], bo)

    def u32(o: int) -> int:
        if o < 0 or o + 4 > n:
            raise ValueError("out of range")
        return int.from_bytes(t[o:o + 4], bo)

    def entries(ifd: int) -> Dict[int, int]:
        """tag -> entry offset of one IFD."""
        res = {}
        count = u16(ifd)
        if count > 1000:
            raise ValueError("too many entries")
        for k in range(count):
            e = ifd + 2 + 12 * k
            res[u16(e)] = e
        return res

    def ascii_value(e: int) -> Optional[str]:
        if u16(e + 2) != 2:
            return None
        cnt = u32(e + 4)
        off = e + 8 if cnt <= 4 else u32(e + 8)
        if cnt > 64 or off + cnt > n:
            return None
        raw = t[off:off + cnt].split(b"\x00", 1)[0].decode("ascii", "replace").strip()
        m = RX_EXIF_DATE.match(raw)
        if not m or m.group(1) == "0000":
            return None
        return "%s-%s-%s %s:%s:%s" % m.groups()

    try:
        ifd0 = entries(u32(4))
    except ValueError:
        return out
    try:
        if 0x8769 in ifd0:
            sub = entries(u32(ifd0[0x8769] + 8))
            if 0x9003 in sub:
                out["taken"] = ascii_value(sub[0x9003])
    except ValueError:
        pass
    try:
        if out["taken"] is None and 0x0132 in ifd0:
            out["taken"] = ascii_value(ifd0[0x0132])
    except ValueError:
        pass
    if 0x8825 not in ifd0:
        out["gps"] = "no"
        return out
    try:
        g = entries(u32(ifd0[0x8825] + 8))
        gps = "zeroed"
        for tag in (2, 4):                          # latitude / longitude: 3 RATIONALs
            if tag in g:
                off = u32(g[tag] + 8)
                if any(u32(off + 4 * r) for r in (0, 2, 4)):
                    gps = "yes"
        out["gps"] = gps
    except ValueError:
        out["gps"] = "unknown"
    return out


def probe_file(path: str, limit: int = EXIF_PROBE_BYTES) -> Optional[dict]:
    """exif_summary of a saved JPEG; None for other types or when the file can't be read."""
    if os.path.splitext(path)[1].lower() not in JPEG_EXT:
        return None
    try:
        with open(path, "rb") as f:
            return exif_summary(f.read(limit))
    except OSError:
        return None


# =============================================================================================
# 2.1 readable lines (L5, M10, plan §2.7) and batch summaries
# =============================================================================================

RX_TAKEN_HEADER = re.compile(r"^\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}(:\d{2})?$")


def phone_meta(headers) -> dict:
    """What the phone says about a file (all optional; 2.0 phones send none)."""
    def h(name):
        v = headers.get(name) if headers is not None else None
        return _CONTROL_CHARS.sub("", v).strip() if v else ""
    taken = h(TAKEN_HEADER)
    gps = h(GPS_HEADER).lower()
    orig = h(ORIGINAL_HEADER)
    return {"taken": taken.replace("T", " ") if RX_TAKEN_HEADER.match(taken) else None,
            "gps": gps if gps in ("yes", "no", "removed", "unknown") else None,
            "original": {"1": True, "0": False}.get(orig)}


def parse_batch(value: Optional[str]) -> Optional[Tuple[str, int, int]]:
    m = RX_BATCH.match((value or "").strip())
    if not m:
        return None
    i, n = int(m.group(2)), int(m.group(3))
    if n < 1:
        return None
    return m.group(1), i, n


def fmt_seconds(s: float) -> str:
    if s < 60:
        return "%.2f s" % s if s < 10 else "%d s" % round(s)
    m, sec = divmod(int(round(s)), 60)
    return "%d min %02d s" % (m, sec)


def readable_saved(name: str, nbytes: int, seconds: float, device: str, meta: dict,
                   probe: Optional[dict], verified: Optional[bool] = None,
                   dest: Optional[str] = None) -> Tuple[str, Optional[str]]:
    """(line, warning or None) for a saved file (plan §2.7); 2.2: ``· verified`` / ``· NOT verified (old phone)``
    before ``from`` (design §11) when ``verified`` is given."""
    parts = ["saved %s" % name, "%s in %s" % (fmt_size(nbytes), fmt_seconds(seconds))]
    if fmt_speed(nbytes, seconds):
        parts.append(fmt_speed(nbytes, seconds))
    taken = (probe or {}).get("taken") or meta.get("taken")
    parts.append("taken %s" % (taken or "?"))
    phone_gps = meta.get("gps")
    if probe is not None:
        gps = "GPS %s" % probe["gps"]
        if phone_gps:
            gps += " (phone: %s)" % phone_gps
    else:
        gps = "GPS %s" % (phone_gps or "?")
    parts.append(gps)
    if meta.get("original") is True:
        parts.append("original")
    elif meta.get("original") is False:
        parts.append("not original")
    if verified is not None:
        parts.append("verified" if verified else "NOT verified (old phone)")
    if dest:                                        # 2.2 (§2.5): a chosen folder, not the Ferry inbox
        parts.append("to %s" % dest)
    parts.append("from %s" % device)
    warning = None
    if probe is not None and phone_gps == "yes" and probe["gps"] in ("no", "zeroed"):
        warning = "WARNING %s: the phone says GPS yes, the file has %s" % (
            name, "no GPS" if probe["gps"] == "no" else "zeroed GPS")
    return " · ".join(parts), warning


def without_location(meta: dict, probe: Optional[dict]) -> bool:
    """2.2 (B12, design §6.2): a saved photo went without its location - the phone says ``removed`` (sent without
    it by choice, or zeroed tags found, B11), the PC's own check finds zeroed tags, or finds none in a photo the
    phone marked ``yes`` (the worse of both)."""
    phone = meta.get("gps")
    pc = (probe or {}).get("gps")
    return phone == "removed" or pc == "zeroed" or (phone == "yes" and pc == "no")


def readable_skipped(name: str, device: str) -> str:
    return "already on PC %s · from %s" % (name, device)


class BatchSummary:
    """Counts the completions of one send (X-Ferry-Batch: <id>;<i>;<n>) and logs one summary line when all
    n are done or after `idle_s` without news (M10). Thread-safe; timers are daemons, stopped by close()."""

    def __init__(self, emit: Callable[[str, str, str], None], idle_s: float = BATCH_IDLE_S, clock=time.monotonic):
        self.emit = emit                      # emit(text, ip, device)
        self.idle_s = idle_s
        self.clock = clock
        self.lock = threading.Lock()
        self.batches: Dict[Tuple[str, str], dict] = {}
        self.closed = False

    def _get(self, key, n: int, ip: str) -> dict:
        b = self.batches.get(key)
        if b is None:
            b = {"n": n, "items": {}, "already": 0, "bytes": 0, "first": self.clock(), "last": self.clock(),
                 "ip": ip, "timer": None}
            self.batches[key] = b
        b["n"] = max(b["n"], n)
        return b

    def _arm(self, key, b) -> None:
        if b["timer"] is not None:
            b["timer"].cancel()
        if self.closed:
            b["timer"] = None
            return
        t = threading.Timer(self.idle_s, self.flush, args=(key,))
        t.daemon = True
        b["timer"] = t
        t.start()

    def _done(self, b) -> int:
        return len(b["items"]) + b["already"]

    def checked(self, batch: Tuple[str, int, int], device: str, ip: str, already: int,
                answers: Optional[Dict[str, bool]] = None) -> None:
        """already = duplicates in this check-batch request. A7 (CS6): with [answers] (name → duplicate) the count
        is kept per name across the phone's 500-file chunks; a re-check (Retry) of a name replaces its answer."""
        key = (device, batch[0])
        with self.lock:
            b = self._get(key, batch[2], ip)
            if answers is None:
                b["already"] = already
            else:
                names = b.setdefault("names", {})
                names.update(answers)
                b["already"] = sum(1 for d in names.values() if d)
            b["last"] = self.clock()
            full = self._done(b) >= b["n"]
            if not full:
                self._arm(key, b)
        if full:
            self.flush(key)

    def completed(self, batch: Tuple[str, int, int], device: str, ip: str, outcome: str, nbytes: int = 0,
                  no_location: bool = False) -> None:
        """outcome: saved | skipped | failed. The latest outcome of an item index wins (a retry replaces a failure).
        2.2 (B12): ``no_location`` = a saved photo that went without its location (``without_location``)."""
        key = (device, batch[0])
        with self.lock:
            b = self._get(key, batch[2], ip)
            i = batch[1]
            b["items"][i] = (outcome, nbytes, no_location)
            b["last"] = self.clock()
            full = self._done(b) >= b["n"]
            if not full:
                self._arm(key, b)
        if full:
            self.flush(key)

    def flush(self, key) -> None:
        with self.lock:
            b = self.batches.pop(key, None)
            if b is None:
                return
            if b["timer"] is not None:
                b["timer"].cancel()
        saved = sum(1 for o, _, _ in b["items"].values() if o == "saved")
        skipped = sum(1 for o, _, _ in b["items"].values() if o == "skipped") + b["already"]
        failed = sum(1 for o, _, _ in b["items"].values() if o == "failed")
        nbytes = sum(nb for o, nb, _ in b["items"].values() if o == "saved")
        no_loc = sum(1 for o, _, nl in b["items"].values() if o == "saved" and nl)
        secs = max(0.0, b["last"] - b["first"])
        parts = ["batch %s: %d file%s" % (key[1], b["n"], "" if b["n"] == 1 else "s"),
                 "%d saved" % saved, "%d already on PC" % skipped]
        if no_loc:
            parts.append("%d without location" % no_loc)                # 2.2 (B12)
        if failed:
            parts.append("%d failed" % failed)
        missing = b["n"] - saved - skipped - failed
        if missing > 0:
            parts.append("%d not heard of" % missing)
        size = "%s in %s" % (fmt_size(nbytes), fmt_seconds(secs))
        parts.append(size)
        if fmt_speed(nbytes, secs):
            parts.append(fmt_speed(nbytes, secs))
        try:
            self.emit(" · ".join(parts), b["ip"], key[0])
        except Exception:
            pass

    def close(self) -> None:
        with self.lock:
            self.closed = True
            for b in self.batches.values():
                if b["timer"] is not None:
                    b["timer"].cancel()
                    b["timer"] = None


def is_first_phone(ip: str, headers, ua: str) -> bool:
    """M9, M25-C6: a Ferry phone app = X-Ferry-Device present, not loopback, not a TV."""
    if headers is None or not headers.get(DEVICE_HEADER):
        return False
    try:
        a = ipaddress.ip_address((ip or "").split("%", 1)[0])
        if getattr(a, "ipv4_mapped", None):
            a = a.ipv4_mapped
        if a.is_loopback or a.is_unspecified:
            return False
    except ValueError:
        return False
    if device_type(ua) == "Fire TV":
        return False
    return (headers.get(DEVICE_TYPE_HEADER) or "").strip().lower() not in ("tv", "pc")    # 2.3: other PCs send, too


# =============================================================================================
# 2.1 logs zip (L7) and console keys (U6, M12)
# =============================================================================================

ZIPS_KEPT = 5
RX_LOGS_ZIP = re.compile(r"^ferry-logs-\d{8}-\d{6}\.zip$")


def zip_logs(logs_dir: str, now: Optional[float] = None) -> str:
    """logs/ferry-logs-YYYYMMDD-HHMMSS.zip of everything in logs/ except older zips; returns its path."""
    name = "ferry-logs-%s.zip" % time.strftime("%Y%m%d-%H%M%S", time.localtime(time.time() if now is None else now))
    path = os.path.join(logs_dir, name)
    tmp = path + ".tmp"
    os.makedirs(logs_dir, exist_ok=True)
    try:
        with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zf:
            for root, dirs, files in os.walk(logs_dir):
                dirs.sort()
                for fn in sorted(files):
                    full = os.path.join(root, fn)
                    if fn.lower().endswith((".zip", ".zip.tmp")):
                        continue
                    arc = os.path.relpath(full, logs_dir).replace(os.sep, "/")
                    try:
                        with open(full, "rb") as f:
                            data = f.read()
                    except OSError:
                        continue
                    stamp = max(safe_ts(os.path.getmtime(full)), 315619200.0)    # zip dates start in 1980
                    zf.writestr(zipfile.ZipInfo(arc, time.localtime(stamp)[:6]),
                                data, zipfile.ZIP_DEFLATED)
            launcher_log = os.path.join(os.path.dirname(os.path.abspath(logs_dir)), LAUNCHER_LOG_NAME)
            if os.path.isfile(launcher_log):     # 2.2 (M247(5)): data\launcher.log sits beside logs\
                with open(launcher_log, "rb") as f:
                    zf.writestr(zipfile.ZipInfo(LAUNCHER_LOG_NAME, time.localtime(
                        max(safe_ts(os.path.getmtime(launcher_log)), 315619200.0))[:6]), f.read(), zipfile.ZIP_DEFLATED)
        os.replace(tmp, path)
    except BaseException:
        unlink_quiet(tmp)
        raise
    # A7 (CS2): only the newest few zips stay (each is a copy of the whole folder).
    old = sorted(f for f in os.listdir(logs_dir) if RX_LOGS_ZIP.match(f))
    for f in old[:-ZIPS_KEPT]:
        unlink_quiet(os.path.join(logs_dir, f))
    return path


class KeyListener:
    """Windows console keys: A = show the install QR/addresses again, Z = zip the logs (worker thread).
    Polls msvcrt.kbhit() every 100 ms on a daemon thread; only when stdin is a console (M12)."""

    def __init__(self, on_a: Callable[[], None], on_z: Callable[[], None], msvcrt_mod=None,
                 interval: float = KEY_POLL_S):
        self.on_a, self.on_z = on_a, on_z
        self.m = msvcrt_mod
        self.interval = interval
        self.stop_event = threading.Event()
        self.t: Optional[threading.Thread] = None

    @staticmethod
    def available(is_win: bool = IS_WIN, stdin=None) -> bool:
        stdin = sys.stdin if stdin is None else stdin
        try:
            return bool(is_win and stdin is not None and stdin.isatty())
        except Exception:
            return False

    def start(self) -> bool:
        if self.m is None:
            try:
                import msvcrt  # type: ignore  # Windows only, imported lazily
                self.m = msvcrt
            except ImportError:
                return False
        self.t = threading.Thread(target=self._run, name="ferry-keys", daemon=True)
        self.t.start()
        return True

    def stop(self) -> None:
        self.stop_event.set()

    def poll_once(self) -> Optional[str]:
        if not self.m.kbhit():
            return None
        ch = self.m.getwch()
        if ch in ("\x00", "\xe0"):                   # function/arrow key: a second code follows
            if self.m.kbhit():
                self.m.getwch()
            return None
        ch = (ch or "").lower()
        if ch == "a":
            self.on_a()
        elif ch == "z":
            threading.Thread(target=self.on_z, name="ferry-zip-logs", daemon=True).start()
        else:
            return None
        return ch

    def _run(self) -> None:
        while not self.stop_event.wait(self.interval):
            try:
                self.poll_once()
            except Exception:
                return


# =============================================================================================
# Request log: ferry-log.txt (C5). A slow or locked disk never blocks a transfer.
# =============================================================================================

_LOG_STOP = object()
_LOG_CTRL = re.compile(r"[\t\r\n]")


def log_field(v) -> str:
    if v is None or v == "":
        return "-"
    return _LOG_CTRL.sub(" ", str(v))


def log_path(raw: str) -> str:
    """Request path for the log: query values are dropped, except the file name."""
    parts = urlsplit(raw or "")
    path = unquote(parts.path, errors="replace")
    if not parts.query:
        return path
    out = []
    for piece in parts.query.split("&"):
        k, eq, v = piece.partition("=")
        k = unquote(k, errors="replace")
        out.append("name=" + unquote(v, errors="replace") if (k == "name" and eq) else k)
    return path + "?" + "&".join(out)


class RequestLog:
    def __init__(self, folder: str, console_note: Callable[[str], None], max_bytes: int = LOG_MAX_BYTES,
                 retry_step: int = LOG_RETRY_STEP, hard_cap: int = LOG_HARD_CAP, queue_max: int = LOG_QUEUE_MAX,
                 replace=os.replace, opener=open, clock=time.time, poll_flush_s: float = LOG_POLL_FLUSH_S,
                 rotate_delays: Tuple[float, ...] = (0.1, 0.2, 0.4)):
        self.folder = folder
        self.path = os.path.join(folder, LOG_NAME)
        self.old_path = os.path.join(folder, LOG_OLD_NAME)
        self.note = console_note
        self.max_bytes, self.retry_step, self.hard_cap = max_bytes, retry_step, hard_cap
        self.replace, self.opener, self.clock = replace, opener, clock
        self.poll_flush_s = poll_flush_s
        self.rotate_delays = rotate_delays
        self.q: "queue.Queue" = queue.Queue(maxsize=queue_max)
        self.dropped = 0
        self._dlock = threading.Lock()
        self.polls: Dict[Tuple[str, str], int] = {}
        self._plock = threading.Lock()
        self._f = None
        self._size = 0
        self._next_try = 0
        self._noted: set = set()
        self._last_flush = clock()
        self.t: Optional[threading.Thread] = None

    # -- producers (any thread; never block) ----------------------------------------------------
    def _put(self, line: str) -> None:
        try:
            self.q.put_nowait(line)
        except queue.Full:
            with self._dlock:
                self.dropped += 1

    def _line(self, fields) -> str:
        t = self.clock()
        ts = time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(t)) + ".%03d" % (int(t * 1000) % 1000)
        return "\t".join([ts] + [log_field(f) for f in fields])

    def request(self, ip, device, method, path, rng, status, nbytes, ms, outcome, error) -> None:
        self._put(self._line([ip, device, method, log_path(path), rng, status, nbytes, ms, outcome, error]))

    def event(self, text: str, ip=None, device=None) -> None:
        self._put(self._line([ip, device, "EVENT", None, None, None, None, None, text, None]))

    def poll(self, ip: str, device: str) -> None:
        with self._plock:
            self.polls[(ip, device)] = self.polls.get((ip, device), 0) + 1

    def flush_polls(self) -> None:
        with self._plock:
            polls, self.polls = self.polls, {}
        self._last_flush = self.clock()
        for (ip, device), n in sorted(polls.items()):
            self.event("%d list refresh%s" % (n, "" if n == 1 else "es"), ip, device)

    # -- writer thread ---------------------------------------------------------------------------
    def start(self) -> None:
        self.t = threading.Thread(target=self._run, name="ferry-log", daemon=True)
        self.t.start()

    def stop(self, timeout: float = 2.0) -> None:
        if self.t is None:
            return
        self.flush_polls()
        try:
            self.q.put(_LOG_STOP, timeout=timeout)
        except queue.Full:
            pass
        self.t.join(timeout)
        self.t = None

    def _note_once(self, text: str) -> None:
        if text not in self._noted:
            self._noted.add(text)
            try:
                self.note(text)
            except Exception:
                pass

    def _open(self, mode: str = "a") -> None:
        try:
            os.makedirs(self.folder, exist_ok=True)
            self._f = self.opener(self.path, mode, encoding="utf-8", newline="\n", buffering=1)
        except OSError as e:
            self._f = None
            self._note_once("Can't write ferry-log.txt: %s" % (e.strerror or e))
            return
        try:
            self._size = os.path.getsize(self.path)
        except OSError:
            self._size = 0

    def _close(self) -> None:
        if self._f is not None:
            try:
                self._f.close()
            except Exception:
                pass
            self._f = None

    def _maybe_rotate(self) -> None:
        if self._size <= self.max_bytes or self._size < self._next_try:
            return
        self._close()
        for delay in self.rotate_delays:
            try:
                self.replace(self.path, self.old_path)
                break
            except OSError:
                time.sleep(delay)
        else:
            self._note_once("Can't rotate ferry-log.txt (is it open in another program?)")
            self._open()
            if self._f is None or self._size < self.hard_cap:
                self._next_try = self._size + self.retry_step
                return
            self._close()
            self._open("w")
            self._next_try = 0
            self._write_raw(self._line([None, None, "EVENT", None, None, None, None, None,
                                        "log restarted (could not rotate)", None]))
            return
        self._next_try = 0
        self._open()

    def _write_raw(self, line: str) -> None:
        if self._f is None:
            self._open()
            if self._f is None:
                return
        try:
            self._f.write(line + "\n")
            self._f.flush()
            self._size += len(line.encode("utf-8")) + 1
        except Exception as e:
            self._note_once("Can't write ferry-log.txt: %s" % (getattr(e, "strerror", None) or e))
            self._close()

    def _write(self, line: str) -> None:
        self._maybe_rotate()
        with self._dlock:
            dropped, self.dropped = self.dropped, 0
        if dropped:
            self._write_raw(self._line([None, None, "EVENT", None, None, None, None, None,
                                        "(%d log lines dropped)" % dropped, None]))
        self._write_raw(line)

    def _run(self) -> None:
        self._open()
        self._maybe_rotate()
        while True:
            try:
                item = self.q.get(timeout=1.0)
            except queue.Empty:
                item = None
            if item is _LOG_STOP:
                while True:
                    try:
                        rest = self.q.get_nowait()
                    except queue.Empty:
                        break
                    if rest is not _LOG_STOP:
                        self._write(rest)
                break
            if item is not None:
                self._write(item)
            if self.clock() - self._last_flush >= self.poll_flush_s:
                self.flush_polls()
        self._close()


def migrate_old_logs(data_dir: str, note: Callable[[str], None], replace=os.replace) -> str:
    """2.1 (M12, CP110): moves 2.0's ferry-log.txt / ferry-log.1.txt from the data folder into <data>/logs.
    Returns the folder the request log should use: logs/, or the old place when a move failed (one note)."""
    logs = os.path.join(data_dir, LOGS_DIR_NAME)
    try:
        os.makedirs(logs, exist_ok=True)
    except OSError as e:
        note("Can't create the logs folder (%s); ferry-log.txt stays next to ferry.py." % (e.strerror or e))
        return data_dir
    for name in (LOG_NAME, LOG_OLD_NAME):
        src, dst = os.path.join(data_dir, name), os.path.join(logs, name)
        if not os.path.isfile(src) or os.path.exists(dst):
            continue
        try:
            replace(src, dst)
        except OSError as e:
            note("Can't move %s into the logs folder (%s); it stays next to ferry.py." % (name, e.strerror or e))
            return data_dir
    return logs


RX_EVENT_SEQ = re.compile(r"^\S+ \S+ #(\d{1,18}) ")
RX_DEVICE_ID = re.compile(r"^[0-9a-fA-F]{1,16}$")


class DeviceLogStore:
    """Phone/TV logs shipped with POST /api/v1/logs (design §7.2-7.3, M8, M12; plan §2.3):
    <logs>/<sanitize_name("<name> (<id>)")>/app-log.txt (+ app-log.1.txt), the last stored seq in .last-seq
    (repeats are dropped), and a cap on the whole logs folder (oldest rotated files go first; never a zip, never
    a file being written). Thread-safe; disk errors become OSError for the handler."""

    def __init__(self, logs_dir: str, is_win: bool = IS_WIN, max_bytes: int = DEVICE_LOG_MAX,
                 total_cap: int = LOGS_TOTAL_CAP, protected: Tuple[str, ...] = (LOG_NAME,),
                 note: Optional[Callable[[str], None]] = None):
        self.dir = logs_dir
        self.note = note
        self.is_win = is_win
        self.max_bytes, self.total_cap = max_bytes, total_cap
        self.protected = protected
        self._lock = threading.Lock()

    def folder_name(self, device_name: str, device_id: Optional[str]) -> str:
        if not device_id or not RX_DEVICE_ID.match(device_id):
            return "unknown"
        name = sanitize_name("%s (%s)" % (device_name or "device", device_id.lower()), self.dir, self.is_win)
        return name if name not in (".", "..") else "unknown"

    def _read_last(self, path: str) -> int:
        try:
            with open(path, encoding="ascii") as f:
                return int(f.read().strip() or "0")
        except (OSError, ValueError):
            return 0

    def _write_last(self, path: str, seq: int) -> None:
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="ascii") as f:
            f.write("%d\n" % seq)
        os.replace(tmp, path)

    def append(self, device_name: str, device_id: Optional[str], from_seq: Optional[int], body: str) -> Tuple[int, int]:
        """Stores the new lines of [body]; returns (stored, last_seq)."""
        folder = os.path.join(self.dir, self.folder_name(device_name, device_id))
        if os.path.dirname(os.path.abspath(folder)) != os.path.abspath(self.dir):   # never outside logs/
            folder = os.path.join(self.dir, "unknown")
        with self._lock:
            os.makedirs(folder, exist_ok=True)
            seq_path = os.path.join(folder, DEVICE_LOG_SEQ_NAME)
            last = self._read_last(seq_path)
            keep: List[str] = []
            top = last
            for line in body.split("\n"):
                if not line.strip():
                    continue
                m = RX_EVENT_SEQ.match(line)
                if m:
                    seq = int(m.group(1))
                    if seq <= top:
                        continue
                    top = seq
                elif from_seq is not None and from_seq <= last:
                    continue                      # a repeated body whose lines carry no seq
                keep.append(line.replace("\r", " "))
            path = os.path.join(folder, DEVICE_LOG_NAME)
            if keep:
                data = ("\n".join(keep) + "\n").encode("utf-8")
                try:
                    size = os.path.getsize(path)
                except OSError:
                    size = 0
                if size and size + len(data) > self.max_bytes:
                    os.replace(path, os.path.join(folder, DEVICE_LOG_OLD_NAME))
                with open(path, "ab") as f:
                    f.write(data)
            if top != last:
                self._write_last(seq_path, top)
            self._sweep(path)
            return len(keep), top

    def _sweep(self, open_path: str) -> None:
        """Total cap: delete the oldest rotated files first, then other devices' current files."""
        files = []
        for base, _dirs, names in os.walk(self.dir):
            for n in names:
                p = os.path.join(base, n)
                try:
                    st = os.stat(p)
                except OSError:
                    continue
                if n.lower().endswith((".zip", ".zip.tmp")):
                    continue        # A7 (CS2): zips are copies made with Z (zip_logs keeps a few); not in the cap
                files.append((p, n, st.st_size, st.st_mtime))
        total = sum(f[2] for f in files)
        if total <= self.total_cap:
            return
        never = {os.path.abspath(open_path)}

        def removable(p: str, n: str) -> bool:
            return (not n.lower().endswith(".zip") and n not in self.protected and n != DEVICE_LOG_SEQ_NAME
                    and os.path.abspath(p) not in never)
        rotated = sorted((f for f in files if removable(f[0], f[1]) and ".1." in f[1]), key=lambda f: f[3])
        current = sorted((f for f in files if removable(f[0], f[1]) and ".1." not in f[1]), key=lambda f: f[3])
        for p, _n, size, _t in rotated + current:
            if total <= self.total_cap:
                break
            try:
                os.remove(p)
                total -= size
            except OSError:
                continue
            if self.note is not None:
                self.note("logs: removed %s (logs folder over %d MB)" % (
                    os.path.relpath(p, self.dir), self.total_cap // (1 << 20)))


# =============================================================================================
# Discovery responder (UDP 8765, C2): answers the app's broadcast "where is Ferry?"
# =============================================================================================

RX_NONCE = re.compile(r"^[0-9a-fA-F]{8,32}$")


class DiscoveryResponder:
    def __init__(self, port: int, reply_info: Callable[[], dict], console, reqlog, sock_factory=None,
                 clock=time.monotonic, address_hint: Callable[[], str] = lambda: "the PC's address",
                 is_home: Optional[Callable[[str], bool]] = None, on_refused: Optional[Callable[[str], None]] = None,
                 silent: Callable[[], bool] = lambda: False):
        self.port = port
        self.silent = silent                                 # 2.3 Ph60: the window of a Ferry on a pen drive is closed
        self.is_home = is_home or (lambda ip: True)          # 2.2 (S1): checked before a datagram is parsed
        self.on_refused = on_refused or (lambda ip: None)    # UDP stays silent to refused peers (M232)
        self.reply_info = reply_info
        self.console = console
        self.reqlog = reqlog
        self.sock_factory = sock_factory or (lambda: socket.socket(socket.AF_INET, socket.SOCK_DGRAM))
        self.clock = clock
        self.address_hint = address_hint
        self.sock = None
        self.bound_port = 0
        self._stop = threading.Event()
        self._replies: List[float] = []
        self._logged: Dict[str, float] = {}
        self.t: Optional[threading.Thread] = None

    def start(self) -> bool:
        s = None
        try:
            s = self.sock_factory()
            s.settimeout(0.5)
            ioctl, opt = getattr(s, "ioctl", None), getattr(socket, "SIO_UDP_CONNRESET", None)
            if ioctl is not None and opt is not None:
                try:
                    ioctl(opt, False)        # Windows: no 10054 storm after replying to a closed port
                except Exception:
                    pass
            s.bind(("0.0.0.0", self.port))
            try:
                self.bound_port = s.getsockname()[1]
            except Exception:
                self.bound_port = self.port
        except OSError:
            if s is not None:
                try:
                    s.close()
                except Exception:
                    pass
            self.console.note("Automatic discovery is off. On the phone, enter %s once" % self.address_hint())
            return False
        self.sock = s
        self.t = threading.Thread(target=self._loop, name="ferry-discovery", daemon=True)
        self.t.start()
        return True

    def stop(self) -> None:
        self._stop.set()
        if self.t is not None:
            self.t.join(1.0)
        if self.sock is not None:
            try:
                self.sock.close()
            except Exception:
                pass

    def handle(self, data: bytes, addr) -> Optional[bytes]:
        if not isinstance(data, (bytes, bytearray)) or len(data) > DISCOVERY_MAX_DATAGRAM:
            return None
        try:
            req = json.loads(bytes(data).decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return None
        if not isinstance(req, dict) or req.get("app") != "ferry" or req.get("q") != "discover":
            return None
        nonce = req.get("nonce")
        if not isinstance(nonce, str) or not RX_NONCE.match(nonce):
            return None
        info = self.reply_info()
        reply = {"app": "ferry", "protocol": PROTOCOL, "nonce": nonce, "name": info.get("name"),
                 "device_type": info.get("type", "pc"), "port": info.get("port"), "version": VERSION}
        if info.get("id"):                                   # 2.3 (H248); raw UTF-8 keeps every name under 512 bytes
            reply["id"] = info["id"]
        return json.dumps(reply, ensure_ascii=False).encode("utf-8", "replace")

    def _allow(self) -> bool:
        now = self.clock()
        self._replies = [t for t in self._replies if now - t < 1.0]
        if len(self._replies) >= DISCOVERY_MAX_REPLIES_PER_S:
            return False
        self._replies.append(now)
        return True

    def _log(self, data: bytes, ip: str) -> None:
        now = self.clock()
        last = self._logged.get(ip)
        if last is not None and now - last < LOG_DISCOVERY_EVERY_S:
            return
        self._logged[ip] = now
        try:
            req = json.loads(bytes(data).decode("utf-8"))
            who = "%s, %s" % (str(req.get("name") or "?")[:DEVICE_NAME_MAX], str(req.get("device_type") or "?")[:20])
        except Exception:
            who = "?"
        if self.reqlog is not None:
            self.reqlog.event("discovery reply to %s (%s)" % (ip, who), ip)

    def _loop(self) -> None:
        s = self.sock
        while not self._stop.is_set():
            try:
                data, addr = s.recvfrom(2048)
            except socket.timeout:
                continue
            except OSError:              # e.g. Windows 10054 after a reply to a closed port [B2]
                if self._stop.is_set():
                    break
                time.sleep(0.01)
                continue
            try:
                if not self.is_home(addr[0]):
                    self.on_refused(addr[0])
                    continue
                reply = self.handle(data, addr)
                if reply is None or self.silent() or not self._allow():
                    continue
                s.sendto(reply, addr)
                self._log(data, addr[0])
            except OSError:
                continue
            except Exception as e:       # never let the loop die
                self.console.error_once("discovery: %s: %s" % (type(e).__name__, e))


# =============================================================================================
# App bundle: app/Ferry.apk + app/Ferry.apk.json (C3), checked on every request [B26] [PB2]
# =============================================================================================

RX_SHA256 = re.compile(r"^[0-9a-f]{64}$")


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            b = f.read(CHUNK)
            if not b:
                break
            h.update(b)
    return h.hexdigest()


def _is_int(v) -> bool:
    return isinstance(v, int) and not isinstance(v, bool)


class AppBundle:
    def __init__(self, folder: str, hasher: Optional[Callable[[str], str]] = None):
        self.folder = folder
        self.hasher = hasher or sha256_file
        self.apk = os.path.join(folder, APK_NAME)
        self.json_path = os.path.join(folder, APK_JSON)
        self._lock = threading.Lock()
        self._key = None
        self._result: Tuple[str, Optional[dict], Optional[Tuple[int, int]]] = ("missing", None, None)

    def status(self) -> Tuple[str, Optional[dict], Optional[Tuple[int, int]]]:
        """("ok", meta, (apk_size, apk_mtime_ns)) | ("missing"|"invalid"|"copying", None, None)."""
        try:
            st = os.stat(self.apk)
            with open(self.json_path, "rb") as f:
                jb = f.read(APK_JSON_MAX + 1)
        except OSError:
            return ("missing", None, None)
        if not os.path.isfile(self.apk):
            return ("missing", None, None)
        key = (jb, st.st_size, st.st_mtime_ns)     # the json text differs between builds (it holds the sha)
        with self._lock:
            if key != self._key:
                self._result = self._evaluate(jb, st)
                self._key = key
            return self._result

    @staticmethod
    def _parse(jb: bytes) -> Optional[dict]:
        if len(jb) > APK_JSON_MAX:
            return None
        try:
            d = json.loads(jb.decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return None
        if not isinstance(d, dict):
            return None
        code, name, size, sha = d.get("version_code"), d.get("version_name"), d.get("size"), d.get("sha256")
        if not (_is_int(code) and code > 0 and isinstance(name, str) and name and _is_int(size) and size >= 0
                and isinstance(sha, str) and RX_SHA256.match(sha)):
            return None
        return {"version_code": code, "version_name": name, "size": size, "sha256": sha}

    def _evaluate(self, jb: bytes, st: os.stat_result):
        meta = self._parse(jb)
        if meta is None:
            return ("invalid", None, None)
        if st.st_size != meta["size"]:
            return ("copying", None, None)
        try:
            digest = self.hasher(self.apk)
        except OSError:
            return ("copying", None, None)
        if digest != meta["sha256"]:
            return ("copying", None, None)
        return ("ok", meta, (st.st_size, st.st_mtime_ns))

    def peek(self) -> Tuple[str, Optional[dict]]:
        """Cheap guess for the console banner (no hashing): ("ok", meta) when the json is valid and the
        APK size matches it."""
        try:
            st = os.stat(self.apk)
            with open(self.json_path, "rb") as f:
                jb = f.read(APK_JSON_MAX + 1)
        except OSError:
            return ("missing", None)
        meta = self._parse(jb)
        if meta is None:
            return ("invalid", None)
        return ("ok", meta) if st.st_size == meta["size"] else ("copying", None)


# =============================================================================================
# HTTP server
# =============================================================================================

class AppContext:
    def __init__(self, **kw):
        self.__dict__.update(kw)


class FerryServer(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 32

    def __init__(self, addr, handler, app: Optional[AppContext] = None, exclusive: bool = IS_WIN):
        self.app = app
        self._exclusive = exclusive
        self.allow_reuse_address = not exclusive
        self._slots = threading.BoundedSemaphore(MAX_CONNS)          # 2.2 (M220(4))
        self._refusers = threading.BoundedSemaphore(16)              # refusal writers (≤ 0.4 s each)
        self._running: set = set()                                   # 2.3 Ph60: connections being answered, for cut()
        super().__init__(addr, handler)

    # -- 2.2 S1 / S5: decided per connection before any byte of the request is read ----------------------
    def homenets(self) -> "homenet.HomeNets":
        hn = getattr(self.app, "homenets", None)
        if hn is None:                                  # selftest servers: this PC only
            hn = self._own_homenets = getattr(self, "_own_homenets", None) or homenet.HomeNets(adapters=[])
        return hn

    def note_refused(self, peer: str, reason: str) -> None:
        rl = getattr(self.app, "refused_log", None)
        if rl is not None:
            rl.note(peer, "pc", reason)

    def _refuse(self, request, status: int, reason: str) -> None:
        def run():
            try:
                guard.write_refusal(request, status, reason)
            finally:
                self._refusers.release()
        if not self._refusers.acquire(blocking=False):  # a flood: close without an answer
            self.shutdown_request(request)
            return
        try:
            threading.Thread(target=run, name="ferry-refuse", daemon=True).start()
        except Exception:
            self._refusers.release()
            self.shutdown_request(request)

    def process_request(self, request, client_address) -> None:
        """S1 (design §7.1, M232): a peer that isn't home gets a fixed 403 written without reading the request;
        M220(4)/M250(3): beyond 64 connections a 503 busy. Both through the M246 writer, off the accept thread
        (B222: here rather than in verify_request, so the 0.2 s drain never holds up the accept loop)."""
        peer = client_address[0]
        if not self.homenets().is_home(peer):
            self.note_refused(peer, "not_home_network")
            return self._refuse(request, 403, "not_home_network")
        if not self._slots.acquire(blocking=False):
            self.note_refused(peer, "busy")
            return self._refuse(request, 503, "busy")
        try:
            super().process_request(request, client_address)
        except BaseException:
            self._slots.release()
            raise

    def process_request_thread(self, request, client_address) -> None:
        self._running.add(request)
        try:
            super().process_request_thread(request, client_address)
        finally:
            self._running.discard(request)
            self._slots.release()

    def cut(self) -> None:
        """2.3 Ph60: end what still runs, so that an upload takes its unfinished file away itself."""
        for s in list(self._running):
            try:
                s.shutdown(socket.SHUT_RDWR)
                if IS_WIN:                                           # there a read that waits only wakes when the socket is closed
                    socket.close(s.detach())
            except OSError:
                pass

    def server_bind(self) -> None:
        if self._exclusive:
            opt = getattr(socket, "SO_EXCLUSIVEADDRUSE", -5 if IS_WIN else None)
            if opt is not None:
                try:
                    self.socket.setsockopt(socket.SOL_SOCKET, opt, 1)
                except OSError:
                    pass
        socketserver.TCPServer.server_bind(self)   # (skips HTTPServer's slow getfqdn)
        self.server_name = "ferry"
        self.server_port = self.server_address[1]

    def server_close(self) -> None:
        super().server_close()
        batches = getattr(self.app, "batches", None)
        if batches is not None:
            batches.close()                  # no batch timer outlives the server (Windows teardown)

    def handle_error(self, request, client_address) -> None:
        exc = sys.exc_info()[1]
        if isinstance(exc, (ConnectionError, socket.timeout, TimeoutError)):
            return
        log = getattr(self.app, "console", None)
        if log:
            log.error_once("connection %s: %s: %s" % (client_address[0], type(exc).__name__, exc))


ROUTES_EXACT = {
    "/": "get_app_page", "/favicon.svg": "favicon",
    "/app": "send_app", "/app/" + APK_NAME: "send_app", "/api/v1/app": "api_app",
    "/api/v1/info": "api_info", "/api/v1/check": "api_check", "/api/v1/check-batch": "api_check_batch",
    "/api/v1/upload": "api_upload", "/api/v1/outbox": "api_outbox", "/api/v1/outbox.zip": "send_zip",
    "/api/v1/logs": "api_logs",
    TV_PATH: "tv_redirect", "/guide": "send_guide",                 # 2.1 (M11, A3)
    "/api/v1/fs/roots": "fs_roots", "/api/v1/fs/list": "fs_list",      # 2.2 explorer, read only (§8.4, S3)
    "/api/v1/fs/file": "fs_file", "/api/v1/fs/hash": "fs_hash",
    "/api/v1/fs/thumb": "fs_thumb", "/api/v1/fs/search": "fs_search",  # 2.2 Ph25b (§8.4, M205, X5)
    "/api/v1/fs/shortcut": "fs_shortcut",                              # 2.3 Ph42 (design 6)
    "/api/v1/fs/mkdir": "fs_mkdir",                                    # 2.2 Ph25b (§8.3, X3): the only fs writer
    "/api/v1/pc-bundle": "api_pc_bundle",                              # 2.2 (M1)
}
POST_ROUTES = {"api_upload", "api_check_batch", "api_logs", "fs_mkdir"}
RX_OUTBOX = re.compile(r"^/api/v1/outbox/(\d{1,9})(?:/(.*))?$", re.DOTALL)
RX_OUTBOX_HASH = re.compile(r"^/api/v1/outbox/(\d{1,9})/hash$")    # 2.2 (S2, M209(2))
RX_HOST = re.compile(r"^\d{1,3}(?:\.\d{1,3}){3}(?::\d{1,5})?$")
APP_COPYING = "The app is being copied, try again in a moment"


class _CountingReader:
    """Wraps rfile so the request log knows how much of a body was read."""

    def __init__(self, raw, handler):
        self.raw, self.h = raw, handler

    def read(self, n: int = -1) -> bytes:
        b = self.raw.read(n)
        self.h._nbytes += len(b)
        return b


class _BodyReader:
    """2.3 (B454): ``rfile`` of a POST that knows how much of its body hasn't been read."""

    def __init__(self, raw, length: int):
        self._raw, self.left = raw, max(length, 0)

    def read(self, n: int = -1) -> bytes:
        b = self._raw.read(n)
        self.left -= len(b)
        return b

    def __getattr__(self, name):
        return getattr(self._raw, name)

    def read_off(self, sock) -> None:
        """After an early answer: take in what is still coming. Closing with unread bytes resets the connection, and
        the sender (on Windows nearly always) loses the answer that says why. No limit in bytes, as on the phone (B510)."""
        try:
            sock.shutdown(socket.SHUT_WR)                    # the answer is complete
            sock.settimeout(READ_OFF_SILENCE_S)
            while self.left > 0:
                b = self._raw.read1(min(CHUNK, self.left))
                if not b:
                    break
                self.left -= len(b)
        except (OSError, ValueError):
            pass


class FerryHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"
    server_version = "Ferry/" + VERSION
    sys_version = ""
    timeout = HEADER_TIMEOUT              # 2.2 (M220(3)): until the request is parsed; then SOCKET_TIMEOUT

    def handle_one_request(self) -> None:
        """2.2 (M220(1)(3), M202): request line ≤ 8 KB (414), header timeout 15 s then 60 s, Host/Origin rule
        before routing."""
        try:
            self.raw_requestline = self.rfile.readline(MAX_REQUEST_LINE + 1)
            if len(self.raw_requestline) > MAX_REQUEST_LINE:
                self.close_connection = True
                self.server.note_refused(self.client_address[0], "too_long")
                guard.write_refusal(self.connection, 414, "too_long", html=False, close=False)
                return
            if not self.raw_requestline:
                self.close_connection = True
                return
            if not self.parse_request():          # 400 / 431 (stdlib: > 100 headers, M220(2)) / 505
                return
            self.connection.settimeout(SOCKET_TIMEOUT)
            local = getattr(self.app, "local", None)            # 2.2 (M202): the window's own origin for /local/*
            why = guard.host_origin_refusal(self.headers, urlsplit(self.path).path,
                                            local.origin(self.server.server_port) if local is not None else None)
            if why:
                self.close_connection = True
                self.server.note_refused(self.client_address[0], why)
                guard.write_refusal(self.connection, 403, why,
                                    html=why == "host" or "text/html" in (self.headers.get("Accept") or ""),
                                    close=False)
                return
            mname = "do_" + self.command
            if not hasattr(self, mname):
                self.send_error(501, "Unsupported method (%r)" % self.command)
                return
            getattr(self, mname)()
            self.wfile.flush()
        except socket.timeout:
            self.close_connection = True

    def log_message(self, *args) -> None:
        pass

    def log_error(self, *args) -> None:
        pass

    @property
    def app(self) -> AppContext:
        return self.server.app

    def do_GET(self) -> None:
        self._dispatch("GET")

    def do_HEAD(self) -> None:
        self._dispatch("HEAD")

    def do_POST(self) -> None:
        self._dispatch("POST")

    # -- plumbing ------------------------------------------------------------------------------
    def send_response(self, code: int, message: Optional[str] = None) -> None:
        self._status = code
        super().send_response(code, message)

    def activity(self, who: str, verb: str, name: str = "", detail: str = "") -> None:
        """Console activity line; the same words become the request log's outcome."""
        self.app.console.log(who, verb, name, detail)
        recent = getattr(self.app, "recent", None)
        if recent is not None:                                     # 2.2 window Status (design §9.2)
            recent.add(who, verb, name, detail)
        self._outcome = ("%s %s" % (verb, name)).strip()
        if verb in ("FAILED", "stopped") and detail:
            self._error = detail

    def _dispatch(self, method: str) -> None:
        self._t0 = time.monotonic()
        if not self.path.startswith("/local"):                     # Ph31: "idle for 10 min" ignores the window
            self.app.last_request = time.time()
        self._status: Optional[int] = None
        self._nbytes = 0
        self._outcome = ""
        self._error = ""
        self._head = method == "HEAD"
        parts = urlsplit(self.path)
        path = parts.path
        self._range = self.headers.get("Range")
        self.q = {k: v[-1] for k, v in parse_qs(parts.query, keep_blank_values=True).items()}
        self.ua = self.headers.get("User-Agent", "")
        self.device = device_label(self.headers, self.ua)
        body = None
        if method == "POST":
            chunked = self.headers.get("Transfer-Encoding") and self.headers.get("Content-Length") is None   # a 411
            self.rfile = body = _BodyReader(self.rfile, DRAIN_LIMIT if chunked else self.content_length() or 0)
        try:
            if self.app.plays is not None:                              # 2.3 CI only (CP313): the peer that plays a phone
                return self.app.plays.handle(self, method, path)
            if path == "/local" or path.startswith("/local/"):          # 2.2 the Ferry window (design §9.2)
                local = getattr(self.app, "local", None)
                return local.handle(self, method, path) if local is not None else self.not_found()
            if self.refused_closing(path):                              # 2.3 Ph60 (D§11.2)
                return None
            if not path.startswith("/favicon"):
                self.app.tracker.seen_client(self.client_address[0], self.device)
                note_first_phone(self.app, self.client_address[0], self.headers, self.ua)
            name = ROUTES_EXACT.get(path)
            if name:
                if (name in POST_ROUTES) != (method == "POST"):
                    return self.send_json(405, {"result": "error", "message": "method not allowed"})
                return getattr(self, name)()
            if method == "POST":
                return self.send_json(405, {"result": "error", "message": "method not allowed"})
            m = RX_OUTBOX_HASH.match(path)
            if m and not self.outbox_named_hash(int(m.group(1))):   # B224: a file really called "hash" downloads
                return self.outbox_hash(int(m.group(1)))
            m = RX_OUTBOX.match(path)
            if m:
                return self.send_outbox_file(int(m.group(1)), m.group(2))
            return self.not_found()
        except (ConnectionError, socket.timeout, TimeoutError) as e:
            self.close_connection = True
            self._error = self._error or ("connection lost: %s" % type(e).__name__)
            # A7 (CO4): no "can't connect?" tip here: this device did connect (cancel, Wi-Fi blip); U6 "or never".
        except Exception as e:
            self.app.console.note("error  %s: %s: %s" % (path, type(e).__name__, e))
            self._error = "%s: %s" % (type(e).__name__, e)
            try:
                self.send_json(500, {"result": "error", "message": "unexpected error on the PC"})
            except Exception:
                pass
        finally:
            self._log_request(method, path)
            # 413 stays as it was (M220(5)): what is far too large isn't taken in at all.
            if body is not None and body.left > 0 and self._status not in (None, 413):
                self.close_connection = True
                body.read_off(self.connection)

    def refused_closing(self, path: str) -> bool:
        """2.3 Ph60 (D§11.2): the window of a Ferry on a pen drive is closed: only what runs already goes on. This PC
        itself still learns that Ferry is here, so a second start opens the window again."""
        p = self.app.portable
        if p is None or not p.closing or (path == "/api/v1/info" and self.client_address[0] == "127.0.0.1"):
            return False
        if path.startswith("/api/"):
            self.send_json(503, {"result": "error", "reason": "closed", "message": portable.MSG_CLOSED})
        else:
            self.send_html_page(503, "Ferry is closed", portable.MSG_CLOSED)
        return True

    def _log_request(self, method: str, path: str) -> None:
        reqlog = getattr(self.app, "reqlog", None)
        if reqlog is None:
            return
        ip = self.client_address[0]
        if method == "GET" and path in POLL_PATHS and self._status == 200:
            reqlog.poll(ip, self.device)
            return
        if (method in ("GET", "HEAD") and path in ROUTINE_PATHS and self._status in (200, 304) and not self._error
                and (getattr(self.app, "config", None) or {}).get("log_detail") == "normal"):
            return
        reqlog.request(ip, self.device, method, self.path, self._range, self._status, self._nbytes,
                       int((time.monotonic() - self._t0) * 1000), self._outcome, self._error)

    def send_bytes(self, code: int, body: bytes, ctype: str, headers: Optional[dict] = None) -> None:
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if not self._head:
            self.wfile.write(body)
            if self.command != "POST":           # log "bytes": the body read for POST, the body sent for GET
                self._nbytes += len(body)

    def send_json(self, code: int, obj) -> None:
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_bytes(code, body, "application/json; charset=utf-8", {"Cache-Control": "no-store"})

    def send_html_page(self, code: int, title: str, message: str) -> None:
        body = (ERROR_PAGE.replace("{{TITLE}}", _h(title)).replace("{{MESSAGE}}", _h(message))).encode("utf-8")
        self.send_bytes(code, body, "text/html; charset=utf-8", {"Cache-Control": "no-store"})

    def not_found(self, message: str = "That page doesn't exist.") -> None:
        if self.path.startswith("/api/"):
            return self.send_json(404, {"result": "error", "message": message})
        return self.send_html_page(404, "Not found", message)

    def send_redirect(self, location: str) -> None:
        """302 with a relative Location and an empty body (M11: Downloader follows it to the .apk)."""
        self.send_response(302)
        self.send_header("Location", location)
        self.send_header("Content-Length", "0")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()

    def readable(self, text: str) -> None:
        """2.1 readable line (L5) in the request log."""
        reqlog = getattr(self.app, "reqlog", None)
        if reqlog is not None:
            reqlog.event(text, self.client_address[0], self.device)

    def drain(self, n: int) -> None:
        left = min(max(n, 0), DRAIN_LIMIT)
        try:
            self.connection.settimeout(10)
            while left > 0:
                b = self.rfile.read(min(CHUNK, left))
                if not b:
                    break
                left -= len(b)
                self._nbytes += len(b)
        except Exception:
            pass
        self.close_connection = True

    def too_large(self, length: int) -> None:
        """413 (M220(5)). Up to DRAIN_LIMIT the body is read and dropped first, so an HTTP/1.0 client that sends
        everything before reading still gets the answer; above it the 413 goes out at once (M246 writer), B223."""
        if length > DRAIN_LIMIT:
            self.close_connection = True
            self._status = 413
            self.server.note_refused(self.client_address[0], "too_large")
            guard.write_refusal(self.connection, 413, "too_large", html=False, close=False)
            return
        self.drain(length)
        self.send_json(413, {"result": "error", "message": "request too large"})

    def abort_connection(self) -> None:
        self.close_connection = True
        try:
            self.connection.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass

    def content_length(self) -> Optional[int]:
        try:
            n = int(self.headers.get("Content-Length", ""))
        except ValueError:
            return None
        return n

    # -- pages -------------------------------------------------------------------------------
    def favicon(self) -> None:
        self.send_bytes(200, FAVICON_SVG.encode("utf-8"), "image/svg+xml", {"Cache-Control": "max-age=86400"})

    def page_host(self) -> str:
        host = (self.headers.get("Host") or "").strip()
        if RX_HOST.match(host):
            return host
        return "%s:%d" % (self.app.primary or "<PC address>", self.app.cfg.port)

    def tv_redirect(self) -> None:
        self.send_redirect("/app/" + APK_NAME)

    def send_guide(self) -> None:
        path = getattr(self.app, "guide_path", None) or os.path.join(HERE, GUIDE_NAME)
        try:
            with open(path, "rb") as f:
                body = f.read()
        except OSError:
            return self.send_html_page(404, "No help page here", "This Ferry folder has no %s. Get the latest Ferry zip."
                                       % GUIDE_NAME)
        self.send_bytes(200, body, "text/html; charset=utf-8", {"Cache-Control": "no-store"})

    def get_app_page(self) -> None:
        if RX_FIRE_TV_UA.search(self.ua or ""):                    # Fire TV browser/Downloader -> the .apk (M11)
            return self.send_redirect("/app/" + APK_NAME)
        state, meta, _ = self.app.bundle.status()
        host = self.page_host()
        if state == "ok":
            button = ('<a class="btn" href="/app">Download Ferry for Android</a>'
                      '<p class="small">Ferry %s &middot; %s</p>' % (_h(meta["version_name"]), _h(fmt_size(meta["size"]))))
        elif state == "copying":
            button = '<p class="warn">%s.</p>' % _h(APP_COPYING)
        else:
            button = '<p class="warn">This Ferry folder has no app. Get the latest Ferry zip.</p>'
        body = (GET_APP_HTML.replace("{{BUTTON}}", button).replace("{{HOST}}", _h(host))
                .replace("{{APK}}", APK_NAME).replace("{{ABOUT}}", _h(ABOUT_LINE)).replace("{{NOTICES}}", _h(NOTICES_LINE)))
        self.send_bytes(200, body.encode("utf-8"), "text/html; charset=utf-8", {"Cache-Control": "no-store"})

    # -- app bundle ------------------------------------------------------------------------------
    def send_app(self) -> None:
        state, _meta, key = self.app.bundle.status()
        if state != "ok":
            if state == "copying":
                return self.send_html_page(404, "Try again in a moment", APP_COPYING)
            return self.send_html_page(404, "No app here", "No Ferry app in this Ferry folder.")
        self.send_file(self.app.bundle.apk, APK_NAME, APK_MIME, key[0], key[1], APK_NAME, APP_COPYING, ("app",))

    def api_app(self) -> None:
        state, meta, _ = self.app.bundle.status()
        if state == "ok":
            return self.send_json(200, dict(meta, url="/app/" + APK_NAME))
        if state == "copying":
            return self.send_json(404, {"result": "error", "message": APP_COPYING})
        return self.send_json(404, {"result": "error", "message": "no app bundled"})

    # -- API -------------------------------------------------------------------------------------
    def api_info(self) -> None:
        app = self.app
        state, meta, _ = app.bundle.status()
        self.send_json(200, {
            **({"id": app.device_id} if app.device_id else {}),                   # 2.3 (H248)
            "app": "ferry", "protocol": PROTOCOL, "version": VERSION, "name": app.pc_name,
            "device_type": "pc", "os": "windows" if IS_WIN else "linux",
            "capabilities": CAPABILITIES,
            "inbox_label": app.cfg.inbox_label, "outbox_label": app.cfg.outbox_label,
            "free_bytes": app.inbox.free_bytes(),
            "app_version_code": meta["version_code"] if state == "ok" else None,
            "time_ms": int(time.time() * 1000)})        # clock offset for the log review (M18)

    def api_logs(self) -> None:
        """POST /api/v1/logs (plan §2.3): new phone/TV log lines, stored per device (M8, M12)."""
        length = self.content_length()
        if length is None:
            self.close_connection = True
            return self.send_json(411, {"result": "error", "message": "Content-Length required"})
        if length < 0:
            self.close_connection = True
            return self.send_json(400, {"result": "error", "message": "bad Content-Length"})
        if length > LOG_UPLOAD_MAX:
            return self.too_large(length)
        body = b""
        try:
            while len(body) < length:
                b = self.rfile.read(length - len(body))
                if not b:
                    break
                body += b
        finally:
            self._nbytes += len(body)
        if len(body) < length:
            self.close_connection = True
            return
        try:
            text = body.decode("utf-8")
        except UnicodeDecodeError:
            return self.send_json(400, {"result": "error", "message": "log body is not UTF-8"})
        if not text.endswith("\n"):
            return self.send_json(400, {"result": "error", "message": "log body must be whole lines"})
        from_seq = parse_int(self.headers.get(LOG_FROM_HEADER))
        dev_id = (self.headers.get(DEVICE_ID_HEADER) or "").strip()
        try:
            stored, last = self.app.devlogs.append(self.device, dev_id, from_seq, text)
        except OSError as e:
            self._error = "can't store log: %s" % (e.strerror or e)
            return self.send_json(500, {"result": "error", "message": "The PC couldn't store the log"})
        self._outcome = "log %d line%s" % (stored, "" if stored == 1 else "s")
        self.send_json(200, {"ok": True, "stored": stored, "last_seq": last, "time_ms": int(time.time() * 1000)})

    def api_check(self) -> None:
        name = self.q.get("name", "")
        res = self.app.inbox.precheck(name, parse_int(self.q.get("size")), parse_int(self.q.get("mtime")))
        who = "from " + self.device
        if res.get("duplicate"):
            self.activity(who, "skipped", res["duplicate"], "already on PC")
            self.readable(readable_skipped(res["duplicate"], self.device))
        elif not res.get("ok"):
            self.activity(who, "FAILED", res.get("name", name) or name, "PC disk is full")
        self.send_json(200, res)

    def for_another_device(self) -> bool:
        """2.3 (rule 0, clause 2; CP322): X-Ferry-To names another device -> 409 before the body is read. The address
        of a device that is gone can belong to this PC now."""
        if not names.wrong_device(self.app.device_id, self.headers.get(TO_HEADER)):
            return False
        self.close_connection = True
        self.server.note_refused(self.client_address[0], "wrong_device")
        self.send_json(409, {"result": "error", "reason": "wrong_device", "message": "This is another device."})
        return True

    def api_check_batch(self) -> None:
        if self.for_another_device():
            return
        length = self.content_length()
        if length is None:
            self.close_connection = True
            return self.send_json(411, {"result": "error", "message": "Content-Length required"})
        if length < 0:
            self.close_connection = True
            return self.send_json(400, {"result": "error", "message": "bad Content-Length"})
        if length > CHECK_BATCH_MAX_BODY:
            return self.too_large(length)
        body = b""
        try:
            while len(body) < length:
                b = self.rfile.read(length - len(body))
                if not b:
                    break
                body += b
        finally:
            self._nbytes += len(body)
        if len(body) < length:
            self.close_connection = True
            return
        bad = {"result": "error", "message": "bad check-batch request"}
        try:
            req = json.loads(body.decode("utf-8"))
        except (ValueError, UnicodeDecodeError, RecursionError):
            return self.send_json(400, bad)
        files = req.get("files") if isinstance(req, dict) else None
        if not isinstance(files, list) or len(files) > CHECK_BATCH_MAX_ITEMS:
            return self.send_json(400, bad)
        items = []
        for it in files:
            if not isinstance(it, dict):
                return self.send_json(400, bad)
            n, s, mt = it.get("name"), it.get("size"), it.get("mtime")
            if not (isinstance(n, str) and n and _is_int(s) and s >= 0 and (mt is None or _is_int(mt))):
                return self.send_json(400, bad)
            items.append((n, s, mt))
        dest = self._destination(0)
        if dest is None:
            return
        res = dest[0].check_batch(items)
        for r in res["results"]:
            if r["duplicate"]:
                r.update(self._loc(dest[0].path, dest[3], r["duplicate"]))
        dups = sum(1 for r in res["results"] if r["duplicate"])
        batch = parse_batch(self.headers.get(BATCH_HEADER))
        if batch is not None:
            self.app.batches.checked(batch, self.device, self.client_address[0], dups,
                                     {it[0]: bool(r["duplicate"]) for it, r in zip(items, res["results"])})
        self.activity("from " + self.device, "checked", "%d file%s" % (len(items), "" if len(items) == 1 else "s"),
                      "%d already on PC" % dups)
        self.send_json(200, res)

    def _destination(self, drain: int):
        """2.2 (§8.3, X3): (Inbox, root kind, folder label or None, (root, parts) for `loc`) for the request's root/p; no root = the Ferry
        inbox (2.1). An unknown or refused destination is answered 409 bad_destination (never a silent redirect)
        after draining ``drain`` body bytes, and None is returned."""
        try:
            root, parts = fsapi.location(self)
            if not root and not parts:
                return self.app.inbox, "inbox", None, ("inbox", [])
            g = self.app.fsguard
            real = g.check_dest(root, parts)
            r = g.roots.get(root)
        except fsguard.FsError as e:
            msg = e.message if e.reason == "bad_destination" else fsguard.MSG_BAD_DEST
            self.activity("from " + self.device, "FAILED", "", "destination refused: %s" % msg)
            self.drain(drain)
            self.send_json(409, {"result": "error", "reason": "bad_destination", "message": msg})
            return None
        label = None if (r.kind == "inbox" and not parts) else " › ".join([r.label] + list(parts))
        return dest_inbox(self.app, real), r.kind, label, (root, parts)

    def _loc(self, folder: str, at, name: str) -> dict:
        """2.3: {"loc": …} for an answer, or {} when fs/hash couldn't find the file (then the phone won't offer to
        delete its original)."""
        try:
            loc = self.app.fsguard.loc(at[0], at[1], folder, name)
        except Exception as e:                      # the file is saved: never an error because of this
            self.app.console.error_once("loc: %s: %s" % (type(e).__name__, e))
            loc = None
        return {"loc": loc} if loc else {}

    def api_upload(self) -> None:
        if self.for_another_device():
            return
        app = self.app
        who = "from " + self.device
        batch = parse_batch(self.headers.get(BATCH_HEADER))
        ip = self.client_address[0]

        def batch_done(outcome: str, nbytes: int = 0, no_location: bool = False) -> None:
            if batch is not None:
                app.batches.completed(batch, self.device, ip, outcome, nbytes, no_location)
        length = self.content_length()
        if length is None:
            self.close_connection = True
            return self.send_json(411, {"result": "error", "message": "Content-Length required"})
        if length < 0:
            self.close_connection = True
            return self.send_json(400, {"result": "error", "reason": "bad_request", "message": "bad Content-Length"})
        name = self.q.get("name", "")
        size = parse_int(self.q.get("size"))
        mtime = parse_int(self.q.get("mtime"))
        trailer = (self.headers.get(TRAILER_HEADER) or "").strip().lower() == "trailer"   # 2.2 (S2, M209(1))
        if not name or (trailer and (size is None or size < 0 or size + TRAILER_LEN != length)) \
                or (not trailer and size is not None and size != length):
            self.drain(length)
            return self.send_json(400, {"result": "error", "reason": "bad_request", "message": "bad upload request"})
        if trailer:
            length = size
        body_len = length + (TRAILER_LEN if trailer else 0)
        dest = self._destination(body_len)
        if dest is None:
            batch_done("failed")
            return
        inbox, kind, dest_label, at = dest
        try:                                                       # 2.2 (M206(a)(b), M244(1))
            fsguard.FsGuard.check_dest_name(kind, name)
            fsguard.FsGuard.check_dest_name(kind, sanitize_name(name, inbox.path, inbox.is_win))
        except fsguard.FsError as e:
            self.activity(who, "FAILED", sanitize_name(name), e.message)
            batch_done("failed")
            self.drain(body_len)
            return self.send_json(409, {"result": "error", "reason": "bad_name", "message": e.message,
                                        "text": e.message})
        free = inbox.free_bytes()
        if free is not None and free < length + DISK_MARGIN:      # refuse early [CP3]
            sname = sanitize_name(name, inbox.path, inbox.is_win)
            if not any(st.st_size == length for _n, _p, st in inbox.family(sname)):   # likely resend [PB4]
                self.activity(who, "FAILED", sname, "PC disk is full")
                batch_done("failed")
                self.drain(length)
                return self.send_json(507, {"result": "error", "reason": "disk_full", "message": "PC disk is full"})
        app.tracker.begin()
        t0 = time.monotonic()
        try:
            res = inbox.receive(_CountingReader(self.rfile, self), body_len, name, mtime, trailer=trailer)
        except HashMismatch:
            sname = sanitize_name(name, inbox.path, inbox.is_win)
            self.activity(who, "FAILED", sname, "arrived damaged - not kept")
            self.readable("verify dir=up result=mismatch name=%s size=%d · from %s" % (log_field(sname), length, self.device))
            batch_done("failed")
            return self.send_json(422, {"result": "error", "reason": "hash_mismatch",
                                        "message": "The file arrived damaged. Nothing was kept - send it again."})
        except UploadAborted:
            self.activity(who, "stopped", sanitize_name(name), "cancelled or connection lost")
            self.close_connection = True
            batch_done("failed")
            return
        except DiskFull as e:
            self.activity(who, "FAILED", sanitize_name(name), "PC disk is full")
            batch_done("failed")
            self.drain(e.remaining)
            return self.send_json(507, {"result": "error", "reason": "disk_full", "message": "PC disk is full"})
        except TempCreateError as e:
            batch_done("failed")
            self.drain(e.remaining)
            if inbox is not app.inbox:                             # M212: the .part file is the writable test
                app.fsguard.forget_dest()
                self.activity(who, "FAILED", sanitize_name(name), "can't write into %s: %s" % (dest_label, e))
                return self.send_json(409, {"result": "error", "reason": "bad_destination",
                                            "message": "Ferry can't write into that folder any more."})
            self.activity(who, "FAILED", sanitize_name(name), "can't save: %s" % e)
            return self.send_json(500, {"result": "error", "message": "The PC couldn't save the file: %s" % e})
        except WriteError as e:
            self.activity(who, "FAILED", sanitize_name(name), "can't save: %s" % e)
            batch_done("failed")
            self.drain(e.remaining)
            return self.send_json(500, {"result": "error", "message": "The PC couldn't save the file: %s" % e})
        finally:
            app.tracker.end()
        dt = time.monotonic() - t0
        r = res["result"]
        if r == "skipped":
            self.activity(who, "skipped", res["saved_as"], "already on PC")
        elif r == "renamed":
            self.activity(who, "renamed", "%s -> %s" % (sanitize_name(name), res["saved_as"]), fmt_size(length))
        else:
            self.activity(who, "saved", res["saved_as"], ("%s  %s" % (fmt_size(length), fmt_speed(length, dt))).strip()
                          + (" to %s" % dest_label if dest_label else ""))
        res.update(self._loc(inbox.path, at, res["saved_as"]))     # 2.3 (plan §2.1)
        res["verified"] = trailer                                  # 2.2 (S2): the PC compared the phone's hash
        res["gps"] = "unknown"                                     # 2.2 (B12): what the saved file holds
        try:                                                       # 2.1 readable line + batch (L5, M10)
            probe = probe_file(os.path.join(inbox.path, res["saved_as"]))
            if probe is not None:
                res["gps"] = probe["gps"]
            if r == "skipped":
                self.readable(readable_skipped(res["saved_as"], self.device))
                batch_done("skipped")
            else:
                meta = phone_meta(self.headers)
                line, warning = readable_saved(res["saved_as"], length, dt, self.device, meta, probe,
                                               verified=trailer, dest=dest_label)
                self.readable(line)
                if warning:
                    self.readable(warning)
                batch_done("saved", length, without_location(meta, probe))
        except Exception as e:
            app.console.error_once("log line: %s: %s" % (type(e).__name__, e))
        self.send_json(200, res)

    # -- 2.2 explorer (design §8.4, S3): read only; every path comes from FsGuard.resolve -----------------------
    def fs_roots(self) -> None:
        fsapi.roots(self)

    def fs_list(self) -> None:
        fsapi.listing(self)

    def fs_file(self) -> None:
        fsapi.file(self, guess_type)

    def fs_hash(self) -> None:
        fsapi.hash_(self)

    def fs_shortcut(self) -> None:
        fsapi.shortcut(self)

    def fs_thumb(self) -> None:
        fsapi.thumb(self)

    def fs_search(self) -> None:
        fsapi.search(self)

    def fs_mkdir(self) -> None:
        fsapi.mkdir(self, sanitize_name)

    def api_pc_bundle(self) -> None:
        """2.2 (M1, design §6.5): the PC's own release zip (Ferry-PC.zip in its install folder or beside ferry.py)
        for the phone's setup server; 404 when there is none."""
        for folder in self.app.bundle_dirs:
            path = os.path.join(folder, PC_BUNDLE_NAME)
            try:
                st = os.stat(path)
            except OSError:
                continue
            if os.path.isfile(path):
                return self.send_file(path, PC_BUNDLE_NAME, "application/zip", st.st_size, st.st_mtime_ns,
                                      PC_BUNDLE_NAME, "There is no PC program to share.", ("bundle", path))
        self.not_found("There is no PC program to share.")

    def api_outbox(self) -> None:
        files = self.app.outbox.snapshot()
        self.send_json(200, {"files": [o.to_json() for o in files],
                             "total_size": sum(o.size for o in files),
                             "folders_ignored": len(self.app.outbox.folders)})

    def outbox_named_hash(self, id_: int) -> bool:
        of = self.app.outbox.get(id_)
        return of is not None and of.name == "hash"

    def outbox_hash(self, id_: int) -> None:
        """GET /api/v1/outbox/<id>/hash (2.2, S2/M209(2)): {"sha256","size","mtime_ns"} of the file as it is NOW,
        so the phone can tell "changed on the PC" from "damaged on the way". Cached by (path, size, mtime_ns)."""
        of = self.app.outbox.get(id_)
        gone = "That file is no longer in the outbox."
        if of is None or not self.app.outbox.contains(of.path):
            return self.not_found(gone)
        try:
            st = os.stat(of.path)
        except OSError:
            return self.not_found(gone)
        digest = self.app.inbox.file_hash(of.path)
        if digest is None:
            return self.not_found(gone)
        self.send_json(200, {"sha256": digest, "size": st.st_size, "mtime_ns": st.st_mtime_ns})

    def send_outbox_file(self, id_: int, name_part: Optional[str] = None) -> None:
        of = self.app.outbox.get(id_)
        gone = "That file is no longer in the outbox."
        if of is None or not self.app.outbox.contains(of.path):
            return self.not_found(gone)
        # Ids start again at 1 with every Ferry start: a list made before a restart must not fetch another
        # file under the old name, so a name in the URL has to be this file's name (audit S1).
        if name_part and unquote(name_part) != of.name:
            return self.not_found(gone)
        self.send_file(of.path, of.name, guess_type(of.name), of.size, of.mtime_ns, of.name, gone, ("outbox", of.id),
                       foreign=True)

    def send_file(self, path: str, name: str, ctype: str, expect_size: int, expect_mtime_ns: int,
                  log_name: str, gone_message: str, play_key, f=None, foreign: bool = False) -> None:
        """Shared sender for outbox files, the app and explorer files (Range, If-Range, HEAD, inline). `f`: a file
        the caller already opened read-only (2.2 fs/file). `foreign` (2.3, D§5.3): somebody's file and not Ferry's own:
        a browser may show it but runs nothing in it and doesn't guess its type."""
        app = self.app
        if f is None:
            try:
                f = open(path, "rb")
            except OSError:
                return self.not_found(gone_message)
        with f:
            st = os.fstat(f.fileno())
            if st.st_size != expect_size or st.st_mtime_ns != expect_mtime_ns:
                return self.not_found(gone_message)
            size = st.st_size
            etag = '"%d-%d"' % (size, st.st_mtime_ns)
            last_mod = formatdate(safe_ts(st.st_mtime), usegmt=True)
            rng_header = self.headers.get("Range")
            if_range = self.headers.get("If-Range")
            rng = parse_range(rng_header, size) if (not if_range or if_range.strip() in (etag, last_mod)) else None
            if rng == "invalid":
                return self.send_bytes(416, b"", "text/plain", {"Content-Range": "bytes */%d" % size})
            inline = self.q.get("inline") == "1"
            if rng:
                start, end = rng
                code, length = 206, end - start + 1
            else:
                start, code, length = 0, 200, size
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Disposition", content_disposition("inline" if inline else "attachment", name))
            self.send_header("Content-Length", str(length))
            self.send_header("Accept-Ranges", "bytes")
            if foreign:
                self.send_header("X-Content-Type-Options", "nosniff")
                self.send_header("Content-Security-Policy", "sandbox")
            self.send_header("ETag", etag)
            self.send_header("Last-Modified", last_mod)
            if rng:
                self.send_header("Content-Range", "bytes %d-%d/%d" % (start, start + length - 1, size))
            self.end_headers()
            if self._head:
                return
            playing = bool(rng_header) or inline
            who = "to " + self.device
            app.tracker.begin()
            t0 = time.monotonic()
            try:
                f.seek(start)
                left = length
                while left > 0:
                    b = f.read(min(CHUNK, left))
                    if not b:
                        raise ShortRead()
                    self.wfile.write(b)
                    self._nbytes += len(b)
                    left -= len(b)
            except ShortRead:
                self.activity(who, "FAILED", log_name, "file changed while sending")
                return self.abort_connection()
            except (ConnectionError, socket.timeout, TimeoutError, OSError) as e:
                if not playing:
                    self.activity(who, "cancelled", log_name)
                else:
                    self._outcome = "playing %s (connection closed)" % log_name
                self._error = "connection lost: %s" % type(e).__name__
                self.close_connection = True
                return
            finally:
                app.tracker.end()
            if playing:
                if app.tracker.first_play(play_key):
                    self.activity(who, "playing", log_name, fmt_size(size))
                else:
                    self._outcome = "playing %s" % log_name
            else:
                self.activity(who, "sent", log_name,
                              ("%s  %s" % (fmt_size(size), fmt_speed(size, time.monotonic() - t0))).strip())

    def send_zip(self) -> None:
        app = self.app
        ids = self.q.get("ids")
        if ids:
            files = [app.outbox.get(i) for i in (parse_int(x) for x in ids.split(",")) if i is not None]
            files = [o for o in files if o is not None]
        else:
            files = list(reversed(app.outbox.snapshot()))
        files = [o for o in files if app.outbox.contains(o.path)]
        if not files:
            return self.not_found("Nothing to zip - the outbox is empty.")
        length = zip_length(files)
        zname = "Ferry-%d-files.zip" % len(files)
        self.send_response(200)
        self.send_header("Content-Type", "application/zip")
        self.send_header("Content-Disposition", content_disposition("attachment", zname))
        self.send_header("Content-Length", str(length))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        if self._head:
            return
        who = "to " + self.device
        guard = GuardedWriter(self.wfile)
        app.tracker.begin()
        t0 = time.monotonic()
        try:
            zip_write(guard, zip_pairs(files), file_source)
        except (ZipAbort, OSError) as e:
            self._nbytes += guard.n
            if isinstance(e, ZipAbort):
                self.activity(who, "FAILED", zname, str(e))
            else:
                self.activity(who, "cancelled", zname)
                self._error = "connection lost: %s" % type(e).__name__
            return self.abort_connection()
        finally:
            app.tracker.end()
        self._nbytes += guard.n
        self.activity(who, "sent", zname, ("%s  %s" % (fmt_size(length), fmt_speed(length, time.monotonic() - t0))).strip())


def parse_range(header: Optional[str], size: int):
    """None = send whole file; (start, end) inclusive; 'invalid' = 416."""
    if not header:
        return None
    h = header.strip()
    if not h.lower().startswith("bytes="):
        return None
    spec = h[6:].strip()
    if "," in spec:
        return None
    a, sep, b = spec.partition("-")
    a, b = a.strip(), b.strip()
    if not sep:
        return None
    if a == "":
        if not b.isdigit():
            return None
        n = int(b)
        if n == 0 or size == 0:
            return "invalid"
        return (max(0, size - n), size - 1)
    if not a.isdigit() or (b and not b.isdigit()):
        return None
    start = int(a)
    end = int(b) if b else size - 1
    if b and end < start:
        return None
    if start >= size:
        return "invalid"
    return (start, min(end, size - 1))


def _h(s: str) -> str:
    return (s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
             .replace('"', "&quot;").replace("'", "&#39;"))


ERROR_PAGE = """<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Ferry - {{TITLE}}</title>
<link rel="icon" href="/favicon.svg"><style>body{font:18px system-ui,sans-serif;margin:0;padding:2rem;
background:#fff;color:#0f172a}@media(prefers-color-scheme:dark){body{background:#0f172a;color:#e2e8f0}}
a{color:#2563eb;font-weight:500}@media(prefers-color-scheme:dark){a{color:#60a5fa}}</style></head>
<body><h1>{{TITLE}}</h1><p>{{MESSAGE}}</p><p><a href="/">Back to Ferry</a></p></body></html>"""

GET_APP_HTML = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Get the Ferry app</title>
<link rel="icon" href="/favicon.svg">
<style>
body{font:20px/1.45 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;margin:0;background:#fff;color:#0f172a}
header{background:#1d4ed8;color:#fff;padding:1.2rem 1.5rem}
header h1{margin:0;font-size:1.6rem}
main{max-width:46rem;margin:0 auto;padding:1.2rem 1.5rem 2rem}
.btn{display:block;text-align:center;background:#1d4ed8;color:#fff;text-decoration:none;font-weight:600;
font-size:1.3rem;padding:1.1rem 1rem;border-radius:.8rem;margin:.6rem 0 .3rem}
.btn:focus,.btn:hover{outline:4px solid #fbbf24;outline-offset:3px}
.small{color:#475569;font-size:.95rem;text-align:center;margin:.2rem 0 1rem}
.warn{background:#fef3c7;color:#78350f;border-radius:.6rem;padding:.9rem 1rem;font-weight:500}
h2{font-size:1.2rem;margin:1.6rem 0 .4rem}
ol{padding-left:1.4rem;margin:.3rem 0}
code{background:#e2e8f0;border-radius:.3rem;padding:.05rem .35rem;font-size:1.05em}
footer{max-width:46rem;margin:0 auto;padding:0 1.5rem 1.5rem;color:#475569;font-size:.85rem}
footer p{margin:.2rem 0}
@media(prefers-color-scheme:dark){body{background:#0f172a;color:#e2e8f0}.small,footer{color:#94a3b8}
code{background:#1e293b}.warn{background:#451a03;color:#fde68a}}
</style>
</head>
<body>
<header><h1>Get the Ferry app</h1></header>
<main>
{{BUTTON}}
<h2>On your phone</h2>
<ol>
<li>Tap <b>Download Ferry for Android</b>.</li>
<li>Open the downloaded file. If Android asks, allow your browser to install apps.</li>
<li>Open Ferry.</li>
</ol>
<h2>On Fire TV</h2>
<p>In the Downloader app, enter <code>{{HOST}}/tv</code></p>
<p class="small">(the full address is <code>http://{{HOST}}/app/{{APK}}</code>)</p>
<p><a href="/guide">Help with pictures</a></p>
</main>
<footer><p>{{ABOUT}}</p><p>{{NOTICES}}</p></footer>
</body>
</html>
"""


# =============================================================================================
# Startup
# =============================================================================================

RULE = "  " + "─" * 62


def install_lines(url: str, qr_lines: List[str]) -> List[str]:
    """The QR block and the install addresses (start-up until the first phone, and key A)."""
    lines = []
    if qr_lines:
        lines.append("  First time? Scan to install the Ferry app:")
        lines.extend(qr_lines)
    else:
        lines.append("  (QR code unavailable - qrcodegen.py is missing)")
    lines.extend(address_lines(url))
    return lines


def address_lines(url: str) -> List[str]:
    hostport = url.split("//", 1)[-1].rstrip("/")
    return ["  App page:  http://%s/app" % hostport,
            "  Fire TV:   in Downloader enter http://%s%s" % (hostport, TV_PATH)]


def build_banner(cfg: Config, url: Optional[str], qr_lines: List[str], outbox_count: int,
                 app_line: str, show_qr: bool = True, keys: bool = False) -> List[str]:
    """url = the Get-the-app page, http://<ip>:<port>/ (the QR code encodes exactly this).
    show_qr: False once the first phone has connected (M9); keys: the A/Z console keys work (Windows)."""
    lines = ["  FERRY  is running" + " " * 24 + "v" + VERSION, "  " + ABOUT_LINE]
    if url and show_qr:
        lines.extend(install_lines(url, qr_lines))
    elif url:
        if keys:
            lines.append("  To add a phone or TV press A")
        lines.extend(address_lines(url))
    else:
        lines.append("  No network connection found - connect to Wi-Fi, then restart Ferry.")
    lines.append("  Inbox:  %s     Outbox: %s (%d file%s)" % (
        cfg.inbox_label, cfg.outbox_label, outbox_count, "" if outbox_count == 1 else "s"))
    lines.append("  " + app_line)
    lines.append("  Keep this window open. Ctrl+C to stop.   Help: Ferry-Guide.html" +
                 ("   Z = zip logs to send for help" if keys else ""))
    lines.append(RULE)
    return lines


def app_banner_line(state: str, meta: Optional[dict]) -> str:
    if state == "ok":
        return "App: Ferry %s is ready for your phone and TV" % meta["version_name"]
    if state == "copying":
        return "! " + APP_COPYING
    return "! No app in this folder (%s) - get the full Ferry zip" % os.path.join("app", APK_NAME)


def build_extras(cfg: Config, url: Optional[str], others: List[str], last_ip: Optional[str],
                 primary: Optional[str], port: int) -> List[str]:
    out = []
    if primary and last_ip and primary != last_ip:
        out.append("  ! Your PC's address changed (was %s). The Ferry app finds it by itself;" % last_ip)
        out.append("    if not, enter %s in Ferry > Settings." % primary)
    if others and primary and not primary.startswith("192.168."):
        out.append("  If the phone can't connect, try: " + "  ".join("http://%s:%d" % (o, port) for o in others[:3]))
    if cfg.onedrive_outbox:
        out.append("  ! Your Desktop syncs to OneDrive - big files in the outbox also upload to the cloud.")
        out.append("    (Advanced: start with --outbox to choose another folder.)")
    if cfg.first_run:
        out.append("  First run - welcome! Files from your phone go to:  " + cfg.inbox)
        out.append("  To send files to your phone or TV, put them in:      " + cfg.outbox)
    return out


def bind_server(port: int, app: Optional[AppContext], exclusive: bool = IS_WIN,
                probe=None, retry_seconds: float = 5.0) -> FerryServer:
    deadline = time.monotonic() + retry_seconds
    while True:
        try:
            return FerryServer(("0.0.0.0", port), FerryHandler, app=app, exclusive=exclusive)
        except OSError as e:
            winerr = getattr(e, "winerror", None)
            if winerr == 10013 or (winerr is None and e.errno == errno.EACCES):
                if IS_WIN or winerr == 10013:
                    raise FatalError("Windows has reserved port %d (often Hyper-V/WSL).\n  %s" % (port, port_hint(port + 35)))
                raise FatalError("Permission denied for port %d. Start Ferry with:  ./ferry.sh --port %d"
                                 % (port, port + 35))
            if winerr == 10048 or e.errno == errno.EADDRINUSE:
                if (probe or probe_ferry)(port):
                    err = FatalError("Ferry is already running in another window (port %d)." % port)
                    err.running = True               # 2.2 (design §9.1): main() asks it to open its window
                    raise err
                if time.monotonic() < deadline:
                    time.sleep(1.0)
                    continue
                raise FatalError("Port %d is used by another program.\n  %s" % (port, port_hint(port + 35)))
            raise FatalError("Can't start the server on port %d: %s" % (port, e))


def show_install(console: Console, url: Optional[str]) -> None:
    """Key A: the QR code and the install addresses again (U6)."""
    if not url:
        console.print("  No network connection found - connect to Wi-Fi, then restart Ferry.")
        return
    for line in install_lines(url, qr_console_lines(url, console.ansi)):
        console.print(line)


def zip_logs_to_console(console: Console, logs_dir: str, reqlog: Optional[RequestLog] = None) -> Optional[str]:
    """Key Z (L7): zip the logs folder, print where the zip is."""
    console.note("Zipping the logs...")
    try:
        if reqlog is not None:
            reqlog.flush_polls()
        path = zip_logs(logs_dir)
    except Exception as e:
        console.note("! Couldn't zip the logs: %s" % e)
        return None
    console.note("Logs to send for help: " + path)
    return path


def probe_ferry(port: int) -> bool:
    try:
        import http.client
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=1.5)
        c.request("GET", "/api/v1/info")
        r = c.getresponse()
        ok = r.status == 200 and json.loads(r.read().decode("utf-8")).get("app") == "ferry"
        c.close()
        return ok
    except Exception:
        return False


def page_url(primary: Optional[str], port: int) -> Optional[str]:
    return "http://%s:%d/" % (primary, port) if primary else None


class TempFolders:
    """2.2 (CP229, H181): chosen folders that may hold a leftover .ferry-*.part. A folder is added (atomic write of
    data/temp-folders.json) before the first temp file Ferry makes in it; at every start each listed folder gets the
    inbox's cleanup_temps and the list is emptied."""

    def __init__(self, path: str):
        self.path = path
        self.lock = threading.Lock()
        self.folders: List[str] = self._read()

    def _read(self) -> List[str]:
        try:
            with open(self.path, encoding="utf-8") as f:
                data = json.load(f)
            folders = data.get("folders") if isinstance(data, dict) else None
            return [x for x in folders if isinstance(x, str)] if isinstance(folders, list) else []
        except (OSError, ValueError):
            return []

    def _write(self) -> None:
        tmp = self.path + ".tmp"
        try:
            os.makedirs(os.path.dirname(self.path) or ".", exist_ok=True)
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump({"folders": self.folders}, f)
                f.flush()
                try:
                    os.fsync(f.fileno())
                except OSError:
                    pass
            os.replace(tmp, self.path)
        except OSError:
            unlink_quiet(tmp)

    def add(self, folder: str) -> None:
        with self.lock:
            if folder in self.folders:
                return
            self.folders.append(folder)
            self._write()

    def cleanup(self, is_win: bool = IS_WIN) -> int:
        """Start-up: remove .ferry-*.part files (regular files only) from each listed folder; empty the list."""
        with self.lock:
            folders, self.folders = list(self.folders), []
            n = 0
            for folder in folders:
                if os.path.isdir(folder):
                    n += Inbox(folder, is_win=is_win, recreate=False).cleanup_temps()
            if folders or os.path.exists(self.path):
                self._write()
            return n


def dest_inbox(app: "AppContext", real: str) -> "Inbox":
    """2.2 (§8.3): one Inbox per destination folder (LRU of 16), so dedup, family, never-overwrite and the per-folder
    lock work per folder; the Ferry inbox itself is always app.inbox."""
    key = os.path.normcase(os.path.realpath(real))
    if key == os.path.normcase(os.path.realpath(app.inbox.path)):
        return app.inbox
    with app.dest_lock:
        ib = app.dest_inboxes.get(key)
        if ib is None:
            ib = Inbox(real, app.inbox.log, app.inbox.is_win, umask=app.inbox.umask,
                       free_override=app.inbox.free_override, before_temp=app.temp_folders.add, recreate=False)
            app.dest_inboxes[key] = ib
            while len(app.dest_inboxes) > DEST_INBOXES:
                app.dest_inboxes.popitem(last=False)
        else:
            app.dest_inboxes.move_to_end(key)
        return ib


def receive_from_peer(app: AppContext, rfile, length: int, name: str, mtime_ms: Optional[int],
                      expected: Callable[[], str]) -> dict:
    """2.3 (design 5.1): a file that peer.py fetches goes the way of every arriving file; errors as PeerError."""
    inbox = app.inbox
    free = inbox.free_bytes()
    if free is not None and free < length + DISK_MARGIN:
        raise peer.PeerError("disk_full")
    try:
        return inbox.receive(rfile, length, name, mtime_ms, expected=expected)
    except HashMismatch:
        raise peer.PeerError("hash_mismatch")
    except UploadAborted:
        raise peer.PeerError("gone", "cut")
    except DiskFull:
        raise peer.PeerError("disk_full")
    except WriteError as e:
        raise peer.PeerError("not_saved", text=str(e))


def make_app(cfg: Config, console: Console, primary: Optional[str], is_win: bool = IS_WIN,
             app_dir: Optional[str] = None, free_override: Optional[int] = None,
             reqlog: Optional[RequestLog] = None, logs_dir: Optional[str] = None,
             state: Optional[State] = None, guide_path: Optional[str] = None,
             homenets: Optional["homenet.HomeNets"] = None, data_dir: Optional[str] = None,
             fs_test_root: Optional[str] = None, device_id: Optional[str] = None, test_peers=(),
             drive_run: Optional["portable.Portable"] = None) -> AppContext:
    pc_name = names.default_name()
    app = AppContext(cfg=cfg, console=console, primary=primary, primary_url=page_url(primary, cfg.port),
                     pc_name=pc_name, device_id=device_id, reqlog=reqlog, state=state, guide_path=guide_path or os.path.join(HERE, GUIDE_NAME),
                     portable=drive_run)                     # 2.3 Ph60: None = not run from a pen drive

    def batch_line(text, ip, device):
        if app.reqlog is not None:
            app.reqlog.event(text, ip, device)
    app.batches = BatchSummary(batch_line)

    def event_line(text):
        if app.reqlog is not None:
            app.reqlog.event(text)
    app.refused_log = guard.RefusedLog(event_line)                 # 2.2: `refused` lines, rate-limited (§7.1)
    # 2.2 (S1): tests get "this PC only, plus loopback" unless they pass their own rule; main() passes the real one.
    app.homenets = homenets if homenets is not None else homenet.HomeNets(adapters=[])

    def inbox_log(area, verb, name="", detail=""):
        console.log(area, verb, name, detail)
        if area == "inbox" and app.reqlog is not None:
            app.reqlog.event(detail or verb)
    app.inbox = Inbox(cfg.inbox, inbox_log, is_win, free_override=free_override)
    app.outbox = Outbox(cfg.outbox, console.log, is_win,
                        url_base=lambda: app.primary_url or "http://<PC address>:%d" % cfg.port)
    app.tracker = TransferTracker(console.note, is_win)
    app.peers = peer.Peers(lambda: {"id": app.device_id, "name": app.pc_name}, app.homenets, test_peers)   # 2.3 Ph39
    app.peer_jobs = peer.PeerJobs(app.peers.client, lambda *a: receive_from_peer(app, *a), app.tracker, event_line)
    app.plays = None                                                # 2.3 CI only: tools/phone_peer.py
    app.bundle = AppBundle(app_dir or APP_DIR)
    app.devlogs = DeviceLogStore(logs_dir or os.path.join(DATA_DIR, LOGS_DIR_NAME), is_win, note=console.note)
    app.logs_dir = logs_dir or os.path.join(DATA_DIR, LOGS_DIR_NAME)
    win = is_win and IS_WIN
    app.fsguard = fsguard.FsGuard(                                  # 2.2 explorer (§8.1-§8.2)
        fsguard.RootsTable(lambda: [r for r in fsguard.build_roots(cfg.inbox, cfg.outbox, is_win=win, known=win_known_folder,
                                                                   test_root=fs_test_root)
                                    if drive_run is None or r.kind != "inbox" or os.path.isdir(r.path)]),   # Ph60: made with its first file
        fsguard.default_blocked(HERE) + (drive_run.blocked() if drive_run else []))
    app.temp_folders = TempFolders(os.path.join(data_dir or DATA_DIR, drive_run.temp_list if drive_run else TEMP_FOLDERS_NAME))   # 2.2 (CP229)
    app.thumbs = None                                               # Ph33: main() starts it on Windows only
    app.dest_inboxes = collections.OrderedDict()
    app.dest_lock = threading.Lock()
    app.bundle_dirs = [HERE, os.path.dirname(HERE)]                 # 2.2 (M1): install folder or beside ferry.py
    # 2.2 the Ferry window (design §9.2): settings file, recent transfers, /local/* routes
    app.version = VERSION
    app.recent = local_api.Recent()
    app.reqlog_event = event_line
    app.config_path = os.path.join(data_dir or DATA_DIR, config.CONFIG_NAME)
    app.config, app.config_problems = config.defaults(), []
    app.config["_file"] = "missing"
    app.config_mtime = None
    app.windowless = False
    app.drive = drive.DriveJob(HERE, lambda: app.bundle.status()[0] == "ok", event_line)      # 2.3 Ph43 (D§11.1)
    app.local = local_api.LocalWindow(app, {
        "open_window": lambda: "none", "quit": lambda: None, "restart": lambda: None,
        "can_restart": lambda: app.windowless,
        "zip_logs": lambda: zip_logs_to_console(console, app.logs_dir, app.reqlog),
        "open_folder": lambda path: open_folder(path if drive_run is None or os.path.isdir(path) else os.path.dirname(path)),
        "change_folder": lambda which, real: change_folder(app, which, real, save=True),
        "save_settings": lambda new, changed: save_settings(app, new, changed),
        "check_network": app.homenets.refresh,
        "qr_matrix": qr_matrix,
        "size_speed": lambda n, s: ("%s  %s" % (fmt_size(n), fmt_speed(n, s))).strip(),      # 2.3 Ph40
        "status_extra": lambda: window_status_extra(app),
        "old_ferry": lambda: old_ferry_found(app),                       # 2.2 Ph26c (M207(6))
        "migrate": lambda src: migrate_old_ferry(app, src),
        "add_old_ferry": lambda path: add_old_ferry(app, path),          # B335: chosen in the window
        "setup_done": lambda: first_run_done(app),
        "check_updates": lambda: start_update(app, "check"),            # 2.2 Ph31 (design §9.3)
        "install_update": lambda: start_update(app, "install"),
    })
    app.last_request = time.time()
    app.updater = updater.Updater(VERSION, None, data_dir or DATA_DIR, event_line, quit=lambda: None,
                                  busy=lambda: app.tracker.active > 0 or app.drive.busy(), last_request=lambda: app.last_request)
    return app


def install_dir(folder: str = None) -> Optional[str]:
    """Ph31: the install folder of an installed copy (<install>\\app-<ver>\\ferry.py), else None."""
    folder = folder or HERE
    return os.path.dirname(os.path.normpath(folder)) if paths.installed(folder) else None


def start_update(app: AppContext, what: str) -> dict:
    """Ph31: "Check now" / Install from the window or the tray, on their own thread; returns the state now."""
    u = app.updater
    if what == "check":
        threading.Thread(target=u.check, args=("now",), name="ferry-update-check", daemon=True).start()
        return dict(u.snapshot(), state="checking")
    threading.Thread(target=u.install, name="ferry-update-install", daemon=True).start()
    return dict(u.snapshot(), state="installing")


def sync_runkey(app: AppContext, is_win: bool = IS_WIN, reg=None) -> Optional[str]:
    """2.2 (design §9.1, CP231): Start with Windows = the Run key of the running layout. Only while the settings
    file exists (written by the person in the window, or by the Ph26c first-run setup), so a 2.1-style copy
    started from Ferry.bat never starts with Windows by itself [B275]."""
    if not is_win or app.portable or app.config.get("_file") != "ok":      # 2.3 Ph60: never from a pen drive
        return None
    result = desktop.sync_run_key(bool(app.config.get("start_with_windows", True)),
                                  desktop.run_command(os.path.join(HERE, "ferry.py")), reg=reg)
    if result != "ok":
        app.reqlog_event("runkey result=%s" % result)
    return result


def use_name(app: AppContext) -> None:
    """2.3 (B2): the name of the settings counts at once in info, discovery and the window."""
    app.pc_name = app.config.get("name") or names.default_name()


def save_settings(app: AppContext, new: dict, changed: List[str]) -> None:
    if app.portable is None or app.portable.writable:                 # 2.3 Ph60: else only in memory
        config.save_config(app.config_path, new)
    app.config = dict(new, _file="ok")
    use_name(app)
    app.config_mtime = config.file_mtime(app.config_path)
    if "start_with_windows" in changed:
        sync_runkey(app)


def change_folder(app: AppContext, which: str, real: str, save: bool) -> None:
    """The inbox or outbox changed in the window (M244(2) already checked): saved, then used at once."""
    if save:
        new = dict(app.config)
        new[which] = real
        save_settings(app, new, [which])
    cfg = app.cfg
    if which == "inbox":
        old = app.inbox
        app.inbox = Inbox(real, old.log, old.is_win, umask=old.umask, free_override=old.free_override)
        app.inbox.flip_hash = getattr(old, "flip_hash", 0)
        cfg.inbox = cfg.inbox_label = real
    else:
        old = app.outbox
        new_out = Outbox(real, old.log, old.is_win, url_base=old.url_base)
        new_out.start_scan()
        cfg.outbox = cfg.outbox_label = real
        app.outbox = new_out
        old.stop()
        threading.Thread(target=new_out.run, name="ferry-outbox", daemon=True).start()
    app.fsguard.roots.refresh()
    app.fsguard.forget_dest()
    app.console.note("%s is now %s" % ("Inbox" if which == "inbox" else "Outbox", real))


def load_settings(path: str, drive_run: Optional["portable.Portable"]) -> Tuple[dict, List[str]]:
    conf, problems = config.load_config(path, fsguard.dest_rule)
    if drive_run is None:
        return conf, problems
    return (portable.settings(conf, config.defaults()),               # 2.3 Ph60: no folder, name or port of another PC
            ([p for p in problems if "'log_detail'" in p or conf.get("_file") == "invalid"]
             + ([] if drive_run.writable else [portable.MSG_READ_ONLY])))


def reread_config(app: AppContext) -> bool:
    """Design §9.2: the hand-editable file is read again when its mtime changes (checked on each window poll)."""
    m = config.file_mtime(app.config_path)
    if m == app.config_mtime:
        return False
    app.config_mtime = m
    conf, problems = load_settings(app.config_path, app.portable)
    app.config, app.config_problems = conf, problems
    use_name(app)
    for line in problems:
        app.reqlog_event(line)
    for which in ("inbox", "outbox"):
        want = conf.get(which)
        cur = getattr(app.cfg, which)
        if want and os.path.isdir(want) and os.path.normcase(os.path.realpath(want)) != os.path.normcase(os.path.realpath(cur)):
            try:
                change_folder(app, which, want, save=False)
            except Exception as e:
                app.config_problems.append("Ferry can't use %s: %s" % (want, e))
    sync_runkey(app)
    return True


def window_status_extra(app: AppContext) -> dict:
    reread_config(app)
    if app.portable is not None:                 # 2.3 Ph60: no setup, no start-up entry, no update from here
        return {"about": ABOUT_LINE, "notices": NOTICES_LINE, "can_restart": False, "can_start_with_windows": False,
                "first_run": False, "old_ferry": [], "update": {"state": "idle", "message": portable.MSG_UPDATE}, "portable": True,
                "drive": {"state": "idle", "can": False},          # a drive is made by one's own PC
                "net_hint": app.portable.hint(any(ip != "127.0.0.1" for ip in app.tracker.last_seen_copy()))}
    return {"about": ABOUT_LINE, "notices": NOTICES_LINE, "can_restart": app.windowless,
            "can_start_with_windows": IS_WIN, "first_run": app.config.get("_file") == "missing",
            "old_ferry": old_ferry_found(app) if app.config.get("_file") == "missing" else [],
            "net_hint": net_hint(app), "update": app.updater.snapshot()}


NET_HINT_AFTER_S = 600
NET_HINTS = {
    "firewall": "Phones can't reach this PC yet - Windows Firewall may be blocking Ferry. Open Windows Security, "
                "Firewall & network protection, Allow an app through firewall, and tick Private next to Python.",
    "public_network": "Phones can't reach this PC yet - Windows treats this Wi-Fi as a Public network and blocks "
                      "them. Open Settings, Network & internet, Wi-Fi, choose this network and set it to Private.",
}


def net_hint(app: AppContext, now=time.time, category=None, is_win: bool = IS_WIN) -> str:
    """2.2 Ph26c (M207(4)): while no phone/TV has reached Ferry, the Status page names the likely blocker: a Public
    network profile (read once with Get-NetConnectionProfile in the background; may fail -> only the time rule) or,
    10 min after the first-run setup, the firewall. Logged once per kind: net.hint shown=<kind>."""
    if not is_win:
        return ""
    if not getattr(app, "net_category_asked", False) and getattr(app, "primary", None):
        app.net_category_asked = True
        ask = category or win_network_category
        threading.Thread(target=lambda: setattr(app, "net_category", ask(app.primary)), daemon=True).start()
    if any(ip != "127.0.0.1" for ip in app.tracker.last_seen_copy()):
        return ""
    kind = None
    if getattr(app, "net_category", None) == "Public":
        kind = "public_network"
    elif getattr(app, "setup_done_at", None) and now() - app.setup_done_at >= NET_HINT_AFTER_S:
        kind = "firewall"
    if kind and getattr(app, "net_hint_logged", None) != kind:
        app.net_hint_logged = kind
        app.reqlog_event("net.hint shown=%s" % kind)
    return NET_HINTS[kind] if kind else ""


def old_ferry_found(app: AppContext) -> List[str]:
    """2.2 Ph26c (M207(6), B326): the 2.1 folders the install step found (data\\migrate-found.json), still there."""
    import setup_win
    path = os.path.join(os.path.dirname(app.config_path), setup_win.FOUND_NAME)
    found = (setup_win.read_json(path) or {}).get("found")
    return [p for p in found if isinstance(p, str) and setup_win.is_old_ferry(p)] if isinstance(found, list) else []


def add_old_ferry(app: AppContext, path: str) -> None:
    """B335: a 2.1 folder the person chose in the window joins data\\migrate-found.json (first, no duplicate)."""
    import setup_win
    found_path = os.path.join(os.path.dirname(app.config_path), setup_win.FOUND_NAME)
    found = (setup_win.read_json(found_path) or {}).get("found")
    found = [p for p in found if isinstance(p, str)] if isinstance(found, list) else []
    key = os.path.normcase(os.path.realpath(path))
    found = [path] + [p for p in found if os.path.normcase(os.path.realpath(p)) != key]
    os.makedirs(os.path.dirname(found_path), exist_ok=True)
    setup_win.write_json(found_path, {"found": found})


def migrate_old_ferry(app: AppContext, src: str) -> int:
    """Copy (never move) the old Ferry's state, settings and logs into data\\, then read the settings again (their
    inbox/outbox pass the destination rule there, CP233)."""
    import setup_win
    n = setup_win.copy_old_ferry(src, os.path.dirname(app.config_path))
    app.reqlog_event("migrate result=ok items=%d" % n)
    app.config_mtime = -1.0
    reread_config(app)
    return n


def first_run_done(app: AppContext) -> None:
    import setup_win
    app.setup_done_at = time.time()          # M207(4): the 10-min firewall rule starts here
    try:
        os.remove(os.path.join(os.path.dirname(app.config_path), setup_win.FOUND_NAME))
    except OSError:
        pass


def window_url(port: int) -> str:
    return "http://127.0.0.1:%d/local/" % port


def take_over_older(port: int, log: Callable[[str], None], folder: str = HERE, version: str = VERSION,
                    fetch=None, post_quit=None, sleep=time.sleep, tries: int = 40) -> bool:
    """CX1: right after an update an older copy of Ferry can still get the port first (a start that overlapped the
    update). The installed current version then asks it to quit and takes over instead of handing over to it. True =
    the port is free now. A newer or equal Ferry, or a copy that isn't the installed current one, changes nothing."""
    if not paths.installed(folder):
        return False
    folder = os.path.normpath(folder)
    cur = updater.read_json(os.path.join(os.path.dirname(folder), "current.json")) or {}
    fetch = fetch or local_info_version
    running = fetch(port)
    if cur.get("app") != os.path.basename(folder) or not updater.is_newer(version, running):
        return False
    if post_quit is None:
        import setup_win
        post_quit = setup_win.post_quit
    post_quit(port)
    for _ in range(tries):
        if fetch(port) is None:
            log("update step=take_over result=ok from=%s to=%s" % (running, version))
            return True
        sleep(0.25)
    log("update step=take_over result=failed from=%s to=%s" % (running, version))
    return False


def ask_running_to_open(port: int) -> bool:
    """Design §9.1: a second start asks the running Ferry to open its window (POST /local/open, no token)."""
    try:
        import http.client
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
        c.request("POST", "/local/open", body=b"{}", headers={"Host": "127.0.0.1:%d" % port,
                                                              "Content-Type": "application/json"})
        r = c.getresponse()
        r.read()
        c.close()
        return r.status == 200
    except Exception:
        return False


_first_phone_lock = threading.Lock()


def note_first_phone(app: AppContext, ip: str, headers, ua: str) -> bool:
    """M9: the first Ferry phone app seen from the network hides the QR from the next start on; persisted."""
    state = getattr(app, "state", None)
    if state is None or state.data.get("first_phone_seen") or not is_first_phone(ip, headers, ua):
        return False
    with _first_phone_lock:
        if state.data.get("first_phone_seen"):
            return False
        state.data["first_phone_seen"] = True
        state.save()
    return True


def install_hooks(console: Console) -> None:
    def thook(args):
        if issubclass(args.exc_type, (ConnectionError, socket.timeout, TimeoutError)):
            return
        console.error_once("%s in %s: %s" % (args.exc_type.__name__, getattr(args.thread, "name", "?"), args.exc_value))

    def uhook(u):
        console.error_once("ignored %s: %s" % (type(u.exc_value).__name__, u.exc_value))

    threading.excepthook = thook
    sys.unraisablehook = uhook


def _discovery_port(v: str):
    if v == "off":
        return None
    n = int(v)
    if not 0 <= n <= 65535:
        raise ValueError(v)
    return n


def _test_peers(v: str) -> List[Tuple[str, int]]:
    out = []
    for one in filter(None, v.split(",")):
        host, _, port = one.rpartition(":")
        out.append((str(ipaddress.IPv4Address(host)), int(port)))
    return out


def parse_args(argv=None):
    p = argparse.ArgumentParser(
        prog="ferry", description="Ferry - move files between your phone / Fire TV and this PC over Wi-Fi.",
        epilog="Get the Ferry app: open the address shown when Ferry starts (scan the QR code).")
    p.add_argument("--port", type=int, default=None, help="port to use (default %d)" % DEFAULT_PORT)
    p.add_argument("--background", action="store_true", help="start quietly in the tray (Start with Windows)")
    p.add_argument("--no-open", action="store_true", help="never open the outbox folder")
    p.add_argument("--inbox", help="advanced: folder for files from the phone (used exactly as given)")
    p.add_argument("--outbox", help="advanced: folder offered to the phone/TV (used exactly as given)")
    p.add_argument("--install-desktop", action="store_true", help="Linux: add Ferry to the app menu")
    p.add_argument("--selftest", action="store_true", help="check this PC and write ferry-selftest.txt")
    p.add_argument("--version", action="version", version="Ferry " + VERSION)
    # Hidden test hooks [B24] [CP4]: not in --help or the README.
    p.add_argument("--portable", action="store_true", help=argparse.SUPPRESS)   # 2.3 Ph60: portable.py on a pen drive
    p.add_argument("--discovery-port", type=_discovery_port, default=DISCOVERY_PORT, help=argparse.SUPPRESS)
    p.add_argument("--data-dir", default=None, help=argparse.SUPPRESS)
    p.add_argument("--test-free-bytes", type=int, default=None, help=argparse.SUPPRESS)
    p.add_argument("--app-dir", default=None, help=argparse.SUPPRESS)
    # 2.2 CI-only flags (CP237, CP250): refused unless FERRY_CI=1, and always in a packaged copy (version.json).
    p.add_argument("--test-adapters", choices=["none"], default=None, help=argparse.SUPPRESS)
    p.add_argument("--test-flip-hash", type=int, choices=[1, 2], default=None, help=argparse.SUPPRESS)
    p.add_argument("--test-id", default=None, help=argparse.SUPPRESS)           # 2.3 (CP321): several Ferrys on one host
    p.add_argument("--test-peers", type=_test_peers, default=None, help=argparse.SUPPRESS)   # 2.3 Ph39 (CP320)
    p.add_argument("--device-type", choices=["phone"], default=None, help=argparse.SUPPRESS)  # 2.3 Ph39 (CP313) ...
    p.add_argument("--test-close-after", type=int, default=None, help=argparse.SUPPRESS)      # ... and how it misbehaves
    p.add_argument("--test-busy", type=int, default=None, help=argparse.SUPPRESS)
    p.add_argument("--test-slow-hash", type=float, default=None, help=argparse.SUPPRESS)
    p.add_argument("--test-note", default=None, help=argparse.SUPPRESS)
    p.add_argument("--test-drive", default=None, help=argparse.SUPPRESS)        # 2.3 Ph43: this folder is a pen drive
    p.add_argument("--fs-test-root", default=None, help=argparse.SUPPRESS)      # Ph25b (CP217): explorer drive "T"
    a = p.parse_args(argv)
    if a.portable and (a.data_dir or a.selftest or a.install_desktop):
        p.error("--portable goes with none of --data-dir, --selftest, --install-desktop")
    if a.port is not None and not (0 <= a.port <= 65535):
        p.error("port must be 1-65535")
    phone = [("--test-close-after", a.test_close_after), ("--test-busy", a.test_busy),
             ("--test-slow-hash", a.test_slow_hash), ("--test-note", a.test_note)]
    used = [f for f, v in [("--test-adapters", a.test_adapters), ("--test-flip-hash", a.test_flip_hash),
                           ("--fs-test-root", a.fs_test_root), ("--test-id", a.test_id), ("--test-peers", a.test_peers),
                           ("--test-drive", a.test_drive), ("--device-type", a.device_type)] + phone if v is not None]
    if used and not ci_flags_allowed():
        p.error("%s is a test switch for Ferry's own checks only" % ", ".join(used))
    if a.test_id is not None and not names.id_ok(a.test_id):
        p.error("--test-id is 16 characters of 0-9 a-f")
    if a.device_type is None and any(v is not None for _f, v in phone):
        p.error("%s need --device-type phone" % ", ".join(f for f, v in phone if v is not None))
    if a.device_type is not None and not (a.fs_test_root and a.test_id):
        p.error("--device-type phone needs --fs-test-root and --test-id")
    return a


def ci_flags_allowed(env=None, folder: str = HERE) -> bool:
    """CP237: CI-only switches need FERRY_CI=1 and never work in a packaged copy (version.json present)."""
    env = os.environ if env is None else env
    return env.get("FERRY_CI") == "1" and not os.path.isfile(os.path.join(folder, VERSION_JSON))


def wait_enter_if_needed() -> None:
    if IS_WIN or os.environ.get("FERRY_LAUNCHER"):
        return  # the launcher pauses
    try:
        if sys.stdin and sys.stdin.isatty():
            input("Press Enter to close...")
    except Exception:
        pass


def setup_stdout() -> Dict[str, bool]:
    modes = {"ansi": False, "quickedit_off": False}
    if IS_WIN:
        modes = win_console_setup()
    else:
        modes["ansi"] = bool(getattr(sys.stdout, "isatty", lambda: False)())
    for s in (sys.stdout, sys.stderr):
        try:
            s.reconfigure(encoding="utf-8", errors="replace")  # type: ignore[attr-defined]
        except Exception:
            pass
    return modes


def main(argv=None, stop_event: Optional[threading.Event] = None) -> int:
    global DATA_DIR
    args = parse_args(argv)
    if args.data_dir:
        paths.set_data_dir(args.data_dir)
        DATA_DIR = paths.data_dir()
        try:
            os.makedirs(DATA_DIR, exist_ok=True)
        except OSError:
            pass
    if args.install_desktop:
        return install_desktop()
    if args.selftest:
        return selftest(args)
    drive_run = None
    if args.portable:                            # 2.3 Ph60 (D§11.2)
        drive_run = portable_start()
        if drive_run is None:
            return EXIT_BOXED
        paths.set_data_dir(drive_run.data)
        DATA_DIR = paths.data_dir()
        args.outbox = drive_run.outbox
    windowless = sys.stdout is None              # 2.2 (design §9.1): pythonw, no console
    modes = setup_stdout() if not windowless else {"ansi": False}
    if IS_WIN:
        win_no_error_boxes()                     # 2.2 (M221)
    console = (Console(ansi=False, stream=ConsoleFile(os.path.join(DATA_DIR, LOGS_DIR_NAME, "console.txt")))
               if windowless else Console(ansi=modes["ansi"]))
    install_hooks(console)
    state = State.load(data_path(STATE_NAME))
    conf_path = data_path(config.CONFIG_NAME)    # 2.2 (design §9.2, CP233): data\ferry-config.json
    conf, conf_problems = load_settings(conf_path, drive_run)
    folders_from_config(args, conf, conf_problems)
    port = args.port if args.port is not None else conf["port"]
    harness = bool(args.data_dir)                # test harnesses always pass --data-dir [B24]: no tray/window/Run key
    try:
        cfg = resolve_folders(args, state, make=drive_run is None)
        if drive_run:
            port, other = portable.find_port(port, port_free, probe_ferry, portable.installed_port())
            if other is not None:                # an installed Ferry, or this one started twice
                return portable_hand_over(other, drive_run.device_id, windowless)
            if port is None:
                raise FatalError(portable.MSG_NO_PORT)
        cfg.port = port
        primary, others = detect_addresses()
        logs_dir = os.path.join(DATA_DIR, LOGS_DIR_NAME)
        reqlog = RequestLog(migrate_old_logs(DATA_DIR, console.note), console.note)   # 2.1: into logs/ [CP110]
        state.on_error = reqlog.event
        homenets = homenet.HomeNets(adapters=[] if args.test_adapters == "none" else None)   # 2.2 (S1)
        app = make_app(cfg, console, primary, app_dir=args.app_dir, free_override=args.test_free_bytes,
                       reqlog=reqlog, logs_dir=logs_dir, state=state, homenets=homenets, data_dir=DATA_DIR,
                       fs_test_root=os.path.abspath(args.fs_test_root) if args.fs_test_root else None,
                       device_id=args.test_id or (drive_run.device_id if drive_run   # Ph60 (PR5): never the installed Ferry's
                                                  else names.this_device_id(state, reqlog.event)),   # 2.3 (H248, CP321)
                       test_peers=args.test_peers or (), drive_run=drive_run)
        app.inbox.flip_hash = args.test_flip_hash or 0      # CI only (CP223)
        app.inbox.flip_down = args.test_flip_hash or 0      # CI only (Ph27a): the next n fs/hash answers too
        try:
            server = bind_server(cfg.port, app)
        except FatalError as e:
            if harness or not getattr(e, "running", False) or not take_over_older(cfg.port, reqlog.event):
                raise
            server = bind_server(cfg.port, app)
    except FatalError as e:
        if getattr(e, "running", False) and not harness and (args.background or ask_running_to_open(port)):
            console.print("  Ferry is already running - its window is opening.")
            console.stop()
            return 0
        console.print("")
        console.print("  Ferry couldn't start:")
        console.print("  " + str(e))
        console.stop()
        if windowless and IS_WIN and not harness:    # no console to read it in: a Windows message box
            win_message_box("Ferry couldn't start:\n\n" + str(e))
            return EXIT_BOXED                    # the launcher shows no second box (M247(5))
        wait_enter_if_needed()
        return 1
    cfg.port = server.server_port                # --port 0: the real port everywhere [PB15]
    app.primary_url = page_url(primary, cfg.port)
    app.config, app.config_problems = conf, conf_problems
    use_name(app)
    if args.device_type == "phone":              # CI only (CP313); the file isn't in the zip
        sys.path.insert(1, os.path.join(HERE, "tools"))
        import importlib
        phone_peer = importlib.import_module("phone_peer")
        app.plays = phone_peer.PhonePeer(sys.modules[__name__], app, os.path.abspath(args.fs_test_root),
                                         args.test_close_after, args.test_busy or 0, args.test_slow_hash or 0, args.test_note)
        app.pc_name = app.config.get("name") or phone_peer.NAME
    if args.test_drive:                          # CI only: Windows calls its virtual disks "fixed"
        app.drive.find = lambda: drive.drives() + [{"id": "T", "name": "FERRY TEST (T:)", "path": args.test_drive,
                                                    "free": shutil.disk_usage(args.test_drive).free}]
    app.config_path, app.config_mtime = conf_path, config.file_mtime(conf_path)
    app.windowless = windowless and not harness
    app.restart_requested = False

    def quit_ferry():
        threading.Thread(target=server.shutdown, name="ferry-quit", daemon=True).start()

    def restart_ferry():
        app.restart_requested = True
        quit_ferry()

    def open_window():
        how = desktop.open_window(window_url(cfg.port), private=drive_run is not None)
        reqlog.event("window action=open via=%s" % how)
        return how
    app.local.hooks.update({"open_window": open_window, "quit": quit_ferry, "restart": restart_ferry})
    app.updater.install_dir = install_dir()      # 2.2 Ph31: only an installed copy can swap itself
    app.updater.load_result()                    # M208: "Updated to …" / "The update … didn't start"
    app.updater.quit = quit_ferry
    app.updater.log = reqlog.event
    if drive_run:
        reqlog.event("drive event=portable result=ok" + ("" if drive_run.writable else " reason=read_only"))
    threading.Thread(target=app.bundle.status, name="ferry-app-warmup", daemon=True).start()   # [PB24]
    reqlog.start()
    reqlog.event("Ferry %s started (port %d, Python %s)" % (VERSION, cfg.port, sys.version.split()[0]))
    for line in app.homenets.lines():           # 2.2 (M204): net.ifaces at start, then on every change
        reqlog.event(line)
    app.homenets.log = reqlog.event
    for line in conf_problems:                   # 2.2 (design §9.2): one line per bad value; the window shows them
        reqlog.event(line)
        console.note("! " + line)
    if not harness:
        sync_runkey(app)                         # 2.2 (CP231)
    app.inbox.cleanup_temps()                    # only after we own the port [T1]
    n_temps = app.temp_folders.cleanup()         # 2.2 (CP229): leftovers in chosen folders
    if n_temps:
        reqlog.event("removed %d unfinished file%s from chosen folders" % (n_temps, "" if n_temps == 1 else "s"))
    if IS_WIN and not drive_run:                 # 2.2 Ph33 (§8.4, M205/M239): worker starts on the first request
        # not from a pen drive (Ph60, B674): Windows itself would keep the small pictures in this PC's profile
        app.thumbs = thumbs.ShellThumbs(thumbs.worker_command(),
                                        thumbs.ThumbCache(os.path.join(DATA_DIR, thumbs.CACHE_DIR_NAME)),
                                        log=reqlog.event)
    app.outbox.start_scan()
    show_qr = not state.data.get("first_phone_seen")
    keys = KeyListener.available()
    qr = qr_console_lines(app.primary_url, console.ansi) if app.primary_url and show_qr else []
    app_line = app_banner_line(*app.bundle.peek())   # no hashing here: the warm-up thread does it
    for line in build_banner(cfg, app.primary_url, qr, len(app.outbox.snapshot()), app_line,
                             show_qr=show_qr, keys=keys):
        console.print(line)
    for line in build_extras(cfg, app.primary_url, others, state.data.get("last_ip"), primary, cfg.port):
        console.print(line)
    discovery = None
    if args.discovery_port is not None:
        discovery = DiscoveryResponder(args.discovery_port, lambda: {"name": app.pc_name, "port": cfg.port,
                                                                       "id": app.device_id,
                                                                       "type": args.device_type or "pc"},
                                       console, reqlog,
                                       address_hint=lambda: "%s:%d" % (primary or "the PC's address", cfg.port),
                                       is_home=app.homenets.is_home, silent=lambda: drive_run is not None and drive_run.closing,
                                       on_refused=lambda ip: app.refused_log.note(ip, "discovery", "not_home_network"))
        if not discovery.start():
            discovery = None
    if args.data_dir or drive_run:               # test harnesses always pass --data-dir [B24]; Ph60: data/logs/console.txt
        console.print("FERRY_READY port=%d discovery=%s" % (
            cfg.port, discovery.bound_port if discovery else "off"))
    console.print("  Waiting for your phone...")
    threading.Thread(target=app.outbox.run, name="ferry-outbox", daemon=True).start()
    if IS_WIN and primary and not drive_run:     # Ph60: PowerShell writes files into the profile of this PC
        def check_profile():
            if win_network_category(primary) == "Public":
                console.note("! Windows treats this network as Public, which blocks your phone.")
                console.note("  Fix: Settings > Network & Internet > Wi-Fi > (your network) > Private.")
        threading.Thread(target=check_profile, name="ferry-netcheck", daemon=True).start()
    if cfg.first_run and not cfg.no_open and not drive_run:       # first_run, not outbox_created: the self-test may have made the folder
        open_folder(cfg.outbox)
    state.data["last_ip"] = primary or state.data.get("last_ip")
    state.data["first_run_done"] = True
    state.save()
    listener = None
    if keys:
        listener = KeyListener(lambda: show_install(console, app.primary_url),
                               lambda: zip_logs_to_console(console, logs_dir, reqlog))
        if not listener.start():
            listener = None
    if stop_event is not None:
        threading.Thread(target=lambda: (stop_event.wait(), server.shutdown()), daemon=True).start()
    icon = start_tray(app, open_window, quit_ferry, reqlog) if IS_WIN and not harness else None
    write_pid(DATA_DIR)                          # 2.2 (M208)
    udp = "off" if args.discovery_port is None else ("ok" if discovery is not None else "failed")
    tray_state = "none" if not IS_WIN or harness else ("ok" if icon is not None and icon.added else "failed")
    threading.Thread(target=good_start_check, args=(cfg.port, udp, tray_state, reqlog.event, DATA_DIR),
                     name="ferry-start-check", daemon=True).start()
    if app.windowless and not args.background:  # pythonw started by the person: show the window
        open_window()
    update_stop = threading.Event()
    if drive_run:
        def drive_end(why):
            if why == "pulled":                  # whatever still needs the drive: not for ever
                threading.Thread(target=lambda: (time.sleep(PULLED_END_S), os._exit(0)), name="ferry-pulled", daemon=True).start()
            quit_ferry()
        threading.Thread(target=drive_run.watch, args=(update_stop, lambda: app.tracker.active > 0, drive_end),
                         name="ferry-drive-watch", daemon=True).start()
    elif not harness:                              # 2.2 Ph31 (design §9.3): at start, then daily (setting)
        threading.Thread(target=app.updater.run, args=(update_stop, lambda: app.config), name="ferry-updates",
                         daemon=True).start()
    try:
        server.serve_forever(poll_interval=0.5)
    except KeyboardInterrupt:
        pass
    finally:
        update_stop.set()
        if drive_run:                            # nobody may come back to this PC: no unfinished file stays here
            drive_run.why = drive_run.why or "tray"
            portable_cut(app, server)
        if app.thumbs is not None:
            app.thumbs.stop()
        if icon is not None:
            icon.stop()
        if discovery is not None:
            discovery.stop()
        if listener is not None:
            listener.stop()
        app.outbox.stop()
        server.server_close()
        app.inbox.cleanup_temps()                # best effort; startup cleanup is the guarantee
        remove_pid(DATA_DIR)
        if drive_run:
            app.temp_folders.cleanup()
            reqlog.event("drive event=portable result=ok quit=%s" % drive_run.why)
        reqlog.event("Ferry stopped")
        reqlog.stop()
        console.print("  Ferry stopped.")
        console.stop()
    if drive_run and drive_run.why == "pulled":
        os._exit(0)                              # Python's own end would want its files from the drive
    if app.restart_requested:                    # 2.2 window "Restart Ferry" (new port): same command, new process
        restart_process(argv)
    return 0


# 2.3 Ph60 (D§11.2): run from a pen drive ------------------------------------------------------------------
PULLED_END_S = 12.0
CUT_WAIT_S = 3.0


def portable_start() -> Optional["portable.Portable"]:
    """The drive this ferry.py lies on; every module Ferry may want later is loaded now, while the drive is there."""
    root = os.path.dirname(HERE)
    m = portable.read_marker(root)
    if m is None:
        if not win_message_box(portable.MSG_NOT_COMPLETE):
            print(portable.MSG_NOT_COMPLETE)
        return None
    try:
        os.chdir(os.environ.get("SystemRoot") or os.sep)      # a program Ferry opens would hold the drive
    except OSError:
        pass
    selftest_imports()
    portable.keep_loaded(root)
    return portable.Portable(root, names.computer_name(), m["id"])


def port_free(port: int) -> bool:
    try:
        FerryServer(("0.0.0.0", port), FerryHandler).server_close()
        return True
    except OSError:
        return False


def portable_hand_over(port: int, own_id: str, windowless: bool) -> int:
    """A Ferry runs on this PC already: its window opens. Said aloud only when it isn't this same one."""
    ask_running_to_open(port)
    if local_info(port).get("id") != own_id:
        if not windowless or not win_message_box(portable.MSG_OTHER, icon=0x40):      # MB_ICONINFORMATION
            print(portable.MSG_OTHER)
    return 0


def portable_cut(app: AppContext, server: FerryServer) -> None:
    for job in app.peer_jobs.status():
        app.peer_jobs.cancel(job["device"])
    end = time.monotonic() + CUT_WAIT_S
    time.sleep(0.3)                              # the answer to /local/quit is on its way
    while True:
        server.cut()
        if app.tracker.active <= 0 or time.monotonic() >= end:
            return
        time.sleep(0.1)


def write_pid(data_dir: str) -> None:
    try:
        with open(os.path.join(data_dir, PID_NAME), "w", encoding="ascii") as f:
            f.write(str(os.getpid()))
    except OSError:
        pass


def remove_pid(data_dir: str) -> None:
    """Only our own PID file (a second Ferry that handed over never wrote one)."""
    path = os.path.join(data_dir, PID_NAME)
    try:
        with open(path, encoding="ascii") as f:
            ours = f.read().strip() == str(os.getpid())
        if ours:                                 # closed first: Windows can't delete an open file
            os.remove(path)
    except (OSError, ValueError):
        pass


def local_info_version(port: int, timeout: float = 2.0) -> Optional[str]:
    """The version of the Ferry on this PC's ``port`` (None when it doesn't answer)."""
    return local_info(port, timeout).get("version")


def local_info(port: int, timeout: float = 2.0) -> dict:
    """GET http://127.0.0.1:<port>/api/v1/info; {} when nobody answers."""
    import http.client
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout)
    try:
        conn.request("GET", "/api/v1/info", headers={"Host": "127.0.0.1:%d" % port})
        r = conn.getresponse()
        d = json.loads(r.read().decode("utf-8")) if r.status == 200 else {}
        return d if isinstance(d, dict) else {}
    except (OSError, ValueError, http.client.HTTPException):
        return {}
    finally:
        conn.close()


def good_start_check(port: int, udp: str, tray_state: str, log: Callable[[str], None], data_dir: str,
                     fetch: Callable[[int], Optional[str]] = local_info_version, tries: int = 40,
                     wait: float = 0.25) -> bool:
    """2.2 (M208): data/start-ok.json only after /api/v1/info answers locally with this version and the tray icon
    was added (where Ferry has one). The UDP discovery socket is logged but doesn't block the marker: another
    program on UDP 8765 is the 2.1 "enter the address once" case, not a broken Ferry (B301)."""
    info = "failed"
    for _ in range(tries):
        if fetch(port) == VERSION:
            info = "ok"
            break
        time.sleep(wait)
    log("update.start_check info=%s udp=%s tray=%s" % (info, udp, tray_state))
    if info != "ok" or tray_state == "failed":
        return False
    path = os.path.join(data_dir, START_OK_NAME)
    try:
        with open(path + ".tmp", "w", encoding="utf-8") as f:
            json.dump({"version": VERSION, "time_ms": int(time.time() * 1000)}, f)
        os.replace(path + ".tmp", path)
    except OSError as e:
        log("update.start_check info=ok marker=failed why=%s" % type(e).__name__)
        return False
    return True


def start_tray(app: AppContext, open_window: Callable, quit_ferry: Callable, reqlog: RequestLog):
    """2.2 (design §9.1, G1): the tray icon on Windows; a failure is logged and Ferry runs on without it."""
    try:
        import tray
        icon = tray.Tray(tray.Api.windows(),
                         dict({"open": open_window, "open_inbox": lambda: app.local.hooks["open_folder"](app.cfg.inbox), "quit": quit_ferry},
                              **({} if app.portable else       # Ph60: the drive is updated from one's own PC
                                 {"check_updates": lambda: (start_update(app, "check"), open_window())})),
                         busy=lambda: app.tracker.active > 0 or app.drive.busy(), log=reqlog.event)

        def tip(n: int) -> None:
            icon.set_tip(tray.TIP_READY if n == 0 else "Ferry \u2014 %d transfer%s running" % (n, "" if n == 1 else "s"))
        app.tracker.on_change = tip
        app.updater.notify = icon.balloon        # Ph31: "Ferry X is ready" once per version (design §9.3)
        icon.start()
        return icon
    except Exception as e:
        reqlog.event("tray action=start result=failed why=%s" % type(e).__name__)
        return None


def restart_command(argv=None, executable: Optional[str] = None) -> List[str]:
    """The same Ferry again, without --background (so its window opens)."""
    args = [a for a in (sys.argv[1:] if argv is None else list(argv)) if a != "--background"]
    return [executable or sys.executable, os.path.join(HERE, "ferry.py")] + args


def restart_process(argv=None) -> None:
    try:
        subprocess.Popen(restart_command(argv), cwd=HERE, close_fds=True)
    except Exception:
        pass


# =============================================================================================
# --selftest and --install-desktop
# =============================================================================================

def selftest(args) -> int:
    setup_stdout()
    results: List[Tuple[str, bool, str]] = []

    def check(name: str, fn) -> None:
        try:
            ok, detail = fn()
        except Exception as e:
            ok, detail = False, "%s: %s" % (type(e).__name__, e)
        results.append((name, bool(ok), detail))

    import platform
    check("Python version", lambda: (sys.version_info >= (3, 8), "%s at %s" % (platform.python_version(), sys.executable)))
    check("Operating system", lambda: (True, platform.platform()))
    if IS_WIN:
        def console_modes():
            win_console_setup()
            m = win_console_modes()
            if m is None:
                return False, "not running in a console window"
            out_m, in_m = m
            return bool(out_m & 0x4) and not (in_m & 0x40), "colours %s, QuickEdit %s" % (
                "on" if out_m & 0x4 else "OFF", "off" if not in_m & 0x40 else "STILL ON")
        check("Console (colours on, QuickEdit off)", console_modes)
        check("Downloads folder", lambda: (bool(win_known_folder(FOLDERID_DOWNLOADS)), str(win_known_folder(FOLDERID_DOWNLOADS))))
        check("Desktop folder", lambda: (bool(win_known_folder(FOLDERID_DESKTOP)), str(win_known_folder(FOLDERID_DESKTOP))))
        check("Keep PC awake call", lambda: (win_keep_awake(True) and win_keep_awake(False), "SetThreadExecutionState"))

    state = State.load()

    def folders():
        cfg = resolve_folders(args, state)
        return True, "inbox %s | outbox %s" % (cfg.inbox, cfg.outbox)
    check("Inbox/outbox usable", folders)

    def exclusive_bind():
        s1 = FerryServer(("127.0.0.1", 0), FerryHandler, exclusive=IS_WIN)
        port = s1.server_address[1]
        try:
            try:
                s2 = FerryServer(("0.0.0.0", port), FerryHandler, exclusive=IS_WIN)
                s2.server_close()
                return False, "a second copy could use the same port"
            except OSError:
                return True, "second copy correctly refused (port %d)" % port
        finally:
            s1.server_close()
    check("Only one Ferry per port", exclusive_bind)

    def rename_rules():
        with tempfile.TemporaryDirectory() as d:
            ib = Inbox(d, is_win=IS_WIN)
            for content in (b"one", b"two"):
                r = ib.receive(io.BytesIO(content), len(content), "test.txt", int(time.time() * 1000))
            ok = r["result"] == "renamed" and sorted(os.listdir(d)) == ["test (1).txt", "test.txt"]
            with open(os.path.join(d, "test.txt"), "rb") as f:
                ok = ok and f.read() == b"one"
            return ok, "never overwrites; renames to 'test (1).txt'"
    check("Saving rules", rename_rules)

    def qr():
        lines = qr_console_lines("http://192.168.1.23:8765", False)
        return bool(lines), "%d rows" % len(lines) if lines else "qrcodegen.py missing or broken"
    check("QR code", qr)

    check("Python modules", selftest_imports)
    check("HTTPS (%s)" % SELFTEST_HTTPS_HOST, selftest_https)

    primary, others = detect_addresses()
    check("Network address", lambda: (primary is not None, "%s (others: %s)" % (primary, ", ".join(others) or "none")))
    if IS_WIN and primary:
        check("Network type", lambda: ((lambda c: (c in ("Private", "DomainAuthenticated"), str(c)))(win_network_category(primary))))

    lines = ["Ferry %s self-test - %s" % (VERSION, time.strftime("%Y-%m-%d %H:%M:%S")), ""]
    for name, ok, detail in results:
        lines.append("%-38s %s   %s" % (name, "PASS" if ok else "FAIL", detail))
    passed = all(ok for _, ok, _ in results)
    lines += ["", "ALL PASSED" if passed else "SOME CHECKS FAILED - please send ferry-selftest.txt"]
    text = "\n".join(lines)
    print(text)
    try:
        with open(data_path(SELFTEST_NAME), "w", encoding="utf-8") as f:
            f.write(text + "\n")
        print("\nSaved to " + data_path(SELFTEST_NAME))
    except OSError:
        print("\nCouldn't save ferry-selftest.txt - please send a photo of this window instead.")
    if not os.environ.get("FERRY_NO_WAIT"):
        try:
            if sys.stdin and sys.stdin.isatty():
                input("\nPress Enter to close...")
                return 0          # results are in the file; avoid a second pause from the launcher
        except Exception:
            pass
    return 0 if passed else 1


def selftest_imports(names=None, is_win: bool = IS_WIN, importer=None) -> Tuple[bool, str]:
    """M222/PS208: every module Ferry imports loads here (the embeddable runtime has no Tcl/Tk, no pip, ...)."""
    import importlib
    importer = importer or importlib.import_module
    names = sorted(set(SELFTEST_MODULES + SELFTEST_COMPILED)) if names is None else names
    missing = []
    for name in names:
        if name in SELFTEST_WIN_ONLY and not is_win:
            continue
        try:
            importer(name)
        except Exception as e:
            missing.append("%s (%s)" % (name, type(e).__name__))
    return (not missing), ("missing: " + ", ".join(missing)) if missing else "%d modules" % len(names)


def selftest_https(host: str = SELFTEST_HTTPS_HOST, timeout: float = 15.0, connect=None) -> Tuple[bool, str]:
    """CP239: one HTTPS request with default certificate checks. Any HTTP status after a verified handshake
    passes (it proves _ssl and the certificates); no network at all is only a warning, never a failure."""
    import http.client
    import ssl
    conn = (connect or http.client.HTTPSConnection)(host, 443, timeout=timeout, context=ssl.create_default_context())
    try:
        conn.request("HEAD", "/", headers={"User-Agent": "Ferry-PC"})
        status = conn.getresponse().status
        return True, "verified TLS, HTTP %d" % status
    except ssl.SSLError as e:
        return False, "TLS check failed: %s" % e
    except (OSError, http.client.HTTPException) as e:
        return True, "WARNING: no answer from %s (%s) - not counted" % (host, type(e).__name__)
    finally:
        conn.close()


def port_hint(new_port: int, folder: str = HERE) -> str:
    """What to do when the port is taken. 2.2 (Ph26c flip, B334): an installed Ferry has no console and Ferry.bat
    installs instead of starting, so the installed copy points to the port setting in ferry-config.json."""
    if paths.installed(folder):
        return ('Change the port: in %s set "port": %d, then start Ferry again.'
                % (os.path.join(DATA_DIR, config.CONFIG_NAME), new_port))
    return "Start Ferry with:  %s --port %d" % ("python ferry.py" if IS_WIN else "./ferry.sh", new_port)


def install_desktop() -> int:
    if IS_WIN:
        print("Not needed on Windows - Ferry.bat makes the shortcuts when it installs Ferry.")
        return 0
    d = os.path.join(os.path.expanduser("~"), ".local", "share", "applications")
    os.makedirs(d, exist_ok=True)
    path = os.path.join(d, "ferry.desktop")
    py = sys.executable or "python3"
    content = ("[Desktop Entry]\nType=Application\nName=Ferry\nComment=Move files between your phone and this PC\n"
               "Exec=\"%s\" \"%s\"\nPath=%s\nIcon=%s\nTerminal=true\nCategories=Network;FileTransfer;\n"
               % (py, os.path.join(HERE, "ferry.py"), HERE, os.path.join(HERE, "ferry-icon.svg")))
    with open(path, "w", encoding="utf-8") as f:
        f.write(content)
    os.chmod(path, 0o755)
    print("Added Ferry to your app menu: " + path)
    return 0


def run() -> int:
    try:
        return main()
    except KeyboardInterrupt:
        return 0
    except Exception:
        tb = traceback.format_exc()
        try:
            import platform
            with open(data_path(ERROR_LOG_NAME), "w", encoding="utf-8") as f:
                f.write("Ferry %s / Python %s / %s\n\n%s" % (VERSION, platform.python_version(), platform.platform(), tb))
        except Exception:
            pass
        if "--portable" in sys.argv and win_message_box(portable.MSG_NO_START):       # Ph60: no silent nothing
            return EXIT_BOXED
        print("\nFerry hit an unexpected error. Details saved to ferry-error.log")
        return 2


# =============================================================================================
# Favicon (the only static asset left)
# =============================================================================================

FAVICON_SVG = r'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100" width="512" height="512">
  <title>Ferry</title>
  <rect x="0" y="0" width="100" height="100" rx="22" fill="#1d4ed8"/>
  <rect x="60" y="12" width="8" height="11" rx="1.5" fill="#fbbf24"/>
  <rect x="28" y="22" width="46" height="30" rx="3" fill="#ffffff"/>
  <rect x="37" y="28" width="7" height="24" fill="#1d4ed8"/>
  <rect x="37" y="28" width="29" height="5" fill="#1d4ed8"/>
  <rect x="37" y="39" width="21" height="5" fill="#1d4ed8"/>
  <path d="M18 52 L82 52 L72 68 L28 68 Z" fill="#ffffff"/>
  <path d="M14 80 q9 -6 18 0 t18 0 t18 0 t18 0" fill="none" stroke="#93c5fd" stroke-width="5" stroke-linecap="round"/>
</svg>'''

if __name__ == "__main__":
    sys.exit(run())
