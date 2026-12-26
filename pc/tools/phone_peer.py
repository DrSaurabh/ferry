"""2.3 Ph39 (CP313, plan 4.3): `ferry.py --device-type phone` answers like a phone with Ferry open. For Ferry's own checks
only: it needs FERRY_CI=1, and this file is not in the zip.

Its files: <--fs-test-root>/photos/<album>/<file> and <--fs-test-root>/downloads/…; `phone_tree` makes such a folder.
What arrives goes to --inbox. It misbehaves on request: --test-close-after, --test-busy, --test-slow-hash, --test-note and
--test-flip-hash. It is our own Python on both ends, so it can't show an error that both share: that is what
testdata/v2.3/fs-contract.json is for, which is run against this peer, the PC and the phone's own FsRoutes.
"""
import json
import os
import threading
import time
from urllib.parse import quote

import fsapi
import fsguard
from fsguard import FsError

NAME = "Test phone"
CAPABILITIES = ["fs", "upload", "sha256_trailer"]
NOTES = ("no_access", "partial", "own_files_only", "no_location")
PER_ADDRESS, TOTAL = 2, 4                               # Limits23.UPLOADS_*
VIDEO = (".mp4", ".mov", ".mkv")


def phone_tree(dest, photo=None, video=None):
    """Made-up files. Two photos share a name in two albums; names and keys differ, as on a phone."""
    photo = photo or (lambda n: b"\xff\xd8" + b"test photo %d " % n * 50 + b"\xff\xd9")
    files = {"photos/Camera/IMG_0001.jpg": photo(1), "photos/Camera/IMG_0002.jpg": photo(2),
             "photos/Camera/VID_0003.mp4": video or b"not really a video" * 4000,
             "photos/Trip & \u6d77/IMG_0001.jpg": photo(4),
             "downloads/report.txt": b"A report.\n" * 200, "downloads/Papers/\u0928\u092e\u0938\u094d\u0924\u0947.txt": b"hello\n",
             "downloads/game.apk": b"PK\x03\x04 not a real app"}
    for i, (rel, data) in enumerate(sorted(files.items())):
        p = os.path.join(str(dest), *rel.split("/"))
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "wb") as f:
            f.write(data)
        t = 1700000000 + 86400 * i
        os.utime(p, (t, t))
    return str(dest)


