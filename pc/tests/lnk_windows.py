"""Shortcuts made by Windows itself (WScript.Shell, as Explorer's own; design 6). Windows only.
As a program: makes the testdata/v2.3/lnk/windows-*.lnk files in a throwaway folder T:\\ (subst) and prints them as
base64, because a CI run can't hand files over. They hold made-up names and the runner's, nothing else."""
import base64
import json
import os
import subprocess
import sys
import tempfile

# WScript.Shell takes only names in the PC's code page; the others go through IShellLinkW, which Explorer uses.
SCRIPT = r"""
$ErrorActionPreference='Stop'
Add-Type -TypeDefinition @'
using System; using System.Runtime.InteropServices; using System.Runtime.InteropServices.ComTypes;
[ComImport, Guid("000214F9-0000-0000-C000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IShellLinkW { void m1(); void m2(); void m3(); void m4(); void m5(); void m6(); void m7(); void m8(); void m9();
  void m10(); void m11(); void m12(); void m13(); void m14(); void m15(); void m16(); void m17();
  void SetPath([MarshalAs(UnmanagedType.LPWStr)] string file); }
[ComImport, Guid("00021401-0000-0000-C000-000000000046")] class ShellLink { }
public static class Lnk { public static void Make(string lnk, string target) {
  object o = new ShellLink(); ((IShellLinkW)o).SetPath(target); ((IPersistFile)o).Save(lnk, true); } }
'@
$s=New-Object -ComObject WScript.Shell
$jobs=[IO.File]::ReadAllText($env:LNK_JOBS, [Text.Encoding]::UTF8) | ConvertFrom-Json
foreach($x in $jobs){
  if ($x[1] -match '[^\u0000-\u00ff]') { [Lnk]::Make($x[0], $x[1]) }
  else { $l=$s.CreateShortcut($x[0]); $l.TargetPath=$x[1]; $l.Save() }
}
"""


def make_shortcuts(pairs, folder):
    """pairs: [(path of the .lnk, target)]"""
    jobs = os.path.join(str(folder), "lnk-jobs.json")
    with open(jobs, "w", encoding="utf-8") as f:
        json.dump([[str(a), str(b)] for a, b in pairs], f)
    r = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", SCRIPT], stdout=subprocess.PIPE,
                       stderr=subprocess.STDOUT, env=dict(os.environ, LNK_JOBS=jobs), timeout=120)
    assert r.returncode == 0, r.stdout.decode("utf-8", "replace")


def main():
    top = tempfile.mkdtemp()
    subprocess.check_call(["subst", "T:", top])
    try:
        os.makedirs("T:\\Docs\\Sub")
        for n in ("notes.txt", "Été.txt", "नमस्ते.txt"):
            with open("T:\\Docs\\" + n, "wb") as f:
                f.write(b"hello notes\n")
        want = [("folder", "T:\\Docs\\Sub"), ("file", "T:\\Docs\\notes.txt"), ("accent", "T:\\Docs\\Été.txt"),
                ("hindi", "T:\\Docs\\नमस्ते.txt"), ("drive", "T:\\"), ("share", "\\\\localhost\\C$\\Windows")]
        make_shortcuts([(os.path.join(top, "windows-%s.lnk" % n), t) for n, t in want], top)
        for n, t in want:
            with open(os.path.join(top, "windows-%s.lnk" % n), "rb") as f:
                print("LNK windows-%s.lnk %s" % (n, base64.b64encode(f.read()).decode()))
    finally:
        subprocess.call(["subst", "T:", "/D"])


if __name__ == "__main__":
    sys.exit(main())
