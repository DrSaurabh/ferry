import os, sys, subprocess, time, socket, ctypes, shutil
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
def ps(c, t=180):
    r = subprocess.run(["powershell", "-NoProfile", "-Command", c], capture_output=True, text=True, timeout=t); return (r.stdout + r.stderr).strip()
def dp(s):
    open("dp.txt", "w").write(s); r = subprocess.run(["diskpart", "/s", "dp.txt"], capture_output=True, text=True); return r.stdout.strip().splitlines()[-1:]
RT = os.path.abspath(sys.argv[1]); PC = os.path.abspath(sys.argv[2])
print("python signature:", ps("Get-ChildItem '%s' -Include *.exe,*.dll,*.pyd -Recurse | Get-AuthenticodeSignature | Group-Object Status | %%{ $_.Name+'='+$_.Count }" % RT))
print("tkinter in runtime:", subprocess.run([RT + r"\python.exe", "-I", "-c", "import tkinter"], capture_output=True, text=True).stderr.strip()[-80:])
print("runtime size MB", sum(os.path.getsize(os.path.join(a, f)) for a, _, c in os.walk(RT) for f in c) >> 20)
for fs, L in (("exfat", "V"), ("fat32", "W"), ("ntfs", "X")):
    v = r"C:\f0b_%s.vhdx" % fs
    print("\n#####", fs, dp("create vdisk file=%s maximum=600 type=expandable\nselect vdisk file=%s\nattach vdisk\ncreate partition primary\nformat fs=%s quick label=FERRY\nassign letter=%s\n" % (v, v, fs, L)))
    D = L + ":\\"
    if not os.path.isdir(D): print("no drive"); continue
    print("GetDriveType", ctypes.windll.kernel32.GetDriveTypeW(D))
    shutil.copytree(RT, D + r"Ferry\runtime"); shutil.copytree(PC, D + r"Ferry\app-2.3.0", ignore=shutil.ignore_patterns("tests", "tools", "__pycache__"))
    A = D + r"Ferry\app-2.3.0"
    for name, fn in {"ads": lambda: open(D + "a.txt:Zone.Identifier", "w").write("x"), "replace": lambda: (open(D + "r1", "w").close(), open(D + "r2", "w").close(), os.replace(D + "r1", D + "r2")),
                     "rename onto existing refused": lambda: (open(D + "r1", "w").close(), os.rename(D + "r1", D + "r2")), "fsync": lambda: (lambda f: (f.write(b"x"), f.flush(), os.fsync(f.fileno())))(open(D + "s", "wb")),
                     "mtime": lambda: (os.utime(D + "r2", ns=(10**18 + 123456789, 10**18 + 123456789)), os.stat(D + "r2").st_mtime_ns - 10**18)[1]}.items():
        try: print(name, "->", fn())
        except OSError as e: print(name, "-> ERR", e.winerror, e.strerror)
    e = dict(os.environ, FERRY_CI="1"); data = D + r"Ferry\data"; os.makedirs(data); os.makedirs(r"C:\f0b_in_" + fs); os.makedirs(r"C:\f0b_out_" + fs)
    t = time.time(); p = subprocess.Popen([D + r"Ferry\runtime\python.exe", "-I", A + r"\ferry.py", "--port", "18800", "--discovery-port", "18801", "--data-dir", data, "--inbox", r"C:\f0b_in_" + fs, "--outbox", r"C:\f0b_out_" + fs, "--no-open", "--no-tray"], env=e, cwd="C:\\", stdout=open("out_%s.txt" % fs, "w"), stderr=subprocess.STDOUT)
    def get(path):
        try:
            s = socket.create_connection(("127.0.0.1", 18800), 3); s.sendall(("GET %s HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n" % path).encode()); s.settimeout(5); b = b""
            while True:
                x = s.recv(65536)
                if not x: break
                b += x
            return b[:15], len(b)
        except OSError as x: return "ERR " + str(x)
    while time.time() - t < 30 and "ERR" in str(get("/api/v1/info")): time.sleep(.3)
    print("ferry from the drive answers after %.1fs:" % (time.time() - t), get("/api/v1/info"), "written in data:", os.listdir(data), "| pyc:", [x for a, _, c in os.walk(A) for x in c if x.endswith(".pyc")][:3])
    print("polite eject (lock volume) while running:", ps("$v=[IO.File]::Open('\\\\.\\%s:','Open','ReadWrite','ReadWrite'); Add-Type -Name K -Namespace W -MemberDefinition '[DllImport(\"kernel32.dll\",SetLastError=true)]public static extern bool DeviceIoControl(Microsoft.Win32.SafeHandles.SafeFileHandle h,uint c,IntPtr a,int b,IntPtr d,int e,out int f,IntPtr g);'; $n=0; $ok=[W.K]::DeviceIoControl($v.SafeFileHandle,0x90018,0,0,0,0,[ref]$n,0); 'lock='+$ok; $v.Close()" % L))
    print("PULLED:", dp("select vdisk file=%s\ndetach vdisk\n" % v), "drive there:", os.path.isdir(D)); time.sleep(1)
    print("process alive:", p.poll() is None, "| info", get("/api/v1/info"), "| page", get("/"), "| list", get("/api/v1/fs/roots"))
    time.sleep(8); print("after 8 s alive:", p.poll(), get("/api/v1/info"))
    print("back:", dp("select vdisk file=%s\nattach vdisk\n" % v), os.path.isdir(D), get("/api/v1/info")); p.kill(); p.wait()
    print(open("out_%s.txt" % fs, errors="replace").read()[-900:])
    if os.path.isdir(D):
        print(dp("select volume %s\nattributes volume set readonly\n" % L))
        try: open(D + "ro", "w"); print("still writable")
        except OSError as x: print("read-only write:", type(x).__name__, x.winerror, x.strerror)
        r = subprocess.run([D + r"Ferry\runtime\python.exe", "-I", A + r"\ferry.py", "--port", "18802", "--discovery-port", "18803", "--data-dir", data, "--inbox", r"C:\f0b_in_" + fs, "--outbox", r"C:\f0b_out_" + fs, "--no-open", "--no-tray", "--selftest"], env=e, cwd="C:\\", capture_output=True, text=True, timeout=60) ; print("selftest on read-only drive", r.returncode, (r.stdout + r.stderr)[-500:])
    dp("select vdisk file=%s\ndetach vdisk\n" % v)
