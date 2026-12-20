"""Ferry 2.2 Ph33 (plan §3 Ph33): Windows-runner smoke check of the REAL shell thumbnail worker (thumbs.py).

NOT gating (pc.yml runs it with continue-on-error): it prints one line per generated file so the build log can
record what the runner's shell gives. Files are generated here (no user files, PO218): PNG and BMP with the
standard library, JPEG through PowerShell's System.Drawing, MP4 with ffmpeg when the runner has it, else the
committed 5 KB thumbs-smoke.mp4 (ffmpeg testsrc, 1 s, made the same way; windows-latest has no ffmpeg).
Usage: python tools/thumbs_smoke.py [folder]
"""
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if ROOT not in sys.path:
    sys.path.insert(0, ROOT)
import thumbs  # noqa: E402

W, H = 320, 240


def bgra():
    px = bytearray()
    for y in range(H):
        for x in range(W):
            px += bytes(((x * 255) // W, (y * 255) // H, 160, 255))
    return bytes(px)


def make_files(folder):
    made = {}
    p = os.path.join(folder, "smoke.png")
    with open(p, "wb") as f:
        f.write(thumbs.png_from_bgra(W, H, bgra()))
    made["png"] = p
    p = os.path.join(folder, "smoke.bmp")
    rows = bgra()
    hdr = struct.pack("<2sIHHI", b"BM", 54 + len(rows), 0, 0, 54)
    dib = struct.pack("<IiiHHIIiiII", 40, W, -H, 1, 32, 0, len(rows), 2835, 2835, 0, 0)
    with open(p, "wb") as f:
        f.write(hdr + dib + rows)
    made["bmp"] = p
    jpg = os.path.join(folder, "smoke.jpg")
    ps = ("Add-Type -AssemblyName System.Drawing; $b = [System.Drawing.Image]::FromFile('%s'); "
          "$b.Save('%s', [System.Drawing.Imaging.ImageFormat]::Jpeg); $b.Dispose()" % (made["png"], jpg))
    try:
        subprocess.run(["powershell", "-NoProfile", "-Command", ps], timeout=60, check=False)
    except (OSError, subprocess.SubprocessError) as e:
        print("thumbs smoke: no JPEG (%s)" % type(e).__name__)
    if os.path.isfile(jpg):
        made["jpg"] = jpg
    ff = shutil.which("ffmpeg")
    mp4 = os.path.join(folder, "smoke.mp4")
    if ff:
        try:
            subprocess.run([ff, "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i",
                            "testsrc=duration=2:size=320x240:rate=10", "-pix_fmt", "yuv420p", mp4],
                           timeout=120, check=False)
        except (OSError, subprocess.SubprocessError) as e:
            print("thumbs smoke: no MP4 (%s)" % type(e).__name__)
    if not os.path.isfile(mp4):
        shutil.copyfile(os.path.join(os.path.dirname(os.path.abspath(__file__)), "thumbs-smoke.mp4"), mp4)
        print("thumbs smoke: MP4 = committed thumbs-smoke.mp4 (no ffmpeg on this runner)")
    if os.path.isfile(mp4):
        made["mp4"] = mp4
    return made


def main(argv):
    folder = argv[1] if len(argv) > 1 else tempfile.mkdtemp(prefix="ferry-thumbs-smoke-")
    os.makedirs(folder, exist_ok=True)
    files = make_files(folder)
    st = thumbs.ShellThumbs(thumbs.worker_command(), timeout_s=10.0)
    ok = 0
    try:
        for kind, p in sorted(files.items()):
            t0 = time.monotonic()
            png, result = st.get(os.path.abspath(p), thumbs.SIZE_DEFAULT, "smoke|" + p)
            ok += png is not None
            print("thumbs smoke %s: result=%s ms=%d size=%s bytes=%d" % (
                kind, result, (time.monotonic() - t0) * 1000, thumbs.png_size(png) if png else None,
                len(png or b"")))
        proc = st._proc
    finally:
        st.stop()
    print("thumbs smoke: %d/%d thumbnails, worker started %d time(s), ended=%s" % (
        ok, len(files), st.starts, proc is None or proc.poll() is not None))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
