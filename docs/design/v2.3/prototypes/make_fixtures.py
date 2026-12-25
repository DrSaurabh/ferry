"""Test chapters for the paged-reader prototype (invented text). Usage: make_fixtures.py OUTDIR"""
import os, random, struct, sys, zlib
out = sys.argv[1]; os.makedirs(out, exist_ok=True); R = random.Random(7)
W = "the ferry crosses a quiet river before dawn and every lamp along the pier answers with its own small light while passengers sleep under blankets".split()
def sent(n=None): return (" ".join(R.choice(W) for _ in range(n or R.randint(8, 22)))).capitalize() + "."
def para(k=None): return " ".join(sent() for _ in range(k or R.randint(1, 9)))
def png(name, w, h):
    raw = b"".join(b"\0" + bytes((40 + 180 * y // h, 90, 200 - 150 * y // h)) * w for y in range(h))
    c = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
    open(os.path.join(out, name), "wb").write(b"\x89PNG\r\n\x1a\n" + c(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + c(b"IDAT", zlib.compress(raw, 9)) + c(b"IEND", b""))
png("tall.png", 300, 2400); png("wide.png", 2400, 500); png("small.png", 60, 40)
def doc(name, body, css="", battr=""):
    open(os.path.join(out, name + ".html"), "w", encoding="utf-8").write(
        f'<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,minimum-scale=1"><style>::-webkit-scrollbar{{display:none}}{css}</style><link rel="stylesheet" href="/reader.css"></head><body{battr}>{body}</body></html>')
def ps(n): return "".join(f'<p id="p{i}">{para()}</p>' for i in range(n))
doc("plain", "<h1>Chapter One</h1>" + ps(400))
doc("chapter", "<h1>Chapter Two</h1>" + ps(45))
doc("short", "<h1>Short</h1><p>" + para(2) + "</p>")
doc("longwords", "".join(f"<p>{para(2)} {'Donaudampfschiff' * 12} {para(2)} https://example.invalid/{'a1b2' * 60}</p>" for _ in range(40)))
mix = []
for i in range(120):
    mix.append(f'<p id="p{i}">{para()}</p>')
    if i % 12 == 3: mix.append('<img src="tall.png" alt="">')
    if i % 12 == 7: mix.append('<figure><img src="wide.png" alt=""><figcaption>A caption</figcaption></figure>')
    if i % 12 == 9: mix.append(f'<p>{para(1)} <img src="small.png" alt=""> {para(1)}</p>')
    if i % 15 == 10: mix.append(f"<h2>{sent(5)}</h2>")
doc("images", "".join(mix))
def table(rows, cols, words): return "<table border=1>" + "".join("<tr>" + "".join(f"<td>{sent(words)}</td>" for _ in range(cols)) + "</tr>" for _ in range(rows)) + "</table>"
doc("tables", "".join(f"<p>{para()}</p>" + table(14, 3, 6) + table(6, 12, 3) for _ in range(12)))
AR = "كانت العبارة تعبر النهر بهدوء قبل الفجر وكل مصباح على الرصيف يجيب بضوئه الصغير".split()
doc("rtl", "".join("<p>" + " ".join(R.choice(AR) for _ in range(R.randint(20, 120))) + ".</p>" for _ in range(150)), battr=' class="ferry-rtl"')
# a book whose own CSS fights the reader
doc("hostile", '<div class="wrap">' + "".join(f'<p class="k{i % 5}">{para()}</p>' for i in range(150)) + '<div class="fx">' + "".join(f"<div>{para(2)}</div>" for _ in range(6)) + "</div></div>",
    css="body{margin:5%;height:300px;overflow:hidden;font-size:9pt;background:white} .wrap{position:absolute;left:-40px;width:1400px;height:900px;overflow:auto;column-count:2}"
        ".k1{line-height:11px;font-size:20px}.k2{font-size:2.4em;line-height:1}.k3{position:relative;top:13px;margin:0 0 37px 90px}.k4{float:left;width:50%}.fx{display:flex}")
nested = "<div>" * 30 + ps(60) + "</div>" * 30
doc("nested", nested)
doc("big", ps(5200))  # about 3 MB
lines = "".join(f"<p>{i:07d} 2026-01-01 12:00:{i % 60:02d} INFO worker {sent(R.randint(2, 40))}</p>" for i in range(500))
doc("log", lines, css="body{font-family:monospace!important;font-size:18px!important} p{margin:0;white-space:pre-wrap}")
