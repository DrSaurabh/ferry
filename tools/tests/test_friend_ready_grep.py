"""Friend-ready check (M4, M227, M237; design §9.5, plan Ph34): what a person reads in Ferry fits any home.

Read here: the guide, pc/README.txt, the app's strings, the PC window's files, and the text constants of the PC
program and the app code. Not read: docs/ (build records; H38, PS218), tests, comments and docstrings.

- no owner name, except in the copyright line; the GitHub repo name only in its two constants (M227);
- no home addresses except the made-up examples in EXAMPLE_ADDRESSES;
- no device model codes; no "for Claude", "SHA-256" or "A–B" on a screen (M237: plain words).
"""
import ast
import glob
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
GUIDE = "docs/guide/guide.md"
README = "pc/README.txt"
VALUES = "android/app/src/main/res/values"
STRINGS = VALUES + "/strings.xml"
WINDOW = ["pc/window/page.html", "pc/window/app.js", "pc/window/style.css"]
REPO_CONSTANTS = {"pc/updater.py": "UPDATE_REPO", "android/core/src/main/kotlin/app/ferry/core/setup/PcZipFetch.kt": "REPO"}
EXAMPLE_ADDRESSES = {"192.168.1.5", "192.168.1.23", "192.168.1.30"}

OWNER = re.compile(r"saurabh|sawhney", re.I)
COPYRIGHT = re.compile(r"(?:©|\(c\)|\\u00a9) 2026 Saurabh Sawhney", re.I)
ADDRESS = re.compile(r"\b(?:10|127|169|172|192)\.\d{1,3}\.\d{1,3}\.\d{1,3}\b")
MODEL = re.compile(r"\b(?:V2\d{3}[A-Z]?|AFT[A-Z0-9]{1,6}|SM-[A-Z]\d+\w*|X\d{3}(?: Pro)?)\b")
NOT_PLAIN = re.compile(r"for Claude|to Claude|tell Claude|SHA-?256|\bA–B\b|2\.1 trial", re.I)


def read(rel):
    with open(os.path.join(ROOT, *rel.split("/")), encoding="utf-8") as fh:
        return fh.read()


def string_files():
    """strings.xml and every strings_*.xml (2.3, CP306): all that the app says."""
    found = sorted(glob.glob(os.path.join(ROOT, *VALUES.split("/"), "strings*.xml")))
    return [VALUES + "/" + os.path.basename(p) for p in found]


def problems(text):
    """What is not friend-ready in ``text``: [(kind, match)]."""
    out = [("owner", m.group()) for m in OWNER.finditer(COPYRIGHT.sub("", text))]
    out += [("address", m.group()) for m in ADDRESS.finditer(text) if m.group() not in EXAMPLE_ADDRESSES]
    out += [("model", m.group()) for m in MODEL.finditer(text)]
    out += [("words", m.group()) for m in NOT_PLAIN.finditer(text)]
    return out


def strip_xml_comments(text):
    return re.sub(r"<!--.*?-->", "", text, flags=re.S)


def strip_js_comments(text):
    return re.sub(r"(?m)(^|\s)//.*$", r"\1", re.sub(r"/\*.*?\*/", "", text, flags=re.S))


def python_texts(rel):
    """[(line, text)] of every text constant that is not a docstring."""
    tree = ast.parse(read(rel))
    docs = set()
    for node in ast.walk(tree):
        if isinstance(node, (ast.Module, ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)) and node.body:
            first = node.body[0]
            if isinstance(first, ast.Expr) and isinstance(getattr(first, "value", None), ast.Constant):
                docs.add(id(first.value))
    return [(n.lineno, n.value) for n in ast.walk(tree)
            if isinstance(n, ast.Constant) and isinstance(n.value, str) and id(n) not in docs]


def pc_modules():
    return ["pc/" + os.path.basename(p) for p in sorted(glob.glob(os.path.join(ROOT, "pc", "*.py")))] + ["pc/launcher.pyw"]


def kotlin_files():
    out = []
    for base in ("android/app/src/main/java", "android/core/src/main/kotlin"):
        for folder, _dirs, names in os.walk(os.path.join(ROOT, *base.split("/"))):
            out += [os.path.relpath(os.path.join(folder, n), ROOT).replace(os.sep, "/") for n in names if n.endswith(".kt")]
    return sorted(out)


def test_the_patterns_find_what_they_should():
    bad = "Saurabh's phone at 192.168.0.77 (V2413, AFTSS): zip logs for Claude, SHA-256, A–B"
    assert {k for k, _ in problems(bad)} == {"owner", "address", "model", "words"} and len(problems(bad)) == 7
    ok = "© 2026 Saurabh Sawhney · Built with Claude (Anthropic) · 192.168.1.5:8765/tv · vivo · Fire OS 8"
    assert problems(ok) == []


