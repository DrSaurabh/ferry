"""Ferry 2.2 Ph33: Windows shell thumbnails in a separate worker process (design §8.4 (2)-(3), M205, M239).

Two halves in one file:
- the WORKER (`python -I thumbs.py`, Windows only): reads one JSON line per request from stdin
  ({"id", "path", "size"}), asks the Windows shell for the picture (IShellItemImageFactory::GetImage through a raw
  COM vtable with ctypes, thumbnail only, never an icon), turns the bitmap into a PNG (GetDIBits -> zlib/struct) and
  writes one JSON line back. It never opens, writes or runs anything itself; the shell's thumbnail handlers read the
  file. EOF on stdin (Ferry stopped, idle, or Ferry died) ends it.
- the MANAGER (`ShellThumbs`, inside Ferry): starts the worker on the first request, keeps a queue of at most 64
  (oldest dropped), gives each item 5 s and kills the worker otherwise, restarts it on the next item after a crash,
  stops it after 60 s idle, and switches itself off for 10 min after 5 failures in a minute. A file that made the
  worker hang or crash is never asked again (until Ferry restarts). Every failure is a 404, i.e. the type icon.
  `ThumbCache` keeps the PNGs in data\\thumbs\\ (LRU, 200 MB); it is the only code here that writes files, and only
  inside that folder (test_thumbs_worker.py checks this statically).

Rule 0: nothing the worker does can hang or crash Ferry: it is another process, every wait has a timeout, and the
server only ever sees bytes or None.
"""
from __future__ import annotations

import base64
import collections
import hashlib
import json
import os
import queue
import struct
import subprocess
import sys
import threading
import time
import zlib
from typing import Callable, List, Optional, Tuple

HERE = os.path.dirname(os.path.abspath(__file__))
IS_WIN = os.name == "nt"

# Same tuple as fsguard.SHELL_THUMB_EXT (M205; test_thumbs_worker.py checks they are equal). Kept here too because
# the worker runs with -I and imports nothing from Ferry's folder; it refuses any other path (defence in depth).
SHELL_THUMB_EXT = (".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".heic", ".heif", ".mp4", ".m4v", ".mov",
                   ".mkv", ".webm", ".avi", ".3gp")

ITEM_TIMEOUT_S = 5.0          # design §7.5 table: 5 s per item
IDLE_EXIT_S = 60.0            # M205/M239
QUEUE_MAX = 64                # design §7.5, M220(4); oldest dropped
WAIT_MAX_S = 20.0             # how long one HTTP request waits for its turn at most
FAILS_WINDOW_S = 60.0
FAILS_MAX = 5                 # crashes/timeouts/start failures in FAILS_WINDOW_S -> off for OFF_S
OFF_S = 600.0
BAD_KEYS_MAX = 4096
NONE_KEYS_MAX = 4096
MAX_LINE = 8 << 20            # one reply line (base64 PNG) at most
MAX_PNG = 4 << 20
SIZE_MIN, SIZE_DEFAULT, SIZE_MAX = 32, 256, 512
CACHE_DIR_NAME = "thumbs"
CACHE_MAX_BYTES = 200 << 20   # design §8.4 (3)
CACHE_TRIM_TO = 180 << 20
PNG_SIG = b"\x89PNG\r\n\x1a\n"

CREATE_NO_WINDOW = 0x08000000
BELOW_NORMAL_PRIORITY_CLASS = 0x00004000


# ---------------------------------------------------------------------------------------------------------------
# PNG from a 32-bit BGRA bitmap (stdlib only)
# ---------------------------------------------------------------------------------------------------------------

def _chunk(kind: bytes, data: bytes) -> bytes:
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)


