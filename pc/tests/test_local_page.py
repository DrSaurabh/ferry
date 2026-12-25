"""2.2 Ph26a: the Ferry window's routes /local/* (design §9.2, M202, M239, M244(2), M245, M250(1))."""
import json
import os
import re

import pytest

import config
import fs_tree
import ferry
import homenet
import local_api
from helpers import ROOT, Srv, await_log


@pytest.fixture
def srv(tmp_path):
    s = Srv(tmp_path)
    s.opened = []
    s.app.local.hooks.update({"open_folder": lambda p: s.opened.append(p),
                              "open_window": lambda: s.opened.append("window") or "edge"})
    yield s
    s.close()


def tok(srv):
    return {"X-Ferry-Local": srv.app.local.token, "Content-Type": "application/json"}


def post(srv, path, body=None, headers=None):
    return srv.json("POST", path, json.dumps(body or {}).encode(), headers if headers is not None else tok(srv))


def test_page_has_token_and_sections(srv):
    r, d = srv.req("GET", "/local/")
    assert r.status == 200 and r.getheader("Content-Type").startswith("text/html")
    html = d.decode("utf-8")
    assert srv.app.local.token in html and "{{" not in html
    for sec in ("Status", "Folders", "Add a device", "Settings", "Logs", "About"):
        assert ">%s<" % sec in html
    assert "frame-ancestors 'none'" in r.getheader("Content-Security-Policy")
    assert "<script>" not in html                       # no inline script (CSP script-src 'self')
    for path in ("/local/app.js", "/local/style.css"):
        r, d = srv.req("GET", path)
        assert r.status == 200 and len(d) > 500


def test_local_without_slash_redirects(srv):
    r, _ = srv.req("GET", "/local")
    assert r.status in (301, 302) and r.getheader("Location").endswith("/local/")


def test_status_fields(srv):
    st, j = srv.json("GET", "/local/status")
    assert st == 200
    assert j["folders"] == {"inbox": str(srv.inbox), "outbox": str(srv.outbox)}
    assert j["tv_address"] == "127.0.0.1:%d/tv" % srv.port                   # M231 / M250(1)
    assert j["qr_svg"].startswith("<svg") and "<path" in j["qr_svg"]
    assert j["version"] == ferry.VERSION and j["about"] == ferry.ABOUT_LINE
    assert j["net"]["reason"] in ("none", "ok", "no_gateway", "subnet_fallback")


def test_status_no_home_network_text(srv):
    srv.app.homenets = homenet.HomeNets(adapters=[])
    st, j = srv.json("GET", "/local/status")
    assert j["net"]["reason"] == "none"
    assert j["net"]["message"].startswith("Ferry can't tell which network is your home Wi-Fi.")   # M245
    assert "Check again" in j["net"]["message"]
    st, j = post(srv, "/local/check-network")
    assert st == 200 and j["status"]["net"]["reason"] == "none"


def test_devices_and_recent(srv):
    from helpers import upload
    upload(srv, "a.txt", b"hello")
    st, j = srv.json("GET", "/local/status")
    assert j["recent"] and j["recent"][0]["verb"] == "saved" and j["recent"][0]["name"] == "a.txt"
    assert all(d["ip"] != "127.0.0.1" for d in j["devices"])                 # the window itself isn't a device


@pytest.mark.parametrize("path", sorted(local_api.POST_TOKEN))
def test_post_needs_token(srv, path):
    st, j = post(srv, path, {}, {"Content-Type": "application/json"})
    assert st == 403 and j == {"reason": "token"}
    st, j = post(srv, path, {}, {"Content-Type": "application/json", "X-Ferry-Local": "0" * 32})
    assert st == 403 and j == {"reason": "token"}


def test_wrong_host_refused(srv):
    for host in ("evil.example:%d" % srv.port, "192.168.1.23:%d" % srv.port, "127.0.0.1:1"):
        r, d = srv.req("GET", "/local/status", headers={"Host": host})
        assert r.status == 403, host


