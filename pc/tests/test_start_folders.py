"""B7: CS201 (a saved folder that is not there now) and CX1 (an older Ferry got the port during an update)."""
import argparse
import json
import os

import ferry


def args():
    return argparse.Namespace(inbox=None, outbox=None)


def test_missing_saved_folder_uses_the_default_and_says_so(tmp_path):
    blocker = tmp_path / "stick"
    blocker.write_text("not a folder")                          # like a drive letter that isn't there
    good = tmp_path / "out"
    conf = {"inbox": str(blocker / "Photos"), "outbox": str(good)}
    a, problems = args(), []
    ferry.folders_from_config(a, conf, problems)
    assert a.inbox is None and a.outbox == str(good) and good.is_dir()
    assert len(problems) == 1 and problems[0].startswith("Ferry can't use %s right now (" % conf["inbox"])
    assert "using the default folder" in problems[0]
    assert conf["inbox"] == str(blocker / "Photos")             # the setting is kept for when the drive is back


def test_saved_folders_that_work_are_used(tmp_path):
    conf = {"inbox": str(tmp_path / "in"), "outbox": str(tmp_path / "out")}
    a, problems = args(), []
    ferry.folders_from_config(a, conf, problems)
    assert (a.inbox, a.outbox, problems) == (conf["inbox"], conf["outbox"], [])
    assert os.listdir(conf["inbox"]) == []                      # no probe file left
    b = argparse.Namespace(inbox="/x", outbox=None)
    ferry.folders_from_config(b, conf, problems)
    assert b.inbox == "/x"                                      # --inbox wins


def installed(tmp_path, app, current):
    folder = tmp_path / "Ferry" / app
    folder.mkdir(parents=True)
    (tmp_path / "Ferry" / "current.json").write_text(json.dumps({"app": current, "previous": None, "pending": True}))
    return str(folder)


class Port:
    """What answers on Ferry's port: a version, or None once it was asked to quit (after ``slow`` looks)."""

    def __init__(self, version, slow=2, stays=False):
        self.version, self.slow, self.stays, self.quits = version, slow, stays, 0

    def fetch(self, port):
        if self.quits and not self.stays:
            self.slow -= 1
            return self.version if self.slow > 0 else None
        return self.version

    def quit(self, port):
        self.quits += 1
        return 200


def take(folder, p, version="2.2.1"):
    logs = []
    ok = ferry.take_over_older(8765, logs.append, folder=folder, version=version, fetch=p.fetch, post_quit=p.quit,
                               sleep=lambda s: None)
    return ok, logs


def test_new_version_takes_over_from_an_older_ferry(tmp_path):
    p = Port("2.2.0")
    assert take(installed(tmp_path, "app-2.2.1", "app-2.2.1"), p) == \
        (True, ["update step=take_over result=ok from=2.2.0 to=2.2.1"])
    assert p.quits == 1


def test_no_take_over_without_reason(tmp_path):
    folder = installed(tmp_path, "app-2.2.1", "app-2.2.1")
    for running in ("2.2.1", "2.2.2", None, "2.2.0-dev"):       # same, newer, nothing, unknown: open its window
        p = Port(running)
        assert take(folder, p) == (False, []) and p.quits == 0
    old = Port("2.2.0")
    assert take(installed(tmp_path / "b", "app-2.2.1", "app-2.2.0"), old) == (False, []) and old.quits == 0   # not current
    plain = tmp_path / "unzipped"
    plain.mkdir()
    assert take(str(plain), old) == (False, []) and old.quits == 0                  # not an installed copy


def test_older_ferry_that_does_not_quit_is_reported(tmp_path):
    p = Port("2.2.0", stays=True)
    ok, logs = take(installed(tmp_path, "app-2.2.1", "app-2.2.1"), p)
    assert not ok and logs == ["update step=take_over result=failed from=2.2.0 to=2.2.1"]
