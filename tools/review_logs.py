#!/usr/bin/env python3
"""Ferry log review (2.1, 2.2 and 2.3 logs; requirement L6, design §7.4 + M18, plan CP124). Python stdlib only.

    python tools/review_logs.py LOGS [LOGS ...] [--catalogue docs/v2.3-log-events.md] [--context 30] [--out FILE]

LOGS = the zip made in the Ferry window (Logs > Zip logs to send for help; 2.1: the Z key; ``ferry-logs-*.zip``), a PC ``logs`` folder, any folder above them (CI keeps
one per PC), or single files. Read:

- ``app-log*.txt`` inside a ``<device name> (<id>)`` folder: a phone's / TV's shipped event log (plan §2.2). The same
  device may appear under several PCs (each PC holds the lines shipped to it): lines are merged and de-duplicated
  by ``#seq``.
- ``ferry-app-log*.txt``: a device's own log file (Settings › Share diagnostics log); the device is the file's folder.
- ``ferry-log*.txt``: a PC's request log (tab separated; readable ``saved …`` / ``batch …`` lines are EVENT rows).

Each device's lines are moved onto the PC's clock with its ``clock peer=pc offset_ms=`` lines (M18), all lines are
merged by time and the report lists: a per-day summary (sends, files, GB, speed, casts, controller use, backgrounding
during a send/cast — H98), the distress signals **G1–G17** with ±30 s of context (rules and the intent → outcome
table are read from ``docs/v2.3-log-events.md`` (2.3, CP307), never copied here), and "Facts to check" (PO8).
"""
import argparse
import io
import os
import re
import sys
import zipfile
from collections import Counter, OrderedDict, defaultdict
from datetime import datetime, timedelta

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_CATALOGUE = os.path.join(ROOT, "docs", "v2.3-log-events.md")   # 2.3 (CP307)

TIME_FMT = "%Y-%m-%d %H:%M:%S.%f"
DEVICE_LINE = re.compile(
    r"^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) #(\d+|-) s=([0-9a-f]+|-+) ([a-z][a-z0-9_.]*)(?: (.*))?$")
EXIT_NOT_KILLED = {"user", "user_stopped", "self", "unknown", ""}   # G6: everything else is a kill / crash
# G12 (A7, CO1): failures the user saw or that were recorded, listed by name.
ITEM_OK = {"saved", "saved_renamed", "already_on_pc", "cancelled", "not_sent_handed_over", "not_sent_cancelled"}
EXIT_FAILED = {"crash", "crash_native", "anr", "low_memory", "init_failure"}
# G2 (A7, CO15): remote buttons that are pressed several times on purpose.
# 2.3 Ph61: so are the guide's Next and the +10 s of the music player.
REPEATABLE_TAP = re.compile(r"^(controller\.(volume_|back10|fwd10|next|prev|zoom_|page_|pan_|seek)"
                            r"|music\.(back10|fwd10|seek)|guide\.(start|next|prev)"
                            r"|(pc\.file|fs_folder|chooser\.folder|tv_explorer\.item)$)")   # one id for every row: ticking, going down
# G3 (A7, CO15): a quick look that comes back on purpose (long-press preview → Back).
LOOK_SCREENS = {"preview", "reader", "music", "tv_doc", "tv_book", "tv_viewer"}      # 2.3 Ph61: a file opened and left again
# G4 (2.3 Ph61): sheets people open on purpose, again and again; opening one twice says nothing.
MENU_DIALOGS = {"send_to", "look_inside", "pc_file", "albums", "folder_chooser", "tv_menu", "tv_send", "wrong",
                "delete_check", "delete_confirm"}                         # these two come with every delete
# G5 (2.2 M233): Back in selection mode clears the picks; "Undo" is offered for 5 s (+1 s for the log clock).
UNDO_WINDOW_S = 6
CONTEXT_MAX_LINES = 40


# ---------------------------------------------------------------- parsing

def parse_fields(rest):
    """``key=value key="two words"`` → OrderedDict (plan §2.2 quoting: ``\\"``, ``\\\\``, ``\\n``)."""
    out = OrderedDict()
    i, n = 0, len(rest or "")
    s = rest or ""
    while i < n:
        while i < n and s[i] == " ":
            i += 1
        if i >= n:
            break
        j = s.find("=", i)
        sp = s.find(" ", i)
        if j < 0 or (0 <= sp < j):          # a bare word (no value)
            end = n if sp < 0 else sp
            out[s[i:end]] = ""
            i = end
            continue
        key = s[i:j]
        i = j + 1
        if i < n and s[i] == '"':
            i += 1
            buf = []
            while i < n and s[i] != '"':
                if s[i] == "\\" and i + 1 < n:
                    nxt = s[i + 1]
                    buf.append({"n": "\n", '"': '"', "\\": "\\"}.get(nxt, nxt))
                    i += 2
                else:
                    buf.append(s[i])
                    i += 1
            i += 1
            out[key] = "".join(buf)
        else:
            end = s.find(" ", i)
            end = n if end < 0 else end
            out[key] = s[i:end]
            i = end
    return out


def parse_time(text):
    try:
        return datetime.strptime(text, TIME_FMT)
    except ValueError:
        return None


class Line(object):
    """One log line: device event (``kind`` phone/tv) or PC row (``kind`` pc)."""
    __slots__ = ("t", "dev_t", "device", "kind", "seq", "session", "event", "f", "raw", "order")

    def __init__(self, t, device, kind, event, f, raw, seq=None, session=None):
        self.t = t              # on the PC's clock (after the shift)
        self.dev_t = t          # as written
        self.device = device
        self.kind = kind
        self.seq = seq
        self.session = session
        self.event = event
        self.f = f
        self.raw = raw
        self.order = 0

    def has(self, key, value=None):
        if key not in self.f:
            return False
        return value is None or self.f[key] == value

    def show(self):
        return "%s  %-22s %s" % (self.t.strftime("%Y-%m-%d %H:%M:%S.%f")[:-3], self.device[:22], self.text())

    def text(self):
        if self.kind == "pc":
            return self.raw
        return " ".join([self.event] + ["%s=%s" % (k, quote(v)) for k, v in self.f.items()])


def quote(v):
    if v == "" or any(c in v for c in ' "='):
        return '"' + v.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n") + '"'
    return v


def parse_device_text(device, text):
    lines = []
    for raw in text.splitlines():
        m = DEVICE_LINE.match(raw.strip("\r"))
        if not m:
            continue
        t = parse_time(m.group(1))
        if t is None:
            continue
        seq = int(m.group(2)) if m.group(2) != "-" else None
        session = m.group(3) if not m.group(3).startswith("-") else None
        lines.append(Line(t, device, "phone", m.group(4), parse_fields(m.group(5)), raw, seq, session))
    return lines


def parse_pc_text(pc, text):
    """2.0 ``RequestLog`` rows: time, ip, device, method, path, range, status, bytes, ms, outcome, error."""
    lines = []
    for raw in text.splitlines():
        cols = raw.rstrip("\r").split("\t")
        if len(cols) < 10:
            continue
        t = parse_time(cols[0])
        if t is None:
            continue
        ip, dev, method, path, status, outcome = cols[1], cols[2], cols[3], cols[4], cols[6], cols[9]
        f = OrderedDict([("ip", ip), ("device", dev), ("method", method), ("path", path), ("status", status),
                         ("outcome", outcome), ("bytes", cols[7]), ("ms", cols[8])])
        if method == "EVENT":
            ev, shown = "pc.event", outcome
        elif path.startswith("/api/v1/logs"):
            ev, shown = "pc.logs", "%s %s %s %s" % (method, path, status, outcome)
        else:
            ev, shown = "pc.request", "%s %s %s %s · %s" % (method, path, status, outcome, dev)
        ln = Line(t, "PC " + pc, "pc", ev, f, shown)
        lines.append(ln)
    return lines


# ---------------------------------------------------------------- inputs

def _device_name_for(path_parts, base):
    """Folder of an ``app-log*.txt`` = the device; ``ferry-app-log*.txt`` → its folder (or ``device``)."""
    if len(path_parts) >= 2:
        return path_parts[-2]
    return "device"


def _pc_name_for(path_parts):
    """The PC a ``ferry-log*.txt`` (or ``launcher.log``) belongs to: the nearest folder that is not ``logs``/``data``.
    2.2 (Ph26b, CP235): an installed PC keeps its logs in ``…\\Ferry\\data\\logs`` and ``…\\Ferry\\data\\launcher.log``
    (``%LOCALAPPDATA%\\Ferry``): that ``Ferry`` is the program's folder, not the PC's name, so such a PC is "PC"."""
    parts = path_parts[:-1]
    for i in range(len(parts) - 1, -1, -1):
        p = parts[i]
        if p in ("logs", "data", "", "."):
            continue
        if p.lower() == "ferry" and i + 1 < len(parts) and parts[i + 1] == "data":
            return "PC"
        return p
    return "PC"


