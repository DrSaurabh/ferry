FERRY 2.2
Move photos, videos and files between your phone, your Fire TV and this PC over your
home Wi-Fi (home network only). Ferry for the PC needs Windows 10 or 11 (64-bit).
Nothing else to install: Ferry brings its own copy of Python.

THE FULL GUIDE WITH PICTURES: while Ferry runs, open http://localhost:8765/guide in
any browser (phones and TVs can open http://<PC address>:8765/guide). The same page
is the file Ferry-Guide.html in the app-2.2.x folder. This README is the short version.

What is in this folder:
  Ferry.bat                installs Ferry on this PC and starts it (double-click it)
  app-2.2.x\app\Ferry.apk  the Ferry app for your phone and Fire TV
  runtime, app-2.2.x,      Ferry's own files (Ferry.bat copies them, see below)
  launcher.pyw
  LICENSES                 Ferry's licence (MIT) and Python's licence

====================================================================================
1. START FERRY ON THE PC (once)
====================================================================================
1. Right-click the Ferry zip > Extract All... (any folder, e.g. Downloads).
2. Double-click Ferry.bat. If Windows asks whether to run Ferry.bat, click Run.
   Ferry copies itself to %LOCALAPPDATA%\Ferry (no administrator needed), adds a
   "Ferry" shortcut on the Desktop and in the Start menu, and opens its window.
3. The window's welcome page shows the folders, "Start with Windows" (on) and the
   QR code for your phone. Click Done. You can then delete the unzipped folder.
4. The first time, Windows asks about "Python": tick "Private networks" and click
   "Allow access".
Ferry then lives in the tray (bottom right, near the clock). Double-click its icon
(or the Desktop shortcut) to open the window; right-click it > Quit Ferry to stop.
Used Ferry 2.1 before? The welcome page offers to copy its settings and logs (it
copies, it never moves or deletes). The old folder and its Ferry.bat can be deleted.

Where files go on the PC:
  From the phone:     Downloads\Phone
  To phone and TV:    put files in the "Ferry outbox" folder on your Desktop
  (Ferry window > Folders shows them and can change them.)

====================================================================================
2. INSTALL THE APP ON YOUR PHONE (once)
====================================================================================
1. The phone and the PC must be on the same Wi-Fi. Point the phone's camera at the
   QR code in the Ferry window (Add a device) and tap the link (or type the "App
   page" address into Chrome, e.g. http://192.168.1.5:8765/app).
2. Tap "Download Ferry for Android", open the downloaded Ferry.apk and install it.
   If the phone says Chrome isn't allowed to install apps: tap Settings, turn on
   "Allow from this source", then press Back and tap Install.
3. Open Ferry. Four short setup steps ask for photos, notifications, battery and
   updates; each says what to choose on the next screen. Ferry then finds the PC.

====================================================================================
3. INSTALL THE APP ON THE FIRE TV (once)
====================================================================================
WAY A: WITH THE "DOWNLOADER" APP
1. On the Fire TV, install "Downloader" (orange icon, by AFTVnews) from the Appstore.
2. Allow Downloader to install apps: Settings > My Fire TV > Developer options >
   Install unknown apps > Downloader: ON. (Fire OS 6: Apps from Unknown Sources: ON.)
   No "Developer options"? Settings > My Fire TV > About > select the first line and
   press OK 7 times, then press Back.
3. In Downloader type the address the Ferry window shows under Add a device, e.g.
   192.168.1.5:8765/tv and press Go. Press Install, then Open.
WAY B: FROM THE PC WITH ADB (only if way A doesn't work)
   Turn on ADB debugging on the TV, then on the PC with Android's platform-tools:
     adb connect <TV address>
     adb install "<unzipped folder>\app-2.2.x\app\Ferry.apk"

====================================================================================
4. VIVO BATTERY SETTINGS (once, important)
====================================================================================
vivo phones stop apps in the background to save battery. If that stops a send, Ferry
shows the steps on the phone (also under Ferry > Settings > "Still stopping?"), among
them: Settings > Battery > Background power consumption > Ferry > Allow.

====================================================================================
5. EVERYDAY USE
====================================================================================
  Send photos & videos   Pick, then tap Send. Originals keep their date and place.
  Share > Ferry          From Gallery or any app.
  From PC                Files from the "Ferry outbox"; saved in Download/Ferry.
  TV                     The phone becomes the TV's remote: Browse what to play
                         (from the phone or the PC), arrows, OK, zoom, volume.
If the PC is off, sends wait; Ferry checks about every 15 minutes and sends them once
the PC is back (opening Ferry sends them at once).
On the TV: videos, photos (slideshow), PDF and text files from the outbox. The Menu
key shows Zoom, Something's wrong and About.

====================================================================================
6. UPDATING FERRY
====================================================================================
1. PC: unzip the new Ferry zip and double-click its Ferry.bat. Ferry closes itself,
   adds the new version next to the old one and starts again; your folders,
   settings and logs stay. (An older or the same zip changes nothing.)
2. Phone and TV then say "New Ferry 2.2.x is ready -> Update". Tap it (on the TV
   press Up to the bar, then OK), then Install. On some Fire TVs (Fire OS 8) Ferry
   restarts after you allow installs: just press OK on Update once more.

====================================================================================
7. TROUBLESHOOTING
====================================================================================
"PC not found": is Ferry running (tray icon)? Same Wi-Fi (not a guest network)?
  Windows network profile Private? Firewall allows "Python" for Private networks
  (Ferry uses TCP and UDP 8765). The window's Status page says when Windows may be
  blocking Ferry. Still not found: type the PC's address once in Ferry > Settings
  (phone) or "Enter address" (TV), e.g. 192.168.1.5.
Something's wrong: tap it (phone: the top-right menu; TV: Menu key). Ferry notes the
  moment in its log. Then in the Ferry window > Logs click "Zip logs for Claude": it
  makes ferry-logs-<date>.zip in the logs folder; send that zip to Claude.
Logs: ferry-log.txt (Ferry window > Logs > Open logs folder) lists every transfer;
  phones and TVs send their logs there by themselves. On the phone: Ferry >
  Settings > Share diagnostics log.

====================================================================================
8. KEEP THE SAME PC ADDRESS (recommended)
====================================================================================
If you ever type the PC's address by hand, reserve it in your router once
("DHCP reservation" / "Address reservation"), so it never changes.

====================================================================================
9. SECURITY NOTE
====================================================================================
While Ferry runs on the PC, anyone on your Wi-Fi can send files to your PC and
download what is in the Ferry outbox; while Ferry is open on the TV, anyone on your
Wi-Fi can play things on it. Nothing else is reachable. Use Ferry at home only.

====================================================================================
10. ADVANCED OPTIONS
====================================================================================
Folders, port and Start with Windows: Ferry window > Folders and Settings.
Check this PC, in a Command Prompt (use the app-2.2.x folder name you see there):
  cd /d "%LOCALAPPDATA%\Ferry"
  runtime\python.exe -I app-2.2.x\ferry.py --selftest
Other options of ferry.py: --port N, --inbox PATH, --outbox PATH, --version, --help

====================================================================================
11. CREDITS AND LICENCES
====================================================================================
Ferry 2.2 (c) 2026 Saurabh Sawhney - MIT Licence (LICENSES\Ferry-LICENSE.txt, and
LICENSE in the app folder) - Built with Claude (Anthropic). Python (c) Python
Software Foundation (LICENSES\Python-LICENSE.txt). QR codes: QR Code generator
library by Project Nayuki (MIT, LICENSE-qrcodegen.txt). The app uses AndroidX and
Media3 (Apache 2.0).
