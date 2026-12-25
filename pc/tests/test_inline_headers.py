"""2.3 Ph38 (rule 0 clause 13, D§5.3): a file somebody put on this PC can't act as a page of Ferry: `nosniff` and
`sandbox` on fs/file and outbox answers, in every form a browser may ask for them."""
import pytest

from fs_tree import guard_for, make_tree

HTML = b"<script>parent.x=1</script>"
WANT = {"X-Content-Type-Options": "nosniff", "Content-Security-Policy": "sandbox"}


@pytest.fixture
def urls(srv, tmp_path):
    root, _ = make_tree(tmp_path)
    srv.app.fsguard = guard_for(tmp_path, root)
    (root / "page.html").write_bytes(HTML)
    (root / "pic.jpg").write_bytes(b"\xff\xd8\xff\xe0 picture")
    (root / "film.mp4").write_bytes(b"\0\0\0\x18ftypmp42" * 9)
    of = srv.add_out("page.html", HTML)
    return srv, {"fs": "/api/v1/fs/file?root=T&p=page.html", "outbox": "/api/v1/outbox/%d" % of.id,
                 "outbox name": "/api/v1/outbox/%d/page.html" % of.id}


@pytest.mark.parametrize("which", ["fs", "outbox", "outbox name"])
@pytest.mark.parametrize("method,headers,status", [("GET", {}, 200), ("HEAD", {}, 200), ("GET", {"Range": "bytes=2-5"}, 206)])
@pytest.mark.parametrize("inline", [False, True])
def test_headers(urls, which, method, headers, status, inline):
    srv, u = urls
    url = u[which] + (("&" if "?" in u[which] else "?") + "inline=1" if inline else "")
    r, d = srv.req(method, url, headers=headers)
    assert r.status == status and {k: r.getheader(k) for k in WANT} == WANT
    assert d == (b"" if method == "HEAD" else HTML[2:6] if headers else HTML)


def test_pictures_and_videos_keep_their_type(urls):
    """nosniff makes the type binding: a wrong one would hide the picture."""
    srv, _ = urls
    for name, ctype in (("pic.jpg", "image/jpeg"), ("film.mp4", "video/mp4")):
        r, d = srv.req("GET", "/api/v1/fs/file?root=T&p=%s&inline=1" % name)
        assert r.status == 200 and r.getheader("Content-Type") == ctype and r.getheader("Accept-Ranges") == "bytes" and d


def test_ferrys_own_pages_are_not_sandboxed(srv):
    for path in ("/", "/local/"):
        r, _ = srv.req("GET", path)
        assert r.status == 200 and "sandbox" not in (r.getheader("Content-Security-Policy") or "")
