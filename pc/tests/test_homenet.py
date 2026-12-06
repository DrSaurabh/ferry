"""2.2 S1 (design §7.1, M204, M245): which adapters are home, which peers are answered. Fixture adapter lists."""
import ipaddress

import pytest

import homenet
from homenet import Adapter, HomeNets, home_networks

WIFI = Adapter("Wi-Fi", "Intel(R) Wi-Fi 6 AX201 160MHz", 71, True, "192.168.1.23", 24, True)
ETH = Adapter("Ethernet", "Realtek PCIe GbE Family Controller", 6, True, "192.168.0.10", 24, True)
VPN = Adapter("NordLynx", "WireGuard Tunnel", 6, True, "10.5.0.2", 16, True)
OPENVPN = Adapter("Ethernet 3", "TAP-Windows Adapter V9", 6, True, "10.8.0.6", 24, True)
VETH_EXT = Adapter("vEthernet (External)", "Hyper-V Virtual Ethernet Adapter", 6, True, "192.168.1.40", 24, True)
VETH_WSL = Adapter("vEthernet (WSL)", "Hyper-V Virtual Ethernet Adapter #2", 6, True, "172.29.160.1", 20, False)
HOTSPOT = Adapter("Local Area Connection* 10", "Microsoft Wi-Fi Direct Virtual Adapter #2", 71, True,
                  "192.168.137.1", 24, False)
CORP8 = Adapter("Ethernet", "Intel(R) Ethernet Connection", 6, True, "10.20.30.40", 8, True)
DOWN = Adapter("Wi-Fi 2", "USB Wi-Fi", 71, False, "192.168.5.5", 24, True)
LINKLOCAL = Adapter("Ethernet 2", "USB LAN", 6, True, "169.254.10.10", 16, False)
CGNAT = Adapter("Ethernet 4", "Phone tether", 6, True, "100.64.1.2", 24, True)
PUBLIC = Adapter("Ethernet 5", "ISP modem", 6, True, "81.2.69.160", 24, True)
STATIC = Adapter("Ethernet", "Realtek PCIe GbE", 6, True, "192.168.50.2", 24, False)
FORTUNE = Adapter("Fortune Adapter", "Fortune Wireless Adapter", 71, True, "192.168.8.8", 24, True)


def nets(*adapters):
    return [str(n) for n in home_networks(adapters)[0]]


def test_wifi_is_home():
    assert home_networks([WIFI]) == ([ipaddress.ip_network("192.168.1.0/24")], "ok")


def test_vpn_with_gateway_never_used():
    assert nets(WIFI, VPN, OPENVPN) == ["192.168.1.0/24"]
    assert home_networks([VPN])[1] == "none"


def test_bridged_vethernet_with_gateway_used_wsl_without_not():
    assert nets(VETH_EXT, VETH_WSL) == ["192.168.1.0/24"]          # M245
    assert home_networks([VETH_WSL]) == ([], "none")


def test_mobile_hotspot_without_gateway_not_used_while_wifi_has_one():
    assert nets(WIFI, HOTSPOT) == ["192.168.1.0/24"]


def test_static_lan_without_gateway_drops_the_gateway_rule():
    assert home_networks([STATIC]) == ([ipaddress.ip_network("192.168.50.0/24")], "no_gateway")


def test_corporate_slash8_becomes_slash24():
    assert nets(CORP8) == ["10.20.30.0/24"]


def test_down_linklocal_cgnat_public_never():
    assert home_networks([DOWN, LINKLOCAL, CGNAT, PUBLIC]) == ([], "none")


def test_names_are_whole_words():
    assert nets(FORTUNE) == ["192.168.8.0/24"]                      # "Fortune" is not "Fortinet", "Adapter" not "TAP"


def test_no_adapter():
    assert home_networks([]) == ([], "none")


def test_types_other_than_ethernet_wifi():
    ppp = Adapter("Dial-up", "WAN Miniport (PPP)", 23, True, "192.168.9.2", 24, True)
    tunnel = Adapter("Teredo", "Teredo Tunneling", 131, True, "192.168.9.3", 24, True)
    assert home_networks([ppp, tunnel]) == ([], "none")


