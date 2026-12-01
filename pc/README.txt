FERRY 2.1
Move photos, videos and files between your phone, your Fire TV and this PC over your
home Wi-Fi (home network only). Ferry for the PC needs Windows 10 or 11.

THE FULL GUIDE WITH PICTURES: open Ferry-Guide.html in this folder (double-click it).
While Ferry runs, phones and TVs can open it too: http://<PC address>:8765/guide
This README is the short plain-text version.

What is in this folder:
  Ferry.bat              starts Ferry on the PC (double-click it)
  app\Ferry.apk          the Ferry app for your phone and Fire TV
  Ferry-Guide.html       the guide with pictures
  Ferry self-test.bat    checks this PC if something doesn't work
  LICENSE                Ferry's licence (MIT)

====================================================================================
1. START FERRY ON THE PC (once)
====================================================================================
1. Before you unzip: right-click the Ferry zip > Properties > tick "Unblock" > OK.
2. Right-click the zip > Extract All... and choose a folder, e.g. Documents\Ferry.
3. Python 3.8 or newer must be installed. If Ferry says it isn't, install it from
   https://www.python.org/downloads/ and tick "Add python.exe to PATH".
4. Double-click Ferry.bat. A black window opens with a QR code.
5. The first time, Windows Firewall asks about "Python". Tick "Private networks" and
   click "Allow access".
Keep the Ferry window open while you use Ferry. Close it (or press Ctrl+C) to stop.
Keys in the Ferry window: A = show the QR code and addresses again,
Z = "Zip logs for Claude" (see Troubleshooting).

Where files go on the PC:
  From the phone:     Downloads\Phone
  To phone and TV:    put files in the "Ferry outbox" folder on your Desktop

====================================================================================
2. INSTALL THE APP ON YOUR PHONE (once)
====================================================================================
1. The phone and the PC must be on the same Wi-Fi. Point the phone's camera at the
   QR code in the Ferry window and tap the link (or type the "App page" address from
   the window into Chrome, e.g. http://192.168.1.5:8765/app).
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
3. In Downloader type the address the Ferry window shows, e.g. 192.168.1.5:8765/tv
   and press Go. Press Install, then Open.
WAY B: FROM THE PC WITH ADB (only if way A doesn't work)
   Turn on ADB debugging on the TV, then on the PC with Android's platform-tools:
     adb connect <TV address>
     adb install "C:\Users\<you>\Documents\Ferry\app\Ferry.apk"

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
1. Close the Ferry window. Unzip the new Ferry zip into the same folder and replace
   the files. Start Ferry.bat again.
2. Phone and TV then say "New Ferry 2.1.x is ready -> Update". Tap it (on the TV
   press Up to the bar, then OK), then Install. On some Fire TVs (Fire OS 8) Ferry
   restarts after you allow installs: just press OK on Update once more.

====================================================================================
7. TROUBLESHOOTING
====================================================================================
"PC not found": is the Ferry window open? Same Wi-Fi (not a guest network)? Windows
  network profile Private? Firewall allows "Python" for Private networks (Ferry uses
  TCP and UDP 8765). Still not found: type the PC's address once in Ferry > Settings
  (phone) or "Enter address" (TV), e.g. 192.168.1.5.
Something's wrong: tap it (phone: the top-right menu; TV: Menu key). Ferry notes the
  moment in its log. Then press Z in the Ferry window: it makes
  logs\ferry-logs-<date>.zip in the Ferry folder; send that zip to Claude.
Logs: logs\ferry-log.txt on the PC lists every transfer; phones and TVs send their
  logs to logs\<device name>\ by themselves. On the phone: Ferry > Settings >
  Share diagnostics log. Check this PC: double-click "Ferry self-test.bat".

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
10. ADVANCED OPTIONS (Command Prompt in the Ferry folder)
====================================================================================
  --port N, --no-open, --inbox PATH, --outbox PATH, --selftest, --version, --help
Example:  Ferry.bat --outbox "D:\To phone"

====================================================================================
11. CREDITS AND LICENCES
====================================================================================
Ferry 2.1 (c) 2026 Saurabh Sawhney - MIT Licence (LICENSE, LICENSE.txt) - Built with
Claude (Anthropic). QR codes: QR Code generator library by Project Nayuki (MIT,
LICENSE-qrcodegen.txt). The app uses AndroidX and Media3 (Apache 2.0).