def test_cross_site_origin_refused_own_origin_ok(srv):
    st, j = post(srv, "/local/settings", {}, dict(tok(srv), Origin="http://evil.example"))
    assert st == 403 and j == {"reason": "origin"}
    st, j = post(srv, "/local/settings", {}, dict(tok(srv), **{"Sec-Fetch-Site": "cross-site"}))
    assert st == 403
    own = "http://127.0.0.1:%d" % srv.port
    st, j = post(srv, "/local/settings", {}, dict(tok(srv), Origin=own, **{"Sec-Fetch-Site": "same-origin"}))
    assert st == 200 and j["result"] == "ok"
    # the window's origin is not a pass for the phone API (M202: only /local/*)
    r, _ = srv.req("GET", "/api/v1/info", headers={"Origin": own})
    assert r.status == 403


def test_non_loopback_refused():
    t = "a" * 32
    assert local_api.local_refusal("192.168.1.5", "127.0.0.1:8765", 8765, "GET", "/local/", t, None) == "not_local"
    assert local_api.local_refusal("127.0.0.1", "127.0.0.1:8765", 8765, "GET", "/local/", t, None) is None
    assert local_api.local_refusal("127.0.0.1", "localhost:8765", 8765, "GET", "/local/status", t, None) is None
    assert local_api.local_refusal("127.0.0.1", "LOCALHOST:8765", 8765, "POST", "/local/open", t, None) is None
    assert local_api.local_refusal("127.0.0.1", "127.0.0.1", 8765, "GET", "/local/", t, None) == "host"
    assert local_api.local_refusal("127.0.0.1", None, 8765, "GET", "/local/", t, None) == "host"
    assert local_api.local_refusal("127.0.0.1", "127.0.0.1:8765", 8765, "POST", "/local/settings", t, "b" * 32) == "token"
    assert local_api.local_refusal("127.0.0.1", "127.0.0.1:8765", 8765, "POST", "/local/settings", t, t) is None


def test_open_and_quit_need_no_token(srv):
    st, j = post(srv, "/local/open", {}, {"Content-Type": "application/json"})
    assert st == 200 and j["opened"] == "edge" and srv.opened == ["window"]
    quits = []
    srv.app.local.hooks["quit"] = lambda: quits.append(1)
    st, j = post(srv, "/local/quit", {}, {"Content-Type": "application/json"})
    assert st == 200 and quits == [1]
    lines = await_log(srv)
    assert any("instance found=%s action=open_window" % ferry.VERSION in ln for ln in lines)
    assert any("window action=quit" in ln for ln in lines)


def test_settings_round_trip(srv):
    st, j = post(srv, "/local/settings", {"start_with_windows": False, "port": "9000"})
    assert st == 200 and sorted(j["changed"]) == ["port", "start_with_windows"]
    saved = json.load(open(srv.app.config_path, encoding="utf-8"))
    assert saved["start_with_windows"] is False and saved["port"] == 9000 and saved["schema"] == 1
    assert "_file" not in saved
    st, j = srv.json("GET", "/local/status")
    assert j["settings"] == {"name": "", "start_with_windows": False, "port": 9000, "log_detail": "detailed",      # + H203
                             "updates": {"check": True, "auto_install": False}} and j["port"] == srv.port
    st, j = post(srv, "/local/settings", {"port": 80})
    assert st == 400 and "1024" in j["message"]
    st, j = post(srv, "/local/settings", {"start_with_windows": "yes"})
    assert st == 400
    lines = await_log(srv)
    assert any("window action=settings changed=" in ln for ln in lines)


def test_update_routes_and_settings(srv):
    """Ph31 (design §9.3): Check now / Install go through the updater's hooks; the status carries its state."""
    called = []
    srv.app.local.hooks["check_updates"] = lambda: called.append("check") or {"state": "checking"}
    srv.app.local.hooks["install_update"] = lambda: called.append("install") or {"state": "installing"}
    st, j = post(srv, "/local/check-updates", {})
    assert st == 200 and j["update"]["state"] == "checking"
    st, j = post(srv, "/local/install-update", {})
    assert st == 200 and j["update"]["state"] == "installing" and called == ["check", "install"]
    st, j = post(srv, "/local/check-updates", {}, {"Content-Type": "application/json"})   # no token
    assert st == 403 and called == ["check", "install"]
    st, j = srv.json("GET", "/local/status")
    assert j["update"]["state"] == "idle" and j["update"]["installed"] is False
    st, j = post(srv, "/local/settings", {"updates": {"check": False, "auto_install": True}})
    assert st == 200 and j["status"]["settings"]["updates"] == {"check": False, "auto_install": True}
    lines = await_log(srv)
    assert any("window action=check_updates" in ln for ln in lines)
    assert any("window action=install_update" in ln for ln in lines)


