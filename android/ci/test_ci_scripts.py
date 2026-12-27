"""pytest for the host-side CI scripts in android/ci (plan §1.4, CP5). Runs locally and in app-build."""
import os
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "..", "pc"))

import check_apk  # noqa: E402

CERT_FILE = os.path.join(HERE, "..", "signing", "cert-sha256.txt")
FIX = os.path.join(HERE, "fixtures")

BADGING = ("package: name='app.ferry' versionCode='20057' versionName='2.0.57' platformBuildVersionName='15' "
           "platformBuildVersionCode='35' compileSdkVersion='35' compileSdkVersionCodename='15'\n"
           "sdkVersion:'25'\ntargetSdkVersion:'35'\n")


def expected_cert():
    with open(CERT_FILE) as f:
        return f.read().strip()


def test_normalise_strips_colons_spaces_and_case():
    assert check_apk.normalise_fp("90:07:AB cd\n") == "9007abcd"


def test_cert_file_is_a_sha256():
    assert len(check_apk.normalise_fp(expected_cert())) == 64


def test_cert_matches_after_normalisation():
    out = "Signer #1 certificate SHA-256 digest: %s\n" % check_apk.normalise_fp(expected_cert())
    assert check_apk.check_cert(out, expected_cert()) == []
    # colon/upper-case form on the apksigner side too
    out2 = "Signer #1 certificate SHA-256 digest: %s\n" % expected_cert().upper()
    assert check_apk.check_cert(out2, expected_cert()) == []


def test_cert_per_sdk_range_signer_lines_accepted():
    fp = check_apk.normalise_fp(expected_cert())
    out = ("Signer (minSdkVersion=24, maxSdkVersion=2147483647) certificate SHA-256 digest: %s\n"
           "Signer (minSdkVersion=25, maxSdkVersion=27) certificate SHA-256 digest: %s\n" % (fp, fp))
    assert check_apk.check_cert(out, expected_cert()) == []


def test_cert_real_apksigner_37_output_accepted():
    # observed on ubuntu-latest, build-tools 37.0.0, minSdk 25 (v2 scheme only)
    out = ("Verifies\nV2 Signer: certificate DN: CN=Ferry, O=Saurabh, C=IN\n"
           "V2 Signer: certificate SHA-256 digest: %s\n"
           "V2 Signer: certificate SHA-1 digest: 0123456789abcdef0123456789abcdef01234567\n"
           % check_apk.normalise_fp(expected_cert()))
    assert check_apk.parse_apksigner(out) == [check_apk.normalise_fp(expected_cert())]
    assert check_apk.check_cert(out, expected_cert()) == []


def test_cert_mismatch_and_missing_are_reported():
    other = "Signer #1 certificate SHA-256 digest: %s\n" % ("ab" * 32)
    assert check_apk.check_cert(other, expected_cert())
    assert check_apk.check_cert("Verifies\n", expected_cert())
    two = other + "Signer #2 certificate SHA-256 digest: %s\n" % check_apk.normalise_fp(expected_cert())
    assert check_apk.check_cert(two, expected_cert())


def test_libs_expected_compose_picture_is_ok():
    names = ["classes.dex", "AndroidManifest.xml"] + [
        "lib/%s/libandroidx.graphics.path.so" % abi for abi in ("armeabi-v7a", "arm64-v8a", "x86", "x86_64")]
    assert check_apk.check_libs(names) == []
    assert check_apk.check_libs(["classes.dex"]) == []


def test_libs_unknown_library_rejected():
    names = ["lib/%s/libfoo.so" % abi for abi in ("armeabi-v7a", "arm64-v8a")]
    assert any("allow-list" in p for p in check_apk.check_libs(names))


def test_libs_missing_32bit_arm_rejected():
    names = ["lib/arm64-v8a/libandroidx.graphics.path.so", "lib/x86_64/libandroidx.graphics.path.so"]
    problems = check_apk.check_libs(names)
    assert problems == ["libandroidx.graphics.path.so is missing for armeabi-v7a"]


def test_badging_parsed_and_compared():
    assert check_apk.parse_badging(BADGING) == ("20057", "2.0.57")
    assert check_apk.check_version(BADGING, "20057", "2.0.57") == []
    assert check_apk.check_version(BADGING, None, None) == []
    assert len(check_apk.check_version(BADGING, "1", "2.0.0-dev")) == 2
    assert check_apk.check_version("nothing", "1", None)


def test_latest_build_tools_sorts_versions(tmp_path):
    for v in ("9.0.0", "34.0.0", "35.0.0", "35.0.0-rc1", "35.0.1", "notadir.txt"):
        p = tmp_path / "build-tools" / v
        if v.endswith(".txt"):
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text("x")
        else:
            p.mkdir(parents=True)
    assert os.path.basename(check_apk.latest_build_tools(str(tmp_path))) == "35.0.1"


def test_fixture_gps_jpeg_has_gps():
    import ferry
    with open(os.path.join(FIX, "gps.jpg"), "rb") as f:
        assert ferry.exif_gps_status(f.read(65536)) == "present"


def test_fs_tree_fixture(tmp_path):
    """Ph25b (CP217): the generated PC-F tree has every kind the explorer tests need, and the photos carry an EXIF
    thumbnail that fs/thumb serves; PC-F is started in the phone and TV suites with --fs-test-root and pcF."""
    import fsapi
    import fsguard
    import make_fixtures
    root = make_fixtures.fs_tree(str(tmp_path / "t"))
    photos = os.listdir(os.path.join(root, "Photos", "Holiday 600"))
    assert len(photos) == 600
    with open(os.path.join(root, "Photos", "Holiday 600", "IMG_0600.jpg"), "rb") as f:
        assert fsapi.jpeg_size(fsapi.exif_thumbnail(f.read())) == (160, 120)
    for rel in ("Videos/clip.mp4", "Photos/Films/Film one.mp4", "Photos/Films/Film two.mp4", "Documents/report.pdf", "Books/Sample book.epub", "Apps/Test.apk",
                ".hidden-file.txt", "Shortcut to notes.lnk", ".config/settings.txt", "Send here"):
        assert os.path.exists(os.path.join(root, *rel.split("/"))), rel
    g = fsguard.FsGuard(fsguard.RootsTable(lambda: fsguard.build_roots(str(tmp_path), str(tmp_path), is_win=False,
                                                                     test_root=root)), [])
    names = [e["name"] for e in g.listing("T", [])["entries"]]
    assert ".config" not in names and ".hidden-file.txt" not in names and "Shortcut to notes.lnk" in names
    sh = open(os.path.join(HERE, "run_instrumented.sh"), encoding="utf-8").read()
    assert 'FSROOT=$TMP/F-tree start_pc F 18771' in sh and "-e pcF 10.0.2.2:18771" in sh
    assert sh.count("start_pc_fs &&") == 2 and '--fs-test-root "$FSROOT"' in sh


