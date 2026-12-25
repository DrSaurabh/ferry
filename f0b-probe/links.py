import os, subprocess, sys, json, ctypes, time
from lnkparse import *
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
b = r"C:\f0b"; L = b + r"\links"; os.makedirs(L, exist_ok=True)
for n in ("Folder", "Фото é", "A long folder name"): os.makedirs(b + "\\" + n, exist_ok=True)
for n in ("Folder\\a.txt", "Фото é\\b.txt", "gone.txt"): open(b + "\\" + n, "w").write("x")
subprocess.run(["cmd", "/c", "mklink", "/J", b + r"\junction", b + r"\Folder"]); subprocess.run(["cmd", "/c", "mklink", "/D", b + r"\symlink", b + r"\Folder"])
print("share", subprocess.run(["net", "share", "f0b=" + b, "/grant:everyone,read"], capture_output=True, text=True).stdout.strip())
print("map", subprocess.run(["net", "use", "Z:", r"\\localhost\f0b"], capture_output=True, text=True))
subprocess.run(["subst", "S:", b + r"\Folder"])
short = ctypes.create_unicode_buffer(300); ctypes.windll.kernel32.GetShortPathNameW(b + r"\A long folder name", short, 300)
T = {"folder": b + r"\Folder", "file": b + r"\Folder\a.txt", "unicode": b + "\\Фото é\\b.txt", "missing": b + r"\gone.txt", "neverexisted": b + r"\nope\x.txt",
     "case": r"c:\F0B\fOLDER\A.TXT", "short": short.value, "driveroot": "C:\\", "nodrive": r"Q:\x\y.txt", "unc": r"\\localhost\f0b\Folder\a.txt", "uncdead": r"\\nosuchhost0\s\x.txt",
     "mapped": r"Z:\Folder\a.txt", "subst": r"S:\a.txt", "env": r"%USERPROFILE%\Documents", "envwin": r"%windir%\notepad.exe", "documents": os.path.expanduser(r"~\Documents"), "desktop": os.path.expanduser(r"~\Desktop"),
     "junction": b + r"\junction\a.txt", "symlink": b + r"\symlink", "control": "::{26EE0668-A00A-44D7-9371-BEB064C98683}", "thispc": "::{20D04FE0-3AEA-1069-A2D8-08002B30309D}", "store": r"shell:AppsFolder\Microsoft.WindowsCalculator_8wekyb3d8bbwe!App", "chain": L + r"\folder.lnk"}
json.dump({"dir": L, "links": T}, open("spec.json", "w", encoding="utf-8"))

open("mk.ps1", "w", encoding="utf-8-sig").write(r"""param($n)
$j=Get-Content -Raw -Encoding UTF8 spec.json|ConvertFrom-Json; $s=New-Object -ComObject WScript.Shell
$l=$s.CreateShortcut((Join-Path $j.dir ($n+'.lnk'))); $l.TargetPath=$j.links.$n; $l.Save()""")
open("kf.ps1", "w").write(r"""param($n)
$sh=New-Object -ComObject Shell.Application; $f=$sh.NameSpace($n); 'ns '+$f.Self.Path; $f.Self.InvokeVerb('link'); Start-Sleep 3""")
def go(f, n):
    t = time.time()
    try: r = subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", f, n], capture_output=True, text=True, timeout=25); print("made", n, "%.1fs" % (time.time() - t), (r.stdout + r.stderr).strip()[:200], flush=True)
    except subprocess.TimeoutExpired: print("TIMEOUT making", n, flush=True)
for n in ("file", "folder", "missing", "chain", "short"): go("mk.ps1", n)
os.remove(b + r"\gone.txt")
from ctypes import wintypes as w
import uuid
o = ctypes.WinDLL("ole32"); o.CoInitializeEx(None, 6)
G = lambda s: ctypes.create_string_buffer(uuid.UUID(s).bytes_le, 16)
def m(p, i, *t): return ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, *t)(ctypes.cast(p, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))).contents[i])
def com(path, resolve):
    p, f = ctypes.c_void_p(), ctypes.c_void_p()
    o.CoCreateInstance(G("00021401-0000-0000-c000-000000000046"), None, 1, G("000214f9-0000-0000-c000-000000000046"), ctypes.byref(p))
    m(p, 0, ctypes.c_void_p, ctypes.c_void_p)(p, ctypes.addressof(G("0000010b-0000-0000-c000-000000000046")), ctypes.addressof(f))
    hr = m(f, 5, w.LPCWSTR, w.DWORD)(f, path, 0); buf = ctypes.create_unicode_buffer(1024); r2 = None; t = time.time()
    if resolve: r2 = m(p, 19, ctypes.c_void_p, w.DWORD)(p, None, 0x1 | 0x8 | 0x10 | 0x20 | 0x40) & 0xffffffff
    h3 = m(p, 3, ctypes.c_void_p, ctypes.c_int, ctypes.c_void_p, w.DWORD)(p, ctypes.addressof(buf), 1024, None, 0)
    return buf.value, hex(h3 & 0xffffffff), hex(r2) if r2 is not None else "", "%.2fs" % (time.time() - t)

def save(target, out):
    p, f = ctypes.c_void_p(), ctypes.c_void_p()
    o.CoCreateInstance(G("00021401-0000-0000-c000-000000000046"), None, 1, G("000214f9-0000-0000-c000-000000000046"), ctypes.byref(p))
    h = m(p, 20, w.LPCWSTR)(p, target); m(p, 0, ctypes.c_void_p, ctypes.c_void_p)(p, ctypes.addressof(G("0000010b-0000-0000-c000-000000000046")), ctypes.addressof(f))
    print("save", hex(h & 0xffffffff), hex(m(f, 6, w.LPCWSTR, w.BOOL)(f, out, 1) & 0xffffffff), ascii(target))
os.makedirs(b + "\\Фото é\\हिन्दी 😀", exist_ok=True); open(b + "\\Фото é\\हिन्दी 😀\\a😀.mp4", "w").close(); os.makedirs(b + "\\été", exist_ok=True)
subprocess.run(["net", "share", "f0b", "/delete", "/y"])
save(b + "\\Фото é\\b.txt", L + "\\u1.lnk"); save(b + "\\Фото é\\हिन्दी 😀\\a😀.mp4", L + "\\u2.lnk"); save(b + "\\été", L + "\\u3.lnk"); save(b + r"\Folder", L + "\\u4_noshare.lnk")
env = {k.lower(): v for k, v in os.environ.items()}; cp = "cp%d" % ctypes.windll.kernel32.GetACP()
desk = os.path.expanduser(r"~\Desktop")
for d in (L,):
    for n in sorted(os.listdir(d)):
        if n.endswith(".lnk"):
            raw = open(d + "\\" + n, "rb").read()
            try: r = parse(raw, cp); t = target(r, env)
            except BadLnk as e: r, t = {}, ("bad", str(e))
            print("==", n, len(raw), "flags=%x" % r.get("flags", 0), {k: r.get(k) for k in ("local", "net", "env", "src", "drive_type", "idlist", "darwin")}); print("   ours", t, "| GetPath", com(d + "\\" + n, False)); print("   Resolve(no ui/search/track/linkinfo)", com(d + "\\" + n, True), flush=True)
