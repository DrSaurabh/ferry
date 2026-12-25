"""2.3 Ph38 (H248, plan CP321): the PC's id is computed from the machine and only then stored."""
import json
import os
import socket

import pytest

import ferry
import names
from helpers import ROOT, FerryProcess

with open(os.path.join(ROOT, "..", "testdata", "v2.3", "ids.json"), encoding="utf-8") as _f:
    IDS = json.load(_f)
M1, M2 = "11111111-2222-3333-4444-555555555555", "99999999-2222-3333-4444-555555555555"


def ask(path, computer="STUDY", machine=M1, account="mia"):
    """One start of Ferry: the state is read, the id asked."""
    return names.device_id(ferry.State.load(str(path)), computer, machine, account)


@pytest.fixture
def path(tmp_path):
    return tmp_path / "ferry-state.json"


def test_ids():
    assert all(names.id_ok(i) for i in IDS["ok"]) and not any(names.id_ok(i) for i in IDS["bad"])


def test_frozen(path):
    """Never change this value: every PC would become another device and its waiting sends would stay."""
    assert ask(path) == "54b1734c42d06611"


def test_same_after_restart_and_other_spelling(path):
    first = ask(path)
    assert names.id_ok(first) and json.loads(path.read_text())["device_id"] == first
    assert ask(path) == first == ask(path, computer="study", account="Mia")


def test_state_deleted_damaged_or_nonsense(path):
    first = ask(path)
    path.unlink()
    assert ask(path) == first
    for text in ("", "{", "[]", '{"device_id": 5}', '{"device_id": "XYZ", "device_id_machine": 7}',
                 '{"device_id": "fedcba9876543210"}', '{"device_id": ["a"], "device_id_machine": {}}'):
        path.write_text(text)
        assert ask(path) == first, text


def test_state_cannot_be_written(path, monkeypatch):
    def no(*a):
        raise PermissionError("read-only")
    monkeypatch.setattr(ferry.os, "replace", no)
    first = ask(path)
    assert names.id_ok(first) and first == ask(path) and not path.exists()


def test_rewritten_by_22(path):
    """2.2's State keeps only its three keys."""
    first = ask(path)
    d = json.loads(path.read_text())
    path.write_text(json.dumps({k: d[k] for k in ("last_ip", "first_run_done", "first_phone_seen")}))
    assert ask(path) == first


def test_computer_renamed_keeps_the_id(path):
    first = ask(path)
    assert ask(path, computer="KITCHEN") == first


def test_copied_to_another_machine_or_account(path):
    first = ask(path)
    text = path.read_text()
    other = ask(path, machine=M2)
    assert names.id_ok(other) and other != first and ask(path, machine=M2) == other
    path.write_text(text)
    assert ask(path, account="tom") not in (first, other)


def test_no_machine_value(path):
    first = ask(path, machine=None)
    assert names.id_ok(first) and ask(path, machine=None) == first
    text = path.read_text()
    assert ask(path) == first == ask(path, computer="KITCHEN")          # readable again: it stays, and is marked now
    path.write_text(text)
    assert ask(path, computer="KITCHEN", machine=None) is None          # a copy, or a new name: nobody can tell


def test_no_machine_value_and_nothing_writable(path, monkeypatch):
    def no(*a):
        raise PermissionError("read-only")
    monkeypatch.setattr(ferry.os, "replace", no)
    assert ask(path, machine=None) is None


def test_machine_value_unreadable_for_one_start(path):
    """No other id is made up, and the stored one is back at the next start."""
    first = ask(path)
    assert ask(path, machine=None) is None and ask(path) == first


def test_save_says_whether_it_worked_and_tells_once(path, monkeypatch):
    s, told = ferry.State(str(path)), []
    s.on_error = told.append
    assert s.save() is True and told == []
    s.path = str(path / "not" / "there")
    assert s.save() is False and s.save() is False
    assert len(told) == 1 and str(path) not in told[0]


def test_machine_value_linux(tmp_path):
    p = tmp_path / "machine-id"
    for text, want in (("0123456789ABCDEF0123456789abcdef\n", "0123456789abcdef0123456789abcdef"),
                       ("uninitialized\n", None), ("", None), ("short", None)):
        p.write_text(text)
        assert names.machine_value(False, path=str(p)) == want
    p.write_bytes(b"\xff\xfe\x00" * 9)
    assert names.machine_value(False, path=str(p)) is None
    assert names.machine_value(False, path=str(tmp_path / "none")) is None