def classify(rel_parts):
    base = rel_parts[-1].lower()
    if base == "launcher.log":                    # 2.2 (M247(5)): data\launcher.log, PC EVENT rows
        return "pc"
    if not base.endswith(".txt"):
        return None
    if base.startswith("app-log") or base.startswith("ferry-app-log"):
        return "device"
    if base.startswith("ferry-log"):
        return "pc"
    return None


def _rot_key(name):
    """Older rotated files first (``app-log.1.txt`` before ``app-log.txt``)."""
    m = re.search(r"\.(\d+)\.txt$", name)
    return (-(int(m.group(1))) if m else 0, name)


def read_inputs(paths):
    """→ (device texts {device: [text…]}, pc texts {pc: [text…]}). Zips are read in memory."""
    devices, pcs = defaultdict(list), defaultdict(list)

    def take(parts, data):
        kind = classify(parts)
        if kind is None:
            return
        text = data.decode("utf-8", "replace")
        if kind == "device":
            devices[_device_name_for(parts, parts[-1])].append((_rot_key(parts[-1]), text))
        else:
            pcs[_pc_name_for(parts)].append((_rot_key(parts[-1]), text))

    for p in paths:
        if os.path.isdir(p):
            top = [x for x in os.path.abspath(p).split(os.sep) if x]   # CI: …/<PC>/data/logs → PC name <PC>
            # A7 (CS7): a zip made with Z is a copy of the loose files next to it: read it only when there are none.
            loose = any(classify([fn]) for _dp, _dn, fns in os.walk(p) for fn in fns)
            for dirpath, dirnames, filenames in os.walk(p):
                dirnames.sort()
                for fn in sorted(filenames):
                    full = os.path.join(dirpath, fn)
                    rel = os.path.relpath(full, p).split(os.sep)
                    if fn.lower().endswith(".zip"):
                        if not loose:
                            read_zip(full, take)
                        continue
                    with open(full, "rb") as fh:
                        take(top + rel, fh.read())
        elif p.lower().endswith(".zip"):
            read_zip(p, take)
        elif os.path.isfile(p):
            ab = os.path.abspath(p).split(os.sep)
            with open(p, "rb") as fh:
                take(ab[-3:], fh.read())
        else:
            raise SystemExit("review_logs.py: no such file or folder: %s" % p)
    return devices, pcs


def read_zip(path, take):
    with zipfile.ZipFile(path) as zf:
        for info in sorted(zf.infolist(), key=lambda i: i.filename):
            if info.is_dir():
                continue
            parts = [os.path.splitext(os.path.basename(path))[0]] + info.filename.replace("\\", "/").split("/")
            take(parts, zf.read(info))


# ---------------------------------------------------------------- catalogue

def _table(md, name):
    m = re.search(r"<!--\s*%s:start\s*-->(.*?)<!--\s*%s:end\s*-->" % (name, name), md, re.S)
    if not m:
        raise ValueError("catalogue: no %s table" % name)
    rows = []
    for raw in m.group(1).strip().splitlines():
        raw = raw.strip()
        if not raw.startswith("|"):
            continue
        cells = [c.strip().replace("\\|", "|") for c in re.split(r"(?<!\\)\|", raw.strip("|"))]
        if all(set(c) <= set("-: ") for c in cells):
            continue
        rows.append(cells)
    return rows[0], rows[1:]


class Spec(object):
    """``event [field=value | field]… [(TV)|(PC)]`` (catalogue part 2 syntax)."""

    def __init__(self, text):
        text = text.strip()
        self.kind = None
        m = re.search(r"\((TV|PC)\)", text)
        if m:
            self.kind = m.group(1).lower()
            text = (text[:m.start()] + " " + text[m.end():]).strip()
        toks = text.split()
        self.event = toks[0]
        self.fields = []
        for tok in toks[1:]:
            if "=" in tok:
                k, v = tok.split("=", 1)
                self.fields.append((k, v))
            else:
                self.fields.append((tok, None))
        self.text = text

    def matches(self, ln):
        if not _like(ln.event, self.event):
            return False
        return all(ln.has(k) if v is None else (k in ln.f and _like(ln.f[k], v)) for k, v in self.fields)


def _like(value, pattern):
    """Exact, or by prefix when the pattern ends in ``*`` (2.2 catalogue: ``tap id=fs_*``, ``fs.*``)."""
    if pattern.endswith("*"):
        return value.startswith(pattern[:-1])
    return value == pattern


class Outcome(object):
    def __init__(self, cells):
        self.id, intent, outcome, within, key = cells[:5]
        self.intent = Spec(intent)
        self.outcomes = [Spec(o) for o in outcome.split("|")]
        self.within = None if within.strip() in ("-", "") else float(within)
        self.key = None if key.strip() in ("-", "") else key.strip()
        self.text = "%s → %s" % (intent, outcome)


class Catalogue(object):
    def __init__(self, path):
        with open(path, encoding="utf-8") as fh:
            md = fh.read()
        hdr, rows = _table(md, "events")
        if hdr[:4] != ["event", "layouts", "fields", "level"]:
            raise ValueError("catalogue: events header %r" % hdr)
        self.events = {r[0]: r for r in rows}
        hdr, rows = _table(md, "outcomes")
        if hdr[:5] != ["id", "intent", "outcome", "within_s", "key"]:
            raise ValueError("catalogue: outcomes header %r" % hdr)
        self.outcomes = [Outcome(r) for r in rows]
        hdr, rows = _table(md, "signals")
        self.signals = OrderedDict((r[0], r[1]) for r in rows)
        need = ["G%d" % i for i in range(1, 13)]
        missing = [g for g in need if g not in self.signals]
        if missing:
            raise ValueError("catalogue: signals table lacks %s" % missing)
        # G9 = the outcome rows whose intent is a controller command (O3, O4); the rest are G1.
        self.g9_ids = {o.id for o in self.outcomes if o.intent.event == "ctl.tx"}
        # Ph30 (CP235, M241): a book open without its `book event=open result=` answer is G15 (O14).
        self.g15_ids = {o.id for o in self.outcomes if "book_open" in o.text}


# ---------------------------------------------------------------- the model

class Device(object):
    def __init__(self, name, lines):
        self.name = name
        self.lines = lines
        self.kind = self._kind()
        for ln in lines:
            ln.kind = self.kind

    def _kind(self):
        for ln in self.lines:
            if ln.event == "app.start" and ln.f.get("layout") in ("tv", "phone"):
                return ln.f["layout"]
        evs = {ln.event for ln in self.lines}
        if not any(e.startswith("send.") for e in evs) and ({"caps", "key", "ctl.rx"} & evs):
            return "tv"
        return "phone"


def build_devices(device_texts):
    devices = []
    for name in sorted(device_texts):
        lines, seen = [], set()
        for _, text in sorted(device_texts[name], key=lambda x: x[0]):
            for ln in parse_device_text(name, text):
                if ln.seq is not None:
                    if ln.seq in seen:
                        continue
                    seen.add(ln.seq)
                lines.append(ln)
        lines.sort(key=lambda l: (l.dev_t, l.seq if l.seq is not None else -1))
        shift_clock(lines)
        devices.append(Device(name, lines))
    return devices


def shift_clock(lines):
    """M18: ``clock peer=pc offset_ms=O`` means PC time = device time + O. Each line takes the offset in force at
    that time; lines before the first clock line take the first offset."""
    offsets = [(ln.dev_t, int(ln.f["offset_ms"])) for ln in lines
               if ln.event == "clock" and ln.f.get("peer") == "pc" and re.match(r"^-?\d+$", ln.f.get("offset_ms", ""))]
    if not offsets:
        return
    i, cur = 0, offsets[0][1]
    for ln in lines:
        while i < len(offsets) and offsets[i][0] <= ln.dev_t:
            cur = offsets[i][1]
            i += 1
        ln.t = ln.dev_t + timedelta(milliseconds=cur)


def merge(devices, pc_lines):
    allv = [ln for d in devices for ln in d.lines] + pc_lines
    for i, ln in enumerate(allv):
        ln.order = i
    allv.sort(key=lambda l: (l.t, l.order))
    return allv


# ---------------------------------------------------------------- signals

class Signal(object):
    def __init__(self, rule, ln, what, extra=None):
        self.rule = rule
        self.line = ln
        self.what = what
        self.extra = extra


def sessions(dev):
    """[(session id, [lines])] in order; a new ``app.start`` or ``s=`` starts one."""
    out = []
    for ln in dev.lines:
        if ln.event == "gap":
            continue
        if not out or (ln.session and ln.session != out[-1][0]) or (ln.event == "app.start" and out[-1][1]):
            out.append((ln.session, []))
        out[-1][1].append(ln)
    return out


def open_tasks(lines):
    """Sends / plays still open at the end of these lines: {"send": {batch}, "play": bool}."""
    sends, playing = set(), False
    for ln in lines:
        if ln.event == "send.start" or ln.event == "send.resume":
            sends.add(ln.f.get("batch"))
        elif ln.event in ("send.done", "send.cancel", "send.queued"):
            sends.discard(ln.f.get("batch"))
        elif ln.event == "play":
            ev = ln.f.get("event")
            if ev in ("start", "first_frame"):
                playing = True
            elif ev in ("stop", "end", "error", "back"):
                playing = False
    return sends, playing


