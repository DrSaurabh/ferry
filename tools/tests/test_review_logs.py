"""tools/review_logs.py (L6, design §7.4 + M18, plan Ph19): one synthetic case per G-rule that fires and one that
must not; clock shift; catalogue read from docs/v2.3-log-events.md; PC readable/batch lines; facts list; G6 on a kill
mid-send but not on app.bg during a send [PO18]; the real CI phone/TV logs (run 166) run without error [PO4]."""
import os
import re
import subprocess
import sys
import zipfile
from datetime import datetime, timedelta

import pytest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "tools"))
import review_logs as rl  # noqa: E402

FIX = os.path.join(HERE, "fixtures", "logs")
T0 = datetime(2026, 12, 1, 9, 0, 0)


class Dev(object):
    """Writes one device's app-log.txt: ``at(seconds, "event k=v …")``."""

    def __init__(self, layout="phone", session="1a2b", exit_="unknown", offset=None):
        self.rows, self.seq, self.session = [], 0, session
        self.at(0, "app.start ver=2.1.170 api=34 tz=+05:30 exit=%s layout=%s" % (exit_, layout))
        if offset is not None:
            self.at(0.1, "clock peer=pc offset_ms=%d" % offset)

    def at(self, secs, text, session=None):
        self.seq += 1
        t = T0 + timedelta(seconds=secs)
        self.rows.append("%s #%d s=%s %s" % (t.strftime("%Y-%m-%d %H:%M:%S.%f")[:-3], self.seq, session or self.session, text))
        return self

    def restart(self, secs, session, exit_):
        self.session = session
        return self.at(secs, "app.start ver=2.1.170 api=34 tz=+05:30 exit=%s layout=phone" % exit_)

    def text(self):
        return "\n".join(self.rows) + "\n"


def write(tmp, devices, pc_rows=None):
    logs = os.path.join(str(tmp), "logs")
    for name, dev in devices.items():
        d = os.path.join(logs, name)
        os.makedirs(d, exist_ok=True)
        with open(os.path.join(d, "app-log.txt"), "w", encoding="utf-8") as fh:
            fh.write(dev.text())
    if pc_rows:
        os.makedirs(logs, exist_ok=True)
        with open(os.path.join(logs, "ferry-log.txt"), "w", encoding="utf-8") as fh:
            fh.write("\n".join(pc_rows) + "\n")
    return logs


def run(tmp, devices, pc_rows=None):
    report, sigs = rl.review([write(tmp, devices, pc_rows)])
    return report, sigs


def rules(sigs):
    return sorted(s.rule for s in sigs)


def pc_row(secs, text, method="EVENT"):
    t = (T0 + timedelta(seconds=secs)).strftime("%Y-%m-%d %H:%M:%S.%f")[:-3]
    return "\t".join([t, "192.168.1.20", "vivo V2413", method, "-", "-", "-", "-", "-", text, "-"])


# ------------------------------------------------------------------ catalogue

def test_catalogue_is_read_from_the_docs_file():
    cat = rl.Catalogue(rl.DEFAULT_CATALOGUE)
    assert rl.DEFAULT_CATALOGUE.endswith(os.path.join("docs", "v2.3-log-events.md"))     # 2.3 (CP307)
    assert "send.start" in cat.events and "wrong" in cat.events and "refused" in cat.events
    ids = [o.id for o in cat.outcomes]
    assert ids[:3] == ["O1", "O2", "O3"]
    assert list(cat.signals) == ["G%d" % i for i in range(1, 18)]                      # 2.2: G13-G17
    assert cat.g9_ids == {"O3", "O4", "O15"}                                           # 2.2: front (R25)
    o4 = [o for o in cat.outcomes if o.id == "O4"][0]
    assert o4.outcomes[0].event == "ctl.rx" and o4.outcomes[0].kind == "tv" and o4.key == "id"


def test_a_changed_catalogue_changes_the_rules(tmp_path):
    md = open(rl.DEFAULT_CATALOGUE, encoding="utf-8").read()
    md = md.replace("| O1 | tap id=send | send.start \\| err.shown \\| send.line event=wait \\| svc.start name=cast | 5 | - |", "| O1 | tap id=send | send.start \\| err.shown | 60 | - |")
    alt = tmp_path / "events.md"
    alt.write_text(md, encoding="utf-8")
    dev = Dev().at(10, "tap id=send screen=picker").at(30, "send.start batch=aa files=1 bytes=10 pc=PC").at(40, "send.done batch=aa sent=1 skipped=0 failed=0 ms=900").at(200, "screen name=home")
    logs = write(tmp_path, {"vivo (a3f9)": dev})
    _, default = rl.review([logs])
    _, relaxed = rl.review([logs], catalogue=str(alt))
    assert "G1" in rules(default)
    assert "G1" not in rules(relaxed)


# ------------------------------------------------------------------ G1 / G9

def test_g1_send_tap_without_start_fires(tmp_path):
    dev = Dev().at(10, "tap id=send screen=picker").at(60, "screen name=home")
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert rules(sigs) == ["G1"]
    assert "O1" in sigs[0].what


def test_g1_send_tap_with_error_does_not_fire(tmp_path):
    dev = Dev().at(10, "tap id=send screen=picker").at(11, 'err.shown text="PC not found" screen=picker').at(60, "screen name=home")
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert "G1" not in rules(sigs)


def test_g1_send_start_without_end_before_restart_fires_but_not_at_log_end(tmp_path):
    dev = Dev().at(10, "send.start batch=b1 files=3 bytes=30 pc=PC")
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert "G1" not in rules(sigs)  # still running when the log ends: listed as open, no signal
    dev.restart(100, "2c3d", "user")
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": dev})
    assert "G1" in rules(sigs)


def test_g1_outcome_paired_by_key(tmp_path):
    dev = (Dev().at(5, "perm name=media ask=1").at(6, "perm name=battery result=granted")
           .at(200, "screen name=home"))
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert rules(sigs) == ["G1"]  # the battery answer does not answer the media question
    dev2 = Dev().at(5, "perm name=media ask=1").at(9, "perm name=media result=granted").at(200, "screen name=home")
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": dev2})
    assert sigs == []


def test_g9_controller_command_without_ack_and_tv_rx(tmp_path):
    phone = (Dev().at(10, "ctl.tx id=11 action=key").at(10.2, "ctl.ack id=11 ms=20 result=applied")
             .at(20, "ctl.tx id=12 action=next").at(60, "screen name=home"))
    tv = Dev(layout="tv", session="9c9c").at(10.1, 'ctl.rx id=11 action=key result=applied').at(61, "screen name=tv_home")
    _, sigs = run(tmp_path, {"vivo (a3f9)": phone, "Fire TV (bba0)": tv})
    assert rules(sigs) == ["G9", "G9"]  # id 12: no ack (O3) and no TV ctl.rx (O4)
    assert all("id=12" in s.what for s in sigs)


def test_g9_tv_part_not_judged_without_a_tv_log(tmp_path):
    phone = Dev().at(10, "ctl.tx id=11 action=key").at(10.2, "ctl.ack id=11 ms=20 result=applied").at(60, "screen name=home")
    report, sigs = run(tmp_path, {"vivo (a3f9)": phone})
    assert sigs == []
    assert "O4" in report and "not judged" in report


def test_clock_offset_shifts_device_lines_onto_the_pc_clock(tmp_path):
    # The TV's clock is 50 s behind the PC (offset +50 000 ms), the phone's is right: the TV's ctl.rx at TV time
    # 09:00:00 happened at PC time 09:00:50, i.e. right after the phone's ctl.tx at 09:00:50 — no G9.
    phone = (Dev(offset=0).at(50, "ctl.tx id=7 action=key").at(50.1, "ctl.ack id=7 ms=30 result=applied")
             .at(120, "screen name=home"))
    tv = Dev(layout="tv", session="9c9c", offset=50000).at(0.5, "ctl.rx id=7 action=key result=applied").at(70, "screen name=tv_home")
    report, sigs = run(tmp_path, {"vivo (a3f9)": phone, "Fire TV (bba0)": tv})
    assert sigs == []
    devices = rl.build_devices(rl.read_inputs([os.path.join(str(tmp_path), "logs")])[0])
    rx = [ln for d in devices for ln in d.lines if ln.event == "ctl.rx"][0]
    assert rx.t == T0 + timedelta(seconds=50.5)
    # 2.3 RF3 (LR9): without the clock line the TV line is 50 s early; the id still pairs it with the answered command
    tv2 = Dev(layout="tv", session="9c9c").at(0.5, "ctl.rx id=7 action=key result=applied").at(70, "screen name=tv_home")
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": phone, "Fire TV (bba0)": tv2})
    assert sigs == []


def _command(tmp_path, ack, rx):
    """One command (id 7, `key`) sent by the phone at 200 s; ``ack`` = (seconds, result) or None, ``rx`` = (seconds, text) or
    None for the TV's receipt. → [(rule, text)]"""
    phone = Dev().at(200, "ctl.tx id=7 action=key")
    if ack:
        phone.at(ack[0], "ctl.ack id=7 ms=30 result=%s" % ack[1])
    phone.at(4000, "screen name=home")
    tv = Dev(layout="tv", session="9c9c")
    if rx:
        tv.at(rx[0], "ctl.rx " + rx[1])
    tv.at(4001, "screen name=tv_home")
    _, sigs = run(tmp_path, {"vivo (a3f9)": phone, "Fire TV (bba0)": tv})
    return [(s.rule, s.what) for s in sigs]


RX = "id=7 action=key result=applied"


@pytest.mark.parametrize("rx_at", [198, 220, 81, 319])
def test_g9_not_raised_when_the_clocks_disagree_but_the_id_pairs(tmp_path, rx_at):
    """2.3 RF3 (LR9): the receipt 2 s "before" the command, 20 s off, and just inside ± 120 s."""
    assert _command(tmp_path, (200.1, "applied"), (rx_at, RX)) == []


@pytest.mark.parametrize("rx", [None, (200.1, "id=8 action=key result=applied"), (200.1, "id=7 action=next result=applied"),
                                (79, RX), (321, RX), (3800, RX)])
def test_g9_still_raised_without_the_right_receipt(tmp_path, rx):
    """No receipt, another id, another action (a second phone's command), and more than 120 s away."""
    got = _command(tmp_path, (200.1, "applied"), rx)
    assert [r for r, _ in got] == ["G9"]
    assert got[0][1].startswith("O4") and "with this id and action within 120 s" in got[0][1]