def png_from_bgra(w: int, h: int, bgra: bytes) -> bytes:
    """A PNG of a top-down 32-bit BGRA bitmap. All-zero alpha (the shell's opaque thumbnails often have it) means
    opaque; an opaque picture becomes RGB, anything else RGBA."""
    if w <= 0 or h <= 0 or len(bgra) < w * h * 4:
        raise ValueError("bad bitmap")
    src = bytes(bgra[:w * h * 4])
    alpha = src[3::4]
    opaque = max(alpha) == 0 or min(alpha) == 255
    if opaque:
        px = bytearray(w * h * 3)
        px[0::3], px[1::3], px[2::3] = src[2::4], src[1::4], src[0::4]
        stride, ctype = w * 3, 2
    else:
        px = bytearray(src)
        px[0::4], px[2::4] = src[2::4], src[0::4]
        stride, ctype = w * 4, 6
    raw = b"".join(b"\x00" + bytes(px[y * stride:(y + 1) * stride]) for y in range(h))
    ihdr = struct.pack(">IIBBBBB", w, h, 8, ctype, 0, 0, 0)
    return PNG_SIG + _chunk(b"IHDR", ihdr) + _chunk(b"IDAT", zlib.compress(raw, 6)) + _chunk(b"IEND", b"")


def png_size(data: bytes) -> Optional[Tuple[int, int]]:
    if not isinstance(data, (bytes, bytearray)) or data[:8] != PNG_SIG or data[12:16] != b"IHDR" or len(data) < 24:
        return None
    return struct.unpack(">II", bytes(data[16:24]))


# ---------------------------------------------------------------------------------------------------------------
# The worker process (Windows): IShellItemImageFactory::GetImage through a raw COM vtable
# ---------------------------------------------------------------------------------------------------------------

IID_ISHELLITEMIMAGEFACTORY = "{bcc18b79-ba16-442f-80c4-8a59c30c463b}"
SIIGBF_THUMBNAILONLY = 0x08   # a real thumbnail or a failure, never the file-type icon (RESIZETOFIT = 0 implied)
MAX_PIXELS = 1024 * 1024


