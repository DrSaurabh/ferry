"""2.2 Ph25b (M205, design §8.4 (1)): thumbnails for media files only. fs/list `thumb` is true only for JPEGs on
the disk; fs/thumb serves the EXIF IFD1 thumbnail (>= 120 px) and answers 404 for everything else (type icon).
The shell-worker extension list (Ph33) is one constant and never contains programs, shortcuts or documents."""
import os

import pytest

import fsapi
import fsguard
from exif_maker import fake_thumb, jpeg, jpeg_with_thumb, tiff, tiff_with_thumb
from fs_tree import guard_for, make_tree

M205 = (".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".heic", ".heif", ".mp4", ".m4v", ".mov", ".mkv", ".webm",
        ".avi", ".3gp")


def test_shell_list_is_exactly_m205():
    assert fsguard.SHELL_THUMB_EXT == M205


@pytest.mark.parametrize("ext", [".lnk", ".url", ".scf", ".exe", ".pdf", ".docx", ".epub", ".apk", ".txt", ".zip"])
def test_never_thumbnailed(ext):
    assert ext not in fsguard.SHELL_THUMB_EXT and ext not in fsguard.EXIF_THUMB_EXT


@pytest.fixture
def tsrv(srv, tmp_path):
    root, _ = make_tree(tmp_path)
    pics = root / "Pics"
    pics.mkdir()
    (pics / "with_thumb.jpg").write_bytes(jpeg_with_thumb(160, 120))
    (pics / "big_endian.JPEG").write_bytes(jpeg_with_thumb(160, 120, ">"))
    (pics / "small_thumb.jpg").write_bytes(jpeg_with_thumb(100, 75))
    (pics / "no_exif.jpg").write_bytes(jpeg())
    (pics / "exif_no_thumb.jpg").write_bytes(jpeg(tiff(date_time="2024:01:02 03:04:05")))
    (pics / "picture.png").write_bytes(b"\x89PNG\r\n\x1a\n")
    (pics / "clip.mp4").write_bytes(b"\x00" * 32)
    (pics / "fake.jpg.lnk").write_bytes(jpeg_with_thumb(160, 120))
    (pics / "report.pdf").write_bytes(b"%PDF")
    srv.app.fsguard = guard_for(tmp_path, root)
    return srv


def test_list_thumb_flags(tsrv):
    st, j = tsrv.json("GET", "/api/v1/fs/list?root=T&p=Pics")
    flags = {e["name"]: e["thumb"] for e in j["entries"]}
    assert flags == {"with_thumb.jpg": True, "big_endian.JPEG": True, "small_thumb.jpg": True, "no_exif.jpg": True,
                     "exif_no_thumb.jpg": True, "picture.png": False, "clip.mp4": False, "fake.jpg.lnk": False,
                     "report.pdf": False}


@pytest.mark.parametrize("name", ["with_thumb.jpg", "big_endian.JPEG"])
def test_thumb_served(tsrv, name):
    r, d = tsrv.req("GET", "/api/v1/fs/thumb?root=T&p=Pics&p=%s&size=256" % name)
    assert r.status == 200 and r.getheader("Content-Type") == "image/jpeg"
    assert d == fake_thumb(160, 120)


@pytest.mark.parametrize("name", ["small_thumb.jpg", "no_exif.jpg", "exif_no_thumb.jpg", "picture.png", "clip.mp4",
                                  "fake.jpg.lnk", "report.pdf", "missing.jpg"])
def test_thumb_404(tsrv, name):
    st, j = tsrv.json("GET", "/api/v1/fs/thumb?root=T&p=Pics&p=%s" % name)
    assert st == 404 and j["reason"] == "not_found"


def test_thumb_refusals_like_list(tsrv):
    assert tsrv.json("GET", "/api/v1/fs/thumb?root=T&p=..&p=x.jpg")[0] == 400
    assert tsrv.json("GET", "/api/v1/fs/thumb?root=T&p=Pics")[0] == 404              # a folder


def test_online_only_gets_no_thumb():
    e = fsguard.Entry("a.jpg", "/x/a.jpg", False, 10, 0, True, True)
    assert fsguard.thumb_possible(e) is False
    assert fsguard.thumb_possible(e._replace(online_only=False)) is True


def test_parser_bounds():
    good = tiff_with_thumb(fake_thumb())
    assert fsapi.exif_thumbnail(jpeg(good)) == fake_thumb()
    assert fsapi.exif_thumbnail(jpeg(good[:-10])) is None                        # thumb cut off
    assert fsapi.exif_thumbnail(b"") is None and fsapi.exif_thumbnail(None) is None
    assert fsapi.jpeg_size(fake_thumb(4000, 3000)) == (4000, 3000)
    assert fsapi.jpeg_size(b"\xff\xd8\xff\xc0\x00") is None
