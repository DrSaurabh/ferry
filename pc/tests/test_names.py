"""2.3 Ph38 (design 1.1, B431): names.clean_name against the shared vectors testdata/v2.3/names.json."""
import json
import os

import pytest

import names
from helpers import ROOT

with open(os.path.join(ROOT, "..", "testdata", "v2.3", "names.json"), encoding="utf-8") as _f:
    VECTORS = json.load(_f)


@pytest.mark.parametrize("case", VECTORS["cases"], ids=[c["what"] for c in VECTORS["cases"]])
def test_vectors(case):
    got = names.clean_name(case["raw"])
    assert got == case["clean"]
    assert names.clean_name(got) == got and len(got.encode("utf-16-le")) // 2 <= VECTORS["max"] == names.NAME_MAX


@pytest.mark.parametrize("raw", [5, True, ["x"], {"a": 1}, b"x"])
def test_anything_else_is_the_default(raw):
    assert names.clean_name(raw) == ""


def test_default_name(monkeypatch):
    monkeypatch.setattr(names, "computer_name", lambda: "Study-PC.home.lan")
    assert names.default_name() == "Study-PC"
    monkeypatch.setattr(names, "computer_name", lambda: "")
    assert names.default_name() == "PC"