# 2.3 RF3 (LR9): two device clocks never agree exactly. The id proves which receipt answers which command, so a
# command the TV answered (the phone's own `ctl.ack`, not `failed`) finds its receipt within this many seconds, either way.
CROSS_CLOCK_S = 120


def _answered(dev, ln, key, kv):
    """The sending device's own log says the command was answered: a ``ctl.ack`` with this id that isn't ``failed``.
    Ids are the log's line numbers, which can start again: only acks within CROSS_CLOCK_S after the command count."""
    end = ln.t + timedelta(seconds=CROSS_CLOCK_S)
    return any(x.event == "ctl.ack" and x.f.get(key) == kv and x.f.get("result") != "failed" and ln.t <= x.t <= end
               for x in dev.lines)


def rule_outcomes(cat, devices, last_t):
    """G1 / G9: every intent of catalogue part 2 needs one of its outcomes within the time limit."""
    sigs, notes = [], []
    tv_present = any(d.kind == "tv" for d in devices)
    for o in cat.outcomes:
        needs_tv = any(s.kind == "tv" for s in o.outcomes)
        if needs_tv and not tv_present:
            uses = sum(1 for d in devices for ln in d.lines if o.intent.matches(ln))
            if uses:
                notes.append("%s (%s): not judged — no TV log in the input (%d intents)" % (o.id, o.text, uses))
            continue
        for d in devices:
            starts = [i for i, ln in enumerate(d.lines) if ln.event == "app.start"]
            for i, ln in enumerate(d.lines):
                if not o.intent.matches(ln):
                    continue
                if o.id == "O8" and ln.f.get("name") in ("delete_check", "delete_looking"):
                    continue               # Ph52: these last as long as the PC needs and end by themselves; O19 judges them
                kv = ln.f.get(o.key) if o.key else None
                if o.within is not None:
                    end = ln.t + timedelta(seconds=o.within)
                    if end > last_t:
                        continue           # the log ends before the time limit: can't judge
                else:
                    nxt = [j for j in starts if j > i]
                    if not nxt:
                        continue           # still open at the end of the log (listed in the summary)
                    end = d.lines[nxt[0]].t
                # RF3: only G9's receipt row (O4: `ctl.tx` → `ctl.rx(TV)`, key id) gets the wide window.
                wide = o.id in cat.g9_ids and needs_tv and kv is not None and _answered(d, ln, o.key, kv)
                cross = timedelta(seconds=CROSS_CLOCK_S)
                found = False
                for s in o.outcomes:
                    if s.kind == "tv":
                        pool = [(x, dd is not d) for dd in devices if dd.kind == "tv" or dd is d for x in dd.lines]
                    else:
                        pool = [(x, False) for x in d.lines]
                    for x, other in pool:
                        if x is ln:
                            continue
                        if wide and other:
                            if abs(x.t - ln.t) > cross or x.f.get("action") != ln.f.get("action"):
                                continue
                        elif x.t < ln.t or x.t > end:
                            continue
                        if s.matches(x) and (o.key is None or x.f.get(o.key) == kv):
                            found = True
                            break
                    if found:
                        break
                if not found:
                    rule = "G9" if o.id in cat.g9_ids else "G15" if o.id in cat.g15_ids else "G1"
                    lim = ("within %g s" % o.within) if o.within is not None else "before the next app start"
                    if wide:
                        lim = "with this id and action within %d s" % CROSS_CLOCK_S
                    sigs.append(Signal(rule, ln, "%s: %s — no %s %s" % (o.id, ln.text(), " | ".join(
                        s.text + (" (TV)" if s.kind == "tv" else "") for s in o.outcomes), lim)))
    return sigs, notes


def rule_device(dev, params):
    sigs = []
    L = dev.lines
    # G2: same tap id ≥ 3× within 5 s (one signal per burst).
    taps = defaultdict(list)
    for ln in L:
        if ln.event == "tap" and not REPEATABLE_TAP.match(ln.f.get("id") or ""):
            taps[ln.f.get("id")].append(ln)
    for tid, ts in taps.items():
        i = 0
        while i + 2 < len(ts):
            if (ts[i + 2].t - ts[i].t).total_seconds() <= 5:
                j = i + 2
                while j + 1 < len(ts) and (ts[j + 1].t - ts[i].t).total_seconds() <= 5:
                    j += 1
                sigs.append(Signal("G2", ts[i], "tap id=%s %d× in %.1f s" % (tid, j - i + 1, (ts[j].t - ts[i].t).total_seconds())))
                i = j + 1
            else:
                i += 1
    # G3: screen A → B → A within 10 s.
    scr = [ln for ln in L if ln.event == "screen"]
    for a, b, c in zip(scr, scr[1:], scr[2:]):
        na, nb, nc = a.f.get("name"), b.f.get("name"), c.f.get("name")
        if na == nc and na != nb and nb not in LOOK_SCREENS and (c.t - a.t).total_seconds() <= 10:
            sigs.append(Signal("G3", a, "screen %s → %s → %s in %.1f s" % (na, nb, nc, (c.t - a.t).total_seconds())))
    # G4: the same dialog / error twice in a row (among dialogs and errors shown).
    prev = None
    for ln in L:
        if ln.event == "dialog" and ln.has("shown"):
            cur = ("dialog", ln.f.get("name"))
        elif ln.event == "err.shown":
            cur = ("error", ln.f.get("text"))
        elif ln.event == "app.start":
            prev = None
            continue
        else:
            continue
        if cur == prev and not (cur[0] == "dialog" and cur[1] in MENU_DIALOGS):
            sigs.append(Signal("G4", ln, "%s %r shown twice in a row" % cur))
        prev = cur
    # G5: Back that discarded picks.  G10: permission refused.  G11: every marker.
    for ln in L:
        if ln.event == "back" and ln.f.get("result") == "discarded_picks":
            sigs.append(Signal("G5", ln, "Back discarded picks on %s" % ln.f.get("screen")))
        # 2.2 (Ph24a, M233): Back in selection mode clears the picks with a 5 s Undo; G5 when no Undo followed.
        if ln.event == "pick" and ln.f.get("op") == "clear" and ln.f.get("src") == "back":
            undone = any(o.event == "pick" and o.f.get("op") == "undo" and 0 <= (o.t - ln.t).total_seconds() <= UNDO_WINDOW_S
                         for o in L if o.t >= ln.t)
            if not undone:
                sigs.append(Signal("G5", ln, "Back cleared %s picks (no Undo)" % (ln.f.get("n") or "the")))
        if ln.event == "perm" and ln.f.get("result") == "denied":
            sigs.append(Signal("G10", ln, "permission %s refused" % ln.f.get("name")))
        if ln.event == "wrong":
            note = ln.f.get("note") or ""
            sigs.append(Signal("G11", ln, "Feedback on %s%s" % (ln.f.get("screen"), (" — “%s”" % note) if note else "")))
    # G12 (A7, CO1): failed files, TV play errors, errors shown (once per text and session), crashes.
    seen_err = set()
    sess = None
    for ln in L:
        if ln.event == "app.start":
            sess = ln.session
            if ln.f.get("exit") in EXIT_FAILED:
                sigs.append(Signal("G12", ln, "app ended with exit=%s last time" % ln.f.get("exit")))
        elif ln.event == "send.item" and (ln.f.get("result") or "") not in ITEM_OK:
            sigs.append(Signal("G12", ln, "file %s: %s" % (ln.f.get("name"), ln.f.get("result"))))
        elif ln.event == "play" and ln.f.get("event") == "error":
            sigs.append(Signal("G12", ln, "video error %s%s" % (ln.f.get("error"), (" (%s)" % ln.f.get("name")) if ln.f.get("name") else "")))
        elif ln.event == "err.shown" and (sess, ln.f.get("text")) not in seen_err:
            seen_err.add((sess, ln.f.get("text")))
            sigs.append(Signal("G12", ln, "error shown on %s: %s" % (ln.f.get("screen"), ln.f.get("text"))))
        elif ln.event == "app.crash":
            sigs.append(Signal("G12", ln, "crash %s: %s" % (ln.f.get("ex"), ln.f.get("msg"))))
    # G6: killed mid-task.
    ss = sessions(dev)
    for (sid, prev_lines), (_, lines) in zip(ss, ss[1:]):
        start = lines[0]
        if start.event != "app.start":
            continue
        sends, playing = open_tasks(prev_lines)
        if not sends and not playing:
            continue
        task = ", ".join(["send %s" % b for b in sorted(x for x in sends if x)] + (["playing"] if playing else []))
        exit_ = start.f.get("exit")
        if exit_ is None or exit_ == "":
            if prev_lines and prev_lines[-1].event == "app.stop":
                continue
            sigs.append(Signal("G6", start, "app restarted while %s was open (no exit reason on this Android; no app.stop)" % task))
        elif exit_ not in EXIT_NOT_KILLED:
            sigs.append(Signal("G6", start, "app killed (exit=%s) while %s was open" % (exit_, task)))
    # G7: video stopped < 10 s after the first frame.
    ff = None
    for ln in L:
        if ln.event == "play":
            ev = ln.f.get("event")
            if ev == "first_frame":
                ff = ln
            elif ev in ("stop", "back") and ff is not None:
                secs = (ln.t - ff.t).total_seconds()
                if secs < 10:
                    sigs.append(Signal("G7", ln, "video stopped %.1f s after its first frame" % secs))
                ff = None
            elif ev in ("end", "error"):
                ff = None
        elif ln.event == "app.start":
            ff = None
    # G8: send.wait lasting > 30 s (until the batch moves on, or the device's last line).
    for i, ln in enumerate(L):
        if ln.event != "send.wait":
            continue
        b = ln.f.get("batch")
        end = None
        for x in L[i + 1:]:
            if x.event.startswith("send.") and x.event != "send.wait" and x.f.get("batch") == b:
                end = x
                break
            if x.event == "app.start":
                end = x
                break
        until = end.t if end is not None else L[-1].t
        secs = (until - ln.t).total_seconds()
        if secs > 30:
            sigs.append(Signal("G8", ln, "send %s waited %s%s" % (b, dur(secs), "" if end is not None else " (still waiting at the end of the log)")))
    sigs.extend(stuck_in_line(L))
    return sigs