class PhonePeer:
    def __init__(self, ferry, app, folder, close_after=None, busy=0, slow_hash=0.0, note=None):
        """`ferry`: the running ferry module (it is `__main__`)."""
        self.ferry, self.app = ferry, app
        self.close_after, self.busy, self.slow_hash, self.note = close_after, busy, slow_hash, note
        self.lock = threading.Lock()
        self.taken = 0                                  # uploads that were kept
        self.running = {}
        self.photos = os.path.realpath(os.path.join(folder, "photos"))
        self.roots = [fsguard.Root("photos", "Photos and videos", "link", self.photos),
                      fsguard.Root("downloads", "Downloads", "link", os.path.realpath(os.path.join(folder, "downloads")))]
        app.fsguard = fsguard.FsGuard(fsguard.RootsTable(lambda: self.roots), [])
        app.fsguard.system_drive = app.fsguard.home = app.fsguard.profiles_dir = None    # rules of a PC's drives

    # -- every request ------------------------------------------------------------------------------------------
    def handle(self, h, method, path):
        routes = {("GET", "info"): self.info, ("GET", "fs/roots"): self.places, ("GET", "fs/list"): self.listing,
                  ("GET", "fs/file"): self.file, ("GET", "fs/hash"): self.hash, ("GET", "fs/thumb"): self.thumb,
                  ("POST", "upload"): self.upload}
        fn = routes.get((method, path[len("/api/v1/"):] if path.startswith("/api/v1/") else ""))
        if fn is None:
            return self.no(h, 404, "not_found")
        with self.lock:
            closed = self.close_after is not None and self.taken >= self.close_after
        if closed:
            return self.no(h, 503, "closed")
        try:
            fn(h)
        except FsError as e:
            fsapi.send_error(h, e)

    @staticmethod
    def no(h, status, reason):
        h.close_connection = True
        h._error = h._error or reason
        h.send_json(status, {"result": "error", "reason": reason, "message": reason})

    def noted(self, j):
        return dict(j, note=self.note) if self.note else j

    def info(self, h):
        h.send_json(200, {"app": "ferry", "protocol": self.ferry.PROTOCOL, "version": self.ferry.VERSION,
                          "name": self.app.pc_name, "id": self.app.device_id, "device_type": "phone", "os": "android",
                          "capabilities": CAPABILITIES, "free_bytes": self.app.inbox.free_bytes(),
                          "time_ms": int(time.time() * 1000)})

    # -- looking --------------------------------------------------------------------------------------------------
    def places(self, h):
        h.send_json(200, self.noted({"roots": [{"id": r.id, "label": r.label, "kind": r.kind} for r in self.roots]}))

    def _media(self):
        """[(album, name, key, album key, entry)], as MediaStore would give it: only ids are unique."""
        g, out = self.app.fsguard, []
        albums = [e["name"] for e in g.listing("photos", [])["entries"] if e["kind"] == "folder"]
        for a, album in enumerate(albums):
            for e in g.listing("photos", [album])["entries"]:
                if e["kind"] != "folder":
                    out.append((album, e["name"], ("v%d" if e["name"].endswith(VIDEO) else "i%d") % (1000 + len(out)),
                                "b%d" % (a + 1), e))
        return albums, out

    def listing(self, h):
        root, parts = fsapi.location(h)
        if root != "photos":
            return fsapi.listing(h) if not self.note else h.send_json(200, self.noted(self.app.fsguard.listing(root, parts)))
        self.app.fsguard.check_parts(parts)
        albums, media = self._media()
        if not parts:
            rows = [dict(name="All", key="all", kind="folder", size=0, mtime_ms=0, thumb=False)]
            rows += [dict(name=a, key="b%d" % (i + 1), kind="folder", size=0, mtime_ms=0, thumb=False)
                     for i, a in enumerate(albums)]
        elif len(parts) == 1 and (parts[0] == "all" or parts[0] in [m[3] for m in media]):
            rows = [dict(m[4], key=m[2]) for m in media if parts[0] in ("all", m[3])]
            rows.sort(key=(lambda r: -r["mtime_ms"]) if h.q.get("sort") == "date" else (lambda r: r["name"].casefold()))
        else:
            raise fsguard.not_found()
        offset = max(0, fsapi._int(h.q.get("offset"), 0))
        limit = max(1, min(fsguard.LIST_LIMIT, fsapi._int(h.q.get("limit"), fsguard.LIST_LIMIT)))
        label = {"all": "All"}
        label.update({"b%d" % (i + 1): a for i, a in enumerate(albums)})
        h.send_json(200, self.noted({"path": ["Photos and videos"] + [label[p] for p in parts],
                                     "entries": rows[offset:offset + limit], "total": len(rows)}))

    def _by_key(self, h):
        """A key of `photos` becomes the file it stands for; the fs handlers read the request's path."""
        root, parts = fsapi.location(h)
        if root != "photos":
            return
        self.app.fsguard.check_parts(parts)
        hit = [m for m in self._media()[1] if len(parts) == 2 and m[2] == parts[1] and parts[0] in ("all", m[3])]
        if not hit:
            raise fsguard.not_found()
        h.path = "%s?root=photos&p=%s&p=%s" % (h.path.partition("?")[0], quote(hit[0][0], safe=""), quote(hit[0][1], safe=""))

    def file(self, h):
        self._by_key(h)
        fsapi.file(h, self.ferry.guess_type)

    def hash(self, h):
        self._by_key(h)
        if self.slow_hash:
            time.sleep(self.slow_hash)
        fsapi.hash_(h)

    def thumb(self, h):
        self._by_key(h)
        fsapi.thumb(h)

    # -- receiving --------------------------------------------------------------------------------------------------
    def upload(self, h):
        f, ip = self.ferry, h.client_address[0]
        length = h.content_length()
        if length is None:
            return self.no(h, 411, "bad_request")
        with self.lock:
            full = self.busy > 0 or self.running.get(ip, 0) >= PER_ADDRESS or sum(self.running.values()) >= TOTAL
            if self.busy > 0:
                self.busy -= 1
            if not full:
                self.running[ip] = self.running.get(ip, 0) + 1
        if full:
            return self.no(h, 503, "busy")
        try:
            if h.for_another_device():
                return
            name, size, mtime = h.q.get("name", ""), f.parse_int(h.q.get("size")), f.parse_int(h.q.get("mtime"))
            trailer = (h.headers.get(f.TRAILER_HEADER) or "").strip().lower() == "trailer"
            if not trailer or not name or size is None or size < 0 or size + f.TRAILER_LEN != length:
                return self.no(h, 400, "bad_request")
            if "root" in h.q or "p" in h.q:             # no folders to choose here (CP312)
                return self.no(h, 409, "bad_destination")
            free = self.app.inbox.free_bytes()
            if free is not None and free < size + f.DISK_MARGIN:
                return self.no(h, 507, "disk_full")
            try:
                res = self.app.inbox.receive(f._CountingReader(h.rfile, h), length, name, mtime, trailer=True)
            except f.HashMismatch:
                return self.no(h, 422, "hash_mismatch")
            except f.UploadAborted:
                h.close_connection = True
                h._error = "cut"
                return
            except f.DiskFull:
                return self.no(h, 507, "disk_full")
            with self.lock:
                self.taken += 1
            self._note(h, res)
            h.send_json(200, {"result": res["result"], "saved_as": res["saved_as"], "bytes": size, "verified": True,
                              "date_kept": True})
        finally:
            with self.lock:
                self.running[ip] -= 1

    def _note(self, h, res):
        """What a check on the host reads: who sent it, with which headers (generated files only)."""
        if self.app.reqlog is not None:
            self.app.reqlog.event("phone-peer got " + json.dumps({
                "result": res["result"], "saved_as": res["saved_as"], "to": h.headers.get("X-Ferry-To"),
                "batch": h.headers.get("X-Ferry-Batch"), "from": h.device,
                "type": h.headers.get("X-Ferry-Device-Type")}, sort_keys=True))
