"""2.3 Ph36 (CP309, plan §2.1): testdata/v2.3/fs-contract.json against the real PC program. The same file is run against
the phone-peer (Ph39) and against FsRoutes in Kotlin (Ph44); see its `format`."""
import hashlib
import http.client
import json
import os
import re
from urllib.parse import quote_from_bytes

import pytest

from fs_tree import guard_for, set_hidden
from helpers import ROOT, await_log

FILE = os.path.join(ROOT, "..", "testdata", "v2.3", "fs-contract.json")
RECORDS = os.path.join(ROOT, "..", "docs", "build", "2.3")
OTHER_ID = "00000000000000ff"

with open(FILE, encoding="utf-8") as _f:
    CONTRACT = json.load(_f)


def phase_done(phase):
    path = os.path.join(RECORDS, "ph%s.md" % phase)
    if not os.path.isfile(path):
        return False
    with open(path, encoding="utf-8") as f:
        return f.readline().strip().lower().startswith("status: done")


def make_contract_tree(tmp_path):
    """tmp/root as `tree` says, tmp/secret.txt beside it, tmp/inbox, tmp/outbox -> (root, links could be made)."""
    root = tmp_path / "root"
    for d in (root, tmp_path / "inbox", tmp_path / "outbox"):
        d.mkdir(parents=True, exist_ok=True)
    secret = tmp_path / "secret.txt"
    secret.write_text(CONTRACT["outside"], encoding="utf-8")
    links = True
    for item in CONTRACT["tree"]:
        p = root.joinpath(*item["path"])
        p.parent.mkdir(exist_ok=True)
        if item.get("link"):
            try:
                os.symlink(str(secret), str(p))
            except (OSError, NotImplementedError):
                links = False
            continue
        p.write_bytes(item["text"].encode("utf-8"))
        if item.get("hidden"):
            set_hidden(p)
    return root, links


def snapshot(folder):
    out = {}
    for base, dirs, names in os.walk(str(folder)):
        for n in dirs + names:
            p = os.path.join(base, n)
            st = os.lstat(p)
            data = None if os.path.isdir(p) or os.path.islink(p) else open(p, "rb").read()
            out[os.path.relpath(p, str(folder))] = (st.st_mtime_ns, data)
    return out


class Runner:
    """Sends the cases of one device (`pc` or `device`) and judges the answers."""

    def __init__(self, kind, port, root_id, own_id):
        self.kind, self.port, self.root_id, self.own_id = kind, port, root_id, own_id

    def fill(self, v, size=0):
        for k, x in (("{root}", self.root_id), ("{own_id}", self.own_id or ""), ("{other_id}", OTHER_ID),
                     ("{size}", str(size))):
            v = v.replace(k, x)
        return v

    def wanted(self, case):
        return [e for e in case["expect"] if self.kind in e["for"] and ("since" not in e or phase_done(e["since"]))]

    def send(self, case):
        body, headers = None, {}
        size = 0
        if "body" in case:
            body = case["body"]["text"].encode("utf-8")
            size = case.get("size", len(body))
            trailer = case["body"].get("trailer", "none")
            if trailer != "none":
                digest = hashlib.sha256(body).hexdigest()
                if trailer == "wrong":
                    digest = ("0" if digest[0] != "0" else "1") + digest[1:]
                body += digest.encode("ascii")
                headers["X-Ferry-Sha256"] = "trailer"
            if case.get("length", 0) is not None:
                headers["Content-Length"] = str(len(body))
            else:
                body = None                                 # nobody could read it: only the head is sent
        headers.update({k: self.fill(v) for k, v in case.get("headers", {}).items()})
        q = "&".join("%s=%s" % (k, quote_from_bytes(self.fill(v, size).encode("utf-8"), safe=""))
                     for k, v in case.get("query", []))
        q = self.fill(case["raw_query"]) if "raw_query" in case else q
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            c.putrequest(case["method"], case["path"] + ("?" + q if q else ""), skip_host="Host" in headers,
                         skip_accept_encoding=True)
            for k, v in headers.items():
                c.putheader(k, v)
            c.endheaders()
            if body:
                try:
                    c.send(body)
                except OSError:                             # refused early: the answer is there already
                    pass
            r = c.getresponse()
            return r, r.read()
        finally:
            c.close()

    def problems(self, case):
        """[] = the answer is what the contract says; not sent at all when nothing is expected of this device."""
        wanted = self.wanted(case)
        if not wanted:
            return []
        r, data = self.send(case)
        try:
            j = json.loads(data.decode("utf-8"))
        except ValueError:
            j = None
        out = []
        for e in wanted:
            out += ["%s: %s" % (case["what"], p) for p in self.judge(e, r, data, j)]
        return out

    def judge(self, e, r, data, j):
        def one_of(v, allowed):
            return v in (allowed if isinstance(allowed, list) else [allowed])
        got = j if isinstance(j, dict) else {}
        out = []
        if not one_of(r.status, e["status"]):
            return ["status %d, wanted %s (%r)" % (r.status, e["status"], data[:200])]
        if "reason" in e and not one_of(got.get("reason"), e["reason"]):
            out.append("reason %r, wanted %s" % (got.get("reason"), e["reason"]))
        out += ["%s = %r, wanted %r" % (k, got.get(k), v) for k, v in e.get("json", {}).items() if got.get(k) != v]
        out += ["%s is missing" % k for k in e.get("json_has", []) if k not in got]
        out += ["%s must not be there" % k for k in e.get("json_lacks", []) if k in got]
        out += ["%s = %r" % (k, got.get(k)) for k, rx in e.get("json_match", {}).items()
                if not re.search(rx, str(got.get(k)))]
        out += ["%s lacks %s" % (k, x) for k, xs in e.get("list_has", {}).items() for x in xs if x not in got.get(k, [])]
        if "names" in e and [x["name"] for x in got.get("entries", [])] != e["names"]:
            out.append("entries %s" % [x["name"] for x in got.get("entries", [])])
        if e.get("root_listed") and self.root_id not in [x["id"] for x in got.get("roots", [])]:
            out.append("the place isn't listed")
        if "body" in e and data != e["body"].encode("utf-8"):
            out.append("body %r" % data[:200])
        out += ["header %s = %r" % (k, r.getheader(k)) for k, v in e.get("header", {}).items() if r.getheader(k) != v]
        out += ["header %s is missing" % k for k in e.get("header_has", []) if not r.getheader(k)]
        if CONTRACT["outside"].encode() in data:
            out.append("the file outside came out")
        return out


