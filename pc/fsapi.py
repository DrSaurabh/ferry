"""Ferry 2.2 PC explorer endpoints (design §8.3-§8.4; requirements X1-X3, X5, S3): fs/roots, fs/list, fs/file,
fs/hash, fs/shortcut (2.3), fs/thumb (EXIF thumbnails, then the Windows thumbnail worker in thumbs.py, Ph33, M205), fs/search and
POST fs/mkdir. Every path comes from fsguard.FsGuard;
files are opened read-only and only streamed, never executed or shell-opened. The one writer here is `mkdir`
(os.mkdir of one new folder inside a checked destination); nothing renames or deletes (test_fs_readonly_grep.py)."""
from __future__ import annotations

import collections
import hashlib
import json
import os
import shutil
import stat
import threading
import time
from typing import List, Optional, Tuple
from urllib.parse import parse_qs, urlsplit

import fsguard
from fsguard import FsError

MSG_NO_ACCESS_FILE = "Windows doesn't let Ferry open this file"
O_READ = os.O_RDONLY | getattr(os, "O_BINARY", 0) | getattr(os, "O_NOINHERIT", 0)
CHUNK = 1 << 20


def location(handler) -> Tuple[str, List[str]]:
    """{root, parts} from the query: root=C&p=Photos&p=2024 (UTF-8). Bytes that are not UTF-8 become lone
    surrogates, which the syntax rule refuses (400 bad_name)."""
    q = parse_qs(urlsplit(handler.path).query, keep_blank_values=True, errors="surrogateescape")
    if len(q.get("p", [])) > fsguard.MAX_PARTS:
        raise FsError(400, "path_too_long")
    root = (q.get("root") or [""])[-1]
    return root, q.get("p", [])


def send_error(handler, e: FsError) -> None:
    handler._error = handler._error or "fs %s" % e.reason
    handler.send_json(e.status, e.to_json())


def _int(v: Optional[str], default: int) -> int:
    try:
        return int(v) if v not in (None, "") else default
    except ValueError:
        raise FsError(400, "bad_request", "That request isn't right.")


def roots(handler) -> None:
    out = []
    for r in handler.app.fsguard.roots.all():
        row = {"id": r.id, "label": r.label, "kind": r.kind}
        if r.kind == "drive":
            try:
                u = shutil.disk_usage(r.path)
                row["free"], row["total"] = u.free, u.total
            except OSError:
                row["free"] = row["total"] = None
        out.append(row)
    handler.send_json(200, {"roots": out})


def listing(handler) -> None:
    try:
        root, parts = location(handler)
        q = handler.q
        sort = "date" if q.get("sort") == "date" else "name"
        res = handler.app.fsguard.listing(root, parts, sort=sort, offset=_int(q.get("offset"), 0),
                                          limit=_int(q.get("limit"), fsguard.LIST_LIMIT),
                                          media=shell_thumbs(handler) is not None)
    except FsError as e:
        return send_error(handler, e)
    handler._outcome = "fs list %s (%d parts) %d entries" % (root, len(parts), res["total"])
    handler.send_json(200, res)


def _open_file(handler) -> Tuple[str, str, int, os.stat_result]:
    """(name, real path, fd, fstat) of a listed regular file; FsError otherwise."""
    root, parts = location(handler)
    _r, entry, real = handler.app.fsguard.resolve_entry(root, parts)
    if entry is None or entry.is_dir:
        raise fsguard.not_found()
    try:
        fd = os.open(real, O_READ)
    except (FileNotFoundError, NotADirectoryError):
        raise fsguard.not_found()
    except OSError:
        raise FsError(403, "no_access", MSG_NO_ACCESS_FILE)
    try:
        st = os.fstat(fd)
    except OSError:
        os.close(fd)
        raise fsguard.not_found()
    if not stat.S_ISREG(st.st_mode):
        os.close(fd)
        raise fsguard.not_found()
    return entry.name, real, fd, st


