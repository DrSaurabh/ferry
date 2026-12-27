#!/usr/bin/env python3
"""2.3 Ph52: many small photos for the delete test (from the proof, `proof-2.3`). Usage: make_many.py OUTDIR COUNT [PREFIX]"""
import os
import struct
import sys
import zlib


def png(i):
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    raw = (b"\0" + bytes((i % 256, i // 256, 120)) * 16) * 16
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 16, 16, 8, 2, 0, 0, 0)) +
            chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def make(out, count, prefix="many"):
    os.makedirs(out, exist_ok=True)
    for i in range(count):
        with open(os.path.join(out, "%s%04d.png" % (prefix, i)), "wb") as f:
            f.write(png(i))


if __name__ == "__main__":
    make(sys.argv[1], int(sys.argv[2]), *sys.argv[3:4])
