"""Ph31 (design §9.3, M208, M227, CP220, PS224): the PC self-update against a fake opener (no network in tests)."""
import hashlib
import io
import json
import os
import urllib.error
import zipfile

import pytest

import updater

API = updater.LATEST_URL
ZIP_URL = "https://github.com/x/releases/download/v2.2.300/Ferry-PC-2.2.300.zip"
SUMS_URL = "https://github.com/x/releases/download/v2.2.300/SHA256SUMS"


class Resp(io.BytesIO):
    def __init__(self, data, url):
        super().__init__(data)
        self.url = url

    def geturl(self):
        return self.url


class Opener:
    """url → bytes | int (HTTP error) | Exception; ``final`` maps a url to the address after redirects."""

    def __init__(self, routes, final=None):
        self.routes, self.final, self.calls = routes, final or {}, []

    def open(self, req, timeout=None):
        url = req.full_url
        self.calls.append((url, req.get_header("User-agent"), timeout))
        v = self.routes.get(url)
        if v is None or isinstance(v, int):
            raise urllib.error.HTTPError(url, v or 404, "x", {}, None)
        if isinstance(v, Exception):
            raise v
        return Resp(v, self.final.get(url, url))


def make_zip(version="2.2.300", extra=None, vjson=None):
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w") as z:
        app = "Ferry/app-%s/" % version
        z.writestr("Ferry/launcher.pyw", "new launcher must not be used")
        z.writestr("Ferry/runtime/python.exe", "new runtime must not be used")
        z.writestr(app + "ferry.py", "print('new')")
        z.writestr(app + "version.json", json.dumps(vjson or {"version": version}))
        z.writestr(app + "window/page.html", "<html>")
        for name, data in (extra or {}).items():
            info = zipfile.ZipInfo("x")
            info.filename = name                 # as given: Windows' ZipInfo() would turn "\\" into "/"
            z.writestr(info, data)
    return b.getvalue()


def release_json(zip_bytes, digest=True, tag="v2.2.300", name="Ferry-PC-2.2.300.zip", zip_url=ZIP_URL):
    asset = {"name": name, "size": len(zip_bytes), "browser_download_url": zip_url}
    if digest is True:
        asset["digest"] = "sha256:" + hashlib.sha256(zip_bytes).hexdigest()
    elif digest:
        asset["digest"] = digest
    return json.dumps({"tag_name": tag, "assets": [
        asset, {"name": "SHA256SUMS", "size": 100, "browser_download_url": SUMS_URL},
        {"name": "Ferry.apk", "browser_download_url": "https://github.com/x/Ferry.apk"}]}).encode()


def routes(zip_bytes, digest=True, sums=None):
    sums = sums if sums is not None else "%s  Ferry-PC-2.2.300.zip\n%s  Ferry.apk\n" % (
        hashlib.sha256(zip_bytes).hexdigest(), "0" * 64)
    return {API: release_json(zip_bytes, digest), SUMS_URL: sums.encode(), ZIP_URL: zip_bytes}


def install_tree(tmp_path, cur="app-2.2.291"):
    root = tmp_path / "Ferry"
    (root / cur).mkdir(parents=True)
    (root / cur / "ferry.py").write_text("old")
    (root / "runtime").mkdir()
    (root / "launcher.pyw").write_text("installed launcher")
    (root / "data").mkdir()
    (root / "data" / "ferry-config.json").write_text("{}")
    (root / "current.json").write_text(json.dumps({"app": cur, "previous": None, "pending": False}))
    return root


# -- versions and the release answer ---------------------------------------------------------------------------
def test_version_compare():
    assert updater.parse_version("v2.2.300") == (2, 2, 300)
    assert updater.parse_version("2.2.0-dev.5") is None
    assert updater.is_newer("2.2.300", "2.2.291") and updater.is_newer("2.10.0", "2.9.99")
    assert not updater.is_newer("2.2.291", "2.2.291") and not updater.is_newer("2.2.200", "2.2.291")
    assert not updater.is_newer("2.2.300", "2.2.0-dev.7")      # dev builds never update themselves


