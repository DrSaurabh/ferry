"""Ph21d (CP209, CP224–CP226, CP243, CP247; H175/H178/H179/H187): the 2.1.185 → 2.2 update job.

Host-driven, runs as the `after` step of the last suite class `HostUpdateStep` (phone and TV suites), after
`run_instrumented.sh` saved the screenshots/probe files and removed the debug app (debug and release keys differ):

  phone: install Ferry.apk 2.1.185 (from origin/snapshot/dist-2.1.185, pinned SHA-256, never `dist`), start it, walk
         its setup by `uiautomator dump` + taps (media and notifications allowed, battery and updates skipped, name
         Done), type PC-A's address in Settings, wait until Home names PC-A; then `adb install -r` this run's release
         Ferry.apk, start it and assert: install OK (same key, higher code), no FATAL in logcat, the first screen is
         not setup and is the Send tab, whose PC tab names PC-A (CP243, from Ph23), the 2.1 runtime grants are kept.
  tv:    reduced (CP226(4)): install 2.1.185, start, `install -r` the run's APK, start; no FATAL, TV home shows.

Usage: update_from_21.py --mode phone|tv --new-apk PATH --out DIR [--pc-addr 10.0.2.2:18765 --pc-name NAME]
Exit 0 = every assert held; each step is printed as `update_from_21: …` (lands in the suite's results).
Stdlib only; the pure parts (UI dump parsing, the walk's decisions, the grants diff) are unit-tested in
test_ci_scripts.py.
"""
import argparse
import hashlib
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

APK_21_REF = "origin/snapshot/dist-2.1.185"
APK_21_SHA256 = "117277e094ddd392ee12bb7974e9d104f94e9b8a750701a15aff5f3107a4d409"
APK_21_CODE = 20185
PKG = "app.ferry"

# 2.1.185 wording (strings.xml of 1b6c588) — the walk follows what that build shows.
T_MEDIA = "Photos and videos"
T_NOTIF = "Notifications"
T_STEP = re.compile(r"^Step \d+ of \d+$")
T_ALLOW = "Allow"
T_SKIP = "Skip"
T_NAME = "Almost done"
T_DONE = "Done"
T_HOME = "Send photos & videos"
T_SETTINGS = "Settings"
T_ADDRESS = "PC address (e.g. 192.168.1.5)"
T_SAVE = "Save"
# 2.2 wording (Ph23, N1): the bottom bar; the Send tab's title is "Send" too.
T22_TABS = ("Send", "PC", "TV", "More")
T22_SEND = "Send"
T22_PC = "PC"
SYSTEM_ALLOW_IDS = ("permission_allow_all_button", "permission_allow_button", "permission_allow_foreground_only_button")


def say(msg):
    print("update_from_21: " + msg, flush=True)


