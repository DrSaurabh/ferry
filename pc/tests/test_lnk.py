"""2.3 Ph42 (D1, D2; design 6): lnk.py gives the text in a shortcut or its own error, whatever the bytes are."""
import ast
import glob
import json
import os
import random

import pytest

import lnk
from helpers import ROOT
from lnk_maker import FOLDER, GENERATED, env_block, link_info, local, make

ENV = {"USERPROFILE": "T:\\Users\\bob", "HomeDrive": "T:", "HOMEPATH": "\\Users\\bob", "SECRET": "T:\\x"}


def ansi(b):
    return b.decode("cp1252", "strict")


def read(data, env=ENV):
    return lnk.target(data, env, ansi)


def why(data, env=ENV):
    with pytest.raises(lnk.LnkError) as e:
        read(data, env)
    return e.value.reason


def test_generated_files_are_what_the_maker_makes():
    for name, data in GENERATED.items():
        with open(os.path.join(FOLDER, name), "rb") as f:
            assert f.read() == data, "run pc/tests/lnk_maker.py"


def test_link_info():
    assert read(GENERATED["file.lnk"]) == "T:\\Docs\\notes.txt"
    assert read(local("T:\\Été\\a.txt")) == "T:\\Été\\a.txt"                        # the code page
    assert read(GENERATED["unicode.lnk"]) == "T:\\नमस्ते\\\U0001f600.txt"            # Unicode wins over "?"
    assert read(make(link_info("T:\\a", "b.txt"))) == read(make(link_info("T:\\a\\", "b.txt"))) == "T:\\a\\b.txt"
    assert read(make(link_info("T:\\?", "x", wide="T:\\ж"))) == "T:\\ж\\x"          # each piece by itself
    assert read(make(link_info("T:\\a", "?", wide_suffix="ж"))) == "T:\\a\\ж"


def test_local_path_wins_over_the_network_one():
    assert read(GENERATED["shared-folder.lnk"]) == "T:\\Docs\\notes.txt"


def test_another_computer():
    assert read(GENERATED["network.lnk"]) == "\\\\"                                 # which one isn't read
    assert read(local("Z:\\a.txt", drive_type=4)) == "\\\\"                         # a network drive with a letter
    assert read(make(env=env_block("\\\\server\\share\\a.txt"))).startswith("\\\\server")


def test_environment_block():
    assert read(GENERATED["environment.lnk"]) == "T:\\Users\\bob\\notes.txt"
    assert read(make(env=env_block("%HOMEDRIVE%%homepath%\\a"))) == "T:\\Users\\bob\\a"            # any case; ANSI only
    assert read(make(env=env_block("x", "%USERPROFILE%\\ж"))) == "T:\\Users\\bob\\ж"
    assert read(make(link_info("T:\\one"), env=env_block("T:\\two"))) == "T:\\one"                 # LinkInfo first
    assert read(make(link_info("T:\\one"), env=env_block("T:\\two"), flags=0x100)) == "T:\\two"    # ForceNoLinkInfo
    other = b"\x0c\0\0\0\x05\0\0\xa0abcd"
    assert read(make(env=env_block("T:\\two"), extra=other)) == "T:\\two"
    for s in ("%SECRET%\\a", "%windir%\\explorer.exe", "%PUBLIC%\\a", "%%\\a"):                    # not on the list, not set
        assert why(make(env=env_block(s))) == "unreadable"


def test_no_path_and_damaged():
    assert why(GENERATED["control-panel.lnk"]) == why(make()) == why(make(link_info(None))) == "windows_item"
    assert why(b"") == why(b"L\0\0\0 fake shortcut") == why(b"MZ" + bytes(200)) == "unreadable"
    assert why(make(link_info(b"T:\\\x81"))) == "unreadable"                         # not in the code page: never guessed
    assert why(local("T:\\a") + bytes(lnk.MAX_BYTES)) == "unreadable"


def test_arguments_and_item_list_are_never_used():
    assert why(make(args="T:\\Docs\\notes.txt")) == "windows_item"


def windows_files():
    with open(os.path.join(FOLDER, "windows.json"), encoding="utf-8") as f:
        return json.load(f)


@pytest.mark.parametrize("row", windows_files() if os.path.isfile(os.path.join(FOLDER, "windows.json")) else [],
                         ids=lambda r: r["file"] if isinstance(r, dict) else "none")
def test_files_made_by_windows(row):
    with open(os.path.join(FOLDER, row["file"]), "rb") as f:
        data = f.read()
    if row.get("reason"):
        assert why(data) == row["reason"]
    else:
        assert read(data).lower() == row["text"].lower()


def damaged():
    """More than 18,000 versions: cut at every byte, single bytes changed, huge numbers in every place."""
    rnd = random.Random(42)
    seeds = [open(p, "rb").read() for p in sorted(glob.glob(os.path.join(FOLDER, "*.lnk")))]
    for s in seeds:
        for n in range(len(s)):
            yield s[:n]
        for at in range(len(s)):
            yield s[:at] + bytes([rnd.randrange(256)]) + s[at + 1:]
        for at in range(0, len(s) - 4, 2):
            for v in (b"\xff\xff\xff\xff", b"\0\0\0\0", b"\xff\xff\xff\x7f"):
                yield s[:at] + v + s[at + 4:]
    while True:
        s = bytearray(rnd.choice(seeds))
        for _ in range(rnd.randrange(2, 12)):
            s[rnd.randrange(0x14, len(s))] = rnd.choice([0, 1, 0x25, 0x5C, 0x3A, 0x2E, 0xFF, rnd.randrange(256)])
        yield bytes(s)


def test_18000_damaged_files_give_text_or_the_parsers_own_error():
    n = 0
    for data in damaged():
        try:
            t = read(data)
            assert isinstance(t, str) and t
        except lnk.LnkError as e:
            assert e.reason in ("unreadable", "windows_item")
        n += 1
        if n >= 20000:
            break


def test_the_reader_has_no_way_to_a_disk_or_a_network():
    with open(os.path.join(ROOT, "lnk.py"), encoding="utf-8") as f:
        t = ast.parse(f.read())
    mods = {a.name for n in ast.walk(t) if isinstance(n, ast.Import) for a in n.names} | {
        n.module for n in ast.walk(t) if isinstance(n, ast.ImportFrom)}
    assert mods == {"__future__", "re", "struct", "typing"}
    assert not {"open", "__import__", "eval", "exec"} & {n.id for n in ast.walk(t) if isinstance(n, ast.Name)}
