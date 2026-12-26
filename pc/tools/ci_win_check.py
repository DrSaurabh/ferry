#!/usr/bin/env python3
"""Windows check of the 2.2 PC zip (plan CP211/CP244, design §9.4, M208, M222). Runs on windows-latest in the pc.yml
Windows 3.13 cell (zip from `package.py --no-apk`) and in android.yml `package-win` (the user zip that dist publishes).

    python pc/tools/ci_win_check.py Ferry-<ver>.zip [--work DIR]

Unzip into "<work>\\ci win (Test) Ünï\\Ferry" (<work> under GITHUB_WORKSPACE, CP250), run the bundled
`runtime\\python.exe -I app-<ver>\\ferry.py --selftest` (imports + HTTPS must pass), then (Ph26c, CP228) the real
Ferry.bat --no-pause with LOCALAPPDATA=<work>\\LocalAppData: install + good start (current.json, marker,
/api/v1/info, launcher.log, shortcuts); again -> "already installed"; a copy whose version is one higher -> manual
update over the running Ferry (previous kept). Quit through /local/quit. Headless Edge window checks (CP228): the
first-run page, Status, used=none (PNGs into the log). Exit code 0 = all good; every step prints what it saw.
"""
import argparse
import http.client
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import ci_win_devices  # noqa: E402  (2.3 Ph40)
import ci_win_drive  # noqa: E402  (2.3 Ph43)
import package  # noqa: E402  (EMBED_VERSION)

# Selftest lines that depend on the runner, not on the zip: no console window, the runner's network profile.
RUNNER_DEPENDENT = ("Console (colours on, QuickEdit off)", "Network address", "Network type")
MUST_PASS = ("Python version", "Python modules", "HTTPS (")
PORT = 8765


def fail(msg):
    print("ci_win_check: FAILED: " + msg)
    sys.exit(1)


def local_http(method, path, port=PORT, timeout=5.0):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout)
    try:
        c.request(method, path, body=b"" if method == "POST" else None,
                  headers={"Host": "127.0.0.1:%d" % port, "Content-Length": "0"} if method == "POST"
                  else {"Host": "127.0.0.1:%d" % port})
        r = c.getresponse()
        return r.status, r.read()
    finally:
        c.close()


def show(path, title):
    print("---- %s (%s)" % (title, path))
    if os.path.isfile(path):
        with open(path, encoding="utf-8", errors="replace") as f:
            print(f.read()[-6000:])
    else:
        print("(missing)")


def check_selftest(lines):
    """Every selftest line must pass, except the runner-dependent ones (printed); imports + HTTPS must be there."""
    seen = {}
    for ln in lines:
        m = re.match(r"^(.+?)\s+(PASS|FAIL)   (.*)$", ln)
        if m:
            seen[m.group(1).strip()] = (m.group(2) == "PASS", ln)
    for name in MUST_PASS:
        if not any(k.startswith(name) for k in seen):
            fail("selftest has no line %r" % name)
    for name, (ok, ln) in sorted(seen.items()):
        if ok:
            continue
        if name in RUNNER_DEPENDENT:
            print("ci_win_check: note: runner-dependent selftest line not passed (not counted): " + ln)
        else:
            fail("selftest line did not pass: " + ln)
    ver = seen.get("Python version", (False, ""))[1]
    if package.EMBED_VERSION not in ver:
        fail("selftest ran on %r, not the bundled %s" % (ver, package.EMBED_VERSION))


EDGE_PATHS = (r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
              r"C:\Program Files\Microsoft\Edge\Application\msedge.exe")


def filled(dom, elem_id):
    """The text of <... id="elem_id" ...>text< in a dumped DOM ('' when empty or missing)."""
    m = re.search(r'id="%s"[^>]*>([^<]*)<' % re.escape(elem_id), dom)
    return (m.group(1).strip() if m else "")


def print_png(name, path):
    """shots_from_log.py format (android/ci/shots_from_log.py)."""
    import base64
    with open(path, "rb") as f:
        b = base64.b64encode(f.read()).decode("ascii")
    sys.stdout.flush()
    print("FERRY_PNG_BEGIN %s" % name)
    print(b)
    print("FERRY_PNG_END", flush=True)


