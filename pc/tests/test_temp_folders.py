"""2.2 Ph25b (CP229, H181, S2): a send into a chosen folder that is cut off by a PC crash leaves no .ferry-*.part
there after the next start; the folder list lives in data/temp-folders.json; nothing else is touched."""
import json
import os
import pathlib
import shutil
import socket
import tempfile
import time

import pytest

import ferry
from helpers import FerryProcess


def test_add_is_atomic_and_once(tmp_path):
    tf = ferry.TempFolders(str(tmp_path / "data" / ferry.TEMP_FOLDERS_NAME))
    tf.add("/a")
    tf.add("/a")
    tf.add("/b")
    assert json.loads((tmp_path / "data" / ferry.TEMP_FOLDERS_NAME).read_text())["folders"] == ["/a", "/b"]
    assert not [n for n in os.listdir(str(tmp_path / "data")) if n.endswith(".tmp")]
    assert ferry.TempFolders(tf.path).folders == ["/a", "/b"]


def test_cleanup_removes_only_part_files(tmp_path):
    f = tmp_path / "Chosen"
    f.mkdir()
    (f / ".ferry-abc.part").write_bytes(b"half")
    (f / ".ferry-keep.txt").write_bytes(b"not a temp")
    (f / "photo.part").write_bytes(b"someone else's")
    (f / "IMG.jpg").write_bytes(b"photo")
    (f / ".ferry-dir.part").mkdir()                          # a folder with a temp name is never removed
    tf = ferry.TempFolders(str(tmp_path / "data" / ferry.TEMP_FOLDERS_NAME))
    tf.add(str(f))
    tf.add(str(tmp_path / "gone"))
    again = ferry.TempFolders(tf.path)
    assert again.cleanup() == 1
    assert sorted(os.listdir(str(f))) == [".ferry-dir.part", ".ferry-keep.txt", "IMG.jpg", "photo.part"]
    assert ferry.TempFolders(tf.path).folders == []          # dropped from the list


@pytest.mark.parametrize("bad", ["", "{", "[]", '{"folders": 5}', '{"folders": [1, null, "/x"]}'])
def test_bad_list_file_is_harmless(tmp_path, bad):
    p = tmp_path / ferry.TEMP_FOLDERS_NAME
    p.write_text(bad)
    tf = ferry.TempFolders(str(p))
    assert tf.folders in ([], ["/x"])
    tf.cleanup()


@pytest.fixture
def tree_dir(tmp_path):
    """The fixture folder. On Windows the pytest temp folder is inside the profile's AppData, which Ferry refuses as a
    destination (rule 0), so the tree goes into the CI workspace there."""
    if os.name != "nt":
        yield tmp_path / "tree"
        return
    ws = os.environ.get("GITHUB_WORKSPACE")
    if not ws:
        pytest.skip("Windows: needs a folder outside AppData (CI workspace)")
    d = tempfile.mkdtemp(prefix="ferry-tree-", dir=ws)
    yield pathlib.Path(d) / "tree"
    shutil.rmtree(d, ignore_errors=True)


def test_crash_mid_upload_then_restart(tmp_path, tree_dir, monkeypatch):
    monkeypatch.setenv("FERRY_CI", "1")
    tree = tree_dir
    photos = tree / "Photos"
    photos.mkdir(parents=True)
    (photos / "old.jpg").write_bytes(b"old photo")
    p = FerryProcess(tmp_path, "--fs-test-root", str(tree), "--discovery-port=off")
    try:
        st, j = p.json("GET", "/api/v1/fs/roots")
        assert "T" in [r["id"] for r in j["roots"]]
        s = socket.create_connection(("127.0.0.1", p.port), timeout=10)
        size = 5 << 20
        s.sendall(("POST /api/v1/upload?name=big.jpg&size=%d&mtime=1700000000000&root=T&p=Photos HTTP/1.0\r\n"
                   "Host: 127.0.0.1\r\nContent-Length: %d\r\n\r\n" % (size, size)).encode() + b"x" * (1 << 20))
        deadline = time.time() + 10
        while time.time() < deadline and not [n for n in os.listdir(str(photos)) if n.endswith(".part")]:
            time.sleep(0.05)
        assert [n for n in os.listdir(str(photos)) if n.startswith(".ferry-") and n.endswith(".part")]
        p.p.kill()                                           # the PC dies mid-upload: no clean-up runs
        p.p.wait(10)
        s.close()
        assert [n for n in os.listdir(str(photos)) if n.endswith(".part")]
        listed = json.loads((tmp_path / "data" / ferry.TEMP_FOLDERS_NAME).read_text())["folders"]
        assert os.path.realpath(str(photos)) in listed
    finally:
        p.close()
    p2 = FerryProcess(tmp_path, "--fs-test-root", str(tree), "--discovery-port=off")
    try:
        assert p2.json("GET", "/api/v1/info")[0] == 200
        assert sorted(os.listdir(str(photos))) == ["old.jpg"]
        assert (photos / "old.jpg").read_bytes() == b"old photo"
        assert json.loads((tmp_path / "data" / ferry.TEMP_FOLDERS_NAME).read_text())["folders"] == []
    finally:
        p2.close()
