"""2.2 Ph26a: the tray icon (design §9.1, G1, M222) driven through fake user32/shell32/kernel32."""
import ctypes
import os
import sys
import time

import pytest

import tray


class Fn:
    def __init__(self, name, log, ret=1):
        self.name, self.log, self.ret = name, log, ret
        self.argtypes = self.restype = None

    def __call__(self, *a):
        self.log.append((self.name,) + a)
        return self.ret(*a) if callable(self.ret) else self.ret


class Dll:
    def __init__(self, names, log, rets=None):
        for n in names:
            setattr(self, n, Fn(n, log, (rets or {}).get(n, 1)))


def fake_api(rets=None, log=None):
    log = [] if log is None else log
    rets = dict({"RegisterWindowMessageW": 0xC123, "CreateWindowExW": 0x1234, "TrackPopupMenu": 0,
                 "MessageBoxW": tray.IDYES, "DefWindowProcW": 77, "CreateIconFromResourceEx": 0x55,
                 "GetMessageW": 0}, **(rets or {}))
    api = tray.Api(Dll(tray.SIGNATURES["user32"], log, rets), Dll(tray.SIGNATURES["shell32"], log, rets),
                   Dll(tray.SIGNATURES["kernel32"], log, rets))
    return api, log


def make(rets=None, busy=False):
    api, log = fake_api(rets)
    done, lines = [], []
    t = tray.Tray(api, {"open": lambda: done.append("open"), "open_inbox": lambda: done.append("inbox"),
                        "quit": lambda: done.append("quit"), "check_updates": lambda: done.append("updates")}, busy=lambda: busy, log=lines.append)
    assert t.create()
    return t, api, log, done, lines


def calls(log, name):
    return [c for c in log if c[0] == name]


def test_pointer_sized_types():
    """M222: LRESULT/WPARAM/LPARAM are pointer-sized, incl. DefWindowProcW and the WNDPROC callback."""
    p = ctypes.sizeof(ctypes.c_void_p)
    assert ctypes.sizeof(tray.LRESULT) == ctypes.sizeof(tray.WPARAM) == ctypes.sizeof(tray.LPARAM) == p
    assert tray.LRESULT is ctypes.c_ssize_t and tray.WPARAM is ctypes.c_size_t and tray.LPARAM is ctypes.c_ssize_t
    api, _ = fake_api()
    d = api.user32.DefWindowProcW
    assert d.restype is tray.LRESULT and d.argtypes == [tray.HWND, tray.UINT, tray.WPARAM, tray.LPARAM]
    assert tray.WNDPROC._restype_ is tray.LRESULT
    assert tray.WNDPROC._argtypes_ == (tray.HWND, tray.UINT, tray.WPARAM, tray.LPARAM)
    for dll, funcs in tray.SIGNATURES.items():
        for name in funcs:
            fn = getattr(getattr(api, dll), name)
            assert fn.argtypes is not None, name                 # every function has argtypes/restype


def test_callback_and_class_kept_alive():
    t, api, log, done, lines = make()
    assert isinstance(tray._KEEP["proc"], tray.WNDPROC) and tray._KEEP["atom"] and tray._KEEP["tray"] is t
    assert calls(log, "RegisterWindowMessageW")[0][1] == "TaskbarCreated"
    add = calls(log, "Shell_NotifyIconW")
    assert add and add[0][1] == tray.NIM_ADD and t.added


def test_double_click_opens_and_menu_actions():
    t, api, log, done, lines = make()
    assert t.wndproc(t.hwnd, tray.WM_TRAY, 1, tray.WM_LBUTTONDBLCLK) == 0
    assert done == ["open"] and lines[-1] == "tray action=open via=double_click"
    for cmd, want in ((tray.CMD_OPEN, "open"), (tray.CMD_INBOX, "inbox"), (tray.CMD_UPDATES, "updates"),
                      (tray.CMD_QUIT, "quit")):
        api.user32.TrackPopupMenu.ret = cmd
        t.wndproc(t.hwnd, tray.WM_TRAY, 1, tray.WM_RBUTTONUP)
        assert done[-1] == want
    labels = [c[4] for c in calls(log, "AppendMenuW") if c[4]]
    # Ph31 (design §9.1): "Check for updates" joined the menu (adapted deliberately)
    assert labels[:4] == ["Open Ferry", "Open received folder", "Check for updates", "Quit Ferry"]
    assert calls(log, "SetMenuDefaultItem")[0][2] == tray.CMD_OPEN
    assert len(calls(log, "DestroyMenu")) == 4
    assert "tray action=check_updates" in lines
    assert "tray action=quit result=ok" in lines


