FERRY 2.3
Move photos, videos and files between your phone, your Fire TV and this PC over your
home Wi-Fi (home network only). Ferry for the PC needs Windows 10 or 11 (64-bit).
Nothing else to install: Ferry brings its own copy of Python.

HELP WITH PICTURES: click Help in the Ferry window, or open http://localhost:8765/guide
in any browser while Ferry runs. The same page is the file Ferry-Guide.html in the
app-2.3.x folder. What Ferry can do is shown in the app: More > Guide on the phone.

What is in this folder:
  Ferry.bat                installs Ferry on this PC and starts it (double-click it)
  app-2.3.x\app\Ferry.apk  the Ferry app for your phone and Fire TV
  runtime, app-2.3.x,      Ferry's own files (Ferry.bat copies them, see below)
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
Another PC or phone without the internet? Settings > Put Ferry on a pen drive copies
Ferry to a drive, with a "Read me first" (not for the Fire TV: see 3). On a PC it can
also be used from the drive, without installing.
Used Ferry 2.1 before? The welcome page offers to copy its settings and logs (it
copies, it never moves or deletes). The old folder and its Ferry.bat can be deleted.

Where files go on the PC:
  From the phone:     Downloads\Phone  (the "Ferry inbox"; the phone can also choose
                      another folder on the PC)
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
3. Open Ferry. A few short setup steps ask for photos, Downloads, notifications,
   battery and updates; each says what to choose on the next screen. Ferry then finds
   the PC.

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
     adb install "<unzipped folder>\app-2.3.x\app\Ferry.apk"

====================================================================================
4. PHONE BATTERY SETTINGS (once, important)
====================================================================================
Some phones (vivo for example) stop apps in the background to save battery. If that
stops a send, Ferry shows the steps for your phone (also under Ferry > More >
Settings > "Still stopping?"). On vivo that includes, in the phone's own Settings:
Battery > Background power consumption > Ferry > Allow.

====================================================================================
5. EVERYDAY USE
====================================================================================
The phone app has four tabs:
  Send    Press and hold to pick photos and videos, then tap Send. Originals keep
          their date and place. "To:" chooses a PC and its folder, another phone
          or the TV. (Or from the Gallery or any app: Share > Ferry.)
  Devices Look inside a PC, another phone or a TV; read, watch or listen to what is
          there and save files to the phone (Gallery or Download/Ferry). Read only:
          nothing on another device can be deleted, moved or renamed.
  TV      The phone becomes the TV's remote: Browse what to play (from the phone or
          the PC), arrows, OK, zoom, volume, speed, loop, frame by frame.
  More    Feedback, Set up another device, Settings, Guide, About.
Every copied file is checked: it arrived complete and unchanged, or it isn't kept.
If the PC is off, sends wait; Ferry checks about every 15 minutes and sends them once
the PC is back (opening Ferry sends them at once).
On the TV: Look inside shows the folders of a PC, a phone or another TV; videos,
photos, PDF, text files and EPUB books open there. The Menu key shows Zoom, Feedback
and About.

====================================================================================
6. UPDATING FERRY
====================================================================================
1. PC: Ferry looks once a day for a new version on Ferry's GitHub page. When its
   window shows "Ferry 2.3.x is ready", click Install (Settings > Check now looks
   at once). Or unzip a new Ferry zip and double-click its Ferry.bat. Your folders,
   settings and logs stay. (An older or the same zip changes nothing.)
2. Phone and TV then say "New Ferry 2.3.x is ready -> Update". Tap it (on the TV
   press Up to the bar, then OK), then Install. On some Fire TVs (Fire OS 8) Ferry
   restarts after you allow installs: just press OK on Update once more.

====================================================================================
7. TROUBLESHOOTING
====================================================================================
"PC not found": is Ferry running (tray icon)? Same Wi-Fi (not a guest network)?
  Windows network profile Private? Firewall allows "Python" for Private networks
  (Ferry uses TCP and UDP 8765). The window's Status page says when Windows may be
  blocking Ferry. Still not found: tap "Enter address" (phone: Devices; TV: home) and
  type the PC's address once, e.g. 192.168.1.5.
Something not right, or an idea: tap Feedback (phone: More; TV: Menu key). Ferry
  notes the moment in its log. For help with a problem: in the Ferry window > Logs
  click "Zip logs to send for help": it makes ferry-logs-<date>.zip in the logs
  folder; send it to the person who helps you.
Logs: ferry-log.txt (Ferry window > Logs > Open logs folder) lists every transfer;
  phones and TVs send their logs there by themselves. On the phone: More >
  Settings > Share diagnostics log.

====================================================================================
8. KEEP THE SAME PC ADDRESS (recommended)
====================================================================================
If you ever type the PC's address by hand, reserve it in your router once
("DHCP reservation" / "Address reservation"), so it never changes.

====================================================================================
9. SECURITY NOTE
====================================================================================
While Ferry runs on the PC, anyone on your Wi-Fi with Ferry can look at and copy the
files on your PC (not Windows' own or hidden folders) and send new files to it. Nobody
can delete, move, rename or overwrite anything, and Ferry never opens a file by
itself. While Ferry is open on a phone, they can look at its photos, videos and
Downloads and send files to it. While Ferry is on the TV, they can play things on it.
Devices outside your home network are refused. Use Ferry at home only.

====================================================================================
10. ADVANCED OPTIONS
====================================================================================
Folders, port and Start with Windows: Ferry window > Folders and Settings.
Check this PC, in a Command Prompt (use the app-2.3.x folder name you see there):
  cd /d "%LOCALAPPDATA%\Ferry"
  runtime\python.exe -I app-2.3.x\ferry.py --selftest
Other options of ferry.py: --port N, --inbox PATH, --outbox PATH, --version, --help

====================================================================================
11. CREDITS AND LICENCES
====================================================================================
Ferry 2.3 (c) 2026 Saurabh Sawhney - MIT Licence (LICENSES\Ferry-LICENSE.txt, and
LICENSE in the app folder) - Built with Claude (Anthropic). Python (c) Python
Software Foundation (LICENSES\Python-LICENSE.txt). QR codes: QR Code generator
library by Project Nayuki (MIT, LICENSE-qrcodegen.txt). The app uses AndroidX and
Media3 (Apache 2.0).
