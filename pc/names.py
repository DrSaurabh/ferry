"""Ferry 2.3: the PC's id and device names (design 1.1, H248). Python standard library only.

The id is computed from the machine, so it stays the same when ferry-state.json can't be written, is damaged or was
rewritten by 2.2. Rules and vectors of the names: testdata/v2.3/names.json (Kotlin: DeviceName).
The machine value and the account name never leave this module: they are never logged, stored or sent as they are.
"""
from __future__ import annotations

import hashlib
import os
import re
import secrets
import socket
from typing import Callable, Optional

NAME_MAX = 40                                   # UTF-16 units
ID_WORD = "ferry device id 1"                   # fixed words: never change them, every PC's id hangs on the first
MARK_WORD = "ferry device mark 1"
UNREAD_WORD = "ferry device mark without machine 1"
RX_ID = re.compile(r"[0-9a-f]{16}")
IS_WIN = os.name == "nt"

_BLANK = {0x20, 0x85, 0xA0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000} | set(range(0x09, 0x0E)) \
    | set(range(0x2000, 0x200B))
_DROPPED = set(range(0x00, 0x20)) | set(range(0x7F, 0xA0)) | {0x061C, 0x200B, 0x200E, 0x200F, 0x2060, 0xFEFF} \
    | set(range(0x202A, 0x202F)) | set(range(0x2066, 0x206A)) | set(range(0xD800, 0xE000))


def clean_name(raw) -> str:
    """"" = use the default name."""
    out, gap = "", False
    for ch in raw if isinstance(raw, str) else "":
        cp = ord(ch)
        if cp in _BLANK:
            gap = True
        elif cp not in _DROPPED:
            out += (" " if gap and out else "") + ch
            gap = False
    units = 0
    for i, ch in enumerate(out):
        units += 2 if ord(ch) > 0xFFFF else 1
        if units > NAME_MAX:
            return out[:i].rstrip(" \u200d")
    return out


def default_name() -> str:
    return clean_name(computer_name().split(".")[0]) or "PC"


def id_ok(s) -> bool:
    return isinstance(s, str) and RX_ID.fullmatch(s) is not None


def wrong_device(own: Optional[str], header: Optional[str]) -> bool:
    """X-Ferry-To (plan 2.1, B432): True = meant for another device. Missing or empty = no check (2.2)."""
    header = (header or "").strip()
    return bool(header) and header != own


# ----------------------------------------------------------------------------------------- this machine
def computer_name() -> str:
    try:
        return socket.gethostname()
    except OSError:
        return ""


def account_name() -> str:
    try:
        if IS_WIN:
            import ctypes
            n = ctypes.c_ulong(257)
            buf = ctypes.create_unicode_buffer(n.value)
            if ctypes.WinDLL("advapi32").GetUserNameW(buf, ctypes.byref(n)):
                return buf.value
        else:
            return "uid %d" % os.getuid()
    except Exception:
        pass
    return os.environ.get("USERNAME") or os.environ.get("USER") or ""


def machine_value(is_win: bool = IS_WIN, reg=None, path: str = "/etc/machine-id") -> Optional[str]:
    """Windows' MachineGuid (64-bit view) or /etc/machine-id; None when it can't be read."""
    try:
        if is_win:
            if reg is None:
                import winreg as reg
            with reg.OpenKey(reg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Microsoft\Cryptography", 0,
                             reg.KEY_READ | reg.KEY_WOW64_64KEY) as k:
                v, _ = reg.QueryValueEx(k, "MachineGuid")
        else:
            with open(path, encoding="ascii") as f:
                v = f.read(200)
    except (OSError, ValueError, ImportError):
        return None
    v = v.strip().lower() if isinstance(v, str) else ""
    return v if len(v) >= 16 and v != "uninitialized" else None      # systemd's word before the first boot ended


# ----------------------------------------------------------------------------------------- the id
def _hash(*parts: str) -> str:
    return hashlib.sha256("\n".join(parts).encode("utf-8", "surrogatepass")).hexdigest()


def device_id(state, computer: str, machine: Optional[str], account: str) -> Optional[str]:
    """H248. ``state``: ferry.State (``data``, ``save() -> bool``). None = answer without an id, like 2.2."""
    computer, account = computer.lower(), account.lower()            # Windows may spell both in either case
    stored, mark = state.data.get("device_id"), state.data.get("device_id_machine")
    unread_mark = _hash(UNREAD_WORD, computer, account)

    def keep(new_id: str, new_mark: str) -> bool:
        state.data["device_id"], state.data["device_id_machine"] = new_id, new_mark
        return state.save() is True

    if machine is None:
        if id_ok(stored):
            # Another mark: made here while the machine value could be read, or copied from another PC. Nobody can tell,
            # so nothing is sent and nothing overwritten (B451).
            return stored if mark == unread_mark else None
        return state.data["device_id"] if keep(secrets.token_hex(8), unread_mark) else None
    this_mark = _hash(MARK_WORD, machine, account)
    if id_ok(stored) and mark == this_mark:
        return stored                                                # also after the computer was renamed
    if id_ok(stored) and mark == unread_mark:                        # made while the value couldn't be read: stays
        keep(stored, this_mark)
        return stored
    keep(_hash(ID_WORD, machine, computer, account)[:16], this_mark)
    return state.data["device_id"]


def this_device_id(state, warn: Callable[[str], None] = lambda s: None) -> Optional[str]:
    i = device_id(state, computer_name(), machine_value(), account_name())
    if i is None:
        warn("This PC has no id yet: other devices know it by its address only")
    return i