def test_check_latest_reads_the_release():
    z = make_zip()
    op = Opener(routes(z))
    rel = updater.check_latest(op)
    assert (rel.version, rel.zip_name, rel.zip_url, rel.sums_url) == ("2.2.300", "Ferry-PC-2.2.300.zip", ZIP_URL, SUMS_URL)
    assert rel.digest == hashlib.sha256(z).hexdigest()
    url, ua, timeout = op.calls[0]
    assert url == "https://api.github.com/repos/DrSaurabh/ferry/releases/latest" and ua == "Ferry-PC" and timeout == 15


def test_check_latest_digest_absent_is_none():
    assert updater.check_latest(Opener(routes(make_zip(), digest=False))).digest is None


@pytest.mark.parametrize("code,reason", [(404, "no_release"), (401, "no_access"), (403, "no_access"),
                                         (500, "bad_answer")])
def test_check_latest_http_errors(code, reason):
    with pytest.raises(updater.UpdateError) as e:
        updater.check_latest(Opener({API: code}))
    assert e.value.reason == reason


def test_check_latest_offline():
    with pytest.raises(updater.UpdateError) as e:
        updater.check_latest(Opener({API: urllib.error.URLError("no network")}))
    assert e.value.reason == "offline"


@pytest.mark.parametrize("body", [b"not json", b"[]", json.dumps({"tag_name": "v2.2.300", "assets": []}).encode(),
                                  release_json(b"x", tag="v2.2.299"),
                                  release_json(b"x", digest="sha256:short")])
def test_check_latest_bad_answers(body):
    with pytest.raises(updater.UpdateError) as e:
        updater.check_latest(Opener({API: body}))
    assert e.value.reason == "bad_answer"


def test_http_asset_url_refused(tmp_path):
    z = make_zip()
    r = routes(z)
    r[API] = release_json(z, zip_url="http://github.com/x/Ferry-PC-2.2.300.zip")
    rel = updater.check_latest(Opener(r))
    with pytest.raises(updater.UpdateError) as e:
        updater.download_verify(rel, str(tmp_path), Opener(r))
    assert e.value.reason == "http_url"
    assert os.listdir(str(tmp_path)) == []


def test_http_redirect_refused(tmp_path):
    z = make_zip()
    r = routes(z)
    rel = updater.check_latest(Opener(r))
    with pytest.raises(updater.UpdateError) as e:
        updater.download_verify(rel, str(tmp_path), Opener(r, final={ZIP_URL: "http://objects.example/x"}))
    assert e.value.reason == "http_url"
    handler = updater._HttpsOnly()
    with pytest.raises(updater.UpdateError):
        handler.redirect_request(None, None, 302, "Found", {}, "http://example.com/x")


# -- download and verify ------------------------------------------------------------------------------------------
def test_download_verify_ok(tmp_path):
    z = make_zip()
    r = routes(z)
    path = updater.download_verify(updater.check_latest(Opener(r)), str(tmp_path / "updates"), Opener(r))
    assert path == str(tmp_path / "updates" / "2.2.300.zip") and open(path, "rb").read() == z
    assert os.listdir(str(tmp_path / "updates")) == ["2.2.300.zip"]


def test_download_verify_without_digest_uses_sums(tmp_path):
    z = make_zip()
    r = routes(z, digest=False)
    assert os.path.isfile(updater.download_verify(updater.check_latest(Opener(r)), str(tmp_path), Opener(r)))


@pytest.mark.parametrize("case", ["sums_mismatch", "digest_mismatch", "both_mismatch", "no_sums_line", "sums_404"])
def test_download_verify_refuses(tmp_path, case):
    z = make_zip()
    r = routes(z)
    rel = updater.check_latest(Opener(r))
    if case == "sums_mismatch":
        r[SUMS_URL] = ("%s  Ferry-PC-2.2.300.zip\n" % ("a" * 64)).encode()
    elif case == "digest_mismatch":
        rel.digest = "b" * 64
    elif case == "both_mismatch":
        r[ZIP_URL] = z + b"tampered"
    elif case == "no_sums_line":
        r[SUMS_URL] = b"0000  other.zip\n"
    else:
        r[SUMS_URL] = 404
    with pytest.raises(updater.UpdateError) as e:
        updater.download_verify(rel, str(tmp_path), Opener(r))
    assert e.value.reason in ({"sums_404": ("no_release",)}.get(case, ("sums", "digest")))
    assert os.listdir(str(tmp_path)) == []                                 # nothing kept, no .part


