"""2.3: pc/tools/ci_win_portable.py's own rule for "left on the PC" (the run itself is on Windows: package-win)."""
import os
import sys

import pytest

from helpers import ROOT

sys.path.insert(0, os.path.join(ROOT, "tools"))
import ci_win_portable as c  # noqa: E402

HOME = "C:\\Users\\u\\"
MENU = HOME + "AppData\\Roaming\\Microsoft\\Windows\\Start Menu"


@pytest.mark.parametrize("path", [
    HOME + "AppData\\Local\\Ferry", HOME + "Desktop\\x.lnk", MENU + "\\Programs\\x.lnk", MENU + "\\Programs\\Startup",
    MENU + "\\Programs\\Startup\\x.lnk", HOME + "elsewhere\\Startup\\x.lnk", HOME + "a\\b.pyc", HOME + "Downloads\\other.jpg",
    HOME + "AppData\\Local\\Microsoft\\Windows\\PowerShell\\x", HOME + "AppData\\Local\\x\\thumbcache_96.db"])
def test_what_ferry_could_leave_is_seen(path):
    assert c.suspicious(path)


def test_firefox_startup_cache_is_not_the_startup_folder():
    assert not c.suspicious(HOME + "AppData\\Roaming\\Mozilla\\Firefox\\Background Tasks Profiles\\x.y\\startupCache")


def test_the_downloads_folder_itself_may_change():
    assert not c.suspicious(HOME + "Downloads")            # the inbox is made in it
