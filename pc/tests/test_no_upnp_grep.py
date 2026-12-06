"""2.2 S1 (design §7.1): no UPnP / NAT-PMP anywhere - nothing opens a port on the router."""
import os
import re

from helpers import ROOT

REPO = os.path.dirname(ROOT)
BAD = re.compile(r"M-SEARCH|AddPortMapping|NAT-PMP|natpmp|upnp", re.I)


def sources():
    for base, exts in ((ROOT, (".py", ".pyw", ".bat")), (os.path.join(REPO, "android"), (".kt", ".java", ".xml"))):
        for d, dirs, names in os.walk(base):
            dirs[:] = [x for x in dirs if x not in ("tests", "build", ".gradle", "test", "androidTest", "__pycache__")]
            for n in names:
                if n.endswith(exts):
                    yield os.path.join(d, n)


def test_no_upnp():
    hits = []
    for p in sources():
        with open(p, encoding="utf-8", errors="replace") as f:
            for i, line in enumerate(f, 1):
                if BAD.search(line):
                    hits.append("%s:%d" % (os.path.relpath(p, REPO), i))
    assert not hits, hits
    assert any(p.endswith("ferry.py") for p in sources())