def test_download_too_big(tmp_path, monkeypatch):
    z = make_zip(extra={"Ferry/big.bin": os.urandom(300 << 10)})
    r = routes(z)
    rel = updater.check_latest(Opener(r))
    monkeypatch.setattr(updater, "ZIP_MAX", 200 << 10)
    with pytest.raises(updater.UpdateError) as e:
        updater.download_verify(rel, str(tmp_path), Opener(r))
    assert e.value.reason == "too_big" and os.listdir(str(tmp_path)) == []
    rel.zip_size = 10 ** 9
    r[API] = json.dumps({"tag_name": "v2.2.300", "assets": [
        {"name": "Ferry-PC-2.2.300.zip", "size": 10 ** 9, "browser_download_url": ZIP_URL},
        {"name": "SHA256SUMS", "browser_download_url": SUMS_URL}]}).encode()
    with pytest.raises(updater.UpdateError) as e:
        updater.check_latest(Opener(r))
    assert e.value.reason == "too_big"


# -- stage (zip-slip, limits) ------------------------------------------------------------------------------------
def test_stage_unpacks_only_the_app_folder(tmp_path):
    root = install_tree(tmp_path)
    zp = tmp_path / "u.zip"
    zp.write_bytes(make_zip())
    out = updater.stage(str(zp), str(root), "2.2.300")
    assert out == str(root / "app-2.2.300")
    assert sorted(os.listdir(out)) == ["ferry.py", "version.json", "window"]
    assert (root / "launcher.pyw").read_text() == "installed launcher"
    assert os.listdir(str(root / "runtime")) == [] and (root / "data" / "ferry-config.json").read_text() == "{}"
    assert not (root / "app-2.2.300.new").exists()


@pytest.mark.parametrize("bad", ["../evil.txt", "Ferry/app-2.2.300/../../evil.txt", "/abs.txt", "C:/x.txt",
                                 "Ferry\\..\\..\\evil.txt"])   # Windows reads "\\" as "/", others refuse "\\"
def test_stage_refuses_zip_slip(tmp_path, bad):
    root = install_tree(tmp_path)
    zp = tmp_path / "u.zip"
    zp.write_bytes(make_zip(extra={bad: "x"}))
    with pytest.raises(updater.UpdateError) as e:
        updater.stage(str(zp), str(root), "2.2.300")
    assert e.value.reason == "zip"
    assert sorted(os.listdir(str(root))) == ["app-2.2.291", "current.json", "data", "launcher.pyw", "runtime"]
    assert not (tmp_path / "evil.txt").exists()


def test_stage_limits_and_contents(tmp_path, monkeypatch):
    root = install_tree(tmp_path)
    zp = tmp_path / "u.zip"
    zp.write_bytes(make_zip(extra={"Ferry/app-2.2.300/f%d" % i: "x" for i in range(10)}))
    monkeypatch.setattr(updater, "ENTRIES_MAX", 8)
    with pytest.raises(updater.UpdateError):
        updater.stage(str(zp), str(root), "2.2.300")
    monkeypatch.setattr(updater, "ENTRIES_MAX", 5000)
    monkeypatch.setattr(updater, "UNPACKED_MAX", 10)
    with pytest.raises(updater.UpdateError):
        updater.stage(str(zp), str(root), "2.2.300")
    monkeypatch.setattr(updater, "UNPACKED_MAX", 500 << 20)
    zp.write_bytes(make_zip(vjson={"version": "2.2.299"}))       # version.json must match the release
    with pytest.raises(updater.UpdateError):
        updater.stage(str(zp), str(root), "2.2.300")
    zp.write_bytes(b"not a zip")
    with pytest.raises(updater.UpdateError):
        updater.stage(str(zp), str(root), "2.2.300")
    assert not (root / "app-2.2.300").exists() and not (root / "app-2.2.300.new").exists()


