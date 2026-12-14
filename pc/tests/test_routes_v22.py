"""2.2 CP222: every route x method of the PC server, for loopback, a foreign peer, a bad Host, a cross-site
Origin and Sec-Fetch-Site - rows generated from the live route table, so a new route can't skip M202/S1."""
import json

import pytest

import ferry
import homenet

REGEX_SAMPLES = {"RX_OUTBOX": ["/api/v1/outbox/1", "/api/v1/outbox/1/a.txt"], "RX_OUTBOX_HASH": ["/api/v1/outbox/1/hash"]}
PATHS = sorted(ferry.ROUTES_EXACT) + [p for k in sorted(REGEX_SAMPLES) for p in REGEX_SAMPLES[k]]
METHODS = ["GET", "HEAD", "POST"]
ROWS = [(p, m) for p in PATHS for m in METHODS]


def test_samples_cover_every_regex_route():
    rx = sorted(n for n in dir(ferry) if n.startswith("RX_OUTBOX"))
    assert rx == sorted(REGEX_SAMPLES), "a new regex route needs sample paths here (CP222)"


def ask(srv, method, path, headers=None):
    body = b"{}" if method == "POST" else None
    r, d = srv.req(method, path, body=body, headers=dict({"Content-Type": "application/json"}, **(headers or {})))
    return r.status, d


@pytest.fixture(scope="module")
def msrv(tmp_path_factory):
    from helpers import Srv
    s = Srv(tmp_path_factory.mktemp("routes"))
    s.add_out("a.txt", b"a")
    yield s
    s.close()


@pytest.mark.parametrize("path,method", ROWS)
def test_loopback_answered(msrv, path, method):
    msrv.app.homenets = homenet.HomeNets(adapters=[])
    st, _ = ask(msrv, method, path)
    assert st != 403 and st < 500


@pytest.mark.parametrize("path,method", ROWS)
def test_foreign_peer_refused(msrv, path, method):
    msrv.app.homenets = homenet.HomeNets(adapters=[], loopback_home=False)
    try:
        st, d = ask(msrv, method, path)
    finally:
        msrv.app.homenets = homenet.HomeNets(adapters=[])
    assert st == 403
    if method != "HEAD":
        assert json.loads(d) == {"reason": "not_home_network"}


@pytest.mark.parametrize("path,method", ROWS)
@pytest.mark.parametrize("hdr,reason", [({"Host": "evil.example:8765"}, "host"),
                                        ({"Origin": "http://evil.example"}, "origin"),
                                        ({"Sec-Fetch-Site": "cross-site"}, "origin")])
def test_browser_rules(msrv, path, method, hdr, reason):
    msrv.app.homenets = homenet.HomeNets(adapters=[])
    st, d = ask(msrv, method, path, hdr)
    assert st == 403
    if method != "HEAD":
        assert (b"by its number address" in d) if reason == "host" else (json.loads(d) == {"reason": reason})


# -- 2.2 Ph26a: the Ferry window's /local/* routes (CP222): the same rules before routing, plus the token --------
import local_api  # noqa: E402

LOCAL_ROWS = ([(p, m) for p in sorted(local_api.GET_ROUTES) for m in ("GET", "HEAD")]
              + [(p, "POST") for p in sorted(local_api.POST_TOKEN | local_api.POST_NO_TOKEN)])


@pytest.mark.parametrize("path,method", LOCAL_ROWS)
def test_local_loopback_answered(msrv, path, method):
    msrv.app.homenets = homenet.HomeNets(adapters=[])
    msrv.app.local.hooks["open_folder"] = lambda p: None          # zip-logs opens its folder: not on a CI runner
    st, _ = ask(msrv, method, path, {"X-Ferry-Local": msrv.app.local.token})
    assert st != 403 and st < 500


@pytest.mark.parametrize("path,method", LOCAL_ROWS)
def test_local_foreign_peer_refused(msrv, path, method):
    msrv.app.homenets = homenet.HomeNets(adapters=[], loopback_home=False)
    try:
        st, d = ask(msrv, method, path, {"X-Ferry-Local": msrv.app.local.token})
    finally:
        msrv.app.homenets = homenet.HomeNets(adapters=[])
    assert st == 403
    if method != "HEAD":
        assert json.loads(d) == {"reason": "not_home_network"}


@pytest.mark.parametrize("path,method", LOCAL_ROWS)
@pytest.mark.parametrize("hdr,reason", [({"Host": "evil.example:8765"}, "host"),
                                        ({"Origin": "http://evil.example"}, "origin"),
                                        ({"Sec-Fetch-Site": "cross-site"}, "origin")])
def test_local_browser_rules(msrv, path, method, hdr, reason):
    msrv.app.homenets = homenet.HomeNets(adapters=[])
    st, d = ask(msrv, method, path, dict({"X-Ferry-Local": msrv.app.local.token}, **hdr))
    assert st == 403
    if method != "HEAD":
        assert (b"by its number address" in d) if reason == "host" else (json.loads(d) == {"reason": reason})
