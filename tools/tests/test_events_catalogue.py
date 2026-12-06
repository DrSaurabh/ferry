"""Third pytest root (plan CP124, Ph11a [PS12]): the events catalogue (2.2: docs/v2.2-log-events.md, CP213) has its
three machine-readable tables (review_logs.py and the JVM EventCatalogueTest parse the same file)."""
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CATALOGUE = os.path.join(ROOT, "docs", "v2.2-log-events.md")


def table(text, part):
    m = re.search(r"<!-- %s:start -->(.*?)<!-- %s:end -->" % (part, part), text, re.S)
    assert m, part
    rows = [r.strip() for r in m.group(1).strip().splitlines() if r.strip().startswith("|")]
    head = [c.strip() for c in rows[0].strip("|").split("|")]
    body = [re.split(r"(?<!\\)\|", r.strip()[1:-1]) for r in rows[2:]]
    return head, [[c.strip() for c in r] for r in body]


def test_catalogue_tables_parse():
    text = open(CATALOGUE, encoding="utf-8").read()
    head, events = table(text, "events")
    assert head == ["event", "layouts", "fields", "level"]
    names = [r[0] for r in events]
    assert len(names) == len(set(names)) and all(re.match(r"^[a-z][a-z0-9_.]*$", n) for n in names)
    assert all(r[1] in ("phone", "tv", "both", "pc", "all") and r[3] in ("N", "D") and len(r) == 4 for r in events)
    head, outcomes = table(text, "outcomes")
    assert head == ["id", "intent", "outcome", "within_s", "key"]
    assert [r[0] for r in outcomes] == ["O%d" % i for i in range(1, len(outcomes) + 1)]
    assert all(len(r) == 5 for r in outcomes)
    head, signals = table(text, "signals")
    assert head == ["rule", "L6 text", "parameters"]
    assert [r[0] for r in signals] == ["G%d" % i for i in range(1, 18)]


# 2.2 plan §2.1 (CP213): every 2.2 event of design §11 + M241 is catalogued up front.
EVENTS_22 = ["tab", "select.mode", "pick", "preview", "dest", "fs.list", "fs.open", "fs.search", "fs.save", "fs.mkdir",
             "verify", "refused", "slider", "speed", "loop", "frame", "front", "standby", "card.ok", "not_found", "book",
             "update", "update.apk", "setup.server", "tray", "window", "pc.setup", "migrate", "net.ifaces", "net.hint",
             "instance", "runkey", "update.start_check", "remote_needed", "thumb", "share.resolve", "key", "dialog"]


def test_all_22_events_catalogued():
    text = open(CATALOGUE, encoding="utf-8").read()
    names = {r[0] for r in table(text, "events")[1]}
    assert not set(EVENTS_22) - names, set(EVENTS_22) - names
    old = open(os.path.join(ROOT, "docs", "v2.1-log-events.md"), encoding="utf-8").read()
    assert {r[0] for r in table(old, "events")[1]} <= names                    # nothing of 2.1 dropped
    intents = [r[1] for r in table(text, "outcomes")[1]]
    for i in ("tap id=send_here", "tap id=fs_*", "ctl.tx action=front"):
        assert i in intents, i