def test_fixtures_present():
    for name in ["gps.jpg", "broken.jpg", "small.mp4"] + ["photo%d.jpg" % n for n in range(1, 6)]:
        assert os.path.getsize(os.path.join(FIX, name)) > 1000


def test_shots_from_log_round_trip(tmp_path):
    import base64
    import shots_from_log
    png = b"\x89PNG\r\n\x1a\n" + bytes(range(256)) * 3
    log = ["2026-11-15T08:00:00.1234567Z noise\n",
           "2026-11-15T08:00:01.0000000Z FERRY_PNG_BEGIN screenshots/tv/launch.png\n",
           "2026-11-15T08:00:01.0000001Z %s\n" % base64.b64encode(png).decode(),
           "2026-11-15T08:00:01.0000002Z FERRY_PNG_END\n"]
    assert list(shots_from_log.extract(log)) == [("screenshots/tv/launch.png", png)]
    f = tmp_path / "job.log"
    f.write_text("".join(log))
    assert shots_from_log.main(["x", str(f), str(tmp_path / "out")]) == 0
    assert (tmp_path / "out" / "screenshots" / "tv" / "launch.png").read_bytes() == png


def test_junit_summary(tmp_path):
    import junit_summary
    d = tmp_path / "test-results" / "test"
    d.mkdir(parents=True)
    (d / "TEST-app.ferry.core.it.ClientAgainstFerryPyTest.xml").write_text(
        '<testsuite name="x"><testcase name="a" classname="app.ferry.core.it.ClientAgainstFerryPyTest" time="1.5"/>'
        '<testcase name="b" classname="app.ferry.core.it.ClientAgainstFerryPyTest" time="0"><skipped/></testcase>'
        '<testcase name="c" classname="app.ferry.core.HostPortTest" time="0.1"><failure message="m">t</failure>'
        '</testcase><system-out><![CDATA[noise\nFERRY_NOTE diskFull branch=507\n]]></system-out></testsuite>')
    rows, total = junit_summary.summarise([str(tmp_path)])
    assert total == "junit: 1 passed, 1 skipped, 1 failed"
    assert rows[0].startswith("passed") and rows[0].endswith("ClientAgainstFerryPyTest.a")
    assert rows[2].startswith("FAILED") and rows[2].endswith("HostPortTest.c")
    assert rows[3] == "note    diskFull branch=507"
    assert len(rows) == 4


# ---------- check_manifest.py (Ph4) ----------
def _manifest(name):
    import check_manifest
    with open(os.path.join(FIX, name), encoding="utf-8") as f:
        return check_manifest.load(f.read())


def test_manifest_xmltree_fixture_passes():
    import check_manifest
    assert check_manifest.check(_manifest("manifest-xmltree.txt")) == []


def test_manifest_plain_xml_fixture_passes():
    import check_manifest
    assert check_manifest.check(_manifest("manifest-sample.xml")) == []


def test_manifest_source_matches_sample_entries():
    """The app's source manifest declares every permission the checker requires (and not the forbidden one)."""
    import check_manifest
    with open(os.path.join(HERE, "..", "app", "src", "main", "AndroidManifest.xml"), encoding="utf-8") as f:
        src = check_manifest.load(f.read())
    names = {p.get("name") for p in src.kids("uses-permission")}
    assert set(check_manifest.REQUIRED_PERMISSIONS) <= names
    assert not names & set(check_manifest.FORBIDDEN_PERMISSIONS)


def _mutated(old, new, count=1):
    import check_manifest
    with open(os.path.join(FIX, "manifest-sample.xml"), encoding="utf-8") as f:
        text = f.read()
    assert old in text, old
    return check_manifest.check(check_manifest.load(text.replace(old, new, count)))


def test_manifest_each_rule_can_fail():
    cases = [
        ('android:usesCleartextTraffic="true"', 'android:usesCleartextTraffic="false"', "usesCleartextTraffic"),
        ('android:allowBackup="false"', 'android:allowBackup="true"', "allowBackup"),
        ('<uses-permission android:name="android.permission.INTERNET" />', "", "INTERNET"),
        ('<uses-permission android:name="android.permission.INTERNET" />',
         '<uses-permission android:name="android.permission.INTERNET" />'
         '<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />', "ACCESS_LOCAL_NETWORK"),
        ('<uses-permission android:name="android.permission.INTERNET" />',
         '<uses-permission android:name="android.permission.INTERNET" />'
         '<uses-permission android:name="android.permission.MANAGE_MEDIA" />', "MANAGE_MEDIA"),   # 2.3 Ph52, rule 0
        ('android:maxSdkVersion="28"', 'android:maxSdkVersion="29"', "maxSdkVersion 28"),   # 2.3 Ph46
        ('<uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />', "", "MANAGE_EXTERNAL_STORAGE"),   # 2.3 Ph48
        ('android.permission.MANAGE_EXTERNAL_STORAGE" />', 'android.permission.MANAGE_EXTERNAL_STORAGE" android:maxSdkVersion="33" />', "no maxSdkVersion"),
        ('android:maxSdkVersion="32"', 'android:maxSdkVersion="28"', "maxSdkVersion 32"),
        ('android:minSdkVersion="25"', 'android:minSdkVersion="26"', "minSdkVersion"),
        ('<category android:name="android.intent.category.LEANBACK_LAUNCHER" />', "", "LEANBACK_LAUNCHER"),
        ('android:banner="@drawable/banner"', "", "banner"),
        ('android:launchMode="singleTask"', 'android:launchMode="singleTop"', "singleTask"),
        ('|uiMode"', '"', "configChanges"),
        ('android:foregroundServiceType="dataSync"', 'android:foregroundServiceType="mediaPlayback"', "TransferService"),
        ('android:authorities="app.ferry.files"', 'android:authorities="app.ferry.other"', "authority"),
        ('android:taskAffinity=""', 'android:taskAffinity="x"', "taskAffinity"),
        ('<action android:name="android.intent.action.SEND_MULTIPLE" />', "", "SEND_MULTIPLE"),
        ('android:name="android.software.leanback" android:required="false"',
         'android:name="android.software.leanback" android:required="true"', "leanback"),
        ("</application>", '<uses-library android:name="org.apache.http.legacy" /></application>', "uses-library"),
        # Ph29c (M201, M243, design §5.4)
        ('android:foregroundServiceType="specialUse"', 'android:foregroundServiceType="dataSync"', "TvStandbyService"),
        ('<action android:name="android.intent.action.BOOT_COMPLETED" />', "", "BOOT_COMPLETED"),
        ('<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />', "", "SYSTEM_ALERT_WINDOW"),
        ('<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />', "",
         "FOREGROUND_SERVICE_SPECIAL_USE"),
    ]
    for old, new, word in cases:
        problems = _mutated(old, new)
        assert problems, "no problem reported for: %s" % word
        assert any(word in p for p in problems), (word, problems)


