"""2.2 Ph26b (CP242, M222, PS208): --selftest imports every standard-library module the PC program imports, so
the bundled embeddable Python is proven to carry them; the list must equal the real imports."""
import ast
import glob
import os
import ssl

import ferry
from helpers import ROOT


def real_imports():
    files = glob.glob(os.path.join(ROOT, "*.py")) + [os.path.join(ROOT, "launcher.pyw")]
    own = {os.path.splitext(os.path.basename(p))[0] for p in files}
    mods = set()
    for path in files:
        with open(path, encoding="utf-8") as f:
            tree = ast.parse(f.read())
        for node in ast.walk(tree):
            if isinstance(node, ast.Import):
                mods |= {a.name for a in node.names}
            elif isinstance(node, ast.ImportFrom) and node.level == 0:
                mods.add(node.module)
    return {m for m in mods if m.split(".")[0] not in own}


def test_selftest_list_equals_the_real_imports():
    real = real_imports()
    listed = set(ferry.SELFTEST_MODULES)
    assert real - listed == set(), "imported but not checked by --selftest: %s" % sorted(real - listed)
    assert listed - real == set(), "checked by --selftest but not imported: %s" % sorted(listed - real)


def test_compiled_modules_of_m222_are_checked():
    assert {"_ctypes", "winreg", "_ssl", "_socket", "select", "zlib"} <= set(ferry.SELFTEST_COMPILED)


def test_selftest_imports_pass_here_and_name_what_is_missing():
    ok, detail = ferry.selftest_imports()
    assert ok, detail

    def importer(name):
        if name == "_ssl":
            raise ImportError("no _ssl")
    ok, detail = ferry.selftest_imports(["json", "_ssl", "winreg"], is_win=False, importer=importer)
    assert not ok and detail == "missing: _ssl (ImportError)"


class FakeResp:
    status = 403


class FakeConn:
    def __init__(self, host, port, timeout, context, fail=None):
        assert port == 443 and context.verify_mode == ssl.CERT_REQUIRED and context.check_hostname
        self.fail = fail

    def request(self, method, path, headers):
        if self.fail:
            raise self.fail

    def getresponse(self):
        return FakeResp()

    def close(self):
        pass


def test_https_any_status_after_a_verified_handshake_passes():
    ok, detail = ferry.selftest_https(connect=FakeConn)
    assert ok and "HTTP 403" in detail


def test_https_certificate_failure_fails():
    err = ssl.SSLCertVerificationError("certificate verify failed")
    ok, detail = ferry.selftest_https(connect=lambda *a, **k: FakeConn(*a, fail=err, **k))
    assert not ok and "TLS" in detail


def test_https_no_network_is_only_a_warning():
    ok, detail = ferry.selftest_https(connect=lambda *a, **k: FakeConn(*a, fail=OSError("unreachable"), **k))
    assert ok and detail.startswith("WARNING")