def file(handler, guess_type) -> None:
    try:
        name, real, fd, st = _open_file(handler)
    except FsError as e:
        return send_error(handler, e)
    f = os.fdopen(fd, "rb")
    handler.send_file(real, name, guess_type(name), st.st_size, st.st_mtime_ns, name, fsguard.MSG_NOT_FOUND,
                      ("fs", real), f=f, foreign=True)


def shortcut(handler) -> None:
    """2.3 (design 6): where a shortcut leads. The request names the shortcut by its own place; nobody can hand over
    a target, and the log gets the result only."""
    note = handler.app.reqlog_event
    try:
        root, parts = location(handler)
        target = handler.app.fsguard.follow(root, parts)
    except FsError as e:
        note("shortcut result=%s" % e.reason)
        return send_error(handler, e)
    note("shortcut result=ok")
    handler.send_json(200, {"target": target})


_hash_lock = threading.Lock()
_hashes: "collections.OrderedDict" = collections.OrderedDict()
HASH_MEMORY = 5000                       # 2.3 (design 7, step 3): the last look before deleting asks for many files again


def hash_(handler) -> None:
    """{"sha256","size","mtime_ns"} of the file as it is now (M209(2)); digest cached by (path, size, mtime_ns).
    2.3: ``fresh=1`` reads the file whatever is remembered, and then remembers it (rule 0, clause 7)."""
    try:
        _name, real, fd, st = _open_file(handler)
    except FsError as e:
        return send_error(handler, e)
    key = (real, st.st_size, st.st_mtime_ns)
    with _hash_lock:
        digest = None if handler.q.get("fresh") == "1" else _hashes.get(key)
        if digest is not None:
            _hashes.move_to_end(key)
    if digest is None:
        h = hashlib.sha256()
        try:
            with os.fdopen(fd, "rb") as f:
                fd = -1
                while True:
                    b = f.read(CHUNK)
                    if not b:
                        break
                    h.update(b)
                after = os.fstat(f.fileno())
        except OSError:
            return send_error(handler, FsError(403, "no_access", MSG_NO_ACCESS_FILE))
        digest = h.hexdigest()
        with _hash_lock:
            _hashes.pop(key, None)
            if (after.st_size, after.st_mtime_ns) == key[1:]:      # written to while it was read: not remembered
                _hashes[key] = digest
            while len(_hashes) > HASH_MEMORY:
                _hashes.popitem(last=False)
    if fd >= 0:
        os.close(fd)
    if handler.app.inbox.take_flip_down():                  # CI only (--test-flip-hash, Ph27a)
        digest = digest[::-1] if digest[::-1] != digest else "0" * 64
    handler.send_json(200, {"sha256": digest, "size": st.st_size, "mtime_ns": st.st_mtime_ns})


# ---------------------------------------------------------------------------------------------------------------
# fs/search (X5)
# ---------------------------------------------------------------------------------------------------------------

def search(handler) -> None:
    try:
        root, parts = location(handler)
        q = handler.q.get("q", "")
        res = handler.app.fsguard.search(root, parts, q)
    except FsError as e:
        return send_error(handler, e)
    handler._outcome = "fs search %s (%d parts) %d results%s" % (root, len(parts), len(res["results"]),
                                                                  " truncated" if res["truncated"] else "")
    handler.send_json(200, res)


# ---------------------------------------------------------------------------------------------------------------
# POST fs/mkdir (§8.3): one new folder inside a checked destination; an existing folder is returned
# ---------------------------------------------------------------------------------------------------------------

MKDIR_MAX_BODY = 4096                      # guard.LIMITS["json_mkdir"]
MSG_MKDIR_NAME = "A folder name can't use these characters: < > : \" / \\ | ? * or end with a dot or a space."
MSG_MKDIR_FILE = "There is already a file with that name here."