def test_manifest_xmltree_values():
    import check_manifest
    assert check_manifest._xmltree_value('"a b" (Raw: "a b")') == "a b"
    assert check_manifest._xmltree_value("(type 0x12)0xffffffff") == "0xffffffff"
    assert check_manifest.as_bool("0xffffffff") is True and check_manifest.as_bool("false") is False
    assert check_manifest.as_int("0x7a0") == 0x7a0
    assert check_manifest.as_int("orientation|uiMode", check_manifest.CONFIG_BITS) == 0x280


def test_manifest_cli(tmp_path, capsys):
    import check_manifest
    assert check_manifest.main([os.path.join(FIX, "manifest-xmltree.txt")]) == 0
    bad = tmp_path / "m.txt"
    bad.write_text("nothing here\n")
    assert check_manifest.main([str(bad)]) == 1
    assert "could not read the manifest" in capsys.readouterr().out


# ---------- make_apk_json.py (Ph4) ----------
def test_make_apk_json_is_accepted_by_ferry_appbundle(tmp_path):
    import json
    import ferry
    import make_apk_json
    apk = tmp_path / "Ferry.apk"
    apk.write_bytes(b"PK\x03\x04" + os.urandom(5000))
    meta = make_apk_json.apk_json(str(apk), "20057", "2.0.57")
    assert meta["version_code"] == 20057 and meta["size"] == 5004 and meta["url"] == "/app/Ferry.apk"
    (tmp_path / "Ferry.apk.json").write_text(json.dumps(meta))
    state, got, _ = ferry.AppBundle(str(tmp_path)).status()
    assert state == "ok" and got["sha256"] == meta["sha256"] and got["version_name"] == "2.0.57"


def test_make_apk_json_rejects_bad_version(tmp_path):
    import pytest
    import make_apk_json
    apk = tmp_path / "a.apk"
    apk.write_bytes(b"x")
    with pytest.raises(ValueError):
        make_apk_json.apk_json(str(apk), "0", "2.0.0")


def test_manifest_real_xmltree_rules_can_fail():
    """The fixture is the real `aapt2 dump xmltree` of the Ph4 release APK (from the CI log)."""
    import check_manifest
    with open(os.path.join(FIX, "manifest-xmltree.txt"), encoding="utf-8") as f:
        text = f.read()
    cases = [
        ("usesCleartextTraffic(0x010104ec)=true", "usesCleartextTraffic(0x010104ec)=false", "usesCleartextTraffic"),
        ("allowBackup(0x01010280)=false", "allowBackup(0x01010280)=true", "allowBackup"),
        ("foregroundServiceType(0x01010599)=0x00000001", "foregroundServiceType(0x01010599)=0x00000002", "TransferService"),
        ("configChanges(0x0101001f)=0x000007a0", "configChanges(0x0101001f)=0x00000080", "configChanges"),
        ("launchMode(0x0101001d)=2", "launchMode(0x0101001d)=1", "singleTask"),
        ('"android.permission.ACCESS_MEDIA_LOCATION"', '"android.permission.SOMETHING_ELSE"', "ACCESS_MEDIA_LOCATION"),
    ]
    for old, new, word in cases:
        assert old in text, old
        problems = check_manifest.check(check_manifest.load(text.replace(old, new, 1)))
        assert any(word in p for p in problems), (word, problems)


# ---------- verify_inbox.py (Ph5a) ----------
import verify_inbox  # noqa: E402


def _gps_fixture():
    return os.path.join(FIX, "gps.jpg")


def test_verify_identical_with_date(tmp_path):
    p = tmp_path / "IMG.jpg"
    p.write_bytes(open(_gps_fixture(), "rb").read())
    os.utime(str(p), (1735732800, 1735732800))
    ok, text = verify_inbox.check_identical(str(tmp_path), "IMG.jpg", _gps_fixture(), "1735732801")
    assert ok, text
    assert "identical, GPS present" in text
    ok, text = verify_inbox.check_identical(str(tmp_path), "IMG.jpg", _gps_fixture(), "1735732900")
    assert not ok and "WRONG" in text
    assert not verify_inbox.check_identical(str(tmp_path), "missing.jpg", _gps_fixture())[0]


def test_verify_identical_fails_on_other_bytes(tmp_path):
    (tmp_path / "IMG.jpg").write_bytes(open(os.path.join(FIX, "photo1.jpg"), "rb").read())
    assert not verify_inbox.check_identical(str(tmp_path), "IMG.jpg", _gps_fixture())[0]


def test_verify_redacted_is_the_negative_control(tmp_path):
    raw = open(_gps_fixture(), "rb").read()
    (tmp_path / "IMG.jpg").write_bytes(raw)
    ok, text = verify_inbox.check_redacted(str(tmp_path), "IMG.jpg", _gps_fixture())
    assert not ok and "inconclusive" in text
    # what Android serves without the permission: same size, GPS zeroed (simulated: different bytes)
    (tmp_path / "IMG.jpg").write_bytes(raw[:-1] + b"\x00")
    ok, text = verify_inbox.check_redacted(str(tmp_path), "IMG.jpg", _gps_fixture())
    assert ok, text


def test_verify_no_partials(tmp_path):
    (tmp_path / "a.jpg").write_bytes(b"x")
    assert verify_inbox.check_no_partials(str(tmp_path))[0]
    (tmp_path / ".ferry-abc.part").write_bytes(b"x")
    assert not verify_inbox.check_no_partials(str(tmp_path))[0]


def test_verify_uploads_reads_ferry_request_log(tmp_path):
    log = tmp_path / "ferry-log.txt"
    rows = [
        ["2026-11-15 10:00:00.000", "10.0.2.16", "vivo", "POST", "/api/v1/upload?name=IMG.jpg", "", "200", "10", "5", "saved IMG.jpg", ""],
        ["2026-11-15 10:00:01.000", "10.0.2.16", "vivo", "POST", "/api/v1/check-batch", "", "200", "10", "5", "checked 1 file", ""],
        ["2026-11-15 10:00:02.000", "10.0.2.16", "vivo", "POST", "/api/v1/upload?name=other.jpg", "", "200", "10", "5", "saved other.jpg", ""],
        ["2026-11-15 10:00:03.000", "10.0.2.16", "vivo", "POST", "/api/v1/upload?name=IMG.jpg", "", "200", "10", "5", "skipped IMG.jpg", ""],
    ]
    log.write_text("".join("\t".join(r) + "\n" for r in rows), encoding="utf-8")
    assert verify_inbox.upload_outcomes(str(log), "IMG.jpg") == ["saved", "skipped"]
    assert verify_inbox.check_uploads(str(log), "IMG.jpg", ["saved", "skipped"])[0]
    assert not verify_inbox.check_uploads(str(log), "IMG.jpg", ["saved"])[0]


