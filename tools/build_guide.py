#!/usr/bin/env python3
"""Build the self-contained Ferry-Guide.html (requirement A3, design §9, plan CP122/CP123). Python stdlib only.

    python tools/build_guide.py docs/guide/guide.md --shots DIR [--shots DIR …] --out pc/Ferry-Guide.html [--allow-missing]

The guide source uses a fixed markdown subset: ``#`` / ``##`` / ``###`` headings, paragraphs, ``-`` lists, ``1.``
numbered lists, ``**bold**``, ```code```, and screenshots ``![alt](shot:<file>.png)`` (several on one line form a
row). Screenshots are looked up by file name anywhere under the ``--shots`` folders (CI's tour artifacts); when the
same name exists in several attempt folders the later attempt wins (``…-try2/`` over ``…-try1/``). Images are
embedded as base64, so the file works offline and from the PC's ``/guide``. A missing screenshot is an error unless
``--allow-missing`` (branches, or a run where a suite failed): then a short "picture missing" note takes its place.
"""
import argparse
import base64
import html
import os
import re
import sys

SHOT = re.compile(r"!\[([^\]]*)\]\(shot:([^)\s]+)\)")
SIZE_WARN = 10 << 20

CSS = """
:root { --bg:#fbfbfa; --fg:#1d1d1f; --muted:#5f6368; --card:#ffffff; --line:#e3e3e0; --accent:#0b6bcb; }
@media (prefers-color-scheme: dark) { :root { --bg:#151517; --fg:#ececec; --muted:#a0a4a8; --card:#1f1f22; --line:#333338; --accent:#6aa9ff; } }
* { box-sizing: border-box; }
body { margin:0; background:var(--bg); color:var(--fg); font: 17px/1.55 "Segoe UI", Roboto, Helvetica, Arial, sans-serif; }
main { max-width: 860px; margin: 0 auto; padding: 24px 16px 64px; }
h1 { font-size: 2em; margin: .2em 0 .3em; }
h2 { font-size: 1.45em; margin: 1.8em 0 .5em; padding-top: .6em; border-top: 1px solid var(--line); }
h3 { font-size: 1.15em; margin: 1.3em 0 .4em; }
p, li { max-width: 72ch; }
code { font-family: Consolas, Menlo, monospace; background: var(--card); border: 1px solid var(--line); border-radius: 4px; padding: 0 4px; }
nav ol { columns: 2; padding-left: 1.2em; }
nav a, a { color: var(--accent); }
.shots { display:flex; flex-wrap:wrap; gap:14px; margin: 12px 0 20px; align-items:flex-start; }
figure { margin:0; background:var(--card); border:1px solid var(--line); border-radius:10px; padding:8px; }
figure img { display:block; border-radius:6px; }
figure.phone img { width: 230px; height:auto; }
figure.tv img { width: 100%; max-width: 820px; height:auto; }
figure.tv { flex: 1 1 100%; }
figcaption { color: var(--muted); font-size: .85em; margin-top: 6px; max-width: 230px; }
figure.tv figcaption { max-width: none; }
.missing { color: var(--muted); font-style: italic; border:1px dashed var(--line); padding: 10px; border-radius: 8px; }
footer { color: var(--muted); font-size: .85em; margin-top: 48px; }
@media (max-width: 560px) { nav ol { columns: 1; } figure.phone img { width: 160px; } figcaption { max-width: 160px; } }
"""


class MissingShot(Exception):
    pass


def _try_rank(path):
    """Higher = later attempt: ``…-try2`` beats ``…-try1``; paths without an attempt rank lowest."""
    nums = [int(n) for n in re.findall(r"try(\d+)", path)]
    return (max(nums) if nums else 0, path)


def find_shots(dirs):
    """{file name: path} over every folder (recursively); the later attempt wins."""
    found = {}
    for d in dirs:
        if not os.path.isdir(d):
            continue
        for dirpath, dirnames, filenames in os.walk(d):
            for fn in filenames:
                if not fn.lower().endswith(".png"):
                    continue
                p = os.path.join(dirpath, fn)
                if fn not in found or _try_rank(p) > _try_rank(found[fn]):
                    found[fn] = p
    return found


def png_size(data):
    if data[:8] == b"\x89PNG\r\n\x1a\n" and len(data) >= 24:
        return int.from_bytes(data[16:20], "big"), int.from_bytes(data[20:24], "big")
    return 0, 0


def inline(text):
    """Escapes HTML, then ``**bold**`` and ```code```."""
    out = []
    for i, part in enumerate(re.split(r"(`[^`]+`)", text)):
        if i % 2:
            out.append("<code>%s</code>" % html.escape(part[1:-1]))
        else:
            e = html.escape(part)
            e = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", e)
            out.append(e)
    return "".join(out)


def slug(text, used):
    s = re.sub(r"[^a-z0-9]+", "-", text.lower()).strip("-") or "section"
    base, n = s, 2
    while s in used:
        s = "%s-%d" % (base, n)
        n += 1
    used.add(s)
    return s


