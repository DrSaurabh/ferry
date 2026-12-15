#!/usr/bin/env python3
"""Windows check of the 2.2 PC zip (plan CP211/CP244, design §9.4, M208, M222). Runs on windows-latest in the pc.yml
Windows 3.13 cell (zip from `package.py --no-apk --layout v22`) and in android.yml `package-win` (the real v22 zip).

    python pc/tools/ci_win_check.py Ferry-<ver>-v22.zip [--work DIR]

Ph26b part: unzip into <work>\\Ferry (LOCALAPPDATA=<work>, as an install would be), write current.json like the
install step (pending), run `runtime\\python.exe -I app-<ver>\\ferry.py --selftest` (imports + HTTPS must pass),
then start `runtime\\pythonw.exe -I launcher.pyw --background`, check the marker, current.json, launcher.log and
/api/v1/info, and quit it again through /local/quit (≈ 10 s). Ph26c adds the real Ferry.bat install and the window
checks (CP228). Exit code 0 = all good; every step prints what it saw.
"""
import argparse
import http.client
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


def main(argv=None):
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")   # logs hold "·", "—" (Windows cp1252 console)
    except (AttributeError, ValueError):
        pass
    p = argparse.ArgumentParser()
    p.add_argument("zip")
    p.add_argument("--work", default=None)
    a = p.parse_args(argv)
    work = os.path.abspath(a.work or tempfile.mkdtemp(prefix="ferry-win-"))
    with zipfile.ZipFile(a.zip) as zf:
        zf.extractall(work)
    root = os.path.join(work, "Ferry")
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
    with open(os.path.join(root, "current.json"), "w", encoding="utf-8") as f:   # what Ph26c's install step writes
        json.dump({"app": app, "previous": None, "pending": True}, f)
    data = os.path.join(root, "data")
    os.makedirs(data, exist_ok=True)
    env = dict(os.environ, LOCALAPPDATA=work, FERRY_NO_WAIT="1")
    env.pop("FERRY_CI", None)
    print("ci_win_check: %s in %s" % (app, root))

    r = subprocess.run([os.path.join(runtime, "python.exe"), "-I", os.path.join(root, app, "ferry.py"), "--selftest"],
                       env=env, capture_output=True, text=True, timeout=180, stdin=subprocess.DEVNULL)
    print(r.stdout[-5000:], r.stderr[-3000:])
    check_selftest(r.stdout.splitlines())
    print("ci_win_check: selftest OK (rc %d)" % r.returncode)

    t0 = time.time()
    r = subprocess.run([os.path.join(runtime, "pythonw.exe"), "-I", os.path.join(root, "launcher.pyw"), "--background"],
                       env=env, timeout=90, cwd=work)
    took = time.time() - t0
    show(os.path.join(data, "launcher.log"), "launcher.log")
    try:
        if r.returncode != 0:
            fail("launcher exited %s after %.1f s" % (r.returncode, took))
        with open(os.path.join(data, "start-ok.json"), encoding="utf-8") as f:
            marker = json.load(f)
        if marker.get("version") != ver:
            fail("start-ok.json says %r, expected %s" % (marker, ver))
        with open(os.path.join(root, "current.json"), encoding="utf-8") as f:
            cur = json.load(f)
        if cur != {"app": app, "previous": None, "pending": False}:
            fail("current.json after the good start: %r" % cur)
        st, body = local_http("GET", "/api/v1/info")
        if st != 200 or json.loads(body.decode("utf-8")).get("version") != ver:
            fail("/api/v1/info answered %s %r" % (st, body[:200]))
        print("ci_win_check: launcher OK in %.1f s (marker %s, /api/v1/info %s)" % (took, marker["version"], ver))
        time.sleep(max(0.0, 10.0 - took))        # CP211: a 10 s start/stop
    finally:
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
    print("ci_win_check: ALL OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
