# Ferry: vision and rules

_Rev 3, 2026-12-25 (user's answers for 2.3: any device to any device; the phone may delete its own originals after a verified send; pen drive). Rev 2, 2026-12-03 (user's decisions for 2.2: trusted home Wi-Fi, no device approval; safety of devices and files first). Rev 1 = draft 1 of 2026-11-22, approved. Every reviewer and builder gets this document; work that conflicts with it is a defect, even if it is otherwise good engineering._

## Vision
Ferry makes moving and enjoying photos, videos and files between **phone, PC and TV at home** effortless: **no typing, no cables, no cloud, nothing to remember.** You pick something on one device and it is simply there, or playing, on the other, intact. This includes devices of the same kind: phone to phone and PC to PC (rev 3).

## Who it's for
- **Saurabh** and his family: one non-developer owner who is happy to try things but should never need technical knowledge to use Ferry. Only trusted people use his home Wi-Fi and Ferry; the TV is in the same room as the PC.
- Later, **friends** he gives it to (MIT licence), set up in a few minutes without his help, on their own trusted home Wi-Fi.
- Devices: Android phones (vivo X200 Pro first), Windows 10/11 PCs, Amazon Fire TV sticks (from the 1st-generation HD stick up).

## Rules
0. **Safety of devices and files comes first** (rev 2). Ferry must never become a way to harm the user's PC, phone or TV, or their files:
   - **File integrity:** originals arrive byte-for-byte identical (verified), with name, dates and photo location. Same name, different content → a new name, never a replacement. No partial files left behind. Nothing is deleted, moved, renamed or edited on any device by another device. One exception for a device's own files (rev 3): the phone may offer to delete **its own** photos and videos after sending them to a PC, only when the PC's copy is verified, only when the user taps the button, and only through Android's own confirmation. Never on a PC.
   - **Malware and hackers:** Ferry answers only devices on the home network (private addresses of the PC's own Wi-Fi/LAN; nothing reachable from the internet; no port opening on the router). It never runs, opens or installs a received file by itself; the only apps it installs are Ferry's own updates, checked against Ferry's signing key (Android) or the release checksum (PC). Paths sent by a device can never reach outside what the feature allows (no `..` tricks, no system folders written). Browsing another device (PC, phone or TV) is read-only. Unexpected or malformed requests are refused and logged, never crash the program.
   - Within this, the home Wi-Fi is **trusted**: no device approvals, passwords or accounts (rule 10).
1. **Never lose, corrupt or overwrite a file.** (Detail in rule 0.)
2. **Zero-to-no typing.** Everything is a tap or a remote/phone-controller press. Typing is acceptable only once per device in its lifetime (e.g. the first TV install), and even then as short as possible.
3. **Works first time for a non-developer.** No step assumes technical knowledge. Defaults just work; settings exist for the rest.
4. **Nothing to remember.** Devices find each other by themselves; Ferry remembers choices; it asks each question once (all permissions at setup), not every time.
5. **Honest, plain messages.** The screen always tells the truth about what is happening ("Done" when done; "sent without location" when that happened). Every problem message names the **real cause** and the **next step** in everyday words.
6. **Consistent and forgiving.** Back always does the same thing on every screen and device; nothing the user did (picks, a running send) is thrown away without asking.
7. **Everything visible is usable.** On the TV, every control and every dialog can be reached with the remote **and** the phone controller; once Ferry is in use, the Fire TV remote is never needed.
8. **Light on the devices.** Nothing of Ferry runs on the phone when it is not in use; battery use only during real work. On the PC, the background program is quiet and light.
9. **Fast.** Transfers are limited only by the Wi-Fi.
10. **Home only, private, friction-free** (rev 2). Works on the home network; no cloud, no accounts, nothing leaves the home. Any Ferry device on the home Wi-Fi is trusted — **no device approvals, no passwords**. Logs stay on the user's own devices. Ferry run from a pen drive on another Wi-Fi behaves the same (user's decision, rev 3); its window says plainly that anyone on that Wi-Fi with Ferry can look through that PC, and closing Ferry ends all access.
11. **Observable without asking.** Every user intent and its outcome is logged, so problems are found from the logs, not by asking the user "how did it go?". A one-tap "Something's wrong" marks moments the logs can't judge.
12. **Simple beats clever.** Fewer screens, fewer options. A feature must earn its place in daily use. Over-engineering is a defect; so is security machinery aimed at untrusted users on the home Wi-Fi (they are out of scope) — but the protections in rule 0 are required, not over-engineering.
13. **Shareable.** Nothing tied to Saurabh's devices, names or addresses in the product; a friend's setup works the same way.
14. **Looks good** (rev 2). One consistent, modern design with a light **gaming feel** (bold, confident controls, clear feedback), following current Android/TV best practice; readable from the sofa on the TV.

## Priorities when rules or goals conflict
1. Safety of devices and files (rules 0–1) → 2. Works first time / simplicity (2–4, 12) → 3. Honest messages and consistency (5–7) → 4. Battery and lightness (8) → 5. Speed (9) → 6. Look (14) → 7. Maintainability → 8. New features.

## Technical ground rules
- **PC:** Python standard library only (the bundled Windows embeddable Python is used so users needn't install Python); Windows 10/11; runs in the background, with a window when wanted.
- **Android:** one APK with phone and TV layouts; Fire OS 6/7/8 (Android 7.1/9/11) up to current Android (API 36). Only well-known, maintained libraries (AndroidX, Media3), kept to a minimum.
- Plain HTTP on the home network is accepted; protection comes from answering only the home network, read-only browsing, and the checks in rule 0 — not from encryption or approvals.
- Automated tests (unit + emulator) guard every fix and feature; real-device checking happens through normal use and the logs.

## Not goals (reviewers: do not push these)
- Internet or cloud transfer, remote access from outside the home, user accounts.
- Automatic backup or sync — sending is always the user's choice.
- Encryption/TLS, passwords, device approval/pairing, or enterprise-style security against people on the home Wi-Fi.
- Linux or Mac PCs, iPhones.
- Controlling the Fire TV outside Ferry (except bringing Ferry itself to the front), or the TV's power.
- Editing, deleting or moving files on another device; showing Word/Excel/PowerPoint files.

## How reviewers use this
- Check the work against the rules and priorities; name the rule a finding relates to.
- Don't propose features or hardening listed under "Not goals" or beyond what rule 12 allows.
- Verify by experiment where cheap; mark anything not verified as **uncertain**.
