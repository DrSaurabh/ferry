"""Ferry 2.2: the notification-area (tray) icon on Windows (design §9.1, G1, M222). ctypes only.

Own thread with a hidden top-level window and its message loop; Shell_NotifyIconW with Ferry's icon; the icon comes
back after Explorer restarts (TaskbarCreated). Menu: Open Ferry (default, also double-click) - Open received folder -
Quit Ferry. Quit asks only while a transfer is running. LRESULT/WPARAM/LPARAM are pointer-sized and every Windows
function gets full argtypes/restype (M222); the WNDPROC callback and the class atom are kept at module level so
they are never garbage-collected while Windows can call them.

Every Windows call goes through an ``Api`` object (user32/shell32/kernel32), so pytest drives the window procedure
with fakes on any OS. Python standard library only.
"""
from __future__ import annotations

import ctypes
import struct
import threading
from typing import Callable, Dict, Optional

LRESULT = ctypes.c_ssize_t
WPARAM = ctypes.c_size_t
LPARAM = ctypes.c_ssize_t
HANDLE = ctypes.c_void_p
HWND = HANDLE
HICON = HANDLE
HMENU = HANDLE
HINSTANCE = HANDLE
UINT = ctypes.c_uint
DWORD = ctypes.c_uint32
BOOL = ctypes.c_int
LPCWSTR = ctypes.c_wchar_p
_FUNCTYPE = getattr(ctypes, "WINFUNCTYPE", ctypes.CFUNCTYPE)
WNDPROC = _FUNCTYPE(LRESULT, HWND, UINT, WPARAM, LPARAM)

WM_NULL, WM_DESTROY, WM_CLOSE, WM_COMMAND = 0x0000, 0x0002, 0x0010, 0x0111
WM_CONTEXTMENU, WM_LBUTTONUP, WM_LBUTTONDBLCLK, WM_RBUTTONUP = 0x007B, 0x0202, 0x0203, 0x0205
WM_APP = 0x8000
WM_TRAY = WM_APP + 1
NIM_ADD, NIM_MODIFY, NIM_DELETE = 0, 1, 2
NIF_MESSAGE, NIF_ICON, NIF_TIP, NIF_INFO, NIIF_INFO = 0x1, 0x2, 0x4, 0x10, 0x1
MF_STRING, MF_SEPARATOR = 0x0, 0x800
TPM_RIGHTBUTTON, TPM_RETURNCMD = 0x0002, 0x0100
MB_YESNO, MB_ICONQUESTION, MB_SETFOREGROUND, MB_TOPMOST, IDYES = 0x4, 0x20, 0x10000, 0x40000, 6
IDI_APPLICATION = 32512
CLASS_NAME = "FerryTrayWindow"

CMD_OPEN, CMD_INBOX, CMD_UPDATES, CMD_QUIT = 1001, 1002, 1003, 1009
MENU = [(CMD_OPEN, "Open Ferry"), (CMD_INBOX, "Open received folder"), (CMD_UPDATES, "Check for updates"),
        (None, None), (CMD_QUIT, "Quit Ferry")]
TIP_READY = "Ferry — ready"
QUIT_BUSY_TEXT = "Something is still being copied or sent. Quit anyway?"


class POINT(ctypes.Structure):
    _fields_ = [("x", ctypes.c_long), ("y", ctypes.c_long)]


class MSG(ctypes.Structure):
    _fields_ = [("hwnd", HWND), ("message", UINT), ("wParam", WPARAM), ("lParam", LPARAM), ("time", DWORD),
                ("pt", POINT), ("lPrivate", DWORD)]


class WNDCLASSW(ctypes.Structure):
    _fields_ = [("style", UINT), ("lpfnWndProc", WNDPROC), ("cbClsExtra", ctypes.c_int), ("cbWndExtra", ctypes.c_int),
                ("hInstance", HINSTANCE), ("hIcon", HICON), ("hCursor", HANDLE), ("hbrBackground", HANDLE),
                ("lpszMenuName", LPCWSTR), ("lpszClassName", LPCWSTR)]


class GUID(ctypes.Structure):
    _fields_ = [("Data1", DWORD), ("Data2", ctypes.c_ushort), ("Data3", ctypes.c_ushort),
                ("Data4", ctypes.c_ubyte * 8)]


