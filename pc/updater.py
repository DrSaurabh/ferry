"""Ferry 2.2 Ph31: the PC program updates itself from GitHub Releases (design §9.3, M208, M227, CP220, PS224).

check_latest() asks the public releases API for the newest release; download_verify() streams its PC zip to
data\\updates\\ and checks its SHA-256 against the release's SHA256SUMS line and, when GitHub gives one, the asset's
``digest``; stage() unpacks only ``Ferry/app-<ver>/`` (zip-slip safe, size and count limits) into
``<install>\\app-<ver>.new`` and renames it; swap() writes current.json ``pending:true`` and starts
``launcher.pyw --after-update``, which checks the good start and goes back to the previous version otherwise.

Rule 0: nothing here touches the inbox, outbox, data\\ (except data\\updates\\) or runtime\\; any failure deletes
what it made and Ferry keeps running. Python standard library only.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import zipfile
from dataclasses import dataclass
from typing import Callable, Dict, Optional, Tuple

UPDATE_REPO = "DrSaurabh/ferry"          # M227: never shown to the person ("from Ferry's GitHub page")
LATEST_URL = "https://api.github.com/repos/%s/releases/latest" % UPDATE_REPO
USER_AGENT = "Ferry-PC"
TIMEOUT_S = 15
API_MAX = 1 << 20                        # the release JSON
SUMS_MAX = 64 << 10                      # SHA256SUMS
ZIP_MAX = 200 << 20                      # design §9.3
ENTRIES_MAX = 5000
UNPACKED_MAX = 500 << 20
CHECK_EVERY_S = 24 * 3600
IDLE_S = 600                             # "Install updates automatically": no requests for 10 min
CHUNK = 1 << 16
UPDATES_DIR = "updates"
BUNDLE_NAME = "Ferry-PC.zip"             # B270: /api/v1/pc-bundle serves the verified zip from the install folder
ZIP_RE = re.compile(r"^Ferry-PC-(\d+\.\d+\.\d+)\.zip$")
MSG_BAD = "The update didn't download correctly \u2014 Ferry will try again tomorrow."
MSG_REASON = {                            # V5: the real cause (every other reason: MSG_BAD)
    "offline": "Ferry couldn't reach the internet to get the update \u2014 it will try again tomorrow.",
    "disk": "Ferry couldn't save the update. Check that this PC has free disk space, then click Install again.",
    "launcher": "Ferry couldn't restart itself for the update, so it keeps running as it is. Click Install to try again.",
}
MSG_WAIT = "Ferry %s is ready. It is installed as soon as the running transfer ends."
MSG_ROLLED_BACK = "The update to %s didn't start \u2014 back on %s."          # M208
MSG_UPDATED = "Updated to %s \u00b7 phones and TV are offered it next"      # M208
RESULT_NAME = "update-result.json"       # data\\: {"version", "ok"}, written before the swap; launcher.pyw: ok false
MSG_NO_INFO = "No update information yet."
MSG_NOT_INSTALLED = "This copy of Ferry isn't installed. To update it, run Ferry.bat from the new zip."
MSG_NO_DIGEST = ("GitHub gave no checksum for this update; Ferry checks it against the release's own list. "
                 "It is installed only when you click Install.")


class UpdateError(Exception):
    """``reason``: no_release | no_access | offline | bad_answer | http_url | too_big | sums | digest | zip | disk |
    launcher."""

    def __init__(self, reason: str, detail: str = ""):
        super().__init__(reason + (": " + detail if detail else ""))
        self.reason = reason


@dataclass
class Release:
    version: str
    zip_name: str
    zip_url: str
    zip_size: int
    digest: Optional[str]                # lower-case hex from the asset's "sha256:<hex>", None when absent (M227)
    sums_url: str


def parse_version(text: Optional[str]) -> Optional[Tuple[int, ...]]:
    """"2.2.300" or "v2.2.300" → (2, 2, 300); dev versions ("2.3.0-dev.5") and anything else → None."""
    m = re.match(r"^v?(\d+)\.(\d+)\.(\d+)$", (text or "").strip())
    return tuple(int(x) for x in m.groups()) if m else None


def is_newer(new: str, cur: str) -> bool:
    a, b = parse_version(new), parse_version(cur)
    return a is not None and b is not None and a > b


class _HttpsOnly(urllib.request.HTTPRedirectHandler):
    """PS224: a redirect to anything but https is refused (no host allow-list: integrity comes from the checksums)."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not str(newurl).lower().startswith("https://"):
            raise UpdateError("http_url", "redirect to %s" % str(newurl).split(":", 1)[0])
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def default_opener():
    return urllib.request.build_opener(_HttpsOnly())