LINE_MIN_S = 60


def stuck_in_line(lines):
    """G8 (2.3 Ph61): a send for another device stood in line (``send.line event=wait``) for more than a minute after
    the last send that was under way had ended: nobody started it. Which run a line means isn't in the log, so every
    ``start`` / ``to_queue``, a Cancel and a restart end the waiting."""
    sigs, wait, since, open_, last = [], None, None, set(), None

    def judge(now):
        if wait is not None and since is not None and (now - since).total_seconds() > LINE_MIN_S:
            sigs.append(Signal("G8", wait, "a send to a %s stood in line for %s although nothing else was being sent"
                               % (wait.f.get("type") or "device", dur((now - since).total_seconds()))))

    for ln in lines:
        ev, what = ln.event, ln.f.get("event")
        if ev == "app.start" or (ev == "send.line" and what != "wait") or (
                ev == "tap" and (ln.f.get("id") or "") in ("transfer.next_cancel", "transfer.cancel", "send.waiting_cancel")):
            judge(ln.t)
            wait = since = None
            if ev == "app.start":
                open_ = set()
        elif ev == "send.line":
            if wait is None:
                wait, since = ln, (None if open_ else ln.t)
        elif ev in ("send.start", "send.resume"):
            judge(ln.t)
            open_.add(ln.f.get("batch"))
            since = None
        elif ev in ("send.done", "send.cancel", "send.queued"):
            open_.discard(ln.f.get("batch"))
            if wait is not None and since is None and not open_:
                since = ln.t
        last = ln
    if last is not None:
        judge(last.t)
    return sigs


G14_COUNT = 20               # 2.2 (design §11): > 20 refusals per hour from home-network peers
G14_WINDOW_S = 3600


def rule_pc_22(pc_lines):
    """2.2 PC event rows (Ph21a): G13 ``verify dir=up result=mismatch`` twice for one file name; G14 more than 20
    ``refused`` lines in an hour from home-network peers (every reason except ``not_home_network`` - those peers
    are by definition not on the home network). Phone/TV ``verify``/``refused`` lines join in Ph21b/Ph21c."""
    sigs, mism, refused, fired = [], Counter(), defaultdict(list), set()
    for ln in pc_lines:
        if ln.event != "pc.event":
            continue
        word, _, rest = ln.raw.partition(" ")
        if word == "verify":
            f = parse_fields(rest.split(" · ")[0])
            if f.get("result") == "mismatch":
                key = (ln.device, f.get("dir"), f.get("name"))
                mism[key] += 1
                if mism[key] == 2:
                    sigs.append(Signal("G13", ln, "file %s arrived damaged twice (%s)" % (f.get("name"), ln.device)))
        elif word == "refused":
            f = parse_fields(rest)
            if f.get("reason") in (None, "not_home_network"):
                continue
            n = 1 + int(f["count"]) if (f.get("count") or "").isdigit() else 1
            peer = f.get("peer") or "?"
            q = refused[peer]
            q.append((ln.t, n))
            while q and (ln.t - q[0][0]).total_seconds() > G14_WINDOW_S:
                q.pop(0)
            if sum(c for _, c in q) > G14_COUNT and peer not in fired:
                fired.add(peer)
                sigs.append(Signal("G14", ln, "more than %d refused requests in an hour from %s (last: %s)"
                                   % (G14_COUNT, peer, f.get("reason"))))
        elif word == "peer":                      # 2.3 Ph39 (D§12): this PC sent to or fetched from another device
            f = parse_fields(rest)
            if f.get("result") == "failed":
                sigs.append(Signal("G12", ln, "PC program: %s a %s didn't work for every file (%s)" % (
                    "sending to" if f.get("event") == "send" else "saving from", f.get("type") or "device", f.get("reason") or "?")))
        elif word == "drive":                     # 2.3 Ph43 (D§12): Ferry onto a pen drive
            f = parse_fields(rest)
            if f.get("result") == "failed":
                what = "start from" if f.get("event") == "portable" else "be put on"      # 2.3 Ph60: run from the drive
                sigs.append(Signal("G12", ln, "PC program: Ferry couldn't %s a pen drive (%s)" % (what, f.get("reason") or "?")))
    return sigs


def sender(ln):
    """`recv from=`: phone, tv, pc or unknown (a sender that didn't say what it is)."""
    kind = ln.f.get("from")
    return "a %s" % kind if kind and kind != "unknown" else "an unknown device"


NOT_FOUND_MIN_S = 10  # B19 (design §6.3): "not found" only after 10 s unreachable; the log has whole seconds


