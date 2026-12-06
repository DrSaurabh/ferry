"""2.2 S4 (design §7.4): the PC never opens or runs a received or browsed file - no os.startfile / ShellExecute
in any PC module (folders are shown with explorer.exe, the window with the browser)."""
import glob
import os
import re

from helpers import ROOT

BAD = re.compile(r"\bstartfile\b|ShellExecute", re.I)


def test_no_startfile():
    mods = glob.glob(os.path.join(ROOT, "*.py")) + glob.glob(os.path.join(ROOT, "*.pyw")) + \
        glob.glob(os.path.join(ROOT, "window", "*.py"))
    assert any(m.endswith("ferry.py") for m in mods)
    hits = []
    for m in mods:
        with open(m, encoding="utf-8") as f:
            for i, line in enumerate(f, 1):
                if BAD.search(line):
                    hits.append("%s:%d %s" % (os.path.basename(m), i, line.strip()))
    assert not hits, hits