def _read_json(handler, limit: int):
    length = handler.content_length()
    if length is None or length < 0:
        handler.close_connection = True
        raise FsError(411 if length is None else 400, "bad_request", "That request isn't right.")
    if length > limit:
        handler.drain(length)
        raise FsError(413, "too_large", "That request is too large.")
    body = b""
    while len(body) < length:
        b = handler.rfile.read(length - len(body))
        if not b:
            break
        body += b
    handler._nbytes += len(body)
    if len(body) < length:
        handler.close_connection = True
        raise FsError(400, "bad_request", "That request isn't right.")
    try:
        req = json.loads(body.decode("utf-8"))
    except (ValueError, UnicodeDecodeError, RecursionError):
        raise FsError(400, "bad_request", "That request isn't right.")
    if not isinstance(req, dict):
        raise FsError(400, "bad_request", "That request isn't right.")
    return req


def mkdir(handler, sanitize) -> None:
    """{root, parts, name} → {"parts": [...], "existed": bool}. The parent must pass check_dest (§8.3); the name
    must pass the §8.2.1 syntax rule, come out of ``sanitize`` (ferry.sanitize_name) unchanged, and not make a
    refused destination (Startup, PowerShell, dot-folders: M206(c)). Never creates parents or anything else."""
    g = handler.app.fsguard
    try:
        req = _read_json(handler, MKDIR_MAX_BODY)
        root, parts, name = req.get("root"), req.get("parts", []), req.get("name")
        if not isinstance(root, str) or not isinstance(parts, list) or not all(isinstance(p, str) for p in parts):
            raise FsError(400, "bad_request", "That request isn't right.")
        parent = g.check_dest(root, parts)
        if not isinstance(name, str) or not fsguard.part_syntax_ok(name) or sanitize(name, parent) != name:
            raise FsError(400, "bad_name", MSG_MKDIR_NAME)
        target = os.path.join(parent, name)
        why = g.dest_rule(target)
        if why:
            raise FsError(400, "bad_name", why)
        existed = False
        try:
            os.mkdir(target)
        except FileExistsError:
            existed = True
        except OSError:
            raise FsError(409, "bad_destination", "Windows doesn't let Ferry make a folder here.")
        g.forget_dest()
        try:
            _r, entry, _real = g.resolve_entry(root, list(parts) + [name])
        except FsError:
            entry = None
        if entry is None or not entry.is_dir:          # a file, a hidden or a refused entry already has that name
            raise FsError(409, "bad_name", MSG_MKDIR_FILE)
    except FsError as e:
        return send_error(handler, e)
    handler._outcome = "fs mkdir %s (%d parts) %s" % (root, len(parts) + 1, "existed" if existed else "made")
    handler.send_json(200, {"parts": list(parts) + [name], "existed": existed})


# ---------------------------------------------------------------------------------------------------------------
# fs/thumb (§8.4 (1), M205): the EXIF IFD1 thumbnail of a JPEG, from its first 128 KB; anything else 404
# ---------------------------------------------------------------------------------------------------------------

THUMB_READ = 128 << 10
THUMB_MIN_PX = 120
THUMB_MAX_BYTES = 64 << 10


def exif_thumbnail(data: bytes) -> Optional[bytes]:
    """The JPEG thumbnail embedded in a JPEG's EXIF (IFD1 tags 0x0201/0x0202) when its larger side is at least
    120 px, else None. Bounds-checked everywhere; never raises (S5, test_exif_fuzz.py)."""
    try:
        return _exif_thumbnail(data)
    except Exception:
        return None


def _exif_thumbnail(data: bytes) -> Optional[bytes]:
    if not isinstance(data, (bytes, bytearray)) or data[:2] != b"\xff\xd8":
        return None
    i, n = 2, len(data)
    while i + 4 <= n:
        if data[i] != 0xFF:
            return None
        marker = data[i + 1]
        if marker in (0xD9, 0xDA):
            return None
        seglen = int.from_bytes(data[i + 2:i + 4], "big")
        if seglen < 2:
            return None
        if marker == 0xE1 and data[i + 4:i + 10] == b"Exif\x00\x00":
            return _tiff_thumbnail(bytes(data[i + 10:i + 2 + seglen]))
        i += 2 + seglen
    return None


