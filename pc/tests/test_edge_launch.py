"""2.2 Ph26a: the Ferry window opens as an Edge app window, else in the default browser (design §9.2, §13)."""
import desktop
from test_runkey import FakeReg

URL = "http://127.0.0.1:8765/local/"
EDGE = r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"


def reg_with(hive):
    return FakeReg({(hive, desktop.EDGE_APP_PATHS, ""): '"%s"' % EDGE})


def test_edge_from_app_paths():
    assert desktop.edge_path(reg_with("HKLM"), exists=lambda p: p == EDGE) == EDGE
    assert desktop.edge_path(reg_with("HKCU"), exists=lambda p: p == EDGE) == EDGE
    assert desktop.edge_path(reg_with("HKLM"), exists=lambda p: False) is None       # key left behind, no file
    assert desktop.edge_path(FakeReg(), exists=lambda p: True) is None


def test_open_window_uses_edge_app_mode():
    runs, browser = [], []
    how = desktop.open_window(URL, is_win=True, reg=reg_with("HKLM"), popen=lambda a, **k: runs.append(a),
                              browser_open=lambda u: browser.append(u) or True, exists=lambda p: True)
    assert how == "edge" and browser == []
    assert runs == [[EDGE, "--app=" + URL, "--window-size=900,680"]]


def test_fallback_default_browser():
    browser = []
    how = desktop.open_window(URL, is_win=True, reg=FakeReg(), popen=None,
                              browser_open=lambda u: browser.append(u) or True)
    assert how == "browser" and browser == [URL]

    def broken(a, **k):
        raise OSError("gone")
    how = desktop.open_window(URL, is_win=True, reg=reg_with("HKLM"), popen=broken,
                              browser_open=lambda u: True, exists=lambda p: True)
    assert how == "browser"
    assert desktop.open_window(URL, is_win=False, browser_open=lambda u: False) == "failed"
    assert desktop.open_window(URL, is_win=False, browser_open=lambda u: 1 / 0) == "failed"
