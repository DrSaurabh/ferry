"""2.3 Ph36 (CP302, D§13): the version line of this build is spelled the same everywhere, and nothing that ships or
builds still calls itself 2.2. The next version changes LINE here and follows the failures.

Tests are not read: they spell old versions on purpose. Whole old builds ("2.2.371") may be named anywhere."""
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
LINE, BEFORE = "2.3", "2.2"
FOLDERS = [".github/workflows", "android/app/src/main", "android/core/src/main", "android/ci", "pc", "tools", "docs/guide"]
FILES = ["README.md", "android/app/build.gradle.kts", "android/core/build.gradle.kts"]
SKIP = {"tests", "__pycache__", "dist", "dist-v22", "icons", "node_modules"}
TEXT = (".yml", ".kt", ".kts", ".xml", ".py", ".pyw", ".sh", ".bat", ".txt", ".md", ".html", ".js", ".css")
# the version of "this build": 2.2.0, 2.2.x, 2.2.n, 2.2.<run>, 2.2.$RUN, 2.2.${run}, 2.2.0-dev; not an address (10.0.2.2:80)
OLD = re.compile(r"(?<![\d.])%s\.(?:0\b|x\b|n\b|<|\$)" % re.escape(BEFORE))
# (file, what must be there)
PLACES = [
    ("pc/ferry.py", 'VERSION = "%s.0"' % LINE),
    ("pc/README.txt", "FERRY %s\n" % LINE),
    ("android/app/build.gradle.kts", '"%s.$ferryRun"' % LINE),
    ("android/app/build.gradle.kts", '"%s.0-dev.$ferryRun"' % LINE),
    ("android/app/src/main/java/app/ferry/DeviceModeLogic.kt", '"%s.$runNumber"' % LINE),
    ("android/app/src/main/java/app/ferry/DeviceModeLogic.kt", '"%s.0-dev.$runNumber"' % LINE),
    (".github/workflows/android.yml", 'NAME="%s.$FERRY_RUN_NUMBER"' % LINE),
    (".github/workflows/android.yml", 'NAME="%s.0-dev.$FERRY_RUN_NUMBER"' % LINE),
    (".github/workflows/release.yml", 'TAG="v%s.$RUN"' % LINE),
    (".github/workflows/release.yml", '--title "Ferry %s.$RUN"' % LINE),
    ("docs/guide/guide.md", "Ferry %s.x is ready" % LINE),
]


def read(rel):
    with open(os.path.join(ROOT, *rel.split("/")), encoding="utf-8") as fh:
        return fh.read().replace("\r\n", "\n")


def shipped_files():
    out = list(FILES)
    for base in FOLDERS:
        for folder, dirs, names in os.walk(os.path.join(ROOT, *base.split("/"))):
            dirs[:] = [d for d in dirs if d not in SKIP]
            out += [os.path.relpath(os.path.join(folder, n), ROOT).replace(os.sep, "/") for n in names
                    if n.endswith(TEXT) and not n.startswith("test_")]
    return sorted(set(out))


def test_the_pattern_finds_what_it_should():
    for bad in ('"2.2.0"', "app-2.2.x", "v2.2.$RUN", "2.2.0-dev.5", "2.2.<run>", '"2.2.n"', "2.2.${run}"):
        assert OLD.search(bad), bad
    for ok in ("2.2.371", "10.0.2.2:18765", "since 2.2.", "2.3.0", "12.2.0"):
        assert not OLD.search(ok), ok


def test_every_place_says_this_version():
    missing = [(rel, want) for rel, want in PLACES if want not in read(rel)]
    assert missing == []


def test_nothing_shipped_calls_itself_the_version_before():
    files = shipped_files()
    assert len(files) > 100 and "pc/ferry.py" in files and ".github/workflows/release.yml" in files
    found = ["%s:%d %s" % (rel, i, ln.strip()[:100]) for rel in files for i, ln in enumerate(read(rel).splitlines(), 1)
             if OLD.search(ln)]
    assert found == []