def test_guide_and_readme():
    for rel in (GUIDE, README):
        assert problems(read(rel)) == [], rel


def test_app_strings():
    files = string_files()
    assert {VALUES + "/strings%s.xml" % n for n in ("", "_devices", "_reader", "_guide", "_delete")} <= set(files)
    for rel in files:
        assert problems(strip_xml_comments(read(rel))) == [], rel
    notices = os.path.join(ROOT, "android", "app", "src", "main", "res", "raw", "notices.txt")
    with open(notices, encoding="utf-8") as fh:
        assert problems(fh.read()) == []


OLD_LABEL = re.compile(r"something\s*(?:\\?['\u2019]|&#39;|&apos;)?s\s+wrong", re.I)


def test_the_old_feedback_label_is_gone():
    """2.3 RF1 (A1): the button is "Feedback" everywhere a person reads, in every strings*.xml; they write the old one with \\'."""
    for old in ("Something's wrong", "Something\\'s wrong?", "something\u2019s  wrong"):
        assert OLD_LABEL.search(old), old
    texts = {rel: read(rel) for rel in (GUIDE, README)}
    for rel in string_files():
        texts[rel] = strip_xml_comments(read(rel))
    for rel in WINDOW:
        texts[rel] = strip_js_comments(read(rel)) if rel.endswith((".js", ".css")) else strip_xml_comments(read(rel))
    for rel in pc_modules():
        texts[rel] = "\n".join(t for _, t in python_texts(rel))
    for rel in kotlin_files():
        texts[rel] = "\n".join(ln for ln in read(rel).splitlines() if not ln.lstrip().startswith(("*", "/*", "//")))
    assert [rel for rel, t in texts.items() if OLD_LABEL.search(t)] == []
    assert ">Feedback<" in texts[STRINGS] and "**Feedback**" in texts[GUIDE] and "Feedback" in texts[README]


def test_pc_window():
    for rel in WINDOW:
        text = strip_js_comments(read(rel)) if rel.endswith((".js", ".css")) else strip_xml_comments(read(rel))
        assert problems(text) == [], rel


def test_pc_program_texts():
    for rel in pc_modules():
        for line, text in python_texts(rel):
            if REPO_CONSTANTS.get(rel) and text == "DrSaurabh/ferry":
                continue
            found = [(k, m) for k, m in problems(text)
                     if not (k == "address" and m in ("127.0.0.1", "127.0.0.0", "10.0.0.0", "172.16.0.0", "192.168.0.0",
                                                      "169.254.0.0"))]        # network rules, not someone's home
            # plain words are for sentences (a header or file name is not one); the updater's two log details stay
            found = [(k, m) for k, m in found if not (k == "words" and (" " not in text or rel == "pc/updater.py"))]
            assert found == [], "%s:%d %r" % (rel, line, text[:80])


def test_repo_name_only_in_its_two_constants():
    """M227: never shown to a person ("from Ferry's GitHub page"); one place per program to change it."""
    for rel in pc_modules() + kotlin_files():
        rows = [ln for ln in read(rel).splitlines() if "DrSaurabh" in ln]
        if rel in REPO_CONSTANTS:
            assert len(rows) == 1 and re.search(r"\b%s\b.*=.*\"DrSaurabh/ferry\"" % REPO_CONSTANTS[rel], rows[0]), rel
        else:
            assert rows == [], rel


def test_kotlin_texts_name_no_one():
    for rel in kotlin_files():
        for n, line in enumerate(read(rel).splitlines(), 1):
            if line.lstrip().startswith(("*", "/*", "//")):
                continue
            for text in re.findall(r'"((?:[^"\\]|\\.)*)"', line.split("//")[0] if "://" not in line else line):
                if text == "DrSaurabh/ferry":
                    continue
                assert not [p for p in problems(text) if p[0] == "owner" or p[1].lower().endswith("claude")], "%s:%d" % (rel, n)


def test_every_guide_picture_is_taken_by_a_test():
    """A renamed screenshot would only fail in the main run's `package` job; this finds it on the branch. Names built
    from a prefix ("tour-$name") match by the part after the prefix."""
    literals = set()
    for folder, _dirs, names in os.walk(os.path.join(ROOT, "android", "app", "src", "androidTest")):
        for n in names:
            if n.endswith(".kt"):
                with open(os.path.join(folder, n), encoding="utf-8") as fh:
                    literals.update(re.findall(r'"([a-z0-9-]+)"', fh.read()))
    for name in re.findall(r"shot:([^)\s]+)\.png", read(GUIDE)):
        parts = [name] + [name[len(p):] for p in ("tour-setup-", "tour-", "waiting-", "tabs-") if name.startswith(p)]
        assert any(p in literals for p in parts), name
