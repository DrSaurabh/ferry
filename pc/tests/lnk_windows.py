"""Shortcuts made by Windows itself (WScript.Shell, as Explorer's own; design 6). Windows only.
As a program: makes the testdata/v2.3/lnk/windows-*.lnk files in a throwaway folder T:\\ (subst) and prints them as
base64, because a CI run can't hand files over. They hold made-up names and the runner's, nothing else."""
import base64
import json
import os
import subprocess
import sys
import tempfile

SCRIPT = ("$ErrorActionPreference='Stop'; [Console]::InputEncoding=[Text.Encoding]::UTF8; "
          "$s=New-Object -ComObject WScript.Shell; $j=[IO.File]::ReadAllText($env:LNK_JOBS) | ConvertFrom-Json; "
          "foreach($x in $j){$l=$s.CreateShortcut($x[0]); $l.TargetPath=$x[1]; $l.Save()}")


def make_shortcuts(pairs, folder):
    """pairs: [(path of the .lnk, target)]"""
    jobs = os.path.join(str(folder), "lnk-jobs.json")
    with open(jobs, "w", encoding="utf-8") as f:
        json.dump([[str(a), str(b)] for a, b in pairs] + [], f)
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
                ("hindi", "T:\\Docs\\नमस्ते.txt"), ("drive", "T:\\"), ("share", "\\\\localhost\\C$\\Windows"),
                ("control", "::{20D04FE0-3AEA-1069-A2D8-08002B30309D}")]
        make_shortcuts([(os.path.join(top, "windows-%s.lnk" % n), t) for n, t in want], top)
        for n, t in want:
            with open(os.path.join(top, "windows-%s.lnk" % n), "rb") as f:
                print("LNK windows-%s.lnk %s" % (n, base64.b64encode(f.read()).decode()))
    finally:
        subprocess.call(["subst", "T:", "/D"])


if __name__ == "__main__":
    sys.exit(main())
