"""2.2 Ph26c (design M207(6), §9.4; plan CP233): finding a 2.1 Ferry folder and copying its state, settings and
logs into data\\ (copy, never move; nothing overwritten); a copied config whose inbox is refused -> default."""
import json
import os

import config
import setup_win as S


def old_ferry(folder, state='{"first_phone_seen": true}'):
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "ferry.py").write_text("# 2.1\n")
    (folder / "ferry-state.json").write_text(state)
    return folder


def test_finds_next_to_the_unzipped_folder_and_in_user_folders(tmp_path):
    src = tmp_path / "Downloads" / "Ferry-2.2.300" / "Ferry"
    src.mkdir(parents=True)
    (src / "ferry.py").write_text("")                     # the 2.2 folder itself never counts
    (src / "ferry-state.json").write_text("{}")
    a = old_ferry(tmp_path / "Downloads" / "Ferry-2.1.250" / "Ferry")
    b = old_ferry(tmp_path / "Documents" / "Ferry")
    old_ferry(tmp_path / "Documents" / "Other")           # not Ferry*: not looked at
    (tmp_path / "Desktop" / "Ferry stuff").mkdir(parents=True)   # Ferry* without the two files
    found = S.find_old_ferry(str(src), [str(tmp_path / n) for n in ("Documents", "Desktop", "Downloads")])
    assert sorted(found) == sorted([str(a), str(b)])


def test_nothing_found(tmp_path):
    src = tmp_path / "x" / "Ferry"
    src.mkdir(parents=True)
    assert S.find_old_ferry(str(src), [str(tmp_path / "nope")]) == []


def test_copy_never_moves_and_never_overwrites(tmp_path):
    old = old_ferry(tmp_path / "old")
    (old / "logs" / "devices").mkdir(parents=True)
    (old / "logs" / "ferry-log.txt").write_text("old log")
    (old / "logs" / "devices" / "app-log.txt").write_text("phone log")
    data = tmp_path / "data"
    (data / "logs").mkdir(parents=True)
    (data / "logs" / "ferry-log.txt").write_text("new log")
    n = S.copy_old_ferry(str(old), str(data))
    assert n == 2
    assert json.loads((data / "ferry-state.json").read_text()) == {"first_phone_seen": True}
    assert (data / "logs" / "ferry-log.txt").read_text() == "new log"          # not overwritten
    assert (data / "logs" / "devices" / "app-log.txt").read_text() == "phone log"
    assert (old / "ferry-state.json").is_file() and (old / "logs" / "ferry-log.txt").is_file()   # copy, not move
    assert "migrate result=ok items=2" in (data / "launcher.log").read_text()


def test_copied_config_with_a_refused_inbox_falls_back_to_default(tmp_path):
    old = old_ferry(tmp_path / "old")
    (old / "ferry-config.json").write_text(json.dumps({"inbox": str(tmp_path / "Windows" / "System32")}))
    data = tmp_path / "data"
    S.copy_old_ferry(str(old), str(data))
    cfg, problems = config.load_config(str(data / "ferry-config.json"),
                                       dest_check=lambda p: "a system folder" if "System32" in p else None)
    assert cfg["inbox"] is None and any("System32" in p for p in problems)


def test_first_install_lists_old_folders_for_the_window(tmp_path):
    from test_setup_win import make_zip_folder
    src, app = make_zip_folder(tmp_path, name="Downloads")
    old = old_ferry(tmp_path / "Documents" / "Ferry")
    rc = S.install(src, app, str(tmp_path / "la"), False, say=lambda t: None, start=lambda d: 0,
                   user_dirs=[str(tmp_path / "Documents")])
    data = tmp_path / "la" / "Ferry" / "data"
    assert rc == 0 and json.loads((data / S.FOUND_NAME).read_text()) == {"found": [str(old)]}
    assert "pc.setup step=migrate result=found count=1" in (data / "launcher.log").read_text()
    assert not (data / "ferry-state.json").exists()        # nothing copied until the person says Copy
