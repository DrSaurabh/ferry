#!/usr/bin/env python3
"""Make the committed emulator-test fixtures in android/ci/fixtures/ (plan §1.4).

Run locally once (needs Pillow and ffmpeg); the results are committed, CI never runs this.
    python3 android/ci/make_fixtures.py
Writes: gps.jpg (EXIF with GPS, checked with ferry.exif_gps_status == "present"),
photo1..5.jpg, broken.jpg, small.mp4, report.pdf (Ph7: the From PC download test), cast.mp4 (Ph9: 60 s,
for the cast loopback test), portrait.mp4 (Ph17a: rotation tag 90, CP120), three-pages.pdf, notes-long.txt,
broken.pdf (Ph17b, CP121: the TV's document screen; `--docs` writes only these three, no Pillow/ffmpeg needed).
frame-counter.mp4 (2.2 Ph29a: 30 fps numbered frames for the frame-step test; `--frame-counter` writes only it).
film-one.mp4, film-two.mp4 (2.3 RF2: 2 minutes each, for "Continued from" on the phone; `--films` writes only them).

2.2 Ph25b (CP217): `python3 make_fixtures.py fs-tree <dir>` GENERATES the explorer tree that PC-F serves as its test
drive "T" (run by run_instrumented.sh in CI, stdlib only, nothing committed): folders, a 600-photo folder (small
JPEGs with an EXIF thumbnail), a video, a PDF, an EPUB, an APK, a hidden file, a .lnk and a dot-folder.
"""
import os
import subprocess
import sys

try:
    from PIL import Image, ImageDraw, ExifTags
except ImportError:  # `--docs` needs no Pillow
    Image = ImageDraw = ExifTags = None

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "fixtures")
PC = os.path.join(HERE, "..", "..", "pc")

COLOURS = [(200, 60, 50), (40, 140, 70), (50, 90, 190), (220, 170, 30), (130, 60, 160)]


