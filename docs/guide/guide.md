# Ferry guide

Ferry moves photos, videos and files between your Android phone, your Fire TV and your Windows PC over your home Wi-Fi, and lets the phone work the TV like a remote. Nothing leaves your home network. This guide shows each step with pictures from Ferry's automatic tests (taken on emulators, so your phone or TV may look slightly different). Screens of Android or Fire TV itself are described in words.

## Start Ferry on the PC

1. Right-click the Ferry zip > **Extract All…** (any folder, for example Downloads). Nothing else to install: Ferry brings its own Python.
2. Double-click **Ferry.bat** in the unzipped folder. If Windows asks whether to run Ferry.bat, click **Run**. Ferry copies itself to your user folder (`%LOCALAPPDATA%\Ferry`, no administrator needed), adds a **Ferry** shortcut to the Desktop and the Start menu and opens its window.
3. The welcome page shows your folders, **Start with Windows** (on) and the QR code for your phone. Click **Done**. You can then delete the unzipped folder. Used Ferry 2.1 before? The welcome page offers to copy its settings and logs (copy, never move); the old folder can be deleted afterwards.
4. The first time, Windows asks about "Python": tick **Private networks** and click **Allow access**.
5. Ferry then lives in the tray, near the clock: double-click its icon (or the Desktop shortcut) to open the window, right-click it > **Quit Ferry** to stop it. The QR code is always under **Add a device**.

Files from the phone arrive in **Downloads\Phone**. Files you want on the phone or TV go into the **Ferry outbox** folder on your Desktop.

## Install on the phone

1. Phone and PC on the same Wi-Fi. Point the phone's camera at the QR code in the Ferry window (**Add a device**) and tap the link (or type the "App page" address from the window into Chrome, for example `192.168.1.5:8765/app`).
2. Tap **Download Ferry for Android**, open the downloaded file and tap **Install**. If Android says Chrome may not install apps: tap Settings, turn on **Allow from this source**, press Back and tap Install.
3. Open Ferry. Four short steps follow; each says what to choose on the Android screen that comes next.

