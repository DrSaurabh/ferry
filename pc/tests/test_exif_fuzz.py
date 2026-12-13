"""2.2 Ph25b (S5, [PS213]): the EXIF thumbnail parser behind fs/thumb gets 2 000 mutated and truncated JPEGs; no
exception escapes and the whole run stays within a time bound. Then the same kind of files through the endpoint:
never a 500, the PC keeps serving."""
import random
import struct
import time

import fsapi
from exif_maker import fake_thumb, jpeg, jpeg_with_thumb, tiff, tiff_with_thumb
from fs_tree import guard_for, make_tree

N = 2000


def seeds():
    return [jpeg_with_thumb(), jpeg_with_thumb(200, 150, ">"), jpeg(tiff(date_time="2024:01:02 03:04:05", gps="yes")),
            jpeg(tiff_with_thumb(fake_thumb(), ifd0_entries=5)), jpeg()]


def mutate(rnd, data):
    b = bytearray(data)
    k = rnd.random()
    if k < 0.3:                                               # truncate anywhere
        return bytes(b[:rnd.randint(0, len(b))])
    if k < 0.6:                                               # flip bytes
        for _ in range(rnd.randint(1, 12)):
            b[rnd.randrange(len(b))] = rnd.getrandbits(8)
        return bytes(b)
    if k < 0.8:                                               # evil offsets/counts/lengths in the TIFF area
        for _ in range(rnd.randint(1, 4)):
            o = rnd.randrange(12, max(13, len(b) - 4))
            b[o:o + 4] = struct.pack("<I", rnd.choice([0, 1, 7, 0xFFFF, 0xFFFFFFFF, len(b), len(b) * 2, 1 << 31]))
        return bytes(b)
    if k < 0.9:                                               # segment length chaos
        o = rnd.randrange(2, max(3, len(b) - 2))
        b[o:o + 2] = struct.pack(">H", rnd.choice([0, 1, 2, 3, 0xFFFF]))
        return bytes(b)
    return bytes(rnd.getrandbits(8) for _ in range(rnd.randint(0, 300)))


def test_parser_never_raises_and_is_fast():
    rnd = random.Random(2025)
    base = seeds()
    t0 = time.monotonic()
    found = 0
    for i in range(N):
        data = mutate(rnd, rnd.choice(base))
        try:
            out = fsapi.exif_thumbnail(data)
        except Exception as e:                                # pragma: no cover - the point of the test
            raise AssertionError("case %d raised %r" % (i, e))
        assert out is None or (isinstance(out, (bytes, bytearray)) and out[:2] == b"\xff\xd8")
        found += out is not None
    assert time.monotonic() - t0 < 10.0
    assert found > 0                                          # some mutations keep a valid thumbnail


def test_private_parts_raise_but_wrapper_does_not(monkeypatch):
    monkeypatch.setattr(fsapi, "_exif_thumbnail", lambda d: 1 / 0)
    assert fsapi.exif_thumbnail(jpeg_with_thumb()) is None


def test_endpoint_with_mutated_files(srv, tmp_path):
    root, _ = make_tree(tmp_path)
    pics = root / "Fuzz"
    pics.mkdir()
    rnd = random.Random(7)
    for i in range(150):
        (pics / ("f%03d.jpg" % i)).write_bytes(mutate(rnd, rnd.choice(seeds())))
    srv.app.fsguard = guard_for(tmp_path, root)
    statuses = set()
    for i in range(150):
        r, _ = srv.req("GET", "/api/v1/fs/thumb?root=T&p=Fuzz&p=f%03d.jpg" % i)
        statuses.add(r.status)
    assert statuses <= {200, 404}
    assert srv.req("GET", "/api/v1/info")[0].status == 200
    assert "Traceback" not in srv.log() and "error  " not in srv.log()
