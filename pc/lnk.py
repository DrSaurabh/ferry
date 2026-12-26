"""Ferry 2.3: where a Windows shortcut (.lnk) leads, as text (design 6, H237).

Reads bytes that are already in memory and gives one line of text. No Windows call, no file, no network: nothing is
resolved, searched or connected here. The text proves nothing; fsguard.FsGuard.follow decides what may be opened.
Format: MS-SHLLINK. Used, in this order: LinkInfo's path in Unicode, LinkInfo's path in the PC's code page (strictly),
the environment block. Arguments, working folder, icon, relative path, item list and tracker data are never used."""
from __future__ import annotations

import re
import struct
from typing import Callable, Mapping, Optional

MAX_BYTES = 1 << 20
CLSID = bytes.fromhex("0114020000000000c000000000000046")
HAS_ID_LIST, HAS_LINK_INFO, IS_UNICODE, NO_LINK_INFO, HAS_EXP_STRING = 0x1, 0x2, 0x80, 0x100, 0x200
STRINGS = (0x4, 0x8, 0x10, 0x20, 0x40)            # name, relative path, working folder, arguments, icon: skipped
LOCAL_PATH, NETWORK_PATH = 0x1, 0x2               # LinkInfoFlags
DRIVE_REMOTE = 4
ENV_BLOCK = 0xA0000001
ENV_NAMES = {"userprofile", "homedrive", "homepath", "public", "onedrive", "systemdrive"}
NETWORK = "\\\\"                                  # the answer for every place on another computer: which one isn't read


class LnkError(Exception):
    """``reason``: windows_item (the link holds no path: Control Panel, a store app …) | unreadable."""

    def __init__(self, reason: str):
        super().__init__(reason)
        self.reason = reason


def target(data: bytes, env: Mapping[str, str], ansi: Callable[[bytes], str]) -> str:
    """The path text in the shortcut, such as ``C:\\Photos\\a.jpg``; it starts with ``\\\\`` for another computer.
    ``ansi`` decodes the PC's code page and raises ValueError for bytes that aren't in it. Raises only LnkError."""
    if len(data) > MAX_BYTES:
        raise LnkError("unreadable")
    try:
        path = _target(data, env, ansi)
    except (ValueError, IndexError, struct.error):          # cut off, wrong lengths, wrong characters
        raise LnkError("unreadable") from None
    if not path:
        raise LnkError("windows_item")
    return path


def _part(b: bytes, at: int, size: int) -> bytes:
    if at < 0 or size < 0 or at + size > len(b):
        raise ValueError("outside")
    return b[at:at + size]


def _u16(b: bytes, at: int) -> int:
    return struct.unpack("<H", _part(b, at, 2))[0]


def _u32(b: bytes, at: int) -> int:
    return struct.unpack("<I", _part(b, at, 4))[0]


def _bytes_at(b: bytes, at: int) -> bytes:
    """Up to the zero byte; without one it is damaged (index raises ValueError)."""
    if at >= len(b):
        raise ValueError("outside")
    return b[at:b.index(b"\x00", at)]


def _unicode_at(b: bytes, at: int) -> str:
    end = at
    while _part(b, end, 2) != b"\x00\x00":
        end += 2
    return b[at:end].decode("utf-16-le")


def _target(d: bytes, env: Mapping[str, str], ansi: Callable[[bytes], str]) -> str:
    if _u32(d, 0) != 0x4C or _part(d, 4, 16) != CLSID:
        raise ValueError("not a shortcut")
    flags = _u32(d, 0x14)
    at = 0x4C
    if flags & HAS_ID_LIST:
        at += 2 + _u16(d, at)
    path = ""
    if flags & HAS_LINK_INFO:
        size = _u32(d, at)
        if size < 0x1C:
            raise ValueError("LinkInfo")
        if not flags & NO_LINK_INFO:
            path = _link_info(_part(d, at, size), ansi)
        at += size
    return path or _env_path(d, at, flags, env, ansi)


def _link_info(b: bytes, ansi: Callable[[bytes], str]) -> str:
    """The local path; a folder that is shared, too, has both paths and the local one counts. NETWORK when there is
    only the other one, "" when there is none."""
    header, flags = _u32(b, 4), _u32(b, 8)
    if not flags & LOCAL_PATH:
        return NETWORK if flags & NETWORK_PATH else ""

    def text(at: int, unicode_at: int) -> str:
        """Windows writes the Unicode one only when the code page can't hold the name; then it is the right one."""
        u = _u32(b, unicode_at) if header >= 0x24 else 0
        s = _unicode_at(b, u) if u else ""
        a = _u32(b, at)
        return s or (ansi(_bytes_at(b, a)) if a else "")

    volume = _u32(b, 0x0C)
    if volume and _u32(b, volume + 4) == DRIVE_REMOTE:
        return NETWORK
    base, rest = text(0x10, 0x1C), text(0x18, 0x20)
    if base and rest and not base.endswith("\\"):
        base += "\\"
    return base + rest


def _env_path(d: bytes, at: int, flags: int, env: Mapping[str, str], ansi: Callable[[bytes], str]) -> str:
    if not flags & HAS_EXP_STRING:
        return ""
    for f in STRINGS:
        if flags & f:
            at += 2 + _u16(d, at) * (2 if flags & IS_UNICODE else 1)
    while True:
        size = _u32(d, at)
        if size < 4:                                        # the end mark
            return ""
        block = _part(d, at, size)
        if size >= 8 and _u32(block, 4) == ENV_BLOCK:
            wide = _unicode_at(_part(block, 8 + 260, 520) + b"\x00\x00", 0)
            return _expand(wide or ansi(_bytes_at(_part(block, 8, 260) + b"\x00", 0)), env)
        at += size


def _expand(s: str, env: Mapping[str, str]) -> str:
    def value(m) -> str:
        name = m.group(1)
        v: Optional[str] = None
        if name.lower() in ENV_NAMES:
            v = next((x for k, x in env.items() if k.lower() == name.lower()), None)
        if not v:
            raise ValueError("variable")
        return v
    return re.sub(r"%([^%]*)%", value, s)