class _Shell:
    """ctypes bindings, made once in the worker process."""

    def __init__(self):
        import ctypes
        import uuid
        from ctypes import wintypes
        self.ctypes, self.wintypes = ctypes, wintypes

        class GUID(ctypes.Structure):
            _fields_ = [("Data1", ctypes.c_ulong), ("Data2", ctypes.c_ushort), ("Data3", ctypes.c_ushort),
                        ("Data4", ctypes.c_ubyte * 8)]

        class SIZE(ctypes.Structure):
            _fields_ = [("cx", wintypes.LONG), ("cy", wintypes.LONG)]

        class BITMAP(ctypes.Structure):
            _fields_ = [("bmType", wintypes.LONG), ("bmWidth", wintypes.LONG), ("bmHeight", wintypes.LONG),
                        ("bmWidthBytes", wintypes.LONG), ("bmPlanes", wintypes.WORD), ("bmBitsPixel", wintypes.WORD),
                        ("bmBits", ctypes.c_void_p)]

        class BITMAPINFOHEADER(ctypes.Structure):
            _fields_ = [("biSize", wintypes.DWORD), ("biWidth", wintypes.LONG), ("biHeight", wintypes.LONG),
                        ("biPlanes", wintypes.WORD), ("biBitCount", wintypes.WORD), ("biCompression", wintypes.DWORD),
                        ("biSizeImage", wintypes.DWORD), ("biXPelsPerMeter", wintypes.LONG),
                        ("biYPelsPerMeter", wintypes.LONG), ("biClrUsed", wintypes.DWORD),
                        ("biClrImportant", wintypes.DWORD)]

        class BITMAPINFO(ctypes.Structure):
            _fields_ = [("bmiHeader", BITMAPINFOHEADER), ("bmiColors", wintypes.DWORD * 3)]

        self.SIZE, self.BITMAP, self.BITMAPINFO = SIZE, BITMAP, BITMAPINFO
        self.iid = GUID.from_buffer_copy(uuid.UUID(IID_ISHELLITEMIMAGEFACTORY).bytes_le)
        self.ole32 = ctypes.WinDLL("ole32")
        self.shell32 = ctypes.WinDLL("shell32")
        self.gdi32 = ctypes.WinDLL("gdi32")
        self.user32 = ctypes.WinDLL("user32")
        self.ole32.CoInitializeEx.argtypes = [ctypes.c_void_p, wintypes.DWORD]
        self.ole32.CoInitializeEx.restype = ctypes.c_long
        self.shell32.SHCreateItemFromParsingName.argtypes = [wintypes.LPCWSTR, ctypes.c_void_p,
                                                             ctypes.POINTER(GUID), ctypes.POINTER(ctypes.c_void_p)]
        self.shell32.SHCreateItemFromParsingName.restype = ctypes.c_long
        self.gdi32.GetObjectW.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_void_p]
        self.gdi32.GetObjectW.restype = ctypes.c_int
        self.gdi32.GetDIBits.argtypes = [ctypes.c_void_p, ctypes.c_void_p, wintypes.UINT, wintypes.UINT,
                                         ctypes.c_void_p, ctypes.c_void_p, wintypes.UINT]
        self.gdi32.GetDIBits.restype = ctypes.c_int
        self.gdi32.DeleteObject.argtypes = [ctypes.c_void_p]
        self.user32.GetDC.argtypes = [ctypes.c_void_p]
        self.user32.GetDC.restype = ctypes.c_void_p
        self.user32.ReleaseDC.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
        self.GetImage = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, SIZE, ctypes.c_int,
                                           ctypes.POINTER(ctypes.c_void_p))
        self.Release = ctypes.WINFUNCTYPE(ctypes.c_ulong, ctypes.c_void_p)
        hr = self.ole32.CoInitializeEx(None, 0x2 | 0x4)     # COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE
        if hr < 0:
            raise OSError("CoInitializeEx 0x%08x" % (hr & 0xFFFFFFFF))

    def thumbnail(self, path: str, size: int) -> bytes:
        ctypes = self.ctypes
        item = ctypes.c_void_p()
        hr = self.shell32.SHCreateItemFromParsingName(path, None, ctypes.byref(self.iid), ctypes.byref(item))
        if hr < 0 or not item.value:
            raise OSError("SHCreateItemFromParsingName 0x%08x" % (hr & 0xFFFFFFFF))
        hbm = ctypes.c_void_p()
        try:
            vtbl = ctypes.cast(item, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))).contents
            get_image = self.GetImage(vtbl[3])                  # IUnknown (3 slots), then GetImage
            hr = get_image(item, self.SIZE(size, size), SIIGBF_THUMBNAILONLY, ctypes.byref(hbm))
        finally:
            self.Release(ctypes.cast(item, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))).contents[2])(item)
        if hr < 0 or not hbm.value:
            raise OSError("GetImage 0x%08x" % (hr & 0xFFFFFFFF))
        try:
            return self._png(hbm)
        finally:
            self.gdi32.DeleteObject(hbm)

    def _png(self, hbm) -> bytes:
        ctypes = self.ctypes
        bm = self.BITMAP()
        if not self.gdi32.GetObjectW(hbm, ctypes.sizeof(bm), ctypes.byref(bm)):
            raise OSError("GetObject")
        w, h = bm.bmWidth, abs(bm.bmHeight)
        if w <= 0 or h <= 0 or w * h > MAX_PIXELS:
            raise OSError("bitmap %dx%d" % (w, h))
        bmi = self.BITMAPINFO()
        hd = bmi.bmiHeader
        hd.biSize, hd.biWidth, hd.biHeight = ctypes.sizeof(hd), w, -h          # negative: top-down rows
        hd.biPlanes, hd.biBitCount, hd.biCompression = 1, 32, 0               # BI_RGB
        buf = ctypes.create_string_buffer(w * h * 4)
        hdc = self.user32.GetDC(None)
        try:
            lines = self.gdi32.GetDIBits(hdc, hbm, 0, h, buf, ctypes.byref(bmi), 0)   # DIB_RGB_COLORS
        finally:
            self.user32.ReleaseDC(None, hdc)
        if lines != h:
            raise OSError("GetDIBits %d/%d" % (lines, h))
        return png_from_bgra(w, h, buf.raw)


