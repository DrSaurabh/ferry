"""2.2 Ph26c (design M207(4)): the Status page's firewall / Public-network hint and its net.hint log line."""
import types

import ferry


class Tracker:
    def __init__(self, seen=None):
        self.seen = seen or {}

    def last_seen_copy(self):
        return dict(self.seen)


def app(seen=None, category=None):
    ev = []
    a = types.SimpleNamespace(tracker=Tracker(seen), primary="192.168.1.5", reqlog_event=ev.append,
                              net_category_asked=category is not None, net_category=category)
    return a, ev


def test_not_windows_no_hint():
    a, ev = app(category="Public")
    assert ferry.net_hint(a, is_win=False) == "" and ev == []


def test_public_network_hint_logged_once():
    a, ev = app(category="Public")
    assert "Public network" in ferry.net_hint(a, is_win=True)
    assert "Public network" in ferry.net_hint(a, is_win=True)
    assert ev == ["net.hint shown=public_network"]


def test_firewall_hint_only_ten_minutes_after_setup():
    a, ev = app(category="Private")
    a.setup_done_at = 1000.0
    assert ferry.net_hint(a, now=lambda: 1000.0 + 599, is_win=True) == ""
    assert "Windows Firewall" in ferry.net_hint(a, now=lambda: 1000.0 + 600, is_win=True)
    assert ev == ["net.hint shown=firewall"]


def test_no_hint_once_a_device_reached_ferry():
    a, ev = app(seen={"192.168.1.20": ("Phone", 5.0)}, category="Public")
    assert ferry.net_hint(a, is_win=True) == "" and ev == []
    a, ev = app(seen={"127.0.0.1": ("PC", 5.0)}, category="Public")       # the PC itself does not count
    assert ferry.net_hint(a, is_win=True) != ""


def test_profile_read_once_in_the_background():
    a, ev = app()
    a.net_category_asked = False
    calls = []

    def cat(ip):
        calls.append(ip)
        return "Public"
    ferry.net_hint(a, category=cat, is_win=True)
    import time
    for _ in range(50):
        if getattr(a, "net_category", None) == "Public":
            break
        time.sleep(0.02)
    ferry.net_hint(a, category=cat, is_win=True)
    assert calls == ["192.168.1.5"] and ev == ["net.hint shown=public_network"]
