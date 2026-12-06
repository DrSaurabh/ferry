"""2.2 B12: the upload answer says what location the saved file holds ("gps": yes|no|zeroed|unknown)."""
from helpers import jpeg_with_gps, upload


def test_gps_yes(srv):
    st, j = upload(srv, "IMG_1.jpg", jpeg_with_gps())
    assert st == 200 and j["gps"] == "yes"


def test_gps_zeroed(srv):
    st, j = upload(srv, "IMG_2.jpg", jpeg_with_gps(lat_nonzero=False))
    assert st == 200 and j["gps"] == "zeroed"


def test_gps_no(srv):
    from exif_maker import jpeg, tiff
    st, j = upload(srv, "IMG_3.jpg", jpeg(tiff(date_time="2024:07:03 17:28:00")))
    assert st == 200 and j["gps"] == "no"


def test_not_a_jpeg_unknown(srv):
    st, j = upload(srv, "clip.mp4", b"\x00" * 100)
    assert st == 200 and j["gps"] == "unknown"


def test_skipped_duplicate_still_answers_gps(srv):
    data = jpeg_with_gps()
    upload(srv, "IMG_4.jpg", data, mtime=1700000000000)
    st, j = upload(srv, "IMG_4.jpg", data, mtime=1700000000000)
    assert st == 200 and j["result"] == "skipped" and j["gps"] == "yes"