def _tiff_thumbnail(t: bytes) -> Optional[bytes]:
    if t[:4] not in (b"II*\x00", b"MM\x00*"):
        return None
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

    ifd0 = u32(4)
    count0 = u16(ifd0)
    if count0 > 1000:
        return None
    ifd1 = u32(ifd0 + 2 + 12 * count0)
    if ifd1 == 0 or ifd1 == ifd0:
        return None
    count1 = u16(ifd1)
    if count1 > 1000:
        return None
    off = length = None
    for k in range(count1):
        e = ifd1 + 2 + 12 * k
        tag = u16(e)
        if tag in (0x0201, 0x0202):
            typ = u16(e + 2)
            v = u32(e + 8) if typ == 4 else (u16(e + 8) if typ == 3 else None)
            if tag == 0x0201:
                off = v
            else:
                length = v
    if off is None or not length or length > THUMB_MAX_BYTES or off < 8 or off + length > n:
        return None
    thumb = t[off:off + length]
    size = jpeg_size(thumb)
    if size is None or max(size) < THUMB_MIN_PX:
        return None
    return thumb


def jpeg_size(data: bytes) -> Optional[Tuple[int, int]]:
    """(width, height) from a JPEG's SOF marker, or None. Never raises."""
    try:
        if data[:2] != b"\xff\xd8":
            return None
        i, n = 2, len(data)
        while i + 4 <= n:
            if data[i] != 0xFF:
                return None
            marker = data[i + 1]
            if marker == 0xFF:                  # fill byte
                i += 1
                continue
            if marker in (0xD9, 0xDA):
                return None
            seglen = int.from_bytes(data[i + 2:i + 4], "big")
            if seglen < 2:
                return None
            if marker in (0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
                if i + 9 > n:
                    return None
                h = int.from_bytes(data[i + 5:i + 7], "big")
                w = int.from_bytes(data[i + 7:i + 9], "big")
                return (w, h) if w and h else None
            i += 2 + seglen
        return None
    except Exception:
        return None


def shell_thumbs(handler):
    """The Windows shell thumbnail worker manager (thumbs.ShellThumbs, Ph33) or None (not Windows, test servers)."""
    return getattr(handler.app, "thumbs", None)


def thumb(handler) -> None:
    """§8.4: (1) a JPEG's EXIF thumbnail, else (2) the shell worker's PNG (media files only, M205; any failure, hang
    or crash of the worker is a 404 here), else 404 and the client shows the type icon. Logged as `thumb ms= result=`
    (M241) in the request line's outcome."""
    t0 = time.monotonic()
    result = "none"
    try:
        root, parts = location(handler)
        _r, entry, real = handler.app.fsguard.resolve_entry(root, parts)
        worker = shell_thumbs(handler)
        if entry is None or not fsguard.thumb_possible(entry, worker is not None):
            raise fsguard.not_found()
        img, ctype = None, "image/jpeg"
        if os.path.splitext(entry.name)[1].lower() in fsguard.EXIF_THUMB_EXT:
            try:
                fd = os.open(real, O_READ)
            except OSError:
                raise fsguard.not_found()
            try:
                with os.fdopen(fd, "rb") as f:
                    data = f.read(THUMB_READ)
            except OSError:
                raise fsguard.not_found()
            img = exif_thumbnail(data)
            result = "exif" if img is not None else "none"
        if img is None and worker is not None:
            size = max(32, min(512, _int(handler.q.get("size"), 256)))
            img, result = worker.get(real, size, "%s|%d|%d|%d" % (real, entry.size, entry.mtime_ns, size))
            ctype = "image/png"
        if img is None:
            raise fsguard.not_found()
    except FsError as e:
        handler._outcome = "thumb ms=%d result=%s" % ((time.monotonic() - t0) * 1000, result)
        return send_error(handler, e)
    handler._outcome = "thumb ms=%d result=%s %d bytes" % ((time.monotonic() - t0) * 1000, result, len(img))
    handler.send_bytes(200, img, ctype, {"Cache-Control": "max-age=300"})
