"""Ferry 2.2: the Ferry window's own routes /local/* (design §9.2, plan §2.4, M202, M239, M244(2), M245).

The window is a page served by Ferry itself (pc/window/page.html, app.js, style.css) and shown in an app-style Edge
window. Rules (rule 0: another web page in the person's browser is an outsider): only the peer 127.0.0.1, only
``Host: 127.0.0.1:<port>`` or ``localhost:<port>`` (DNS rebinding), an ``Origin`` only when it is the window's own
(checked before routing, guard.host_origin_refusal), and every POST except /local/open and /local/quit carries the
per-run token in ``X-Ferry-Local``. Python standard library only.
"""
from __future__ import annotations

import hmac
import json
import os
import secrets
import threading
import time
from typing import Callable, Dict, List, Optional

import fsapi
import fsguard
import local_peer
import names
import portable

WINDOW_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "window")
TOKEN_HEADER = "X-Ferry-Local"
STATIC = {"/local/app.js": ("app.js", "text/javascript; charset=utf-8"),
          "/local/style.css": ("style.css", "text/css; charset=utf-8")}
GET_ROUTES = {"/local/", "/local/status", "/local/folders", "/local/drive/list"} | set(STATIC) | local_peer.GET_ROUTES
POST_NO_TOKEN = {"/local/open", "/local/quit",            # M202/M248: loopback + Host + Origin rules only
                 "/local/gone"}                           # 2.3 Ph60: also a window left over from an earlier start says goodbye
POST_TOKEN = {"/local/settings", "/local/folder", "/local/zip-logs", "/local/open-folder", "/local/check-network",
              "/local/restart", "/local/setup-done", "/local/old-ferry",
              "/local/check-updates", "/local/install-update", "/local/drive/copy"} | local_peer.POST_ROUTES     # Ph31 (design §9.3); 2.3 Ph40
BODY_MAX = 4096
RECENT_MAX = 20
NO_HOME_NET_TEXT = ("Ferry can't tell which network is your home Wi-Fi. Connect the PC to your home Wi-Fi or cable "
                    "and click Check again")


def local_refusal(peer: str, host: Optional[str], port: int, method: str, path: str, token: str,
                  sent_token: Optional[str]) -> Optional[str]:
    """None = answer; else the reason: "not_local" (peer not 127.0.0.1), "host", "token"."""
    if peer != "127.0.0.1":
        return "not_local"
    h = (host or "").strip().lower()
    if h not in ("127.0.0.1:%d" % port, "localhost:%d" % port):
        return "host"
    if method == "POST" and path in POST_TOKEN:
        if not sent_token or not hmac.compare_digest(sent_token.encode("utf-8", "replace"), token.encode("ascii")):
            return "token"
    return None


def qr_svg(matrix: Optional[List[List[bool]]], border: int = 4) -> str:
    """The 2.1 QR matrix as one SVG path (dark modules), with a quiet zone; "" when there is no matrix."""
    if not matrix:
        return ""
    n = len(matrix)
    size = n + 2 * border
    d = []
    for y, row in enumerate(matrix):
        x = 0
        while x < n:
            if row[x]:
                start = x
                while x < n and row[x]:
                    x += 1
                d.append("M%d %dh%dv1h-%dz" % (start + border, y + border, x - start, x - start))
            else:
                x += 1
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d" shape-rendering="crispEdges">'
            '<rect width="%d" height="%d" fill="#fff"/><path fill="#000" d="%s"/></svg>'
            % (size, size, size, size, "".join(d)))


def tv_address(primary: Optional[str], port: int) -> Optional[str]:
    """M231/M250(1): what the person types into Downloader on the TV (≤ 23 characters)."""
    return "%s:%d/tv" % (primary, port) if primary else None


class Recent:
    """The last transfers for the Status section (console activity lines of the transfer kinds)."""
    VERBS = {"saved", "renamed", "skipped", "FAILED", "sent", "stopped"}

    def __init__(self, clock=time.time):
        self.clock = clock
        self.items: List[dict] = []
        self.lock = threading.Lock()

    def add(self, who: str, verb: str, name: str, detail: str) -> None:
        if verb not in self.VERBS:
            return
        with self.lock:
            self.items.append({"t": int(self.clock() * 1000), "who": who, "verb": verb, "name": name,
                               "detail": detail})
            del self.items[:-RECENT_MAX]

    def list(self) -> List[dict]:
        with self.lock:
            return list(reversed(self.items))