def picture(w, h, colour, label):
    img = Image.new("RGB", (w, h), colour)
    d = ImageDraw.Draw(img)
    for i in range(0, w, 80):
        d.line([(i, 0), (w - i, h)], fill=(255, 255, 255), width=3)
    d.rectangle([w // 4, h // 3, 3 * w // 4, 2 * h // 3], fill=(240, 240, 240))
    d.text((w // 4 + 20, h // 3 + 20), label, fill=(0, 0, 0), font_size=min(w, h) // 8)
    return img


def gps_jpeg(path):
    img = picture(1600, 1200, (70, 120, 160), "GPS")
    exif = Image.Exif()
    exif[ExifTags.Base.Make] = "Ferry"
    exif[ExifTags.Base.Model] = "Fixture"
    exif[ExifTags.Base.DateTime] = "2025:01:01 12:00:00"
    gps = exif.get_ifd(ExifTags.IFD.GPSInfo)
    gps[ExifTags.GPS.GPSVersionID] = b"\x02\x03\x00\x00"
    gps[ExifTags.GPS.GPSLatitudeRef] = "N"
    gps[ExifTags.GPS.GPSLatitude] = (28.0, 36.0, 50.0)
    gps[ExifTags.GPS.GPSLongitudeRef] = "E"
    gps[ExifTags.GPS.GPSLongitude] = (77.0, 12.0, 30.0)
    img.save(path, "JPEG", quality=85, exif=exif)


def report_pdf(path, pages=40):
    """A small valid PDF (plan §4.14 "report.pdf"), ~100 KB of text pages so a download shows progress."""
    objs = ["<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % (4 + 2 * i) for i in range(pages)), pages),
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"]
    for i in range(pages):
        lines = ["BT /F1 11 Tf 50 780 Td 14 TL"]
        lines += ["(Ferry test report, page %d, line %d: the quick brown fox jumps over the lazy dog.) '" % (i + 1, n)
                  for n in range(50)]
        lines.append("ET")
        stream = "\n".join(lines)
        objs.append("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> "
                    "/Contents %d 0 R >>" % (5 + 2 * i))
        objs.append("<< /Length %d >>\nstream\n%s\nendstream" % (len(stream), stream))
    out = b"%PDF-1.4\n"
    offsets = []
    for n, body in enumerate(objs, 1):
        offsets.append(len(out))
        out += ("%d 0 obj\n%s\nendobj\n" % (n, body)).encode("latin-1")
    xref = len(out)
    out += ("xref\n0 %d\n0000000000 65535 f \n" % (len(objs) + 1)).encode()
    out += "".join("%010d 00000 n \n" % o for o in offsets).encode()
    out += ("trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objs) + 1, xref)).encode()
    with open(path, "wb") as f:
        f.write(out)


def notes_long_txt(path, lines=400):
    """A UTF-8 text file longer than a few TV screens (Ph17b TxtViewerTest: Down scrolls by a screen)."""
    body = "".join("Line %d — Ferry notes on the TV: déjà vu, naïve café, 東京.\n" % (n + 1) for n in range(lines))
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(body)


def broken_pdf(src, path):
    """The first 300 bytes of a valid PDF: no xref, no pages (Ph17b: "This PDF can't be shown on the TV")."""
    with open(src, "rb") as f:
        head = f.read(300)
    with open(path, "wb") as f:
        f.write(head)


def docs():
    report_pdf(os.path.join(OUT, "three-pages.pdf"), pages=3)
    notes_long_txt(os.path.join(OUT, "notes-long.txt"))
    broken_pdf(os.path.join(OUT, "three-pages.pdf"), os.path.join(OUT, "broken.pdf"))


def cast_mp4(path):
    """Ph9 cast loopback test: 60 s (small.mp4's 6 s end before pause and +10 s can be checked), small and light."""
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error",
                    "-f", "lavfi", "-i", "testsrc2=size=426x240:rate=15",
                    "-f", "lavfi", "-i", "sine=frequency=330",
                    "-t", "60", "-c:v", "libx264", "-preset", "veryfast", "-crf", "34", "-pix_fmt", "yuv420p",
                    "-c:a", "aac", "-b:a", "32k", "-movflags", "+faststart", path], check=True)


def portrait_mp4(path):
    """Ph17a (CP120, M2): coded 640x360 landscape with a display-rotation tag of 90 degrees (ffprobe: rotation=90), so a
    player that honours the tag shows it portrait. Encoded first, then tagged by a stream copy (re-encoding with the
    tag would auto-rotate the pixels instead). 8 s (CP120 said 3 s; longer so the test sees it playing)."""
    tmp = path + ".land.mp4"
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=25",
                    "-t", "8", "-c:v", "libx264", "-preset", "veryfast", "-crf", "30", "-pix_fmt", "yuv420p",
                    "-an", tmp], check=True)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-display_rotation", "90", "-i", tmp,
                    "-c", "copy", "-movflags", "+faststart", path], check=True)
    os.remove(tmp)


def frame_counter_mp4(path):
    """2.2 Ph29a (R22, M210): 30 fps numbered frames (testsrc's counter in seconds with 2 decimals is different on every
    frame: 0.00, 0.03, 0.07, ...), 20 s, a key frame every second (a back step must decode from it), with a tone (the
    speed test hears nothing, but the audio track is there, as in a real video)."""
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error",
                    "-f", "lavfi", "-i", "testsrc=size=320x240:rate=30:decimals=2",
                    "-f", "lavfi", "-i", "sine=frequency=550",
                    "-t", "20", "-c:v", "libx264", "-preset", "veryfast", "-crf", "32", "-pix_fmt", "yuv420p",
                    "-g", "30", "-keyint_min", "30", "-sc_threshold", "0",
                    "-c:a", "aac", "-b:a", "32k", "-movflags", "+faststart", path], check=True)


def films():
    """2.3 RF2: two different 2-minute videos (a place is only kept > 30 s in and > 30 s before the end), small and light,
    a key frame every 2 s so a start in the middle is quick."""
    for name, src, tone in (("film-one.mp4", "testsrc2=size=320x180:rate=10", 392), ("film-two.mp4", "testsrc=size=320x180:rate=10", 523)):
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error",
                        "-f", "lavfi", "-i", src, "-f", "lavfi", "-i", "sine=frequency=%d" % tone,
                        "-t", "120", "-c:v", "libx264", "-preset", "veryfast", "-crf", "35", "-pix_fmt", "yuv420p",
                        "-g", "20", "-keyint_min", "20", "-sc_threshold", "0",
                        "-c:a", "aac", "-b:a", "16k", "-ac", "1", "-movflags", "+faststart", os.path.join(OUT, name)], check=True)


