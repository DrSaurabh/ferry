# Ferry help

This page is about the PC and about installing Ferry. What Ferry can do is in the app itself: on the phone tap **More** > **Guide**.

New here? Go in this order: **the PC first, then the phone, then the TV**. Each step is done once. The pictures come from Ferry's automatic tests, so your phone or TV may look slightly different.

## Start Ferry on the PC

1. Download the Ferry zip from Ferry's **Releases** page on GitHub (or use the zip you were given). Right-click it > **Extract All…** (any folder, for example Downloads). Ferry needs Windows 10 or 11 and nothing else.
2. Double-click **Ferry.bat** in the unzipped folder. If Windows asks whether to run Ferry.bat, click **Run**. Ferry copies itself to your user folder, adds a **Ferry** shortcut to the Desktop and the Start menu and opens its window.
3. The welcome page shows your folders, **Start with Windows** and the QR code for your phone. Click **Done**. You can then delete the unzipped folder.
4. The first time, Windows asks about "Python": tick **Private networks** and click **Allow access**.

Ferry then lives in the tray, near the clock. Double-click its icon to open the window; closing the window keeps Ferry running. Right-click the icon > **Quit Ferry** to stop it.

Files from your phones arrive in **Downloads › Phone** (the Ferry inbox). What you put into the **Ferry outbox** on your Desktop is at hand on phone and TV. Both can be changed under **Folders**.

**Who can see what**: while Ferry runs, anyone on your home Wi-Fi with Ferry can look at and copy the files on this PC (not Windows' own or hidden folders) and send new files to it. Nobody can delete, move, rename or overwrite anything. Use Ferry at home only, and give visitors the guest Wi-Fi.

## Install on the phone

1. Phone and PC on the same Wi-Fi. Point the phone's camera at the QR code in the Ferry window (**Add a device**) and tap the link, or type the address below it into the phone's browser, for example `192.168.1.5:8765/app`.
2. Tap **Download Ferry for Android**, open the downloaded file and tap **Install**. If Android says the browser may not install apps: tap Settings, turn on **Allow from this source**, press Back and tap Install.
3. Open Ferry. A few short steps follow; each says what to choose on the Android screen that comes next.

![The first step: photos and videos](shot:tour-setup-1-media.png) ![Work with the screen off](shot:tour-setup-3-battery.png) ![The last step](shot:tour-setup-5-name.png)

## Install on the Fire TV

1. On the Fire TV, install the **Downloader** app (orange icon) from the Appstore.
2. Allow Downloader to install apps: Settings > My Fire TV > Developer options > Install unknown apps > Downloader: **ON**. No Developer options? Settings > My Fire TV > About > select the first line and press OK 7 times, then Back.
3. Open Downloader and type the address shown big in the Ferry window under **Add a device**, for example `192.168.1.5:8765/tv`, then **Go**. Press **Install**, then **Open**.

![Ferry on the TV](shot:tv-home.png)

New Fire TV sticks with Vega OS can't run Ferry.

## Without this PC

**From a phone**: a phone that has Ferry can hand it on: **More** > **Set up another device**, then choose a PC, a Fire TV or another phone. It shows the address to type there.

![Set up another device](shot:setup-device.png)

**From a pen drive**, without the internet: in the Ferry window open **Settings** > **Put Ferry on a pen drive** > **Choose a drive**, then **Copy**. Ferry changes only its own files on the drive.

- On another PC: double-click **Install Ferry on this PC.bat** on the drive.
- On a PC without installing: double-click **Run Ferry without installing.bat**. Files sent to that PC arrive in its **Downloads › Phone**; settings and logs stay on the drive. While Ferry's window is open, anyone on the same Wi-Fi with Ferry can look through that PC. Close the window to stop, then take out the drive.
- On a phone with a USB adapter: open the Files app and tap **Ferry for phone.apk**.
- A pen drive in the Fire TV stick doesn't work: use Downloader, as above.

## Updating

The PC comes first; phone and TV then get the new version from it.

1. **PC**: Ferry looks once a day. When its window shows **Ferry 2.3.x is ready**, click **Install**. Ferry checks the download and starts again; folders, settings and logs stay. If a new version doesn't start, Ferry goes back to the one before. Under **Settings** you can click **Check now** or turn on **Install updates automatically**.
2. **By hand**: unzip the new Ferry zip and double-click its **Ferry.bat**. An older or the same zip changes nothing.
3. **Phone**: the **More** tab gets a dot and shows **New Ferry 2.3.x is ready → Update**. Tap it, then Install.

![Update on the phone](shot:update-banner.png)

### Updating the TV

1. Open Ferry on the TV. The bar **New Ferry 2.3.x is ready → Update** is at the top: press **Up** until it is highlighted, then **OK**.
2. The first time, the TV asks to allow Ferry to install apps: press OK, turn **Ferry ON**, press Back. On some Fire TVs (Fire OS 8) Ferry restarts after this: press OK on Update once more.
3. Press **Install**, then **Open**.

Or from the phone: when the TV has an older Ferry, the **TV** tab shows **Update Ferry on the TV**. Tap it, then press **OK** on the TV remote.

## If something doesn't work

More answers are on the phone under **More** > **Guide** > **If something doesn't work**, also when no PC is found.

**A phone or TV doesn't find this PC**

- Is Ferry running (its icon in the tray)? The window's **Status** page also says when Windows may be blocking Ferry.
- Same Wi-Fi? Guest networks block Ferry.
- Windows must treat your Wi-Fi as **Private** (Settings > Network & Internet > Wi-Fi > your network).
- The firewall must allow "Python" on private networks (Ferry uses TCP and UDP port 8765).
- Still not found: tap **Enter address** (phone: **Devices**; TV: its home) and type the PC's address once, for example `192.168.1.5`.

![PC not found on the phone](shot:tour-pc-not-found.png) ![PC not found on the TV](shot:tv-pc-not-found.png)

**A send stopped when the phone's screen went off**: on the phone open More > Settings > **Still stopping?** and follow the steps for your phone.

**"Couldn't send intact"** or **"Couldn't copy intact"**: the file was damaged on the way twice, so Ferry kept nothing. Try again, closer to the Wi-Fi router.

**Something odd, or an idea**: tap **Feedback** right away (phone: **More**; TV: Menu key). Ferry notes the moment in its log. To have it looked at, open **Logs** in the Ferry window and click **Zip logs to send for help**, then send that zip to the person who helps you with Ferry. It holds file and device names, not the files themselves.
