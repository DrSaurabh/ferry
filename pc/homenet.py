"""Ferry 2.2: which peers are "home" (S1, design §7.1 + M204/M245). Python standard library only.

A peer is answered only if it is this PC (127.0.0.1) or its IPv4 address lies inside the network of one of this
PC's own home adapters. Home adapters (M204, M245): up; Ethernet (6) or Wi-Fi (71); private IPv4 (RFC 1918; never
link-local or CGNAT); not a VPN (name tokens, always excluded); a virtual switch (Hyper-V, vEthernet, VMware, ...)
only with an IPv4 default gateway; an IPv4 default gateway (dropped as the last step when nothing passes). Prefixes
shorter than /16 count as the /24 around the PC's own address. Nothing passes -> only this PC is answered
(``used=none``); Ferry never falls back to "answer everyone".

When the adapter list can't be read at all (not Windows, ctypes error) the 2.1 rule is the fallback: a private
peer in the same /24 as one of the PC's private addresses (``subnet_fallback``, design §7.1).
"""
from __future__ import annotations

import ipaddress
import os
import re
import socket
import struct
import threading
import time
from typing import Callable, List, NamedTuple, Optional, Tuple

IF_TYPE_ETHERNET = 6
IF_TYPE_WIFI = 71
HOME_IF_TYPES = (IF_TYPE_ETHERNET, IF_TYPE_WIFI)
# M245: VPN names are always excluded; virtual-switch names only when the adapter has no default gateway.
# Matched as whole words (tokens), case-insensitive: "Adapter" or "Fortune" never match.
VPN_NAMES = ("TAP", "TUN", "WireGuard", "Tailscale", "ZeroTier", "VPN", "AnyConnect", "Fortinet", "Zscaler")
VSWITCH_NAMES = ("Hyper-V", "vEthernet", "VMware", "VirtualBox", "Docker", "Npcap")
REFRESH_S = 60.0              # adapters are read again at most this often while requests come in
REFUSED_REFRESH_S = 10.0      # ... and after a refused peer, at most once per 10 s
CGNAT = ipaddress.ip_network("100.64.0.0/10")
LINK_LOCAL = ipaddress.ip_network("169.254.0.0/16")
RFC1918 = (ipaddress.ip_network("10.0.0.0/8"), ipaddress.ip_network("172.16.0.0/12"),
           ipaddress.ip_network("192.168.0.0/16"))


class Adapter(NamedTuple):
    name: str
    description: str
    if_type: int
    up: bool
    ipv4: str
    prefix: int
    gateway: bool


def _tokens(text: str) -> str:
    return " " + re.sub(r"[^0-9a-z]+", " ", (text or "").lower()).strip() + " "


def _has_name(adapter: Adapter, names) -> bool:
    hay = _tokens(adapter.name) + _tokens(adapter.description)
    return any(_tokens(n) in hay for n in names)


def is_private_v4(ip: str) -> bool:
    """RFC 1918 only (link-local, CGNAT, loopback and public addresses are not a home LAN, M203)."""
    try:
        a = ipaddress.IPv4Address(ip)
    except (ValueError, ipaddress.AddressValueError):
        return False
    return any(a in n for n in RFC1918)


def _network(ipv4: str, prefix: int) -> ipaddress.IPv4Network:
    if not 16 <= prefix <= 32:
        prefix = 24                      # M204: a /8 (corporate) or broken prefix -> the /24 around the PC
    return ipaddress.IPv4Network("%s/%d" % (ipv4, prefix), strict=False)


def why_not(adapter: Adapter, need_gateway: bool) -> Optional[str]:
    """None = a home adapter; otherwise the reason it is not used (logged in ``net.ifaces``)."""
    if not adapter.up:
        return "down"
    if adapter.if_type not in HOME_IF_TYPES:
        return "type"
    if not is_private_v4(adapter.ipv4):
        return "not_private"
    if _has_name(adapter, VPN_NAMES):
        return "vpn"
    if _has_name(adapter, VSWITCH_NAMES) and not adapter.gateway:
        return "virtual_no_gateway"
    if need_gateway and not adapter.gateway:
        return "no_gateway"
    return None


def home_networks(adapters) -> Tuple[List[ipaddress.IPv4Network], str]:
    """(nets, reason): reason "ok" (gateway rule kept), "no_gateway" (dropped, M204 ladder step 1) or "none"."""
    adapters = list(adapters or [])
    for need_gateway, reason in ((True, "ok"), (False, "no_gateway")):
        nets = []
        for a in adapters:
            if why_not(a, need_gateway) is None:
                n = _network(a.ipv4, a.prefix)
                if n not in nets:
                    nets.append(n)
        if nets:
            return nets, reason
    return [], "none"


# ---------------------------------------------------------------- Windows: GetAdaptersAddresses via ctypes

def read_adapters() -> Optional[List[Adapter]]:
    """This PC's IPv4 adapters. None when the list can't be read (not Windows, ctypes error) -> subnet fallback."""
    if os.name != "nt":
        return None
    try:
        return _read_adapters_win()
    except Exception:
        return None