# 2.2 Ph25b fs-tree: a 320x240 JPEG and its 160x120 EXIF thumbnail (made once with Pillow, embedded as base64 so CI
# needs no Pillow).
FS_MAIN_JPEG_B64 = (
    "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABQODxIPDRQSEBIXFRQYHjIhHhwcHj0sLiQySUBMS0dARkVQWnNiUFVtVkVGZIhlbXd7"
    "gYKBTmCNl4x9lnN+gXz/2wBDARUXFx4aHjshITt8U0ZTfHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8"
    "fHx8fHx8fHz/wAARCADwAUADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUF"
    "BAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVW"
    "V1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi"
    "4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAEC"
    "AxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVm"
    "Z2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq"
    "8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDNooor0jjCiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKK"
    "KKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKAC"
    "iiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiig"
    "AooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAorT/sj/AKb/APjn/wBe"
    "j+yP+m//AI5/9euP69h/5vwf+Rt9XqdjMorT/sj/AKb/APjn/wBej+yP+m//AI5/9ej69h/5vwf+QfV6nYzKK0/7I/6b/wDjn/16"
    "P7I/6b/+Of8A16Pr2H/m/B/5B9XqdjMorT/sj/pv/wCOf/Xo/sj/AKb/APjn/wBej69h/wCb8H/kH1ep2MyitP8Asj/pv/45/wDX"
    "o/sj/pv/AOOf/Xo+vYf+b8H/AJB9XqdjMorT/sj/AKb/APjn/wBej+yP+m//AI5/9ej69h/5vwf+QfV6nYzKK0/7I/6b/wDjn/16"
    "P7I/6b/+Of8A16Pr2H/m/B/5B9XqdjMorT/sj/pv/wCOf/Xo/sj/AKb/APjn/wBej69h/wCb8H/kH1ep2MyitP8Asj/pv/45/wDX"
    "o/sj/pv/AOOf/Xo+vYf+b8H/AJB9XqdjMorT/sj/AKb/APjn/wBej+yP+m//AI5/9ej69h/5vwf+QfV6nYzKKfKnlyumc7WIzTK7"
    "E7q6MXoFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAdNRRRXx57QUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUU"
    "UAFFFFABRRRQBz1z/wAfU3++f51FUtz/AMfU3++f51FX1tP4F6HjS3YUUUVYgooooAKKKKACiiigAooooAKKKKACiiigAooooAKK"
    "KKAOmooor489oKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooA565/wCPqb/fP86iqW5/4+pv98/zqKvrafwL0PGl"
    "uwoooqxBRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAdNRRRXx57QUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFF"
    "FABRRRQBz1z/AMfU3++f51FUtz/x9Tf75/nUVfW0/gXoeNLdhRRRViCiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooA6ai"
    "iivjz2gooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigDnrn/j6m/3z/Ooqluf+Pqb/fP86ir62n8C9DxpbsKKKKsQ"
    "UUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFAHTUUUV8ee0FFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUA"
    "c9c/8fU3++f51FUtz/x9Tf75/nUVfW0/gXoeNLdhRRRViCiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooA6aiiivjz2goo"
    "ooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigDnrn/j6m/3z/Ooqluf+Pqb/AHz/ADqKvrafwL0PGluwoooqxBRRRQAU"
    "UUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAdNRRRXx57QUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQBz1z/x9"
    "Tf75/nUVS3P/AB9Tf75/nUVfW0/gXoeNLdhRRRViCiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooA2P7Vg/uSfkP8AGj+1"
    "YP7kn5D/ABrHorg/s+h5nR9ZqGx/asH9yT8h/jR/asH9yT8h/jWPRR/Z9DzD6zUNj+1YP7kn5D/Gj+1YP7kn5D/Gseij+z6HmH1m"
    "obH9qwf3JPyH+NH9qwf3JPyH+NY9FH9n0PMPrNQ2P7Vg/uSfkP8AGj+1YP7kn5D/ABrHoo/s+h5h9ZqGx/asH9yT8h/jR/asH9yT"
    "8h/jWPRR/Z9DzD6zUNj+1YP7kn5D/Gj+1YP7kn5D/Gseij+z6HmH1mobH9qwf3JPyH+NH9qwf3JPyH+NY9FH9n0PMPrNQ2P7Vg/u"
    "SfkP8aP7Vg/uSfkP8ax6KP7PoeYfWahsf2rB/ck/If40f2rB/ck/If41j0Uf2fQ8w+s1B8ziSZ3GcMxIz9aZRRXclZWRzt31Ciii"
    "mAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUU"
    "UUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAF"
    "FFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFA"
    "BRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQB//2Q==")