def test_quit_asks_only_while_busy():
    t, api, log, done, lines = make(busy=True, rets={"MessageBoxW": 7})       # IDNO
    t.command(tray.CMD_QUIT)
    assert done == [] and calls(log, "MessageBoxW")[0][2] == "Something is still being copied or sent. Quit anyway?"
    assert lines[-1] == "tray action=quit result=cancelled busy=yes"
    api.user32.MessageBoxW.ret = tray.IDYES
    t.command(tray.CMD_QUIT)
    assert done == ["quit"]
    t2, api2, log2, done2, _ = make(busy=False)
    t2.command(tray.CMD_QUIT)
    assert done2 == ["quit"] and calls(log2, "MessageBoxW") == []


def test_taskbar_created_readds_icon():
    t, api, log, done, lines = make()
    n = len(calls(log, "Shell_NotifyIconW"))
    assert t.wndproc(t.hwnd, 0xC123, 0, 0) == 0
    c = calls(log, "Shell_NotifyIconW")
    assert len(c) == n + 1 and c[-1][1] == tray.NIM_ADD and lines[-1] == "tray action=readd result=ok"


def test_other_messages_go_to_defwindowproc_and_destroy_removes_icon():
    t, api, log, done, lines = make()
    assert t.wndproc(t.hwnd, 0x0024, 5, 6) == 77
    assert calls(log, "DefWindowProcW")[-1] == ("DefWindowProcW", t.hwnd, 0x0024, 5, 6)
    t.wndproc(t.hwnd, tray.WM_CLOSE, 0, 0)
    assert calls(log, "DestroyWindow")
    t.wndproc(t.hwnd, tray.WM_DESTROY, 0, 0)
    assert calls(log, "Shell_NotifyIconW")[-1][1] == tray.NIM_DELETE and calls(log, "PostQuitMessage")


def test_action_error_never_escapes():
    api, log = fake_api()
    lines = []
    t = tray.Tray(api, {"open": lambda: 1 / 0, "open_inbox": None, "quit": None}, log=lines.append)
    t.create()
    assert t.wndproc(t.hwnd, tray.WM_TRAY, 1, tray.WM_LBUTTONDBLCLK) == 0
    assert lines[-1].startswith("tray action=error result=failed")


def test_tooltip():
    t, api, log, done, lines = make()
    assert calls(log, "Shell_NotifyIconW")[0][2]._obj.szTip == "Ferry — ready"
    t.set_tip("Ferry — 2 transfers running")
    c = calls(log, "Shell_NotifyIconW")[-1]
    assert c[1] == tray.NIM_MODIFY and c[2]._obj.szTip == "Ferry — 2 transfers running"
    n = len(calls(log, "Shell_NotifyIconW"))
    t.set_tip("Ferry — 2 transfers running")
    assert len(calls(log, "Shell_NotifyIconW")) == n


def test_failed_start_is_logged():
    api, log = fake_api({"CreateWindowExW": 0})
    lines = []
    t = tray.Tray(api, {}, log=lines.append)
    assert t.start(timeout=2) is False
    assert lines == ["tray action=start result=failed"]


def test_icon_resource_shape():
    data = tray.icon_resource(32)
    assert len(data) == 40 + 32 * 32 * 4 + 32 * 4
    assert data[:4] == (40).to_bytes(4, "little")
    pix = data[40:40 + 32 * 32 * 4]
    assert pix[3::4].count(0xFF) > 800                    # mostly opaque, corners clear
    assert pix[3] == 0


@pytest.mark.skipif(os.name != "nt", reason="real Windows tray")
def test_smoke_nim_add_on_windows():
    """Ph26a Done: a smoke NIM_ADD on windows-latest. Uncertain on a service desktop: logged, not gating."""
    lines = []
    t = tray.Tray(tray.Api.windows(), {"open": lambda: None, "open_inbox": lambda: None, "quit": lambda: None},
                  log=lines.append)
    ok = t.start(timeout=5)
    try:
        sys.stdout.write("\nNIM_ADD smoke: hwnd=%s added=%s lines=%s\n" % (bool(t.hwnd), ok, lines))
        assert t.hwnd, "the hidden tray window must be created"
        if not ok:
            pytest.skip("NIM_ADD returned FALSE on this runner (no shell tray): %s" % lines)
    finally:
        t.stop()
        time.sleep(0.2)


def test_balloon_once_for_an_update():
    """Ph31 (design §9.3): the tray notification uses NIM_MODIFY + NIF_INFO with the text and the Ferry title."""
    t, api, log, done, lines = make()
    assert t.balloon("Ferry 2.2.300 is ready \u2014 open Ferry to install it.")
    c = calls(log, "Shell_NotifyIconW")[-1]
    assert c[1] == tray.NIM_MODIFY and lines[-1] == "tray action=balloon result=ok"
    t.added = False
    assert not t.balloon("x")
