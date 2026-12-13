"""2.2 Ph25b (X3, S2, S3, design §8.3, M206, M3): uploads and check-batch into a chosen folder (root/p). Dedup,
"already on the PC" and never-overwrite work per destination folder; refused destinations and names get 409."""
import hashlib
import json
import os
import threading
from urllib.parse import quote

import pytest

import ferry
from fs_tree import guard_for, make_tree


@pytest.fixture
def fsrv(srv, tmp_path):
    root, _ = make_tree(tmp_path)
    (root / "Startup").mkdir()
    guard = guard_for(tmp_path, root)
    guard.system_drive = guard.home = None
    srv.app.fsguard = guard
    srv.root = root
    srv.outside = tmp_path / "outside"
    return srv


def dest_q(root, parts):
    return "&root=%s" % quote(root) + "".join("&p=%s" % quote(p) for p in parts) if root is not None else ""


def up(s, name, data, root=None, parts=(), mtime=1700000000000, trailer=False, extra=""):
    q = "name=%s&size=%d&mtime=%d" % (quote(name), len(data), mtime) + dest_q(root, parts) + extra
    body = data + (hashlib.sha256(data).hexdigest().encode() if trailer else b"")
    h = {"Content-Length": str(len(body))}
    if trailer:
        h[ferry.TRAILER_HEADER] = "trailer"
    r, d = s.req("POST", "/api/v1/upload?" + q, body=body, headers=h)
    return r.status, json.loads(d.decode("utf-8"))


def batch(s, files, root=None, parts=()):
    body = json.dumps({"files": [{"name": n, "size": sz, "mtime": mt} for n, sz, mt in files]}).encode()
    r, d = s.req("POST", "/api/v1/check-batch?" + dest_q(root, parts).lstrip("&"), body=body,
                 headers={"Content-Type": "application/json"})
    return r.status, json.loads(d.decode("utf-8"))


def test_capability_dest(fsrv):
    st, j = fsrv.json("GET", "/api/v1/info")
    assert "dest" in j["capabilities"]


def test_upload_into_chosen_folder(fsrv):
    st, j = up(fsrv, "IMG_1.jpg", b"one", "T", ["Photos", "2024"], trailer=True)
    assert st == 200 and j["result"] == "saved" and j["verified"] is True
    assert (fsrv.root / "Photos" / "2024" / "IMG_1.jpg").read_bytes() == b"one"
    assert not (fsrv.inbox / "IMG_1.jpg").exists()
    assert not [n for n in os.listdir(str(fsrv.root / "Photos" / "2024")) if n.startswith(".ferry-")]


def test_dedup_and_never_overwrite_per_folder(fsrv):
    assert up(fsrv, "a.jpg", b"same", "T", ["Docs"])[1]["result"] == "saved"
    assert up(fsrv, "a.jpg", b"same", "T", ["Docs"])[1]["result"] == "skipped"           # already there
    st, j = up(fsrv, "a.jpg", b"different", "T", ["Docs"])
    assert j["result"] == "renamed" and j["saved_as"] == "a (1).jpg"
    assert (fsrv.root / "Docs" / "a.jpg").read_bytes() == b"same"
    # the same file into another folder is a new file there (per-folder rules), the inbox is untouched
    assert up(fsrv, "a.jpg", b"same", "T", ["Photos"])[1]["result"] == "saved"
    assert up(fsrv, "a.jpg", b"same")[1]["result"] == "saved"
    assert (fsrv.inbox / "a.jpg").read_bytes() == b"same"


def test_existing_file_never_overwritten(fsrv):
    st, j = up(fsrv, "notes.txt", b"new text", "T", ["Docs"])
    assert j["result"] == "renamed" and (fsrv.root / "Docs" / "notes.txt").read_bytes() == b"hello notes\n"


def test_check_batch_per_folder(fsrv):
    up(fsrv, "b.jpg", b"bbb", "T", ["Photos"], mtime=1700000000000)
    st, j = batch(fsrv, [("b.jpg", 3, 1700000000000), ("c.jpg", 5, 1700000000000)], "T", ["Photos"])
    assert st == 200 and [r["duplicate"] for r in j["results"]] == ["b.jpg", None]
    st, j = batch(fsrv, [("b.jpg", 3, 1700000000000)])                    # the inbox doesn't have it
    assert [r["duplicate"] for r in j["results"]] == [None]
    st, j = batch(fsrv, [("b.jpg", 3, 1700000000000)], "T", ["Blocked"])
    assert st == 409 and j["reason"] == "bad_destination"


@pytest.mark.parametrize("root,parts", [("T", ["Blocked"]), ("T", ["Users", "bob"]), ("T", ["Users", "bob", "AppData"]),
                                        ("T", ["Startup"]), ("T", ["nope"]), ("Q", []), ("T", [".."]),
                                        ("T", ["link_out"]), ("T", ["Docs", "notes.txt"]), ("", ["Photos"]),
                                        ("T", ["a/b"])])