def rule_device_22(devices):
    """2.2 phone/TV event rows (Ph21b): G14 more than 20 ``refused`` lines in an hour from one home-network peer
    on one device's servers (TV 8766, phone cast server, discovery); ``count=`` honoured; ``not_home_network`` and
    ``ipv6`` peers are by definition not on the home network. Ph21c: G13 ``verify result=mismatch`` twice for one
    item (same device, ``dir`` and ``name``); G17 ``update.apk signature=mismatch`` (an APK that isn't Ferry).
    Ph23 (B19): ``not_found kind= name= unreachable_s=`` before 10 s of failure is a G12 failure (the rule is broken).
    Ph27a: ``fs.save`` not ``ok``/``cancelled`` and ``fs.list|fs.search|fs.open result=failed`` are G12.
    Ph27b: ``fs.mkdir result=failed`` (New folder / per-phone folder) is G12; ``dest result=fallback`` is no signal
    (the design's honest fallback to the inbox, its note is on screen).
    Ph28a: ``card.ok`` with neither ``opened=`` nor ``shown=`` (OK on a TV tile did nothing visible) is G12; O16
    (tap id=tv_explorer.item → card.ok) is the outcome rule.
    Ph32: ``setup.server event=pc_zip`` with a result other than ok/offline/no_bundle is G12; ``copy result=failed``
    (phone → TV copy or Ferry update) is G12."""
    sigs = []
    for dev in devices:
        refused, fired, mism = defaultdict(list), set(), Counter()
        for ln in dev.lines:
            if ln.event == "verify" and ln.f.get("result") == "mismatch":
                key = (ln.f.get("dir"), ln.f.get("name"))
                mism[key] += 1
                if mism[key] == 2:
                    sigs.append(Signal("G13", ln, "%s arrived damaged twice (%s, %s)"
                                       % ("file " + ln.f["name"] if ln.f.get("name") else "a file of another device", dev.name, ln.f.get("dir"))))
                continue
            if ln.event == "not_found":
                u = ln.f.get("unreachable_s") or ""
                if u.isdigit() and int(u) < NOT_FOUND_MIN_S:
                    sigs.append(Signal("G12", ln, "%s %s shown as not found after only %s s on %s (B19: 10 s)"
                                       % (ln.f.get("kind") or "device", ln.f.get("name") or "?", u, dev.name)))
                continue
            # Ph27a (B20, CP235): the PC explorer. A Save to phone that did not end saved (not cancelled) and a PC
            # folder / search that failed are G12 failures; O13 (tap id=fs_* → fs.* result) is the outcome rule.
            if ln.event == "fs.save" and ln.f.get("result") not in (None, "ok", "cancelled"):
                sigs.append(Signal("G12", ln, "Save to phone failed (%s, %s %s) on %s"
                                   % (ln.f.get("result"), ln.f.get("kind") or "file", ln.f.get("size") or "?", dev.name)))
                continue
            if ln.event == "fs.mkdir" and ln.f.get("result") == "failed":
                sigs.append(Signal("G12", ln, "making a PC folder failed on %s" % dev.name))
                continue
            if ln.event in ("fs.list", "fs.search", "fs.open") and ln.f.get("result") == "failed":
                sigs.append(Signal("G12", ln, "folder %s failed (root %s, depth %s) on %s"
                                   % (ln.event[3:], ln.f.get("root"), ln.f.get("depth"), dev.name)))
                continue
            if ln.event == "card.ok" and not ln.f.get("opened") and not ln.f.get("shown"):
                sigs.append(Signal("G12", ln, "OK on a %s tile showed nothing on %s" % (ln.f.get("kind") or "?", dev.name)))
                continue
            # Ph30 (CP235, M218(5), M241): a book that opened with another result than ok is G15 (the TV said why on
            # screen); a page that couldn't be shown (renderer gone, too big for an API 25 stick, lying zip size) is G12.
            if ln.event == "book" and ln.f.get("event") == "open" and ln.f.get("result") not in (None, "ok"):
                sigs.append(Signal("G15", ln, "a %s did not open on %s (%s%s)" % (
                    ln.f.get("kind") or "book", dev.name, ln.f.get("result"), ", %s" % ln.f["why"] if ln.f.get("why") else "")))
                continue
            if ln.event == "book" and ln.f.get("event") == "page" and ln.f.get("result"):
                sigs.append(Signal("G12", ln, "a %s page couldn't be shown on %s (%s, chapter %s)" % (
                    ln.f.get("kind") or "book", dev.name, ln.f.get("result"), ln.f.get("spine") or "?")))
                continue
            # Ph32 (CP235, M1, M225): the PC program could not be got for "Set up another device" for another reason
            # than no internet (shown on the phone) or a PC without its own zip (GitHub is tried next) — G12.
            if (ln.event == "setup.server" and ln.f.get("event") == "pc_zip"
                    and ln.f.get("result") not in (None, "ok", "offline", "no_bundle")):
                sigs.append(Signal("G12", ln, "getting the PC program for another device failed on %s (%s, from %s)"
                                   % (dev.name, ln.f.get("result"), ln.f.get("from") or "?")))
                continue
            # Ph32 (CP235, M2): a copy / Ferry update to the TV that did not arrive intact or stopped is G12 (an APK
            # that isn't Ferry is G17 through its `update.apk` line; the TV keeps nothing in either case).
            if ln.event == "copy" and ln.f.get("result") == "failed":
                sigs.append(Signal("G12", ln, "a %s to the TV failed on %s (%s)" % (
                    "Ferry update" if ln.f.get("kind") == "install" else "copy", dev.name, ln.f.get("why") or "?")))
                continue
            # Ph35 (CP235, X2): "Play on TV" from the PC tab that the TV did not take (shown on the phone) is G12.
            r = ln.f.get("result") or ""
            if ln.event == "tv.open" and (r in ("failed", "old_tv", "timeout") or r.startswith("ignored")):
                sigs.append(Signal("G12", ln, "Play on TV from the %s tab didn't work on %s (%s)" % (
                    "PC" if ln.f.get("from") == "pc" else "Send", dev.name, r)))
                continue
            # 2.3 Ph45: a phone or TV that went away in the middle of a send or while it was looked into is G12.
            if ln.event == "device" and ln.f.get("event") == "gone" and ln.f.get("in_use") == "yes":
                sigs.append(Signal("G12", ln, "a %s stopped answering while %s was using it" % (ln.f.get("type") or "device", dev.name)))
                continue
            # 2.3 Ph47: a file from another device that didn't arrive.
            if ln.event == "recv" and ln.f.get("event") == "failed":
                sigs.append(Signal("G12", ln, "a file from %s didn't arrive on %s (%s)" % (
                    sender(ln), dev.name, ln.f.get("reason") or "?")))
                continue
            # 2.3 Ph61: the check before deleting broke off with an error of its own (nothing was deleted).
            if ln.event == "delete" and (ln.f.get("result") or "").startswith("error_"):
                sigs.append(Signal("G12", ln, "deleting from the phone broke off on %s (%s)" % (dev.name, ln.f["result"][6:])))
                continue
            # 2.3 Ph57: a file of another device that couldn't be shown on the phone.
            if ln.event == "preview" and ln.f.get("event") == "failed":
                sigs.append(Signal("G12", ln, "a %s couldn't be shown on %s (%s)" % (
                    {"music": "music file", "web": "web page"}.get(ln.f.get("kind"), ln.f.get("kind") or "file"), dev.name, ln.f.get("reason") or "?")))
                continue
            if ln.event == "update.apk" and ln.f.get("signature") == "mismatch":
                sigs.append(Signal("G17", ln, "an app file that isn't Ferry was offered as an update on %s%s"
                                   % (dev.name, " (version %s)" % ln.f["version"] if ln.f.get("version") else "")))
                continue
            if ln.event != "refused" or ln.f.get("reason") in (None, "not_home_network", "ipv6"):
                continue
            c = ln.f.get("count") or ""
            n = 1 + int(c) if c.isdigit() else 1
            peer = ln.f.get("peer") or "?"
            q = refused[peer]
            q.append((ln.t, n))
            while q and (ln.t - q[0][0]).total_seconds() > G14_WINDOW_S:
                q.pop(0)
            if sum(k for _, k in q) > G14_COUNT and peer not in fired:
                fired.add(peer)
                sigs.append(Signal("G14", ln, "more than %d refused requests in an hour from %s on %s (last: %s %s)"
                                   % (G14_COUNT, peer, dev.name, ln.f.get("server"), ln.f.get("reason"))))
    return sigs


PC_PROGRAM_EVENTS = ("tray", "window", "runkey", "launcher", "update.start_check", "update",   # + Ph26b (launcher.log)
                     "pc.setup", "migrate", "net.hint",                                     # + Ph26c (install step)
                     "thumb")                                                               # + Ph33 (shell worker)


def rule_pc_program(pc_lines):
    """2.2 Ph26a (design §9.1/§9.2): the PC program's own parts failing - the tray icon couldn't be added, the
    Ferry window couldn't be opened, the Run key couldn't be written - are G12 (the person may not see Ferry at
    all). ``tray action=quit result=cancelled`` and the other normal lines are not signals."""
    sigs = []
    for ln in pc_lines:
        if ln.event != "pc.event":
            continue
        word, _, rest = ln.raw.partition(" ")
        if word not in PC_PROGRAM_EVENTS:
            continue
        f = parse_fields(rest)
        if word == "net.hint":                    # Ph26c (M207(4)): the window told the person phones can't reach it
            sigs.append(Signal("G12", ln, "PC program: phones couldn't reach this PC (%s)"
                               % {"firewall": "Windows Firewall?", "public_network": "Wi-Fi set to Public"}
                               .get(f.get("shown"), f.get("shown"))))
            continue
        if word == "thumb":                       # Ph33 (§8.4): one hang/crash is quiet (that file gets its icon);
            if f.get("result") == "off":          # 5 in a minute switched the worker off for 10 min -> G12
                sigs.append(Signal("G12", ln, "PC program: photo thumbnails switched off for 10 min (the thumbnail "
                                              "helper kept failing; icons shown instead)"))
            continue
        if word == "update":                      # Ph31 (design §11): G16 = a download that failed its check
            if f.get("step") == "launch" and f.get("result") == "rolled_back":
                sigs.append(Signal("G12", ln, "PC program: version %s didn't start, Ferry went back to %s (%s)"
                                   % (f.get("from"), f.get("to"), f.get("reason"))))
            elif f.get("step") == "verify" and f.get("result") != "ok":
                sigs.append(Signal("G16", ln, "PC update %s failed its check (%s)"
                                   % (f.get("version"), f.get("reason"))))
            elif f.get("step") == "take_over" and f.get("result") != "ok":     # B7 (CX1)
                sigs.append(Signal("G12", ln, "PC program: %s couldn't take over from the older Ferry %s that was still running"
                                   % (f.get("to"), f.get("from"))))
            elif f.get("step") in ("stage", "swap") and f.get("result") == "failed":
                sigs.append(Signal("G12", ln, "PC program: the update to %s couldn't be %s (%s)"
                                   % (f.get("version"), "unpacked" if f.get("step") == "stage" else "started",
                                      f.get("reason"))))
            continue
        if f.get("result") == "failed" or f.get("via") == "failed":
            what = {"tray": "the tray icon", "window": "the Ferry window", "runkey": "Start with Windows",
                    "launcher": "starting Ferry", "update.start_check": "the start check",
                    "pc.setup": "setting up Ferry", "migrate": "copying the old Ferry's settings"}[word]
            sigs.append(Signal("G12", ln, "PC program: %s didn't work (%s)" % (what, ln.raw)))
        elif word == "update.start_check" and "failed" in (f.get("info"), f.get("tray"), f.get("marker")):
            sigs.append(Signal("G12", ln, "PC program: Ferry didn't start completely (%s)" % ln.raw))
    return sigs