def test_g9_failed_or_missing_ack_is_judged_as_in_2_2(tmp_path):
    """The phone gave up and the TV acted much later: that is a real fault and stays visible (RO1)."""
    late = _command(tmp_path / "a", (201, "failed"), (220, RX))
    assert [r for r, _ in late] == ["G9"] and late[0][1].startswith("O4") and "within 3 s" in late[0][1]
    assert _command(tmp_path / "b", (201, "failed"), (201, RX)) == []
    no_ack = _command(tmp_path / "c", None, (200.1, RX))
    assert [r for r, _ in no_ack] == ["G9"] and no_ack[0][1].startswith("O3")
    assert [r for r, _ in _command(tmp_path / "d", None, (220, RX))] == ["G9", "G9"]


def test_merged_timeline_is_in_pc_time_order(tmp_path):
    phone = Dev(offset=0).at(10, "screen name=home")
    tv = Dev(layout="tv", session="9c9c", offset=-5000).at(20, "screen name=tv_home")  # TV ahead by 5 s → 15 s
    logs = write(tmp_path, {"vivo (a3f9)": phone, "Fire TV (bba0)": tv}, [pc_row(12, "saved A.jpg · 1.0 MB in 0.1 s")])
    devs, pcs = rl.read_inputs([logs])
    devices = rl.build_devices(devs)
    pc_lines = [ln for p in pcs for _, t in pcs[p] for ln in rl.parse_pc_text(p, t)]
    tl = [ln for ln in rl.merge(devices, pc_lines) if ln.event in ("screen", "pc.event")]
    assert [ln.event for ln in tl] == ["screen", "pc.event", "screen"]
    assert tl[2].t == T0 + timedelta(seconds=15)


# ------------------------------------------------------------------ G2–G8, G10, G11

def test_g2_same_button_three_times_in_five_seconds(tmp_path):
    dev = Dev().at(10, "tap id=home.send").at(11, "tap id=home.send").at(13, "tap id=home.send")
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert rules(sigs) == ["G2"]
    dev2 = Dev().at(10, "tap id=home.send").at(13, "tap id=home.send").at(17, "tap id=home.send")
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": dev2})
    assert sigs == []


def test_g3_screen_back_and_forth(tmp_path):
    dev = Dev().at(10, "screen name=home").at(12, "screen name=settings").at(15, "screen name=home")
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert rules(sigs) == ["G3"]
    dev2 = Dev().at(10, "screen name=home").at(12, "screen name=settings").at(25, "screen name=home")
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": dev2})
    assert sigs == []


def test_g4_same_dialog_or_error_twice_in_a_row(tmp_path):
    dev = Dev().at(10, 'err.shown text="PC not found" screen=home').at(20, 'err.shown text="PC not found" screen=home')
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert rules(sigs) == ["G12", "G4"]          # A7 (CO1): G12 lists the error once per session
    dev2 = (Dev().at(10, 'err.shown text="PC not found" screen=home').at(20, 'err.shown text="TV not found" screen=controller')
            .at(30, "dialog name=discard_picks shown=1").at(31, "dialog name=discard_picks choice=keep"))
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": dev2})
    assert rules(sigs) == ["G12", "G12"]


def test_g5_back_that_discarded_picks(tmp_path):
    dev = Dev().at(10, "back screen=picker_send result=discarded_picks").at(20, "back screen=settings result=popped")
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert rules(sigs) == ["G5"]


def test_g6_kill_mid_send_fires_but_background_during_send_does_not(tmp_path):
    killed = (Dev().at(10, "send.start batch=k1 files=50 bytes=5000 pc=PC").at(20, "send.item batch=k1 i=1 name=a.jpg size=100 result=saved")
              .restart(60, "2c3d", "low_memory"))
    _, sigs = run(tmp_path, {"vivo (a3f9)": killed})
    assert "G6" in rules(sigs)
    g6 = [s for s in sigs if s.rule == "G6"][0]
    assert "low_memory" in g6.what and "k1" in g6.what

    bg = (Dev().at(10, "send.start batch=k2 files=50 bytes=5000 pc=PC").at(12, "app.bg")
          .at(40, "send.done batch=k2 sent=50 skipped=0 failed=0 ms=28000").at(50, "app.fg"))
    report, sigs = run(tmp_path / "b", {"vivo (a3f9)": bg})
    assert "G6" not in rules(sigs)
    assert "backgrounded during a send (designed path)" in report


def test_g6_user_exit_and_finished_send_do_not_fire(tmp_path):
    a = Dev().at(10, "send.start batch=k3 files=1 bytes=5 pc=PC").restart(60, "2c3d", "user")
    _, sigs = run(tmp_path, {"vivo (a3f9)": a})
    assert "G6" not in rules(sigs)
    b = (Dev().at(10, "send.start batch=k4 files=1 bytes=5 pc=PC").at(11, "send.done batch=k4 sent=1 skipped=0 failed=0 ms=900")
         .restart(60, "2c3d", "low_memory"))
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": b})
    assert rules(sigs) == ["G12"]                # A7 (CO1): the low-memory end is still listed, not as G6


def test_g6_tv_without_exit_reason_killed_while_playing(tmp_path):
    tv = Dev(layout="tv", session="9c9c", exit_="")
    tv.at(10, "play event=start pos=0").at(11, "play event=first_frame first_frame_ms=900")
    tv.session = "8d8d"
    tv.at(100, "app.start ver=2.1.170 api=28 tz=+05:30 layout=tv")
    _, sigs = run(tmp_path, {"Fire TV (bba0)": tv})
    assert "G6" in rules(sigs)


def test_g7_video_stopped_soon_after_first_frame(tmp_path):
    tv = Dev(layout="tv").at(10, "play event=first_frame first_frame_ms=500").at(14, "play event=stop pos=4000")
    _, sigs = run(tmp_path, {"Fire TV (bba0)": tv})
    assert rules(sigs) == ["G7"]
    tv2 = Dev(layout="tv").at(10, "play event=first_frame first_frame_ms=500").at(40, "play event=stop pos=30000")
    _, sigs = run(tmp_path / "b", {"Fire TV (bba0)": tv2})
    assert sigs == []


def test_g8_waits_longer_than_30_seconds(tmp_path):
    dev = (Dev().at(10, "send.start batch=w1 files=1 bytes=5 pc=PC").at(11, "send.wait batch=w1 reason=pc_not_found")
           .at(80, "send.item batch=w1 i=1 name=a.jpg size=5 result=saved").at(81, "send.done batch=w1 sent=1 skipped=0 failed=0 ms=70000"))
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert rules(sigs) == ["G8"]
    dev2 = (Dev().at(10, "send.start batch=w2 files=1 bytes=5 pc=PC").at(11, "send.wait batch=w2 reason=pc_not_found")
            .at(20, "send.done batch=w2 sent=1 skipped=0 failed=0 ms=9000"))
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": dev2})
    assert sigs == []


def test_g10_permission_refused(tmp_path):
    dev = Dev().at(5, "perm name=media ask=1").at(8, "perm name=media result=denied").at(9, "perm name=battery result=skipped")
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert rules(sigs) == ["G10"]
    # 2.3 Ph48: "All files access" refused is the same; asked by the step, by Settings or by the question after an update
    dev = Dev().at(5, "perm name=all_files ask=1").at(20, "perm name=all_files result=denied").at(60, "perm name=all_files result=skipped")
    report, sigs = run(tmp_path / "files", {"vivo (a3f9)": dev})
    assert rules(sigs) == ["G10"] and "all_files" in report


def test_g11_every_marker_with_30_s_context(tmp_path):
    dev = (Dev().at(5, "screen name=far_before").at(40, "screen name=picker_send").at(60, 'wrong screen=picker_send note="slow"')
           .at(85, "screen name=home").at(200, "screen name=far_after"))
    report, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert rules(sigs) == ["G11"]
    block = report.split("[G11]")[1].split("FACTS TO CHECK")[0]
    assert "slow" in block and "picker_send" in block and "name=home" in block
    assert "far_before" not in block and "far_after" not in block


def test_quiet_log_has_no_signals(tmp_path):
    dev = (Dev(offset=0).at(5, "screen name=home").at(10, "tap id=send screen=picker_send")
           .at(11, "send.start batch=q1 files=2 bytes=2097152 pc=PC")
           .at(13, "send.item batch=q1 i=1 name=a.jpg size=1048576 result=saved")
           .at(15, "send.done batch=q1 sent=2 skipped=0 failed=0 ms=4000").at(20, "tap id=tv screen=home")
           .at(20.5, "screen name=controller"))
    report, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert sigs == []
    assert "sends" in report and "files sent" in report


# ------------------------------------------------------------------ PC lines, inputs, facts

def test_pc_readable_and_batch_lines_are_parsed(tmp_path):
    rows = [pc_row(1, "saved IMG_1.jpg · 4.0 MB in 0.20 s · 20.0 MB/s · taken 2025-11-03 10:15:00 · GPS yes (phone: yes) · original · from vivo V2413"),
            pc_row(2, "already on PC IMG_2.jpg · from vivo V2413"),
            pc_row(3, "batch 3f2a: 2 files · 1 saved · 1 already on PC · 4.0 MB in 2.00 s"),
            pc_row(4, "WARNING IMG_3.jpg: the phone says GPS yes, the file has none"),
            "\t".join([(T0 + timedelta(seconds=5)).strftime("%Y-%m-%d %H:%M:%S.%f")[:-3], "192.168.1.20", "vivo V2413",
                       "POST", "/api/v1/upload?name=IMG_1.jpg", "-", "200", "4194304", "200", "saved IMG_1.jpg", "-"])]
    report, sigs = run(tmp_path, {"vivo (a3f9)": Dev().at(1, "screen name=home")}, rows)
    assert "PC: files saved" in report and "PC: batch summaries" in report and "PC: already on PC" in report
    assert "PC: warnings" in report
    lines = rl.parse_pc_text("A", "\n".join(rows))
    assert [ln.event for ln in lines] == ["pc.event"] * 4 + ["pc.request"]
    assert rl.size_bytes(lines[0].raw) == 4 * (1 << 20)


def test_zip_input_and_duplicate_lines_across_pcs(tmp_path):
    dev = Dev().at(10, "tap id=home.send").at(11, "tap id=home.send").at(12, "tap id=home.send")
    zp = tmp_path / "ferry-logs-20261201-100000.zip"
    with zipfile.ZipFile(str(zp), "w") as zf:
        zf.writestr("vivo V2413 (a3f9)/app-log.txt", dev.text())
        zf.writestr("ferry-log.txt", pc_row(1, "saved A.jpg · 1.0 MB in 0.1 s") + "\n")
    # The same lines also reached a second PC (a folder): de-duplicated by #seq.
    other = write(tmp_path / "pc2", {"vivo V2413 (a3f9)": dev})
    report, sigs = rl.review([str(zp), other])
    assert rules(sigs) == ["G2"]
    devices = rl.build_devices(rl.read_inputs([str(zp), other])[0])
    assert len(devices) == 1 and len(devices[0].lines) == 4