def figure(alt, name, shots, allow_missing, missing):
    path = shots.get(name)
    if path is None:
        missing.append(name)
        if not allow_missing:
            raise MissingShot(name)
        return '<div class="missing">Picture missing: %s</div>' % html.escape(alt or name)
    with open(path, "rb") as fh:
        data = fh.read()
    w, h = png_size(data)
    cls = "tv" if w > h else "phone"
    b64 = base64.b64encode(data).decode("ascii")
    cap = "<figcaption>%s</figcaption>" % inline(alt) if alt else ""
    return '<figure class="%s"><img alt="%s" src="data:image/png;base64,%s">%s</figure>' % (cls, html.escape(alt, quote=True), b64, cap)


def render(md, shots, allow_missing=False):
    """→ (html text, [missing shot names], [used shot names])."""
    missing, used = [], []
    lines = md.splitlines()
    body, toc, ids = [], [], set()
    title = "Ferry guide"
    para, lst, lst_kind = [], [], None

    def flush():
        nonlocal para, lst, lst_kind
        if para:
            body.append("<p>%s</p>" % inline(" ".join(para)))
            para = []
        if lst:
            tag = "ol" if lst_kind == "ol" else "ul"
            body.append("<%s>%s</%s>" % (tag, "".join("<li>%s</li>" % inline(x) for x in lst), tag))
            lst, lst_kind = [], None

    for raw in lines:
        line = raw.rstrip()
        if not line.strip():
            flush()
            continue
        if line.startswith("<!--"):
            continue
        m = re.match(r"^(#{1,3}) (.+)$", line)
        if m:
            flush()
            level, text = len(m.group(1)), m.group(2).strip()
            if level == 1:
                title = text
                body.append("<h1>%s</h1>" % inline(text))
                body.append("{{TOC}}")
            else:
                sid = slug(text, ids)
                if level == 2:
                    toc.append((sid, text))
                body.append('<h%d id="%s">%s</h%d>' % (level, sid, inline(text), level))
            continue
        if SHOT.search(line) and not SHOT.sub("", line).strip():
            flush()
            figs = []
            for alt, name in SHOT.findall(line):
                used.append(name)
                figs.append(figure(alt, name, shots, allow_missing, missing))
            body.append('<div class="shots">%s</div>' % "".join(figs))
            continue
        if SHOT.search(line):
            raise ValueError("a screenshot must be on a line of its own: %r" % line)
        m = re.match(r"^\s*(-|\d+\.) (.+)$", line)
        if m:
            if para:
                flush()
            kind = "ul" if m.group(1) == "-" else "ol"
            if lst and kind != lst_kind:
                flush()
            lst_kind = kind
            lst.append(m.group(2))
            continue
        if lst and raw.startswith("  "):     # a list item continued on the next line
            lst[-1] += " " + line.strip()
            continue
        if lst:
            flush()
        para.append(line.strip())
    flush()
    nav = '<nav><h2 style="border:0;margin-top:1em">Contents</h2><ol>%s</ol></nav>' % "".join(
        '<li><a href="#%s">%s</a></li>' % (sid, inline(t)) for sid, t in toc)
    content = "\n".join(nav if b == "{{TOC}}" else b for b in body)
    page = ("<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\">"
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
            "<title>%s</title><style>%s</style></head><body><main>\n%s\n"
            "<footer>Ferry guide · pictures from the automatic test runs (emulators), so a real phone or TV can look "
            "slightly different.</footer></main></body></html>\n") % (html.escape(title), CSS, content)
    return page, missing, used


def main(argv=None):
    p = argparse.ArgumentParser(description="Build Ferry-Guide.html from docs/guide/guide.md + screenshots")
    p.add_argument("source", help="docs/guide/guide.md")
    p.add_argument("--shots", action="append", default=[], help="folder with screenshots (searched recursively)")
    p.add_argument("--out", required=True, help="output HTML file")
    p.add_argument("--allow-missing", action="store_true", help="a missing screenshot becomes a note, not an error")
    a = p.parse_args(argv)
    with open(a.source, encoding="utf-8") as fh:
        md = fh.read()
    shots = find_shots(a.shots)
    try:
        page, missing, used = render(md, shots, a.allow_missing)
    except MissingShot as e:
        print("build_guide.py: screenshot %s not found under %s (use --allow-missing on branches)"
              % (e, ", ".join(a.shots) or "(no --shots)"), file=sys.stderr)
        return 1
    os.makedirs(os.path.dirname(os.path.abspath(a.out)), exist_ok=True)
    with open(a.out, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(page)
    size = os.path.getsize(a.out)
    print("%s  %d bytes, %d screenshots (%d missing%s)" % (
        a.out, size, len(used), len(missing), (": " + ", ".join(missing)) if missing else ""))
    if size > SIZE_WARN:
        print("build_guide.py: WARNING the guide is larger than 10 MB", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
