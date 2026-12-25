"""Third pytest root (plan CP124, Ph11a [PS12]): the events catalogue (2.3: docs/v2.3-log-events.md, CP307) has its
three machine-readable tables (review_logs.py and the JVM EventCatalogueTest parse the same file); what 2.3 has still to
write is in PENDING_PC here and in PENDING of EventCatalogueTest.kt, and goes before its phase is done."""
import ast
import glob
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CATALOGUE = os.path.join(ROOT, "docs", "v2.3-log-events.md")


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
    for before in ("v2.1-log-events.md", "v2.2-log-events.md"):                # nothing of 2.1 and 2.2 dropped
        old = open(os.path.join(ROOT, "docs", before), encoding="utf-8").read()
        assert {r[0] for r in table(old, "events")[1]} <= names, before
    intents = [r[1] for r in table(text, "outcomes")[1]]
    for i in ("tap id=send_here", "tap id=fs_*", "ctl.tx action=front"):
        assert i in intents, i


# 2.3 (Ph36, D§12): the new events, and where they are written.
EVENTS_23 = {"device": "both", "send.line": "phone", "peer.serve": "both", "recv": "both", "peer": "pc", "shortcut": "all",
             "delete": "phone", "guide": "phone", "drive": "pc", "book": "both", "preview": "phone", "perm": "phone"}

# PC events of 2.3 that no code writes yet (CP307): event, or "event field=value" for a part of it -> the phases that
# write it. The last of them takes the entry out; a single phase does so as soon as it writes it.
PENDING_PC = {
    "peer": "39, 40, 41",
    "shortcut": "42",
    "drive": "43",
    "drive event=portable": "60",
}


def pc_texts():
    """Every text constant of the PC program (an EVENT row starts with the event's name)."""
    out = []
    for path in sorted(glob.glob(os.path.join(ROOT, "pc", "*.py"))) + [os.path.join(ROOT, "pc", "launcher.pyw")]:
        with open(path, encoding="utf-8") as fh:
            tree = ast.parse(fh.read())
        out += [n.value for n in ast.walk(tree) if isinstance(n, ast.Constant) and isinstance(n.value, str)]
    return out


def written_by_pc(entry, texts):
    event, _, detail = entry.partition(" ")
    row = re.compile(r"^%s [a-z_]+=" % re.escape(event))
    return any(row.match(t) and detail in t for t in texts)


def kotlin_pending():
    path = os.path.join(ROOT, "android", "app", "src", "test", "java", "app", "ferry", "EventCatalogueTest.kt")
    body = open(path, encoding="utf-8").read().split("val PENDING: Map<String, String> = ", 1)[1]
    body = body[:body.index("\n        )")] if body.startswith("mapOf(\n") else ""
    return dict(re.findall(r'^\s*"([^"]+)" to "([^"]+)",', body, re.M))


def phases(owner):
    return [p.strip() for p in owner.split(",")]


def phase_done(phase, folder=os.path.join(ROOT, "docs", "build", "2.3")):
    path = os.path.join(folder, "ph%s.md" % phase)
    if not os.path.isfile(path):
        return False
    with open(path, encoding="utf-8") as fh:
        return fh.readline().strip().lower().startswith("status: done")


def test_all_23_events_catalogued():
    events = {r[0]: r for r in table(open(CATALOGUE, encoding="utf-8").read(), "events")[1]}
    assert {n: events[n][1] for n in EVENTS_23 if n in events} == EVENTS_23


def test_every_pc_event_is_written_or_pending():
    rows = table(open(CATALOGUE, encoding="utf-8").read(), "events")[1]
    texts = pc_texts()
    silent = [r[0] for r in rows if r[1] in ("pc", "all") and not written_by_pc(r[0], texts) and r[0] not in PENDING_PC]
    assert silent == [], "write them or put them into PENDING_PC with their phases"
    assert not written_by_pc("nothing", texts) and written_by_pc("tray action=quit", texts)


def test_pending_entries_name_catalogued_events_and_real_phases():
    rows = {r[0]: r for r in table(open(CATALOGUE, encoding="utf-8").read(), "events")[1]}
    plan = open(os.path.join(ROOT, "docs", "v2.3-04-code-plan.md"), encoding="utf-8").read()
    known = set(re.findall(r"^### Ph(\d+[a-z]?) ", plan, re.M))
    for pending, layouts in ((PENDING_PC, ("pc", "all")), (kotlin_pending(), ("phone", "tv", "both", "all"))):
        for entry, owner in pending.items():
            event, _, detail = entry.partition(" ")
            assert event in rows and rows[event][1] in layouts, entry
            assert set(phases(owner)) <= known, (entry, owner)
            if detail:
                field, value = detail.split("=")
                assert field in rows[event][2] and value in rows[event][2], entry


def test_a_single_phase_takes_its_pc_entry_out_when_it_writes_it():
    texts = pc_texts()
    assert [e for e, owner in PENDING_PC.items() if len(phases(owner)) == 1 and written_by_pc(e, texts)] == []


def test_a_finished_phase_leaves_nothing_pending():
    """CP307: "Status: done" in docs/build/2.3/ph<nn>.md while an entry whose last phase it is remains = a failure."""
    left = [(e, o) for p in (PENDING_PC, kotlin_pending()) for e, o in p.items() if phase_done(phases(o)[-1])]
    assert left == []


def test_phase_done_reads_the_first_line(tmp_path):
    for text, want in (("Status: done\n", True), ("Status: open\n\nStatus: done\n", False), ("# Ph\n", False)):
        (tmp_path / "ph99.md").write_text(text, encoding="utf-8")
        assert phase_done("99", str(tmp_path)) is want
    assert phase_done("98", str(tmp_path)) is False
