"""2.2 Ph25b (X5, S3, design §8.4): GET /api/v1/fs/search - case-insensitive substring on names; the walk skips
everything the guard skips (hidden, blocked, profile AppData/dot-folders, symlinks, junctions) and has limits."""
import os
from urllib.parse import quote

import pytest

import fsguard
from fs_tree import SECRET_NAMES, guard_for, make_tree


@pytest.fixture
def tree(tmp_path):
    root, _ = make_tree(tmp_path)
    (root / "Docs" / "Holiday notes.txt").write_bytes(b"x")
    (root / "Photos" / "2024" / "HOLIDAY.jpg").write_bytes(b"x")
    (root / "Photos" / "Holiday folder").mkdir()
    (root / "Blocked" / "holiday.txt").write_bytes(b"secret")
    (root / "Users" / "bob" / "AppData" / "holiday.txt").write_bytes(b"secret")
    (tmp_path / "outside" / "holiday.txt").write_bytes(b"secret")
    g = guard_for(tmp_path, root)
    return g, root


def test_finds_case_insensitive_with_parts(tree):
    g, root = tree
    res = g.search("T", [], "holiday")
    found = sorted(tuple(r["parts"]) for r in res["results"])
    assert found == [("Docs", "Holiday notes.txt"), ("Photos", "2024", "HOLIDAY.jpg"), ("Photos", "Holiday folder")]
    assert res["truncated"] is False
    kinds = {r["name"]: r["kind"] for r in res["results"]}
    assert kinds == {"Holiday notes.txt": "text", "HOLIDAY.jpg": "photo", "Holiday folder": "folder"}
    for r in res["results"]:                                   # every result is a location fs/list accepts
        g.resolve("T", r["parts"])


def test_search_below_a_folder(tree):
    g, _ = tree
    res = g.search("T", ["Photos"], "HOLI")
    assert sorted(r["name"] for r in res["results"]) == ["HOLIDAY.jpg", "Holiday folder"]
    assert all(r["parts"][0] == "Photos" for r in res["results"])


@pytest.mark.parametrize("q", ["secret", "id", "x.txt", "h.txt", "link", "junction", "ssh", "AppData", "Blocked",
                               "desktop", "thumbs", "Recycle", "Volume", "hidden"])
def test_never_finds_what_the_guard_hides(tree, q):
    g, _ = tree
    names = [r["name"] for r in g.search("T", [], q)["results"]]
    assert not set(names) & set(SECRET_NAMES + ["id", "x.txt", "h.txt", "secret.txt"]), names


def test_limits(tree):
    g, root = tree
    big = root / "Many"
    big.mkdir()
    for i in range(30):
        (big / ("match-%02d.txt" % i)).write_bytes(b"")
    res = g.search("T", [], "match", max_results=10)
    assert len(res["results"]) == 10 and res["truncated"] is True
    res = g.search("T", [], "match", max_folders=1)            # only the root folder walked
    assert res["results"] == [] and res["truncated"] is True
    res = g.search("T", [], "match", max_s=-1)
    assert res["truncated"] is True


@pytest.mark.parametrize("q", ["", "   ", "x" * 101, None])
def test_bad_query(tree, q):
    g, _ = tree
    with pytest.raises(fsguard.FsError) as e:
        g.search("T", [], q)
    assert e.value.status == 400


def test_endpoint(srv, tree):
    g, _ = tree
    srv.app.fsguard = g
    st, j = srv.json("GET", "/api/v1/fs/search?root=T&q=%s" % quote("holiday"))
    assert st == 200 and len(j["results"]) == 3 and j["truncated"] is False
    st, j = srv.json("GET", "/api/v1/fs/search?root=T&p=Blocked&q=holiday")
    assert st == 404 and j["reason"] == "not_found"
    st, j = srv.json("GET", "/api/v1/fs/search?root=T&q=")
    assert st == 400
    st, j = srv.json("GET", "/api/v1/fs/search?root=T&p=..&q=holiday")
    assert st == 400 and j["reason"] == "bad_name"


def test_search_is_read_only(tree):
    g, root = tree
    before = sorted(os.walk(str(root)))
    g.search("T", [], "a")
    assert sorted(os.walk(str(root))) == before
