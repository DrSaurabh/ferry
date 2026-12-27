"""Ph37 (plan 2.3 CP314; before: Ph21d's 2.1.185 job): the 2.2.371 → 2.3 update job, phone and TV.

Host-driven, runs as the `after` step of the last suite class `HostUpdateStep` (phone and TV suites), after
`run_instrumented.sh` saved the screenshots/probe files and removed the debug app (debug and release keys differ).
2.2.371 is a release build (no `run-as`), so everything is judged by what is on the screen, by the TV's own state
answer (`GET /api/v1/state`) and by what PC-N, a Ferry PC of its own with a generated test drive "T", received and logged.

  phone: install Ferry.apk 2.2.371 (origin/snapshot/dist-2.2.371, pinned SHA-256, never `dist`); walk its setup (media
         and notifications allowed, battery and updates skipped), give the phone a name, type PC-N's address, choose
         the send folder T: › Update folder, save a PC file to the phone, send a photo. `adb install -r` this run's
         release Ferry.apk. Then: no setup screen, the Send tab, PC-N and the folder on the chip without touching
         anything, the PC tab names PC-N, the saved file is the same, Settings has the name, and a second photo lands
         in the SAME folder with the phone's own name in PC-N's log. Grants kept, no FATAL.
         Ph49a (rule 0): just before the update PC-N is stopped and three more photos are sent; 2.2.371 writes them into its
         queue and waits. After the update PC-N is started again and Ferry opened, nothing else is touched: the three photos
         are in the chosen folder, once each.
  tv:    install 2.2.371, give it PC-N's address, open a video and a book (both left in the middle), receive a copied
         file. Update. Then: home with PC-N, the Continue row has both and From phones has the file; OK opens the video
         and the book at their places and the file. No FATAL.

Usage: update_from_22.py --mode phone|tv --new-apk PATH --out DIR --pc-addr 10.0.2.2:18774 --pc-name NAME
                         --pc-dir DIR (PC-N: inbox, data) --pc-tree DIR (its drive T)
                         --pc-pid PID (PC-N's process; phone: it is stopped and started again)
Exit 0 = every assert held; each step is printed as `update_from_22: …` (lands in the suite's results).
Stdlib only; the pure parts (UI dump parsing, the walk's decisions, card texts, the PC log) are unit-tested in
test_ci_scripts.py.
"""
import argparse
import hashlib
import http.server
import json
import os
import re
import signal
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

APK_22_REF = "origin/snapshot/dist-2.2.371"
APK_22_SHA256 = "69e6dd45a62a39544260cb65a4baac0aec4b8997f0b84da10b7aa4e047d56254"
APK_22_CODE = 20371
APK_22_NAME = "2.2.371"
PKG = "app.ferry"

# 2.2.371 wording (strings.xml of 8f72b1c): the walk follows what that build shows.
T_MEDIA = "Photos and videos"
T_NOTIF = "Notifications"
T_STEP = re.compile(r"^Step \d+ of \d+$")
T_ALLOW = "Allow"
T_SKIP = "Skip"
T_NAME = "Almost done"
T_CHANGE = "Change"
T_DONE = "Done"
T_SETTINGS = "Settings"
T_ADDRESS = "PC address (e.g. 192.168.1.5)"
T_SAVE = "Save"
T_DRIVE = "Test disk (T:)"
T_SEND_HERE = "Send here"
T_SAVE_TO_PHONE = "Save to phone"
T_DOWNLOADS = "Show your Downloads on your other devices"  # 2.3 Ph48: asked once on an updated phone
T_CARRIES_ON = "Ferry carries on by itself."  # after "Waiting for <PC>… "; 2.2 says "your PC" when it has lost it already
T_SAVED_AS = "Saved on the phone as "
T_TV_CONTINUE = "Continue"
T_TV_PHONES = "From other devices"       # 2.3 Ph53; "From phones" in 2.2
T_SEND, T_PC, T_TV, T_MORE = "Send", "PC", "TV", "More"
T_DEVICES = "Devices"                       # 2.3 Ph51: what the tab "PC" of 2.2 is called after the update
SYSTEM_ALLOW_IDS = ("permission_allow_all_button", "permission_allow_button", "permission_allow_foreground_only_button")

# What the walk uses (make_fixtures.py update-tree makes the PC side).
PHONE_NAME = "Update-Phone-22"
FOLDER = "Update folder"
PC_FILE = ("Documents", "Update notes.txt")
FILM = ("Films", "Update film.mp4")
BOOK = ("Books", "Update book.epub")
COPY_NAME = "Update copy.pdf"
PHOTOS = (("UPD_ONE.jpg", "photo4.jpg"), ("UPD_TWO.jpg", "photo5.jpg"))
WAITING = (("UPD_WAIT1.jpg", "photo1.jpg"), ("UPD_WAIT2.jpg", "photo2.jpg"), ("UPD_WAIT3.jpg", "photo3.jpg"))
FILM_AT_MS = 50_000
HERE = os.path.dirname(os.path.abspath(__file__))


