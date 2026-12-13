"""Ferry 2.2 PC explorer endpoints, read side (design §8.4; requirements X1, X2, S3): fs/roots, fs/list, fs/file,
fs/hash. Every path comes from fsguard.FsGuard.resolve; files are opened read-only and only streamed, never
executed or shell-opened. Nothing here writes, renames or deletes (test_fs_readonly_grep.py)."""
from __future__ import annotations

import hashlib
import os
import shutil
import stat
import threading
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
                                          limit=_int(q.get("limit"), fsguard.LIST_LIMIT))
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
                      ("fs", real), f=f)


_hash_lock = threading.Lock()
_hashes: "dict" = {}


def hash_(handler) -> None:
    """{"sha256","size","mtime_ns"} of the file as it is now (M209(2)); digest cached by (path, size, mtime_ns)."""
    try:
        _name, real, fd, st = _open_file(handler)
    except FsError as e:
        return send_error(handler, e)
    key = (real, st.st_size, st.st_mtime_ns)
    with _hash_lock:
        digest = _hashes.get(key)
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
        except OSError:
            return send_error(handler, FsError(403, "no_access", MSG_NO_ACCESS_FILE))
        digest = h.hexdigest()
        with _hash_lock:
            if len(_hashes) > 256:
                _hashes.clear()
            _hashes[key] = digest
    if fd >= 0:
        os.close(fd)
    handler.send_json(200, {"sha256": digest, "size": st.st_size, "mtime_ns": st.st_mtime_ns})