class Reg:
    HKEY_LOCAL_MACHINE, KEY_READ, KEY_WOW64_64KEY = "HKLM", 1, 0x100

    def __init__(self, value):
        self.value = value

    def OpenKey(self, hive, key, res, access):
        assert (hive, key) == ("HKLM", r"SOFTWARE\Microsoft\Cryptography") and access & self.KEY_WOW64_64KEY
        if self.value is None:
            raise FileNotFoundError(key)
        return self

    def __enter__(self):
        return self

    def __exit__(self, *a):
        pass

    def QueryValueEx(self, k, name):
        assert name == "MachineGuid"
        return self.value, 1


def test_machine_value_windows():
    assert names.machine_value(True, Reg(M1.upper())) == M1
    assert names.machine_value(True, Reg(None)) is None and names.machine_value(True, Reg(7)) is None


@pytest.mark.skipif(not ferry.IS_WIN, reason="Windows")
def test_a_real_windows_has_both_values():
    assert names.machine_value() and names.account_name()


def discover(port):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.settimeout(5)
        s.sendto(b'{"app":"ferry","q":"discover","nonce":"0123456789abcdef"}', ("127.0.0.1", port))
        return s.recvfrom(2048)[0]
    finally:
        s.close()


def info(port):
    import http.client
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    try:
        c.request("GET", "/api/v1/info")
        return json.loads(c.getresponse().read().decode("utf-8"))
    finally:
        c.close()


def test_a_real_ferry_says_its_id_everywhere(tmp_path, monkeypatch):
    monkeypatch.setenv("FERRY_CI", "1")
    seen = []
    for _ in range(2):
        p = FerryProcess(tmp_path, "--discovery-port=0", "--port=0", "--test-id", "c100000000003801")
        try:
            seen += [info(p.port)["id"], json.loads(discover(p.discovery).decode("utf-8"))["id"]]
        finally:
            p.close()
    assert set(seen) == {"c100000000003801"}
    assert json.loads((tmp_path / "data" / ferry.STATE_NAME).read_text())["device_id"] is None   # never stored


def test_test_id_needs_ferry_ci_and_a_right_form(monkeypatch):
    monkeypatch.delenv("FERRY_CI", raising=False)
    with pytest.raises(SystemExit):
        ferry.parse_args(["--test-id", "c100000000003801"])
    monkeypatch.setenv("FERRY_CI", "1")
    assert ferry.parse_args(["--test-id", "c100000000003801"]).test_id == "c100000000003801"
    for bad in ("", "c1", "C100000000003801", "c100000000003801\n"):
        with pytest.raises(SystemExit):
            ferry.parse_args(["--test-id", bad])


def test_without_an_id_the_answers_are_those_of_22(srv):
    assert "id" not in srv.json("GET", "/api/v1/info")[1]
    d = ferry.DiscoveryResponder(0, lambda: {"name": "PC", "port": 1, "id": None}, None, None)
    assert "id" not in json.loads(d.handle(b'{"app":"ferry","q":"discover","nonce":"01234567"}', None))


@pytest.mark.parametrize("name", ["客" * 40, "📺" * 20, '"' * 40, "ट" * 40])
def test_the_reply_fits_into_512_bytes(name):
    assert names.clean_name(name) == name
    d = ferry.DiscoveryResponder(0, lambda: {"name": name, "port": 65535, "id": "f" * 16}, None, None)
    raw = d.handle(json.dumps({"app": "ferry", "q": "discover", "nonce": "a" * 32}).encode(), None)
    assert len(raw) <= 512 and json.loads(raw.decode("utf-8"))["name"] == name
    if name[0] != '"':
        assert name.encode("utf-8") in raw


def test_a_real_ferry_starts_with_the_name_of_its_settings(tmp_path):
    (tmp_path / "data").mkdir()
    (tmp_path / "data" / "ferry-config.json").write_text('{"name": "Study \\ud83d\\udcfa"}', encoding="utf-8")
    p = FerryProcess(tmp_path, "--discovery-port=0", "--port=0")
    try:
        assert info(p.port)["name"] == json.loads(discover(p.discovery).decode("utf-8"))["name"] == "Study 📺"
        assert names.id_ok(info(p.port).get("id")) or names.machine_value() is None
    finally:
        p.close()