def test_verify_uploads_matches_a_real_ferry_log_line(tmp_path):
    import ferry
    t = [1735732800.0]
    rl = ferry.RequestLog(str(tmp_path), lambda m: None, clock=lambda: t[0], rotate_delays=(0, 0, 0))
    rl.start()
    rl.request("10.0.2.16", "vivo", "POST", "/api/v1/upload?name=IMG.jpg&size=5&mtime=1", "", 200, 5, 3, "saved IMG.jpg", "")
    rl.stop()
    assert verify_inbox.upload_outcomes(str(tmp_path / ferry.LOG_NAME), "IMG.jpg") == ["saved"]


# ---------- verify_inbox.py share helper pattern (Ph5b) ----------
def test_helper_pattern_layout():
    data = verify_inbox.helper_pattern(2, 4096 + 10)
    assert len(data) == 4106
    assert data[:8] == bytes([2, 0, 0, 0, 0, 0, 0, 0])
    assert data[8] == (8 * 31 + 2 * 7) & 0xFF
    assert data[4096:4104] == bytes([2, 0, 0, 0, 0, 0, 0, 1])
    assert data[4104] == (8 * 31 + 2 * 7 + 1) & 0xFF
    assert data[4105] == (9 * 31 + 2 * 7 + 1) & 0xFF


def test_check_pattern_and_size(tmp_path):
    (tmp_path / "a.bin").write_bytes(verify_inbox.helper_pattern(3, 300000))
    assert verify_inbox.check_pattern(str(tmp_path), "a.bin", 3, 300000)[0]
    assert not verify_inbox.check_pattern(str(tmp_path), "a.bin", 1, 300000)[0]
    assert not verify_inbox.check_pattern(str(tmp_path), "a.bin", 3, 299999)[0]
    assert not verify_inbox.check_pattern(str(tmp_path), "missing.bin", 3, 1)[0]
    assert verify_inbox.check_size(str(tmp_path), "a.bin", 300000)[0]
    assert not verify_inbox.check_size(str(tmp_path), "a.bin", 300001)[0]


def test_helper_pattern_30mb_is_fast():
    import time
    t = time.time()
    assert len(verify_inbox.helper_pattern(1, 30 << 20)) == 30 << 20
    assert time.time() - t < 10


# ---------- verify_inbox.py names (Ph6 picker) ----------
def test_check_names(tmp_path):
    for n in ("PICK_A1.jpg", "PICK_B1.jpg", "other.jpg"):
        (tmp_path / n).write_bytes(b"x")
    assert verify_inbox.check_names(str(tmp_path), "PICK_", ["PICK_B1.jpg", "PICK_A1.jpg"])[0]
    assert not verify_inbox.check_names(str(tmp_path), "PICK_", ["PICK_A1.jpg"])[0]
    (tmp_path / "PICK_A1 (1).jpg").write_bytes(b"x")
    assert not verify_inbox.check_names(str(tmp_path), "PICK_", ["PICK_A1.jpg", "PICK_B1.jpg"])[0]
    assert verify_inbox.main(["names", "--inbox", str(tmp_path), "--prefix", "other", "--expect", "other.jpg"]) == 0


def test_shots_from_log_end_line_with_byte_order_mark():
    # Ph8b: a job log had "﻿<stamp> FERRY_PNG_END"; the last screenshot was lost.
    import base64
    import shots_from_log
    png = b"\x89PNG\r\n\x1a\n" + bytes(range(100))
    log = ["2026-11-16T11:32:49.3519959Z FERRY_PNG_BEGIN screenshots/tv/tv-player-controller.png\n",
           "2026-11-16T11:32:50.4898708Z %s\n" % base64.b64encode(png).decode(),
           "﻿2026-11-16T11:32:51.7433364Z FERRY_PNG_END\n"]
    assert list(shots_from_log.extract(log)) == [("screenshots/tv/tv-player-controller.png", png)]


# ---------- 2.1 logs in the job log (Ph11a, CP110, CP134) ----------
def _print_logs_output(tmp_path):
    """Runs run_instrumented.sh's print_logs function on a fake $TMP with one PC's data/logs folder."""
    import subprocess
    src = open(os.path.join(HERE, "run_instrumented.sh"), encoding="utf-8").read()
    start = src.index("print_logs() {")
    func = src[start:src.index("\n}\n", start) + 3]
    script = 'TMP="%s"\n%s\nprint_logs\n' % (tmp_path / "tmp", func)
    return subprocess.run(["bash", "-c", script], capture_output=True, text=True, check=True).stdout


def test_logs_printed_and_extracted(tmp_path):
    import shots_from_log
    logs = tmp_path / "tmp" / "A" / "data" / "logs"
    (logs / "vivo V2413 (a3f9)").mkdir(parents=True)
    pc_log = "2026-11-24 02:01:03.456\t-\t-\tEVENT\t-\t-\t-\t-\t-\tFerry 2.1.0 started\t-\n" * 50
    app_log = "2026-11-24 02:01:03.456 #1 s=7f3a send.done batch=3f2a sent=1\n"
    (logs / "ferry-log.txt").write_text(pc_log, encoding="utf-8")
    (logs / "vivo V2413 (a3f9)" / "app-log.txt").write_text(app_log, encoding="utf-8")
    out = _print_logs_output(tmp_path)
    assert "FERRY_LOG_BEGIN A/logs/ferry-log.txt" in out
    stamped = ["2026-11-24T08:00:00.0000000Z " + l + "\n" for l in out.splitlines()]
    got = dict(shots_from_log.extract(stamped, "LOG"))
    assert got == {"A/logs/ferry-log.txt": pc_log.encode(), "A/logs/vivo V2413 (a3f9)/app-log.txt": app_log.encode()}
    f = tmp_path / "job.log"
    f.write_text("".join(stamped), encoding="utf-8")
    assert shots_from_log.main(["x", "--logs", str(f), str(tmp_path / "out")]) == 0
    assert (tmp_path / "out" / "A" / "logs" / "vivo V2413 (a3f9)" / "app-log.txt").read_text() == app_log
    assert list(shots_from_log.extract(stamped)) == []          # PNG mode ignores log blocks


def test_suite_reads_the_pc_log_in_logs_folder():
    src = open(os.path.join(HERE, "run_instrumented.sh"), encoding="utf-8").read()
    assert '"$TMP/A/data/logs/ferry-log.txt"' in src and "data/ferry-log.txt" not in src


def test_verify_device_log(tmp_path):
    import ferry
    store = ferry.DeviceLogStore(str(tmp_path), is_win=False)
    store.append("vivo V2413", "a3f9", 1, "2026-11-24 02:01:03.456 #1 s=7f3a app.start ver=2.1.5\n"
                 "2026-11-24 02:01:04.456 #2 s=7f3a send.done batch=3f2a\n")
    store.append("Fire TV", "77aa", 1, "2026-11-24 02:01:03.456 #1 s=0b0b device_name name=\"Fire TV 77aa\" src=model\n")
    ok, text = verify_inbox.check_device_log(str(tmp_path), ["send.done"])
    assert ok and "vivo V2413 (a3f9)" in text
    assert verify_inbox.check_device_log(str(tmp_path), ["device_name"], device="Fire TV")[0]
    assert not verify_inbox.check_device_log(str(tmp_path), ["device_name"], device="vivo")[0]
    assert not verify_inbox.check_device_log(str(tmp_path), ["send.done", "tap"])[0]
    assert not verify_inbox.check_device_log(str(tmp_path / "missing"), ["tap"])[0]
    assert verify_inbox.main(["device-log", "--logs", str(tmp_path), "--expect", "app.start,send.done"]) == 0