FS_THUMB_JPEG_B64 = (
    "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABQODxIPDRQSEBIXFRQYHjIhHhwcHj0sLiQySUBMS0dARkVQWnNiUFVtVkVGZIhlbXd7"
    "gYKBTmCNl4x9lnN+gXz/2wBDARUXFx4aHjshITt8U0ZTfHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8fHx8"
    "fHx8fHx8fHz/wAARCAB4AKADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUF"
    "BAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVW"
    "V1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi"
    "4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAEC"
    "AxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVm"
    "Z2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq"
    "8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDNooor0jjCiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKK"
    "Ktf2fdf88v8Ax4f41EqkIfE0hqLlsirRVr+z7r/nl/48P8aP7Puv+eX/AI8P8aj6xS/nX3or2c+zKtFWv7Puv+eX/jw/xo/s+6/5"
    "5f8Ajw/xo+sUv5196D2c+zKtFWv7Puv+eX/jw/xo/s+6/wCeX/jw/wAaPrFL+dfeg9nPsyrRVr+z7r/nl/48P8aP7Puv+eX/AI8P"
    "8aPrFL+dfeg9nPsyrRVr+z7r/nl/48P8arspRirDBBwRVxqQn8LTE4yjuhtFFFWSFFFFABRRRQAUUUUAFdNXM101ePmn2Pn+h24T"
    "qFFFFeOdoUUUUAFFFFABRRRQAVz1z/x9Tf75/nXQ1z1z/wAfU3++f516uWfHL0OPFbIiooor2zhCiiigAooooAKKKKACumrma6av"
    "HzT7Hz/Q7cJ1CiiivHO0KKKKACiiigAooooAK565/wCPqb/fP866Gueuf+Pqb/fP869XLPjl6HHitkRUUUV7ZwhRRRQAUUUUAFFF"
    "FABXTVzNdNXj5p9j5/oduE6hRRRXjnaFFFFABRRRQAUUUUAFc9c/8fU3++f510Nc9c/8fU3++f516uWfHL0OPFbIiooor2zhCiii"
    "gAooooAKKKKACumrmav/ANqz/wByP8j/AI15+Ow863LydL/odNCpGne5r0Vkf2rP/cj/ACP+NH9qz/3I/wAj/jXnf2fX8jp+s0zX"
    "orI/tWf+5H+R/wAaP7Vn/uR/kf8AGj+z6/kH1mma9FZH9qz/ANyP8j/jR/as/wDcj/I/40f2fX8g+s0zXorI/tWf+5H+R/xo/tWf"
    "+5H+R/xo/s+v5B9ZpmvXPXP/AB9Tf75/nVr+1Z/7kf5H/GqUjmSRnOMsSTiu/BYapRk3M569WM0khtFFFekcoUUUUAFFFFABRRRQ"
    "AUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQB//Z")


def fs_photo(n):
    """The 320x240 JPEG with an APP1 Exif segment whose IFD1 holds the 160x120 thumbnail (fs/thumb, M205)."""
    import base64
    import struct
    main = base64.b64decode(FS_MAIN_JPEG_B64)
    thumb = base64.b64decode(FS_THUMB_JPEG_B64)
    dt = ("2024:06:%02d 12:%02d:00" % (1 + n % 28, n % 60)).encode() + b"\x00"
    ifd0_off, ifd0_n = 8, 1
    dt_off = ifd0_off + 2 + 12 * ifd0_n + 4
    ifd1_off = dt_off + len(dt)
    thumb_off = ifd1_off + 2 + 12 * 2 + 4
    t = b"II*\x00" + struct.pack("<I", ifd0_off)
    t += struct.pack("<H", ifd0_n) + struct.pack("<HHII", 0x0132, 2, len(dt), dt_off) + struct.pack("<I", ifd1_off)
    t += dt
    t += struct.pack("<H", 2) + struct.pack("<HHII", 0x0201, 4, 1, thumb_off)
    t += struct.pack("<HHII", 0x0202, 4, 1, len(thumb)) + struct.pack("<I", 0) + thumb
    app1 = b"Exif\x00\x00" + t
    return main[:2] + b"\xff\xe1" + struct.pack(">H", len(app1) + 2) + app1 + main[2:]