def _read_adapters_win() -> List[Adapter]:
    import ctypes
    from ctypes import wintypes

    class SOCKET_ADDRESS(ctypes.Structure):
        _fields_ = [("lpSockaddr", ctypes.c_void_p), ("iSockaddrLength", ctypes.c_int)]

    class UNICAST(ctypes.Structure):
        pass
    UNICAST._fields_ = [("Length", ctypes.c_ulong), ("Flags", wintypes.DWORD),
                        ("Next", ctypes.POINTER(UNICAST)), ("Address", SOCKET_ADDRESS),
                        ("PrefixOrigin", ctypes.c_int), ("SuffixOrigin", ctypes.c_int), ("DadState", ctypes.c_int),
                        ("ValidLifetime", ctypes.c_ulong), ("PreferredLifetime", ctypes.c_ulong),
                        ("LeaseLifetime", ctypes.c_ulong), ("OnLinkPrefixLength", ctypes.c_uint8)]

    class GATEWAY(ctypes.Structure):
        pass
    GATEWAY._fields_ = [("Length", ctypes.c_ulong), ("Reserved", wintypes.DWORD),
                        ("Next", ctypes.POINTER(GATEWAY)), ("Address", SOCKET_ADDRESS)]

    class ADDRESSES(ctypes.Structure):
        pass
    ADDRESSES._fields_ = [
        ("Length", ctypes.c_ulong), ("IfIndex", wintypes.DWORD), ("Next", ctypes.POINTER(ADDRESSES)),
        ("AdapterName", ctypes.c_char_p), ("FirstUnicastAddress", ctypes.POINTER(UNICAST)),
        ("FirstAnycastAddress", ctypes.c_void_p), ("FirstMulticastAddress", ctypes.c_void_p),
        ("FirstDnsServerAddress", ctypes.c_void_p), ("DnsSuffix", ctypes.c_wchar_p),
        ("Description", ctypes.c_wchar_p), ("FriendlyName", ctypes.c_wchar_p),
        ("PhysicalAddress", ctypes.c_ubyte * 8), ("PhysicalAddressLength", ctypes.c_ulong),
        ("Flags", ctypes.c_ulong), ("Mtu", ctypes.c_ulong), ("IfType", ctypes.c_ulong),
        ("OperStatus", ctypes.c_int), ("Ipv6IfIndex", ctypes.c_ulong), ("ZoneIndices", ctypes.c_ulong * 16),
        ("FirstPrefix", ctypes.c_void_p), ("TransmitLinkSpeed", ctypes.c_uint64),
        ("ReceiveLinkSpeed", ctypes.c_uint64), ("FirstWinsServerAddress", ctypes.c_void_p),
        ("FirstGatewayAddress", ctypes.POINTER(GATEWAY))]

    AF_INET = 2
    GAA_FLAGS = 0x0002 | 0x0004 | 0x0008 | 0x0080   # skip anycast/multicast/DNS, include gateways
    ERROR_BUFFER_OVERFLOW = 111
    fn = ctypes.windll.iphlpapi.GetAdaptersAddresses
    fn.argtypes = [ctypes.c_ulong, ctypes.c_ulong, ctypes.c_void_p, ctypes.c_void_p, ctypes.POINTER(ctypes.c_ulong)]
    fn.restype = ctypes.c_ulong
    size = ctypes.c_ulong(16384)
    for _ in range(4):
        buf = ctypes.create_string_buffer(size.value)
        rc = fn(AF_INET, GAA_FLAGS, None, ctypes.addressof(buf), ctypes.byref(size))
        if rc != ERROR_BUFFER_OVERFLOW:
            break
    if rc == 232:                      # ERROR_NO_DATA: no adapter at all
        return []
    if rc != 0:
        raise OSError("GetAdaptersAddresses: %d" % rc)

    def v4(sa: SOCKET_ADDRESS) -> Optional[str]:
        if not sa.lpSockaddr or sa.iSockaddrLength < 8:
            return None
        raw = ctypes.string_at(sa.lpSockaddr, 8)
        if struct.unpack("<H", raw[:2])[0] != AF_INET:
            return None
        return socket.inet_ntoa(raw[4:8])

    out: List[Adapter] = []
    p = ctypes.cast(buf, ctypes.POINTER(ADDRESSES))
    while p:
        a = p.contents
        gw = False
        g = a.FirstGatewayAddress
        while g:
            ip = v4(g.contents.Address)
            if ip and ip != "0.0.0.0":
                gw = True
            g = g.contents.Next
        u = a.FirstUnicastAddress
        while u:
            ip = v4(u.contents.Address)
            if ip:
                out.append(Adapter(a.FriendlyName or "", a.Description or "", int(a.IfType), a.OperStatus == 1,
                                   ip, int(u.contents.OnLinkPrefixLength), gw))
            u = u.contents.Next
        p = a.Next
    return out


# ---------------------------------------------------------------- the rule, refreshed

