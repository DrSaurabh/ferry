"""2.3 Ph36: docs/build/2.3/rule0.md (VISION rule 0, D§14): every clause has its tests, and a finished phase has put a run
id into each of its lines."""
import os
import re

from test_events_catalogue import ROOT, phase_done

TABLE = os.path.join(ROOT, "docs", "build", "2.3", "rule0.md")
CLAUSES = 13                        # rows of the design's table


def rows():
    with open(TABLE, encoding="utf-8") as fh:
        body = [ln.strip() for ln in fh if ln.startswith("| ")]
    return [[c.strip() for c in ln.strip("|").split("|")] for ln in body[1:]]


def test_every_clause_has_a_test_and_a_phase():
    plan = open(os.path.join(ROOT, "docs", "v2.3-04-code-plan.md"), encoding="utf-8").read()
    known = set(re.findall(r"^### Ph(\d+[a-z]?) ", plan, re.M))
    table = rows()
    assert {int(r[0].split(" ", 1)[0]) for r in table} == set(range(1, CLAUSES + 1))
    for r in table:
        assert len(r) == 5 and r[1] and r[2] and r[3] in known, r


def test_a_finished_phase_has_run_ids_in_all_its_lines():
    assert [r[2] for r in rows() if phase_done(r[3]) and not re.search(r"\d{8,}", r[4])] == []