def fs_tree(dest, photos=600):
    """Generated tree for PC-F (CP217). Only made-up content (PO218)."""
    import shutil
    import zipfile
    j = os.path.join

    def write(rel, data):
        p = j(dest, *rel.split("/"))
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "wb") as f:
            f.write(data)
    for d in ("Send here", "Photos/2024", "Empty folder"):
        os.makedirs(j(dest, *d.split("/")), exist_ok=True)
    for n in range(1, photos + 1):
        write("Photos/Holiday 600/IMG_%04d.jpg" % n, fs_photo(n))
    for n in range(1, 6):
        write("Photos/2024/Beach %d.jpg" % n, fs_photo(1000 + n))
    for n in range(1, 4):                                    # Ph35: a non-ASCII folder and names with URL characters
        write("Photos/Été 海 & 50%%/plage #%d é.jpg" % n, fs_photo(2000 + n))
    os.makedirs(j(dest, "Videos"), exist_ok=True)
    shutil.copyfile(j(OUT, "small.mp4"), j(dest, "Videos", "clip.mp4"))
    os.makedirs(j(dest, "Photos", "Films"), exist_ok=True)   # 2.3 RF2: next to each other, away from clip.mp4 (its folder
    shutil.copyfile(j(OUT, "film-one.mp4"), j(dest, "Photos", "Films", "Film one.mp4"))      # is "a one-video folder" in the
    shutil.copyfile(j(OUT, "film-two.mp4"), j(dest, "Photos", "Films", "Film two.mp4"))      # TV tests)
    os.makedirs(j(dest, "Documents"), exist_ok=True)
    shutil.copyfile(j(OUT, "report.pdf"), j(dest, "Documents", "report.pdf"))
    write("Documents/notes.txt", b"Ferry test notes\n")
    epub = j(dest, "Books", "Sample book.epub")
    os.makedirs(os.path.dirname(epub), exist_ok=True)
    with zipfile.ZipFile(epub, "w") as z:
        z.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip")
        z.writestr("META-INF/container.xml", '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:'
                   'tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/'
                   'oebps-package+xml"/></rootfiles></container>')
        z.writestr("book.opf", '<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0">'
                   '<metadata><title xmlns="http://purl.org/dc/elements/1.1/">Sample</title></metadata><manifest>'
                   '<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest><spine>'
                   '<itemref idref="c1"/></spine></package>')
        z.writestr("c1.xhtml", '<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Chapter one.</p></body></html>')
    write("Apps/Test.apk", b"PK\x03\x04 not a real apk")
    write(".hidden-file.txt", b"hidden")                     # off Windows a dot-name counts as hidden (B265)
    write("Shortcut to notes.lnk", lnk_maker().local("T:\\Documents\\notes.txt"))      # 2.3 Ph42: a real one
    write(".config/settings.txt", b"dot-folder")
    # 2.3 Ph51: more of them, in a folder of their own (ShortcutTest); no name has "beach" or "report" in it (search tests)
    for name, target in (("Summer", "T:\\Photos\\2024"), ("Summer picture", "T:\\Photos\\2024\\Beach 2.jpg"),
                         ("Paper", "T:\\Documents\\report.pdf"), ("Start me", "T:\\x.exe"), ("Stick", "E:\\x")):
        write("Documents/Links/%s.lnk" % name, lnk_maker().local(target))
    write("Documents/Links/Web page.url", b"[InternetShortcut]\r\nURL=http://example.invalid/\r\n")
    # 2.3 Ph57: what the phone's reader opens, in a folder of its own (PhonePreviewTest, PhoneReaderTest)
    write("Documents/Reader/Long book.epub", long_book())
    write("Documents/Reader/Long notes.txt", "".join("Line %d of the notes: the ferry leaves at dawn.\n" % n for n in range(1, 3001)).encode())
    write("Documents/Reader/Read me.md", READ_ME.encode())   # 2.3 Ph59
    write("Documents/Reader/Damaged.pdf", b"%PDF-1.4\nnothing else\n")
    write("Documents/Reader/Letter.docx", b"PK\x03\x04 not a real letter")
    write("Documents/Reader/Page.html", WEB_PAGE.encode())   # 2.3 Ph59
    # 2.3 Ph59: sounds: a film's own sound under a music name (its picture is ignored), a WAV, words, and a list of addresses
    os.makedirs(j(dest, "Documents", "Sounds"), exist_ok=True)
    shutil.copyfile(j(OUT, "film-one.mp4"), j(dest, "Documents", "Sounds", "Long tone.m4a"))
    write("Documents/Sounds/Short tone.wav", tone_wav(4))
    write("Documents/Sounds/Only words.mp3", b"These are only words.\n" * 50)
    write("Documents/Sounds/List.mp3", b"#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\nhttp://127.0.0.1:18790/next.ts\n#EXT-X-ENDLIST\n")
    return dest