def test_settings_refused_while_file_invalid(srv):
    with open(srv.app.config_path, "w") as f:
        f.write("{not json")
    st, j = srv.json("GET", "/local/status")                # the window poll rereads the file
    assert j["problems"] == ["ferry-config.json has a mistake - using the defaults"]
    st, j = post(srv, "/local/settings", {"port": 9000})
    assert st == 409
    assert open(srv.app.config_path).read() == "{not json"   # never rewritten while invalid


def test_hand_edit_is_reread(srv):
    config.save_config(srv.app.config_path, dict(config.defaults(), port="x"))
    st, j = srv.json("GET", "/local/status")
    assert "ferry-config.json has a mistake in 'port' - using 8765" in j["problems"]


def test_restart_only_without_console(srv):
    st, j = post(srv, "/local/restart")
    assert st == 409 and "start it again" in j["message"]
    srv.app.windowless = True
    restarts = []
    srv.app.local.hooks["restart"] = lambda: restarts.append(1)
    st, j = post(srv, "/local/restart")
    assert st == 200 and restarts == [1]


def test_open_folder_and_zip_logs(srv):
    st, _ = post(srv, "/local/open-folder", {"which": "outbox"})
    assert st == 200 and srv.opened == [str(srv.outbox)]
    st, _ = post(srv, "/local/open-folder", {"which": "C:\\Windows"})
    assert st == 400
    st, j = post(srv, "/local/zip-logs")
    assert st == 200 and os.path.isfile(j["path"]) and srv.opened[-1] == os.path.dirname(j["path"])


def test_bad_bodies(srv):
    st, _ = srv.json("POST", "/local/settings", b"[1]", tok(srv))
    assert st == 400
    r, _ = srv.req("POST", "/local/settings", b"x" * 5000, tok(srv))
    assert r.status == 413
    r, _ = srv.req("GET", "/local/nothing")
    assert r.status == 404
    r, _ = srv.req("POST", "/local/status", b"{}", tok(srv))
    assert r.status == 405


# -- folder chooser and folder change (M244(2)) ----------------------------------------------------------------
@pytest.fixture
def fsrv(srv, tmp_path):
    root, _ = fs_tree.make_tree(tmp_path)
    srv.app.fsguard = fs_tree.guard_for(tmp_path, root)
    srv.root = root
    return srv


def test_chooser_lists_folders_with_rule(fsrv):
    st, j = fsrv.json("GET", "/local/folders")
    assert st == 200 and "T" in [r["id"] for r in j["roots"]]
    st, j = fsrv.json("GET", "/local/folders?root=T")
    assert "Photos" in j["folders"] and "Blocked" not in j["folders"] and "zeta.txt" not in j["folders"]
    st, j = fsrv.json("GET", "/local/folders?root=T&p=Users&p=bob")
    assert st == 200 and "user folder" in j["why_not"]                     # M244(2): says why, in plain words
    st2, j2 = fsrv.json("GET", "/local/folders?root=T&p=Photos")
    assert j2["why_not"] is None
    st, j = fsrv.json("GET", "/local/folders?root=T&p=Blocked")
    assert st == 404


def test_change_inbox_used_at_once(fsrv):
    from helpers import upload
    st, j = post(fsrv, "/local/folder", {"which": "inbox", "root": "T", "parts": ["Photos"]})
    assert st == 200, j
    real = os.path.realpath(str(fsrv.root / "Photos"))
    assert fsrv.app.cfg.inbox == real and j["status"]["folders"]["inbox"] == real
    assert json.load(open(fsrv.app.config_path, encoding="utf-8"))["inbox"] == real
    upload(fsrv, "new.txt", b"x")
    assert os.path.isfile(os.path.join(real, "new.txt"))


def test_change_outbox_used_at_once(fsrv):
    st, j = post(fsrv, "/local/folder", {"which": "outbox", "root": "T", "parts": ["Docs"]})
    assert st == 200, j
    real = os.path.realpath(str(fsrv.root / "Docs"))
    fsrv.app.outbox.poll(now=0)
    fsrv.app.outbox.poll(now=100)
    names = [f.name for f in fsrv.app.outbox.snapshot()]
    assert "notes.txt" in names and fsrv.app.cfg.outbox == real