# -- swap and the Updater -----------------------------------------------------------------------------------------
def test_swap_writes_pending_and_starts_the_launcher(tmp_path):
    root = install_tree(tmp_path)
    started = []
    updater.swap(str(root), "2.2.300", "app-2.2.291", spawn=lambda cmd, **kw: started.append((cmd, kw)))
    assert json.loads((root / "current.json").read_text()) == {"app": "app-2.2.300", "previous": "app-2.2.291",
                                                               "pending": True}
    cmd, kw = started[0]
    assert cmd[1:] == ["-I", str(root / "launcher.pyw"), "--after-update"] and kw["cwd"] == str(root)


def test_swap_puts_current_back_when_the_launcher_cannot_start(tmp_path):
    root = install_tree(tmp_path)
    before = (root / "current.json").read_text()

    def fail(cmd, **kw):
        raise OSError("no")
    with pytest.raises(updater.UpdateError):
        updater.swap(str(root), "2.2.300", "app-2.2.291", spawn=fail)
    assert json.loads((root / "current.json").read_text()) == json.loads(before)


def make_updater(tmp_path, r, installed=True, **kw):
    root = install_tree(tmp_path)
    logs, quits, spawned = [], [], []
    u = updater.Updater("2.2.291", str(root) if installed else None, str(root / "data"), logs.append,
                        lambda: quits.append(1), opener_factory=lambda: Opener(r),
                        spawn=lambda cmd, **k: spawned.append(cmd), **kw)
    return u, root, logs, quits, spawned


def test_an_installed_2_2_371_takes_a_2_3_release(tmp_path):
    """2.3 Ph36 (D§13): the delivered 2.2.371 (whose updater.py is this one, but for a comment) finds a 2.3 release
    newer, checks it, unpacks it beside itself and restarts into it. A 2.3 never goes back to a 2.2."""
    assert updater.is_newer("2.3.372", "2.2.371") and updater.is_newer("2.3.1", "2.2.9999")
    assert not updater.is_newer("2.2.400", "2.3.372")
    z = make_zip("2.3.372")
    url = "https://github.com/x/releases/download/v2.3.372/Ferry-PC-2.3.372.zip"
    r = {API: release_json(z, tag="v2.3.372", name="Ferry-PC-2.3.372.zip", zip_url=url), url: z,
         SUMS_URL: ("%s  Ferry-PC-2.3.372.zip\n" % hashlib.sha256(z).hexdigest()).encode()}
    root = install_tree(tmp_path, cur="app-2.2.371")
    logs, quits, spawned = [], [], []
    u = updater.Updater("2.2.371", str(root), str(root / "data"), logs.append, lambda: quits.append(1),
                        opener_factory=lambda: Opener(r), spawn=lambda cmd, **k: spawned.append(cmd))
    s = u.check("now")
    assert (s["state"], s["version"]) == ("available", "2.3.372")
    assert u.install()["state"] == "restarting" and quits == [1] and len(spawned) == 1
    assert json.loads((root / "current.json").read_text()) == {"app": "app-2.3.372", "previous": "app-2.2.371",
                                                               "pending": True}
    assert "update step=swap result=ok from=2.2.371 to=2.3.372" in logs


def test_updater_check_and_install(tmp_path):
    z = make_zip()
    u, root, logs, quits, spawned = make_updater(tmp_path, routes(z))
    s = u.check("now")
    assert s["state"] == "available" and s["version"] == "2.2.300" and s["warning"] == ""
    s = u.install()
    assert s["state"] == "restarting" and quits == [1] and len(spawned) == 1
    assert (root / "app-2.2.300" / "ferry.py").read_text() == "print('new')"
    assert (root / "Ferry-PC.zip").read_bytes() == z                   # B270: for /api/v1/pc-bundle
    assert os.listdir(str(root / "data" / "updates")) == []
    assert (root / "data" / "ferry-config.json").read_text() == "{}"
    assert [l.split(" result=")[0] for l in logs] == ["update step=check", "update step=verify", "update step=swap"]
    assert "update step=swap result=ok from=2.2.291 to=2.2.300" in logs


