"""2.2 Ph25a (M212): with the FsGuard folder cache, 200 resolves in a 10 000-entry folder take < 1 s on the Linux
runner (the first fresh scandir included)."""
import os
import random
import sys
import time

import pytest

import fsguard


@pytest.mark.skipif(sys.platform != "linux", reason="M212 names the Linux runner (creating 10 000 files on Windows is slow)")
def test_200_resolves_in_10000_entries(tmp_path):
    big = tmp_path / "big"
    big.mkdir()
    names = ["IMG_%05d.jpg" % i for i in range(10000)]
    for n in names:
        open(os.path.join(str(big), n), "wb").close()
    table = fsguard.RootsTable(lambda: [fsguard.Root("T", "T", "drive", os.path.realpath(str(tmp_path)))])
    g = fsguard.FsGuard(table, [])
    pick = random.Random(7).sample(names, 200)
    t0 = time.monotonic()
    for n in pick:
        g.resolve("T", ["big", n])
    dt = time.monotonic() - t0
    assert dt < 1.0, dt
    assert g.scans <= 3
    t0 = time.monotonic()
    res = g.listing("T", ["big"], offset=9800)
    assert res["total"] == 10000 and len(res["entries"]) == 200
    assert time.monotonic() - t0 < 1.0
