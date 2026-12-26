"""Builds .lnk files (MS-SHLLINK) with chosen parts, stdlib only. Run as a program it writes the generated files of
testdata/v2.3/lnk/ (test_lnk.py checks that they are what this makes)."""
import os
import struct

CLSID = bytes.fromhex("0114020000000000c000000000000046")
FOLDER = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "testdata", "v2.3", "lnk")


def z(s, enc="cp1252"):
    return s.encode(enc) + (b"\0\0" if enc == "utf-16-le" else b"\0")


def link_info(base=None, suffix="", net=None, wide=None, wide_suffix=None, drive_type=3):
    """base: local path in the code page (str or bytes); net: \\\\server\\share; wide: the Unicode local path."""
    head = 0x24 if wide is not None or wide_suffix is not None else 0x1C
    blobs, off = b"", {}

    def add(key, data):
        nonlocal blobs
        off[key] = head + len(blobs)
        blobs += data
    if base is not None:
        add("vol", struct.pack("<IIII", 0x11, drive_type, 0x1234, 0x10) + b"\0")
        add("base", base + b"\0" if isinstance(base, bytes) else z(base))
    if net:
        add("net", struct.pack("<IIIII", 0x14 + len(z(net)), 2, 0x14, 0, 0x20000) + z(net))
    add("suffix", z(suffix))
    if wide is not None:
        add("wide", z(wide, "utf-16-le"))
    if wide_suffix is not None:
        add("wide_suffix", z(wide_suffix, "utf-16-le"))
    keys = ["vol", "base", "net", "suffix"] + (["wide", "wide_suffix"] if head == 0x24 else [])
    flags = (1 if base is not None else 0) | (2 if net else 0)
    return struct.pack("<III", head + len(blobs), head, flags) + b"".join(
        struct.pack("<I", off.get(k, 0)) for k in keys) + blobs


def env_block(ansi="", wide=""):
    return struct.pack("<II", 0x314, 0xA0000001) + ansi.encode("cp1252").ljust(260, b"\0") + \
        wide.encode("utf-16-le").ljust(520, b"\0")


def make(info=None, env=None, id_list=None, args=None, flags=0, extra=b""):
    """info: link_info(...); env: env_block(...); args: the arguments (never used by Ferry); extra: blocks before env."""
    f, body = flags | 0x80, b""
    if id_list is not None:
        f |= 0x1
        body += struct.pack("<H", len(id_list) + 2) + id_list + b"\0\0"
    if info is not None:
        f |= 0x2
        body += info
    if args is not None:
        f |= 0x20
        body += struct.pack("<H", len(args)) + args.encode("utf-16-le")
    if env is not None:
        f |= 0x200
        extra += env
    head = struct.pack("<I", 0x4C) + CLSID + struct.pack("<II", f, 0x20)
    return head.ljust(0x4C, b"\0") + body + extra + b"\0\0\0\0"


def local(path, **kw):
    """The usual shortcut to a place on this PC."""
    return make(link_info(path, **kw), id_list=b"\x14\0" + b"\x1f" * 18)


GENERATED = {
    "file.lnk": local("T:\\Docs\\notes.txt"),
    "unicode.lnk": local("T:\\??????\\?.txt", wide="T:\\नमस्ते\\\U0001f600.txt"),
    "shared-folder.lnk": make(link_info("T:\\Docs", "notes.txt", net="\\\\PC\\Docs")),
    "network.lnk": make(link_info(None, "a.txt", net="\\\\server\\share")),
    "environment.lnk": make(env=env_block("%USERPROFILE%\\notes.txt", "%USERPROFILE%\\notes.txt"), args="/x"),
    "control-panel.lnk": make(id_list=b"\x14\0" + b"\x2e" * 18),
}


def main():
    os.makedirs(FOLDER, exist_ok=True)
    for name, data in GENERATED.items():
        with open(os.path.join(FOLDER, name), "wb") as f:
            f.write(data)


if __name__ == "__main__":
    main()
