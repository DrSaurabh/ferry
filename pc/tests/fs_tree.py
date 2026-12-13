"""Generated explorer fixture tree for the fs tests (no real user files; PO218)."""
import os
import subprocess
import sys

import fsguard

IS_WIN = os.name == "nt"


def set_hidden(path):
    if IS_WIN:
        import ctypes
        assert ctypes.windll.kernel32.SetFileAttributesW(str(path), 0x2)


def make_tree(tmp_path):
    """tmp/root (test drive "T"), tmp/outside (must never be reachable), tmp/inbox, tmp/outbox."""
    root = tmp_path / "root"
    outside = tmp_path / "outside"
    for d in (root / "Photos" / "2024", root / "Docs", root / "Blocked" / "inner", root / "Users" / "bob" / "AppData",
              root / "Users" / "bob" / ".ssh", root / "Users" / "bob" / "Pictures", root / "$Recycle.Bin",
              root / "System Volume Information", root / "Recovery", outside, tmp_path / "inbox",
              tmp_path / "outbox"):
        d.mkdir(parents=True, exist_ok=True)
    (root / "Photos" / "2024" / "a.jpg").write_bytes(b"\xff\xd8photo-a\xff\xd9")
    (root / "Photos" / "b.mp4").write_bytes(b"video-b" * 10)
    (root / "Docs" / "book.epub").write_bytes(b"PK-epub")
    (root / "Docs" / "notes.txt").write_bytes(b"hello notes\n")
    (root / "Docs" / "Ferry.apk").write_bytes(b"PK-apk")
    (root / "Docs" / "paper.pdf").write_bytes(b"%PDF-1.4")
    (root / "Docs" / "other.bin").write_bytes(b"\x00\x01")
    (root / "zeta.txt").write_bytes(b"z")
    (root / "Alpha.txt").write_bytes(b"alpha")
    (root / "desktop.ini").write_bytes(b"[x]")
    (root / "thumbs.db").write_bytes(b"x")
    (root / "~$draft.docx").write_bytes(b"x")
    (root / "Users" / "bob" / ".ssh" / "id").write_bytes(b"secret")
    (root / "Users" / "bob" / "AppData" / "x.txt").write_bytes(b"secret")
    (root / "Blocked" / "inner" / "x.txt").write_bytes(b"secret")
    (outside / "secret.txt").write_bytes(b"outside secret")
    hidden = root / ("Hidden" if IS_WIN else ".hidden")
    hidden.mkdir()
    (hidden / "h.txt").write_bytes(b"h")
    set_hidden(hidden)
    hf = root / ("hiddenfile.txt" if IS_WIN else ".hiddenfile.txt")
    hf.write_bytes(b"h")
    set_hidden(hf)
    links = {}
    try:
        os.symlink(str(outside), str(root / "link_out"), target_is_directory=True)
        os.symlink(str(root / "Photos"), str(root / "link_in"), target_is_directory=True)
        os.symlink(str(outside / "secret.txt"), str(root / "link_file.txt"))
        links["symlink"] = True
    except (OSError, NotImplementedError):
        links["symlink"] = False
    if IS_WIN:
        r = subprocess.run(["cmd", "/c", "mklink", "/J", str(root / "junction_out"), str(outside)],
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        links["junction"] = r.returncode == 0
    return root, outside


def roots_for(tmp_path, root):
    return fsguard.RootsTable(lambda: [
        fsguard.Root("inbox", "Ferry inbox", "inbox", os.path.realpath(str(tmp_path / "inbox"))),
        fsguard.Root("outbox", "Ferry outbox", "outbox", os.path.realpath(str(tmp_path / "outbox"))),
        fsguard.Root("T", "Test disk (T:)", "drive", os.path.realpath(str(root)))])


def guard_for(tmp_path, root, clock=None):
    kw = {"clock": clock} if clock else {}
    g = fsguard.FsGuard(roots_for(tmp_path, root), [str(root / "Blocked")], **kw)
    g.profiles_dir = os.path.realpath(str(root / "Users"))
    return g


SECRET_NAMES = ["Blocked", "AppData", ".ssh", "$Recycle.Bin", "System Volume Information", "Recovery", "desktop.ini",
                "thumbs.db", "~$draft.docx", "Hidden", ".hidden", "hiddenfile.txt", ".hiddenfile.txt", "link_out",
                "link_in", "link_file.txt", "junction_out"]

__all__ = ["make_tree", "roots_for", "guard_for", "SECRET_NAMES", "IS_WIN", "sys"]
