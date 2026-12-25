# Ferry guide

Ferry moves photos, videos and files between your Android phone, your Fire TV and your Windows PC over your home Wi-Fi, and lets the phone work the TV like a remote. Your files never leave your home network. This guide shows each step with pictures from Ferry's automatic tests (taken on emulators, so your phone or TV may look slightly different). Screens of Windows, Android or Fire TV itself are described in words.

New here? Go in this order: **the PC first, then the phone, then the TV**. Each step takes a few minutes and is done once.

## Start Ferry on the PC

1. Download the Ferry zip from Ferry's **Releases** page on GitHub (or use the zip you were given). Right-click it > **Extract All…** (any folder, for example Downloads). Nothing else to install: Ferry brings its own Python.
2. Double-click **Ferry.bat** in the unzipped folder. If Windows asks whether to run Ferry.bat, click **Run**. Ferry copies itself to your user folder (`%LOCALAPPDATA%\Ferry`, no administrator needed), adds a **Ferry** shortcut to the Desktop and the Start menu and opens its window.
3. The welcome page shows your folders, **Start with Windows** (on) and the QR code for your phone. Click **Done**. You can then delete the unzipped folder. Used Ferry 2.1 before? The welcome page offers to copy its settings and logs (copy, never move); the old folder can be deleted afterwards.
4. The first time, Windows asks about "Python": tick **Private networks** and click **Allow access**.

Ferry then lives in the tray, near the clock. Double-click its icon (or the Desktop shortcut) to open the window; closing the window keeps Ferry running. Right-click the icon > **Quit Ferry** to stop it.

The window has six pages: **Status** (devices seen, the last files), **Folders**, **Add a device** (the QR code and the address for the TV), **Settings** (start with Windows, updates), **Logs** and **About**.

Files from the phone arrive in the **Ferry inbox**; on the PC that is the folder **Downloads › Phone**. Files you want at hand on the phone or TV go into the **Ferry outbox** folder on your Desktop. You can choose other folders in the window under **Folders**.

## Install on the phone

1. Phone and PC on the same Wi-Fi. Point the phone's camera at the QR code in the Ferry window (**Add a device**) and tap the link (or type the "App page" address from the window into Chrome, for example `192.168.1.5:8765/app`).
2. Tap **Download Ferry for Android**, open the downloaded file and tap **Install**. If Android says Chrome may not install apps: tap Settings, turn on **Allow from this source**, press Back and tap Install.
3. Open Ferry. Four short steps follow; each says what to choose on the Android screen that comes next.