def test_quoted_fields():
    f = rl.parse_fields('text="PC not found — is \\"Ferry\\" open?" screen=home note="" a=b')
    assert f["text"] == 'PC not found — is "Ferry" open?' and f["screen"] == "home" and f["note"] == "" and f["a"] == "b"


def test_facts_to_check_section_from_fixture():
    report, _ = rl.review([os.path.join(FIX, "facts")])
    facts = report.split("FACTS TO CHECK")[1]
    assert "step=1 result=resolved ×1" in facts and "step=none result=shared ×1" in facts
    assert "rotation=90 unapplied=90 view=608x1080" in facts
    assert "dropped=42" in facts
    assert "code=89 ×1" in facts and "dpad_left" not in facts
    assert "action=up result=applied ×1" in facts
    assert "3 runs, interval min 15.0 / median 45.0 / max 45.0 min" in facts
    assert "found=yes ×1, found=no ×2" in facts
    assert "exit=unknown ×1" in facts
    assert "codec=avc max=1920x1080" in facts


def test_real_ci_logs_run_without_error():
    for name in ("ci-phone-run166", "ci-tv-run166"):
        report, sigs = rl.review([os.path.join(FIX, name)])
        assert "DAILY SUMMARY" in report and "SIGNALS (G1–G17)" in report and "FACTS TO CHECK" in report
        assert "events not in the catalogue" not in report
        assert not [s for s in sigs if s.rule in ("G6", "G8", "G9")], [s.what for s in sigs if s.rule in ("G6", "G8", "G9")]


