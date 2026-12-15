"""2.2 Ph26a: "Start with Windows" = the Run key with the running layout's command (design §9.1, CP231)."""
import os

import config
import desktop
import ferry
from helpers import Srv, await_log


class FakeReg:
    HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE = "HKCU", "HKLM"
    KEY_READ, KEY_SET_VALUE, REG_SZ = 1, 2, 1

    def __init__(self, values=None, fail=False):
        self.values = dict(values or {})
        self.fail = fail
        self.writes = []

    class _K:
        def __init__(self, reg, path):
            self.reg, self.path = reg, path

        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False

    def OpenKey(self, hive, path, res, access):
        if self.fail and access == self.KEY_SET_VALUE:
            raise PermissionError("denied")
        return self._K(self, (hive, path))

    def CreateKeyEx(self, hive, path, res, access):
        self.writes.append(("create", path))
        return self.OpenKey(hive, path, res, access)

    def QueryValueEx(self, k, name):
        key = k.path + (name,)
        if key not in self.values:
            raise FileNotFoundError(name)
        return self.values[key], self.REG_SZ

    def SetValueEx(self, k, name, res, typ, value):
        self.values[k.path + (name,)] = value
        self.writes.append(("set", name, value))

    def DeleteValue(self, k, name):
        del self.values[k.path + (name,)]
        self.writes.append(("del", name))


RUN = ("HKCU", desktop.RUN_KEY, "Ferry")


def test_command_is_running_interpreter_plus_background(tmp_path):
    py = tmp_path / "python.exe"
    pyw = tmp_path / "pythonw.exe"
    py.write_bytes(b"")
    cmd = desktop.run_command(str(tmp_path / "app" / "ferry.py"), executable=str(py))
    assert cmd == '"%s" "%s" --background' % (py, tmp_path / "app" / "ferry.py")     # no pythonw next to it
    pyw.write_bytes(b"")
    cmd = desktop.run_command(str(tmp_path / "app" / "ferry.py"), executable=str(py))
    assert cmd.startswith('"%s" ' % pyw) and cmd.endswith('ferry.py" --background')
    assert desktop.gui_python(str(pyw)) == str(pyw)


def test_command_of_an_install_is_the_launcher_form(tmp_path):
    """Ph26c (M208, carry-notes): an installed ferry.py writes the launcher, never app-<ver>\\ferry.py (which would
    skip the good-start check and point at a folder a later update removes)."""
    root = tmp_path / "Ferry"
    (root / "app-2.2.300").mkdir(parents=True)
    (root / "current.json").write_text("{}")
    cmd = desktop.run_command(str(root / "app-2.2.300" / "ferry.py"), executable=str(tmp_path / "python.exe"))
    assert cmd == '"%s" -I "%s" --background' % (root / "runtime" / "pythonw.exe", root / "launcher.pyw")


def test_sync_results():
    reg = FakeReg()
    assert desktop.sync_run_key(True, "CMD", reg) == "set" and reg.values[RUN] == "CMD"
    assert desktop.sync_run_key(True, "CMD", reg) == "ok"
    assert desktop.sync_run_key(True, "MOVED", reg) == "fixed" and reg.values[RUN] == "MOVED"   # moved folder
    assert desktop.sync_run_key(False, "MOVED", reg) == "off" and RUN not in reg.values
    assert desktop.sync_run_key(False, "MOVED", reg) == "ok"
    assert desktop.sync_run_key(True, "CMD", FakeReg(fail=True)) == "failed"


def test_app_sync_only_with_settings_file(tmp_path):
    s = Srv(tmp_path)
    try:
        reg = FakeReg()
        assert ferry.sync_runkey(s.app, is_win=False, reg=reg) is None
        assert ferry.sync_runkey(s.app, is_win=True, reg=reg) is None and reg.writes == []   # no file: untouched [B275]
        s.app.config = dict(config.defaults(), _file="ok")
        assert ferry.sync_runkey(s.app, is_win=True, reg=reg) == "set"
        assert reg.values[RUN].endswith('ferry.py" --background') and os.path.join(ferry.HERE, "ferry.py") in reg.values[RUN]
        s.app.config["start_with_windows"] = False
        assert ferry.sync_runkey(s.app, is_win=True, reg=reg) == "off"
        lines = await_log(s)
        assert any("runkey result=set" in ln for ln in lines) and any("runkey result=off" in ln for ln in lines)
    finally:
        s.close()


def test_restart_command_drops_background():
    cmd = ferry.restart_command(["--background", "--port", "9000"], executable="PYW")
    assert cmd == ["PYW", os.path.join(ferry.HERE, "ferry.py"), "--port", "9000"]


def test_set_creates_a_missing_run_key():
    """B332: on a profile without HKCU\\...\\Run (seen on a CI runner: `runkey result=failed`), setting creates it."""
    reg = FakeReg()
    assert desktop.sync_run_key(True, "cmd", reg=reg) == "set"
    assert ("create", desktop.RUN_KEY) in reg.writes
