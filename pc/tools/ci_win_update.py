#!/usr/bin/env python3
"""The PC update 2.2.371 -> this build, on Windows (2.3 Ph37, CP314). Runs after ci_win_check.py, in the pc.yml Windows
3.13 cell and in android.yml `package-win` (there on the very zip that dist publishes).

    python pc/tools/ci_win_update.py Ferry-<ver>.zip [--work DIR]

The zip the user has (snapshot/dist-2.2.371, pinned SHA-256, never `dist`) is installed with its own Ferry.bat, set up
in its window, given an inbox of its own and other settings, and files in inbox and outbox. Then this build's Ferry.bat
is run over the running Ferry. Asserted: the new version answers; every file is byte for byte the same with its date,
nothing added or gone; the settings are the same; 2.2.371 is kept as the previous version. Then a second start, a start
of 2.2.371 in between and this build again: files, settings and, once Ph38 is done, the PC's id stay the same.
"""
import argparse
import glob
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import ci_win_check as c  # noqa: E402

OLD_REF = "refs/heads/snapshot/dist-2.2.371"
OLD_ZIP = "Ferry-2.2.371.zip"
OLD_SHA256 = "7c4e580197d29fc82d4da146719cc9734359247bb7b3ec3d858e737d5819bfd1"
OLD_APP = "app-2.2.371"
REPO = os.path.dirname(os.path.dirname(HERE))
SETTINGS = {"start_with_windows": False, "log_detail": "normal", "updates": {"check": False, "auto_install": False},
            "per_phone_folders": True}
PHONE_HEADERS = {"X-Ferry-Device": "Update phone", "X-Ferry-Device-Type": "phone"}


def say(msg):
    print("ci_win_update: " + msg, flush=True)


def fail(msg):
    say("FAILED: " + msg)
    sys.exit(1)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def fetch_old(dest):
    subprocess.run(["git", "fetch", "-q", "--depth", "1", "origin", OLD_REF], cwd=REPO, check=True, timeout=300)
    blob = subprocess.run(["git", "show", "FETCH_HEAD:" + OLD_ZIP], cwd=REPO, check=True, timeout=120,
                          stdout=subprocess.PIPE).stdout
    if sha256(blob) != OLD_SHA256:
        fail("%s has sha256 %s, pinned %s" % (OLD_ZIP, sha256(blob), OLD_SHA256))
    with open(dest, "wb") as f:
        f.write(blob)
    say("%s from %s, sha256 matches the pinned value" % (OLD_ZIP, OLD_REF))


def tree(folder):
    """relative path -> (sha256, date) of every file below [folder]."""
    out = {}
    for d, _dirs, files in os.walk(folder):
        for n in files:
            p = os.path.join(d, n)
            with open(p, "rb") as f:
                out[os.path.relpath(p, folder)] = (sha256(f.read()), os.stat(p).st_mtime_ns)
    return out


def tree_diff(before, after):
    return ["%s %s" % ("gone" if k not in after else "new" if k not in before else "changed", k)
            for k in sorted(set(before) | set(after)) if before.get(k) != after.get(k)]


def settings_diff(before, after, path=""):
    """Settings of [before] that are missing or different in [after]; new keys of a newer Ferry are fine."""
    out = []
    for k, v in before.items():
        if isinstance(v, dict) and isinstance(after.get(k), dict):
            out += settings_diff(v, after[k], path + k + ".")
        elif k not in after or after[k] != v:
            out.append("%s%s: %r -> %r" % (path, k, v, after.get(k)))
    return out


def id_needed(repo=REPO):
    """The PC answers its id from Ph38 on (the same moment test_fs_contract.py asks for it, B434)."""
    try:
        with open(os.path.join(repo, "docs", "build", "2.3", "ph38.md"), encoding="utf-8") as f:
            return f.readline().strip() == "Status: done"
    except OSError:
        return False


def info():
    st, body = c.local_http("GET", "/api/v1/info")
    if st != 200:
        fail("/api/v1/info answered %s" % st)
    return json.loads(body.decode("utf-8"))


def token():
    st, page = c.local_http("GET", "/local/")
    m = re.search(r'name="ferry-token" content="([0-9a-f]+)"', page.decode("utf-8", "replace"))
    if not m:
        fail("no token in /local/ (%s)" % st)
    return m.group(1)