@pytest.mark.parametrize("parts", [["Users", "bob"], ["Users", "bob", "AppData"], ["Blocked"]])
def test_refused_folder_keeps_old(fsrv, parts):
    old = fsrv.app.cfg.inbox
    st, j = post(fsrv, "/local/folder", {"which": "inbox", "root": "T", "parts": parts})
    assert st == 409 and j["message"].endswith("The old folder is kept.")
    assert fsrv.app.cfg.inbox == old and not os.path.exists(fsrv.app.config_path)


def test_startup_inbox_refused(fsrv):
    (fsrv.root / "Photos" / "Startup").mkdir()
    st, j = post(fsrv, "/local/folder", {"which": "inbox", "root": "T", "parts": ["Photos", "Startup"]})
    assert st == 409 and "Startup" in j["message"]


def test_inbox_equal_outbox_refused(fsrv):
    st, _ = post(fsrv, "/local/folder", {"which": "outbox", "root": "T", "parts": ["Docs"]})
    assert st == 200
    st, j = post(fsrv, "/local/folder", {"which": "inbox", "root": "T", "parts": ["Docs"]})
    assert st == 409 and "same folder" in j["message"]


def test_qr_svg_shape():
    assert local_api.qr_svg(None) == ""
    svg = local_api.qr_svg([[True, False], [False, True]], border=1)
    assert 'viewBox="0 0 4 4"' in svg and svg.count("M") == 2
    m = ferry.qr_matrix("http://192.168.100.100:8765/")
    if m:
        assert re.match(r"^<svg[^>]+>.*</svg>$", local_api.qr_svg(m))
    assert len(local_api.tv_address("192.168.100.100", 8765)) <= 23          # M250(1)


def test_second_start_asks_running_one_to_open(srv):
    """Design §9.1: a second start finds the running Ferry and asks it to open its window (no token)."""
    assert ferry.ask_running_to_open(srv.port) is True and srv.opened == ["window"]
    assert ferry.ask_running_to_open(1) is False


def test_console_without_stdout_goes_to_file(tmp_path):
    f = ferry.ConsoleFile(str(tmp_path / "logs" / "console.txt"))
    f.MAX = 100
    c = ferry.Console(stream=f)
    for i in range(30):
        c.print("line %d" % i)
    c.stop()
    f.flush()
    assert (tmp_path / "logs" / "console.1.txt").exists()
    assert "line 29" in (tmp_path / "logs" / "console.txt").read_text() + (tmp_path / "logs" / "console.1.txt").read_text()


def test_tracker_tells_the_tooltip():
    seen = []
    t = ferry.TransferTracker(lambda s: None, is_win=False)
    t.on_change = seen.append
    t.begin(), t.begin(), t.end(), t.end()
    assert seen == [1, 2, 1, 0]


def test_hidden_boxes_stay_hidden():
    """Ph26c (B327): the headless-Edge shot showed the empty problems banner: `.banner{display:flex}` beat the
    `hidden` attribute. One rule keeps every hidden box hidden."""
    with open(os.path.join(ROOT, "window", "style.css"), encoding="utf-8") as f:
        assert "[hidden]{display:none!important}" in f.read()


# ------------------------------------------------------------------ Ph26c: first-run setup end (§9.5, M207(6))
def _old_ferry(folder, cfg=None):
    folder.mkdir(parents=True)
    (folder / "ferry.py").write_text("# 2.1\n")
    (folder / "ferry-state.json").write_text('{"first_phone_seen": true}')
    (folder / "logs").mkdir()
    (folder / "logs" / "ferry-log.txt").write_text("old log\n")
    if cfg is not None:
        (folder / "ferry-config.json").write_text(json.dumps(cfg))
    return str(folder)


def _found(srv, paths):
    import setup_win
    with open(os.path.join(os.path.dirname(srv.app.config_path), setup_win.FOUND_NAME), "w") as f:
        json.dump({"found": paths}, f)