def test_refused_destination_409_nothing_written(fsrv, root, parts):
    before = {d: sorted(os.listdir(str(d))) for d in (fsrv.inbox, fsrv.outside, fsrv.root / "Blocked")}
    st, j = up(fsrv, "x.jpg", b"data", root, parts)
    assert st == 409 and j["reason"] == "bad_destination" and j["message"]
    assert {d: sorted(os.listdir(str(d))) for d in before} == before        # no silent redirect to the inbox


def test_program_names_only_into_inbox(fsrv):
    st, j = up(fsrv, "setup.exe", b"MZ", "T", ["Docs"])
    assert st == 409 and j["reason"] == "bad_name"
    assert j["text"] == "Ferry only puts programs and scripts into the Ferry inbox." == j["message"]
    assert not (fsrv.root / "Docs" / "setup.exe").exists()
    for n in ("run.BAT", "x.lnk", "tool.py", "app.appref-ms", "evil.exe."):
        assert up(fsrv, n, b"x", "T", ["Docs"])[0] == 409, n
    assert up(fsrv, "setup.exe", b"MZ")[1]["result"] == "saved"                     # Ferry inbox: allowed
    assert up(fsrv, "setup.exe", b"MZ", "outbox", [])[1]["result"] == "saved"
    assert up(fsrv, "Ferry.apk", b"PK", "T", ["Docs"])[1]["result"] == "renamed"    # APKs are not programs here


@pytest.mark.parametrize("name", ["desktop.ini", "autorun.inf", "AutoRun.INF"])
def test_desktop_ini_never(fsrv, name):
    for root, parts in ((None, ()), ("outbox", []), ("T", ["Photos"])):
        st, j = up(fsrv, name, b"[x]", root, parts)
        assert st == 409 and j["reason"] == "bad_name"
    assert not (fsrv.inbox / name).exists()


def test_inbox_subfolder_keeps_inbox_rules(fsrv):
    """M3 per-phone folder: <inbox>/<phone>; programs are fine there (root kind inbox)."""
    (fsrv.inbox / "Pixel").mkdir()
    st, j = up(fsrv, "tool.exe", b"MZ", "inbox", ["Pixel"])
    assert st == 200 and (fsrv.inbox / "Pixel" / "tool.exe").exists()


def test_readable_line_names_the_folder(fsrv):
    up(fsrv, "IMG_9.jpg", b"nine", "T", ["Photos"], trailer=True)
    lines = fsrv.log_lines()
    saved = [ln for ln in lines if "\tEVENT\t" in ln and "saved IMG_9.jpg" in ln]
    assert saved and "to Test disk (T:) › Photos" in saved[0] and "· verified ·" in saved[0]


def test_chosen_folder_listed_for_temp_cleanup(fsrv):
    up(fsrv, "t.jpg", b"t", "T", ["Photos"])
    with open(str(fsrv.data / ferry.TEMP_FOLDERS_NAME), encoding="utf-8") as f:
        folders = json.load(f)["folders"]
    assert os.path.normcase(os.path.realpath(str(fsrv.root / "Photos"))) in [os.path.normcase(x) for x in folders]
    up(fsrv, "inbox-only.jpg", b"i")
    with open(str(fsrv.data / ferry.TEMP_FOLDERS_NAME), encoding="utf-8") as f:
        assert len(json.load(f)["folders"]) == 1                            # the Ferry inbox is cleaned anyway


def test_folder_gone_after_check_is_409(fsrv):
    (fsrv.root / "Gone").mkdir()
    assert up(fsrv, "g.jpg", b"g", "T", ["Gone"])[0] == 200
    os.remove(str(fsrv.root / "Gone" / "g.jpg"))
    os.rmdir(str(fsrv.root / "Gone"))
    st, j = up(fsrv, "g2.jpg", b"g", "T", ["Gone"])                         # cached check, .part creation fails
    assert st == 409 and j["reason"] == "bad_destination"
    assert not (fsrv.root / "Gone").exists()                                # never re-created


def test_inbox_lru_of_16(fsrv):
    for i in range(20):
        (fsrv.root / ("F%02d" % i)).mkdir()
        assert up(fsrv, "x.jpg", b"x", "T", ["F%02d" % i])[0] == 200
    assert len(fsrv.app.dest_inboxes) == ferry.DEST_INBOXES


def test_two_phones_same_name_same_folder(fsrv):
    """Design §6.6/M3: two phones sending at once into one folder, same names → both kept, renamed."""
    results = []

    def send(data):
        results.append(up(fsrv, "IMG_SAME.jpg", data, "T", ["Photos"]))
    ts = [threading.Thread(target=send, args=(bytes([65 + i]) * (200000 + i),)) for i in range(4)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    assert all(st == 200 for st, _ in results)
    names = sorted(j["saved_as"] for _, j in results)
    assert names == ["IMG_SAME (1).jpg", "IMG_SAME (2).jpg", "IMG_SAME (3).jpg", "IMG_SAME.jpg"]
    sizes = sorted(os.path.getsize(str(fsrv.root / "Photos" / n)) for n in names)
    assert sizes == [200000, 200001, 200002, 200003]
