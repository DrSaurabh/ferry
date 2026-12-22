"""2.2 M202 / M249: web pages can't use the PC server; native clients and browser navigations still work."""
import json
import urllib.request

import pytest

import guard
from helpers import await_log


class H(dict):
    def get(self, k, d=None):
        for kk, v in self.items():
            if kk.lower() == k.lower():
                return v
        return d


@pytest.mark.parametrize("host,ok", [
    (None, True), ("192.168.1.23", True), ("192.168.1.23:8765", True), ("127.0.0.1:8765", True),
    ("localhost", True), ("LOCALHOST:8765", True), ("evil.example", False), ("evil.example:8765", False),
    ("192.168.1.300:8765", False), ("[::1]:8765", False), ("ferry-pc", False), ("", False),
    ("192.168.1.23.nip.io", False),
])
def test_host_rule(host, ok):
    hdr = H() if host is None else H(Host=host)
    assert (guard.host_origin_refusal(hdr, "/api/v1/info") is None) is ok


def test_origin_and_fetch_site():
    base = {"Host": "192.168.1.23:8765"}
    assert guard.host_origin_refusal(H(base, Origin="http://evil"), "/") == "origin"
    assert guard.host_origin_refusal(H(base, Origin="null"), "/") == "origin"
    assert guard.host_origin_refusal(H(base, **{"Sec-Fetch-Site": "cross-site"}), "/") == "origin"
    assert guard.host_origin_refusal(H(base, **{"Sec-Fetch-Site": "same-site"}), "/") == "origin"
    assert guard.host_origin_refusal(H(base, **{"Sec-Fetch-Site": "none"}), "/") is None          # typed address
    assert guard.host_origin_refusal(H(base, **{"Sec-Fetch-Site": "same-origin"}), "/guide") is None
    own = "http://127.0.0.1:8765"
    assert guard.host_origin_refusal(H(base, Origin=own), "/local/settings", own) is None      # the window itself
    assert guard.host_origin_refusal(H(base, Origin=own), "/api/v1/info", own) == "origin"
    assert guard.host_origin_refusal(H(base, Origin="http://evil"), "/local/settings", own) == "origin"


def test_foreign_referer_refused_own_pages_pass(srv):
    """H202: a picture in a web page sends no Origin, but its page's address."""
    base = {"Host": "192.168.1.23:8765"}
    for ref in ("http://evil.example/", "https://evil.example/x?u=http://192.168.1.23/", "http://192.168.1.23@evil.example/",
                "http://192.168.1.99:8765/"):
        assert guard.host_origin_refusal(H(base, Referer=ref), "/api/v1/fs/thumb") == "origin", ref
    for ref in ("http://192.168.1.23:8765/", "HTTP://192.168.1.23:8765/guide", "android-app://com.example/", "about:blank", ""):
        assert guard.host_origin_refusal(H(base, Referer=ref), "/app") is None, ref
    here = "127.0.0.1:%d" % srv.port
    r, _ = srv.req("GET", "/api/v1/info", headers={"Host": here, "Referer": "http://evil.example/"})
    assert r.status == 403
    # first install (link on Ferry's page), its window, and Downloader / a typed address / a QR code (no Referer)
    for path, ref in (("/", None), ("/tv", None), ("/guide", "http://%s/" % here), ("/favicon.svg", "http://%s/" % here),
                      ("/local/app.js", "http://%s/local/" % here), ("/local/status", "http://%s/local/" % here)):
        r, _ = srv.req("GET", path, headers=dict({"Host": here}, **({"Referer": ref} if ref else {})))
        assert r.status != 403, path


def test_evil_host_refused_with_page_and_logged(srv):
    r, d = srv.req("GET", "/api/v1/info", headers={"Host": "evil.example"})
    assert r.status == 403 and b"by its number address" in d and r.getheader("Access-Control-Allow-Origin") is None
    assert any("refused peer=127.0.0.1 server=pc reason=host" in ln for ln in await_log(srv))


def test_cross_site_fetch_refused(srv):
    r, d = srv.req("POST", "/api/v1/check-batch", body=b'{"files":[]}',
                   headers={"Origin": "http://evil", "Content-Type": "application/json"})
    assert r.status == 403 and json.loads(d) == {"reason": "origin"}
    r, d = srv.req("GET", "/api/v1/outbox", headers={"Sec-Fetch-Site": "cross-site"})
    assert r.status == 403 and json.loads(d) == {"reason": "origin"}
    assert any("reason=origin" in ln for ln in await_log(srv))


def test_navigation_style_get_works(srv):
    r, d = srv.req("GET", "/", headers={"Accept": "text/html,application/xhtml+xml", "Sec-Fetch-Site": "none",
                                        "Sec-Fetch-Mode": "navigate", "Sec-Fetch-Dest": "document",
                                        "User-Agent": "Mozilla/5.0 (Windows NT 10.0) Chrome/131 Edg/131"})
    assert r.status == 200 and b"Get the Ferry app" in d
    r, _ = srv.req("GET", "/tv", headers={"Sec-Fetch-Site": "none"})
    assert r.status == 302


def test_urllib_real_client(srv):
    """M249: Python urllib (the 2.1 phone/TV stand-in) sends no Origin -> 200."""
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open("http://127.0.0.1:%d/api/v1/info" % srv.port, timeout=10) as r:
        assert r.status == 200 and json.loads(r.read())["app"] == "ferry"