def _open(opener, url: str, accept: str):
    if not url.lower().startswith("https://"):
        raise UpdateError("http_url", url.split(":", 1)[0])
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": accept})
    try:
        resp = opener.open(req, timeout=TIMEOUT_S)
    except UpdateError:
        raise
    except urllib.error.HTTPError as e:
        raise UpdateError("no_release" if e.code == 404 else "no_access" if e.code in (401, 403) else "bad_answer",
                          "HTTP %d" % e.code)
    except (urllib.error.URLError, OSError, ValueError) as e:
        raise UpdateError("offline", type(e).__name__)
    final = getattr(resp, "geturl", lambda: url)() or url
    if not str(final).lower().startswith("https://"):
        resp.close()
        raise UpdateError("http_url", "final url")
    return resp


def _read_small(opener, url: str, limit: int, accept: str = "application/octet-stream") -> bytes:
    resp = _open(opener, url, accept)
    try:
        data = resp.read(limit + 1)
    except OSError as e:
        raise UpdateError("offline", type(e).__name__)
    finally:
        resp.close()
    if len(data) > limit:
        raise UpdateError("too_big", url.rsplit("/", 1)[-1])
    return data


def check_latest(opener=None) -> Release:
    """The newest published release (drafts and pre-releases are never "latest"); UpdateError when there is none."""
    raw = _read_small(opener or default_opener(), LATEST_URL, API_MAX, "application/vnd.github+json")
    try:
        rel = json.loads(raw.decode("utf-8"))
        assets = {a["name"]: a for a in rel["assets"] if isinstance(a, dict) and isinstance(a.get("name"), str)}
    except (ValueError, KeyError, TypeError, UnicodeDecodeError):
        raise UpdateError("bad_answer", "release JSON")
    zips = [n for n in assets if ZIP_RE.match(n)]
    if len(zips) != 1 or "SHA256SUMS" not in assets:
        raise UpdateError("bad_answer", "assets")
    z, s = assets[zips[0]], assets["SHA256SUMS"]
    version = ZIP_RE.match(zips[0]).group(1)
    if parse_version(rel.get("tag_name")) != parse_version(version):
        raise UpdateError("bad_answer", "tag")
    digest = z.get("digest")
    hexd = None
    if isinstance(digest, str) and digest.lower().startswith("sha256:"):
        hexd = digest[7:].lower()
        if not re.match(r"^[0-9a-f]{64}$", hexd):
            raise UpdateError("bad_answer", "digest")
    for a in (z, s):
        if not isinstance(a.get("browser_download_url"), str):
            raise UpdateError("bad_answer", "url")
    size = z.get("size") if isinstance(z.get("size"), int) else 0
    if size > ZIP_MAX:
        raise UpdateError("too_big", zips[0])
    return Release(version, zips[0], z["browser_download_url"], size, hexd, s["browser_download_url"])


def sums_line(text: str, name: str) -> Optional[str]:
    """The hex digest for ``name`` in a sha256sum-style file ("<hex>  <name>" or "<hex> *<name>")."""
    for line in text.splitlines():
        m = re.match(r"^([0-9a-fA-F]{64}) [ *](.+)$", line.strip())
        if m and m.group(2).strip() == name:
            return m.group(1).lower()
    return None