def test_first_run_status_and_setup_done_without_copy(srv, tmp_path):
    old = _old_ferry(tmp_path / "Documents" / "Ferry")
    _found(srv, [old, str(tmp_path / "gone")])
    st, j = srv.json("GET", "/local/status")
    assert j["first_run"] is True and j["old_ferry"] == [old]          # a folder that is gone is not offered
    st, j = post(srv, "/local/setup-done", {"start_with_windows": False})
    assert st == 200 and j["migrated"] is None and j["status"]["first_run"] is False
    saved = json.load(open(srv.app.config_path, encoding="utf-8"))
    assert saved["start_with_windows"] is False
    assert not os.path.exists(os.path.join(os.path.dirname(srv.app.config_path), "migrate-found.json"))
    st, j = post(srv, "/local/setup-done", {})
    assert st == 409                                                    # only once
    assert any("window action=setup_done migrated=skip" in ln for ln in await_log(srv))


def test_setup_done_copies_the_found_old_ferry_only(srv, tmp_path):
    old = _old_ferry(tmp_path / "Documents" / "Ferry", cfg={"port": 9001, "inbox": str(tmp_path / "Windows")})
    other = _old_ferry(tmp_path / "Elsewhere" / "Ferry")
    _found(srv, [old])
    st, j = post(srv, "/local/setup-done", {"copy_from": other})
    assert st == 400 and srv.app.config.get("_file") == "missing"      # never a folder the install step didn't find
    st, j = post(srv, "/local/setup-done", {"copy_from": old, "start_with_windows": True})
    assert st == 200 and j["migrated"] >= 2
    data = os.path.dirname(srv.app.config_path)
    saved = json.load(open(srv.app.config_path, encoding="utf-8"))
    assert saved["port"] == 9001 and saved["start_with_windows"] is True      # the old settings kept
    assert os.path.isfile(os.path.join(data, "ferry-state.json"))         # copied (Srv writes no state file)
    assert os.path.isfile(os.path.join(old, "ferry-state.json"))          # copy, never move


def test_first_run_page_texts():
    """Ph26c (§9.5, M207(2)/(4)): the setup section with the three steps, the firewall sentence and the
    "delete the unzipped folder" line; app.js ends it through /local/setup-done (Copy only on a click)."""
    with open(os.path.join(ROOT, "window", "page.html"), encoding="utf-8") as f:
        html = f.read()
    for t in ('id="sec_setup" hidden', "1 · Folders", "2 · Start with Windows", "3 · Add your phone",
              "tick <b>Private networks</b> and click <b>Allow access</b>", "You can delete the folder you unzipped",
              'id="btn_setup_copy"', 'id="btn_setup_skip"', 'id="btn_setup_done"'):
        assert t in html, t
    with open(os.path.join(ROOT, "window", "app.js"), encoding="utf-8") as f:
        js = f.read()
    assert '"/local/setup-done"' in js and "copyFrom: null" in js


def test_old_ferry_chosen_in_the_window(fsrv):
    """B335 (§9.4 "Choose the old Ferry folder"): none or several found -> the person picks the 2.1 folder in the
    chooser; only a real 2.1 folder (ferry.py + ferry-state.json) is taken, it joins the found list (read only) and
    setup-done copies from it; refused for a plain or blocked folder and once Ferry is set up."""
    old = _old_ferry(fsrv.root / "Docs" / "Old Ferry", cfg={"port": 9002})
    _found(fsrv, [str(fsrv.root / "Photos")])                         # stale entry: not a 2.1 folder
    st, j = post(fsrv, "/local/old-ferry", {"root": "T", "parts": ["Photos"]})
    assert st == 409 and "old Ferry folder" in j["message"]
    st, j = post(fsrv, "/local/old-ferry", {"root": "T", "parts": ["Blocked"]})
    assert st == 409
    st, j = post(fsrv, "/local/old-ferry", {"root": "T", "parts": "Docs"})
    assert st == 400
    r, _ = fsrv.req("POST", "/local/old-ferry", json.dumps({"root": "T", "parts": ["Docs", "Old Ferry"]}).encode())
    assert r.status == 403                                             # token needed
    st, j = post(fsrv, "/local/old-ferry", {"root": "T", "parts": ["Docs", "Old Ferry"]})
    assert st == 200 and os.path.samefile(j["path"], old) and j["status"]["old_ferry"] == [j["path"]]
    assert sorted(os.listdir(old)) == ["ferry-config.json", "ferry-state.json", "ferry.py", "logs"]   # untouched
    st, j = post(fsrv, "/local/setup-done", {"copy_from": j["path"], "start_with_windows": False})
    assert st == 200 and j["migrated"] >= 2                            # state + config (2.2 has its own log)
    assert json.load(open(fsrv.app.config_path, encoding="utf-8"))["port"] == 9002
    st, j = post(fsrv, "/local/old-ferry", {"root": "T", "parts": ["Docs", "Old Ferry"]})
    assert st == 409                                                   # first run only
    log = await_log(fsrv)
    assert any("window action=old_ferry result=refused" in ln for ln in log)
    assert any("window action=old_ferry result=ok" in ln for ln in log)


