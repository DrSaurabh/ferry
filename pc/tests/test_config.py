"""2.2 Ph26a: data\\ferry-config.json read leniently, written atomically (design §9.2, CP233, M244(2))."""
import json
import os

import pytest

import config
import fsguard

IS_WIN = os.name == "nt"


def write(tmp_path, data):
    p = tmp_path / "ferry-config.json"
    p.write_text(data if isinstance(data, str) else json.dumps(data), encoding="utf-8")
    return str(p)


def test_missing_file_is_defaults(tmp_path):
    cfg, problems = config.load_config(str(tmp_path / "none.json"), fsguard.dest_rule)
    assert problems == [] and cfg["_file"] == "missing" and cfg["port"] == 8765 and cfg["start_with_windows"] is True
    assert cfg["updates"] == {"check": True, "auto_install": False} and cfg["log_detail"] == "detailed"


def test_good_file_and_unknown_keys_kept(tmp_path):
    p = write(tmp_path, {"schema": 1, "port": 9001, "start_with_windows": False, "future": {"x": 1},
                         "updates": {"check": False, "later": 3}, "log_detail": "normal", "per_phone_folders": True})
    cfg, problems = config.load_config(p, fsguard.dest_rule)
    assert problems == [] and cfg["_file"] == "ok"
    assert cfg["port"] == 9001 and cfg["start_with_windows"] is False and cfg["future"] == {"x": 1}
    assert cfg["updates"] == {"check": False, "auto_install": False, "later": 3}
    config.save_config(p, cfg)
    again = json.load(open(p, encoding="utf-8"))
    assert again["future"] == {"x": 1} and "_file" not in again


@pytest.mark.parametrize("key,value,word", [("port", "8765x", "8765"), ("port", 70000, "8765"), ("port", True, "8765"),
                                            ("start_with_windows", "yes", "on"), ("log_detail", "loud", "detailed"),
                                            ("per_phone_folders", 1, "off"), ("schema", "1", "1")])
def test_bad_value_default_and_message_file_untouched(tmp_path, key, value, word):
    p = write(tmp_path, {key: value})
    before = open(p, "rb").read()
    cfg, problems = config.load_config(p, fsguard.dest_rule)
    assert cfg[key] == config.DEFAULTS[key]
    assert problems == ["ferry-config.json has a mistake in '%s' - using %s" % (key, word)]
    assert open(p, "rb").read() == before                       # never rewritten while invalid


def test_window_message_wording(tmp_path):
    cfg, problems = config.load_config(write(tmp_path, {"port": "x"}), None)
    assert problems == ["ferry-config.json has a mistake in 'port' - using 8765"]   # design §9.2


@pytest.mark.parametrize("text", ["{not json", "[1, 2]", "", "\x00\x01"])
def test_not_json_is_invalid(tmp_path, text):
    cfg, problems = config.load_config(write(tmp_path, text), fsguard.dest_rule)
    assert cfg["_file"] == "invalid" and cfg["port"] == 8765
    assert problems == ["ferry-config.json has a mistake - using the defaults"]


def test_bad_updates_values(tmp_path):
    cfg, problems = config.load_config(write(tmp_path, {"updates": {"check": "no"}}), None)
    assert cfg["updates"]["check"] is True and problems == ["ferry-config.json has a mistake in 'updates.check' - using on"]
    cfg, problems = config.load_config(write(tmp_path, {"updates": 5}), None)
    assert cfg["updates"] == config.DEFAULTS["updates"] and len(problems) == 1