class NOTIFYICONDATAW(ctypes.Structure):
    _fields_ = [("cbSize", DWORD), ("hWnd", HWND), ("uID", UINT), ("uFlags", UINT), ("uCallbackMessage", UINT),
                ("hIcon", HICON), ("szTip", ctypes.c_wchar * 128), ("dwState", DWORD), ("dwStateMask", DWORD),
                ("szInfo", ctypes.c_wchar * 256), ("uVersion", UINT), ("szInfoTitle", ctypes.c_wchar * 64),
                ("dwInfoFlags", DWORD), ("guidItem", GUID), ("hBalloonIcon", HICON)]


SIGNATURES = {
    "user32": {
        "RegisterClassW": (ctypes.c_ushort, [ctypes.POINTER(WNDCLASSW)]),
        "CreateWindowExW": (HWND, [DWORD, LPCWSTR, LPCWSTR, DWORD, ctypes.c_int, ctypes.c_int, ctypes.c_int,
                                   ctypes.c_int, HWND, HMENU, HINSTANCE, ctypes.c_void_p]),
        "DefWindowProcW": (LRESULT, [HWND, UINT, WPARAM, LPARAM]),
        "DestroyWindow": (BOOL, [HWND]),
        "RegisterWindowMessageW": (UINT, [LPCWSTR]),
        "GetMessageW": (BOOL, [ctypes.POINTER(MSG), HWND, UINT, UINT]),
        "TranslateMessage": (BOOL, [ctypes.POINTER(MSG)]),
        "DispatchMessageW": (LRESULT, [ctypes.POINTER(MSG)]),
        "PostMessageW": (BOOL, [HWND, UINT, WPARAM, LPARAM]),
        "PostQuitMessage": (None, [ctypes.c_int]),
        "CreatePopupMenu": (HMENU, []),
        "AppendMenuW": (BOOL, [HMENU, UINT, ctypes.c_size_t, LPCWSTR]),
        "SetMenuDefaultItem": (BOOL, [HMENU, UINT, UINT]),
        "TrackPopupMenu": (BOOL, [HMENU, UINT, ctypes.c_int, ctypes.c_int, ctypes.c_int, HWND, ctypes.c_void_p]),
        "DestroyMenu": (BOOL, [HMENU]),
        "GetCursorPos": (BOOL, [ctypes.POINTER(POINT)]),
        "SetForegroundWindow": (BOOL, [HWND]),
        "MessageBoxW": (ctypes.c_int, [HWND, LPCWSTR, LPCWSTR, UINT]),
        "LoadIconW": (HICON, [HINSTANCE, ctypes.c_void_p]),
        "CreateIconFromResourceEx": (HICON, [ctypes.c_char_p, DWORD, BOOL, DWORD, ctypes.c_int, ctypes.c_int, UINT]),
        "DestroyIcon": (BOOL, [HICON]),
    },
    "shell32": {"Shell_NotifyIconW": (BOOL, [DWORD, ctypes.POINTER(NOTIFYICONDATAW)])},
    "kernel32": {"GetModuleHandleW": (HINSTANCE, [LPCWSTR])},
}

# M222: kept alive for the life of the process (Windows keeps calling the procedure).
_KEEP: Dict[str, object] = {}


class Api:
    """The three DLLs with argtypes/restype set from SIGNATURES (real ctypes DLLs or test fakes)."""

    def __init__(self, user32, shell32, kernel32):
        self.user32, self.shell32, self.kernel32 = user32, shell32, kernel32
        for dll_name, funcs in SIGNATURES.items():
            dll = getattr(self, dll_name)
            for fname, (restype, argtypes) in funcs.items():
                fn = getattr(dll, fname)
                fn.restype = restype
                fn.argtypes = argtypes

    @classmethod
    def windows(cls) -> "Api":
        return cls(ctypes.WinDLL("user32", use_last_error=True), ctypes.WinDLL("shell32", use_last_error=True),
                   ctypes.WinDLL("kernel32", use_last_error=True))