![Step 1: photos and videos](shot:tour-setup-1-media.png) ![Step 3: work with the screen off](shot:tour-setup-3-battery.png) ![Last step: the phone's name on the PC](shot:tour-setup-5-name.png)

When setup is done, Ferry finds the PC by itself and shows its name at the top.

![Home, connected to the PC](shot:tour-home-connected.png)

If the phone ever stops a send when the screen goes off, Ferry says so and shows the steps for your phone (also in Ferry's Settings > **Still stopping?**).

## Install on the Fire TV

1. On the Fire TV, install the **Downloader** app (orange icon) from the Appstore.
2. Allow Downloader to install apps: Settings > My Fire TV > Developer options > Install unknown apps > Downloader: **ON**. No Developer options? Settings > My Fire TV > About > select the first line and press OK 7 times, then Back.
3. Open Downloader and type the address shown in the Ferry window on the PC, for example `192.168.1.5:8765/tv`, then **Go**. Press **Install**, then **Open**.
4. Ferry opens on the TV and finds the PC: videos, photos, apps and documents from the Ferry outbox appear in rows.

![The TV home with the PC's outbox](shot:tv-home.png)

## Set up another device from the phone

The easiest way for a new home is the order above: the PC first (the Ferry zip from Ferry's **Releases** page on GitHub, unzip, **Ferry.bat**), then the phone from the QR code in the PC window, then the TV with Downloader and the address the PC window shows under **Add a device**.

When the PC is not at hand, a phone that has Ferry can hand it on. On the phone tap **More** > **Set up another device** and choose:

- **A PC**: on the PC open the browser and type the address the phone shows big, for example `192.168.1.23:8767`, and download the PC program. The phone first needs a copy of it: tap **Get the PC program (40 MB)** (it comes from your PC if the phone is connected to one, otherwise from Ferry's Releases page on the internet, checked before it is offered).
- **A Fire TV**: in Downloader on the TV type the address the phone shows, for example `192.168.1.23:8767/tv`, then **Go**, **Install**, **Open**.
- **Another phone**: on the other phone open the browser, type the address and download Ferry.

The phone shares Ferry only while this screen is open; leaving it stops the sharing.

![Set up another device](shot:setup-device.png)

## Send photos and videos

1. Tap **Send photos & videos**, pick photos and videos (Recent or Albums; your picks are kept when you switch albums), then tap **Send**.
2. The send carries on with the screen off; the notification shows how far it is.
3. At the end Ferry says **Done — N sent to** your PC. Files already on the PC are not sent again.

![Picking photos](shot:picker-recent.png) ![Sending](shot:transfer-sending.png) ![Done](shot:transfer-done.png)

You can also share from the Gallery or any app: Share > **Ferry**. Ferry sends the original file, with the date and place it was taken.

**When the PC is off**, the send waits. Ferry checks about every 15 minutes and sends by itself once the PC is back (with the battery setting from setup); opening Ferry while the PC is on sends it at once. The home screen shows the waiting send with a Cancel button.

![Waiting for the PC](shot:transfer-waiting.png) ![The waiting send on Home](shot:waiting-home-waiting-banner.png)

## Files from the PC

Put files in the **Ferry outbox** on the PC. On the phone tap **From PC**, then a file to save it in Download/Ferry (or **Download all**). Tap **Open** to open it, or **Install** for an app.

![From PC](shot:from-pc-list.png)

## Play on the TV and the phone as remote

Open Ferry on the TV first. On the phone tap **TV**. When the TV shows its home screen, **Browse** opens by itself:

- **From this phone**: Videos, Photo slideshow, A document (PDF, text or book), or **A file for the TV (APK, PDF, book)**: the TV keeps a copy of it (checked on arrival) in the **From phones** row of its home, also without the PC. There OK opens a PDF or book; an APK can be installed only if it is a Ferry update.
- **From PC**: what is in the Ferry outbox.

![Browse](shot:controller-idle-browse.png)

While something plays, the phone shows what the TV is doing with play/pause, -10 s / +10 s, next, zoom and volume. The big pad works like the TV remote: tap the middle for **OK**, the edges for the arrows, or swipe. The buttons with a small TV sign (TV Back, Ferry home, TV Menu) act on the TV. The phone's own Back leaves the remote screen and never stops what plays.

![A video playing on the TV](shot:controller-video-playing.png) ![A slideshow on the TV](shot:controller-photos.png)

While the phone plays something on the TV, its notification has play/pause, -10 s, +10 s, next and stop, also on the lock screen.

![The cast notification](shot:cast-notification-media.png)

If nothing plays for 10 minutes, the phone ends the session by itself.

## Watching on the TV

With the remote: OK plays or pauses, Left/Right go back/forward, Back goes back one level. Photos run as a slideshow; PDF and text files open in the **Documents** row.

![Documents on the TV](shot:tv-home-documents.png) ![A PDF on the TV](shot:tv-pdf-page1.png)

**Zoom**: press the **Menu** key (three lines) and choose **Zoom**. Then the arrows move the picture, Rewind and Fast-forward zoom out and in, OK fits it back, and Back ends zoom mode. A small "Zoom 2×" note stays while the picture is zoomed. The phone's remote has the same zoom buttons.

![A zoomed photo](shot:zoom-photo-badge.png)

The Menu key also has **Something's wrong** and **About**. In a slideshow it adds Speed, Shuffle and Date.

## Updating Ferry and the TV

1. On the PC: unzip the new Ferry zip and double-click its **Ferry.bat**. Ferry closes itself, adds the new version and starts again; folders, settings and logs stay. An older or the same zip changes nothing.
2. On the phone: Ferry shows **New Ferry 2.2.x is ready → Update**. Tap it, then Install.

![Update on the phone](shot:update-banner.png)

### Updating the TV

1. Open Ferry on the TV. The bar **New Ferry 2.2.x is ready → Update** is at the top: press **Up** until it is highlighted, then **OK**.
2. The first time, the TV asks to allow Ferry to install apps: press OK, turn **Ferry ON**, press Back. On some Fire TVs (Fire OS 8) Ferry restarts after this: press OK on Update once more.
3. Press **Install**, then **Open**.

![Installing the update on the TV](shot:tv-install-dialog.png)

Or from the phone: when the TV has an older Ferry, the **TV** tab shows **Update Ferry on the TV**. Tap it; the phone sends its own Ferry to the TV, the TV checks it and opens the installer: press **OK** on the TV remote to confirm (a system window the phone can't press for you). A TV with Ferry 2.1 can't take this yet: update it once with the steps above.

If the phone says "Ferry on the TV is older than this phone", do these steps on the TV.

## Something's wrong and logs

If Ferry does something odd, tap **Something's wrong** right away: on the phone in the menu at the top right (⋮), in the send notification, or on the TV with the Menu key. Ferry notes the moment and the screen in its log; you can add a few words.

![Something's wrong on the phone](shot:tour-wrong-dialog.png) ![Noted on the TV](shot:menu-noted.png)

Phones and TVs send their logs to the PC by themselves (Ferry window > **Logs** > **Open logs folder**). To send them for a check: in the Ferry window on the PC open **Logs** and click **Zip logs for Claude**. Ferry makes **ferry-logs-date.zip** in the logs folder; send that zip to Claude.

## About

Phone: Settings > **About Ferry**. TV: Menu key > **About**. Both show the version and the licences. Ferry is © 2026 Saurabh Sawhney, MIT Licence, built with Claude (Anthropic); it uses AndroidX and Media3 (Apache 2.0) and the Nayuki QR code generator (MIT).

![About on the phone](shot:guide-about-phone.png)

![About on the TV](shot:guide-tv-about.png)

## Troubleshooting

**"PC not found"** (phone or TV):

- Is Ferry running on the PC (its icon in the tray)? The window's **Status** page also says when Windows may be blocking Ferry.
- Phone/TV and PC on the same Wi-Fi? Guest networks block Ferry.
- Windows must treat your Wi-Fi as **Private** (Settings > Network & Internet > Wi-Fi > your network).
- The firewall must allow "Python" on private networks (Ferry uses TCP and UDP port 8765).
- Still not found: type the PC's address once, on the phone in Settings > PC address, on the TV with **Enter address** (for example `192.168.1.5`).

![PC not found on the phone](shot:tour-home-not-found.png) ![PC not found on the TV](shot:tv-pc-not-found.png)

**"TV not found"** on the phone: open Ferry on the TV and leave it on its home screen, then tap Try again.

**A send stopped when the screen went off**: do the battery step of setup again (Settings > Battery in Ferry) and follow the steps Ferry shows (Settings > **Still stopping?**).

**The TV can't play a video** ("This video is 4K/8K — too large for this TV stick" or "can't play this format"): convert it on the PC (for example with HandBrake, "Fast 1080p30") or watch it on the PC.

## Rare items to check once

These happen rarely, so no automatic test on a real device covers them. If one goes wrong, tap Something's wrong (or tell Claude) and press Z on the PC.

- **First TV install** with Downloader and the `/tv` address (see Install on the Fire TV).
- **First update install** on the phone and on the TV (allowing installs once; on Fire OS 8 Ferry restarts and you press OK once more).
- **Permission setup** on the phone (a new install; a phone updated from Ferry 2.0 keeps its earlier answers): the four setup steps, especially the battery step on vivo ("Don't restrict" if vivo shows its own page).