def worker_main(inp=None, out=None, thumbnail: Optional[Callable[[str, int], bytes]] = None) -> int:
    """The worker loop. `thumbnail(path, size) -> PNG bytes` defaults to the Windows shell."""
    inp = inp if inp is not None else sys.stdin.buffer
    out = out if out is not None else sys.stdout.buffer
    shell: Optional[_Shell] = None
    while True:
        line = inp.readline(1 << 16)
        if not line:
            return 0
        rid = None
        try:
            req = json.loads(line.decode("utf-8"))
            rid = req["id"]
            path, size = req["path"], int(req.get("size", SIZE_DEFAULT))
            if (not isinstance(path, str) or not os.path.isabs(path) or "\x00" in path
                    or os.path.splitext(path)[1].lower() not in SHELL_THUMB_EXT):
                raise ValueError("not a media file")
            size = max(SIZE_MIN, min(SIZE_MAX, size))
            if thumbnail is None:
                if shell is None:
                    shell = _Shell()
                png = shell.thumbnail(path, size)
            else:
                png = thumbnail(path, size)
            reply = {"id": rid, "ok": True, "png": base64.b64encode(png).decode("ascii")}
        except Exception as e:      # noqa: BLE001 - one bad item never ends the worker
            reply = {"id": rid, "ok": False, "why": "%s: %s" % (type(e).__name__, str(e)[:120])}
        out.write(json.dumps(reply).encode("ascii") + b"\n")
        out.flush()


# ---------------------------------------------------------------------------------------------------------------
# The cache: data\thumbs\<sha1>.png, least recently used first out above 200 MB
# ---------------------------------------------------------------------------------------------------------------

class ThumbCache:
    def __init__(self, folder: str, max_bytes: int = CACHE_MAX_BYTES, trim_to: int = CACHE_TRIM_TO):
        self.folder = folder
        self.max_bytes, self.trim_to = max_bytes, trim_to
        self._lock = threading.Lock()
        self._total: Optional[int] = None

    @staticmethod
    def name(key: str) -> str:
        return hashlib.sha1(key.encode("utf-8", "surrogatepass")).hexdigest() + ".png"

    def get(self, key: str) -> Optional[bytes]:
        p = os.path.join(self.folder, self.name(key))
        try:
            with open(p, "rb") as f:
                data = f.read(MAX_PNG + 1)
            os.utime(p)                                  # LRU: last use = mtime
        except OSError:
            return None
        return data if png_size(data) and len(data) <= MAX_PNG else None

    def put(self, key: str, data: bytes) -> None:
        try:
            with self._lock:
                os.makedirs(self.folder, exist_ok=True)
                if self._total is None:
                    self._total = sum(s for _p, s, _t in self._files())
                p = os.path.join(self.folder, self.name(key))
                tmp = p + ".tmp"
                with open(tmp, "wb") as f:
                    f.write(data)
                os.replace(tmp, p)
                self._total += len(data)
                if self._total > self.max_bytes:
                    self._trim()
        except OSError:
            pass

    def _files(self) -> List[Tuple[str, int, float]]:
        out = []
        try:
            with os.scandir(self.folder) as it:
                for e in it:
                    if e.is_file(follow_symlinks=False) and (e.name.endswith(".png") or e.name.endswith(".tmp")):
                        st = e.stat(follow_symlinks=False)
                        out.append((e.path, st.st_size, st.st_mtime))
        except OSError:
            pass
        return out

    def _trim(self) -> None:
        files = sorted(self._files(), key=lambda f: f[2])
        total = sum(s for _p, s, _t in files)
        for p, s, _t in files:
            if total <= self.trim_to:
                break
            try:
                os.remove(p)
                total -= s
            except OSError:
                pass
        self._total = total


# ---------------------------------------------------------------------------------------------------------------
# The manager (inside Ferry)
# ---------------------------------------------------------------------------------------------------------------