def test_verify_readable_line(tmp_path):
    """2.1 (Ph12): `verify_inbox.py readable-line` finds the PC's readable line for a file."""
    import verify_inbox
    log = tmp_path / "ferry-log.txt"
    log.write_text(
        "2026-11-24 10:00:00.000\t127.0.0.1\tvivo\tPOST\t/api/v1/upload?name=gps.jpg\t-\t200\t5\t3\tsaved gps.jpg\t-\n"
        "2026-11-24 10:00:00.001\t127.0.0.1\tvivo\tEVENT\t-\t-\t-\t-\t-\tsaved gps.jpg · 5 B in 0.00 s · "
        "taken 2025-01-01 12:00:00 · GPS yes · from vivo\t-\n", encoding="utf-8")
    ok, text = verify_inbox.check_readable_line(str(log), "gps.jpg", ["GPS yes"])
    assert ok, text
    ok, text = verify_inbox.check_readable_line(str(log), "gps.jpg", ["GPS no"])
    assert not ok and "GPS yes" in text
    ok, _ = verify_inbox.check_readable_line(str(log), "other.jpg", ["GPS yes"])
    assert not ok
    assert verify_inbox.upload_outcomes(str(log), "gps.jpg") == ["saved"]   # EVENT lines don't confuse it
    assert verify_inbox.main(["readable-line", "--log", str(log), "--name", "gps.jpg", "--expect", "GPS yes"]) == 0


# ---------- Ph21d (CP208, CP209, CP224–CP226, CP232, CP247): update job + API 28 TV job ----------
import re  # noqa: E402

import update_from_22 as upd  # noqa: E402

YML = os.path.join(HERE, "..", "..", ".github", "workflows", "android.yml")
SUITES = os.path.join(HERE, "suites")
# Every emulator job must gate the verified zip (package-win gates dist, test_package_win_gates_dist); the M211 fallback (CP248) removes
# emulator-tv28 from this list in the same commit that removes the job.
EXPECTED_GATE_JOBS = {"emulator-phone", "emulator-phone2", "emulator-tv", "emulator-api25", "emulator-tv28"}
# Ph37 (CP315, CP316): green for the delivery, but they gate no push.
EXPECTED_OTHER_JOBS = {"emulator-phone36", "emulator-api29"}


def _yml():
    with open(YML, encoding="utf-8") as f:
        return f.read()


def _jobs(text):
    """Top-level job names under `jobs:` (two-space indent), stdlib scan (no PyYAML, CP247)."""
    body = text.split("\njobs:\n", 1)[1]
    return re.findall(r"^  ([a-z0-9-]+):\s*$", body, re.M)


def _job_block(text, name):
    body = text.split("\njobs:\n", 1)[1]
    m = re.search(r"^  %s:\s*$(.*?)(?=^  [a-z0-9-]+:\s*$|\Z)" % re.escape(name), body, re.M | re.S)
    return m.group(1) if m else ""


def test_the_book_of_22_is_at_the_same_place():
    old = ({"n": 2, "of": 3}, 45)
    new = {"index": 1, "count": 3, "page": {"n": 6, "of": 16}, "book": {"percent": 45}}
    assert upd.same_book_place(old, new)
    for wrong in ({"index": 0}, {"count": 4}, {"book": {"percent": 46}}, {"book": None}, {"page": None}, {"page": {"n": 0, "of": 0}}):
        assert not upd.same_book_place(old, dict(new, **wrong)), wrong
    assert not upd.same_book_place(old, {})


def test_gate_jobs_are_the_expected_list():
    jobs = set(_jobs(_yml()))
    gate = {j for j in jobs if j.startswith("emulator-")}
    assert gate == EXPECTED_GATE_JOBS | EXPECTED_OTHER_JOBS
    assert "package-win" in jobs                 # 2.2 Ph26b (CP211)


def test_package_win_gates_dist():
    """CP232: dist needs package-win and requires its success (package-win needs package, so it can't be in
    package.needs; the user zip is only published when the 2.2 zip passed on Windows)."""
    text = _yml()
    dist = _job_block(text, "dist")
    needs = {n.strip() for n in re.search(r"needs: \[([^\]]*)\]", dist).group(1).split(",")}
    assert needs == {"package", "package-win"}
    cond = [ln for ln in dist.splitlines() if ln.strip().startswith("if: ${{")][0]
    assert "needs.package-win.result == 'success'" in cond and "needs.package.result == 'success'" in cond
    win = _job_block(text, "package-win")
    assert "needs: package" in win and "runs-on: windows-latest" in win
    # Ph26c flip (CP231, B333): one zip, the 2.2 layout - package-win checks the very zip dist publishes.
    assert "pc/tools/ci_win_check.py dl/Ferry-*.zip" in win and "name: \"${{ needs.package.outputs.name }}\"" in win
    pkg = _job_block(text, "package")
    assert "--layout" not in text and "ferry-pc-v22" not in text
    assert "python pc/tools/package.py --app-dir pc/app --out dist --guide pc/Ferry-Guide.html" in pkg
    assert "FERRY_EMBED_CACHE" in pkg and "python-embed-" in pkg


def test_pc_yml_runs_the_windows_zip_check():
    """CP244: the same ci_win_check.py runs on every push in the Windows 3.13 cell."""
    with open(os.path.join(HERE, "..", "..", ".github", "workflows", "pc.yml"), encoding="utf-8") as f:
        pc = f.read()
    assert "python tools/package.py --no-apk --out" in pc and "python tools/ci_win_check.py" in pc
    assert "--layout" not in pc
    assert "matrix.os == 'windows-latest' && matrix.py == '3.13'" in pc
    assert "python tools/ci_win_update.py ../dist-v22/Ferry-*.zip" in pc                         # Ph37 (CP314)
    assert "python pc/tools/ci_win_update.py dl/Ferry-*.zip" in _job_block(_yml(), "package-win")