class LocalWindow:
    """State and actions of the Ferry window. ``hooks``: callables provided by ferry.py —
    open_window(), quit(), restart() -> bool, zip_logs() -> path, open_folder(path), change_folder(which, real),
    save_settings(new_cfg, changed), check_network(), qr_matrix(url), status_extra() -> dict."""

    def __init__(self, app, hooks: Dict[str, Callable], token: Optional[str] = None):
        self.app = app
        self.hooks = hooks
        self.token = token or secrets.token_hex(16)
        self.lock = threading.Lock()
        self._qr = (None, "")
        self.peer = local_peer.LocalPeer(app, hooks["size_speed"])           # 2.3 Ph40 (design 5.2)

    # -- helpers --------------------------------------------------------------------------------------------
    def origin(self, port: int) -> str:
        return "http://127.0.0.1:%d" % port

    def qr(self, url: Optional[str]) -> str:
        if not url:
            return ""
        if self._qr[0] != url:
            self._qr = (url, qr_svg(self.hooks["qr_matrix"](url)))
        return self._qr[1]

    def status(self) -> dict:
        app = self.app
        extra = self.hooks["status_extra"]()          # first: it rereads a hand-edited ferry-config.json
        cfg = app.cfg
        net = app.homenets.status()
        net["message"] = NO_HOME_NET_TEXT if net.get("reason") == "none" else ""
        now = time.time()
        devices = [{"name": label, "ip": ip, "ago_s": int(max(0, now - t))}
                   for ip, (label, t) in sorted(app.tracker.last_seen_copy().items(), key=lambda kv: -kv[1][1])
                   if ip != "127.0.0.1"]
        conf = getattr(app, "config", None) or {}
        out = {
            "version": app.version, "pc_name": app.pc_name, "port": cfg.port,
            "address": app.primary_url, "tv_address": tv_address(app.primary, cfg.port), "qr_svg": self.qr(app.primary_url),
            "net": net, "devices": devices[:20], "recent": app.recent.list(), "active": app.tracker.active,
            "folders": {"inbox": cfg.inbox, "outbox": cfg.outbox},
            "default_name": names.default_name(),
            "settings": {"name": conf.get("name") or "",              # 2.3 (B2): "" = the computer's name
                         "start_with_windows": bool(conf.get("start_with_windows", True)),
                         "port": conf.get("port", cfg.port), "log_detail": conf.get("log_detail", "detailed"),
                         "updates": dict({"check": True, "auto_install": False}, **(conf.get("updates") or {}))},
            "drive": app.drive.status(),                              # 2.3 Ph43
            "problems": list(getattr(app, "config_problems", [])),
        }
        out.update(extra)
        return out

    # -- dispatch -------------------------------------------------------------------------------------------
    def handle(self, h, method: str, path: str) -> None:
        port = h.server.server_port
        why = local_refusal(h.client_address[0], h.headers.get("Host"), port, method, path, self.token,
                            h.headers.get(TOKEN_HEADER))
        if why == "not_local":
            return h.not_found()
        if why:
            h.server.note_refused(h.client_address[0], "local_" + why)
            return h.send_json(403, {"reason": why})
        if path == "/local":
            return h.send_redirect("/local/")
        if method in ("GET", "HEAD"):
            if path not in GET_ROUTES:
                return h.not_found()
            if path == "/local/":
                return self.page(h)
            if path in local_peer.GET_ROUTES:
                return self.peer.handle(h, path, None)
            if path in STATIC:
                return self.static(h, *STATIC[path])
            if path == "/local/status":
                if self.app.portable is not None:                             # 2.3 Ph60 (D§11.2): the window is there
                    self.app.portable.seen(h.q.get("page"))
                return h.send_json(200, self.status())
            if path == "/local/drive/list":                                   # 2.3 Ph43 (D§11.1)
                return h.send_json(200, {"drives": self.app.drive.list()})
            return self.folders(h)
        if method != "POST" or path not in POST_TOKEN | POST_NO_TOKEN:
            if path in GET_ROUTES:
                return h.send_json(405, {"result": "error", "message": "method not allowed"})
            return h.not_found()
        if self.app.portable is not None and path in portable.NOT_HERE:       # 2.3 Ph60: before the body is read
            return h.send_json(409, {"result": "error", "message": portable.MSG_UPDATE if "update" in path else portable.MSG_NOT_HERE})
        if path == local_peer.SEND:                    # 2.3 (D§5.3): every rule above held, so its body may be a file
            return self.peer.handle(h, path, None)
        body = self.read_body(h, local_peer.SAVE_BODY_MAX if path == local_peer.SAVE else BODY_MAX)
        if body is None:
            return
        if path in local_peer.POST_ROUTES:
            return self.peer.handle(h, path, body)
        return getattr(self, "post_" + path[len("/local/"):].replace("-", "_").replace("/", "_"))(h, body)

    def read_body(self, h, most: int = BODY_MAX) -> Optional[dict]:
        n = h.content_length()
        if n is None or n == 0:
            return {}
        if n > most:
            h.too_large(n)
            return None
        raw = h.rfile.read(n)
        try:
            data = json.loads(raw.decode("utf-8")) if raw.strip() else {}
        except (ValueError, UnicodeDecodeError, RecursionError):
            h.send_json(400, {"result": "error", "message": "bad request"})
            return None
        if not isinstance(data, dict):
            h.send_json(400, {"result": "error", "message": "bad request"})
            return None
        return data

    def page(self, h) -> None:
        with open(os.path.join(WINDOW_DIR, "page.html"), "r", encoding="utf-8") as f:
            html = f.read()
        html = html.replace("{{TOKEN}}", self.token).replace("{{VERSION}}", self.app.version)
        self.app.reqlog_event("window action=page")
        h.send_bytes(200, html.encode("utf-8"), "text/html; charset=utf-8",
                     {"Cache-Control": "no-store", "X-Frame-Options": "DENY",
                      "Content-Security-Policy": "default-src 'self'; img-src 'self' data:; style-src 'self'; "
                                                 "script-src 'self'; frame-ancestors 'none'"})

    def static(self, h, name: str, ctype: str) -> None:
        with open(os.path.join(WINDOW_DIR, name), "rb") as f:
            data = f.read()
        h.send_bytes(200, data, ctype, {"Cache-Control": "no-store"})

    def folders(self, h) -> None:
        """Folder chooser (design §9.2): the explorer API's roots and folders, each with the destination rule's
        answer, so the window can say why a folder can't be chosen (M244(2))."""
        g = self.app.fsguard
        if not h.q.get("root"):
            roots = [{"id": r.id, "label": r.label, "kind": r.kind} for r in g.roots.all()]
            return h.send_json(200, {"roots": roots})
        try:
            root, parts = fsapi.location(h)
            listing = g.listing(root, parts, limit=500)
            real = g.resolve(root, parts)
        except fsguard.FsError as e:
            return h.send_json(e.status, e.to_json())
        folders = [e["name"] for e in listing["entries"] if e["kind"] == "folder"]
        h.send_json(200, {"path": listing["path"], "folders": folders, "why_not": g.dest_rule(real)})

    # -- POST actions ---------------------------------------------------------------------------------------
    def post_open(self, h, body) -> None:
        how = self.hooks["open_window"]()
        self.app.reqlog_event("instance found=%s action=open_window" % self.app.version)
        h.send_json(200, {"result": "ok", "opened": how})

    def post_quit(self, h, body) -> None:
        self.app.reqlog_event("window action=quit")
        self.hooks["quit"]()                       # starts the shutdown on its own thread; this answer still goes out
        h.send_json(200, {"result": "ok"})

    def post_gone(self, h, body) -> None:
        """2.3 Ph60 (D§11.2): a page of the window goes. Ferry on a pen drive ends with the last one."""
        if self.app.portable is not None:
            self.app.portable.gone(body.get("page"))
        h.send_json(200, {"result": "ok"})

    def post_setup_done(self, h, body) -> None:
        """Ph26c (§9.5, M207(6)): the first-run setup's last step. Optional ``copy_from`` = one of the 2.1 folders the
        install step found (copied, never moved: setup_win.copy_old_ferry), then ``start_with_windows`` is saved, which
        writes ferry-config.json (so the Run key follows, B324) and ends the first run."""
        import config as config_mod
        if getattr(self.app, "config", {}).get("_file") != "missing":
            return h.send_json(409, {"result": "error", "message": "Ferry is already set up."})
        src = body.get("copy_from")
        if src is not None and src not in self.hooks["old_ferry"]():
            return h.send_json(400, {"result": "error", "message": "That old Ferry folder wasn't found."})
        try:
            new, changed = config_mod.apply_settings(self.app.config, {k: body[k] for k in ("start_with_windows",)
                                                                       if k in body})
        except ValueError as e:
            return h.send_json(400, {"result": "error", "message": str(e)})
        try:
            items = self.hooks["migrate"](src) if src else None
            if items is not None:                  # a copied ferry-config.json is now app.config: keep it
                new, _ = config_mod.apply_settings(self.app.config, {k: body[k] for k in ("start_with_windows",)
                                                                     if k in body})
            self.hooks["save_settings"](new, sorted(set(changed) | {"start_with_windows"}))
        except OSError as e:
            return h.send_json(500, {"result": "error", "message": "Ferry couldn't save the settings: %s"
                                     % (e.strerror or e)})
        self.hooks["setup_done"]()
        self.app.reqlog_event("window action=setup_done migrated=%s" % ("skip" if items is None else items))
        h.send_json(200, {"result": "ok", "migrated": items, "status": self.status()})

    def post_old_ferry(self, h, body) -> None:
        """Ph26c (§9.4 "Choose the old Ferry folder", B335): during the first-run setup only, the person picks the 2.1
        folder in the window's chooser when the install step found none or several. Read only: the folder must hold
        2.1's ferry.py + ferry-state.json; it then joins the found list, so /local/setup-done may copy from it."""
        import setup_win
        if getattr(self.app, "config", {}).get("_file") != "missing":
            return h.send_json(409, {"result": "error", "message": "Ferry is already set up."})
        parts = body.get("parts") or []
        if not isinstance(body.get("root"), str) or not isinstance(parts, list) \
                or not all(isinstance(p, str) for p in parts):
            return h.send_json(400, {"result": "error", "message": "bad request"})
        try:
            real = self.app.fsguard.resolve(body["root"], parts)
        except fsguard.FsError:
            real = None
        if not real or not os.path.isdir(real) or not setup_win.is_old_ferry(real):
            self.app.reqlog_event("window action=old_ferry result=refused")
            return h.send_json(409, {"result": "error", "message": "That isn't an old Ferry folder. Choose the folder "
                                     "that has ferry.py and ferry-state.json in it."})
        self.hooks["add_old_ferry"](real)
        self.app.reqlog_event("window action=old_ferry result=ok")
        h.send_json(200, {"result": "ok", "path": real, "status": self.status()})

    def post_restart(self, h, body) -> None:
        if not self.hooks["can_restart"]():
            return h.send_json(409, {"result": "error",
                                     "message": "Close Ferry and start it again to use the new port."})
        self.app.reqlog_event("window action=restart")
        self.hooks["restart"]()
        h.send_json(200, {"result": "ok"})

    def post_settings(self, h, body) -> None:
        import config as config_mod
        if getattr(self.app, "config", {}).get("_file") == "invalid":
            return h.send_json(409, {"result": "error", "message": "ferry-config.json has a mistake. Fix it or "
                                     "delete it first, then change settings here."})
        if self.app.portable is not None and set(body) - set(portable.SETTINGS):
            return h.send_json(409, {"result": "error", "message": portable.MSG_NOT_HERE})
        try:
            new, changed = config_mod.apply_settings(self.app.config, body)
        except ValueError as e:
            return h.send_json(400, {"result": "error", "message": str(e)})
        if changed:
            try:
                self.hooks["save_settings"](new, changed)
            except OSError as e:
                return h.send_json(500, {"result": "error", "message": "Ferry couldn't save the settings: %s"
                                         % (e.strerror or e)})
        self.app.reqlog_event("window action=settings changed=%s" % (",".join(changed) or "none"))
        h.send_json(200, {"result": "ok", "changed": changed, "status": self.status()})

    def post_folder(self, h, body) -> None:
        which = body.get("which")
        if which not in ("inbox", "outbox"):
            return h.send_json(400, {"result": "error", "message": "bad request"})
        if getattr(self.app, "config", {}).get("_file") == "invalid":
            return h.send_json(409, {"result": "error", "message": "ferry-config.json has a mistake. Fix it or "
                                     "delete it first, then change settings here."})
        g = self.app.fsguard
        parts = body.get("parts") or []
        if not isinstance(body.get("root"), str) or not isinstance(parts, list) \
                or not all(isinstance(p, str) for p in parts):
            return h.send_json(400, {"result": "error", "message": "bad request"})
        try:
            real = g.resolve(body["root"], parts)
        except fsguard.FsError as e:
            return h.send_json(409, {"result": "error", "reason": e.reason,
                                     "message": "Ferry can't use that folder. The old folder is kept."})
        why = g.dest_rule(real) if os.path.isdir(real) else "That isn't a folder."
        other = self.app.cfg.outbox if which == "inbox" else self.app.cfg.inbox
        if not why and os.path.normcase(os.path.realpath(real)) == os.path.normcase(os.path.realpath(other)):
            why = "The inbox and outbox can't be the same folder."
        if why:                                   # M244(2): say why in plain words, keep the old folder
            self.app.reqlog_event("window action=folder which=%s result=refused" % which)
            return h.send_json(409, {"result": "error", "reason": "bad_destination",
                                     "message": "%s The old folder is kept." % why})
        try:
            self.hooks["change_folder"](which, real)
        except Exception as e:
            return h.send_json(500, {"result": "error", "message": "Ferry couldn't use that folder: %s" % e})
        self.app.reqlog_event("window action=folder which=%s result=ok" % which)
        h.send_json(200, {"result": "ok", "status": self.status()})

    def post_zip_logs(self, h, body) -> None:
        path = self.hooks["zip_logs"]()
        if not path:
            return h.send_json(500, {"result": "error", "message": "Ferry couldn't zip the logs."})
        self.app.reqlog_event("window action=zip_logs")
        self.hooks["open_folder"](os.path.dirname(path))
        h.send_json(200, {"result": "ok", "path": path})

    def post_open_folder(self, h, body) -> None:
        which = body.get("which")
        paths = {"inbox": self.app.cfg.inbox, "outbox": self.app.cfg.outbox, "logs": self.app.logs_dir}
        if which not in paths:
            return h.send_json(400, {"result": "error", "message": "bad request"})
        self.app.reqlog_event("window action=open_folder which=%s" % which)
        self.hooks["open_folder"](paths[which])
        h.send_json(200, {"result": "ok"})

    def post_check_updates(self, h, body) -> None:
        """Ph31 (design §9.3): "Check now" in the window; the answer comes with the next status poll."""
        self.app.reqlog_event("window action=check_updates")
        h.send_json(200, {"result": "ok", "update": self.hooks["check_updates"]()})

    def post_install_update(self, h, body) -> None:
        """Ph31: the banner's Install; download, verify and swap run on their own thread (the window polls)."""
        self.app.reqlog_event("window action=install_update")
        h.send_json(200, {"result": "ok", "update": self.hooks["install_update"]()})

    def post_drive_copy(self, h, body) -> None:
        """2.3 Ph43 (D§11.1): Ferry onto the chosen pen drive; the copy runs on its own thread, status shows it."""
        why = self.app.drive.start(body.get("drive"))
        if why:
            return h.send_json(409, {"result": "error", "message": why})
        h.send_json(200, {"ok": True})

    def post_check_network(self, h, body) -> None:
        self.hooks["check_network"]()
        self.app.reqlog_event("window action=check_network")
        h.send_json(200, {"result": "ok", "status": self.status()})