def worker_command(python: Optional[str] = None) -> List[str]:
    return [python or sys.executable, "-I", os.path.join(HERE, "thumbs.py")]


class _Job:
    __slots__ = ("path", "size", "key", "done", "png", "result", "cancelled")

    def __init__(self, path: str, size: int, key: str):
        self.path, self.size, self.key = path, size, key
        self.done = threading.Event()
        self.png: Optional[bytes] = None
        self.result = "none"
        self.cancelled = False

    def finish(self, png: Optional[bytes], result: str) -> None:
        self.png, self.result = png, result
        self.done.set()


class ShellThumbs:
    """get(path, size, key) -> (PNG bytes or None, result). result: cache, shell, none (no thumbnail), busy (queue
    full / waited too long), timeout (worker killed), crash (worker died), bad (this file hung or crashed it before),
    off (too many failures, or stopped)."""

    def __init__(self, cmd: List[str], cache: Optional[ThumbCache] = None, timeout_s: float = ITEM_TIMEOUT_S,
                 idle_s: float = IDLE_EXIT_S, queue_max: int = QUEUE_MAX, wait_max_s: float = WAIT_MAX_S,
                 log: Optional[Callable[[str], None]] = None, popen=subprocess.Popen, clock=time.monotonic):
        self.cmd = list(cmd)
        self.cache = cache
        self.timeout_s, self.idle_s, self.queue_max, self.wait_max_s = timeout_s, idle_s, queue_max, wait_max_s
        self.log = log or (lambda s: None)
        self.popen, self.clock = popen, clock
        self._cv = threading.Condition()
        self._jobs: "collections.deque[_Job]" = collections.deque()
        self._thread: Optional[threading.Thread] = None
        self._proc = None
        self._replies: Optional[queue.Queue] = None
        self._next_id = 0
        self._last_use = 0.0
        self._stopped = False
        self._fails: "collections.deque[float]" = collections.deque()
        self._off_until = 0.0
        self._bad: "collections.OrderedDict[str, bool]" = collections.OrderedDict()
        self._none: "collections.OrderedDict[str, bool]" = collections.OrderedDict()
        self.starts = 0          # for tests and the smoke check
        self.asked = 0

    # -- called from HTTP handler threads ------------------------------------------------------------------------
    def get(self, path: str, size: int, key: str) -> Tuple[Optional[bytes], str]:
        with self._cv:
            if key in self._bad:
                return None, "bad"
            if key in self._none:
                return None, "none"
            if self._stopped or self.clock() < self._off_until:
                return None, "off"
        if self.cache is not None:
            data = self.cache.get(key)
            if data is not None:
                return data, "cache"
        job = _Job(path, size, key)
        with self._cv:
            self._jobs.append(job)
            while len(self._jobs) > self.queue_max:
                self._jobs.popleft().finish(None, "busy")
            if self._thread is None:
                self._thread = threading.Thread(target=self._run, name="ferry-thumbs", daemon=True)
                self._thread.start()
            self._cv.notify_all()
        if not job.done.wait(self.wait_max_s):
            job.cancelled = True
            return None, "busy"
        return job.png, job.result

    def running(self) -> bool:
        p = self._proc
        return p is not None and p.poll() is None

    def stop(self) -> None:
        with self._cv:
            self._stopped = True
            jobs, self._jobs = list(self._jobs), collections.deque()
            self._cv.notify_all()
        for j in jobs:
            j.finish(None, "off")
        self._kill()

    # -- the dispatcher thread -----------------------------------------------------------------------------------
    def _run(self) -> None:
        while True:
            idle_stop = False
            with self._cv:
                while not self._jobs and not self._stopped:
                    if self.running():
                        left = self._last_use + self.idle_s - self.clock()
                        if left <= 0:
                            idle_stop = True
                            break
                        self._cv.wait(left)
                    else:
                        self._cv.wait()
                if self._stopped:
                    return
                job = None if idle_stop else self._jobs.popleft()
            if idle_stop:
                self._quit_idle()
                continue
            if job.cancelled or job.done.is_set():
                continue
            try:
                png, result = self._ask(job)
            except Exception:       # noqa: BLE001 - the manager itself must never die
                self._kill()
                png, result = None, "crash"
            self._last_use = self.clock()
            job.finish(png, result)

    def _start(self) -> bool:
        flags = (CREATE_NO_WINDOW | BELOW_NORMAL_PRIORITY_CLASS) if IS_WIN else 0
        try:
            proc = self.popen(self.cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                              cwd=HERE, creationflags=flags)
        except (OSError, ValueError):
            return False
        replies: queue.Queue = queue.Queue()

        def read():
            try:
                while True:
                    line = proc.stdout.readline(MAX_LINE)
                    if not line:
                        break
                    replies.put(line)
            except (OSError, ValueError):
                pass
            replies.put(None)
        threading.Thread(target=read, name="ferry-thumbs-read", daemon=True).start()
        self._proc, self._replies = proc, replies
        self.starts += 1
        return True

    def _kill(self) -> None:
        proc, self._proc = self._proc, None
        if proc is None:
            return
        try:
            proc.kill()
        except OSError:
            pass
        try:        # stdout is left to the reader thread: it sees EOF once the process is gone (closing it here
            proc.stdin.close()      # could wait on the reader's buffer lock)
        except (OSError, ValueError, AttributeError):
            pass
        try:
            proc.wait(2)
        except Exception:           # noqa: BLE001
            pass

    def _quit_idle(self) -> None:
        """M239: no request for 60 s -> close its stdin (the worker ends on EOF); kill it if it doesn't."""
        proc = self._proc
        if proc is None:
            return
        try:
            proc.stdin.close()
            proc.wait(2)
        except Exception:           # noqa: BLE001
            pass
        self._kill()

    def _fail(self, job: _Job, result: str) -> Tuple[None, str]:
        self._kill()
        now = self.clock()
        with self._cv:
            self._bad[job.key] = True
            while len(self._bad) > BAD_KEYS_MAX:
                self._bad.popitem(last=False)
            self._fails.append(now)
            while self._fails and self._fails[0] < now - FAILS_WINDOW_S:
                self._fails.popleft()
            off = len(self._fails) >= FAILS_MAX
            if off:
                self._off_until = now + OFF_S
                self._fails.clear()
        self.log("thumb ms=%d result=%s" % (int(self.timeout_s * 1000) if result == "timeout" else 0, result))
        if off:
            self.log("thumb ms=0 result=off")
        return None, result

    def _ask(self, job: _Job) -> Tuple[Optional[bytes], str]:
        if not self.running():
            self._kill()
            if not self._start():
                return self._fail(job, "crash")
        self._next_id += 1
        rid = self._next_id
        self.asked += 1
        try:
            self._proc.stdin.write(json.dumps({"id": rid, "path": job.path, "size": job.size}).encode("ascii") + b"\n")
            self._proc.stdin.flush()
        except (OSError, ValueError):
            return self._fail(job, "crash")
        try:
            line = self._replies.get(timeout=self.timeout_s)
        except queue.Empty:
            return self._fail(job, "timeout")
        if line is None:
            return self._fail(job, "crash")
        try:
            reply = json.loads(line.decode("ascii"))
            if reply.get("id") != rid:
                raise ValueError("id")
        except (ValueError, UnicodeDecodeError, AttributeError):
            return self._fail(job, "crash")
        png = None
        if reply.get("ok"):
            try:
                png = base64.b64decode(reply.get("png", ""), validate=True)
            except (ValueError, TypeError):
                png = None
            if png is not None and (len(png) > MAX_PNG or not png_size(png)):
                png = None
        if png is None:
            with self._cv:
                self._none[job.key] = True
                while len(self._none) > NONE_KEYS_MAX:
                    self._none.popitem(last=False)
            return None, "none"
        if self.cache is not None:
            self.cache.put(job.key, png)
        return png, "shell"


if __name__ == "__main__":
    sys.exit(worker_main())
