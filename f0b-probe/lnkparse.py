"""Prototype: read-only MS-SHLLINK reader. parse(bytes) -> dict; never raises anything but BadLnk."""
import re, struct
MAX = 1 << 20
CLSID = bytes.fromhex("0114020000000000c000000000000046")
F = dict(idlist=1, linkinfo=2, name=4, rel=8, wd=16, args=32, icon=64, uni=128, nolinkinfo=256, exp=512, darwin=4096, noexp=1 << 20)
VARS = {"userprofile", "homedrive", "homepath", "public", "onedrive", "systemdrive"}
class BadLnk(Exception): pass

def _u(b, o, f):
    n = struct.calcsize(f)
    if o < 0 or o + n > len(b): raise BadLnk("short")
    return struct.unpack_from(f, b, o)[0]

def _az(b, o, cp):
    if not 0 < o < len(b): raise BadLnk("offset")
    e = b.find(b"\0", o)
    if e < 0: raise BadLnk("unterminated")
    try: return b[o:e].decode(cp)
    except (UnicodeDecodeError, LookupError): return None     # never guess a name

def _wz(b, o):
    if not 0 < o < len(b): raise BadLnk("offset")
    e = o
    while True:
        if e + 2 > len(b): raise BadLnk("unterminated")
        if b[e:e + 2] == b"\0\0": break
        e += 2
    try: return b[o:e].decode("utf-16-le")
    except UnicodeDecodeError: return None

def parse(d, codepage="cp1252"):
    if len(d) > MAX or len(d) < 76 or _u(d, 0, "<I") != 0x4C or d[4:20] != CLSID: raise BadLnk("header")
    fl, attrs = _u(d, 20, "<I"), _u(d, 24, "<I")
    r = dict(flags=fl, is_dir=bool(attrs & 16), local=None, net=None, env=None, darwin=bool(fl & F["darwin"]),
             idlist=False, src=None, drive_type=None)
    o = 76
    if fl & F["idlist"]:
        n = _u(d, o, "<H"); r["idlist"] = n > 2; o += 2 + n
        if o > len(d): raise BadLnk("idlist")
    if fl & F["linkinfo"]:
        size = _u(d, o, "<I")
        if size < 0x1C or o + size > len(d): raise BadLnk("linkinfo")
        li = d[o:o + size]; o += size
        hs, lf = _u(li, 4, "<I"), _u(li, 8, "<I")
        if not fl & F["nolinkinfo"]:
            uni = hs >= 0x24
            if lf & 1:
                v = _u(li, 12, "<I")
                r["drive_type"] = _u(li, v + 4, "<I")
                base = _wz(li, _u(li, 28, "<I")) if uni else _az(li, _u(li, 16, "<I"), codepage)
                suf = _wz(li, _u(li, 32, "<I")) if uni else _az(li, _u(li, 24, "<I"), codepage)
                if base is None or suf is None: raise BadLnk("text")
                r["local"] = base + ("\\" if suf and base and not base.endswith("\\") else "") + suf
                r["src"] = "unicode" if uni else "ansi"
            if lf & 2:
                n = _u(li, 20, "<I")
                nl = li[n:n + _u(li, n, "<I")]
                r["net"] = _az(nl, _u(nl, 8, "<I"), codepage) or "?"
    for k in ("name", "rel", "wd", "args", "icon"):
        if fl & F[k]:
            o += 2 + _u(d, o, "<H") * (2 if fl & F["uni"] else 1)
            if o > len(d): raise BadLnk("strings")
    for _ in range(64):
        if o + 4 > len(d): break
        n = _u(d, o, "<I")
        if n < 4: break
        if n < 8 or o + n > len(d): raise BadLnk("extra")
        if _u(d, o + 4, "<I") == 0xA0000001 and n == 0x314 and fl & F["exp"] and not fl & F["noexp"]:
            try: w = d[o + 268:o + 788].decode("utf-16-le").split("\0")[0]
            except UnicodeDecodeError: w = None
            r["env"] = w or None
        o += n
    return r

RX = re.compile(r"^([A-Za-z]):\\(.*)$", re.S)
def target(r, env):
    """('path', 'C:\\x') | ('refuse', reason). Text only: touches no disk and no network."""
    p = r["local"]
    if not p and r["env"]:
        def sub(m):
            k = m.group(1).lower()
            return env.get(k, "\0") if k in VARS else "\0"
        p = re.sub(r"%([^%]+)%", sub, r["env"])
        if "\0" in p: return "refuse", "special"
    if not p: return "refuse", "network" if r["net"] else "special"
    if p.startswith(("\\\\", "//")): return "refuse", "network"
    m = RX.match(p)
    if not m: return "refuse", "special"
    if r["net"] or r["drive_type"] == 4: return "refuse", "network"
    parts = m.group(2).rstrip("\\").split("\\") if m.group(2).strip("\\") else []
    if any(x in ("", ".", "..") or "/" in x or ":" in x for x in parts): return "refuse", "special"
    return "path", (m.group(1).upper(), parts)
