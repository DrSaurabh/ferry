"""Ferry 2.2 Ph31 (plan §4.7): release.yml's check that the PC updater (pc/updater.py) accepts what it publishes.

    python pc/tools/release_check.py <assets dir> <version> [--api release.json]

Without --api: SHA256SUMS has the zip's line, and updater.stage() unpacks Ferry/app-<version>/ (version.json,
zip-slip rules, limits) into a temporary install folder. With --api (the release as the GitHub API lists it):
updater.check_latest() reads that JSON and updater.download_verify() fetches every byte through a fake opener that
serves the local assets at their browser_download_url, so the digest and SHA256SUMS checks run exactly as on a PC.
"""
from __future__ import annotations

import io
import json
import os
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))

import updater  # noqa: E402


class _Resp(io.BytesIO):
    def __init__(self, data: bytes, url: str):
        super().__init__(data)
        self.url = url

    def geturl(self) -> str:
        return self.url


class LocalOpener:
    def __init__(self, routes):
        self.routes = routes

    def open(self, req, timeout=None):
        return _Resp(self.routes[req.full_url], req.full_url)


def check(assets: str, version: str, api: str = None) -> list:
    zip_name = "Ferry-PC-%s.zip" % version
    zip_path = os.path.join(assets, zip_name)
    with open(os.path.join(assets, "SHA256SUMS"), encoding="utf-8") as f:
        sums = f.read()
    if updater.sums_line(sums, zip_name) is None:
        raise SystemExit("SHA256SUMS has no line for %s" % zip_name)
    notes = []
    with tempfile.TemporaryDirectory() as tmp:
        app = updater.stage(zip_path, tmp, version)
        notes.append("stage ok: %d files in %s" % (sum(len(f) for _, _, f in os.walk(app)), os.path.basename(app)))
    if api:
        with open(api, encoding="utf-8") as f:
            rel = json.load(f)
        if not rel:
            raise SystemExit("the release is not listed by the API")
        rel["tag_name"] = "v" + version          # a dry-run draft carries a -dryrun tag
        routes = {updater.LATEST_URL: json.dumps(rel).encode()}
        for a in rel.get("assets", []):
            with open(os.path.join(assets, a["name"]), "rb") as f:
                data = f.read()
            if a.get("size") != len(data):
                raise SystemExit("asset %s: size %s, local %d" % (a["name"], a.get("size"), len(data)))
            routes[a["browser_download_url"]] = data
        r = updater.check_latest(LocalOpener(routes))
        if r.version != version or r.zip_name != zip_name:
            raise SystemExit("the updater read %s / %s" % (r.version, r.zip_name))
        notes.append("digest from the API: %s" % ("yes" if r.digest else "NO (the updater uses SHA256SUMS only, "
                                                  "and installs only on a click)"))
        with tempfile.TemporaryDirectory() as tmp:
            updater.download_verify(r, tmp, LocalOpener(routes))
        notes.append("download_verify ok")
    return notes


def main(argv=None) -> int:
    argv = sys.argv[1:] if argv is None else argv
    api = None
    if "--api" in argv:
        i = argv.index("--api")
        api = argv[i + 1]
        argv = argv[:i] + argv[i + 2:]
    for line in check(argv[0], argv[1], api):
        print("release_check: " + line)
    return 0


if __name__ == "__main__":
    sys.exit(main())
