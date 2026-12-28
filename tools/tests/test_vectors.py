"""2.3 Ph36 (CP309): the vectors in testdata/v2.3/ hold what the design says, so that the Kotlin and Python code tested
with them can be right at all. The rules themselves are written once per language, not here."""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
FOLDER = os.path.join(ROOT, "testdata", "v2.3")
MARKS = "\u061c\u200b\u200e\u200f\u2060\ufeff" + "".join(map(chr, list(range(0x202A, 0x202F)) + list(range(0x2066, 0x206A))))


def load(name):
    with open(os.path.join(FOLDER, name), encoding="utf-8") as fh:
        return json.load(fh)


def units(s):
    return len(s.encode("utf-16-le", "surrogatepass")) // 2


def test_names():
    v = load("names.json")
    assert v["max"] == 40 and len(v["cases"]) >= 30 and len({c["what"] for c in v["cases"]}) == len(v["cases"])
    for c in v["cases"]:
        out = c["clean"]
        assert units(out) <= 40 and out == out.strip() and "  " not in out, c
        assert not re.search(r"[\x00-\x1f\x7f-\x9f\ud800-\udfff]", out) and not set(out) & set(MARKS), c
        assert not re.search(r"\s", out.replace(" ", "")), c
        raw = c["raw"] or ""
        letters = iter(raw)
        assert all(ch in letters for ch in out if ch != " "), "only leaves out, never adds or reorders: %r" % (c,)
        if raw == out:
            assert units(raw) <= 40
    text = json.dumps(v, ensure_ascii=False)
    for must in ("\u092b\u093c", "\U0001f4f1", "\u200d", "\u202e", "\ud83d"):       # Hindi, emoji, joiner, mark, half pair
        assert must in text, ascii(must)


def test_ids():
    v = load("ids.json")
    rx = re.compile(r"[0-9a-f]{16}")
    assert v["ok"] and all(rx.fullmatch(s) for s in v["ok"])
    assert len(v["bad"]) > 10 and not any(s is not None and rx.fullmatch(s) for s in v["bad"])
    assert all(t["refused"] == (bool(t["header"]) and t["header"] != t["own"]) for t in v["to"])


def test_file_types():
    v = load("file-types.json")
    groups = {k: v[k] for k in ("photo", "video", "pdf", "text", "book", "music", "web", "sheet")}
    flat = [e for g in groups.values() for e in g]
    assert len(flat) == len(set(flat)) and all(re.fullmatch(r"[a-z0-9]+", e) for e in flat)
    assert set(groups["text"]) == set("txt log csv tsv json xml ini srt yaml md".split())                     # D§9, slip list
    assert set(groups["music"]) == set("mp3 m4a aac flac ogg opus wav amr".split())                           # D§9, Ph59
    assert groups["web"] == ["html", "htm"]                                                                  # D§9, Ph59
    assert groups["pdf"] == ["pdf"] and groups["book"] == ["epub"]
    for never in ("apk", "exe", "docx", "zip", "lnk", "url"):
        assert never in groups["sheet"], never
    of = {e: g for g, es in groups.items() for e in es}
    for c in v["names"]:
        stem, dot, end = c["name"].rpartition(".")
        end = re.sub("[A-Z]", lambda m: m.group().lower(), end)
        assert c["open"] == (of.get(end, "sheet") if dot and stem else "sheet"), c


def test_photo_and_video_endings_are_the_pcs():
    """The PC's fs/list calls the same endings photo and video, so a tap never opens something else than the icon says."""
    sys.path.insert(0, os.path.join(ROOT, "pc"))
    try:
        import fsguard
    finally:
        sys.path.pop(0)
    v = load("file-types.json")
    assert {"." + e for e in v["photo"]} == fsguard.PHOTO_EXT and {"." + e for e in v["video"]} == fsguard.VIDEO_EXT


def test_nothing_private_and_no_invisible_characters_in_the_files():
    for name in sorted(os.listdir(FOLDER)):
        if name.endswith(".json"):
            with open(os.path.join(FOLDER, name), encoding="utf-8") as fh:
                text = fh.read()
            assert not set(text) & set(MARKS) and "\r" not in text, name
            assert not re.search(r"saurabh|192\.168\.", text, re.I), name