def window(path, body):
    st, j = c.local_http_json("POST", path, body, token())
    if st != 200:
        fail("%s %r answered %s %r" % (path, body, st, j))
    return j


def upload(name, data):
    import http.client
    conn = http.client.HTTPConnection("127.0.0.1", c.PORT, timeout=20)
    try:
        conn.request("POST", "/api/v1/upload?name=%s&size=%d&mtime=1700000000000" % (name, len(data)), body=data,
                     headers=dict(PHONE_HEADERS, Host="127.0.0.1:%d" % c.PORT))
        r = conn.getresponse()
        j = json.loads(r.read().decode("utf-8"))
    finally:
        conn.close()
    if r.status != 200 or j.get("result") != "saved":
        fail("upload of %s answered %s %r" % (name, r.status, j))


def quit_ferry(dest):
    st, _ = c.local_http("POST", "/local/quit")
    pid = os.path.join(dest, "data", "ferry.pid")
    for _ in range(80):
        if not os.path.exists(pid):
            time.sleep(1)
            return
        time.sleep(0.25)
    fail("Ferry did not stop within 20 s of /local/quit (%s)" % st)


def launch(dest, env, app):
    """The installed launcher, as the desktop icon starts it, with [app] as the current version."""
    subprocess.Popen([os.path.join(dest, "runtime", "pythonw.exe"), "-I", os.path.join(dest, "launcher.pyw"), "--background"],
                     env=env, cwd=dest, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    got = None
    for _ in range(120):
        try:
            got = info().get("version")
            if got == app[4:]:
                return
        except (OSError, ValueError):
            pass
        time.sleep(0.25)
    fail("the launcher did not start %s within 30 s (answered: %s)" % (app, got))


def make_current(dest, app, previous):
    p = os.path.join(dest, "current.json")
    with open(p + ".tmp", "w", encoding="utf-8") as f:
        json.dump({"app": app, "previous": previous, "pending": False}, f)
    os.replace(p + ".tmp", p)


def unzip(zip_path, parent):
    os.makedirs(parent)
    with zipfile.ZipFile(zip_path) as z:
        z.extractall(parent)
    return next(d for d in os.listdir(os.path.join(parent, "Ferry")) if d.startswith("app-"))


def main(argv=None):
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except (AttributeError, ValueError):
        pass
    p = argparse.ArgumentParser()
    p.add_argument("zip")
    p.add_argument("--work", default=None)
    a = p.parse_args(argv)
    zips = glob.glob(a.zip)
    if len(zips) != 1:
        fail("expected one zip, found %s" % zips)
    ws = os.environ.get("GITHUB_WORKSPACE")          # never a temp folder: Ferry.bat refuses it (CP250)
    work = os.path.abspath(a.work or (os.path.join(ws, "ci-win-update") if ws else tempfile.mkdtemp(prefix="ferry-upd-")))
    os.makedirs(work, exist_ok=True)
    fetch_old(os.path.join(work, OLD_ZIP))
    old_src, new_src = os.path.join(work, "old zip"), os.path.join(work, "new zip")
    if unzip(os.path.join(work, OLD_ZIP), old_src) != OLD_APP:
        fail("the old zip holds another version")
    app = unzip(zips[0], new_src)
    la = os.path.join(work, "LocalAppData")
    dest = os.path.join(la, "Ferry")
    env = dict(os.environ, LOCALAPPDATA=la, FERRY_NO_WAIT="1")
    env.pop("FERRY_CI", None)
    outbox = None
    made = ["update-out.bin", "Ünï update out.txt"]
    try:
        # 1. The Ferry he has: installed, set up, used.
        if c.run_bat(old_src, env).returncode != 0:
            fail("Ferry.bat of 2.2.371 failed")
        c.check_installed(dest, OLD_APP, None, "install")
        window("/local/setup-done", {"start_with_windows": True})
        inbox = os.path.join(work, "My inbox Ünï")
        os.makedirs(inbox)
        drive, rest = os.path.splitdrive(inbox)
        window("/local/folder", {"which": "inbox", "root": drive[0].upper(), "parts": [x for x in rest.split(os.sep) if x]})
        window("/local/settings", SETTINGS)
        quit_ferry(dest)
        launch(dest, env, OLD_APP)                   # his settings are read from the file now
        st = c.local_http_json("GET", "/local/status")[1]
        if os.path.normcase(st["folders"]["inbox"]) != os.path.normcase(inbox):
            fail("2.2.371 does not use the chosen inbox: %r" % st["folders"])
        outbox = st["folders"]["outbox"]
        os.makedirs(outbox, exist_ok=True)
        for i, n in enumerate(made):
            with open(os.path.join(outbox, n), "wb") as f:
                f.write(os.urandom(300_000 + i))
        upload("update-in.bin", os.urandom(400_000))
        config = os.path.join(dest, "data", "ferry-config.json")
        files = {"inbox": tree(inbox), "outbox": tree(outbox)}
        settings, state = c.read_json(config), c.read_json(os.path.join(dest, "data", "ferry-state.json"))
        if len(files["inbox"]) != 1 or not set(made) <= set(files["outbox"]):
            fail("files before the update: %r" % files)
        if settings.get("log_detail") != "normal" or settings.get("per_phone_folders") is not True:
            fail("the changed settings were not saved: %r" % settings)
        say("2.2.371 is installed and used; settings %s" % json.dumps(settings, ensure_ascii=False))

        def same(when):
            for which, folder in (("inbox", inbox), ("outbox", outbox)):
                d = tree_diff(files[which], tree(folder))
                if d:
                    fail("%s: the %s is not the same: %s" % (when, which, d))
            d = settings_diff(settings, c.read_json(config))
            if d:
                fail("%s: settings not kept: %s" % (when, d))
            now = c.read_json(os.path.join(dest, "data", "ferry-state.json"))
            d = settings_diff({k: state[k] for k in ("first_run_done", "first_phone_seen") if k in state}, now)
            if d:
                fail("%s: ferry-state.json not kept: %s" % (when, d))
            st = c.local_http_json("GET", "/local/status")[1]
            if os.path.normcase(st["folders"]["inbox"]) != os.path.normcase(inbox) or st["folders"]["outbox"] != outbox:
                fail("%s: Ferry uses other folders: %r" % (when, st["folders"]))
            if st.get("first_run") or st["settings"]["start_with_windows"] or st["settings"]["updates"]["check"]:
                fail("%s: Ferry does not follow the settings: %r" % (when, st["settings"]))
            say("%s: files, settings and folders are the same" % when)

        def pc_id(when):
            got = info().get("id")
            if got is None and id_needed():
                fail("%s: /api/v1/info has no id" % when)
            return got

        # 2. This build's Ferry.bat over the running one, as he does it.
        if c.run_bat(new_src, env).returncode != 0:
            fail("this build's Ferry.bat failed")
        c.check_installed(dest, app, OLD_APP, "manual_update")
        if not os.path.isdir(os.path.join(dest, OLD_APP)):
            fail("2.2.371 was not kept as the previous version")
        same("after the update")
        first = pc_id("after the update")
        names = {f["name"] for f in json.loads(c.local_http("GET", "/api/v1/outbox")[1].decode("utf-8"))["files"]}
        if not set(made) <= names:
            fail("the outbox offers %s" % sorted(names))

        # 3. Again; then 2.2.371 in between (as after a rolled-back update); then this build.
        for ver, previous, when in ((app, OLD_APP, "second start"), (OLD_APP, None, "2.2.371 in between"),
                                    (app, OLD_APP, "this build after 2.2.371")):
            quit_ferry(dest)
            make_current(dest, ver, previous)
            launch(dest, env, ver)
            same(when)
            if ver == app and pc_id(when) != first:
                fail("%s: the PC's id changed" % when)
        say("the PC's id stayed the same" if first else "note: no id in /api/v1/info yet (from Ph38 on)")
    finally:
        data = os.path.join(dest, "data")
        try:
            quit_ferry(dest)
        except (OSError, SystemExit) as e:
            say("quit: %r" % e)
        c.show(os.path.join(data, "launcher.log"), "launcher.log")
        c.show(os.path.join(data, "logs", "ferry-log.txt"), "ferry-log.txt")
        for n in made if outbox else []:             # leave the runner's own folders as they were
            if os.path.isfile(os.path.join(outbox, n)):
                os.unlink(os.path.join(outbox, n))
    say("ALL OK (2.2.371 -> %s)" % app[4:])
    return 0


if __name__ == "__main__":
    sys.exit(main())
