"""Many small PNGs for the trash test. Usage: make_many.py OUTDIR COUNT"""
import os, struct, sys, zlib
out, n = sys.argv[1], int(sys.argv[2]); os.makedirs(out, exist_ok=True)
c = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
for i in range(n):
    raw = (b"\0" + bytes((i % 256, i // 256, 120)) * 16) * 16
    open(os.path.join(out, "many%04d.png" % i), "wb").write(b"\x89PNG\r\n\x1a\n" + c(b"IHDR", struct.pack(">IIBBBBB", 16, 16, 8, 2, 0, 0, 0)) + c(b"IDAT", zlib.compress(raw)) + c(b"IEND", b""))