def rule_pc(pc_lines):
    """G12 (A7, CO1): PC warnings (e.g. a photo that lost its location) and failed requests, by name."""
    sigs = rule_pc_22(pc_lines) + rule_pc_program(pc_lines)
    for ln in pc_lines:
        if ln.event == "pc.event" and ln.raw.startswith("WARNING"):
            sigs.append(Signal("G12", ln, ln.raw))
        elif ln.event == "pc.request":
            st = ln.f.get("status") or ""
            if (st.isdigit() and int(st) >= 500) or (ln.f.get("outcome") or "").startswith("FAILED"):
                sigs.append(Signal("G12", ln, "PC request failed: %s" % ln.raw))
    return sigs


def dur(secs):
    secs = int(round(secs))
    if secs < 60:
        return "%d s" % secs
    if secs < 3600:
        return "%d min %02d s" % (secs // 60, secs % 60)
    return "%d h %02d min" % (secs // 3600, (secs % 3600) // 60)


def context(timeline, ln, secs):
    lo, hi = ln.t - timedelta(seconds=secs), ln.t + timedelta(seconds=secs)
    rows = [x for x in timeline if lo <= x.t <= hi and x.event not in ("pc.logs",)]
    if len(rows) > CONTEXT_MAX_LINES:
        idx = rows.index(ln) if ln in rows else len(rows) // 2
        a = max(0, idx - CONTEXT_MAX_LINES // 2)
        rows = rows[a:a + CONTEXT_MAX_LINES]
    return rows


# ---------------------------------------------------------------- summary and facts

SIZE = re.compile(r"([\d.]+) (B|KB|MB|GB)\b")
WITHOUT_LOCATION = re.compile(r" · (\d+) without location\b")


def size_bytes(text):
    m = SIZE.search(text)
    if not m:
        return 0
    return float(m.group(1)) * {"B": 1, "KB": 1 << 10, "MB": 1 << 20, "GB": 1 << 30}[m.group(2)]


def summary(devices, pc_lines):
    days = defaultdict(lambda: Counter())
    for d in devices:
        batches = {}
        open_send, playing, casting = set(), False, False
        for ln in d.lines:
            day = ln.t.strftime("%Y-%m-%d")
            c = days[day]
            ev = ln.event
            if ev == "app.start":
                c["app starts"] += 1
                open_send, playing, casting = set(), False, False
            elif ev == "send.start":
                c["sends"] += 1
                batches[ln.f.get("batch")] = int(ln.f.get("bytes", "0") or 0) if (ln.f.get("bytes") or "").isdigit() else 0
                open_send.add(ln.f.get("batch"))
            elif ev == "send.resume":
                open_send.add(ln.f.get("batch"))
            elif ev == "send.done":
                c["files sent"] += int(ln.f.get("sent", "0") or 0)
                c["files already there"] += int(ln.f.get("skipped", "0") or 0)
                c["files failed"] += int(ln.f.get("failed", "0") or 0)
                c["_bytes"] += batches.get(ln.f.get("batch"), 0)
                c["_ms"] += int(ln.f.get("ms", "0") or 0)
                open_send.discard(ln.f.get("batch"))
            elif ev in ("send.cancel", "send.queued"):
                c["sends cancelled" if ev == "send.cancel" else "sends handed to background checks"] += 1
                open_send.discard(ln.f.get("batch"))
            elif ev == "svc.start" and ln.f.get("name") == "cast":
                c["casts from the phone"] += 1
                casting = True
            elif ev == "svc.stop" and ln.f.get("name") == "cast":
                casting = False
            elif ev == "screen" and ln.f.get("name") == "controller":
                c["controller opened"] += 1
            elif ev == "ctl.tx":
                c["controller commands"] += 1
            elif ev == "play":
                pe = ln.f.get("event")
                if pe == "first_frame":
                    c["videos started (%s)" % d.kind] += 1
                    playing = True
                elif pe in ("stop", "end", "error", "back"):
                    playing = False
            elif ev == "app.bg":
                if open_send:
                    c["backgrounded during a send (designed path)"] += 1
                if playing or casting:
                    c["backgrounded during a cast/video (designed path)"] += 1
            elif ev == "err.shown":
                c["errors shown"] += 1
            elif ev == "wrong":
                c["Feedback markers"] += 1
            elif ev == "device" and ln.f.get("event") == "wrong_device":
                c["another device at an address (nothing sent to it)"] += 1    # 2.3 Ph45, rule 0
            elif ln.f.get("in_use") == "yes" and (ev, ln.f.get("event")) in (("device", "gone"), ("peer.serve", "closed")):
                c["a device went away, or Ferry was closed, in the middle"] += 1      # 2.3 Ph47
            elif ev == "delete" and ln.f.get("event") == "result" and not (ln.f.get("result") or "").startswith("undo"):      # 2.3 Ph52
                c["photos moved to the phone's trash"] += int(ln.f.get("n") or 0) if (ln.f.get("n") or "").isdigit() else 0
            elif ev == "recv" and ln.f.get("event") == "done":
                c["files received from other devices"] += int(ln.f.get("n") or 0) if (ln.f.get("n") or "").isdigit() else 0
            elif ev == "share.resolve" and ln.f.get("gps") == "removed":
                # 2.2 (B11/B12, design §11): a shared photo whose location was removed before Ferry saw it
                c["shared photos without location (B11)"] += 1
    for ln in pc_lines:
        if ln.event != "pc.event":
            continue
        c = days[ln.t.strftime("%Y-%m-%d")]
        txt = ln.raw
        if txt.startswith("saved "):
            c["PC: files saved"] += 1
            c["_pc_bytes"] += size_bytes(txt)
        elif txt.startswith("already on PC"):
            c["PC: already on PC"] += 1
        elif txt.startswith("batch "):
            c["PC: batch summaries"] += 1
            m = WITHOUT_LOCATION.search(txt)                      # 2.2 (B12): "· 2 without location"
            if m:
                c["PC: files without location (B12)"] += int(m.group(1))
        elif txt.startswith("WARNING"):
            c["PC: warnings"] += 1
        elif re.match(r"shortcut result=(unreadable|windows_item)\b", txt):      # 2.3 Ph42: is an item-list reader needed?
            c["PC: shortcuts Ferry can't read"] += 1
    return days


def facts(devices, pc_lines=()):
    """PO8: one fixed list of what a person checks by eye after the first real use."""
    out = []
    lines = [ln for d in devices for ln in d.lines]

    def section(title, rows):
        out.append(title)
        out.extend(["  " + r for r in rows] if rows else ["  (none in these logs)"])

    sr = Counter("step=%s result=%s" % (ln.f.get("step"), ln.f.get("result")) for ln in lines if ln.event == "share.resolve")
    section("share.resolve steps (B2, M4):", ["%s ×%d" % (k, v) for k, v in sorted(sr.items())])
    # 2.2 (B11/B12): how shared items were read and what location they kept (vivo Gallery: /external_primary/file/#)
    sg = Counter("uri_shape=%s typed=%s require_original=%s gps=%s" % (
        ln.f.get("uri_shape"), ln.f.get("typed"), ln.f.get("require_original"), ln.f.get("gps"))
        for ln in lines if ln.event == "share.resolve" and ln.f.get("gps") is not None)
    section("shared items — location kept? (B11/B12; gps=removed = sent without location):",
            ["%s ×%d" % (k, v) for k, v in sorted(sg.items())])
    ff = []
    for ln in lines:
        if ln.event == "play" and ln.f.get("event") == "first_frame":
            ff.append("%s %s: size=%s rotation=%s unapplied=%s view=%s first_frame_ms=%s" % (
                ln.t.strftime("%m-%d %H:%M:%S"), ln.device, ln.f.get("size"), ln.f.get("rotation"),
                ln.f.get("unapplied"), ln.f.get("view"), ln.f.get("first_frame_ms")))
        if ln.event == "play" and ln.f.get("dropped") not in (None, ""):
            ff.append("%s %s: %s dropped=%s" % (ln.t.strftime("%m-%d %H:%M:%S"), ln.device, ln.f.get("event"), ln.f.get("dropped")))
    section("play first frame — rotation / view box / dropped frames (B3, M2):", ff[:40])
    keys = Counter(ln.f.get("code") for ln in lines if ln.event == "key" and re.match(r"^\d+$", ln.f.get("code", "")))
    section("TV key codes with no name (not mapped to an action):", ["code=%s ×%d" % (k, v) for k, v in sorted(keys.items())])
    vol = Counter("action=%s result=%s" % (ln.f.get("action"), ln.f.get("result")) for ln in lines if ln.event == "volume")
    section("volume (R5):", ["%s ×%d" % (k, v) for k, v in sorted(vol.items())])
    wr = []
    for d in devices:
        runs = [ln for ln in d.lines if ln.event == "work.run"]
        if runs:
            gaps = sorted((b.t - a.t).total_seconds() / 60 for a, b in zip(runs, runs[1:]))
            if gaps:
                wr.append("%s: %d runs, interval min %.1f / median %.1f / max %.1f min" % (
                    d.name, len(runs), gaps[0], gaps[len(gaps) // 2], gaps[-1]))
            else:
                wr.append("%s: 1 run" % d.name)
            wr.append("%s: found=yes ×%d, found=no ×%d" % (d.name, sum(1 for r in runs if r.f.get("found") == "yes"),
                                                           sum(1 for r in runs if r.f.get("found") == "no")))
    section("work.run intervals (P13/P14, M5):", wr)
    ex = Counter("%s exit=%s" % (ln.device, ln.f.get("exit", "")) for ln in lines if ln.event == "app.start")
    section("app.start exit reasons:", ["%s ×%d" % (k, v) for k, v in sorted(ex.items())])
    caps = Counter("%s: codec=%s max=%s" % (ln.device, ln.f.get("codec"), ln.f.get("max")) for ln in lines if ln.event == "caps")
    section("caps (TV decoders, M7):", ["%s ×%d" % (k, v) for k, v in sorted(caps.items())])
    section("frame steps on the TV (R22 [uncertain] back-step time, M210; the TV shows … after %d ms):" % FRAME_BADGE_MS,
            frame_rows(devices))
    # Ph29a (CP235, B357): speed and loop results per device ("speed value=1.5 result=passthrough" = R23 [uncertain]
    # passthrough sound; "loop … result=loop_too_short" = marks under 1 s); loop jumps when a loop ended.
    sl = Counter()
    for ln in lines:
        if ln.event == "speed":
            sl["%s speed %s× → %s" % (ln.device, ln.f.get("value"), ln.f.get("result"))] += 1
        elif ln.event == "loop" and ln.f.get("result"):
            sl["%s loop %s → %s" % (ln.device, ln.f.get("op"), ln.f.get("result"))] += 1
        elif ln.event == "loop" and ln.f.get("jumps"):
            sl["%s loop ended after %s jumps (%s)" % (ln.device, ln.f.get("jumps"), ln.f.get("why"))] += 1
    section("speed and A–B loop (R23 passthrough [uncertain], R24):", ["%s ×%d" % (k, v) for k, v in sorted(sl.items())])
    # Ph29b (CP235, B360): the phone's Zoom | Volume control — gestures per device and mode, and how many ended where
    # they began (a slider touched without effect: R21's "big slider" is checked by hand from this count).
    sg = Counter()
    for ln in lines:
        if ln.event == "slider":
            mode = ln.f.get("mode")
            sg["%s %s gestures" % (ln.device, mode)] += 1
            if ln.f.get("start") == ln.f.get("end"):
                sg["%s %s unchanged" % (ln.device, mode)] += 1
    section("Zoom | Volume slider (R21):", ["%s ×%d" % (k, v) for k, v in sorted(sg.items())])
    # Ph29c (CP235): bring-to-front (R25; Fire OS 8 overlay exception [uncertain], judged from these lines), the
    # one-time remote steps (M242 `remote_needed`) and the TV standby listener (M201/M243 `standby`). No signal:
    # `blocked` is the designed fallback (the phone shows the remote steps), O15 covers a `front` without answer.
    fr = Counter()
    for ln in lines:
        if ln.event == "front":
            fr["%s front → %s (api %s, overlay %s)" % (ln.device, ln.f.get("result"), ln.f.get("api") or "?",
                                                      ln.f.get("overlay") or "?")] += 1
        elif ln.event == "remote_needed":
            fr["%s remote needed: %s" % (ln.device, ln.f.get("reason"))] += 1
        elif ln.event == "standby":
            fr["%s standby %s (%s)" % (ln.device, ln.f.get("state"), ln.f.get("reason") or "?")] += 1
    section("bring Ferry to the front (R25, Fire OS 8 [uncertain]; M242, M243):",
            ["%s ×%d" % (k, v) for k, v in sorted(fr.items())])
    # Ph30 (CP235, M218): books on the TV — open results (Amazon WebView on Fire OS 7 [uncertain] is judged from
    # these and the page lines), page failures, and how far people read (pages turned, text size changes).
    bk = Counter()
    for ln in lines:
        if ln.event != "book":
            continue
        ev = ln.f.get("event")
        what = "%s %s" % (ln.device, ln.f.get("kind") or "book")      # 2.3: text and pdf, on the phone too
        if ev == "open":
            bk["%s open → %s" % (what, ln.f.get("result"))] += 1
        elif ev == "page" and ln.f.get("result"):
            bk["%s page failed: %s" % (what, ln.f.get("result"))] += 1
        elif ev == "page":
            bk["%s pages turned" % what] += 1
        elif ev in ("zoom", "size"):  # 2.3 Ph55: `size`
            bk["%s text size changed" % what] += 1
        elif ev == "view" and ln.f.get("webview"):  # 2.3 Ph55: once per start
            bk["%s reader in WebView %s" % (ln.device, ln.f.get("webview"))] += 1
        elif ev == "view":
            bk["%s chapter shown without pages (%s)" % (what, ln.f.get("why"))] += 1
    section("the reader: books, texts, PDFs (T21; Amazon WebView on Fire OS 7 [uncertain]):",
            ["%s ×%d" % (k, v) for k, v in sorted(bk.items())] + turn_rows(devices))
    section("between devices (2.3):", between_rows(devices, pc_lines))
    section("delete from the phone (2.3):", delete_rows(devices))
    # Ph32 (CP235, M1): "Set up another device" — what the setup server handed out (APK / page / PC zip) and how the
    # PC program was got (from the PC or GitHub, with the result).
    st = Counter()
    for ln in lines:
        if ln.event != "setup.server":
            continue
        ev = ln.f.get("event")
        if ev == "get":
            st["%s served %s → %s" % (ln.device, ln.f.get("served"), ln.f.get("result"))] += 1
        elif ev == "pc_zip":
            st["%s PC program from %s → %s" % (ln.device, ln.f.get("from"), ln.f.get("result"))] += 1
        elif ev == "start":
            st["%s setup screen shared" % ln.device] += 1
    section("set up another device (M1):", ["%s ×%d" % (k, v) for k, v in sorted(st.items())])
    # Ph32 (CP235, M2): files and Ferry updates copied from phones to the TV, by result.
    cp = Counter("%s %s → %s" % (ln.device, ln.f.get("kind"), ln.f.get("result")) for ln in lines if ln.event == "copy")
    section("copies to the TV (M2):", ["%s ×%d" % (k, v) for k, v in sorted(cp.items())])
    # Ph35 (CP235, X2): "Play on TV" / "Show on TV" from the PC and Send tabs, by kind and result.
    to = Counter("%s %s tab %s → %s%s" % (ln.device, ln.f.get("from"), ln.f.get("kind") or "-", ln.f.get("result"),
                                          " (list cut)" if ln.f.get("cut") == "yes" else "")
                 for ln in lines if ln.event == "tv.open")
    section("Play on TV from the phone's tabs (X2):", ["%s ×%d" % (k, v) for k, v in sorted(to.items())])
    # Ph34 (S2, rule 0): every copy check that was logged, per device or PC, direction and result (one mismatch that
    # was sent again is normal; two for one file are G13).
    vf = Counter()
    for ln in lines:
        if ln.event == "verify":
            vf["%s %s → %s" % (ln.device, ln.f.get("dir"), ln.f.get("result"))] += 1
    pp = Counter()
    for ln in pc_lines:
        if ln.event != "pc.event":
            continue
        word, _, rest = ln.raw.partition(" ")
        f = parse_fields(rest)
        if word == "verify":
            vf["%s %s → %s" % (ln.device, f.get("dir"), f.get("result"))] += 1
        # Ph34: the PC program's own steps nothing on CI proves (a real self-update, first start on a home PC, the
        # network the PC chose, the thumbnail helper on real files).
        elif word in ("update", "pc.setup"):
            pp["%s %s %s → %s%s" % (ln.device, word, f.get("step"), f.get("result"),
                                    " (%s)" % f.get("reason") if f.get("reason") else "")] += 1
        elif word == "drive":                      # 2.3 Ph61
            pp["%s pen drive %s → %s%s" % (ln.device, f.get("event"), f.get("result"),
                                           " (%s)" % (f.get("reason") or f.get("quit")) if f.get("reason") or f.get("quit") else "")] += 1
        elif word == "net.hint":
            pp["%s network hint shown: %s" % (ln.device, f.get("shown"))] += 1
        elif word in ("migrate", "runkey", "launcher", "thumb"):
            pp["%s %s → %s" % (ln.device, word, f.get("result"))] += 1
    section("copies checked (S2):", ["%s ×%d" % (k, v) for k, v in sorted(vf.items())])
    section("PC program (setup, updates, network, thumbnails):", ["%s ×%d" % (k, v) for k, v in sorted(pp.items())])
    return out


FRAME_BADGE_MS = 400


def num(ln, key):
    v = ln.f.get(key) or ""
    return int(v) if v.isdigit() else 0


def turn_rows(devices):
    """2.3 Ph61 (design §8.8): the slowest frame of each page turn, per device; only a real stick can show it."""
    rows = []
    for d in devices:
        ms = sorted(num(ln, "slowest_ms") for ln in d.lines if ln.event == "book" and ln.f.get("event") == "turn")
        if ms:
            rows.append("%s: %d page turns, slowest frame median %d / max %d ms" % (d.name, len(ms), ms[len(ms) // 2], ms[-1]))
    return rows


def between_rows(devices, pc_lines):
    """2.3 Ph61: what went between phones, TVs and PCs, by kind and result (requirements B)."""
    c = Counter()
    for ln in (x for d in devices for x in d.lines):
        ev, what = ln.event, ln.f.get("event")
        if ev == "recv" and what == "done":
            c["%s received files from %s (dates kept: %s)" % (ln.device, sender(ln), ln.f.get("date_kept") or "?")] += num(ln, "n")
        elif ev == "recv" and what == "failed":
            c["%s a file from %s didn't arrive (%s)" % (ln.device, sender(ln), ln.f.get("reason"))] += 1
        elif ev == "device" and what in ("gone", "wrong_device") and (what != "gone" or ln.f.get("in_use") == "yes"):
            c["%s %s: %s" % (ln.device, "a device in use went away" if what == "gone" else "another device at the address", ln.f.get("type"))] += 1
        elif ev == "send.line":
            c["%s send in line: %s (%s)" % (ln.device, what, ln.f.get("type"))] += 1
        elif ev == "peer.serve" and what == "closed":
            c["%s stopped answering others: %s%s" % (ln.device, ln.f.get("why"), ", in use" if ln.f.get("in_use") == "yes" else "")] += 1
        elif ev == "shortcut":
            c["%s shortcut → %s" % (ln.device, ln.f.get("result"))] += 1
    for ln in pc_lines:
        word, _, rest = ln.raw.partition(" ")
        if ln.event == "pc.event" and word == "peer":
            f = parse_fields(rest)
            c["%s %s a %s → %s%s" % (ln.device, "sent to" if f.get("event") == "send" else "saved from", f.get("type"),
                                     f.get("result"), " (%s)" % f["reason"] if f.get("reason") else "")] += 1
    return ["%s ×%d" % (k, v) for k, v in sorted(c.items())]


def delete_rows(devices):
    """2.3 Ph61 (rule 0): what "Delete from this phone" checked, left alone and moved to the trash."""
    rows = []
    for d in devices:
        c, left = Counter(), Counter()
        for ln in d.lines:
            if ln.event != "delete":
                continue
            what = ln.f.get("event")
            if what == "check":
                c["checked"] += num(ln, "n")
                c["equal on the PC"] += num(ln, "equal")
            if what in ("check", "last_look"):
                for part in (ln.f.get("left_out") or "").split(","):
                    reason, _, n = part.partition(":")
                    if n.isdigit():
                        left[reason] += int(n)
            if what == "result":
                res = (ln.f.get("result") or "?").replace("pcoff", "pc_off")      # written in two ways
                c["brought back" if res.startswith("undo_") else "moved to the trash"] += num(ln, "n")
                c["ended: %s" % res] += 1
        rows.extend("%s %s: %d" % (d.name, k, v) for k, v in sorted(c.items()))
        rows.extend("%s left on the phone (%s): %d" % (d.name, k, v) for k, v in sorted(left.items()))
    return rows


def frame_rows(devices):
    """Ph29a (CP235): per TV and direction, `frame dir= ms=` count, median, p90 (nearest rank) and max; a p90 above
    the badge time is marked. This is how the uncertain back step on the stick is judged (plan Ph29a, R22)."""
    rows = []
    for d in devices:
        by_dir = {"back": [], "forward": []}
        for ln in d.lines:
            ms = ln.f.get("ms") or ""
            if ln.event == "frame" and ms.isdigit():
                by_dir["back" if ln.f.get("dir") in ("-1", "back") else "forward"].append(int(ms))
        for name, ms in by_dir.items():
            if not ms:
                continue
            ms.sort()
            p90 = ms[max(0, -(-9 * len(ms) // 10) - 1)]
            rows.append("%s %s: %d steps, median %d / p90 %d / max %d ms%s" % (
                d.name, name, len(ms), ms[len(ms) // 2], p90, ms[-1],
                " — p90 over %d ms" % FRAME_BADGE_MS if p90 > FRAME_BADGE_MS else ""))
    return rows


# ---------------------------------------------------------------- report

def review(paths, catalogue=DEFAULT_CATALOGUE, context_s=30):
    cat = Catalogue(catalogue)
    device_texts, pc_texts = read_inputs(paths)
    devices = build_devices(device_texts)
    pc_lines = []
    for pc in sorted(pc_texts):
        for _, text in sorted(pc_texts[pc], key=lambda x: x[0]):
            pc_lines.extend(parse_pc_text(pc, text))
    timeline = merge(devices, pc_lines)
    out = []
    w = out.append
    w("FERRY LOG REVIEW")
    w("=" * 78)
    if not timeline:
        w("No Ferry log lines found in: %s" % ", ".join(paths))
        return "\n".join(out) + "\n", []
    w("From %s to %s" % (timeline[0].t.strftime("%Y-%m-%d %H:%M:%S"), timeline[-1].t.strftime("%Y-%m-%d %H:%M:%S")))
    for d in devices:
        offs = sorted({ln.f.get("offset_ms") for ln in d.lines if ln.event == "clock"})
        w("  %-34s %-5s %6d lines  clock offset(s) ms: %s" % (d.name, d.kind, len(d.lines), ", ".join(offs[:5]) or "none"))
    for pc in sorted(pc_texts):
        w("  PC %-31s %-5s %6d lines" % (pc, "pc", sum(1 for ln in pc_lines if ln.device == "PC " + pc)))
    unknown = Counter(ln.event for d in devices for ln in d.lines if ln.event not in cat.events)
    if unknown:
        w("  events not in the catalogue: %s" % ", ".join("%s ×%d" % kv for kv in sorted(unknown.items())))

    w("")
    w("DAILY SUMMARY")
    w("-" * 78)
    for day, c in sorted(summary(devices, pc_lines).items()):
        parts = []
        if c["_bytes"]:
            gb = c["_bytes"] / float(1 << 30)
            speed = (c["_bytes"] / float(1 << 20)) / (c["_ms"] / 1000.0) if c["_ms"] else 0
            parts.append("sent %.2f GB, average %.1f MB/s" % (gb, speed))
        if c["_pc_bytes"]:
            parts.append("PC saved %.2f GB" % (c["_pc_bytes"] / float(1 << 30)))
        w("%s  %s" % (day, "; ".join(parts)))
        for k in sorted(k for k in c if not k.startswith("_") and c[k]):
            w("    %-48s %d" % (k, c[k]))

    sigs, notes = rule_outcomes(cat, devices, timeline[-1].t)
    for d in devices:
        sigs.extend(rule_device(d, None))
    sigs.extend(rule_device_22(devices))
    sigs.extend(rule_pc(pc_lines))
    sigs.sort(key=lambda s: (int(s.rule[1:]), s.line.t))
    w("")
    w("SIGNALS (G1–G%d)" % len(cat.signals))
    w("-" * 78)
    counts = Counter(s.rule for s in sigs)
    for g, text in cat.signals.items():
        w("  %-4s %-48s %d" % (g, text[:48], counts.get(g, 0)))
    for n in notes:
        w("  note: %s" % n)
    for s in sigs:
        w("")
        w("[%s] %s — %s" % (s.rule, s.line.t.strftime("%Y-%m-%d %H:%M:%S"), s.what))
        w("     %s" % s.line.device)
        for x in context(timeline, s.line, context_s):
            w("   %s %s" % (">" if x is s.line else " ", x.show()))
    w("")
    w("FACTS TO CHECK")
    w("-" * 78)
    out.extend(facts(devices, pc_lines))
    still = []
    for d in devices:
        if not d.lines:
            continue
        sends, playing = open_tasks(sessions(d)[-1][1] if sessions(d) else [])
        if sends:
            still.append("%s: send(s) %s still open at the end of the log" % (d.name, ", ".join(sorted(b for b in sends if b))))
    if still:
        w("Open at the end of the log:")
        out.extend("  " + s for s in still)
    return "\n".join(out) + "\n", sigs


def main(argv=None):
    p = argparse.ArgumentParser(description="Review Ferry logs (L6): summary, signals G1–G17, facts to check")
    p.add_argument("paths", nargs="+", help="logs zip(s), logs folder(s) or log files")
    p.add_argument("--catalogue", default=DEFAULT_CATALOGUE, help="docs/v2.3-log-events.md")
    p.add_argument("--context", type=int, default=30, help="seconds of context around each signal (default 30)")
    p.add_argument("--out", help="also write the report to this file")
    a = p.parse_args(argv)
    report, _ = review(a.paths, a.catalogue, a.context)
    if a.out:
        with io.open(a.out, "w", encoding="utf-8") as fh:
            fh.write(report)
    try:
        sys.stdout.write(report)
    except UnicodeEncodeError:   # a Windows console without UTF-8
        sys.stdout.write(report.encode("ascii", "replace").decode("ascii"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