# ---------- pure parts (unit-tested) ----------
def parse_nodes(xml_text):
    """UI dump → list of dicts {text, desc, res, pkg, clickable, center:(x,y)}."""
    out = []
    try:
        root = ET.fromstring(xml_text)
    except ET.ParseError:
        return out
    for n in root.iter("node"):
        m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", n.get("bounds", ""))
        if not m:
            continue
        x1, y1, x2, y2 = (int(v) for v in m.groups())
        out.append({
            "text": n.get("text", "") or "", "desc": n.get("content-desc", "") or "",
            "res": n.get("resource-id", "") or "", "pkg": n.get("package", "") or "",
            "cls": n.get("class", "") or "", "clickable": n.get("clickable") == "true", "center": ((x1 + x2) // 2, (y1 + y2) // 2),
        })
    return out


def texts(nodes):
    return [n["text"] for n in nodes if n["text"]] + [n["desc"] for n in nodes if n["desc"]]


def find_text(nodes, text):
    for n in nodes:
        if n["text"] == text or n["desc"] == text:
            return n
    return None


def is_setup(nodes):
    """A 2.1 setup screen is showing ("Step n of m" or the name screen)."""
    return any(T_STEP.match(t) for t in texts(nodes)) or find_text(nodes, T_NAME) is not None


def decide(nodes):
    """One step of the 2.1 setup walk: ('tap', node, why) | ('back', None, why) | ('home', None, why) |
    ('wait', None, why)."""
    pkgs = {n["pkg"] for n in nodes}
    if any("permissioncontroller" in p for p in pkgs):
        for rid in SYSTEM_ALLOW_IDS:
            for n in nodes:
                if n["res"].endswith(":id/" + rid):
                    return "tap", n, "system dialog: " + rid
        return "wait", None, "system dialog without an allow button"
    if pkgs and PKG not in pkgs and any(p.startswith("com.android.settings") for p in pkgs):
        return "back", None, "a Settings page"
    if find_text(nodes, T_NAME) and find_text(nodes, T_DONE):
        return "tap", find_text(nodes, T_DONE), "name screen: Done"
    if any(T_STEP.match(t) for t in texts(nodes)):
        if (find_text(nodes, T_MEDIA) or find_text(nodes, T_NOTIF)) and find_text(nodes, T_ALLOW):
            return "tap", find_text(nodes, T_ALLOW), "setup step: Allow"
        if find_text(nodes, T_SKIP):
            return "tap", find_text(nodes, T_SKIP), "setup step: Skip"
        return "wait", None, "setup step without Skip"
    if find_text(nodes, T_HOME):
        return "home", None, "Home"
    return "wait", None, "unknown screen"


def granted(dumpsys_package):
    """`dumpsys package app.ferry` → set of runtime permissions with granted=true."""
    return set(re.findall(r"^\s*([\w.]+): granted=true", dumpsys_package, re.M))


def lost_grants(before, after):
    return sorted(set(before) - set(after))


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


# ---------- device ----------
def adb(*args, timeout=120):
    try:
        p = subprocess.run(("adb",) + args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
        return p.returncode, p.stdout.decode("utf-8", "replace").replace("\r", "")
    except subprocess.TimeoutExpired:
        return 124, "timeout"


def shell(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)[1]


def dump():
    for _ in range(3):
        shell("rm -f /sdcard/ferry-ui.xml")
        out = shell("uiautomator dump /sdcard/ferry-ui.xml", timeout=40)
        if "dumped to" in out:
            return parse_nodes(shell("cat /sdcard/ferry-ui.xml"))
        time.sleep(1)
    return []


def tap(node):
    x, y = node["center"]
    shell("input tap %d %d" % (x, y))


def launch():
    """Start Ferry's launcher (phone) or leanback launcher (TV) activity."""
    comp = ""
    for cat in ("android.intent.category.LEANBACK_LAUNCHER", "android.intent.category.LAUNCHER"):
        out = shell("cmd package resolve-activity --brief -c %s %s" % (cat, PKG))
        lines = [ln.strip() for ln in out.splitlines() if "/" in ln]
        if lines:
            comp = lines[-1]
            break
    out = shell("am start -W -n %s" % comp if comp else "monkey -p %s 1" % PKG)
    say("start %s: %s" % (comp or "monkey", " ".join(out.split())[:160]))


def fatal():
    out = adb("logcat", "-d", "-b", "crash", "-b", "main", timeout=60)[1]
    lines = [ln for ln in out.splitlines() if "FATAL EXCEPTION" in ln or ("AndroidRuntime" in ln and "Process: " + PKG in ln)]
    return lines


def wait_for(pred, secs, what):
    end = time.time() + secs
    nodes = []
    while time.time() < end:
        nodes = dump()
        if pred(nodes):
            return nodes
        time.sleep(1.5)
    say("%s: not seen in %d s; screen: %s" % (what, secs, texts(nodes)[:25]))
    return None


def screenshot(out, name):
    shell("screencap -p /sdcard/ferry-upd.png")
    adb("pull", "/sdcard/ferry-upd.png", os.path.join(out, "screenshots", "update", name + ".png"))


def get_apk21(dest):
    blob = subprocess.run(["git", "show", APK_21_REF + ":Ferry.apk"], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if blob.returncode != 0:
        raise SystemExit("update_from_21: FAIL cannot read %s:Ferry.apk (%s)" % (APK_21_REF, blob.stderr.decode().strip()))
    with open(dest, "wb") as f:
        f.write(blob.stdout)
    got = sha256_file(dest)
    if got != APK_21_SHA256:
        raise SystemExit("update_from_21: FAIL 2.1.185 APK sha256 %s != pinned %s" % (got, APK_21_SHA256))
    say("2.1.185 APK from %s, sha256 matches the pinned value (code %d)" % (APK_21_REF, APK_21_CODE))


def walk_setup(out):
    """Phone: 2.1 setup → Home. Returns True when Home showed."""
    for i in range(30):
        nodes = dump()
        kind, node, why = decide(nodes)
        say("walk %d: %s" % (i, why))
        if kind == "home":
            return True
        if kind == "tap":
            if is_setup(nodes):
                screenshot(out, "21-setup-%02d" % i)
            tap(node)
        elif kind == "back":
            shell("input keyevent BACK")
        time.sleep(2)
    return False


def set_address(addr):
    nodes = wait_for(lambda ns: find_text(ns, T_SETTINGS) is not None, 20, "Home's Settings button")
    if not nodes:
        return False
    tap(find_text(nodes, T_SETTINGS))
    nodes = wait_for(lambda ns: address_field(ns) is not None, 20, "Settings' address field")
    if not nodes:
        return False
    tap(address_field(nodes))
    time.sleep(1)
    shell("input text %s" % addr)
    time.sleep(1)
    shell("input keyevent ENTER")  # imeAction Done = saveAddress
    time.sleep(1)
    nodes = dump()
    if find_text(nodes, T_SAVE):
        tap(find_text(nodes, T_SAVE))
    time.sleep(2)
    shell("input keyevent BACK")
    time.sleep(2)
    if not find_text(dump(), T_HOME):
        shell("input keyevent BACK")
    say("address %s typed in Settings and saved" % addr)
    return True


def address_field(nodes):
    """Settings' PC address field: the EditText that carries (or sits under) the label, else the first EditText."""
    edits = [n for n in nodes if n["cls"].endswith("EditText") and n["pkg"] == PKG]
    for n in edits:
        if T_ADDRESS in (n["text"], n["desc"]):
            return n
    return edits[0] if edits else find_text(nodes, T_ADDRESS)


def install_trace():
    """After a failed install: the package manager's and installer's last logcat lines (diagnosis only)."""
    say("  df /data: %s" % " ".join(shell("df /data").split()[-6:]))
    out = adb("logcat", "-d", "-t", "400", timeout=60)[1]
    for ln in [ln for ln in out.splitlines() if re.search(r"PackageManager|PackageInstaller|[Vv]erif|INSTALL_", ln)][-40:]:
        say("  logcat: " + ln[:220])


def is_send_tab(nodes):
    """2.2 (Ph23, CP243): the bottom bar shows, and the Send tab is current (its title "Send" + the bar's label)."""
    return all(find_text(nodes, t) for t in T22_TABS) and sum(1 for n in nodes if n["text"] == T22_SEND) >= 2


def names_pc(nodes, name):
    return any(name in t for t in texts(nodes))


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", choices=("phone", "tv"), required=True)
    ap.add_argument("--new-apk", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--pc-addr", default="10.0.2.2:18765")
    ap.add_argument("--pc-name", default="")
    a = ap.parse_args(argv)
    os.makedirs(os.path.join(a.out, "screenshots", "update"), exist_ok=True)
    apk21 = os.path.join(a.out, "Ferry-2.1.185.apk")
    get_apk21(apk21)
    ok = True

    def check(cond, what):
        nonlocal ok
        say(("OK " if cond else "FAIL ") + what)
        ok = ok and bool(cond)

    adb("uninstall", PKG)
    # B238: the TV image's package verifier held the first release-key install past 300 s (run 47712486682);
    # an ADB install needs no verification here.
    for key in ("verifier_verify_adb_installs", "package_verifier_enable"):
        shell("settings put global %s 0" % key)
    say("verifier settings: %s" % " ".join(shell("settings get global %s" % k).strip()
                                           for k in ("verifier_verify_adb_installs", "package_verifier_enable")))
    adb("logcat", "-c")
    code, out = adb("install", apk21, timeout=240)
    if code == 124:  # B238: one more try without streaming (diagnosis lines first)
        install_trace()
        adb("uninstall", PKG)
        code, out = adb("install", "--no-streaming", apk21, timeout=240)
    check(code == 0 and "Success" in out, "install 2.1.185 (%s)" % out.strip().splitlines()[-1:])
    if not ok:
        install_trace()
        return 1
    shell("settings put global hide_error_dialogs 1")
    adb("logcat", "-c")
    launch()
    time.sleep(5)
    walked = named21 = False
    if a.mode == "phone":
        walked = walk_setup(a.out)
        check(walked, "2.1 setup walked to Home")
        if walked and a.pc_name:
            if set_address(a.pc_addr):
                named21 = wait_for(lambda ns: names_pc(ns, a.pc_name) and find_text(ns, T_HOME) is not None, 45,
                                   "2.1 Home naming PC-A") is not None
            check(named21, "2.1 Home names PC-A (%s)" % a.pc_name)
        screenshot(a.out, "21-home")
    else:
        time.sleep(5)
        nodes = dump()
        check(PKG in {n["pkg"] for n in nodes}, "2.1 TV home shows (%s)" % texts(nodes)[:8])
        screenshot(a.out, "21-tv-home")
    check(not fatal(), "no FATAL in 2.1 logcat")
    before = granted(shell("dumpsys package %s" % PKG))
    say("2.1 grants: %s" % sorted(before))
    shell("input keyevent HOME")

    adb("logcat", "-c")
    code, out = adb("install", "-r", a.new_apk, timeout=240)
    check(code == 0 and "Success" in out, "install -r this run's release APK over 2.1.185 (%s)" % out.strip().splitlines()[-1:])
    if code != 0 or "Success" not in out:
        install_trace()
    ver = re.search(r"versionName=(\S+)", shell("dumpsys package %s" % PKG))
    say("installed now: %s" % (ver.group(1) if ver else "?"))
    after = granted(shell("dumpsys package %s" % PKG))
    check(not lost_grants(before, after), "2.1 grants kept (lost: %s)" % lost_grants(before, after))
    launch()
    time.sleep(6)
    if a.mode == "phone":
        nodes = wait_for(lambda ns: is_send_tab(ns) or is_setup(ns), 30, "first screen after the update")
        nodes = nodes or []
        check(not is_setup(nodes), "after the update the setup screen is not shown")
        # CP243: from Ph23 the first screen is the Send tab (Ph21d–Ph22b: the 2.1 Home) and the PC tab names PC-A.
        check(is_send_tab(nodes), "first screen after the update is the Send tab (%s)" % texts(nodes)[:10])
        screenshot(a.out, "22-send")
        if named21:
            pc = find_text(nodes, T22_PC)
            if pc is not None:
                tap(pc)
            check(wait_for(lambda ns: names_pc(ns, a.pc_name), 45, "PC tab naming PC-A after the update") is not None,
                  "after the update the PC tab names PC-A (%s)" % a.pc_name)
            screenshot(a.out, "22-pc")
    else:
        nodes = dump()
        check(PKG in {n["pkg"] for n in nodes}, "TV home shows after the update (%s)" % texts(nodes)[:8])
        screenshot(a.out, "22-tv-home")
    crash = fatal()
    check(not crash, "no FATAL after the update %s" % crash[:3])
    say("PASS" if ok else "FAIL")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
