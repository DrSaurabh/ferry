"""2.3 Ph39 (CP313, CP320, plan 4.3): the peer that plays a phone, as a real process, against the shared contract and
against peer.py; and the script of the emulator jobs (tools/peer_ci.py)."""
import io
import json
import os
import re
import subprocess
import sys

import pytest

import ferry
import peer
from helpers import ROOT, await_log, start_ferry_process
from test_fs_contract import CONTRACT, Runner, make_contract_tree, snapshot
from test_package_v22 import load_package

sys.path.insert(0, os.path.join(ROOT, "tools"))
import phone_peer  # noqa: E402

ID, OWN = "dddddddddddddddd", {"id": "aaaaaaaaaaaaaaaa", "name": "Study"}


@pytest.fixture
def phone(tmp_path, monkeypatch):
    monkeypatch.setenv("FERRY_CI", "1")
    monkeypatch.setattr(peer, "PAUSES_S", (0.05, 0.05, 0.05))
    monkeypatch.setattr(peer, "BUSY_S", 0.05)
    made = []

    def start(*extra, tree=None):
        d = tmp_path / ("p%d" % len(made))
        d.mkdir()
        tree = tree or phone_peer.phone_tree(d / "tree")
        p = start_ferry_process(d, "--port=0", "--discovery-port=0", "--device-type", "phone", "--test-id", ID,
                                "--fs-test-root", str(tree), *extra)
        p.client = peer.PeerClient(peer.Peer(ID, "", "phone", "127.0.0.1", p.port, "", ()), OWN, lambda ip: True)
        made.append(p)
        return p
    yield start
    for p in made:
        p.close()


def sent(p, n, total=9, data=b"abc", name=None):
    return p.client.send(io.BytesIO(data), len(data), name or "f%d.txt" % n, 1700000000000, "ab;%d;%d" % (n, total))


def test_the_contract(phone, tmp_path):
    """The `device` side of fs-contract.json: what the phone itself (FsRoutes) must answer, too."""
    root, links = make_contract_tree(tmp_path / "t")
    os.rename(str(root), str(root.parent / "downloads"))
    root = root.parent / "downloads"
    (root.parent / "photos").mkdir()
    p = phone(tree=root.parent)
    runner = Runner("device", p.port, "downloads", ID)
    before, problems = snapshot(root), []
    for case in CONTRACT["browse"]:
        if case.get("needs") != "link" or links:
            problems += runner.problems(case)
    assert problems == [] and snapshot(root) == before and os.listdir(str(p.inbox)) == []
    for case in CONTRACT["upload"]:
        judged = bool(runner.wanted(case))
        problems += runner.problems(case)
        if judged:
            problems += ["%s: %s" % (case["what"], n) for n, text in case.get("keeps", {}).items()
                         if (p.inbox / n).read_bytes() != text.encode()]
            problems += ["%s: %s was kept" % (case["what"], n) for n in case.get("absent", []) if (p.inbox / n).exists()]
    assert problems == []


def test_it_answers_as_a_phone(phone):
    p = phone()
    j = p.client.info()
    assert (j["device_type"], j["id"], j["capabilities"]) == ("phone", ID, ["fs", "upload", "sha256_trailer"])
    assert not {"app_version_code", "inbox_label", "outbox_label"} & set(j)
    r = [x for x in p.lines if x.startswith("FERRY_READY")]
    assert r and p.discovery
    for path in ("/", "/app", "/local/", "/local/status", "/api/v1/outbox", "/api/v1/check", "/api/v1/pc-bundle", "/tv"):
        assert p.req("GET", path)[0].status == 404, path
    for path in ("/api/v1/logs", "/api/v1/check-batch", "/local/settings", "/api/v1/fs/mkdir"):
        assert p.req("POST", path, b"{}")[0].status == 404, path


def test_found_by_a_search(phone):
    p = phone()
    d, = peer.discover(OWN["id"], [("127.0.0.1", "127.0.0.1")], 0.8, lambda ip: ip == "127.0.0.1", port=p.discovery)
    assert (d.id, d.type, d.name, d.port) == (ID, "phone", phone_peer.NAME, p.port)


def test_keys_are_not_names(phone):
    p = phone()
    assert [r["id"] for r in p.client.get_json("fs/roots", None)["roots"]] == ["photos", "downloads"]
    top = p.client.get_json("fs/list", {"root": "photos", "parts": []})["entries"]
    assert [e["name"] for e in top] == ["All", "Camera", "Trip & 海"] and top[0]["key"] == "all"
    every = p.client.get_json("fs/list", {"root": "photos", "parts": ["all"]}, sort="date")["entries"]
    same = [e for e in every if e["name"] == "IMG_0001.jpg"]
    assert len(same) == 2 and same[0]["key"] != same[1]["key"] and all(e["key"] != e["name"] for e in every)
    got = []
    for e in same:
        with p.client.open("fs/file", {"root": "photos", "parts": ["all", e["key"]]}) as r:
            got.append(r.read())
        assert p.client.file_hash({"root": "photos", "parts": ["all", e["key"]]}, 1)["size"] == len(got[-1])
    assert got[0] != got[1]
    for parts in (["all", "IMG_0001.jpg"], ["Camera", "IMG_0001.jpg"], ["b2", "i1000"], ["all", "i9999"], ["b9"],
                  ["all", "i1000", "x"], ["all"]):
        with pytest.raises(peer.PeerError) as e:
            p.client.open("fs/file", {"root": "photos", "parts": parts})
        assert e.value.detail == "not_found", parts
    with pytest.raises(peer.PeerError) as e:
        p.client.get_json("fs/list", {"root": "photos", "parts": ["b9"]})
    assert e.value.detail == "not_found"