def test_folder_rule_applied(tmp_path):
    good = tmp_path / "Inbox here"
    good.mkdir()
    calls = []

    def rule(p):
        calls.append(p)
        return "Ferry doesn't put files straight into a user folder. Choose a folder inside it." if "bad" in p else None
    p = write(tmp_path, {"inbox": str(good), "outbox": str(tmp_path / "bad")})
    cfg, problems = config.load_config(p, rule)
    assert cfg["inbox"] == str(good) and cfg["outbox"] is None
    assert len(problems) == 1 and "as the outbox" in problems[0] and "using the default folder" in problems[0]
    assert "a user folder" in problems[0]
    cfg, problems = config.load_config(write(tmp_path, {"inbox": "relative/path"}), rule)
    assert cfg["inbox"] is None and problems == ["ferry-config.json has a mistake in 'inbox' - using the default folder"]


@pytest.mark.skipif(not IS_WIN, reason="Windows folders")
@pytest.mark.parametrize("folder", [
    os.path.join(os.environ.get("APPDATA", "C:\\x"), "Microsoft", "Windows", "Start Menu", "Programs", "Startup"),
    os.environ.get("USERPROFILE", "C:\\Users\\x"),
    os.path.join(os.environ.get("USERPROFILE", "C:\\Users\\x"), ".ssh"),
    os.environ.get("SystemDrive", "C:") + "\\",
    os.environ.get("SystemRoot", "C:\\Windows")])
def test_windows_refused_inbox(tmp_path, folder):
    """CP233 / M244(2): Startup, the profile root, a dot-folder, C:\\ and Windows are refused → default."""
    cfg, problems = config.load_config(write(tmp_path, {"inbox": folder}), fsguard.dest_rule)
    assert cfg["inbox"] is None and len(problems) == 1 and "using the default folder" in problems[0]


def test_posix_refused_inbox(tmp_path):
    if IS_WIN:
        pytest.skip("POSIX rows")
    home = os.path.expanduser("~")
    for folder in (home, os.path.join(home, ".ssh"), str(tmp_path / "x" / "Startup")):
        cfg, problems = config.load_config(write(tmp_path, {"inbox": folder}), fsguard.dest_rule)
        assert cfg["inbox"] is None and len(problems) == 1, folder


def test_save_is_atomic(tmp_path, monkeypatch):
    p = str(tmp_path / "ferry-config.json")
    config.save_config(p, dict(config.defaults(), _file="ok"))
    assert json.load(open(p))["schema"] == 1 and not os.path.exists(p + ".tmp")
    real = os.replace
    seen = []
    monkeypatch.setattr(os, "replace", lambda a, b: (seen.append((a, b)), real(a, b)))
    config.save_config(p, config.defaults())
    assert seen == [(p + ".tmp", p)]


def test_apply_settings():
    cfg = config.defaults()
    new, changed = config.apply_settings(cfg, {"start_with_windows": False, "port": "9000", "updates": {"check": False}})
    assert changed == ["start_with_windows", "port", "updates.check"] and new["port"] == 9000
    assert cfg["port"] == 8765                                   # a copy
    assert config.apply_settings(new, {"port": 9000}) == (new, [])
    for bad in ({"port": 80}, {"port": "abc"}, {"start_with_windows": 1}, {"log_detail": "x"}, {"updates": {"check": "y"}}):
        with pytest.raises(ValueError):
            config.apply_settings(cfg, bad)


def test_name(tmp_path):
    """2.3 (B2): cleaned; empty or missing = the computer's name; a wrong type becomes one plain line."""
    p = str(tmp_path / "c.json")
    for raw, want, n in (("  Study \u202e PC ", "Study PC", 0), ("", None, 0), (None, None, 0), ("x" * 50, "x" * 40, 0),
                         (5, None, 1), (["a"], None, 1)):
        with open(p, "w", encoding="utf-8") as f:
            json.dump({"name": raw}, f)
        cfg, problems = config.load_config(p)
        assert (cfg["name"], len(problems)) == (want, n), raw
    assert config.apply_settings(config.defaults(), {"name": " Küche\n"})[0]["name"] == "Küche"
    assert config.apply_settings(config.defaults(), {"name": "\u200b"})[1] == []
    with pytest.raises(ValueError):
        config.apply_settings(config.defaults(), {"name": None})