def test_command_line(tmp_path):
    out = tmp_path / "report.txt"
    r = subprocess.run([sys.executable, os.path.join(ROOT, "tools", "review_logs.py"), os.path.join(FIX, "facts"), "--out", str(out)],
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    assert r.returncode == 0, r.stderr
    assert "FERRY LOG REVIEW" in out.read_text(encoding="utf-8")


def test_pc_names_from_ci_folders(tmp_path):
    """CI passes …/<PC>/data/logs for every PC: each PC keeps its own name."""
    for pc in ("A", "B"):
        d = tmp_path / pc / "data" / "logs"
        d.mkdir(parents=True)
        (d / "ferry-log.txt").write_text(pc_row(1, "saved %s.jpg · 1.0 MB in 0.1 s" % pc) + "\n", encoding="utf-8")
    report, _ = rl.review([str(tmp_path / "A" / "data" / "logs"), str(tmp_path / "B" / "data" / "logs")])
    assert "PC A " in report and "PC B " in report


# ------------------------------------------------------------------ A7 (CO1, CO15, CS7)
def test_g12_failures_are_listed_by_name(tmp_path):
    """CO1: failed files, a TV play error, a crash and a PC GPS warning are signals, not only counts."""
    phone = (Dev().at(10, "send.start batch=f1 files=3 bytes=300 pc=PC")
             .at(11, "send.item batch=f1 i=1 name=a.jpg size=100 result=saved")
             .at(12, "send.item batch=f1 i=2 name=b.jpg size=100 result=failed_connectionkeptdropping")
             .at(13, "send.item batch=f1 i=3 name=c.jpg size=100 result=not_sent_disk_full")
             .at(14, "send.done batch=f1 sent=1 skipped=0 failed=2 ms=4000")
             .at(20, "app.crash thread=main ex=java.lang.IllegalStateException msg=boom at=a.b.C.d:12")
             .restart(30, "2c3d", "crash"))
    tv = Dev(layout="tv", session="9c9c")
    tv.at(40, "play event=start pos=0 name=film.mp4").at(41, "play event=error pos=0 error=ERROR_CODE_DECODER_INIT_FAILED")
    tv.at(42, 'err.shown text="This TV can\'t play this video" screen=tv_player')
    rows = [pc_row(5, "WARNING b.jpg: the phone says GPS yes, the file has no GPS")]
    report, sigs = run(tmp_path, {"vivo (a3f9)": phone, "Fire TV (bba0)": tv}, rows)
    g12 = [s.what for s in sigs if s.rule == "G12"]
    assert any("b.jpg" in w and "failed_" in w for w in g12)
    assert any("c.jpg" in w and "not_sent_disk_full" in w for w in g12)
    assert any("IllegalStateException" in w for w in g12)
    assert any("exit=crash" in w for w in g12)
    assert any("ERROR_CODE_DECODER_INIT_FAILED" in w for w in g12)
    assert any("can't play" in w for w in g12)
    assert any(w.startswith("WARNING b.jpg") for w in g12)
    assert "G12" in report


def test_g12_quiet_on_a_good_send(tmp_path):
    ok = (Dev().at(10, "send.start batch=g1 files=2 bytes=200 pc=PC")
          .at(11, "send.item batch=g1 i=1 name=a.jpg size=100 result=saved")
          .at(12, "send.item batch=g1 i=2 name=b.jpg size=100 result=already_on_pc")
          .at(13, "send.done batch=g1 sent=1 skipped=1 failed=0 ms=900"))
    _, sigs = run(tmp_path, {"vivo (a3f9)": ok})
    assert sigs == []


def test_o11_tv_video_that_never_starts(tmp_path):
    tv = Dev(layout="tv", session="9c9c").at(10, "play event=start pos=0").at(60, "screen name=tv_home")
    _, sigs = run(tmp_path, {"Fire TV (bba0)": tv})
    assert any(s.rule == "G1" and "O11" in s.what for s in sigs)


def test_g2_g3_skip_remote_repeats_and_a_quick_preview(tmp_path):
    """CO15: volume / +10 s pressed several times and long-press preview → Back are normal use."""
    dev = (Dev().at(10, "tap id=controller.volume_up").at(11, "tap id=controller.volume_up").at(12, "tap id=controller.volume_up")
           .at(13, "tap id=controller.fwd10").at(14, "tap id=controller.fwd10").at(15, "tap id=controller.fwd10")
           .at(20, "screen name=picker_send").at(22, "screen name=preview").at(25, "screen name=picker_send"))
    _, sigs = run(tmp_path, {"vivo (a3f9)": dev})
    assert sigs == []


def test_folder_with_its_own_zip_is_not_counted_twice(tmp_path):
    """CS7: a logs folder holds the loose files and the Z zips made from them; the zip is skipped then."""
    import io
    import contextlib
    sys.path.insert(0, os.path.join(ROOT, "pc"))
    import ferry  # noqa: E402
    logs = write(tmp_path, {"vivo (a3f9)": Dev().at(1, "screen name=home")}, [pc_row(1, "saved A.jpg · 1.0 MB in 0.1 s")])
    with contextlib.redirect_stdout(io.StringIO()):
        ferry.zip_logs(logs)
    _, pcs = rl.read_inputs([logs])
    assert sum(len(v) for v in pcs.values()) == 1


def test_prefix_patterns_in_outcome_specs():
    """2.2 catalogue part 2: ``tap id=fs_*`` → ``fs.* result`` (a trailing ``*`` matches by prefix)."""
    spec = rl.Spec("fs.* result")
    tap = rl.Spec("tap id=fs_*")
    mk = lambda ev, rest: rl.parse_device_text("vivo (a3f9)", "%s #1 s=7f3a %s %s" % (
        T0.strftime("%Y-%m-%d %H:%M:%S.%f")[:-3], ev, rest))[0]
    assert tap.matches(mk("tap", "id=fs_open screen=pc")) and not tap.matches(mk("tap", "id=send"))
    assert spec.matches(mk("fs.list", "root=drive depth=1 ms=40 result=ok"))
    assert not spec.matches(mk("fs.list", "root=drive depth=1 ms=40")) and not spec.matches(mk("tab", "result=ok"))
    assert rl.Spec("tap id=send").matches(mk("tap", "id=send")) and not rl.Spec("tap id=send").matches(mk("tap", "id=sendx"))


# ------------------------------------------------------------------ 2.2 PC events (Ph21a, CP235)

def test_g13_pc_hash_mismatch_twice_for_one_file(tmp_path):
    rows = [pc_row(1, "verify dir=up result=mismatch name=IMG_9.jpg size=4000 · from vivo V2413"),
            pc_row(2, "verify dir=up result=mismatch name=IMG_8.jpg size=10 · from vivo V2413"),
            pc_row(3, "verify dir=up result=mismatch name=IMG_9.jpg size=4000 · from vivo V2413")]
    report, sigs = run(tmp_path, {"vivo (a3f9)": Dev().at(1, "screen name=home")}, rows)
    g13 = [s for s in sigs if s.rule == "G13"]
    assert len(g13) == 1 and "IMG_9.jpg" in g13[0].what


def test_g14_refused_from_home_peers_over_20_per_hour(tmp_path):
    host = [pc_row(i, "refused peer=192.168.1.30 server=pc reason=origin") for i in range(21)]
    foreign = [pc_row(30 + i, "refused peer=192.168.9.9 server=pc reason=not_home_network") for i in range(40)]
    report, sigs = run(tmp_path, {"vivo (a3f9)": Dev().at(1, "screen name=home")}, host + foreign)
    g14 = [s for s in sigs if s.rule == "G14"]
    assert len(g14) == 1 and "192.168.1.30" in g14[0].what       # not_home_network peers never count


def test_g14_counts_the_rate_limited_count_field(tmp_path):
    """A rate-limited line ``count=N`` stands for N refusals before it plus itself."""
    for count, expect in ((19, ["G14"]), (18, [])):                # 1 + (count + 1) refusals
        rows = [pc_row(1, "refused peer=192.168.1.31 server=pc reason=host"),
                pc_row(2, "refused peer=192.168.1.31 server=pc reason=host count=%d" % count)]
        _, sigs = run(tmp_path / str(count), {"vivo (a3f9)": Dev().at(1, "screen name=home")}, rows)
        assert [s.rule for s in sigs if s.rule == "G14"] == expect


# ------------------------------------------------------------------ 2.2 phone/TV events (Ph21b, CP235)

def test_g14_device_refused_from_home_peers_over_20_per_hour(tmp_path):
    """The TV's own servers refuse a home-network peer (a web page on the phone: reason=origin) > 20× an hour."""
    tv = Dev(layout="tv")
    for i in range(21):
        tv.at(1 + i, "refused server=tv peer=192.168.1.40 reason=origin")
    for i in range(40):                                            # foreign peers never count
        tv.at(30 + i, "refused server=discovery peer=192.168.7.7 reason=not_home_network")
        tv.at(30 + i, "refused server=tv peer=::1 reason=ipv6")
    _, sigs = run(tmp_path, {"Fire TV (b7c1)": tv}, [])
    g14 = [s for s in sigs if s.rule == "G14"]
    assert len(g14) == 1 and "192.168.1.40" in g14[0].what and "Fire TV" in g14[0].what


def test_g14_device_counts_the_rate_limited_count_field(tmp_path):
    for count, expect in ((19, ["G14"]), (18, [])):
        tv = Dev(layout="tv").at(1, "refused server=tv peer=192.168.1.41 reason=host") \
            .at(2, "refused server=tv peer=192.168.1.41 reason=host count=%d" % count)
        _, sigs = run(tmp_path / str(count), {"Fire TV (b7c1)": tv}, [])
        assert [s.rule for s in sigs if s.rule == "G14"] == expect


def test_g14_device_window_is_one_hour(tmp_path):
    tv = Dev(layout="tv")
    for i in range(21):
        tv.at(i * 200, "refused server=cast peer=192.168.1.42 reason=origin")   # 21 over 4000 s
    _, sigs = run(tmp_path, {"vivo (a3f9)": tv}, [])
    assert not [s for s in sigs if s.rule == "G14"]


# ------------------------------------------------------------------ 2.2 phone verify / APK check (Ph21c, CP235)

def test_g13_device_verify_mismatch_twice_for_one_item(tmp_path):
    ph = Dev().at(1, "verify dir=up result=mismatch size=4000 name=IMG_9.jpg") \
        .at(2, "verify dir=up result=mismatch size=10 name=IMG_8.jpg") \
        .at(3, "verify dir=up result=retry_ok size=10") \
        .at(4, "verify dir=up result=mismatch size=4000 name=IMG_9.jpg") \
        .at(5, "verify dir=up result=failed size=4000 name=IMG_9.jpg")
    _, sigs = run(tmp_path, {"vivo (a3f9)": ph}, [])
    g13 = [s for s in sigs if s.rule == "G13"]
    assert len(g13) == 1 and "IMG_9.jpg" in g13[0].what and "vivo" in g13[0].what


def test_g13_device_one_mismatch_is_no_signal(tmp_path):
    ph = Dev().at(1, "verify dir=up result=mismatch size=4000 name=IMG_9.jpg").at(2, "verify dir=up result=retry_ok size=4000")
    _, sigs = run(tmp_path, {"vivo (a3f9)": ph}, [])
    assert not [s for s in sigs if s.rule == "G13"]


def test_g17_apk_signature_mismatch(tmp_path):
    tv = Dev(layout="tv").at(1, "update.apk signature=ok version=20190").at(2, "update.apk signature=mismatch")
    _, sigs = run(tmp_path, {"Fire TV (b7c1)": tv}, [])
    g17 = [s for s in sigs if s.rule == "G17"]
    assert len(g17) == 1 and "Fire TV" in g17[0].what


def test_g13_device_download_mismatch_twice(tmp_path):
    """Ph21c: PC → phone downloads log `verify dir=down` (DownloadQueue); two mismatches of one file = G13."""
    ph = Dev().at(1, "verify dir=down result=mismatch size=900 name=report.pdf") \
        .at(2, "verify dir=down result=mismatch size=900 name=report.pdf") \
        .at(3, "verify dir=down result=failed size=900 name=report.pdf")
    _, sigs = run(tmp_path, {"vivo (a3f9)": ph}, [])
    g13 = [s for s in sigs if s.rule == "G13"]
    assert len(g13) == 1 and "report.pdf" in g13[0].what and "down" in g13[0].what


def test_g17_not_for_unreadable_or_older(tmp_path):
    """Ph21c (M214): an unreadable APK or an older Ferry is refused and logged, but is not the G17 signal."""
    ph = Dev().at(1, "update.apk signature=unreadable result=refused api=34") \
        .at(2, "update.apk signature=ok version=20100 result=refused why=older api=34")
    _, sigs = run(tmp_path, {"vivo (a3f9)": ph}, [])
    assert not [s for s in sigs if s.rule == "G17"]


# ------------------------------------------------------------------ 2.2 no false "not found" (Ph23, B19, CP235)

def test_b19_not_found_after_10_s_is_no_signal(tmp_path):
    ph = Dev().at(1, "tab name=pc from=send").at(12, "not_found kind=pc name=Family-PC unreachable_s=10") \
        .at(30, "not_found kind=tv name=Fire-TV unreachable_s=11")
    _, sigs = run(tmp_path, {"vivo (a3f9)": ph}, [])
    assert not [s for s in sigs if "not found" in s.what]


def test_b19_not_found_too_early_is_g12(tmp_path):
    ph = Dev().at(1, "not_found kind=tv name=Fire-TV unreachable_s=3")
    _, sigs = run(tmp_path, {"vivo (a3f9)": ph}, [])
    g12 = [s for s in sigs if s.rule == "G12" and "not found" in s.what]
    assert len(g12) == 1 and "Fire-TV" in g12[0].what and "3 s" in g12[0].what


# ------------------------------------------------------------------ 2.2 shared photos and location (Ph24b, CP235)

def test_b11_gps_removed_counted_in_summary_and_facts(tmp_path):
    """Design §11: `share.resolve gps=removed` is counted in the daily summary; the facts list shows how shared items
    were read (uri_shape / typed / require_original / gps); 2.1-style lines without `gps=` don't count."""
    ph = Dev().at(1, "share.resolve step=1 result=original uri_shape=/external_primary/file/#### typed=image "
                     "require_original=ok gps=yes") \
        .at(2, "share.resolve step=typed_unavailable result=as_shared uri_shape=/external_primary/file/#### "
               "typed=unavailable require_original=n/a direct=failed:UnsupportedOperationException gps=removed") \
        .at(3, "share.resolve step=typed_unavailable result=as_shared uri_shape=/external_primary/file/#### "
               "typed=unavailable require_original=n/a direct=failed:UnsupportedOperationException gps=removed") \
        .at(4, "share.resolve step=3 result=original candidates=1")
    report, sigs = run(tmp_path, {"vivo (a3f9)": ph}, [])
    assert sigs == []
    assert "shared photos without location (B11)" in report
    line = [l for l in report.splitlines() if "shared photos without location (B11)" in l][0]
    assert "2" in line
    facts = report.split("FACTS TO CHECK")[1]
    assert "typed=unavailable require_original=n/a gps=removed ×2" in facts
    assert "typed=image require_original=ok gps=yes ×1" in facts


def test_b12_pc_batch_without_location_counted(tmp_path):
    rows = [pc_row(1, "batch 3f2a: 3 files · 3 saved · 0 already on PC · 2 without location · 4.0 MB in 2.00 s"),
            pc_row(2, "batch 3f2b: 1 file · 1 saved · 0 already on PC · 1 without location · 1.0 MB in 1.00 s"),
            pc_row(3, "batch 3f2c: 1 file · 1 saved · 0 already on PC · 1.0 MB in 1.00 s")]
    report, _ = run(tmp_path, {"vivo (a3f9)": Dev()}, rows)
    line = [l for l in report.splitlines() if "PC: files without location (B12)" in l]
    assert line and "3" in line[0]


def test_no_location_lines_without_loss(tmp_path):
    ph = Dev().at(1, "share.resolve step=1 result=original typed=image require_original=ok gps=yes")
    report, _ = run(tmp_path, {"vivo (a3f9)": ph}, [pc_row(2, "batch 1: 1 file · 1 saved · 0 already on PC · 1 B in 1.00 s")])
    assert "without location (B11)" not in report and "files without location (B12)" not in report


# ------------------------------------------------------------------ 2.2 Send tab picks (Ph24a, CP235)

def test_ph24a_back_clear_without_undo_is_g5(tmp_path):
    """M233: Back in selection mode clears the picks with a 5 s Undo. No Undo → G5 (picks thrown away by Back);
    an Undo within the window, ✕ (src=clear) and a started send (src=send) are no signal. select.mode / preview
    lines are plain facts (no rule)."""
    lost = (Dev().at(1, "select.mode state=on via=longpress").at(1, "pick op=add count=1 n=1 src=grid")
            .at(3, "pick op=range count=7 n=6 src=grid").at(5, "preview event=open index=3 kind=photo")
            .at(8, "preview event=close index=4").at(10, "pick op=clear count=0 n=7 src=back")
            .at(10, "select.mode state=off via=back"))
    _, sigs = run(tmp_path / "a", {"vivo (a3f9)": lost}, [])
    g5 = [s for s in sigs if s.rule == "G5"]
    assert len(g5) == 1 and "7 picks" in g5[0].what

    kept = (Dev().at(1, "pick op=add count=2 n=1 src=grid").at(10, "pick op=clear count=0 n=2 src=back")
            .at(13, "pick op=undo count=2 n=2 src=back").at(20, "pick op=clear count=0 n=2 src=clear")
            .at(30, "pick op=add count=1 n=1 src=preview").at(31, "pick op=clear count=0 n=1 src=send"))
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": kept}, [])
    assert not [s for s in sigs if s.rule == "G5"]
    assert not [s for s in sigs if s.rule == "G3"]


# ------------------------------------------------------------------ 2.2 PC program (Ph26a, CP235)

def test_pc_program_failures_are_g12(tmp_path):
    rows = [pc_row(1, "tray action=start result=ok"),
            pc_row(2, "tray action=quit result=cancelled busy=yes"),
            pc_row(3, "window action=open via=edge"),
            pc_row(4, "runkey result=set"),
            pc_row(5, "instance found=2.2.250 action=open_window"),
            pc_row(6, "tray action=start result=failed why=OSError"),
            pc_row(7, "window action=open via=failed"),
            pc_row(8, "runkey result=failed")]
    _, sigs = run(tmp_path, {"vivo (a3f9)": Dev().at(1, "screen name=home")}, rows)
    g12 = [s.what for s in sigs if s.rule == "G12"]
    assert len(g12) == 3
    assert "the tray icon" in g12[0] and "the Ferry window" in g12[1] and "Start with Windows" in g12[2]


# ------------------------------------------------------------------ 2.2 Ph26b (CP235): zip layout + launcher.log
def test_installed_22_pc_is_not_named_ferry_and_launcher_log_is_read(tmp_path):
    """An installed 2.2 PC keeps ferry-log.txt in …/Ferry/data/logs and launcher.log in …/Ferry/data: both are the
    same PC, never named "Ferry"; a rollback and a failed start are G12, a good start is quiet."""
    data = tmp_path / "Local" / "Ferry" / "data"
    (data / "logs").mkdir(parents=True)
    (data / "logs" / "ferry-log.txt").write_text("\n".join([
        pc_row(1, "Ferry 2.2.214 started (port 8765, Python 3.14.10)"),
        pc_row(2, "update.start_check info=ok udp=ok tray=ok"),
        pc_row(9, "update.start_check info=ok udp=failed tray=failed")]) + "\n", encoding="utf-8")
    (data / "launcher.log").write_text("\n".join([
        pc_row(0, "launcher result=ok app=app-2.2.214"),
        pc_row(5, "update step=launch result=rolled_back reason=no_marker from=app-2.2.250 to=app-2.2.214"),
        pc_row(8, "launcher result=failed reason=exited_1 app=app-2.2.214"),
        pc_row(10, "update step=take_over result=ok from=2.2.210 to=2.2.214"),
        pc_row(11, "update step=take_over result=failed from=2.2.211 to=2.2.214")]) + "\n", encoding="utf-8")
    report, sigs = rl.review([str(tmp_path / "Local")])
    assert "PC Ferry" not in report and "PC PC" in report
    g12 = [s.what for s in sigs if s.rule == "G12"]
    assert any("app-2.2.250 didn't start, Ferry went back to app-2.2.214 (no_marker)" in w for w in g12)
    assert any("starting Ferry" in w and "exited_1" in w for w in g12)
    assert [w for w in g12 if "take over" in w] == [
        "PC program: 2.2.214 couldn't take over from the older Ferry 2.2.211 that was still running"]     # B7 (CX1)
    assert any("didn't start completely" in w and "tray=failed" in w for w in g12)
    assert not any("result=ok" in w or "info=ok udp=ok tray=ok" in w for w in g12)


def test_ph26c_install_step_rows(tmp_path):
    """Ph26c (M207/M248, CP235): setup_win.py's `pc.setup` rows in launcher.log - a failed install/update/shortcut is
    G12, ok and already_installed are quiet."""
    data = tmp_path / "Local" / "Ferry" / "data"
    data.mkdir(parents=True)
    (data / "launcher.log").write_text("\n".join([
        pc_row(0, "pc.setup step=install result=ok app=app-2.2.300"),
        pc_row(1, "pc.setup step=shortcuts result=ok"),
        pc_row(2, "pc.setup step=manual_update result=already_installed have=app-2.2.300 zip=app-2.2.300"),
        pc_row(3, "pc.setup step=manual_update result=failed reason=still_running"),
        pc_row(4, "pc.setup step=shortcuts result=failed"),
        pc_row(5, "pc.setup step=migrate result=found count=1"),
        pc_row(6, "migrate result=ok items=3"),
        pc_row(7, "migrate result=failed"),
        pc_row(8, "net.hint shown=public_network")]) + "\n", encoding="utf-8")
    report, sigs = rl.review([str(tmp_path / "Local")])
    g12 = [s.what for s in sigs if s.rule == "G12"]
    assert len(g12) == 4 and sum("setting up Ferry" in w for w in g12) == 2
    assert any("phones couldn't reach this PC (Wi-Fi set to Public)" in w for w in g12)
    assert any("copying the old Ferry's settings" in w for w in g12)
    assert any("still_running" in w for w in g12) and any("shortcuts" in w for w in g12)


def test_ph31_update_rows(tmp_path):
    """Ph31 (design §11, CP235): an update that failed its check is G16; one that couldn't be unpacked or started is
    G12; checks (newer/current/no release/offline), a good verify and swap, and window/tray clicks are quiet."""
    data = tmp_path / "Local" / "Ferry" / "data"
    (data / "logs").mkdir(parents=True)
    (data / "logs" / "ferry-log.txt").write_text("\n".join([
        pc_row(0, "update step=check result=no_release why=start"),
        pc_row(1, "update step=check result=offline why=daily"),
        pc_row(2, "update step=check result=newer version=2.2.300 digest=yes why=now"),
        pc_row(3, "window action=check_updates"),
        pc_row(4, "tray action=check_updates"),
        pc_row(5, "update step=verify result=failed reason=sums version=2.2.300"),
        pc_row(6, "update step=download result=failed reason=offline version=2.2.300"),
        pc_row(7, "update step=stage result=failed reason=zip version=2.2.301"),
        pc_row(8, "update step=verify result=ok version=2.2.302 digest=yes"),
        pc_row(9, "update step=swap result=ok from=2.2.291 to=2.2.302")]) + "\n", encoding="utf-8")
    report, sigs = rl.review([str(tmp_path / "Local")])
    g16 = [s.what for s in sigs if s.rule == "G16"]
    g12 = [s.what for s in sigs if s.rule == "G12"]
    assert g16 == ["PC update 2.2.300 failed its check (sums)"]
    assert g12 == ["PC program: the update to 2.2.301 couldn't be unpacked (zip)"]


def test_ph33_thumb_rows(tmp_path):
    """Ph33 (§8.4, CP235): a worker killed after a hang or a crash is quiet (that file shows its icon); the worker
    switched off after repeated failures is G12; thumb request outcomes (404 = icon) are no signal."""
    data = tmp_path / "Local" / "Ferry" / "data"
    (data / "logs").mkdir(parents=True)
    (data / "logs" / "ferry-log.txt").write_text("\n".join([
        pc_row(0, "thumb ms=5000 result=timeout"),
        pc_row(1, "thumb ms=0 result=crash"),
        pc_row(2, "thumb ms=0 result=off")]) + "\n", encoding="utf-8")
    report, sigs = rl.review([str(tmp_path / "Local")])
    g12 = [s.what for s in sigs if s.rule == "G12"]
    assert g12 == ["PC program: photo thumbnails switched off for 10 min (the thumbnail helper kept failing; "
                   "icons shown instead)"]


def test_pc_names_of_21_layout_and_ci_folders_unchanged():
    assert rl._pc_name_for(["Family-PC", "data", "logs", "ferry-log.txt"]) == "Family-PC"
    assert rl._pc_name_for(["Ferry", "logs", "ferry-log.txt"]) == "Ferry"           # a 2.1 unzipped folder
    assert rl._pc_name_for(["Users", "x", "AppData", "Local", "Ferry", "data", "logs", "ferry-log.txt"]) == "PC"
    assert rl._pc_name_for(["Local", "Ferry", "data", "launcher.log"]) == "PC"
    assert rl.classify(["Ferry", "data", "launcher.log"]) == "pc"


# ------------------------------------------------------------------ 2.2 PC explorer (Ph27a, CP235)

def test_ph27a_fs_events(tmp_path):
    """B20: fs.list / fs.open / fs.search / fs.save. A failed Save to phone (not_intact, not_checked, …) and a failed
    folder or search are G12; ok and cancelled saves are no signal; O13: a tap id=fs_* needs an fs.* result in 5 s."""
    ok = (Dev().at(1, "tap id=fs_root screen=pc").at(2, "fs.list root=T depth=0 entries=7 ms=40 result=ok")
          .at(3, "tap id=fs_folder screen=pc_folder").at(3, "fs.list root=T depth=1 entries=2 ms=12 result=ok")
          .at(4, "fs.open root=T depth=2 kind=pdf result=ok")
          .at(5, "tap id=fs_search screen=pc_folder").at(6, "fs.search root=T depth=1 results=2 ms=80 result=ok")
          .at(9, "fs.save kind=photo size=200000 result=ok verified=yes")
          .at(12, "fs.save kind=pdf size=500 result=cancelled verified=no").at(30, "app.bg"))
    _, sigs = run(tmp_path / "a", {"vivo (a3f9)": ok}, [])
    assert not [s for s in sigs if s.rule in ("G1", "G12")], sigs

    bad = (Dev().at(1, "fs.save kind=video size=3000 result=not_intact verified=no")
           .at(2, "fs.list root=T depth=3 ms=9 result=failed").at(3, "tap id=fs_folder screen=pc_folder")
           .at(30, "app.bg"))
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": bad}, [])
    g12 = [s.what for s in sigs if s.rule == "G12"]
    assert any("Save to phone failed (not_intact" in w for w in g12), g12
    assert any("folder list failed (root" in w for w in g12), g12
    assert [s for s in sigs if s.rule == "G1" and "O13" in s.what], sigs


def test_ph27b_dest_events(tmp_path):
    """B20 (Ph27b): O12 tap id=send_here needs a dest result in 2 s; fs.mkdir failed is G12; dest fallback is fine."""
    ok = (Dev().at(1, "tap id=new_folder screen=send").at(2, "fs.mkdir result=ok")
          .at(3, "tap id=send_here screen=send").at(3, "dest root=T depth=2 result=chosen")
          .at(5, "dest root=T depth=2 result=fallback fallback=inbox reason=gone").at(30, "app.bg"))
    _, sigs = run(tmp_path / "a", {"vivo (a3f9)": ok}, [])
    assert not [s for s in sigs if s.rule in ("G1", "G12")], sigs

    bad = (Dev().at(1, "fs.mkdir result=failed").at(3, "tap id=send_here screen=send").at(30, "app.bg"))
    _, sigs = run(tmp_path / "b", {"vivo (a3f9)": bad}, [])
    assert any("making a PC folder failed" in s.what for s in sigs if s.rule == "G12"), sigs
    assert [s for s in sigs if s.rule == "G1" and "O12" in s.what], sigs


def test_ph28a_card_ok(tmp_path):
    """B20 (Ph28a): O16 tap id=tv_explorer.item needs card.ok in 2 s; card.ok that opened/showed nothing is G12."""
    ok = (Dev().at(1, "tap id=tv_explorer.item screen=tv_explorer").at(1, "card.ok kind=folder opened=tv_explorer")
          .at(4, "tap id=tv_explorer.item screen=tv_explorer").at(4, "card.ok kind=apk shown=message").at(30, "app.bg"))
    _, sigs = run(tmp_path / "a", {"tv (b1c2)": ok}, [])
    assert not [s for s in sigs if s.rule in ("G1", "G12")], sigs

    bad = (Dev().at(1, "card.ok kind=video").at(3, "tap id=tv_explorer.item screen=tv_explorer").at(30, "app.bg"))
    _, sigs = run(tmp_path / "b", {"tv (b1c2)": bad}, [])
    assert any("OK on a video tile showed nothing" in s.what for s in sigs if s.rule == "G12"), sigs
    assert [s for s in sigs if s.rule == "G1" and "O16" in s.what], sigs


# ------------------------------------------------------------------ 2.2 frame step time (Ph29a, CP235)

def test_frame_step_p90_in_facts(tmp_path):
    """R22 [uncertain]: the back-step time on the stick is judged from `frame dir= ms=` lines: per TV and direction
    count / median / p90 / max, p90 above the 400 ms badge time marked; no signal."""
    tv = Dev(layout="tv")
    for i, ms in enumerate([120, 150, 900, 300, 310, 320, 330, 340, 350, 1500]):
        tv.at(10 + i, "frame dir=-1 ms=%d" % ms)
    for i in range(5):
        tv.at(30 + i, "frame dir=1 ms=40")
    report, sigs = run(tmp_path, {"Fire-TV (77aa)": tv}, [])
    assert sigs == []
    facts = report.split("FACTS TO CHECK")[1]
    assert "Fire-TV (77aa) back: 10 steps, median 330 / p90 900 / max 1500 ms — p90 over 400 ms" in facts
    assert "Fire-TV (77aa) forward: 5 steps, median 40 / p90 40 / max 40 ms\n" in facts + "\n"
    quiet, _ = run(tmp_path / "q", {"Fire-TV (77aa)": Dev(layout="tv")}, [])
    assert "frame steps on the TV" in quiet and "back:" not in quiet.split("frame steps on the TV")[1]


def test_speed_and_loop_in_facts(tmp_path):
    """Ph29a (CP235, B357): `speed` and `loop` results per device in the facts (passthrough is R23's uncertain
    case); no signal."""
    tv = Dev(layout="tv")
    tv.at(10, "speed value=1.5 result=applied src=phone")
    tv.at(11, "speed value=1.5 result=passthrough src=phone")
    tv.at(12, "loop op=marks a_ms=2000 b_ms=2500 result=loop_too_short")
    tv.at(13, "loop op=marks a_ms=2000 b_ms=4000 result=applied")
    tv.at(40, "loop op=ended jumps=7 why=clear")
    report, sigs = run(tmp_path, {"Fire-TV (77aa)": tv}, [])
    assert sigs == []
    facts = report.split("FACTS TO CHECK")[1]
    assert "Fire-TV (77aa) speed 1.5× → passthrough ×1" in facts
    assert "Fire-TV (77aa) speed 1.5× → applied ×1" in facts
    assert "Fire-TV (77aa) loop marks → loop_too_short ×1" in facts
    assert "Fire-TV (77aa) loop ended after 7 jumps (clear) ×1" in facts


def test_slider_in_facts(tmp_path):
    """Ph29b (CP235, B360): `slider` gestures per device and mode in the facts, with the unchanged ones; no signal."""
    ph = Dev()
    ph.at(10, "slider mode=volume start=7 end=9")
    ph.at(11, "slider mode=volume start=9 end=9")
    ph.at(12, "slider mode=zoom start=1.0 end=2.3")
    report, sigs = run(tmp_path, {"Pixel (12ab)": ph}, [])
    assert sigs == []
    facts = report.split("FACTS TO CHECK")[1]
    assert "Pixel (12ab) volume gestures ×2" in facts
    assert "Pixel (12ab) volume unchanged ×1" in facts
    assert "Pixel (12ab) zoom gestures ×1" in facts


def test_front_rows_in_facts(tmp_path):
    """Ph29c (CP235): `front` results per device with api / overlay (Fire OS 8 [uncertain] is judged from them),
    `remote_needed` reasons and `standby` start/stop in the facts; `blocked` is the designed fallback, no signal."""
    tv = Dev(layout="tv")
    tv.at(5, "standby state=start reason=activity")
    tv.at(10, "front result=ok api=28 overlay=false ms=420")
    tv.at(20, "front result=blocked api=30 overlay=false ms=1500")
    tv.at(20, "remote_needed reason=overlay_perm")
    tv.at(60, "standby state=stop reason=switch")
    ph = Dev()
    ph.at(9, "front result=ok ms=600")
    report, sigs = run(tmp_path, {"Fire-TV (77aa)": tv, "Pixel (12ab)": ph}, [])
    assert sigs == []
    facts = report.split("FACTS TO CHECK")[1]
    assert "Fire-TV (77aa) front → blocked (api 30, overlay false) ×1" in facts
    assert "Fire-TV (77aa) front → ok (api 28, overlay false) ×1" in facts
    assert "Fire-TV (77aa) remote needed: overlay_perm ×1" in facts
    assert "Fire-TV (77aa) standby start (activity) ×1" in facts
    assert "Fire-TV (77aa) standby stop (switch) ×1" in facts
    assert "Pixel (12ab) front → ok (api ?, overlay ?) ×1" in facts


def test_tv_open_rows_and_failures(tmp_path):
    """Ph35 (CP235, X2): `tv.open` in the facts; one the TV did not take is G12, a cancelled one is not."""
    ph = Dev()
    ph.at(10, "tap id=pc.tv screen=pc_folder")
    ph.at(11, "tv.open from=pc kind=photos items=210 cut=yes result=applied")
    ph.at(20, "tv.open from=pc kind=video items=3 cut=no result=ignored:not_in_front")
    ph.at(30, "tv.open from=send result=cancelled")
    report, sigs = run(tmp_path, {"Pixel (12ab)": ph}, [])
    assert [s.rule for s in sigs] == ["G12"]
    facts = report.split("FACTS TO CHECK")[1]
    assert "Pixel (12ab) pc tab photos → applied (list cut) ×1" in facts
    assert "Pixel (12ab) pc tab video → ignored:not_in_front ×1" in facts
    assert "Pixel (12ab) send tab - → cancelled ×1" in facts


# ------------------------------------------------------------------ 2.2 books on the TV (Ph30, CP235)

def test_ph45_device_gone_and_wrong_device(tmp_path):
    """2.3 Ph45: `device event=gone in_use=yes` is G12, `in_use=no` isn't; `wrong_device` is counted in the summary."""
    d = (Dev().at(1, "device event=list n=2").at(2, "device event=gone id=aaaa type=phone in_use=no")
         .at(3, "device event=wrong_device id=aaaa type=pc").at(4, "device event=gone id=aaaa type=phone in_use=yes"))
    text, sigs = run(tmp_path, {"vivo (a3f9)": d}, [])
    assert [s.rule for s in sigs] == ["G12"] and "a phone stopped answering" in sigs[0].what
    assert "another device at an address (nothing sent to it)" in text


def test_ph47_receiving_and_closed(tmp_path):
    """2.3 Ph47: `recv event=failed` is G12; arrived files and a Ferry closed in the middle are counted in the summary."""
    d = (Dev().at(1, "peer.serve event=open").at(2, "recv event=start from=pc n=3").at(3, "recv event=failed from=pc reason=cut")
         .at(9, "recv event=done from=pc n=2 ms=7000 date_kept=yes").at(20, "peer.serve event=closed why=left in_use=no")
         .at(30, "peer.serve event=open").at(40, "peer.serve event=closed why=screen_off in_use=yes")
         .at(50, "peer.serve event=finish n=1"))
    text, sigs = run(tmp_path, {"vivo (a3f9)": d}, [])
    assert [s.rule for s in sigs] == ["G12"] and "a file from a pc didn't arrive" in sigs[0].what and "cut" in sigs[0].what
    assert "a device went away, or Ferry was closed, in the middle" in text and "files received from other devices" in text


def test_ph42_shortcuts_the_pc_cannot_read(tmp_path):
    """2.3 Ph42: `unreadable` and `windows_item` are counted in the summary; a refused shortcut is no failure."""
    rows = [pc_row(i, "shortcut result=" + r) for i, r in enumerate(["ok", "unreadable", "program", "windows_item", "closed"])]
    text, sigs = run(tmp_path, {}, rows)
    assert sigs == [] and re.search(r"PC: shortcuts Ferry can't read\D*2\b", text), text


def test_book_rows_and_g15(tmp_path):
    """Ph30 (M218(5), M241): `tap id=book_open` needs `book event=open result=` within 10 s (O14 → G15); an open
    with another result than ok is G15; a page that couldn't be shown is G12; the facts count opens and pages."""
    ok = (Dev(layout="tv").at(1, "tap id=book_open screen=tv_book").at(3, "book event=open result=ok size=9000 chapters=3")
          .at(5, "book event=page spine=0 pct=10").at(6, "book event=zoom zoom=120 src=remote")
          .at(9, "book event=close spine=0 pct=10").at(40, "app.bg"))
    report, sigs = run(tmp_path / "a", {"Fire-TV (77aa)": ok}, [])
    assert not [s for s in sigs if s.rule in ("G1", "G12", "G15")], sigs
    facts = report.split("FACTS TO CHECK")[1]
    assert "Fire-TV (77aa) book open → ok ×1" in facts
    assert "Fire-TV (77aa) book pages turned ×1" in facts
    assert "Fire-TV (77aa) book text size changed ×1" in facts

    bad = (Dev(layout="tv").at(1, "tap id=book_open screen=tv_book").at(2, "book event=open result=drm size=10 chapters=")
           .at(20, "tap id=book_open screen=tv_book")
           .at(40, "tap id=book_open screen=tv_book").at(41, "book event=open result=ok size=9 chapters=1")
           .at(42, "book event=page result=renderer_gone spine=0").at(70, "app.bg"))
    report, sigs = run(tmp_path / "b", {"Fire-TV (77aa)": bad}, [])
    g15 = [s for s in sigs if s.rule == "G15"]
    assert any("did not open" in s.what and "drm" in s.what for s in g15), sigs
    assert any("O14" in s.what for s in g15), sigs
    assert not [s for s in sigs if s.rule == "G1" and "O14" in s.what], sigs
    assert any("book page couldn't be shown" in s.what and "renderer_gone" in s.what for s in sigs if s.rule == "G12"), sigs


def test_ph57_a_file_that_cannot_be_shown(tmp_path):
    """2.3 Ph57: `preview event=failed` is G12; opening and closing one, and turning its pages, is nothing."""
    d = (Dev().at(1, "tap id=pc.file screen=pc_folder").at(2, "preview event=open kind=pdf").at(3, "preview event=failed kind=pdf reason=hash")
         .at(9, "preview event=close kind=pdf").at(20, "preview event=open kind=book").at(21, "book event=open result=ok kind=book size=9000 chapters=3")
         .at(30, "book event=goto pct=60 kind=book src=touch").at(40, "book event=close spine=0 pct=10 kind=book").at(41, "preview event=close kind=book"))
    text, sigs = run(tmp_path, {"vivo (a3f9)": d}, [])
    assert [s.rule for s in sigs] == ["G12"] and "a pdf couldn't be shown" in sigs[0].what and "hash" in sigs[0].what


def test_ph55_reader_facts(tmp_path):
    """2.3 Ph55: the reader's WebView, a new text size and a chapter without pages are facts, no failures."""
    d = (Dev(layout="tv").at(1, "tap id=book_open screen=tv_book").at(2, "book event=open result=ok kind=book size=9000 chapters=3")
         .at(3, "book event=view webview=69.0.3497.100").at(4, "book event=view why=no_columns kind=book spine=1")
         .at(5, "book event=size zoom=120 kind=book src=remote").at(9, "book event=close spine=0 pct=10 kind=book").at(40, "app.bg"))
    report, sigs = run(tmp_path, {"Fire-TV (77aa)": d}, [])
    assert not [s for s in sigs if s.rule in ("G1", "G12", "G15")], sigs
    facts = report.split("FACTS TO CHECK")[1]
    for want in ("reader in WebView 69.0.3497.100 ×1", "chapter shown without pages (no_columns) ×1", "book text size changed ×1"):
        assert want in facts, facts


# ------------------------------------------------------------------ 2.2 set up another device (Ph32, CP235)

def test_setup_server_rows(tmp_path):
    """Ph32 (M1, M225): O17 `tap id=setup.get_pc_zip` needs `setup.server event=pc_zip` within 180 s; a PC zip that
    failed for another reason than offline/no_bundle is G12; the facts list what was served and where the zip came from."""
    ok = (Dev().at(1, "screen name=setup_device").at(2, "setup.server event=start port=8767")
          .at(3, "tap id=setup.get_pc_zip screen=setup_device").at(4, "setup.server event=pc_zip result=no_bundle from=pc")
          .at(9, "setup.server event=pc_zip result=ok from=github size=41000000")
          .at(20, "setup.server event=get served=/Ferry.apk result=ok").at(30, "setup.server event=stop").at(40, "app.bg"))
    report, sigs = run(tmp_path / "a", {"Pixel (12ab)": ok}, [])
    assert not [s for s in sigs if s.rule in ("G1", "G12")], sigs
    facts = report.split("FACTS TO CHECK")[1]
    assert "Pixel (12ab) served /Ferry.apk → ok ×1" in facts
    assert "Pixel (12ab) PC program from github → ok ×1" in facts
    assert "Pixel (12ab) setup screen shared ×1" in facts

    bad = (Dev().at(1, "tap id=setup.get_pc_zip screen=setup_device")
           .at(2, "setup.server event=pc_zip result=mismatch from=github")
           .at(10, "tap id=setup.get_pc_zip screen=setup_device").at(400, "app.bg"))
    report, sigs = run(tmp_path / "b", {"Pixel (12ab)": bad}, [])
    assert any("PC program" in s.what and "mismatch" in s.what for s in sigs if s.rule == "G12"), sigs
    assert any("O17" in s.what for s in sigs if s.rule == "G1"), sigs


def test_copy_to_tv_rows(tmp_path):
    """Ph32 (M2): `copy result=failed` on the TV (or the phone's report of it) is G12; ok copies only in the facts;
    `verify dir=copy result=mismatch` twice for one file is G13 as for every direction."""
    tv = (Dev(layout="tv").at(1, "copy kind=copy result=ok size=1200").at(5, "verify dir=copy result=mismatch size=9 name=a.pdf")
          .at(6, "verify dir=copy result=mismatch size=9 name=a.pdf").at(6.5, "verify dir=copy result=failed size=9 name=a.pdf")
          .at(7, "copy kind=copy result=failed size=9 why=failed").at(30, "app.bg"))
    report, sigs = run(tmp_path / "a", {"Fire-TV (77aa)": tv}, [])
    assert any("copy to the TV failed" in s.what for s in sigs if s.rule == "G12"), sigs
    assert any(s.rule == "G13" for s in sigs), sigs
    facts = report.split("FACTS TO CHECK")[1]
    assert "Fire-TV (77aa) copy → ok ×1" in facts
    assert "Fire-TV (77aa) copy → failed ×1" in facts


# ------------------------------------------------------------------ Ph34: completeness (Req §7, CP235)

def _home():
    return Dev().at(1, "screen name=home")


# One smallest case per Part 3 signal: ({device folder: log}, PC rows). A signal added to the catalogue without a rule
# and a case here fails test_every_signal_of_part_3_fires.
SIGNAL_CASES = {
    "G1": lambda: ({"vivo (a3f9)": Dev().at(1, "tap id=send screen=picker_send").at(30, "app.bg")}, []),
    "G2": lambda: ({"vivo (a3f9)": Dev().at(1, "tap id=x screen=s").at(2, "tap id=x screen=s").at(3, "tap id=x screen=s")}, []),
    "G3": lambda: ({"vivo (a3f9)": Dev().at(1, "screen name=a").at(3, "screen name=b").at(5, "screen name=a")}, []),
    "G4": lambda: ({"vivo (a3f9)": Dev().at(1, 'err.shown text="PC not found" screen=pc')
                    .at(5, 'err.shown text="PC not found" screen=pc')}, []),
    "G5": lambda: ({"vivo (a3f9)": Dev().at(1, "back screen=picker result=discarded_picks")}, []),
    "G6": lambda: ({"vivo (a3f9)": Dev().at(1, "send.start batch=aa files=2 bytes=9 pc=PC").restart(20, "9f9f", "crash")}, []),
    "G7": lambda: ({"tv (b1c2)": Dev(layout="tv").at(1, "play event=start name=a.mp4").at(2, "play event=first_frame")
                    .at(4, "play event=stop")}, []),
    "G8": lambda: ({"vivo (a3f9)": Dev().at(1, "send.start batch=aa files=1 bytes=9 pc=PC").at(2, "send.wait batch=aa")
                    .at(60, "send.done batch=aa sent=1 skipped=0 failed=0 ms=5")}, []),
    "G9": lambda: ({"vivo (a3f9)": Dev().at(1, "ctl.tx id=1 action=pause").at(30, "app.bg")}, []),
    "G10": lambda: ({"vivo (a3f9)": Dev().at(1, "perm name=media ask=1").at(2, "perm name=media result=denied")}, []),
    "G11": lambda: ({"vivo (a3f9)": Dev().at(1, "wrong screen=pc")}, []),
    "G12": lambda: ({"vivo (a3f9)": Dev().at(1, "send.item batch=aa i=1 name=a.jpg size=1 result=failed")}, []),
    "G13": lambda: ({"vivo (a3f9)": Dev().at(1, "verify dir=down result=mismatch name=a.jpg")
                     .at(2, "verify dir=down result=mismatch name=a.jpg")}, []),
    "G14": lambda: ({"vivo (a3f9)": _home()}, [pc_row(i, "refused peer=192.168.1.30 server=pc reason=origin") for i in range(21)]),
    "G15": lambda: ({"tv (b1c2)": Dev(layout="tv").at(1, "book event=open result=broken size=9")}, []),
    "G16": lambda: ({"vivo (a3f9)": _home()}, [pc_row(1, "update step=verify result=failed reason=sums version=2.2.9")]),
    "G17": lambda: ({"vivo (a3f9)": Dev().at(1, "update.apk signature=mismatch version=2.2.9")}, []),
}


def test_peer_jobs_of_the_pc(tmp_path):
    """2.3 Ph39: `peer result=failed` is a G12 failure; ok and cancelled are none."""
    rows = [pc_row(1, "peer event=save result=ok type=phone n=3 ms=5"), pc_row(2, "peer event=save result=cancelled type=tv n=0 ms=5"),
            pc_row(3, "peer event=save result=failed type=phone n=1 ms=5 reason=hash_mismatch"),
            pc_row(4, "peer event=send result=failed type=tv n=0 ms=5 reason=disk_full")]
    _, sigs = run(tmp_path, {"vivo (a3f9)": Dev().at(1, "screen name=send")}, rows)
    got = [s.what for s in sigs if s.rule == "G12"]
    assert len(got) == 2 and "saving from a phone" in got[0] and "hash_mismatch" in got[0] and "sending to a tv" in got[1]


def test_ph43_a_pen_drive_that_did_not_work(tmp_path):
    """2.3 Ph43: `drive result=failed` is a G12 failure."""
    rows = [pc_row(1, "drive event=copy result=ok"), pc_row(2, "drive event=copy result=failed reason=foreign")]
    _, sigs = run(tmp_path, {}, rows)
    assert [s.rule for s in sigs] == ["G12"] and "pen drive (foreign)" in sigs[0].what


def test_ph60_a_ferry_that_did_not_start_from_the_drive(tmp_path):
    rows = [pc_row(1, "drive event=portable result=ok reason=read_only"), pc_row(2, "drive event=portable result=ok quit=window"),
            pc_row(3, "drive event=portable result=failed reason=exited_1")]
    _, sigs = run(tmp_path, {}, rows)
    assert [s.rule for s in sigs] == ["G12"] and "start from a pen drive (exited_1)" in sigs[0].what


# ------------------------------------------------------------------ 2.3 Ph61: a made-up day with every new event

def day_23():
    """A normal day with 2.3: two sends (the second one stands in line), a look into a phone, reading, music, the guide
    leafed through quickly, a delete with its undo; the TV reads and receives; the PC's window sends and saves."""
    phone = (Dev(session="aa01", offset=0)
             .at(1, "peer.serve event=open").at(2, "guide event=open card=hello")
             .at(3, "tap id=guide.next screen=guide").at(4, "tap id=guide.next screen=guide").at(5, "tap id=guide.next screen=guide")
             .at(6, "tap id=guide.next screen=guide").at(7, "guide event=close card=any")
             .at(20, "dialog name=send_to shown=1").at(22, "dialog name=send_to choice=pc")
             .at(24, "tap id=send screen=picker_send").at(25, "send.start batch=aa files=2 bytes=4000 pc=PC")
             .at(27, "dialog name=send_to shown=1").at(28, "device event=chosen id=77bb type=phone").at(28.1, "dialog name=send_to choice=phone")
             .at(30, "tap id=send screen=picker_send").at(30.1, "send.line event=wait type=phone n=3")
             .at(200, "send.done batch=aa sent=2 skipped=0 failed=0 ms=175000").at(200.1, "send.line event=start type=phone n=3")
             .at(200.2, "send.start batch=ab files=3 bytes=900 pc=Phone").at(204, "send.done batch=ab sent=2 skipped=1 failed=0 ms=3800")
             .at(300, "dialog name=look_inside shown=1").at(301, "device event=chosen id=77bb type=phone").at(301.1, "dialog name=look_inside choice=phone")
             .at(302, "tap id=fs_root screen=pc").at(303, "fs.list root=downloads depth=0 entries=4 ms=80 result=ok")
             .at(304, "screen name=pc_folder").at(306, "screen name=reader").at(306.1, "preview event=open kind=text")
             .at(308, "book event=page spine=0 pct=4 kind=text").at(308.1, "book event=turn slowest_ms=21 kind=text")
             .at(309, "book event=close spine=0 pct=4 kind=text").at(309.1, "preview event=close kind=text").at(309.2, "screen name=pc_folder")
             .at(312, "screen name=music").at(312.1, "preview event=open kind=music").at(313, "tap id=music.fwd10 screen=music")
             .at(314, "tap id=music.fwd10 screen=music").at(315, "tap id=music.fwd10 screen=music")
             .at(316, "preview event=close kind=music").at(316.1, "screen name=pc_folder").at(317, "shortcut result=web")
             .at(400, "dialog name=delete_check shown=1").at(900, "delete event=check n=5 equal=3 left_out=changed:2 ms=500000 timeout=0")
             .at(901, "dialog name=delete_confirm shown=1").at(903, "dialog name=delete_confirm choice=move")
             .at(904, "delete event=last_look n=3 dropped=0").at(905, "delete event=ask n=3").at(908, "delete event=result n=3 dropped=0 result=done")
             .at(910, "delete event=undo n=3").at(912, "delete event=result n=3 result=undo_done")
             .at(1000, "peer.serve event=closed why=left in_use=no").restart(5000, "aa02", "user"))
    tv = (Dev(layout="tv", session="bb01", offset=0).at(1, "peer.serve event=open").at(500, "recv event=start from=pc n=2")
          .at(503, "recv event=done from=pc n=2 ms=3000 date_kept=yes").at(600, "tap id=book_open screen=tv_book")
          .at(602, "book event=open result=ok kind=book size=9000 chapters=3").at(605, "book event=turn slowest_ms=48 kind=book")
          .at(606, "book event=turn slowest_ms=130 kind=book").at(4000, "book event=close spine=0 pct=10 kind=book"))
    rows = [pc_row(500, "peer event=send result=ok type=tv n=2 ms=3000"), pc_row(700, "peer event=save result=cancelled type=phone n=1 ms=50"),
            pc_row(800, "drive event=copy result=ok"), pc_row(900, "drive event=portable result=ok quit=window"),
            pc_row(901, "shortcut result=missing")]
    return phone, tv, rows


def test_ph61_a_normal_day_of_23_is_quiet_and_its_facts_are_there(tmp_path):
    phone, tv, rows = day_23()
    logs = write(tmp_path, {"vivo (a3f9)": phone, "Fire-TV (77aa)": tv}, rows)
    zp = os.path.join(str(tmp_path), "ferry-logs-20261201-120000.zip")
    with zipfile.ZipFile(zp, "w") as zf:
        for dp, _dn, fns in os.walk(logs):
            for fn in fns:
                zf.write(os.path.join(dp, fn), os.path.relpath(os.path.join(dp, fn), logs))
    report, sigs = rl.review([zp])
    assert sigs == [], [(s.rule, s.what) for s in sigs]
    assert "not in the catalogue" not in report
    facts = report.split("FACTS TO CHECK")[1]
    for want in ("vivo (a3f9) text pages turned ×1", "Fire-TV (77aa): 2 page turns, slowest frame median 130 / max 130 ms",
                 "Fire-TV (77aa) received files from a pc (dates kept: yes) ×2", "sent to a tv → ok ×1", "send in line: wait (phone) ×1",
                 "vivo (a3f9) checked: 5", "vivo (a3f9) equal on the PC: 3", "vivo (a3f9) left on the phone (changed): 2",
                 "vivo (a3f9) moved to the trash: 3", "vivo (a3f9) brought back: 3", "pen drive portable → ok (window) ×1"):
        assert want in facts, (want, facts)
    assert re.search(r"files already there +1\n", report) and re.search(r"photos moved to the phone's trash +3\n", report), report


def test_ph61_a_send_nobody_starts_is_g8(tmp_path):
    """The next one in line goes on when the send before it has ended; a minute later it is a fault. A long send before
    it, a Cancel and a start are none."""
    head = lambda: (Dev().at(1, "send.start batch=aa files=1 bytes=9 pc=PC").at(2, "send.line event=wait type=phone n=7"))
    done = "send.done batch=aa sent=1 skipped=0 failed=0 ms=5"
    for name, dev, want in (
            ("stuck", head().at(500, done).at(590, "app.bg"), ["G8"]),
            ("alone", Dev().at(1, "send.line event=wait type=phone n=7").at(90, "app.bg"), ["G8"]),
            ("late", head().at(500, done).at(590, "send.line event=start type=phone n=7"), ["G8"]),
            ("long", head().at(500, "app.bg"), []),
            ("started", head().at(500, done).at(500.1, "send.line event=start type=phone n=7").at(900, "app.bg"), []),
            ("cancelled", head().at(500, done).at(510, "tap id=transfer.next_cancel screen=transfer").at(900, "app.bg"), [])):
        _, sigs = run(tmp_path / name, {"vivo (a3f9)": dev})
        assert rules(sigs) == want, (name, [(s.rule, s.what) for s in sigs])


def test_ph61_seen_in_the_logs_of_the_emulators(tmp_path):
    """Ticking rows and walking down folders use one tap id; names of other devices' files are never logged."""
    d = (Dev().at(1, "tap id=pc.file screen=pc_folder").at(2, "tap id=pc.file screen=pc_folder").at(3, "tap id=pc.file screen=pc_folder")
         .at(10, "tap id=fs_folder screen=pc").at(10.1, "fs.list root=d depth=1 entries=1 ms=9 result=ok")
         .at(20, "verify dir=down result=mismatch size=9").at(21, "verify dir=down result=mismatch size=9")
         .at(30, "recv event=failed from=unknown reason=cut").at(40, "preview event=failed kind=music reason=x"))
    _, sigs = run(tmp_path, {"vivo (a3f9)": d})
    assert rules(sigs) == ["G12", "G12", "G13"], [(s.rule, s.what) for s in sigs]
    text = " ".join(s.what for s in sigs)
    assert "a file of another device arrived damaged twice" in text and "from an unknown device" in text and "a music file" in text


def test_ph61_a_delete_that_broke_off_is_g12(tmp_path):
    _, sigs = run(tmp_path, {"vivo (a3f9)": Dev().at(1, "delete event=result n=0 result=error_IOException")})
    assert rules(sigs) == ["G12"] and "IOException" in sigs[0].what


def test_every_signal_of_part_3_fires(tmp_path):
    cat = rl.Catalogue(rl.DEFAULT_CATALOGUE)
    assert set(SIGNAL_CASES) == set(cat.signals)
    for g, case in SIGNAL_CASES.items():
        devices, rows = case()
        report, sigs = run(tmp_path / g, devices, rows)
        assert g in rules(sigs), "%s did not fire: %s" % (g, [(s.rule, s.what) for s in sigs])
        assert "SIGNALS (G1–G17)" in report


def test_every_intent_of_part_2_without_an_outcome_is_reported(tmp_path):
    """Every outcome row is judged: its intent alone, then silence, gives a G1 / G9 / G15 that names the row."""
    cat = rl.Catalogue(rl.DEFAULT_CATALOGUE)
    for o in cat.outcomes:
        fields = " ".join("%s=%s" % (k, (v or "1").replace("*", "x")) for k, v in o.intent.fields)
        if o.key and (o.key + "=") not in fields:
            fields += " %s=k1" % o.key
        text = ("%s %s" % (o.intent.event, fields)).strip()
        dev = Dev().at(1, text).restart(2 + (o.within or 10) * 2, "9f9f", "user")
        _, sigs = run(tmp_path / o.id, {"vivo (a3f9)": dev, "tv (b1c2)": Dev(layout="tv").at(1, "screen name=tv_home")}, [])
        want = "G9" if o.id in cat.g9_ids else "G15" if o.id in cat.g15_ids else "G1"
        assert any(s.rule == want and s.what.startswith(o.id + ":") for s in sigs), (o.id, text, [(s.rule, s.what) for s in sigs])


def test_delete_check_needs_an_end(tmp_path):
    """2.3 Ph52 (O19): a finished check without Android's question, a cancel or a result is a G1; a long one isn't."""
    check = "delete event=check n=240 equal=238 left_out=no_location:1,changed:1 ms=900000 timeout=0"
    good = (Dev().at(1, "dialog name=delete_check shown=1").at(901, check).at(902, "dialog name=delete_confirm shown=1")
            .at(910, "dialog name=delete_confirm choice=move").at(911, "delete event=last_look n=238 dropped=0")
            .at(912, "delete event=ask n=238").at(915, "delete event=result n=238 dropped=0 result=done").restart(2000, "9f9f", "user"))
    report, sigs = run(tmp_path / "good", {"vivo (a3f9)": good}, [])
    assert sigs == []
    assert "photos moved to the phone's trash" in report and "238" in report
    bad = Dev().at(1, check).restart(2000, "9f9f", "user")
    _, sigs = run(tmp_path / "bad", {"vivo (a3f9)": bad}, [])
    assert [(s.rule, s.what[:3]) for s in sigs] == [("G1", "O19")]


def test_copy_checks_and_pc_program_in_facts(tmp_path):
    """Ph34: the handoff's "what CI does not prove" lines a person reads: copy checks (S2) and the PC program's steps."""
    dev = Dev().at(1, "verify dir=up result=ok name=a.jpg").at(2, "verify dir=up result=ok name=b.jpg")
    rows = [pc_row(1, "verify dir=up result=mismatch name=c.jpg size=4"), pc_row(2, "update step=swap result=ok from=2.2.1 to=2.2.2"),
            pc_row(3, "update step=check result=no_release why=start"), pc_row(4, "net.hint shown=public_network"),
            pc_row(5, "thumb ms=5000 result=timeout"), pc_row(6, "runkey result=set")]
    report, _ = run(tmp_path, {"vivo (a3f9)": dev}, rows)
    facts = report.split("FACTS TO CHECK")[1]
    assert "vivo (a3f9) up → ok ×2" in facts and "up → mismatch ×1" in facts
    for line in ("update swap → ok ×1", "update check → no_release ×1", "network hint shown: public_network ×1",
                 "thumb → timeout ×1", "runkey → set ×1"):
        assert line in facts, line
