"""Ferry 2.2: the PC program's place on the desktop (design §9.1/§9.2, CP231): the "Start with Windows" Run key and
opening the Ferry window (Edge in app mode, else the default browser). Every function takes its Windows pieces as
arguments so pytest can pass fakes; nothing here ever stops Ferry. Python standard library only.
"""
from __future__ import annotations

import os
import subprocess
import sys
import webbrowser
from typing import Callable, List, Optional

RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
RUN_VALUE = "Ferry"
EDGE_APP_PATHS = r"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\msedge.exe"
WINDOW_SIZE = "900,680"
IS_WIN = os.name == "nt"


def _winreg():
    import winreg  # Windows only
    return winreg


# ----------------------------------------------------------------------------------------- Run key
def gui_python(executable: Optional[str] = None) -> str:
    """The windowless interpreter of the running layout: pythonw.exe next to python.exe (CP231)."""
    exe = executable or sys.executable or "python"
    folder, name = os.path.split(exe)
    if name.lower() == "python.exe":
        w = os.path.join(folder, "pythonw.exe")
        if os.path.isfile(w):
            return w
    return exe


def run_command(ferry_py: str, executable: Optional[str] = None) -> str:
    """CP231: the running layout. Installed (<install>\\app-*\\ferry.py + <install>\\current.json, Ph26c): the
    launcher form "<install>\\runtime\\pythonw.exe" -I "<install>\\launcher.pyw" --background (M208), so a start at
    logon goes through the launcher's good-start check; otherwise the running interpreter (pythonw) + ferry.py."""
    import paths
    app = os.path.dirname(os.path.abspath(ferry_py))
    if paths.installed(app):
        root = os.path.dirname(app)
        return '"%s" -I "%s" --background' % (os.path.join(root, "runtime", "pythonw.exe"),
                                             os.path.join(root, "launcher.pyw"))
    return '"%s" "%s" --background' % (gui_python(executable), os.path.abspath(ferry_py))


def read_run_value(reg=None) -> Optional[str]:
    reg = reg or _winreg()
    try:
        with reg.OpenKey(reg.HKEY_CURRENT_USER, RUN_KEY, 0, reg.KEY_READ) as k:
            v, _ = reg.QueryValueEx(k, RUN_VALUE)
            return v if isinstance(v, str) else None
    except OSError:
        return None


def sync_run_key(want: bool, command: str, reg=None) -> str:
    """Make HKCU\\...\\Run\\Ferry match the setting. Returns the `runkey result=` word: set | fixed | off | ok
    (nothing to do) | failed."""
    try:
        reg = reg or _winreg()
        now = read_run_value(reg)
        if want:
            if now == command:
                return "ok"
            with reg.CreateKeyEx(reg.HKEY_CURRENT_USER, RUN_KEY, 0, reg.KEY_SET_VALUE) as k:   # B332: the Run
                reg.SetValueEx(k, RUN_VALUE, 0, reg.REG_SZ, command)                        # key may be missing
            return "set" if now is None else "fixed"
        if now is None:
            return "ok"
        with reg.OpenKey(reg.HKEY_CURRENT_USER, RUN_KEY, 0, reg.KEY_SET_VALUE) as k:
            reg.DeleteValue(k, RUN_VALUE)
        return "off"
    except Exception:
        return "failed"


# ----------------------------------------------------------------------------------------- the window
def edge_path(reg=None, exists: Callable[[str], bool] = os.path.isfile) -> Optional[str]:
    """msedge.exe from the App Paths key (HKLM, then HKCU); None when Edge isn't there."""
    try:
        reg = reg or _winreg()
    except ImportError:
        return None
    for hive in (reg.HKEY_LOCAL_MACHINE, reg.HKEY_CURRENT_USER):
        try:
            with reg.OpenKey(hive, EDGE_APP_PATHS, 0, reg.KEY_READ) as k:
                v, _ = reg.QueryValueEx(k, "")
        except OSError:
            continue
        if isinstance(v, str):
            v = v.strip().strip('"')
            if v and exists(v):
                return v
    return None


def edge_args(edge: str, url: str, private: bool = False) -> List[str]:
    """``private`` (2.3 Ph60): from a pen drive, so that this PC's Edge keeps no history of Ferry's window."""
    return [edge] + ["--inprivate"] * private + ["--app=" + url, "--window-size=" + WINDOW_SIZE]


def open_window(url: str, is_win: bool = IS_WIN, reg=None, popen=subprocess.Popen,
                browser_open: Callable[[str], bool] = webbrowser.open,
                exists: Callable[[str], bool] = os.path.isfile, private: bool = False) -> str:
    """Open the Ferry window: "edge" (app-style window), "browser" (default browser tab, design §13 fallback) or
    "failed"."""
    if is_win:
        edge = edge_path(reg, exists)
        if edge:
            try:
                popen(edge_args(edge, url, private), close_fds=True)
                return "edge"
            except Exception:
                pass
    try:
        return "browser" if browser_open(url) else "failed"
    except Exception:
        return "failed"