def edge_window_check(work, state, must_fill, port=PORT):
    """CP228/CP250: headless Edge opens /local/ (--virtual-time-budget=5000 so app.js has filled the page), the
    texts only app.js fills must be there; a screenshot goes into the log. Edge missing -> said loudly, the HTML
    pytest (test_local_page.py) is the fallback and a B-row records it (never a silent pass). Returns True when
    Edge ran."""
    edge = next((e for e in EDGE_PATHS if os.path.isfile(e)), None)
    if not edge:
        print("ci_win_check: EDGE MISSING on this runner - window state %r checked only by the HTML pytest "
              "(CP228 fallback; record a B-row)" % state)
        return None
    url = "http://127.0.0.1:%d/local/" % port
    base = [edge, "--headless=new", "--disable-gpu", "--no-first-run", "--no-default-browser-check",
            "--user-data-dir=" + os.path.join(work, "edge-profile"), "--virtual-time-budget=5000"]
    r = subprocess.run(base + ["--dump-dom", url], capture_output=True, text=True, encoding="utf-8",
                       errors="replace", timeout=90, stdin=subprocess.DEVNULL)
    dom = r.stdout or ""
    got = {i: filled(dom, i) for i in must_fill}
    print("ci_win_check: Edge %s: rc %s, %d chars, filled %r" % (state, r.returncode, len(dom), got))
    if not all(got.values()):
        print(dom[-4000:], (r.stderr or "")[-2000:])
        fail("window state %r: app.js did not fill %s" % (state, [i for i, v in got.items() if not v]))
    png = os.path.join(work, "window-%s.png" % state)
    subprocess.run(base + ["--window-size=900,680", "--screenshot=" + png, url], capture_output=True,
                   timeout=90, stdin=subprocess.DEVNULL)
    if os.path.isfile(png):
        print_png("pc-window/%s.png" % state, png)
    else:
        print("ci_win_check: note: Edge wrote no screenshot for %r" % state)
    return dom


def local_http_json(method, path, body=None, token=None, port=PORT):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10.0)
    try:
        data = json.dumps(body or {}).encode() if method == "POST" else None
        hdr = {"Host": "127.0.0.1:%d" % port}
        if data is not None:
            hdr.update({"Content-Type": "application/json", "Content-Length": str(len(data))})
        if token:
            hdr["X-Ferry-Local"] = token
        c.request(method, path, body=data, headers=hdr)
        r = c.getresponse()
        return r.status, json.loads(r.read().decode("utf-8") or "{}")
    finally:
        c.close()


def check_run_key(dest):
    """B324: after the first-run setup Ferry writes HKCU\\...\\Run\\Ferry in the launcher form."""
    import winreg
    want = '"%s" -I "%s" --background' % (os.path.join(dest, "runtime", "pythonw.exe"), os.path.join(dest, "launcher.pyw"))
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run") as k:
            got, _ = winreg.QueryValueEx(k, "Ferry")
    except OSError as e:
        show(os.path.join(dest, "data", "logs", "ferry-log.txt"), "ferry-log.txt (see its runkey line)")
        fail("no Run key value Ferry after the first-run setup (%r)" % e)
    print("ci_win_check: Run key = %s" % got)
    if os.path.normcase(got) != os.path.normcase(want):
        fail("Run key is %r, expected %r" % (got, want))
    with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run", 0,
                        winreg.KEY_SET_VALUE) as k:
        winreg.DeleteValue(k, "Ferry")             # leave the runner as it was


def used_none_state(work, port=8799):
    """CP228/CP250 (B328): the third window state, net.ifaces used=none. An installed copy refuses the CI-only flags
    (version.json, B300), so the repo's ferry.py runs with FERRY_CI=1 --test-adapters=none on another port with its
    own data folder (settings file present = not the first run)."""
    data = os.path.join(work, "used-none-data")
    os.makedirs(data, exist_ok=True)
    with open(os.path.join(data, "ferry-config.json"), "w", encoding="utf-8") as f:
        json.dump({"schema": 1, "start_with_windows": False}, f)
    env = dict(os.environ, FERRY_CI="1", FERRY_NO_WAIT="1")
    ferry_py = os.path.join(os.path.dirname(HERE), "ferry.py")
    p = subprocess.Popen([sys.executable, ferry_py, "--background", "--no-open", "--port", str(port),
                          "--data-dir", data, "--test-adapters=none", "--test-id=c1000000000038aa", "--inbox", os.path.join(work, "un-in"),
                          "--outbox", os.path.join(work, "un-out")], env=env, stdin=subprocess.DEVNULL,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)   # never inside a printed PNG
    try:
        for _ in range(80):
            try:
                if local_http("GET", "/api/v1/info", port=port)[0] == 200:
                    break
            except OSError:
                pass
            time.sleep(0.25)
        else:
            fail("the used=none Ferry did not answer on port %d" % port)
        st, j = local_http_json("GET", "/local/status", port=port)
        if (j.get("net") or {}).get("reason") != "none":
            fail("--test-adapters=none: /local/status net = %r" % j.get("net"))
        edge_window_check(work, "used-none", ("net_text",), port=port)
    finally:
        try:
            local_http("POST", "/local/quit", port=port)
        except Exception:
            pass
        try:
            p.wait(15)
        except subprocess.TimeoutExpired:
            p.kill()
        show(os.path.join(data, "logs", "ferry-log.txt"), "used-none ferry-log.txt")