def download_verify(release: Release, dest_dir: str, opener=None) -> str:
    """data\\updates\\<ver>.zip, checked against SHA256SUMS and (when present) the API digest; else nothing kept."""
    opener = opener or default_opener()
    try:
        sums = _read_small(opener, release.sums_url, SUMS_MAX).decode("utf-8", "replace")
    except UpdateError as e:
        raise UpdateError("sums" if e.reason in ("too_big", "bad_answer") else e.reason, str(e))
    want = sums_line(sums, release.zip_name)
    if want is None:
        raise UpdateError("sums", "no line for %s" % release.zip_name)
    if release.digest is not None and release.digest != want:
        raise UpdateError("digest", "API digest and SHA256SUMS differ")
    try:
        os.makedirs(dest_dir, exist_ok=True)
    except OSError as e:
        raise UpdateError("disk", type(e).__name__)
    part = os.path.join(dest_dir, release.version + ".zip.part")
    final = os.path.join(dest_dir, release.version + ".zip")
    h, n = hashlib.sha256(), 0
    try:
        resp = _open(opener, release.zip_url, "application/octet-stream")
        try:
            with open(part, "wb") as f:
                while True:
                    try:
                        block = resp.read(CHUNK)
                    except OSError as e:
                        raise UpdateError("offline", type(e).__name__)
                    if not block:
                        break
                    n += len(block)
                    if n > ZIP_MAX:
                        raise UpdateError("too_big", release.zip_name)
                    h.update(block)
                    f.write(block)
        finally:
            resp.close()
        got = h.hexdigest()
        if got != want:
            raise UpdateError("sums", "SHA-256 of the download differs")
        if release.digest is not None and got != release.digest:
            raise UpdateError("digest", "SHA-256 of the download differs")
        os.replace(part, final)
    except OSError as e:
        _remove(part)
        raise UpdateError("disk", type(e).__name__)
    except UpdateError:
        _remove(part)
        raise
    return final


def _remove(path: str) -> None:
    try:
        os.remove(path)
    except OSError:
        pass


def safe_name(name: str) -> bool:
    """Zip-slip rule (§9.3): relative, no "..", no drive, no absolute path, no backslash tricks."""
    if not name or name.startswith(("/", "\\")) or "\\" in name or ":" in name or "\x00" in name:
        return False
    return all(p not in ("..",) for p in name.split("/"))


def stage(zip_path: str, install_dir: str, version: str) -> str:
    """Unpacks ``Ferry/app-<ver>/`` of the verified zip into ``<install>\\app-<ver>`` (via ``.new``); returns it.
    Never touches runtime\\, launcher.pyw, current.json or data\\ (a new runtime needs a manual update, M207)."""
    app = "app-" + version
    prefix = "Ferry/%s/" % app
    target, tmp = os.path.join(install_dir, app), os.path.join(install_dir, app + ".new")
    try:
        with zipfile.ZipFile(zip_path) as zf:
            infos = zf.infolist()
            if len(infos) > ENTRIES_MAX or sum(i.file_size for i in infos) > UNPACKED_MAX:
                raise UpdateError("zip", "too many or too large entries")
            bad = [i.filename for i in infos if not safe_name(i.filename)]
            if bad:
                raise UpdateError("zip", "unsafe name")
            mine = [i for i in infos if i.filename.startswith(prefix) and len(i.filename) > len(prefix)]
            names = {i.filename for i in mine}
            if prefix + "ferry.py" not in names or prefix + "version.json" not in names:
                raise UpdateError("zip", "no %s" % app)
            try:
                if json.loads(zf.read(prefix + "version.json").decode("utf-8")).get("version") != version:
                    raise UpdateError("zip", "version.json")
            except (ValueError, UnicodeDecodeError, AttributeError):
                raise UpdateError("zip", "version.json")
            shutil.rmtree(tmp, ignore_errors=True)
            for i in mine:
                rel = i.filename[len(prefix):]
                out = os.path.join(tmp, *rel.split("/"))
                if i.is_dir():
                    os.makedirs(out, exist_ok=True)
                    continue
                os.makedirs(os.path.dirname(out), exist_ok=True)
                with zf.open(i) as src, open(out, "wb") as dst:
                    shutil.copyfileobj(src, dst, CHUNK)
        if os.path.isdir(target):            # an earlier attempt of the same version that never became current
            shutil.rmtree(target)
        os.rename(tmp, target)
    except UpdateError:
        shutil.rmtree(tmp, ignore_errors=True)
        raise
    except (OSError, zipfile.BadZipFile, RuntimeError, EOFError) as e:
        shutil.rmtree(tmp, ignore_errors=True)
        raise UpdateError("zip" if not isinstance(e, OSError) else "disk", type(e).__name__)
    return target


def write_json(path: str, value: dict) -> None:   # M247(4): temp file + os.replace
    with open(path + ".tmp", "w", encoding="utf-8") as f:
        json.dump(value, f)
    os.replace(path + ".tmp", path)


def read_json(path: str) -> Optional[dict]:
    try:
        with open(path, encoding="utf-8") as f:
            v = json.load(f)
    except (OSError, ValueError):
        return None
    return v if isinstance(v, dict) else None