def test_every_gate_job_is_in_package_needs_verified_and_guide_condition():
    text = _yml()
    pkg = _job_block(text, "package")
    needs = re.search(r"needs: \[([^\]]*)\]", pkg).group(1)
    needs = {n.strip() for n in needs.split(",")}
    env = dict((job, var) for var, job in re.findall(r"(\w+): \$\{\{ needs\.([a-z0-9-]+)\.result \}\}", pkg))
    verified_line = [ln for ln in pkg.splitlines() if "= success" in ln and "!=" not in ln and ln.strip().startswith("if [")]
    allow_line = [ln for ln in pkg.splitlines() if "--allow-missing" in ln and ln.strip().startswith("if [")]
    assert len(verified_line) == 1 and len(allow_line) == 1
    for job in EXPECTED_GATE_JOBS:
        assert job in needs, job
        assert job in env, job
        assert '"$%s" = success' % env[job] in verified_line[0], job
        assert '"$%s" != success' % env[job] in allow_line[0], job


def test_jobs_that_gate_no_push():
    """CP315, CP316: on main, by `[emu]` and by their own tag; never in `package`, and red doesn't make the run red."""
    text = _yml()
    pkg = _job_block(text, "package")
    for job, api in (("emulator-phone36", 36), ("emulator-api29", 29)):
        b, tag = _job_block(text, job), job.split("-")[1]
        assert "api-level: %d\n" % api in b and "[emu:%s]" % tag in b and "'[emu]'" in b and '"%s"' % tag in b, job
        assert "github.ref == 'refs/heads/main'" in b and re.search(r"^    continue-on-error: true$", b, re.M), job
        assert job not in pkg, job
    for job in EXPECTED_GATE_JOBS:
        assert not re.search(r"^    continue-on-error", _job_block(text, job), re.M), job
    with open(os.path.join(HERE, "..", "..", "docs", "agents", "ci.sh"), encoding="utf-8") as f:
        assert '.conclusion!="success" and .conclusion!="skipped"' in f.read()   # a red one is seen all the same


def test_suites_of_phone36_and_api29():
    phone = {r[0].strip() for n in ("phone.txt", "phone2.txt") for r in _suite(n)}
    p36, a29 = ([r[0].strip().rsplit(".", 1)[1] for r in _suite(n)] for n in ("phone36.txt", "api29.txt"))
    assert {"app.ferry." + c for c in p36 + a29} <= phone
    assert {"PhoneLaunchTest", "TabsBackTest", "PartialAccessBannerTest", "PickerAcrossAlbumsTest", "SaveToPhoneTest",
            "BackEverywhereTest"} <= set(p36) and len(p36) >= 10 and p36[-1] == "SetupFlowTest"
    assert {"PhoneLaunchTest", "SaveToPhoneTest"} <= set(a29)


def test_the_two_halves_of_the_phone_suite():
    """CP323 (Ph48): together they are the phone suite: no class twice, none lost in between, and one tag starts both."""
    one, two = ([r[0].strip().rsplit(".", 1)[1] for r in _suite(n)] for n in ("phone.txt", "phone2.txt"))
    assert len(one + two) == len(set(one + two))
    assert {"PhoneShareTest", "ReceiveNoticeTest", "DevicesPeersTest", "SendStaysWithItsPcTest", "SaveStaysWithItsPcTest", "IntegrityTest",
            "ReceiverContractTest", "PhoneSourcesTest", "DownloadsAccessTest", "PreviewResumeTest"} <= set(two)
    assert len(one) >= 49, len(one)
    text = _yml()
    for job, suite in (("emulator-phone", "phone"), ("emulator-phone2", "phone2")):
        b = _job_block(text, job)
        assert "api-level: 34\n" in b and "github.ref == 'refs/heads/main'" in b and "'[emu]'" in b and "'[emu:phone]'" in b, job
        assert b.count("run_instrumented.sh %s " % suite) == 2, job


def test_tv28_job_shape():
    b = _job_block(_yml(), "emulator-tv28")
    assert "api-level: 28" in b and "target: android-tv" in b and "arch: x86" in b and "profile: tv_1080p" in b
    assert "timeout-minutes: 30" in b and "[emu:tv28]" in b and "'[emu]'" in b and '"tv28"' in b
    assert b.count("run_instrumented.sh tv28") == 2 and "-no-snapshot" in b


def test_phone_and_tv_jobs_fetch_the_22_snapshot_and_the_release_apk():
    text = _yml()
    for job in ("emulator-phone", "emulator-tv"):
        b = _job_block(text, job)
        assert "git fetch --depth 1 origin" in b and "snapshot/dist-2.2.371" in b, job
        assert "name: ferry-apk, path: release-apk" in b, job
    assert "refs/heads/dist " not in text.replace("dist-2.2.371", "")  # the update job never reads `dist`


def _suite(name):
    with open(os.path.join(SUITES, name), encoding="utf-8") as f:
        return [ln.split("|") for ln in f.read().splitlines() if ln.strip() and not ln.startswith("#")]


def test_update_step_is_the_last_line_of_phone_and_tv():
    for name in ("phone.txt", "tv.txt"):
        rows = _suite(name)
        assert rows[-1][0].strip() == "app.ferry.HostUpdateStep" and rows[-1][2].strip() == "update_from_22", name
    assert _suite("phone.txt")[-2][0].strip() == "app.ferry.SetupFlowTest"


def test_tv28_suite():
    classes = [r[0].strip() for r in _suite("tv28.txt")]
    assert "app.ferry.ApkSignatureTest" in classes


def test_apk22_pin_matches_the_plan():
    """CP314."""
    assert upd.APK_22_SHA256 == "69e6dd45a62a39544260cb65a4baac0aec4b8997f0b84da10b7aa4e047d56254"
    assert upd.APK_22_REF == "origin/snapshot/dist-2.2.371" and upd.APK_22_CODE == 20371


def test_every_attempt_has_its_own_limit():
    """B441: a hang costs one attempt, not the job: both attempts at their limits fit into the job's."""
    text = _yml()
    for job in sorted(j for j in _jobs(text) if j.startswith("emulator-")):
        b = _job_block(text, job)
        whole = int(re.search(r"^    timeout-minutes: (\d+)", b, re.M).group(1))
        steps = re.findall(r"continue-on-error: true\n        timeout-minutes: (\d+)\n        uses: reactivecircus", b)
        inner = re.findall(r"script: timeout -k 30 (\d+)m bash android/ci/run_instrumented\.sh", b)
        assert len(steps) == len(inner) == 2 == b.count("run_instrumented.sh"), job
        assert all(int(i) < int(s) for i, s in zip(inner, steps)), job
        assert sum(map(int, steps)) + 5 <= whole, job
        clear = b.split("Clear the way for attempt 2", 1)[1].split("run: ", 1)[1].splitlines()[0]
        assert clear.startswith("set +e; ") and clear.endswith("; true"), job   # `bash -e`: an empty pkill must not end the job


def test_only_update_never_counts_on_main():
    """B440: the shortcut for work on the update step is for branches; a full suite says nothing about it."""
    line = [ln for ln in _yml().splitlines() if ln.strip().startswith("FERRY_ONLY:")]
    assert len(line) == 1 and "github.ref != 'refs/heads/main'" in line[0] and "github.event_name == 'push'" in line[0]
    assert "[only:update]" in line[0] and "'HostUpdateStep' || ''" in line[0]
    with open(os.path.join(HERE, "run_instrumented.sh"), encoding="utf-8") as f:
        assert "NOT A FULL SUITE" in f.read()