def read_json(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def run_bat(folder, env):
    """CP228: the real Ferry.bat through cmd, with the CI switch --no-pause (no key press on a failure)."""
    bat = os.path.join(folder, "Ferry", "Ferry.bat")
    t0 = time.time()
    r = subprocess.run('cmd /d /s /c ""%s" --no-pause"' % bat, env=env, capture_output=True, text=True,
                       timeout=240, stdin=subprocess.DEVNULL, cwd=folder)
    print("ci_win_check: Ferry.bat in %r -> rc %s after %.1f s" % (folder, r.returncode, time.time() - t0))
    print(r.stdout[-3000:], r.stderr[-3000:])
    return r


def bumped_copy(src_parent, app, work):
    """A copy of the unzipped folder whose app folder and version.json say <ver + 1> (manual update, M248b)."""
    parts = app[4:].split(".")
    ver2 = ".".join(parts[:-1] + [str(int(parts[-1]) + 1)])
    dst_parent = os.path.join(work, "ci win newer (Test) Ünï")
    shutil.copytree(src_parent, dst_parent)
    os.rename(os.path.join(dst_parent, "Ferry", app), os.path.join(dst_parent, "Ferry", "app-" + ver2))
    with open(os.path.join(dst_parent, "Ferry", "app-" + ver2, "version.json"), "w", encoding="utf-8") as f:
        json.dump({"version": ver2}, f)
    return dst_parent, "app-" + ver2


def check_installed(dest, app, previous, step):
    data = os.path.join(dest, "data")
    cur = read_json(os.path.join(dest, "current.json"))
    if cur != {"app": app, "previous": previous, "pending": False}:
        fail("current.json after %s: %r" % (step, cur))
    marker = read_json(os.path.join(data, "start-ok.json"))
    if marker.get("version") != app[4:]:
        fail("start-ok.json after %s says %r" % (step, marker))
    st, body = local_http("GET", "/api/v1/info")
    if st != 200 or json.loads(body.decode("utf-8")).get("version") != app[4:]:
        fail("/api/v1/info after %s answered %s %r" % (step, st, body[:200]))
    with open(os.path.join(data, "launcher.log"), encoding="utf-8") as f:
        log = f.read()
    if "pc.setup step=%s result=ok app=%s" % (step, app) not in log:
        fail("launcher.log has no pc.setup step=%s result=ok app=%s" % (step, app))
    return log


def main(argv=None):
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")   # logs hold "·", "—" (Windows cp1252 console)
    except (AttributeError, ValueError):
        pass
    p = argparse.ArgumentParser()
    p.add_argument("zip")
    p.add_argument("--work", default=None)
    a = p.parse_args(argv)
    ws = os.environ.get("GITHUB_WORKSPACE")      # CP250: never under RUNNER_TEMP (Ferry.bat refuses temp folders)
    work = os.path.abspath(a.work or (os.path.join(ws, "ci-win-work") if ws else tempfile.mkdtemp(prefix="ferry-win-")))
    src_parent = os.path.join(work, "ci win (Test) Ünï")          # CP228: space, ( ) and non-ASCII in the path
    os.makedirs(src_parent, exist_ok=True)
    with zipfile.ZipFile(a.zip) as zf:
        zf.extractall(src_parent)
    root = os.path.join(src_parent, "Ferry")
    apps = [d for d in os.listdir(root) if d.startswith("app-")]
    if len(apps) != 1:
        fail("expected one app-* folder, found %s" % apps)
    app, ver = apps[0], apps[0][4:]
    runtime = os.path.join(root, "runtime")
    with open(os.path.join(runtime, package.EMBED_PTH), "rb") as f:
        if f.read().split() != [b"python314.zip", b"."]:
            fail("python314._pth is not python314.zip + .")
    if any("tcl" in n.lower() for n in os.listdir(runtime)):
        fail("Tcl/Tk in the runtime")
    la = os.path.join(work, "LocalAppData")
    dest = os.path.join(la, "Ferry")
    data = os.path.join(dest, "data")
    env = dict(os.environ, LOCALAPPDATA=la, FERRY_NO_WAIT="1")
    env.pop("FERRY_CI", None)
    print("ci_win_check: %s in %s, install into %s" % (app, root, dest))

    r = subprocess.run([os.path.join(runtime, "python.exe"), "-I", os.path.join(root, app, "ferry.py"), "--selftest"],
                       env=env, capture_output=True, text=True, timeout=180, stdin=subprocess.DEVNULL)
    print(r.stdout[-5000:], r.stderr[-3000:])
    check_selftest(r.stdout.splitlines())
    print("ci_win_check: selftest OK (rc %d)" % r.returncode)

    try:
        # 1. First run: install + good start through the launcher (M207, CP228).
        r = run_bat(src_parent, env)
        if r.returncode != 0:
            fail("Ferry.bat (first run) exited %s" % r.returncode)
        log = check_installed(dest, app, None, "install")
        if "pc.setup step=shortcuts result=ok" not in log:
            fail("shortcuts were not made: %s" % [ln for ln in log.splitlines() if "shortcuts" in ln])
        print("ci_win_check: install OK (%s)" % ver)
        # Window: the first-run setup (no ferry-config.json yet), its Done, then the status page (CP228).
        edge_window_check(work, "first-run", ("setup_inbox", "setup_outbox", "setup_address", "setup_old_text"))
        st, j = local_http_json("GET", "/local/status")
        if not j.get("first_run"):
            fail("a new install is not in first-run setup: %r" % j.get("first_run"))
        st, page = local_http("GET", "/local/")           # the page carries the per-run token, as in the window
        m = re.search(r'name="ferry-token" content="([0-9a-f]+)"', page.decode("utf-8", "replace"))
        if not m:
            fail("no token in /local/")
        st, j = local_http_json("POST", "/local/setup-done", {"start_with_windows": True}, m.group(1))
        if st != 200 or j["status"].get("first_run"):
            fail("/local/setup-done answered %s %r" % (st, j))
        check_run_key(dest)
        edge_window_check(work, "status", ("inbox_path", "outbox_path"))
        # 2. Again: "already installed", nothing changes (M248a).
        r = run_bat(src_parent, env)
        if r.returncode != 0 or "This Ferry is already installed (%s). Nothing to do." % ver not in r.stdout:
            fail("Ferry.bat (second run) rc %s: %r" % (r.returncode, r.stdout[-500:]))
        check_installed(dest, app, None, "install")
        print("ci_win_check: re-run OK (already installed)")
        # 3. A newer copy over the running Ferry: manual update, pending until its good start (M248b).
        new_parent, app2 = bumped_copy(src_parent, app, work)
        r = run_bat(new_parent, env)
        if r.returncode != 0:
            fail("Ferry.bat (newer copy) exited %s" % r.returncode)
        check_installed(dest, app2, app, "manual_update")
        if not os.path.isdir(os.path.join(dest, app)):
            fail("the previous version's folder is gone after the update")
        print("ci_win_check: manual update OK (%s -> %s, previous kept)" % (app, app2))
    finally:
        show(os.path.join(data, "launcher.log"), "launcher.log")
        try:
            st, _ = local_http("POST", "/local/quit")
            print("ci_win_check: /local/quit -> %s" % st)
        except Exception as e:
            print("ci_win_check: /local/quit failed: %r" % e)
        for _ in range(40):
            if not os.path.exists(os.path.join(data, "ferry.pid")):
                break
            time.sleep(0.25)
        show(os.path.join(data, "logs", "ferry-log.txt"), "ferry-log.txt")
        show(os.path.join(data, "logs", "console.txt"), "console.txt")
    if os.path.exists(os.path.join(data, "ferry.pid")):
        fail("Ferry did not stop within 10 s of /local/quit")
    used_none_state(work)
    ci_win_devices.check(work, print_png)            # 2.3 Ph40
    ci_win_drive.check(work, root, app, print_png)   # 2.3 Ph43
    print("ci_win_check: ALL OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