def swap(install_dir: str, version: str, current_app: str, spawn=subprocess.Popen, background: bool = False) -> None:
    """M208: current.json → the new version with ``pending:true``, then ``launcher.pyw --after-update``; the caller
    then quits. If the launcher can't be started, current.json is put back (nothing changed for the person)."""
    cur_path = os.path.join(install_dir, "current.json")
    old = read_json(cur_path)
    write_json(cur_path, {"app": "app-" + version, "previous": current_app, "pending": True})
    exe = os.path.join(install_dir, "runtime", "pythonw.exe")
    cmd = [exe if os.path.isfile(exe) else sys.executable, "-I", os.path.join(install_dir, "launcher.pyw"),
           "--after-update"] + (["--background"] if background else [])
    try:
        spawn(cmd, cwd=install_dir, close_fds=True)
    except OSError:
        if old is not None:
            write_json(cur_path, old)
        raise UpdateError("launcher")


class Updater:
    """The window's and the tray's update state (design §9.3). ``install_dir`` is None for a copy that isn't
    installed (dev runs, 2.1-style folders): it can check, but installing says to run Ferry.bat of the new zip."""

    def __init__(self, version: str, install_dir: Optional[str], data_dir: str, log: Callable[[str], None],
                 quit: Callable[[], None], busy: Callable[[], bool] = lambda: False,
                 last_request: Callable[[], float] = time.time, opener_factory=default_opener,
                 spawn=subprocess.Popen, clock=time.time, notify: Callable[[str], None] = lambda text: None,
                 sleep=time.sleep):
        self.version, self.install_dir, self.data_dir = version, install_dir, data_dir
        self.log, self.quit, self.busy, self.last_request = log, quit, busy, last_request
        self.opener_factory, self.spawn, self.clock, self.notify = opener_factory, spawn, clock, notify
        self.sleep = sleep
        self.lock = threading.Lock()
        self.release: Optional[Release] = None
        self.state: Dict = {"state": "idle", "message": "", "version": None, "warning": ""}
        self.last_check = 0.0
        self.failed_version: Optional[str] = None   # a failed download waits for the next daily check
        self.notified: Optional[str] = None
        self.rolled_back: Optional[str] = None      # this version was installed and didn't start (on disk)
        self.news = ""

    def _result_path(self) -> str:
        return os.path.join(self.data_dir, RESULT_NAME)

    def load_result(self) -> None:
        """M208: what became of the last update; called once by the Ferry that really runs. A version that didn't
        start is never installed by itself again, also after a restart (only a click on Install tries it)."""
        r = read_json(self._result_path())
        v = r.get("version") if r else None
        if r and r.get("ok") is False and isinstance(v, str) and is_newer(v, self.version):
            self.rolled_back = v
            self._set(state="failed", version=v, message=MSG_ROLLED_BACK % (v, self.version))
            return
        if r and r.get("ok") is True and v == self.version:
            self.news = MSG_UPDATED % v
        _remove(self._result_path())

    def snapshot(self) -> dict:
        with self.lock:
            return dict(self.state, installed=self.install_dir is not None, news=self.news)

    def _set(self, **kw) -> None:
        with self.lock:
            self.state = dict({"state": "idle", "message": "", "version": None, "warning": ""}, **kw)

    def check(self, why: str = "start") -> dict:
        with self.lock:
            if self.state["state"] in ("checking", "installing"):
                return dict(self.state, installed=self.install_dir is not None)
            self.state = dict(self.state, state="checking")
        self.last_check = self.clock()
        if why == "daily":
            self.failed_version = None       # "Ferry will try again tomorrow"
        try:
            rel = check_latest(self.opener_factory())
        except UpdateError as e:
            self.log("update step=check result=%s why=%s" % (e.reason, why))
            if self.rolled_back:
                self._set(state="failed", version=self.rolled_back,
                          message=MSG_ROLLED_BACK % (self.rolled_back, self.version))
            else:
                self._set(state="none", message=MSG_NO_INFO)  # CP220: no error, no retry storm
            return self.snapshot()
        if not is_newer(rel.version, self.version):
            self.log("update step=check result=current version=%s why=%s" % (rel.version, why))
            self._set(state="current", message="Ferry is up to date (%s)." % self.version)
            return self.snapshot()
        self.release = rel
        self.log("update step=check result=newer version=%s digest=%s why=%s"
                 % (rel.version, "yes" if rel.digest else "no", why))
        if rel.version == self.rolled_back:
            self._set(state="failed", version=rel.version, message=MSG_ROLLED_BACK % (rel.version, self.version))
            return self.snapshot()
        self._set(state="available", version=rel.version, message="Ferry %s is ready" % rel.version,
                  warning="" if rel.digest else MSG_NO_DIGEST)
        if self.notified != rel.version:     # tray balloon once per version (design §9.3)
            self.notified = rel.version
            self.notify("Ferry %s is ready \u2014 open Ferry to install it." % rel.version)
        return self.snapshot()

    def install(self, background: bool = False) -> dict:
        """Download, verify, stage, swap; on success the caller's quit() ends this Ferry (the launcher starts the new
        one). Any failure deletes what was made and leaves this Ferry running."""
        if self.release is None and self.rolled_back:       # Install clicked before (or without) a check
            self.check("now")
        rel = self.release
        if rel is None:
            return self.snapshot()
        if self.install_dir is None:
            self._set(state="available", version=rel.version, message=MSG_NOT_INSTALLED)
            self.log("update step=download result=not_installed version=%s" % rel.version)
            return self.snapshot()
        with self.lock:
            if self.state["state"] == "installing":
                return dict(self.state, installed=True)
            self.state = dict(self.state, state="installing", message="Downloading Ferry %s\u2026" % rel.version)
        updates = os.path.join(self.data_dir, UPDATES_DIR)
        step = "download"
        try:
            path = download_verify(rel, updates, self.opener_factory())
            self.log("update step=verify result=ok version=%s digest=%s" % (rel.version, "yes" if rel.digest else "no"))
            step = "stage"
            stage(path, self.install_dir, rel.version)
            try:                             # B270: the verified zip is what /api/v1/pc-bundle hands to a new PC
                os.replace(path, os.path.join(self.install_dir, BUNDLE_NAME))
            except OSError:
                _remove(path)
            step = "swap"
            if self.busy():                  # V6: a transfer that began meanwhile is never cut off by the restart
                self.log("update step=wait result=transfer_running version=%s" % rel.version)
                self._set(state="installing", version=rel.version, message=MSG_WAIT % rel.version)
                while self.busy():
                    self.sleep(1.0)
            try:                             # before the launcher starts: it turns this into ok:false on a rollback
                write_json(self._result_path(), {"version": rel.version, "ok": True})
            except OSError:
                pass
            cur = (read_json(os.path.join(self.install_dir, "current.json")) or {}).get("app") or "app-" + self.version
            swap(self.install_dir, rel.version, cur, spawn=self.spawn, background=background)
        except UpdateError as e:
            if step == "download" and e.reason in ("sums", "digest", "too_big"):
                step = "verify"
            if step != "download":           # stage/swap failed: the (newer, never current) folder must not linger
                shutil.rmtree(os.path.join(self.install_dir, "app-" + rel.version), ignore_errors=True)
                _remove(self._result_path())
            self.log("update step=%s result=failed reason=%s version=%s" % (step, e.reason, rel.version))
            self.failed_version = rel.version
            self._set(state="failed", version=rel.version, message=MSG_REASON.get(e.reason, MSG_BAD))
            return self.snapshot()
        self.log("update step=swap result=ok from=%s to=%s" % (self.version, rel.version))
        self._set(state="restarting", version=rel.version, message="Ferry is restarting with version %s\u2026"
                  % rel.version)
        self.quit()
        return self.snapshot()

    def tick(self, config: dict) -> None:
        """Called about once a minute: the daily check (setting) and "Install updates automatically" (design §9.3:
        only with no transfer running and 10 min without requests; never without the API digest, PS224)."""
        u = config.get("updates") or {}
        now = self.clock()
        if u.get("check", True) and (self.last_check == 0.0 or now - self.last_check >= CHECK_EVERY_S):
            self.check("daily" if self.last_check else "start")
        snap = self.snapshot()
        if (u.get("auto_install") and snap["state"] == "available" and self.release is not None
                and self.release.digest and self.install_dir is not None
                and self.failed_version != self.release.version
                and not self.busy() and now - self.last_request() >= IDLE_S):
            self.log("update step=auto result=start version=%s" % self.release.version)
            self.install(background=True)

    def run(self, stop: threading.Event, config: Callable[[], dict], every: float = 60.0) -> None:
        while not stop.is_set():
            try:
                self.tick(config())
            except Exception as e:           # never take Ferry down; one line and try again later
                self.log("update step=check result=failed reason=%s" % type(e).__name__)
            stop.wait(every)