def _peer_steps(tmp_path, steps):
    """2.3 Ph39: runs PC-P's host steps of run_instrumented.sh; the "device" behind `adb forward` is PC-P itself."""
    import socket
    import subprocess
    src = open(os.path.join(HERE, "run_instrumented.sh"), encoding="utf-8").read()

    def part(a, b):
        return src[src.index(a):src.index(b)]
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    (tmp_path / "out").mkdir(parents=True)
    script = "\n".join(['ROOT="%s"; CI=$ROOT/android/ci; TMP="%s"; OUT="%s"; PY="%s"; FAILED=0; PIDS=()' % (
        os.path.abspath(os.path.join(HERE, "..", "..")), tmp_path / "tmp", tmp_path / "out", sys.executable),
        "PEER_PORT=%d; PEER_FORWARD=%d; PEER_WAIT=5" % (port, port), 'log() { echo "$*"; }; adb() { :; }; adbs() { :; }',
        part("pc_test_id() {", "start_pc() {"), part("declare -A PC_PID", "# An --app-dir with"),
        part("stop_pc() {", "# Same port and folders"), part("PEER_PORT=${PEER_PORT", "# The emulator's Wi-Fi network"),
        steps, 'echo "FAILED=$FAILED"; stop_pc P'])
    r = subprocess.run(["bash", "-uo", "pipefail", "-c", script], capture_output=True, text=True, timeout=120)
    return r.stdout + r.stderr


def test_peer_steps(tmp_path):
    out = _peer_steps(tmp_path / "a", "peer_start && peer_check; peer_browse; peer_done; peer_send 3; peer_done; check_peer_got 3")
    assert "FAILED=0" in out and "peer_done: peer_ci send type=phone files=3 results=saved,saved,saved ok" in out, out
    assert "peer_done: peer_ci browse type=phone folders=6 files=11 " in out and "check_peer_got 3: OK" in out, out


def test_peer_steps_notice_trouble(tmp_path):
    out = _peer_steps(tmp_path / "b", "peer_start; peer_close_after 1; peer_send 2; peer_done; echo \"then=$FAILED\"; FAILED=0; "
                                      "check_peer_got 1; echo \"kept=$FAILED\"; check_peer_got 1; echo \"none=$FAILED\"; FAILED=0; peer_done")
    assert "then=1" in out and "closed" in out and "kept=0" in out and "none=1" in out and "FAILED=1" in out, out


def test_peer_closes_and_opens_again(tmp_path):
    """2.3 Ph50: the second send comes while it is closed and is refused; opened again it takes the rest, nothing twice."""
    out = _peer_steps(tmp_path / "c", "peer_start; peer_close_then_open 1 9; peer_send 2; peer_done; echo \"closed=$FAILED\"; FAILED=0; "
                                      "sleep 9; peer_send 2; peer_done; peer_opened; check_peer_got 2; peer_start; echo \"again=$FAILED\"")
    assert "closed=1" in out and "peer_opened: OK" in out and "check_peer_got 2: OK" in out and "again=0" in out and "FAILED=0" in out, out


def test_the_peer_runs_in_every_suite():
    src = open(os.path.join(HERE, "run_instrumented.sh"), encoding="utf-8").read()
    main = src.split("# ---------- main ----------", 1)[1]
    assert main.count("peer_start && peer_check; } || exit 1") == 1 and '-e peerP "10.0.2.2:$PEER_PORT"' in main
    ports = re.findall(r"\bstart_pc(?:_tv)? (?:\w+ )?(\d{5})\b", src)
    assert "PEER_PORT:-18775" in src and ports and "18775" not in ports


def _ui(*nodes):
    out = ['<?xml version="1.0" encoding="UTF-8"?><hierarchy rotation="0">']
    for i, (text, pkg, res, cls) in enumerate(nodes):
        out.append('<node index="%d" text="%s" resource-id="%s" class="%s" package="%s" content-desc="" '
                   'clickable="true" bounds="[0,%d][100,%d]" />' % (i, text, res, cls, pkg, i * 100, i * 100 + 50))
    out.append("</hierarchy>")
    return "".join(out)


def test_parse_nodes_reads_texts_and_centres():
    n = upd.parse_nodes(_ui(("Skip", "app.ferry", "", "android.view.View"), ("A &amp; B", "app.ferry", "", "x")))
    assert n[0]["text"] == "Skip" and n[0]["center"] == (50, 25)
    assert n[1]["text"] == "A & B" and n[1]["center"] == (50, 125)
    assert upd.parse_nodes("not xml") == []


def test_walk_decisions_follow_the_22_setup():
    F = "app.ferry"
    media = upd.parse_nodes(_ui(("Step 1 of 4", F, "", "v"), ("Photos and videos", F, "", "v"), ("Skip", F, "", "v"), ("Allow", F, "", "v")))
    assert upd.decide(media)[:2] == ("tap", upd.find_text(media, "Allow"))
    battery = upd.parse_nodes(_ui(("Step 3 of 4", F, "", "v"), ("Let Ferry work with the screen off", F, "", "v"),
                                  ("Skip", F, "", "v"), ("Allow", F, "", "v")))
    assert upd.decide(battery)[:2] == ("tap", upd.find_text(battery, "Skip"))
    system = upd.parse_nodes(_ui(("Allow all", "com.google.android.permissioncontroller",
                                  "com.android.permissioncontroller:id/permission_allow_all_button", "android.widget.Button")))
    assert upd.decide(system)[0] == "tap" and upd.decide(system)[1]["text"] == "Allow all"
    settings = upd.parse_nodes(_ui(("Battery", "com.android.settings", "", "v")))
    assert upd.decide(settings)[0] == "back"
    name = upd.parse_nodes(_ui(("Almost done", F, "", "v"), ("Done", F, "", "v")))
    assert upd.decide(name)[0] == "name" and upd.is_setup(name)
    home = upd.parse_nodes(_ui(*((t, F, "", "v") for t in ("Send", "Other files", "Send", "PC", "TV", "More"))))
    assert upd.decide(home)[0] == "home" and not upd.is_setup(home)
    assert upd.decide([])[0] == "wait"


def test_send_tab_after_the_update():
    """CP243: after the update the Send tab shows (title "Send" + the bar Send · PC · TV · More)."""
    def node(text):
        return {"text": text, "desc": "", "res": "", "pkg": "app.ferry", "center": (1, 1)}
    send_tab = [node(t) for t in ("Send", "Other files", "Send", "PC", "TV", "More")]
    assert upd.is_send_tab(send_tab)
    more_tab = [node(t) for t in ("More", "Feedback", "Send", "PC", "TV", "More")]
    assert not upd.is_send_tab(more_tab)
    home21 = [node(t) for t in ("Ferry", "Send photos & videos", "From PC", "TV")]
    assert not upd.is_send_tab(home21)
    # 2.3 Ph51: the tab PC is called Devices
    new = [node(t) for t in ("Send", "Other files", "Send", "Devices", "TV", "More")]
    assert upd.is_send_tab(new) and upd.tab(new, upd.T_PC)["text"] == "Devices" and upd.tab(send_tab, upd.T_PC)["text"] == "PC"