def test_updater_failed_verify_keeps_running(tmp_path):
    z = make_zip()
    r = routes(z)
    u, root, logs, quits, spawned = make_updater(tmp_path, r)
    u.check()
    r[ZIP_URL] = z + b"x"
    s = u.install()
    assert s["state"] == "failed" and s["message"] == updater.MSG_BAD and not quits and not spawned
    assert "update step=verify result=failed reason=sums version=2.2.300" in logs
    assert not (root / "app-2.2.300").exists()
    assert json.loads((root / "current.json").read_text())["app"] == "app-2.2.291"


def test_updater_no_release_says_no_information(tmp_path):
    u, root, logs, quits, spawned = make_updater(tmp_path, {API: 404})
    s = u.check()
    assert s["state"] == "none" and s["message"] == "No update information yet."
    assert logs == ["update step=check result=no_release why=start"]


def test_updater_current_and_not_installed(tmp_path):
    z = make_zip()
    u, root, logs, quits, spawned = make_updater(tmp_path, routes(z), installed=False)
    u.version = "2.2.300"
    assert u.check()["state"] == "current"
    u.version = "2.2.291"
    assert u.check()["state"] == "available"
    s = u.install()
    assert s["message"] == updater.MSG_NOT_INSTALLED and not spawned and not quits


def test_updater_digest_absent_warns_and_never_auto_installs(tmp_path):
    z = make_zip()
    clock = [100000.0]
    u, root, logs, quits, spawned = make_updater(tmp_path, routes(z, digest=False), clock=lambda: clock[0],
                                                 last_request=lambda: 0.0)
    u.tick({"updates": {"check": True, "auto_install": True}})
    s = u.snapshot()
    assert s["state"] == "available" and s["warning"] == updater.MSG_NO_DIGEST and not spawned
    assert u.install()["state"] == "restarting"                       # a click still installs (manual, PS224)


def test_updater_tick_daily_and_auto_install_rules(tmp_path):
    z = make_zip()
    clock, last_req, busy = [100000.0], [100000.0], [False]
    u, root, logs, quits, spawned = make_updater(tmp_path, routes(z), clock=lambda: clock[0],
                                                 last_request=lambda: last_req[0], busy=lambda: busy[0])
    conf = {"updates": {"check": True, "auto_install": True}}
    u.tick(conf)
    assert u.snapshot()["state"] == "available" and not spawned        # requests just now: not idle
    clock[0] += updater.IDLE_S
    busy[0] = True
    u.tick(conf)
    assert not spawned                                                 # a transfer is running
    busy[0] = False
    u.tick({"updates": {"check": True, "auto_install": False}})
    assert not spawned                                                 # setting off (default)
    u.tick(conf)
    assert spawned and spawned[0][-1] == "--background"
    checks = [l for l in logs if l.startswith("update step=check")]
    assert len(checks) == 1                                            # once at start, then only after 24 h


def test_updater_check_off(tmp_path):
    u, root, logs, quits, spawned = make_updater(tmp_path, {API: 404})
    u.tick({"updates": {"check": False, "auto_install": False}})
    assert logs == [] and u.snapshot()["state"] == "idle"


# ---------------------------------------------------------------- B7 (CS202/CO207, CS204, CO213)
def restarted(root, version, r, clock):
    """The Ferry that runs after a restart: a new Updater on the same data folder."""
    logs, quits, spawned = [], [], []
    u = updater.Updater(version, str(root), str(root / "data"), logs.append, lambda: quits.append(1),
                        opener_factory=lambda: Opener(r), spawn=lambda cmd, **k: spawned.append(cmd),
                        clock=lambda: clock[0], last_request=lambda: 0.0)
    u.load_result()
    return u, logs, spawned