def test_old_ferry_question_for_none_and_several():
    """B335: app.js shows Copy/Skip for one found folder, a list for several and the chooser for none."""
    with open(os.path.join(ROOT, "window", "page.html"), encoding="utf-8") as f:
        html = f.read()
    assert 'id="setup_old_list"' in html and ">Choose the old Ferry folder</button>" in html
    with open(os.path.join(ROOT, "window", "app.js"), encoding="utf-8") as f:
        js = f.read()
    for t in ('"/local/old-ferry"', 'openChooser("old")', "Found more than one old Ferry",
              "Did you use Ferry before?", 'show("setup_old_list", old.length > 1)'):
        assert t in js, t


def test_log_detail_setting_works(srv):
    """H203 (G2): Normal leaves out successful routine reading; events, changes and everything that failed stay."""
    def look(tag):
        srv.req("GET", "/local/status")
        srv.req("GET", "/favicon.svg?t=" + tag)
        srv.req("GET", "/api/v1/fs/list?root=nowhere&t=" + tag)
        srv.req("GET", "/nothing-" + tag)
        post(srv, "/local/settings", {"start_with_windows": tag != "b"}, tok(srv))

    def rows(marker):
        import time
        for _ in range(100):
            ls = await_log(srv)
            if any(marker in ln for ln in ls):
                return ls
            time.sleep(0.05)
        raise AssertionError(marker)
    assert srv.app.local.status()["settings"]["log_detail"] == "detailed"          # the default
    look("a")
    before = rows("/nothing-a")
    assert any("/favicon.svg" in ln for ln in before)
    st, j = post(srv, "/local/settings", {"log_detail": "normal"}, tok(srv))
    assert st == 200 and j["changed"] == ["log_detail"] and j["status"]["settings"]["log_detail"] == "normal"
    assert json.load(open(srv.app.config_path, encoding="utf-8"))["log_detail"] == "normal"
    n = len(await_log(srv))
    look("b")
    new = [ln for ln in rows("/nothing-b")][n:]
    text = "\n".join(new)
    assert "/favicon.svg" not in text and "/local/status" not in text
    assert "/nothing-b" in text and "/api/v1/fs/list" in text and "/local/settings" in text


def test_this_pcs_name(srv):
    """2.3 Ph38 (B2): saved cleaned, counts at once in info and in the window; empty = the computer's name again; the
    log says that it changed, not to what."""
    import names
    default = names.default_name()
    st, j = post(srv, "/local/settings", {"name": "  बैठक \u202e PC  "}, tok(srv))
    assert st == 200 and j["changed"] == ["name"]
    s = j["status"]
    assert (s["pc_name"], s["settings"]["name"], s["default_name"]) == ("बैठक PC", "बैठक PC", default)
    assert json.load(open(srv.app.config_path, encoding="utf-8"))["name"] == "बैठक PC"
    assert srv.json("GET", "/api/v1/info")[1]["name"] == "बैठक PC"
    assert post(srv, "/local/settings", {"name": 5}, tok(srv))[0] == 400
    st, j = post(srv, "/local/settings", {"port": 9000}, tok(srv))
    assert j["status"]["pc_name"] == "बैठक PC"                                    # another setting leaves it alone
    st, j = post(srv, "/local/settings", {"name": ""}, tok(srv))
    assert j["changed"] == ["name"] and j["status"]["pc_name"] == default == srv.json("GET", "/api/v1/info")[1]["name"]
    lines = await_log(srv)
    assert any("window action=settings changed=name" in ln for ln in lines) and not any("बैठक" in ln for ln in lines)


def test_a_name_written_into_the_file_by_hand(srv):
    srv.json("GET", "/local/status")
    with open(srv.app.config_path, "w", encoding="utf-8") as f:
        json.dump({"name": "Kitchen"}, f)
    assert srv.json("GET", "/local/status")[1]["pc_name"] == "Kitchen"
    assert srv.json("GET", "/api/v1/info")[1]["name"] == "Kitchen"