![Step 1: photos and videos](shot:tour-setup-1-media.png) ![Step 3: work with the screen off](shot:tour-setup-3-battery.png) ![Last step: the phone's name on the PC](shot:tour-setup-5-name.png)

When setup is done, Ferry finds the PC by itself. The bar at the bottom has four tabs: **Send** (photos and videos to the PC), **PC** (look through the PC's folders), **TV** (the remote) and **More** (settings, this guide, another device).

![The Send tab, connected to the PC](shot:tour-send.png) ![The More tab](shot:tour-more.png)

If the phone ever stops a send when the screen goes off, Ferry says so and shows the steps for your phone (also in More > Settings > **Still stopping?**).

## Install on the Fire TV

1. On the Fire TV, install the **Downloader** app (orange icon) from the Appstore.
2. Allow Downloader to install apps: Settings > My Fire TV > Developer options > Install unknown apps > Downloader: **ON**. No Developer options? Settings > My Fire TV > About > select the first line and press OK 7 times, then Back.
3. Open Downloader and type the address shown big in the Ferry window on the PC under **Add a device**, for example `192.168.1.5:8765/tv`, then **Go**. Press **Install**, then **Open**.
4. Ferry opens on the TV and finds the PC. **Browse PC** opens the PC's folders; videos, photos, documents and apps from the Ferry outbox appear in rows below it.

![The TV home](shot:tv-home.png)

## Set up another device from the phone

The order above (PC, phone, TV) is the easiest for a new home. When the PC is not at hand, a phone that has Ferry can hand it on. On the phone tap **More** > **Set up another device** and choose:

- **A PC**: on the PC open the browser and type the address the phone shows big, for example `192.168.1.23:8767`, and download the PC program. The phone first needs a copy of it: tap **Get the PC program (40 MB)** (it comes from your PC if the phone is connected to one, otherwise from Ferry's Releases page on the internet, checked before it is offered).
- **A Fire TV**: in Downloader on the TV type the address the phone shows, for example `192.168.1.23:8767/tv`, then **Go**, **Install**, **Open**.
- **Another phone**: on the other phone open the browser, type the address and download Ferry.

The phone shares Ferry only while this screen is open; leaving it stops the sharing.

![Set up another device](shot:setup-device.png)

Several PCs or TVs at home? When Ferry finds more than one it shows a small **PC:** or **TV:** button; tap it to choose. Ferry remembers your choice. Several phones can send at the same time; with More > Settings > **Each phone gets its own folder** their files stay apart in the Ferry inbox.

## Send photos and videos

1. Open the **Send** tab. Tap a photo to see it full size (swipe for the next one). **Press and hold** a photo to pick it, then tap others, or keep the finger down and slide to pick a whole run. **Select** next to a day picks that day.
2. Tap **Send**. The send carries on with the screen off; the notification shows how far it is.
3. At the end Ferry says **Done — N sent to** your PC. Every file is checked: it arrived complete and unchanged, or Ferry sends it again. Files already on the PC are not sent twice, and nothing on the PC is ever overwritten.

![Picking photos](shot:send-select-range.png) ![Sending](shot:transfer-sending.png) ![Done](shot:transfer-done.png)

**To another folder**: tap **To:** at the top of the Send tab, walk to a folder on the PC (or make a **New folder**) and tap **Send here**. Ferry remembers it for next time. Programs and scripts always go to the Ferry inbox, never into other folders.

![Choosing a folder on the PC](shot:send-folder-chooser.png)

**On the TV instead**: with photos or videos picked, or while you look at one, tap **Show on TV** or **Play on TV**. The phone must stay at home on the Wi-Fi while they play.

![Picked photos can go to the TV too](shot:send-select-tv.png)

**Other files** (documents and so on): tap **Other files** at the top of the Send tab. You can also share from the Gallery or any app: Share > **Ferry**. Ferry sends the original photo with its date and place; if another app removed the place before Ferry got it, Ferry tells you.

**When the PC is off**, the send waits. Ferry checks about every 15 minutes and sends by itself once the PC is back (with the battery setting from setup); opening Ferry while the PC is on sends it at once. The Send tab shows the waiting send with a Cancel button.

![Waiting for the PC](shot:transfer-waiting.png)

## Files from the PC

The **PC** tab shows your PC: the Ferry inbox and outbox, Desktop, Downloads, Pictures and the drives. Tap a folder to open it; sort by name or date, or tap the magnifier to search. Ferry only looks: it can't delete, move or rename anything on the PC.

- Tap a photo or video to see it on the phone, tap another file for its details, then **Save to phone**.
- Press and hold to pick several, then **Save N to phone**.
- **Play on TV** or **Show on TV** next to it opens a video, photo, PDF, text or book on the TV, straight from the PC; the phone changes to the **TV** tab and is the remote. A photo starts a slideshow from there, a video is followed by the folder's other videos. Press and hold a folder for **Slideshow on TV**. Several picks must be all photos or all videos. A very long folder doesn't fit in one go; the phone then says that the TV has its first part.

Photos and videos go to your Gallery (album "Ferry"), other files to Download/Ferry. Each one is checked after copying. Small pictures of photos and videos come from Windows; the first look at a big folder can take a moment, and a file Windows can't picture shows an icon.

![The PC tab](shot:tour-pc-tab.png) ![A folder on the PC](shot:pc-folder-list.png) ![Picking files to save](shot:pc-select.png) ![A document: to the TV or to the phone](shot:pc-sheet-tv.png)

**Who can see what**: Ferry answers only devices on your home network. Anyone there with Ferry can look at and copy the files on this PC (not Windows' own or hidden folders) and send new files to it. Nobody can delete, move, rename or overwrite anything, and Ferry never opens a file by itself. Use Ferry at home only, and give visitors the guest Wi-Fi.

## Play on the TV and the phone as remote

On the phone tap **TV**. If Ferry isn't open on the TV, tap **Open Ferry on the TV**. Some Fire TVs don't let an app open itself; then the phone tells you once how to open Ferry with the TV remote. When the TV shows its home screen, **Browse** opens by itself:

- **From this phone**: Videos, Photo slideshow, A document (PDF, text or book), or **A file for the TV (APK, PDF, book)**: the TV keeps a copy of it (checked on arrival) in the **From phones** row of its home, also without the PC. There OK opens a PDF or book; an APK can be installed only if it is a Ferry update.
- **From PC**: what is in the Ferry outbox. For everything else on the PC, use **Play on TV** in the **PC** tab, or **Browse PC** on the TV.

![Browse](shot:controller-idle-browse.png)

While something plays, the phone shows what the TV is doing with play/pause, -10 s / +10 s, previous, next and Stop. Below it is one big slider: choose **Zoom** or **Fire TV volume** above it, then slide. The big pad works like the TV remote: tap the middle for **OK**, the edges for the arrows, or swipe; pinch on it to zoom. The buttons with a small TV sign (TV Back, Ferry home, TV Menu) act on the TV. The phone's own Back leaves the remote screen and never stops what plays.

![A video playing on the TV](shot:controller-video-playing.png) ![A slideshow on the TV](shot:controller-photos.png)

Tap **More controls** for:

- **1 frame** back or forward, to find the exact moment. Going back can take a second or two on an older stick.
- **Speed**, from half to double. The next video starts at normal speed again.
- **Loop**: **Set start** and **Set end** while it plays, and the TV repeats that part until **Clear loop**.

![More controls](shot:controller-more-open.png)

While the phone plays something on the TV, its notification has play/pause, -10 s, +10 s, next and stop, also on the lock screen. If nothing plays for 10 minutes, the phone ends the session by itself.

![The cast notification](shot:cast-notification-media.png)

## Watching on the TV

With the remote: OK plays or pauses, Left/Right go back/forward, Back goes back one level. Photos run as a slideshow; PDF files, text files and books open in the **Documents** row.

**Browse PC** shows the PC's places on the left and the folder on the right. OK opens a folder or a file, Back goes up one folder, and the **Menu** key (three lines) offers sorting and **Slideshow this folder**.

![The PC's folders on the TV](shot:tv-explorer.png)

**Continue**: Ferry remembers where you stopped a video or a book. It waits in the **Continue** row at the top of the home; when you open it again, choose **Resume** or **Start over**. The phone also continues a PC video where you stopped. Phone and TV each remember their own place.

![The Continue row](shot:tv-home-continue.png)

**Books** (EPUB): Left/Right turn the pages; Menu > **Text size** makes the letters bigger or smaller. A book locked by its shop can't be shown, and Ferry says so.

![A book on the TV](shot:tour-book.png) ![A PDF on the TV](shot:tv-pdf-page1.png)

**Zoom**: press the **Menu** key and choose **Zoom**. Then the arrows move the picture, Rewind and Fast-forward zoom out and in, OK fits it back, and Back ends zoom mode. A small "Zoom 2×" note stays while the picture is zoomed.

In a video the Menu key also has **Frame by frame** (Left/Right move one frame, Back leaves), **Speed** and **Loop**. In a slideshow it has Speed, Shuffle and Date. On the home it has **Let my phone open Ferry on this TV**.

![Frame by frame](shot:tv-frame-mode.png)

## Updating Ferry and the TV

The PC comes first; the phone and the TV then get the new version from the PC.

1. On the PC: Ferry looks once a day for a new version on Ferry's GitHub page. When there is one, its window shows **Ferry 2.2.x is ready**: click **Install**. Ferry downloads and checks it, then restarts; folders, settings and logs stay. If a new version doesn't start, Ferry goes back to the one before. Under **Settings** you can click **Check now**, turn the daily check off, or turn on **Install updates automatically** (only when no phone is sending and the PC has been quiet for 10 minutes).
2. Or by hand: unzip the new Ferry zip and double-click its **Ferry.bat**. Ferry closes itself, adds the new version and starts again. An older or the same zip changes nothing.
3. On the phone: the **More** tab gets a dot and shows **New Ferry 2.2.x is ready → Update**. Tap it, then Install.

![Update on the phone](shot:update-banner.png)

### Updating the TV

1. Open Ferry on the TV. The bar **New Ferry 2.2.x is ready → Update** is at the top: press **Up** until it is highlighted, then **OK**.
2. The first time, the TV asks to allow Ferry to install apps: press OK, turn **Ferry ON**, press Back. On some Fire TVs (Fire OS 8) Ferry restarts after this: press OK on Update once more.
3. Press **Install**, then **Open**.

Or from the phone: when the TV has an older Ferry, the **TV** tab shows **Update Ferry on the TV**. Tap it; the phone sends its own Ferry to the TV, the TV checks it and opens the installer: press **OK** on the TV remote to confirm (a system window the phone can't press for you). A TV with Ferry 2.1 can't take this yet: update it once with the steps above.

If the phone says "Ferry on the TV is older than this phone", do these steps on the TV.

## Feedback and logs

If something is not right, or you have an idea, tap **Feedback** right away: on the phone in the **More** tab, in the menu at the top right (⋮) or in the send notification; on the TV with the Menu key. Ferry notes the moment and the screen in its log; on the phone you can add a few words.

![Feedback on the phone](shot:tour-wrong-dialog.png) ![Noted on the TV](shot:menu-noted.png)

Phones and TVs send their logs to your PC by themselves, and nowhere else. To have a problem looked at: in the Ferry window on the PC open **Logs** and click **Zip logs to send for help**. Ferry makes **ferry-logs-date.zip** in the logs folder (**Open logs folder** shows it); send that zip to the person who helps you with Ferry. It holds file and device names, not the files themselves.

## About

Phone: More > **About**. TV: Menu key > **About**. PC: Ferry window > **About**. They show the version and the licences. Ferry is © 2026 Saurabh Sawhney, MIT Licence, built with Claude (Anthropic); it uses AndroidX and Media3 (Apache 2.0) and the Nayuki QR code generator (MIT).

![About on the phone](shot:guide-about-phone.png)

![About on the TV](shot:guide-tv-about.png)

## Troubleshooting

**"PC not found"** (phone or TV):

- Is Ferry running on the PC (its icon in the tray)? The window's **Status** page also says when Windows may be blocking Ferry.
- Phone/TV and PC on the same Wi-Fi? Guest networks block Ferry.
- Windows must treat your Wi-Fi as **Private** (Settings > Network & Internet > Wi-Fi > your network).
- The firewall must allow "Python" on private networks (Ferry uses TCP and UDP port 8765).
- Still not found: type the PC's address once, on the phone with **Enter address** in the PC tab, on the TV with **Enter address** (for example `192.168.1.5`).

![PC not found on the phone](shot:tour-pc-not-found.png) ![PC not found on the TV](shot:tv-pc-not-found.png)

**"TV not found"** on the phone: open Ferry on the TV and leave it on its home screen, then tap Try again.

**A send stopped when the screen went off**: do the battery step of setup again (More > Settings > Battery) and follow the steps Ferry shows (More > Settings > **Still stopping?**).

**The TV can't play a video** ("This video is 4K/8K — too large for this TV stick" or "can't play this format"): convert it on the PC (for example with HandBrake, "Fast 1080p30") or watch it on the PC.

**"Couldn't send intact"** or **"Couldn't copy intact"**: the file was damaged on the way twice, so Ferry kept nothing. Try again, closer to the Wi-Fi router.

## Rare items to check once

These happen rarely, so no automatic test on a real device covers them. If one goes wrong, tap Feedback and zip the logs (see above).

- **First TV install** with Downloader and the `/tv` address (see Install on the Fire TV).
- **First update install** on the phone and on the TV (allowing installs once; on Fire OS 8 Ferry restarts and you press OK once more).
- **First update on the PC** from its window (Install, then Ferry restarts by itself).
- **Permission setup** on the phone (a new install; an updated phone keeps its earlier answers): the four setup steps, especially the battery step ("Don't restrict" if your phone shows its own page).