def own_private_addresses() -> List[str]:
    """This PC's private IPv4 addresses (route trick + host name), for the subnet fallback."""
    cands = set()
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))       # UDP connect sends nothing; it just picks a route
        cands.add(s.getsockname()[0])
    except OSError:
        pass
    finally:
        s.close()
    try:
        for ai in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            cands.add(ai[4][0])
    except OSError:
        pass
    return sorted(a for a in cands if is_private_v4(a))


class HomeNets:
    """The S1 decision for every server of this PC. Refreshed at start, every 60 s (lazily, when a peer arrives)
    and after a refused peer (at most once per 10 s). Thread-safe.

    ``adapters`` (tests, ``--test-adapters``): a fixed list, never re-read. ``loopback_home=False`` (tests only)
    treats this PC like a foreign peer, so refusal paths can be tested through real sockets (CP207)."""

    def __init__(self, adapters=None, clock=time.monotonic, reader: Callable[[], Optional[List[Adapter]]] = None,
                 log: Optional[Callable[[str], None]] = None, own_addresses: Callable[[], List[str]] = None,
                 loopback_home: bool = True):
        self._fixed = None if adapters is None else list(adapters)
        self.clock = clock
        self.reader = reader or read_adapters
        self.log = log or (lambda line: None)
        self.own_addresses = own_addresses or own_private_addresses
        self.loopback_home = loopback_home
        self._lock = threading.Lock()
        self._nets: List[ipaddress.IPv4Network] = []
        self._reason = "none"
        self._adapters: List[Adapter] = []
        self._own: List[Tuple[str, ipaddress.IPv4Network]] = []
        self._last_read = None
        self._last_refused_read = None
        self._logged_key = None
        self.refresh()

    def refresh(self) -> None:
        adapters = self._fixed if self._fixed is not None else self.reader()
        own = []
        if adapters is None:                                   # can't read the list: 2.1 /24 rule (design §7.1)
            nets = []
            for ip in self.own_addresses():
                n = ipaddress.IPv4Network(ip + "/24", strict=False)
                own.append((ip, n))
                if n not in nets:
                    nets.append(n)
            reason, adapters = ("subnet_fallback" if nets else "none"), []
        else:
            nets, reason = home_networks(adapters)
            own = [(a.ipv4, _network(a.ipv4, a.prefix)) for a in adapters if why_not(a, reason == "ok") is None]
        with self._lock:
            self._nets, self._reason, self._adapters, self._own = nets, reason, list(adapters), own
            self._last_read = self.clock()
            key = (tuple(adapters), tuple(nets), reason)
            changed = key != self._logged_key
            self._logged_key = key
        if changed:
            for line in self.lines():
                self.log(line)

    def lines(self) -> List[str]:
        """``net.ifaces`` lines (M204/M245): one per adapter, then the summary."""
        with self._lock:
            nets, reason, adapters = list(self._nets), self._reason, list(self._adapters)
        out = []
        need_gateway = reason == "ok"
        for a in adapters:
            why = why_not(a, need_gateway)
            out.append("net.ifaces name=%s type=%d prefix=%d gateway=%s used=%s%s" % (
                _q(a.name or a.description), a.if_type, a.prefix, "yes" if a.gateway else "no",
                "no" if why else "yes", (" why=" + why) if why else ""))
        if reason == "none":
            out.append("net.ifaces used=none")
        else:
            out.append("net.ifaces nets=%s reason=%s" % (",".join(str(n) for n in nets), reason))
        return out

    def _maybe_refresh(self, refused: bool) -> bool:
        if self._fixed is not None:
            return False
        now = self.clock()
        with self._lock:
            last = self._last_read
            if refused:
                if self._last_refused_read is not None and now - self._last_refused_read < REFUSED_REFRESH_S:
                    return False
                self._last_refused_read = now
            elif last is not None and now - last < REFRESH_S:
                return False
        self.refresh()
        return True

    def _inside(self, a: ipaddress.IPv4Address) -> bool:
        with self._lock:
            return any(a in n for n in self._nets)

    def is_home(self, ip: str) -> bool:
        try:
            a = ipaddress.IPv4Address(ip)
        except (ValueError, ipaddress.AddressValueError):
            return False                                       # IPv6 and anything odd (servers bind IPv4 only)
        if a.is_loopback:
            return self.loopback_home
        if not is_private_v4(ip) or a in LINK_LOCAL or a in CGNAT:
            return False
        self._maybe_refresh(False)
        if self._inside(a):
            return True
        if self._maybe_refresh(True):                          # a new adapter / address since the last read?
            return self._inside(a)
        return False

    def broadcasts(self) -> List[Tuple[str, str]]:
        """2.3 (design 5.1): (own address, broadcast address) of every home adapter, to search for other devices from."""
        self._maybe_refresh(False)
        with self._lock:
            return [(ip, str(n.broadcast_address) if n.prefixlen < 31 else "255.255.255.255") for ip, n in self._own]

    def status(self) -> dict:
        with self._lock:
            return {"nets": [str(n) for n in self._nets], "reason": self._reason}


def _q(v: str) -> str:
    v = (v or "").replace("\\", "\\\\").replace('"', '\\"').replace("\n", " ")
    return '"%s"' % v if (not v or re.search(r'[\s"=]', v)) else v