def icon_resource(size: int = 32) -> bytes:
    """Ferry's icon as an icon resource (BITMAPINFOHEADER + 32-bit BGRA rows bottom-up + AND mask) for
    CreateIconFromResourceEx: a blue rounded square with a white ferry (the ferry-icon.svg shapes, coarse)."""
    blue, white, wave, clear = (0xD8, 0x4E, 0x1D, 0xFF), (0xFF, 0xFF, 0xFF, 0xFF), (0xFD, 0xC5, 0x93, 0xFF), (0, 0, 0, 0)
    s = size / 100.0

    def px(x: int, y: int):
        u, v = (x + 0.5) / s, (y + 0.5) / s
        r = 22
        cx = min(max(u, r), 100 - r)
        cy = min(max(v, r), 100 - r)
        if (u - cx) ** 2 + (v - cy) ** 2 > r * r:
            return clear
        if 28 <= u <= 74 and 22 <= v <= 52:
            return white
        if 52 <= v <= 68:
            t = (v - 52) / 16.0
            if 18 + 10 * t <= u <= 82 - 10 * t:
                return white
        if 77 <= v <= 83 and 14 <= u <= 86:
            return wave
        return blue
    rows = []
    for y in range(size - 1, -1, -1):          # bottom-up
        rows.append(b"".join(bytes(px(x, y)) for x in range(size)))
    mask_row = b"\x00" * (((size + 31) // 32) * 4)
    header = struct.pack("<IiiHHIIiiII", 40, size, size * 2, 1, 32, 0, size * size * 4 + len(mask_row) * size,
                         0, 0, 0, 0)
    return header + b"".join(rows) + mask_row * size


class Tray:
    """One tray icon. ``actions``: open(), open_inbox(), quit(); ``busy()`` = a transfer is running;
    ``log(text)`` gets `tray action=…` lines."""

    def __init__(self, api: Api, actions: Dict[str, Callable[[], None]], busy: Callable[[], bool] = lambda: False,
                 log: Callable[[str], None] = lambda line: None):
        self.api = api
        self.actions = actions
        self.busy = busy
        self.log = log
        self.hwnd = None
        self.hicon = None
        self.tip = TIP_READY
        self.taskbar_created = 0
        self.ready = threading.Event()
        self.added = False
        self.thread: Optional[threading.Thread] = None

    # -- icon ---------------------------------------------------------------------------------------------------
    def _nid(self, flags: int) -> NOTIFYICONDATAW:
        nid = NOTIFYICONDATAW()
        nid.cbSize = ctypes.sizeof(NOTIFYICONDATAW)
        nid.hWnd = self.hwnd
        nid.uID = 1
        nid.uFlags = flags
        nid.uCallbackMessage = WM_TRAY
        nid.hIcon = self.hicon
        nid.szTip = self.tip[:127]
        return nid

    def add_icon(self) -> bool:
        self.added = bool(self.api.shell32.Shell_NotifyIconW(NIM_ADD, ctypes.byref(self._nid(NIF_MESSAGE | NIF_ICON | NIF_TIP))))
        return self.added

    def set_tip(self, text: str) -> None:
        if text == self.tip:
            return
        self.tip = text
        if self.hwnd:
            self.api.shell32.Shell_NotifyIconW(NIM_MODIFY, ctypes.byref(self._nid(NIF_TIP)))

    def balloon(self, text: str, title: str = "Ferry") -> bool:
        """Ph31 (design §9.3): one tray notification ("Ferry 2.2.300 is ready ..."); False when there is no icon."""
        if not self.hwnd or not self.added:
            return False
        nid = self._nid(NIF_INFO)
        nid.szInfo, nid.szInfoTitle, nid.dwInfoFlags = text[:255], title[:63], NIIF_INFO
        ok = bool(self.api.shell32.Shell_NotifyIconW(NIM_MODIFY, ctypes.byref(nid)))
        self.log("tray action=balloon result=%s" % ("ok" if ok else "failed"))
        return ok

    def remove_icon(self) -> None:
        if self.hwnd:
            self.api.shell32.Shell_NotifyIconW(NIM_DELETE, ctypes.byref(self._nid(0)))
            self.added = False

    def _load_icon(self):
        data = icon_resource(32)
        try:
            h = self.api.user32.CreateIconFromResourceEx(data, len(data), 1, 0x00030000, 32, 32, 0)
        except Exception:
            h = None
        return h or self.api.user32.LoadIconW(None, ctypes.c_void_p(IDI_APPLICATION))

    # -- window procedure ---------------------------------------------------------------------------------------
    def wndproc(self, hwnd, msg, wparam, lparam) -> int:
        try:
            if msg == WM_TRAY:
                ev = lparam & 0xFFFF
                if ev == WM_LBUTTONDBLCLK:
                    self.command(CMD_OPEN, via="double_click")
                elif ev in (WM_RBUTTONUP, WM_CONTEXTMENU):
                    self.show_menu()
                return 0
            if self.taskbar_created and msg == self.taskbar_created:   # Explorer restarted: the icon is gone
                ok = self.add_icon()
                self.log("tray action=readd result=%s" % ("ok" if ok else "failed"))
                return 0
            if msg == WM_COMMAND:
                self.command(wparam & 0xFFFF)
                return 0
            if msg == WM_CLOSE:
                self.api.user32.DestroyWindow(hwnd)
                return 0
            if msg == WM_DESTROY:
                self.remove_icon()
                self.api.user32.PostQuitMessage(0)
                return 0
        except Exception as e:                       # never let an exception cross into Windows
            self.log("tray action=error result=failed why=%s" % type(e).__name__)
            return 0
        return self.api.user32.DefWindowProcW(hwnd, msg, wparam, lparam)

    def show_menu(self) -> None:
        u = self.api.user32
        menu = u.CreatePopupMenu()
        try:
            for cmd, label in MENU:
                if cmd is None:
                    u.AppendMenuW(menu, MF_SEPARATOR, 0, None)
                elif cmd != CMD_UPDATES or "check_updates" in self.actions:
                    u.AppendMenuW(menu, MF_STRING, cmd, label)
            u.SetMenuDefaultItem(menu, CMD_OPEN, 0)
            pt = POINT()
            u.GetCursorPos(ctypes.byref(pt))
            u.SetForegroundWindow(self.hwnd)          # so the menu closes when the person clicks elsewhere
            cmd = u.TrackPopupMenu(menu, TPM_RIGHTBUTTON | TPM_RETURNCMD, pt.x, pt.y, 0, self.hwnd, None)
            u.PostMessageW(self.hwnd, WM_NULL, 0, 0)
        finally:
            u.DestroyMenu(menu)
        if cmd:
            self.command(cmd)

    def command(self, cmd: int, via: str = "menu") -> None:
        if cmd == CMD_OPEN:
            self.log("tray action=open via=%s" % via)
            self.actions["open"]()
        elif cmd == CMD_INBOX:
            self.log("tray action=open_inbox")
            self.actions["open_inbox"]()
        elif cmd == CMD_UPDATES and "check_updates" in self.actions:     # Ph31 (design §9.1/§9.3)
            self.log("tray action=check_updates")
            self.actions["check_updates"]()
        elif cmd == CMD_QUIT:
            if self.busy():
                answer = self.api.user32.MessageBoxW(self.hwnd, QUIT_BUSY_TEXT, "Ferry",
                                                     MB_YESNO | MB_ICONQUESTION | MB_SETFOREGROUND | MB_TOPMOST)
                if answer != IDYES:
                    self.log("tray action=quit result=cancelled busy=yes")
                    return
            self.log("tray action=quit result=ok")
            self.actions["quit"]()

    # -- thread -------------------------------------------------------------------------------------------------
    def create(self) -> bool:
        """Class, hidden window, icon (runs on the tray thread)."""
        u = self.api.user32
        hinst = self.api.kernel32.GetModuleHandleW(None)
        _KEEP["tray"] = self
        if "proc" not in _KEEP:
            _KEEP["proc"] = WNDPROC(lambda h, m, w, l: _KEEP["tray"].wndproc(h, m, w, l))
        if "atom" not in _KEEP:
            wc = WNDCLASSW()
            wc.lpfnWndProc = _KEEP["proc"]
            wc.hInstance = hinst
            wc.lpszClassName = CLASS_NAME
            _KEEP["wc"] = wc
            atom = u.RegisterClassW(ctypes.byref(wc))
            if not atom:
                return False
            _KEEP["atom"] = atom
        self.taskbar_created = u.RegisterWindowMessageW("TaskbarCreated")
        self.hwnd = u.CreateWindowExW(0, CLASS_NAME, "Ferry", 0, 0, 0, 0, 0, None, None, hinst, None)
        if not self.hwnd:
            return False
        self.hicon = self._load_icon()
        return self.add_icon()

    def _run(self) -> None:
        try:
            ok = self.create()
        except Exception as e:
            ok = False
            self.log("tray action=start result=failed why=%s" % type(e).__name__)
        else:
            self.log("tray action=start result=%s" % ("ok" if ok else "failed"))
        self.ready.set()
        if not self.hwnd:
            return
        msg = MSG()
        u = self.api.user32
        while u.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
            u.TranslateMessage(ctypes.byref(msg))
            u.DispatchMessageW(ctypes.byref(msg))

    def start(self, timeout: float = 5.0) -> bool:
        self.thread = threading.Thread(target=self._run, name="ferry-tray", daemon=True)
        self.thread.start()
        self.ready.wait(timeout)
        return self.added

    def stop(self, timeout: float = 2.0) -> None:
        if self.hwnd:
            self.api.user32.PostMessageW(self.hwnd, WM_CLOSE, 0, 0)
        if self.thread is not None:
            self.thread.join(timeout)