def tone_wav(seconds, rate=16000):
    import io
    import math
    import wave
    b = io.BytesIO()
    with wave.open(b, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(b"".join(int(6000 * math.sin(n * 440 * 2 * math.pi / rate)).to_bytes(2, "little", signed=True) for n in range(rate * seconds)))
    return b.getvalue()


# 2.3 Ph59: every kind of Markdown Ferry shows, and two things it only shows as text
READ_ME = """# Trip notes

Pack **light**, bring *snacks*, and run `ferry --help` once.

## What to bring

- Passports
- Tickets
  - printed
  - on the phone
- A good book

1. Leave at seven
2. Park at pier 3

> The last boat leaves at dusk.

```
07:15  boat to the island
18:40  boat back
```

| Day | Boat  |
|-----|-------|
| Mon | 07:15 |

---

<script>document.title = "ran"</script> ![map](https://tracker.invalid/map.png)
"""


WEB_PAGE = """<!DOCTYPE html><html><head><meta charset="utf-8"><title>Timetable</title><style>
body { font-family: sans-serif; margin: 16px } h1 { color: #0a5 } table { border-collapse: collapse } td, th { border: 1px solid #999; padding: 6px 12px }
</style><script>document.title = "ran"</script></head><body><h1>Boats this week</h1><p>A page with its own colours. <a href="https://tracker.invalid/">A link that does nothing.</a></p>
<table><tr><th>Day</th><th>Out</th><th>Back</th></tr>%s</table><p><img src="https://tracker.invalid/map.png" alt="Map (from the internet)"></p></body></html>
""" % "".join("<tr><td>Day %d</td><td>07:%02d</td><td>18:%02d</td></tr>" % (n, n, n) for n in range(1, 41))


def long_book():
    """2.3 Ph57: three chapters of invented text with names, and a fourth that is one large link to the first."""
    import io
    import zipfile
    words = "the ferry crosses a quiet river before dawn and every lamp along the pier answers with its own small light".split()

    def para(seed, n):
        return " ".join(words[(seed * 7 + k * (3 + seed % 5)) % len(words)] for k in range(n)).capitalize() + "."
    chapters = {}
    for c in range(1, 4):
        chapters["c%d" % c] = "<h1>Crossing %d</h1>" % c + "".join("<p>%s</p>" % para(c * 100 + p, 60) for p in range(30))
    chapters["c4"] = '<p><a href="c1.xhtml">%s</a></p>' % para(9, 700)
    names = {"c1": "The pier", "c2": "The river", "c3": "The other side", "c4": "Links"}
    opf = ('<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata '
           'xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>The quiet river</dc:title></metadata><manifest>'
           + "".join('<item id="%s" href="%s.xhtml" media-type="application/xhtml+xml"/>' % (c, c) for c in chapters)
           + '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest><spine>'
           + "".join('<itemref idref="%s"/>' % c for c in chapters) + "</spine></package>")
    nav = ('<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol>'
           + "".join('<li><a href="%s.xhtml">%s</a></li>' % (c, names[c]) for c in chapters) + "</ol></nav></body></html>")
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip")
        z.writestr("META-INF/container.xml", '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:'
                   'tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/'
                   'oebps-package+xml"/></rootfiles></container>')
        z.writestr("book.opf", opf)
        z.writestr("nav.xhtml", nav)
        for c, body in chapters.items():
            z.writestr(c + ".xhtml", '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>%s</title></head><body>%s</body></html>' % (names[c], body))
    return b.getvalue()


def lnk_maker():
    """2.3 Ph42: pc/tests/lnk_maker.py, which builds Windows shortcuts."""
    sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "pc", "tests"))
    try:
        import lnk_maker as m
        return m
    finally:
        sys.path.pop(0)