def test_rolled_back_version_is_not_installed_again_by_itself(tmp_path):
    z = make_zip()
    clock = [100000.0]
    u, root, logs, quits, spawned = make_updater(tmp_path, routes(z), clock=lambda: clock[0], last_request=lambda: 0.0)
    conf = {"updates": {"check": True, "auto_install": True}}
    u.tick(conf)
    assert len(spawned) == 1
    res = root / "data" / updater.RESULT_NAME
    assert json.loads(res.read_text()) == {"version": "2.2.300", "ok": True}
    res.write_text(json.dumps({"version": "2.2.300", "ok": False}))    # what launcher.pyw writes on a rollback
    for _ in range(3):                                                 # restarts, and days, later
        u, logs, spawned = restarted(root, "2.2.291", routes(z), clock)
        said = []
        u.notify = said.append
        assert u.snapshot()["message"] == "The update to 2.2.300 didn't start \u2014 back on 2.2.291."
        for _ in range(3):
            clock[0] += updater.CHECK_EVERY_S
            u.tick(conf)
        s = u.snapshot()
        assert s["state"] == "failed" and "back on 2.2.291" in s["message"] and not spawned and not said
    u, logs, spawned = restarted(root, "2.2.291", {API: 404}, clock)
    u.tick(conf)
    assert "back on 2.2.291" in u.snapshot()["message"]                # offline: the sentence stays
    u, logs, spawned = restarted(root, "2.2.291", routes(z), clock)
    assert u.install()["state"] == "restarting" and len(spawned) == 1  # a click still tries it again


def test_a_newer_release_after_a_rollback_is_offered_and_installed(tmp_path):
    z = make_zip()
    clock = [100000.0]
    root = install_tree(tmp_path)
    (root / "data").mkdir(exist_ok=True)
    (root / "data" / updater.RESULT_NAME).write_text('{"version": "2.2.299", "ok": false}')
    u, logs, spawned = restarted(root, "2.2.291", routes(z), clock)
    u.tick({"updates": {"check": True, "auto_install": True}})
    assert len(spawned) == 1


def test_finished_update_is_said_once(tmp_path):
    root = install_tree(tmp_path)
    (root / "data").mkdir(exist_ok=True)
    res = root / "data" / updater.RESULT_NAME
    res.write_text('{"version": "2.2.300", "ok": true}')
    u, _, _ = restarted(root, "2.2.300", {API: 404}, [1.0])
    assert u.snapshot()["news"] == "Updated to 2.2.300 \u00b7 phones and TV are offered it next" and not res.exists()
    u, _, _ = restarted(root, "2.2.300", {API: 404}, [1.0])
    assert u.snapshot()["news"] == ""
    for bad in ("{broken", "[]", '{"version": 3, "ok": false}'):
        res.write_text(bad)
        u, _, _ = restarted(root, "2.2.300", {API: 404}, [1.0])
        assert u.snapshot()["news"] == "" and u.snapshot()["state"] == "idle"


def test_install_waits_for_a_running_transfer(tmp_path):
    z = make_zip()
    left = [3]
    seen = []

    def sleep(s):
        left[0] -= 1
        seen.append((u.snapshot()["message"], len(spawned)))
    u, root, logs, quits, spawned = make_updater(tmp_path, routes(z), busy=lambda: left[0] > 0, sleep=sleep)
    u.check("now")
    assert u.install()["state"] == "restarting" and quits == [1]
    assert seen == [(updater.MSG_WAIT % "2.2.300", 0)] * 3             # nothing restarted while it ran
    assert "update step=wait result=transfer_running version=2.2.300" in logs


def test_update_failure_names_its_cause(tmp_path):
    z = make_zip()
    r = routes(z)
    u, root, logs, quits, spawned = make_updater(tmp_path, r)
    u.check()

    def no_launcher(cmd, **kw):
        raise OSError("x")
    u.spawn = no_launcher
    s = u.install()
    assert s["message"] == updater.MSG_REASON["launcher"] and not (root / "data" / updater.RESULT_NAME).exists()
    (root / "data" / "updates").rmdir()
    (root / "data" / "updates").write_text("a file in the way")
    assert u.install()["message"] == updater.MSG_REASON["disk"]


def test_offline_update_says_so(tmp_path, monkeypatch):
    u, root, logs, quits, spawned = make_updater(tmp_path, routes(make_zip()))
    u.check()

    def offline(*a, **k):
        raise updater.UpdateError("offline", "x")
    monkeypatch.setattr(updater, "download_verify", offline)
    assert u.install()["message"] == updater.MSG_REASON["offline"] and not quits
