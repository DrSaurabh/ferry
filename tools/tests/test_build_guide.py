"""tools/build_guide.py (A3, design §9, plan CP122/CP123 [PS18]): self-contained output, every shot: resolved or an
error without --allow-missing, shots found recursively by file name with the later attempt winning; the real guide
has the A3 sections incl. "Updating the TV" (D3) and the rare-items list."""
import base64
import os
import re
import struct
import subprocess
import sys
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "tools"))
import build_guide as bg  # noqa: E402

GUIDE = os.path.join(ROOT, "docs", "guide", "guide.md")


def png(w, h, colour=(200, 30, 30)):
    raw = b"".join(b"\x00" + bytes(colour) * w for _ in range(h))
    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def put(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as fh:
        fh.write(data)


def test_self_contained_with_embedded_shots(tmp_path):
    put(str(tmp_path / "shots" / "phone-try1" / "screenshots" / "phone" / "home.png"), png(4, 8))
    put(str(tmp_path / "shots" / "tv-try1" / "screenshots" / "tv" / "tv-home.png"), png(16, 9))
    md = ("# Ferry guide\n\nIntro with **bold** and `code` <script>.\n\n## Phone\n\n- one\n- two\n\n"
          "![Home](shot:home.png) ![TV](shot:tv-home.png)\n\n## TV\n\n1. first\n2. second\n")
    shots = bg.find_shots([str(tmp_path / "shots")])
    page, missing, used = bg.render(md, shots)
    assert missing == [] and used == ["home.png", "tv-home.png"]
    assert 'src="http' not in page and "<script" not in page.replace("&lt;script", "")
    assert page.count('src="data:image/png;base64,') == 2
    assert '<figure class="phone">' in page and '<figure class="tv">' in page
    assert "<strong>bold</strong>" in page and "<code>code</code>" in page and "&lt;script&gt;" in page
    assert '<a href="#phone">Phone</a>' in page and '<a href="#tv">TV</a>' in page
    assert "<ul><li>one</li><li>two</li></ul>" in page and "<ol><li>first</li><li>second</li></ol>" in page
    b64 = re.search(r'src="data:image/png;base64,([^"]+)"', page).group(1)
    assert base64.b64decode(b64) == png(4, 8)


def test_missing_shot_fails_without_allow_missing(tmp_path):
    md = "# G\n\n![x](shot:nowhere.png)\n"
    try:
        bg.render(md, {})
        assert False, "should fail"
    except bg.MissingShot as e:
        assert "nowhere.png" in str(e)
    page, missing, _ = bg.render(md, {}, allow_missing=True)
    assert missing == ["nowhere.png"] and "Picture missing" in page


def test_later_attempt_wins(tmp_path):
    put(str(tmp_path / "phone-try1" / "screenshots" / "phone" / "a.png"), png(2, 4, (1, 1, 1)))
    put(str(tmp_path / "phone-try2" / "screenshots" / "phone" / "a.png"), png(2, 4, (2, 2, 2)))
    put(str(tmp_path / "deep" / "x" / "y" / "b.png"), png(2, 4))
    found = bg.find_shots([str(tmp_path)])
    assert "phone-try2" in found["a.png"] and found["b.png"].endswith(os.path.join("y", "b.png"))


def test_command_line_and_exit_codes(tmp_path):
    src = tmp_path / "g.md"
    src.write_text("# G\n\n![x](shot:a.png)\n", encoding="utf-8")
    out = tmp_path / "out" / "Ferry-Guide.html"
    tool = os.path.join(ROOT, "tools", "build_guide.py")
    r = subprocess.run([sys.executable, tool, str(src), "--shots", str(tmp_path / "shots"), "--out", str(out)],
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True)
    assert r.returncode == 1 and "a.png" in r.stderr and not out.exists()
    r = subprocess.run([sys.executable, tool, str(src), "--shots", str(tmp_path / "shots"), "--out", str(out), "--allow-missing"],
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True)
    assert r.returncode == 0 and out.exists()
    put(str(tmp_path / "shots" / "a.png"), png(3, 6))
    r = subprocess.run([sys.executable, tool, str(src), "--shots", str(tmp_path / "shots"), "--out", str(out)],
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True)
    assert r.returncode == 0 and "1 screenshots (0 missing" in r.stdout


def test_the_real_guide_has_the_a3_sections_and_builds():
    with open(GUIDE, encoding="utf-8") as fh:
        md = fh.read()
    heads = re.findall(r"^##+ (.+)$", md, re.M)
    for must in ("Start Ferry on the PC", "Install on the phone", "Install on the Fire TV", "Send photos and videos",
                 "Files from the PC", "Play on the TV and the phone as remote", "Watching on the TV",
                 "Updating the TV", "Something's wrong and logs", "About", "Troubleshooting", "Rare items to check once"):
        assert must in heads, must
    # 2.2 (M207, Ph26c flip B333): no console - the logs zip is the window's "Zip logs to send for help" button; the
    # install is Ferry.bat with "click Run" (no Unblock, no Python to install).
    assert "8765/tv" in md and "Zoom" in md and "PDF" in md and "**Zip logs to send for help**" in md
    assert "If Windows asks whether to run Ferry.bat, click **Run**" in md and "Unblock" not in md
    assert "python.org" not in md
    rare = md.split("## Rare items to check once")[1]
    for item in ("First TV install", "First update install", "Permission setup"):
        assert item in rare, item
    names = re.findall(r"shot:([^)\s]+)", md)
    assert len(names) == len(set(names)) and all(n.endswith(".png") for n in names)
    page, missing, used = bg.render(md, {}, allow_missing=True)
    assert len(missing) == len(names) and 'src="http' not in page