def test_address_field_prefers_the_labelled_edit_text():
    F = "app.ferry"
    ns = upd.parse_nodes(_ui(("other", F, "", "android.widget.EditText"),
                             ("PC address (e.g. 192.168.1.5)", F, "", "android.widget.EditText")))
    assert upd.address_field(ns)["text"] == "PC address (e.g. 192.168.1.5)"


def test_grants_diff():
    dump = ("    runtime permissions:\n"
            "      android.permission.POST_NOTIFICATIONS: granted=true, flags=[ USER_SET ]\n"
            "      android.permission.READ_MEDIA_IMAGES: granted=false, flags=[ USER_SET ]\n"
            "    install permissions:\n      android.permission.INTERNET: granted=true\n")
    g = upd.granted(dump)
    assert g == {"android.permission.POST_NOTIFICATIONS", "android.permission.INTERNET"}
    assert upd.lost_grants(g, {"android.permission.INTERNET"}) == ["android.permission.POST_NOTIFICATIONS"]
    assert upd.lost_grants(g, g | {"x"}) == []


def test_the_update_job_reads_the_cards_and_the_log():
    assert upd.clock_ms("0:52 of 2:00") == 52_000 and upd.clock_ms("1:02:03 of 2:00:00") == 3_723_000
    assert upd.clock_ms("2:00") is None and upd.clock_ms("12 % read") is None
    assert upd.percent_read("12 % read") == 12 and upd.percent_read("read") is None
    assert upd.chip_text("PC") == "To: PC › Update folder ▾"
    ok = "2026-01-01 10:00:00.000\t127.0.0.1\tUpdate-Phone-22\tPOST\t/api/v1/upload?name=UPD_ONE.jpg&size&root&p\t-\t200\t9\t2\tsaved UPD_ONE.jpg\t-"
    assert [o for _ln, o in upd.uploads(ok + "\n" + ok.replace("UPD_ONE", "UPD_TWO"), "UPD_ONE.jpg")] == ["saved"]
    assert upd.uploads(ok.replace("/api/v1/upload", "/api/v1/ping"), "UPD_ONE.jpg") == []


def test_dpad_towards_a_card():
    def node(text, box, focused=False):
        return {"text": text, "desc": "", "focused": focused, "box": box, "center": ((box[0] + box[2]) // 2, (box[1] + box[3]) // 2)}
    here = node("", (0, 100, 300, 230), True)
    screen = node("", (0, 0, 1920, 1080), True)            # a focused container never hides the card
    assert upd.key_towards([screen, here, node("A", (10, 110, 200, 130))], "A") == "ok"
    assert upd.key_towards([here, node("B", (320, 110, 500, 130))], "B") == "right"
    assert upd.key_towards([here, node("C", (10, 400, 200, 420))], "C") == "down"
    assert upd.key_towards([here, node("D", (10, 10, 200, 30))], "D") == "up"
    assert upd.key_towards([here], "not on the screen") == "down"


def test_the_update_tree_has_what_the_walk_uses(tmp_path):
    import make_fixtures
    make_fixtures.update_tree(str(tmp_path))
    for parts in (upd.PC_FILE, upd.FILM, upd.BOOK):
        assert os.path.isfile(os.path.join(str(tmp_path), *parts)), parts
    assert os.listdir(os.path.join(str(tmp_path), upd.FOLDER)) == []
    assert all(os.path.isfile(os.path.join(FIX, f)) for _n, f in upd.PHOTOS + upd.WAITING)
    assert len({n for n, _f in upd.PHOTOS + upd.WAITING}) == len({f for _n, f in upd.PHOTOS + upd.WAITING}) == 5


def test_the_update_job_stops_the_pc_and_starts_it_again(tmp_path):
    """Ph49a: the waiting send needs PC-N off, then on again with the same folders, port and id."""
    import socket
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    addr = "10.0.2.2:%d" % s.getsockname()[1]
    s.close()
    ferry = os.path.join(HERE, "..", "..", "pc")
    cmd = [sys.executable, "-u", "ferry.py", "--no-open", "--port", addr.split(":")[1], "--discovery-port", "off", "--test-id", "00000000000000aa"]
    for d in ("inbox", "outbox", "data"):
        cmd += ["--%s" % (d if d != "data" else "data-dir"), str(tmp_path / d)]
    first = subprocess.Popen(cmd, cwd=ferry, env=dict(os.environ, FERRY_CI="1"), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    pc = None
    try:
        end = time.time() + 30
        while not upd.answers(addr):
            assert time.time() < end
            time.sleep(0.2)
        pc = upd.PcControl(first.pid, str(tmp_path))
        assert pc.stop(addr) and not upd.answers(addr)
        assert pc.start(addr) and pc.proc.args == cmd
        assert upd.http_json("http://127.0.0.1:%s/api/v1/info" % addr.split(":")[1])["id"] == "00000000000000aa"
    finally:
        first.kill()
        first.wait()
        if pc:
            pc.close()


def test_the_walk_uses_the_words_of_strings_xml():
    """2.2.371's words; after the update the same ones are read again, so a changed text must show here first."""
    with open(os.path.join(HERE, "..", "app", "src", "main", "res", "values", "strings.xml"), encoding="utf-8") as f:
        xml = f.read()
    for t in (upd.T_SAVE_TO_PHONE, upd.T_SEND_HERE, upd.T_SAVED_AS + "%1$s", upd.T_TV_CONTINUE, upd.T_TV_PHONES, upd.T_SEND, upd.T_DEVICES, upd.T_MORE):
        assert ">%s</string>" % t in xml, t
    with open(os.path.join(HERE, "..", "app", "src", "main", "res", "values", "strings_devices.xml"), encoding="utf-8") as f:
        assert ">%s</string>" % upd.T_DOWNLOADS in f.read()


def test_every_pc_of_a_suite_has_an_id_of_its_own():
    """Ph38 (CP321, PR1): all Ferrys of a job run on one machine; started again, a PC keeps its id."""
    with open(os.path.join(HERE, "run_instrumented.sh"), encoding="utf-8") as f:
        sh = f.read()
    starts = [b for b in sh.split('(cd "$d/pc" && ')[1:]]
    assert len(starts) == 4 and all(b.startswith("FERRY_CI=1 exec") for b in starts)      # the third: PC-P (Ph39), the fourth: PC-X (Ph52)
    assert sh.count('--test-id "$(pc_test_id "$name")"') == 2 and sh.count('--test-id "$(pc_test_id P)"') == 1