@pytest.fixture
def pc(srv, tmp_path):
    root, links = make_contract_tree(tmp_path / "t")
    guard = guard_for(tmp_path, root)                       # its inbox is the server's own (Ph38: `loc`)
    guard.system_drive = guard.home = guard.profiles_dir = None
    srv.app.fsguard = guard
    srv.root, srv.links = root, links
    srv.app.device_id = "0123456789abcdef"                   # what main() gives it (names.this_device_id)
    st, info = srv.json("GET", "/api/v1/info")
    srv.runner = Runner("pc", srv.port, "T", info.get("id"))
    return srv


def test_browsing(pc):
    """Clauses 6, 10 and 11 of rule 0: only what the place holds, no way out, and nothing is changed by any call."""
    before = snapshot(pc.root)
    problems = []
    for case in CONTRACT["browse"]:
        if case.get("needs") == "link" and not pc.links:
            continue
        problems += pc.runner.problems(case)
    assert problems == []
    assert snapshot(pc.root) == before and list(pc.inbox.iterdir()) == []


def test_uploads(pc):
    problems = []
    for case in CONTRACT["upload"]:
        judged = bool(pc.runner.wanted(case))
        problems += pc.runner.problems(case)
        if not judged:
            continue
        for name, text in case.get("keeps", {}).items():
            if (pc.inbox / name).read_bytes() != text.encode("utf-8"):
                problems.append("%s: %s has other content" % (case["what"], name))
        problems += ["%s: %s was kept" % (case["what"], n) for n in case.get("absent", []) if (pc.inbox / n).exists()]
    assert problems == []
    assert [n for n in os.listdir(str(pc.inbox)) if n.startswith(".ferry-") or n.endswith(".part")] == []
    assert (pc.root.parent / "secret.txt").read_text(encoding="utf-8") == CONTRACT["outside"]
    assert not any("Traceback" in ln for ln in await_log(pc))


def test_a_wrong_answer_is_noticed(pc):
    """The runner itself: a contract that doesn't fit gives one problem per difference."""
    case = {"what": "x", "method": "GET", "path": "/api/v1/fs/list", "query": [["root", "{root}"]], "expect": [
        {"for": ["pc"], "status": 200, "json": {"total": 99}, "names": ["a"], "json_has": ["nope"], "body": "x",
         "header": {"ETag": "1"}, "json_match": {"total": "^x$"}, "json_lacks": ["path"], "list_has": {"path": ["q"]}},
        {"for": ["pc"], "status": [404, 405]}, {"for": ["device"], "status": 500}]}
    assert len(pc.runner.problems(case)) == 9
    assert pc.runner.problems(dict(case, expect=[{"for": ["device"], "status": 500}])) == []


def test_the_file_covers_both_kinds_and_every_code():
    cases = CONTRACT["browse"] + CONTRACT["upload"]
    names = [c["what"] for c in cases]
    assert len(names) == len(set(names)) and len(cases) > 80
    assert {"browse", "upload", "tree", "outside", "format"} <= set(CONTRACT)
    for kind in ("pc", "device"):
        got = set()
        for c in cases:
            for e in c["expect"]:
                if kind in e["for"]:
                    got |= set(e["reason"] if isinstance(e.get("reason"), list) else [e.get("reason")])
        assert {"bad_request", "not_found", "no_such_root", "bad_destination", "wrong_device", "hash_mismatch",
                "origin"} <= got, kind
