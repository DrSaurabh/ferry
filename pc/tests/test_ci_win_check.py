"""2.2 Ph26b (CP244): pc/tools/ci_win_check.py's own logic (the Windows run itself is in pc.yml / package-win)."""
import http.server
import os
import sys
import threading

import pytest

from helpers import ROOT

sys.path.insert(0, os.path.join(ROOT, "tools"))
import ci_win_check as c  # noqa: E402


def line(name, ok, detail):
    return "%-38s %s   %s" % (name, "PASS" if ok else "FAIL", detail)


GOOD = [line("Python version", True, "%s at runtime" % c.package.EMBED_VERSION), line("Python modules", True, "49 modules"),
        line("HTTPS (api.github.com)", True, "verified TLS, HTTP 200")]


def test_runner_dependent_lines_are_not_counted(capsys):
    c.check_selftest(GOOD + [line("Network type", False, "Public"), line("Console (colours on, QuickEdit off)", False, "x")])
    assert "Network type" in capsys.readouterr().out


@pytest.mark.parametrize("lines", [
    GOOD + [line("Saving rules", False, "x")],
    GOOD[:1] + GOOD[2:],
    [line("Python version", True, "3.13.1 at C:\\Python313")] + GOOD[1:],
])
def test_selftest_failures(lines):
    with pytest.raises(SystemExit):
        c.check_selftest(lines)


def test_local_http_talks_to_127_0_0_1():
    class H(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200)
            self.end_headers()
            self.wfile.write(self.headers["Host"].encode())

        def do_POST(self):
            self.send_response(204)
            self.end_headers()

        def log_message(self, *a):
            pass
    srv = http.server.HTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    try:
        port = srv.server_address[1]
        assert c.local_http("GET", "/api/v1/info", port=port) == (200, ("127.0.0.1:%d" % port).encode())
        assert c.local_http("POST", "/local/quit", port=port)[0] == 204
    finally:
        srv.shutdown()
        srv.server_close()