@pytest.mark.parametrize("ip,home", [
    ("127.0.0.1", True), ("192.168.1.99", True), ("192.168.1.23", True), ("192.168.2.1", False),
    ("10.5.0.9", False), ("169.254.1.1", False), ("100.64.1.1", False), ("8.8.8.8", False),
    ("::1", False), ("fe80::1", False), ("", False), ("not-an-ip", False), ("192.168.1.256", False),
])
def test_is_home_table(ip, home):
    assert HomeNets(adapters=[WIFI, VPN]).is_home(ip) is home


def test_no_home_adapter_answers_only_this_pc():
    lines = []
    hn = HomeNets(adapters=[VETH_WSL, VPN], log=lines.append)
    assert hn.is_home("127.0.0.1") and not hn.is_home("172.29.160.5") and not hn.is_home("10.5.0.3")
    assert hn.status() == {"nets": [], "reason": "none"}
    assert lines[-1] == "net.ifaces used=none"                      # M245: never "answer everyone"


def test_net_ifaces_lines():
    lines = []
    HomeNets(adapters=[WIFI, VPN, HOTSPOT], log=lines.append)
    assert lines[0] == "net.ifaces name=Wi-Fi type=71 prefix=24 gateway=yes used=yes"
    assert lines[1] == "net.ifaces name=NordLynx type=6 prefix=16 gateway=yes used=no why=vpn"
    assert lines[2].startswith('net.ifaces name="Local Area Connection* 10" type=71') and "why=no_gateway" in lines[2]
    assert lines[3] == "net.ifaces nets=192.168.1.0/24 reason=ok"


def test_loopback_can_be_treated_as_foreign_for_tests():
    assert not HomeNets(adapters=[WIFI], loopback_home=False).is_home("127.0.0.1")


class Clock:
    def __init__(self):
        self.t = 1000.0

    def __call__(self):
        return self.t


def test_refresh_every_60s_and_on_refused_peer_once_per_10s():
    clock, reads = Clock(), []
    current = [[WIFI]]

    def reader():
        reads.append(clock.t)
        return current[0]
    lines = []
    hn = HomeNets(reader=reader, clock=clock, log=lines.append)
    assert len(reads) == 1 and hn.is_home("192.168.1.5") and len(reads) == 1
    assert not hn.is_home("192.168.0.7") and len(reads) == 2         # refused peer -> one re-read
    assert not hn.is_home("192.168.0.7") and len(reads) == 2         # ... not again within 10 s
    current[0] = [WIFI, ETH]                                         # cable plugged in
    clock.t += 11
    assert hn.is_home("192.168.0.7") and len(reads) == 3
    assert "net.ifaces nets=192.168.1.0/24,192.168.0.0/24 reason=ok" in lines   # logged on change
    n = len(lines)
    clock.t += 61
    hn.is_home("192.168.1.5")
    assert len(reads) == 4 and len(lines) == n                       # periodic re-read, unchanged: no new lines


def test_unreadable_list_falls_back_to_own_slash24():
    lines = []
    hn = HomeNets(reader=lambda: None, own_addresses=lambda: ["192.168.7.20"], log=lines.append)
    assert hn.is_home("192.168.7.200") and not hn.is_home("192.168.8.1")
    assert hn.status() == {"nets": ["192.168.7.0/24"], "reason": "subnet_fallback"}
    assert lines == ["net.ifaces nets=192.168.7.0/24 reason=subnet_fallback"]


def test_unreadable_list_and_no_address():
    hn = HomeNets(reader=lambda: None, own_addresses=lambda: [])
    assert hn.status()["reason"] == "none" and not hn.is_home("192.168.1.1") and hn.is_home("127.0.0.1")


def test_read_adapters_off_windows_is_none(monkeypatch):
    monkeypatch.setattr(homenet.os, "name", "posix")
    assert homenet.read_adapters() is None