def update_tree(dest):
    """2.3 Ph37: drive T of PC-N, the PC of the update job (update_from_22.py). Only made-up content."""
    import shutil
    import zipfile
    j = os.path.join
    for d in ("Update folder", "Documents", "Films", "Books"):
        os.makedirs(j(dest, d), exist_ok=True)
    with open(j(dest, "Documents", "Update notes.txt"), "wb") as f:
        f.write(b"Saved on the phone before the update.\n" * 40)
    shutil.copyfile(j(OUT, "film-one.mp4"), j(dest, "Films", "Update film.mp4"))          # two minutes
    chapters = ["c%d.xhtml" % n for n in range(1, 4)]
    with zipfile.ZipFile(j(dest, "Books", "Update book.epub"), "w") as z:
        z.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip")
        z.writestr("META-INF/container.xml", '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:'
                   'tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/'
                   'oebps-package+xml"/></rootfiles></container>')
        z.writestr("book.opf", '<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0">'
                   '<metadata><title xmlns="http://purl.org/dc/elements/1.1/">Update book</title></metadata><manifest>'
                   + "".join('<item id="%s" href="%s" media-type="application/xhtml+xml"/>' % (c[:2], c) for c in chapters)
                   + "</manifest><spine>" + "".join('<itemref idref="%s"/>' % c[:2] for c in chapters) + "</spine></package>")
        for n, c in enumerate(chapters, 1):
            z.writestr(c, '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>%d</title></head><body><h1>Chapter %d</h1>%s'
                       "</body></html>" % (n, n, "".join("<p>Paragraph %d of chapter %d. %s</p>" % (i, n, "The ferry crosses the "
                       "river and comes back. " * 6) for i in range(1, 31))))
    return dest


def main():
    os.makedirs(OUT, exist_ok=True)
    gps_jpeg(os.path.join(OUT, "gps.jpg"))
    for n in range(1, 6):
        picture(1920, 1080, COLOURS[n - 1], "Photo %d" % n).save(
            os.path.join(OUT, "photo%d.jpg" % n), "JPEG", quality=80)
    report_pdf(os.path.join(OUT, "report.pdf"))
    with open(os.path.join(OUT, "broken.jpg"), "wb") as f:  # JPEG signature, then garbage: undecodable
        f.write(b"\xff\xd8\xff\xe0" + b"\x00\x13\x37" * 500)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error",
                    "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=25",
                    "-f", "lavfi", "-i", "sine=frequency=440",
                    "-t", "6", "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p",
                    "-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart",
                    os.path.join(OUT, "small.mp4")], check=True)

    cast_mp4(os.path.join(OUT, "cast.mp4"))
    portrait_mp4(os.path.join(OUT, "portrait.mp4"))
    frame_counter_mp4(os.path.join(OUT, "frame-counter.mp4"))
    films()
    docs()

    sys.path.insert(0, PC)
    import ferry  # noqa: E402
    with open(os.path.join(OUT, "gps.jpg"), "rb") as f:
        status = ferry.exif_gps_status(f.read(65536))
    print("gps.jpg exif_gps_status:", status)
    if status != "present":
        sys.exit("gps.jpg has no GPS")
    for name in sorted(os.listdir(OUT)):
        print("%-12s %8d" % (name, os.path.getsize(os.path.join(OUT, name))))


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "update-tree":
        update_tree(sys.argv[2])
    elif len(sys.argv) == 3 and sys.argv[1] == "fs-tree":
        fs_tree(sys.argv[2])
    elif len(sys.argv) == 3 and sys.argv[1] == "phone-tree":     # 2.3 Ph39: the files of PC-P, the peer that plays a phone
        sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "pc"))
        sys.path.insert(1, os.path.join(sys.path[0], "tools"))
        import phone_peer
        with open(os.path.join(OUT, "film-one.mp4"), "rb") as f:
            phone_peer.phone_tree(sys.argv[2], lambda n: fs_photo(3000 + n), f.read())
        with open(os.path.join(sys.argv[2], "downloads", "table.csv"), "w", newline="") as f:     # 2.3 Ph54: opens as text on the TV
            f.write("day,steps\n" + "".join("%d,%d\n" % (n, n * 100) for n in range(1, 41)))
    elif "--frame-counter" in sys.argv:  # Ph29a: only the new clip (the others stay byte-identical)
        frame_counter_mp4(os.path.join(OUT, "frame-counter.mp4"))
    elif "--films" in sys.argv:
        films()
    elif "--docs" in sys.argv:
        docs()
    else:
        main()