def say(msg):
    print("update_from_22: " + msg, flush=True)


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
            "cls": n.get("class", "") or "", "clickable": n.get("clickable") == "true",
            "focused": n.get("focused") == "true", "box": (x1, y1, x2, y2), "center": ((x1 + x2) // 2, (y1 + y2) // 2),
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
    """A setup screen is showing ("Step n of m" or the name screen)."""
    return any(T_STEP.match(t) for t in texts(nodes)) or find_text(nodes, T_NAME) is not None


def decide(nodes):
    """One step of the setup walk: ('tap', node, why) | ('back', None, why) | ('name', None, why) |
    ('home', None, why) | ('wait', None, why)."""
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
        return "name", None, "name screen"
    if any(T_STEP.match(t) for t in texts(nodes)):
        if (find_text(nodes, T_MEDIA) or find_text(nodes, T_NOTIF)) and find_text(nodes, T_ALLOW):
            return "tap", find_text(nodes, T_ALLOW), "setup step: Allow"
        if find_text(nodes, T_SKIP):
            return "tap", find_text(nodes, T_SKIP), "setup step: Skip"
        return "wait", None, "setup step without Skip"
    if is_send_tab(nodes):
        return "home", None, "Send tab"
    return "wait", None, "unknown screen"


def lowest(nodes, text):
    """The lowest node with that text: a tab's label sits under the title of the same name."""
    hits = [n for n in nodes if n["text"] == text]
    return max(hits, key=lambda n: n["center"][1]) if hits else None


def tab(nodes, label):
    """The tab [label] of the bottom bar; T_PC also finds it under its name of 2.3."""
    return lowest(nodes, label) or (lowest(nodes, T_DEVICES) if label == T_PC else None)


def bar_shows(nodes):
    return all(tab(nodes, t) for t in (T_SEND, T_PC, T_TV, T_MORE))


def is_send_tab(nodes):
    """The bottom bar shows, and the Send tab is current (its title "Send" + the bar's label)."""
    return bar_shows(nodes) and sum(1 for n in nodes if n["text"] == T_SEND) >= 2


def names_pc(nodes, name):
    return any(name in t for t in texts(nodes))


def chip_text(pc_name, folder=FOLDER):
    return "To: %s › %s ▾" % (pc_name, folder)


def address_field(nodes):
    """Settings' PC address field: the EditText that carries (or sits under) the label, else the first EditText."""
    edits = [n for n in nodes if n["cls"].endswith("EditText") and n["pkg"] == PKG]
    for n in edits:
        if T_ADDRESS in (n["text"], n["desc"]):
            return n
    return edits[0] if edits else find_text(nodes, T_ADDRESS)


def uploads(log_text, name):
    """PC log lines of uploads of [name]: [(who, outcome)] (tab-separated request log)."""
    out = []
    for line in log_text.splitlines():
        f = line.split("\t")
        if len(f) >= 10 and f[3] == "POST" and f[4].startswith("/api/v1/upload") and f[9].endswith(" " + name):
            out.append((line, f[9].split(" ", 1)[0]))
    return out


def clock_ms(text):
    """"0:52 of 2:00" -> 52000; None if it isn't a Continue card's line."""
    m = re.match(r"^(?:(\d+):)?(\d+):(\d\d) of ", text)
    return ((int(m.group(1) or 0) * 60 + int(m.group(2))) * 60 + int(m.group(3))) * 1000 if m else None


def percent_read(text):
    m = re.match(r"^(\d+) ?% read$", text)
    return int(m.group(1)) if m else None


def same_book_place(old, st):
    """[old] = 2.2's (page, percent), its page being the chapter; [st] = the state of 2.3: same chapter, same percent, real pages."""
    page = st.get("page") or {}
    return ({"n": st.get("index", -1) + 1, "of": st.get("count")}, (st.get("book") or {}).get("percent")) == old and 1 <= page.get("n", 0) <= page.get("of", 0)


def key_towards(nodes, name):
    """The D-pad key that brings the focus nearer to the card [name]; "ok" when it has the focus."""
    at, foc = find_text(nodes, name), [n for n in nodes if n["focused"]]
    if at is None or not foc:
        return "down"
    x, y = at["center"]
    x1, y1, x2, y2 = min(foc, key=lambda n: (n["box"][2] - n["box"][0]) * (n["box"][3] - n["box"][1]))["box"]
    if y > y2:
        return "down"
    if y < y1:
        return "up"
    return "right" if x > x2 else "left" if x < x1 else "ok"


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
    shell("screencap -p /data/local/tmp/ferry-upd.png")
    adb("pull", "/data/local/tmp/ferry-upd.png", os.path.join(out, "screenshots", "update", name + ".png"))


def get_apk22(dest):
    blob = subprocess.run(["git", "show", APK_22_REF + ":Ferry.apk"], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if blob.returncode != 0:
        raise SystemExit("update_from_22: FAIL cannot read %s:Ferry.apk (%s)" % (APK_22_REF, blob.stderr.decode().strip()))
    with open(dest, "wb") as f:
        f.write(blob.stdout)
    got = sha256_file(dest)
    if got != APK_22_SHA256:
        raise SystemExit("update_from_22: FAIL 2.2.371 APK sha256 %s != pinned %s" % (got, APK_22_SHA256))
    say("2.2.371 APK from %s, sha256 matches the pinned value (code %d)" % (APK_22_REF, APK_22_CODE))


def install_trace():
    """After a failed install: the package manager's and installer's last logcat lines (diagnosis only)."""
    say("  df /data: %s" % " ".join(shell("df /data").split()[-6:]))
    out = adb("logcat", "-d", "-t", "400", timeout=60)[1]
    for ln in [ln for ln in out.splitlines() if re.search(r"PackageManager|PackageInstaller|[Vv]erif|INSTALL_", ln)][-40:]:
        say("  logcat: " + ln[:220])


def tap_until(find, done, what, tries=5, wait=10, hold=False):
    """Taps the node that [find](nodes) gives until [done](nodes): the nodes then, or None (said, with the screen)."""
    nodes = []
    for _ in range(tries):
        nodes = dump()
        if done(nodes):
            return nodes
        n = find(nodes)
        if n is None:
            time.sleep(2)
            continue
        if hold:
            shell("input swipe %d %d %d %d 900" % (n["center"] * 2))
        else:
            tap(n)
        end = time.time() + wait
        while time.time() < end:
            nodes = dump()
            if done(nodes):
                return nodes
            time.sleep(1)
    say("%s: no effect; screen: %s" % (what, texts(nodes)[:30]))
    return None


def by(text):
    return lambda ns: find_text(ns, text)


def has(text):
    return lambda ns: find_text(ns, text) is not None


class Judge:
    def __init__(self):
        self.ok = True

    def __call__(self, cond, what):
        say(("OK " if cond else "FAIL ") + what)
        self.ok = self.ok and bool(cond)
        return bool(cond)


class PcControl:
    """PC-N by its process: stopped, and started again exactly as the suite had started it (same folders, port and id)."""
    def __init__(self, pid, out):
        self.pid, self.proc, self.out = pid, None, out
        with open("/proc/%d/cmdline" % pid, "rb") as fh:
            self.cmd = [os.fsdecode(p) for p in fh.read().split(b"\0")[:-1]]
        self.cwd = os.readlink("/proc/%d/cwd" % pid)

    def stop(self, addr):
        os.kill(self.pid, signal.SIGTERM)
        end = time.time() + 20
        while time.time() < end:
            if not answers(addr):
                say("PC-N stopped")
                return True
            time.sleep(0.5)
        return False

    def start(self, addr):
        with open(os.path.join(self.out, "console-N.txt"), "ab") as log:
            self.proc = subprocess.Popen(self.cmd, cwd=self.cwd, env=dict(os.environ, FERRY_CI="1"), stdout=log, stderr=log)
        end = time.time() + 30
        while time.time() < end:
            if answers(addr):
                say("PC-N started again")
                return True
            time.sleep(0.5)
        return False

    def close(self):
        if self.proc is not None:
            self.proc.terminate()


def answers(addr):
    return "name" in http_json("http://127.0.0.1:%s/api/v1/info" % addr.rsplit(":", 1)[1], timeout=2)


# ---------- phone ----------
def walk_setup(out):
    """2.2.371's setup → the Send tab, with a name of our own. Returns True when the Send tab showed."""
    for i in range(30):
        nodes = dump()
        kind, node, why = decide(nodes)
        say("walk %d: %s" % (i, why))
        if kind == "home":
            return True
        if kind == "tap":
            if is_setup(nodes):
                screenshot(out, "old-setup-%02d" % i)
            tap(node)
        elif kind == "name":
            type_name(out)
        elif kind == "back":
            shell("input keyevent BACK")
        time.sleep(2)
    return False


def type_name(out):
    """Name screen: Change → the field, emptied, PHONE_NAME, Enter (= the keyboard's Done, which saves and goes on)."""
    def edit(ns):
        return next((n for n in ns if n["cls"].endswith("EditText") and n["pkg"] == PKG), None)
    nodes = tap_until(by(T_CHANGE), lambda ns: edit(ns) is not None, "Change (the name)")
    if nodes is None:
        return
    tap(edit(nodes))
    time.sleep(1)
    shell("input keyevent KEYCODE_MOVE_END")
    shell("input keyevent " + " ".join(["67"] * 45))
    shell("input text " + PHONE_NAME)
    time.sleep(1)
    screenshot(out, "old-setup-name")
    say("name field: %r" % (edit(dump()) or {}).get("text"))
    shell("input keyevent ENTER")
    time.sleep(2)
    nodes = dump()
    if find_text(nodes, T_NAME) and find_text(nodes, T_DONE):
        tap(find_text(nodes, T_DONE))


def close_keyboard():
    """The bottom bar is in the dump also when the keyboard covers it: a tap would land on a key."""
    for _ in range(3):
        if "mInputShown=true" not in shell("dumpsys input_method"):
            return
        shell("input keyevent BACK")
        time.sleep(1.5)


def go_tab(label):
    """Closes the keyboard and pushed screens until the bottom bar shows, then taps the tab."""
    close_keyboard()
    for _ in range(6):
        nodes = dump()
        if bar_shows(nodes):
            tap(tab(nodes, label))
            time.sleep(1.5)
            return True
        shell("input keyevent BACK")
        time.sleep(1.5)
    say("tab %s: no bottom bar; screen: %s" % (label, texts(dump())[:25]))
    return False


def open_settings():
    return go_tab(T_MORE) and tap_until(by(T_SETTINGS), lambda ns: find_text(ns, T_MORE) is None or address_field(ns) is not None,
                                        "More › Settings")


def set_address(addr):
    if not open_settings():
        return False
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
    say("address %s typed in Settings and saved" % addr)
    return go_tab(T_SEND)


def choose_folder(pc_name):
    """Send tab: the chip → T: → Update folder → Send here."""
    inbox = chip_text(pc_name, "Ferry inbox")
    if not wait_for(has(inbox), 45, "the chip on the Ferry inbox"):
        return False
    return bool(tap_until(by(inbox), has(T_DRIVE), "the chip")
                and tap_until(by(T_DRIVE), has(FOLDER), "drive T")
                and tap_until(by(FOLDER), lambda ns: find_text(ns, T_DRIVE) is None and has("No folders in here. You can send here or make a new folder.")(ns), FOLDER)
                and tap_until(lambda ns: lowest(ns, T_SEND_HERE), has(chip_text(pc_name)), "Send here"))


def device_sha(path):
    out = shell("sha256sum '%s'" % path).split()
    return out[0] if out and re.match(r"^[0-9a-f]{64}$", out[0]) else None


def save_pc_file():
    """PC tab: T: → Documents → the file → Save to phone; the name it was saved under, or None."""
    if not go_tab(T_PC):
        return None
    folder, name = PC_FILE
    if not (tap_until(by(T_DRIVE), has(folder), "PC tab, drive T") and tap_until(by(folder), has(name), folder)
            and tap_until(by(name), has(T_SAVE_TO_PHONE), name)):
        return None
    done = tap_until(by(T_SAVE_TO_PHONE), lambda ns: any(t.startswith(T_SAVED_AS) for t in texts(ns)), T_SAVE_TO_PHONE, wait=30)
    return next((t[len(T_SAVED_AS):] for t in texts(done) if t.startswith(T_SAVED_AS)), None) if done else None


def push_photo(name, fixture):
    """A shell-owned photo dated now, so it is the first one on the Send tab."""
    path = "/sdcard/DCIM/Camera/" + name
    shell("mkdir -p /sdcard/DCIM/Camera")
    adb("push", os.path.join(HERE, "fixtures", fixture), path)
    shell("touch " + path)
    shell("content call --uri content://media --method scan_volume --arg external_primary")
    return path


def send_photo(name):
    """Send tab: hold the photo, Send 1."""
    return bool(go_tab(T_SEND) and tap_until(by(name), has("Send 1"), "the photo " + name, hold=True)
                and tap_until(by("Send 1"), lambda ns: find_text(ns, "Send 1") is None, "Send 1"))


def arrived(a, name, fixture, secs=60):
    """The photo is in PC-N's folder, byte for byte, and nowhere else on that PC."""
    path, want = os.path.join(a.pc_tree, FOLDER, name), sha256_file(os.path.join(HERE, "fixtures", fixture))
    end = time.time() + secs
    while time.time() < end and not os.path.isfile(path):
        time.sleep(1)
    here = os.path.isfile(path) and sha256_file(path) == want
    places = [os.path.join(d, f) for top in (a.pc_tree, os.path.join(a.pc_dir, "inbox")) for d, _s, fs in os.walk(top) for f in fs if f == name]
    say("%s: %s" % (name, places or "nowhere on PC-N"))
    return here and places == [path]


def pc_log(a):
    try:
        with open(os.path.join(a.pc_dir, "data", "logs", "ferry-log.txt"), encoding="utf-8", errors="replace") as f:
            return f.read()
    except OSError:
        return ""


def named_in_log(a, name):
    time.sleep(2)  # the PC writes its log on a background thread
    hits = uploads(pc_log(a), name)
    say("PC-N's log: %s" % [ln.replace("\t", " | ")[:200] for ln, _o in hits])
    return any(PHONE_NAME in ln and o == "saved" for ln, o in hits)


def phone_before(a, check):
    shell("rm -f '/sdcard/Download/Ferry/%s'*" % PC_FILE[1].split(".")[0])
    push_photo(*PHOTOS[0])
    launch()
    time.sleep(5)
    if not check(walk_setup(a.out), "old: setup walked to the Send tab"):
        return None
    check(set_address(a.pc_addr) and wait_for(lambda ns: names_pc(ns, a.pc_name), 45, "the Send tab naming PC-N"),
          "old: the Send tab names PC-N (%s)" % a.pc_name)
    check(choose_folder(a.pc_name), "old: send folder chosen (%s)" % chip_text(a.pc_name))
    screenshot(a.out, "old-send")
    check(send_photo(PHOTOS[0][0]) and arrived(a, *PHOTOS[0]), "old: a photo lands in %s" % FOLDER)
    check(named_in_log(a, PHOTOS[0][0]), "old: PC-N's log has it from %s" % PHONE_NAME)
    screenshot(a.out, "old-sent")
    saved = save_pc_file()
    path = "/sdcard/Download/Ferry/%s" % saved
    sha = device_sha(path) if saved else None
    check(sha is not None and sha == sha256_file(os.path.join(a.pc_tree, *PC_FILE)), "old: %s saved on the phone as %s" % (PC_FILE[1], saved))
    screenshot(a.out, "old-pc")
    push_photo(*PHOTOS[1])  # for the new Ferry: the grid reads the photos when it starts
    check(send_to_a_pc_that_is_off(a), "old: three photos wait for PC-N, which is off")
    screenshot(a.out, "old-waiting")
    return path, sha


def send_to_a_pc_that_is_off(a):
    """Chosen while PC-N is there (chip and folder as always), sent after it was stopped: 2.2.371 writes its queue and waits."""
    for w in WAITING:
        push_photo(*w)
    shell("am force-stop %s" % PKG)  # the grid reads the photos when it starts
    time.sleep(1)
    launch()
    names = [n for n, _f in WAITING]
    ok = (wait_for(has(chip_text(a.pc_name)), 45, "the chip before the waiting send")
          and tap_until(by(names[0]), has("Send 1"), names[0], hold=True)
          and tap_until(by(names[1]), has("Send 2"), names[1])
          and tap_until(by(names[2]), has("Send 3"), names[2]))
    if not ok or not a.pc.stop(a.pc_addr):
        return False
    return bool(tap_until(by("Send 3"), lambda ns: find_text(ns, "Send 3") is None, "Send 3")
                and wait_for(lambda ns: any(t.startswith("Waiting for ") and t.endswith(T_CARRIES_ON) for t in texts(ns)), 60, "the send waiting")
                and not any(uploads(pc_log(a), n) for n in names))


def phone_after(a, check, kept):
    nodes = wait_for(lambda ns: is_send_tab(ns) or is_setup(ns), 30, "first screen after the update") or []
    check(not is_setup(nodes), "after the update the setup screen is not shown")
    check(is_send_tab(nodes), "first screen after the update is the Send tab (%s)" % texts(nodes)[:10])
    check(lowest(nodes, T_DEVICES) is not None and lowest(nodes, T_PC) is None, "the tab PC is called Devices now")
    check(wait_for(has(chip_text(a.pc_name)), 45, "the chip after the update") is not None,
          "after the update the chip still says %s" % chip_text(a.pc_name))
    screenshot(a.out, "new-send")
    here = [arrived(a, *w, secs=90) for w in WAITING]
    screenshot(a.out, "new-waiting-sent")
    time.sleep(2)  # the PC writes its log on a background thread
    outcomes = [[o for _ln, o in uploads(pc_log(a), n)] for n, _f in WAITING]
    check(all(here) and outcomes == [["saved"]] * 3,
          "the three photos that 2.2.371 left waiting are in the chosen folder, once each (%s, %s)" % (here, outcomes))
    path, sha = kept
    check(sha is not None and device_sha(path) == sha, "the file saved before the update is still there, the same")
    check(send_photo(PHOTOS[1][0]) and arrived(a, *PHOTOS[1]), "after the update a photo lands in the same folder")
    check(named_in_log(a, PHOTOS[1][0]), "after the update PC-N's log still has the phone as %s" % PHONE_NAME)
    screenshot(a.out, "new-sent")
    # 2.3 Ph48 (design 3.4): the setup isn't shown again, but the first visit to this tab asks about Downloads, once
    asked = go_tab(T_PC) and wait_for(has(T_DOWNLOADS), 20, "the question about Downloads")
    screenshot(a.out, "new-downloads-step")
    check(asked and tap_until(by(T_SKIP), lambda ns: find_text(ns, T_DOWNLOADS) is None, "Skip") is not None,
          "after the update the PC tab asks about Downloads, Skip closes it")
    check(go_tab(T_SEND) and go_tab(T_PC) and wait_for(lambda ns: names_pc(ns, a.pc_name), 45, "PC tab naming PC-N") is not None,
          "after the update the PC tab names PC-N (%s)" % a.pc_name)
    check(find_text(dump(), T_DOWNLOADS) is None, "the question about Downloads comes only once")
    screenshot(a.out, "new-pc")


# ---------- TV ----------
TV_PORT, COPY_PORT = 18877, 18878
TV = "http://127.0.0.1:%d/api/v1" % TV_PORT


def http_json(url, body=None, timeout=8):
    req = urllib.request.Request(url, None if body is None else json.dumps(body).encode(), {"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        return {"http": e.code, "body": e.read().decode("utf-8", "replace")[:200]}
    except (OSError, ValueError) as e:
        return {"error": repr(e)}


def tv_state():
    return http_json(TV + "/state")


def tv_do(action, **kw):
    r = http_json(TV + "/control", dict(kw, action=action, id=1))
    if not r.get("ok"):
        say("TV %s %s: %s" % (action, kw.get("key", ""), r))
    return bool(r.get("ok"))


def tv_key(key):
    return tv_do("key", key=key)


def tv_wait(pred, secs, what):
    end, st = time.time() + secs, {}
    while time.time() < end:
        st = tv_state()
        if pred(st):
            return st
        time.sleep(1)
    say("%s: not seen in %d s; state: %s" % (what, secs, {k: v for k, v in st.items() if k not in ("caps", "accepts")}))
    return None


def on(screen):
    return lambda st: st.get("screen") == screen


def tv_home():
    tv_key("home")
    return tv_wait(on("home"), 20, "TV home")


def pc_item(a, folder, name):
    """A file of PC-N's drive T as the phone's PC tab hands it to the TV (name, size, date: the resume key)."""
    host = "http://127.0.0.1:%s" % a.pc_addr.rsplit(":", 1)[1]
    q = urllib.parse.urlencode([("root", "T"), ("p", folder)])
    e = next((e for e in http_json(host + "/api/v1/fs/list?" + q).get("entries", []) if e["name"] == name), None)
    if e is None:
        say("PC-N has no %s/%s" % (folder, name))
        return None
    path = "/api/v1/fs/file?root=T&" + "&".join("p=" + urllib.parse.quote(p, safe="") for p in (folder, name))
    return {"url": "http://%s%s" % (a.pc_addr, path), "name": name, "mime": "", "size": e["size"], "mtime_ms": e["mtime_ms"]}


def serve_copy(path):
    """A phone-like file server for one file (with its checksum, as CastFileServer sends it)."""
    with open(path, "rb") as f:
        data = f.read()

    class H(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "application/pdf")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("X-Ferry-Sha256", hashlib.sha256(data).hexdigest())
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, *a):
            pass
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", COPY_PORT), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, len(data)


def tv_connect(a):
    """"Can't find your PC" › Enter address, typed as the phone types it (`text`)."""
    for _ in range(4):
        st = tv_wait(lambda s: s.get("screen") in ("pc_not_found", "home"), 60, "TV home or the PC card") or {}
        if st.get("screen") == "home":
            return True
        for key in ("right", "ok"):
            tv_key(key)
            time.sleep(1.5)
        if tv_wait(lambda s: s.get("text_field"), 10, "the address field"):
            tv_do("text", text=a.pc_addr, submit=True)
            if tv_wait(on("home"), 30, "TV home with PC-N"):
                return True
    return False


def tv_cards():
    """Texts of the home after looking at every row: scrolls down with the D-pad and back up."""
    seen = []
    for key in ("up", "up", "up", "down", "down", "down"):
        seen += [t for t in texts(dump()) if t not in seen]
        tv_key(key)
        time.sleep(1)
    return seen


def tv_open_card(name):
    """Home: from the first row with the D-pad to the card [name], OK (rows out of sight are looked for downwards)."""
    for _ in range(4):
        tv_key("up")
        time.sleep(0.7)
    for _ in range(14):
        nodes = dump()
        key = key_towards(nodes, name)
        tv_key(key)
        time.sleep(1.5)
        if key == "ok":
            return True
    say("card %s not reached; screen: %s" % (name, texts(nodes)[:30]))
    return False


def tv_before(a, check):
    launch()
    if not check(tv_connect(a), "old: the TV has PC-N"):
        return None
    film, book = pc_item(a, *FILM), pc_item(a, *BOOK)
    if not check(film and book, "PC-N offers the film and the book"):
        return None
    tv_do("open", kind="video", items=[film], start=0, source="pc")
    playing = tv_wait(lambda s: s.get("screen") == "player" and s.get("playing"), 45, "the film playing")
    tv_do("seek_to", position_ms=FILM_AT_MS)
    at = tv_wait(lambda s: s.get("playing") and s.get("position_ms", 0) > FILM_AT_MS, 30, "the film past %d s" % (FILM_AT_MS // 1000))
    check(playing and at, "old: the film plays from its middle")
    screenshot(a.out, "old-tv-film")
    tv_home()
    tv_do("open", kind="document", items=[book], start=0, source="pc")
    check(tv_wait(lambda s: s.get("book"), 60, "the book"), "old: the book opens")
    for _ in range(4):
        time.sleep(2)
        tv_do("next")
    time.sleep(3)
    st = tv_state()
    place = (st.get("page"), (st.get("book") or {}).get("percent"))
    check(place[1], "old: the book is in its middle (%s)" % (place,))
    screenshot(a.out, "old-tv-book")
    tv_home()
    srv, size = serve_copy(os.path.join(HERE, "fixtures", "three-pages.pdf"))
    r = http_json(TV + "/cast", {"kind": "copy", "from": PHONE_NAME, "interval_ms": 5000, "start": 0, "items": [
        {"url": "http://10.0.2.2:%d/%s" % (COPY_PORT, urllib.parse.quote(COPY_NAME)), "name": COPY_NAME, "mime": "application/pdf", "size": size}]})
    got = tv_wait(lambda s: (s.get("copy") or {}).get("state") in ("ok", "failed"), 60, "the copy")
    srv.shutdown()
    check(got and got["copy"]["state"] == "ok", "old: a file is copied to the TV (%s, %s)" % (r, (got or {}).get("copy")))
    tv_home()
    time.sleep(2)
    cards = tv_cards()
    film_at = next((clock_ms(t) for t in cards if clock_ms(t) is not None), None)
    pct = next((percent_read(t) for t in cards if percent_read(t) is not None), None)
    check(film_at and pct is not None and {FILM[1], BOOK[1], COPY_NAME} <= set(cards),
          "old: home has the film (%s ms), the book (%s %%) and the copied file: %s" % (film_at, pct, cards[:30]))
    screenshot(a.out, "old-tv-home")
    return film_at, pct, place, (st.get("app"))


def tv_after(a, check, kept):
    film_at, pct, place, app = kept
    st = tv_wait(on("home"), 60, "TV home after the update") or {}
    check(st and st.get("app") != app, "TV home shows after the update, with PC-N (Ferry %s, was %s)" % (st.get("app"), app))
    time.sleep(2)
    cards = tv_cards()
    check(names_pc([{"text": t, "desc": ""} for t in cards], a.pc_name), "after the update the TV names PC-N (%s)" % a.pc_name)
    check({T_TV_CONTINUE, FILM[1], BOOK[1]} <= set(cards), "after the update the Continue row has the film and the book: %s" % cards[:30])
    check(film_at in [clock_ms(t) for t in cards] and pct in [percent_read(t) for t in cards], "their places are the same (%s ms, %s %%)" % (film_at, pct))
    check({T_TV_PHONES, COPY_NAME} <= set(cards), "after the update From other devices has the copied file")
    screenshot(a.out, "new-tv-home")

    tv_open_card(BOOK[1])
    # 2.3 Ph56 (D§8.6): `page` is the page of the chapter now, the chapter is `index` of `count`; 2.2 had the chapter in `page`.
    want = lambda s: same_book_place(place, s)  # noqa: E731
    check(tv_wait(want, 45, "the book at its place"), "the book opens at its place %s" % (place,))
    screenshot(a.out, "new-tv-book")
    tv_home()
    time.sleep(2)
    tv_open_card(FILM[1])
    tv_wait(on("player"), 20, "the player")
    time.sleep(2)
    screenshot(a.out, "new-tv-film-question")
    tv_key("ok")  # "Resume from 0:52" has the focus
    at = tv_wait(lambda s: s.get("playing") and s.get("position_ms", 0) > 0, 30, "the film playing again")
    check(at and film_at <= at["position_ms"] + 2_000 and at["position_ms"] < film_at + 35_000,
          "the film goes on at its place (%s, left at %s)" % ((at or {}).get("position_ms"), film_at))
    screenshot(a.out, "new-tv-film")
    tv_home()
    time.sleep(2)
    tv_open_card(COPY_NAME)
    st = tv_wait(lambda s: (s.get("page") or {}).get("of") == 3 and s.get("title") == COPY_NAME, 30, "the copied file")
    check(st, "the copied file opens with its 3 pages")
    screenshot(a.out, "new-tv-copy")
    tv_home()


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", choices=("phone", "tv"), required=True)
    ap.add_argument("--new-apk", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--pc-addr", default="10.0.2.2:18774")
    ap.add_argument("--pc-name", required=True)
    ap.add_argument("--pc-dir", required=True)
    ap.add_argument("--pc-tree", required=True)
    ap.add_argument("--pc-pid", type=int, default=0)
    a = ap.parse_args(argv)
    os.makedirs(os.path.join(a.out, "screenshots", "update"), exist_ok=True)
    apk22 = os.path.join(a.out, "Ferry-2.2.371.apk")
    get_apk22(apk22)
    check = Judge()
    a.pc = PcControl(a.pc_pid, a.out) if a.mode == "phone" else None
    try:
        return update(a, check, apk22)
    finally:
        if a.pc:
            a.pc.close()


def update(a, check, apk22):
    adb("uninstall", PKG)
    # B238: the TV image's package verifier held the first release-key install past 300 s (run 47712486682);
    # an ADB install needs no verification here.
    for key in ("verifier_verify_adb_installs", "package_verifier_enable"):
        shell("settings put global %s 0" % key)
    say("verifier settings: %s" % " ".join(shell("settings get global %s" % k).strip()
                                           for k in ("verifier_verify_adb_installs", "package_verifier_enable")))
    adb("logcat", "-c")
    code, out = adb("install", apk22, timeout=240)
    if code == 124:  # B238: one more try without streaming (diagnosis lines first)
        install_trace()
        adb("uninstall", PKG)
        code, out = adb("install", "--no-streaming", apk22, timeout=240)
    if not check(code == 0 and "Success" in out, "install 2.2.371 (%s)" % out.strip().splitlines()[-1:]):
        install_trace()
        return 1
    check(installed_version() == APK_22_NAME, "installed: %s" % installed_version())
    shell("settings put global hide_error_dialogs 1")
    adb("logcat", "-c")
    if a.mode == "tv":
        adb("forward", "tcp:%d" % TV_PORT, "tcp:8766")
    kept = phone_before(a, check) if a.mode == "phone" else tv_before(a, check)
    check(not fatal(), "no FATAL in the old Ferry's logcat")
    if kept is None:
        screenshot(a.out, "old-stuck")
        say("FAIL")
        return 1
    before = granted(shell("dumpsys package %s" % PKG))
    say("old grants: %s" % sorted(before))
    shell("input keyevent HOME")
    time.sleep(2)

    adb("logcat", "-c")
    code, out = adb("install", "-r", a.new_apk, timeout=240)
    if not check(code == 0 and "Success" in out, "install -r this run's release APK over 2.2.371 (%s)" % out.strip().splitlines()[-1:]):
        install_trace()
    check(installed_version().startswith("2.3."), "installed now: %s" % installed_version())
    after = granted(shell("dumpsys package %s" % PKG))
    check(not lost_grants(before, after), "grants kept (lost: %s)" % lost_grants(before, after))
    if a.pc:
        check(a.pc.start(a.pc_addr), "PC-N is on again")
    launch()
    time.sleep(4)
    if a.mode == "phone":
        phone_after(a, check, kept)
    else:
        tv_after(a, check, kept)
        adb("forward", "--remove", "tcp:%d" % TV_PORT)
    crash = fatal()
    check(not crash, "no FATAL after the update %s" % crash[:3])
    say("PASS" if check.ok else "FAIL")
    return 0 if check.ok else 1


def installed_version():
    m = re.search(r"versionName=(\S+)", shell("dumpsys package %s" % PKG))
    return m.group(1) if m else "?"


if __name__ == "__main__":
    sys.exit(main())
