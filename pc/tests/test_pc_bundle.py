"""2.2 Ph25b (M1, design §6.5/§8.4): GET /api/v1/pc-bundle serves the PC's own release zip when it is in the
install folder (or beside ferry.py), else 404; Range works (the phone may resume)."""
import ferry


def test_404_without_zip(srv, tmp_path):
    srv.app.bundle_dirs = [str(tmp_path / "nothing")]
    st, j = srv.json("GET", "/api/v1/pc-bundle")
    assert st == 404


def test_serves_zip_with_range(srv, tmp_path):
    d = tmp_path / "install"
    d.mkdir()
    data = b"PK\x03\x04" + bytes(range(256)) * 40
    (d / ferry.PC_BUNDLE_NAME).write_bytes(data)
    srv.app.bundle_dirs = [str(tmp_path / "app-2.2.300"), str(d)]
    r, body = srv.req("GET", "/api/v1/pc-bundle")
    assert r.status == 200 and body == data and r.getheader("Content-Type") == "application/zip"
    r, body = srv.req("GET", "/api/v1/pc-bundle", headers={"Range": "bytes=10-19"})
    assert r.status == 206 and body == data[10:20]
    assert srv.req("POST", "/api/v1/pc-bundle", body=b"")[0].status == 405


def test_a_folder_with_the_name_is_not_served(srv, tmp_path):
    (tmp_path / "x" / ferry.PC_BUNDLE_NAME).mkdir(parents=True)
    srv.app.bundle_dirs = [str(tmp_path / "x")]
    assert srv.req("GET", "/api/v1/pc-bundle")[0].status == 404
