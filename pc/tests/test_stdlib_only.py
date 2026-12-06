"""C7 / 2.2 [PS223]: ferry.py and every PC module next to it import nothing outside the standard library
(besides the bundled, optional qrcodegen and each other)."""
import ast
import glob
import os
import sys

import pytest

from helpers import ROOT

PC_MODULES = sorted(os.path.splitext(os.path.basename(p))[0] for p in glob.glob(os.path.join(ROOT, "*.py")))


def imports(path):
    tree = ast.parse(open(path, encoding="utf-8").read())
    mods = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            mods |= {a.name.split(".")[0] for a in node.names}
        elif isinstance(node, ast.ImportFrom) and node.level == 0:
            mods.add(node.module.split(".")[0])
    return mods


def test_pc_modules_listed():
    assert {"ferry", "guard", "homenet", "qrcodegen"} <= set(PC_MODULES)


@pytest.mark.skipif(sys.version_info < (3, 10), reason="sys.stdlib_module_names needs Python 3.10")
@pytest.mark.parametrize("module", PC_MODULES)
def test_stdlib_only(module):
    mods = imports(os.path.join(ROOT, module + ".py"))
    extra = mods - set(sys.stdlib_module_names) - {"__future__"} - set(PC_MODULES)
    assert not extra, extra
    if module == "ferry":
        assert "json" in mods and "socket" in mods