def test_what_arrives(phone):
    p = phone()
    assert sent(p, 1)["date_kept"] is True and "loc" not in sent(p, 2)
    line = next(ln for ln in await_log(p.port, p.log_path) if "phone-peer got" in ln)
    j = json.loads(re.search(r"\{.*\}", line).group())
    assert j == {"batch": "ab;1;9", "from": "Study", "result": "saved", "saved_as": "f1.txt", "to": ID, "type": "pc"}
    with pytest.raises(peer.PeerError) as e:
        p.client.send(io.BytesIO(b"x"), 1, "x", None, "ab;1;1", {"root": "downloads", "parts": []})
    assert e.value.detail == "bad_destination"


def test_it_closes_in_the_middle_of_a_batch(phone):
    p = phone("--test-close-after=2")
    assert [sent(p, n)["result"] for n in (1, 2)] == ["saved", "saved"]
    with pytest.raises(peer.PeerError) as e:
        sent(p, 3)
    assert e.value.reason == "closed" and sorted(os.listdir(str(p.inbox))) == ["f1.txt", "f2.txt"]


def test_busy_goes_by(phone):
    assert sent(phone("--test-busy=3"), 1)["result"] == "saved"
    with pytest.raises(peer.PeerError) as e:
        sent(phone("--test-busy=4"), 1)
    assert e.value.reason == "busy"


def test_a_full_phone(phone):
    p = phone("--test-free-bytes=1000")
    with pytest.raises(peer.PeerError) as e:
        sent(p, 1)
    assert e.value.reason == "disk_full" and os.listdir(str(p.inbox)) == []


def test_slow_hash_wrong_hash_and_note(phone, tmp_path):
    p = phone("--test-slow-hash=0.5", "--test-flip-hash=1", "--test-note=partial")
    assert p.client.get_json("fs/roots", None)["note"] == "partial"
    assert p.client.get_json("fs/list", {"root": "downloads", "parts": []})["note"] == "partial"
    app = ferry.AppContext(inbox=ferry.Inbox(str(tmp_path / "mine")))
    it = {"root": "downloads", "parts": ["report.txt"], "name": "report.txt", "size": 2000, "mtime_ms": 1600000000000}
    res = peer.fetch(p.client, it, lambda *a: ferry.receive_from_peer(app, *a), lambda n: None, lambda: False)
    assert res["result"] == "saved" and os.listdir(str(tmp_path / "mine")) == ["report.txt"]


@pytest.mark.parametrize("args,ok", [
    (["--device-type", "phone", "--test-id", ID, "--fs-test-root", "x"], True), (["--device-type", "phone"], False),
    (["--device-type", "tv"], False), (["--test-busy", "1"], False), (["--test-peers", "10.0.2.2:8766,127.0.0.1:1"], True),
    (["--test-peers", "home.example:1"], False), (["--test-peers", "1.2.3.4"], False)])
def test_flags(args, ok, monkeypatch, capsys):
    monkeypatch.setenv("FERRY_CI", "1")
    if not ok:
        with pytest.raises(SystemExit):
            ferry.parse_args(args)
        return
    a = ferry.parse_args(args)
    assert a.test_peers in (None, [("10.0.2.2", 8766), ("127.0.0.1", 1)])
    monkeypatch.delenv("FERRY_CI")
    with pytest.raises(SystemExit):
        ferry.parse_args(args)
    assert "test switch" in capsys.readouterr().err


def test_the_check_script(phone):
    p = phone()
    run = [sys.executable, os.path.join(ROOT, "tools", "peer_ci.py")]
    to = "127.0.0.1:%d" % p.port
    out = subprocess.run(run + ["browse", to, "--min", "11"], capture_output=True, text=True, timeout=60)
    assert out.returncode == 0 and "type=phone folders=6 files=11 " in out.stdout, out.stdout + out.stderr
    out = subprocess.run(run + ["send", "3", to], capture_output=True, text=True, timeout=60)
    assert out.returncode == 0 and "results=saved,saved,saved ok" in out.stdout and len(os.listdir(str(p.inbox))) == 3
    out = subprocess.run(run + ["browse", to, "--min", "99"], capture_output=True, text=True, timeout=60)
    assert out.returncode == 1 and "wanted 99" in out.stderr
    p.close()
    out = subprocess.run(run + ["send", "1", to], capture_output=True, text=True, timeout=60)
    assert out.returncode == 1 and "nobody" in out.stderr


def test_not_in_the_users_program():
    names = load_package().USER_FILES
    assert "peer.py" in names and not [n for n in names if "phone_peer" in n or "peer_ci" in n]
