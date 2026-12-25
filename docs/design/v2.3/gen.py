#!/usr/bin/env python3
"""Ferry 2.3 mockups. Reuses tokens, icons and helpers of ../v2.2/gen.py. Usage: gen.py <out dir>; then ../v2.2/shot.js <out dir>."""
import os, sys, tempfile
HERE = os.path.dirname(os.path.abspath(__file__))
DEST = os.path.abspath(sys.argv[1])
src = open(os.path.join(HERE, '..', 'v2.2', 'gen.py'), encoding='utf-8').read()
with tempfile.TemporaryDirectory() as tmp:
    sys.argv = ['gen.py', tmp]
    exec(compile(src, 'v2.2/gen.py', 'exec'))
P['phone'] = 'M7 23q-.8 0-1.4-.6T5 21V3q0-.8.6-1.4T7 1h10q.8 0 1.4.6T19 3v18q0 .8-.6 1.4T17 23zm0-5h10V5H7z'
P['bin'] = 'M7 21q-.8 0-1.4-.6T5 19V6H4V4h5V3h6v1h5v2h-1v13q0 .8-.6 1.4T17 21zM9 8v9h2V8zm4 0v9h2V8z'
P['dots'] = 'M12 20a2 2 0 1 1 0-4 2 2 0 0 1 0 4zm0-6a2 2 0 1 1 0-4 2 2 0 0 1 0 4zm0-6a2 2 0 1 1 0-4 2 2 0 0 1 0 4z'
DIM = '<div style="position:absolute;inset:0;background:rgba(0,0,0,.6)"></div>'

def nav23(on):
    return nav('PC' if on == 'Devices' else on).replace('</div>PC</div>', '</div>Devices</div>')

def sheet(title, body, bottom=24):
    return ('<div style="position:absolute;left:12px;right:12px;bottom:%dpx;padding:18px 8px 14px;border-radius:24px;background:var(--surface);box-shadow:0 0 0 1px var(--ov)">'
            '<div class="title" style="padding:0 12px 6px">%s</div>%s</div>') % (bottom, title, body)

def drow(icon, name, sub, tick=False, extra=''):
    bg = 'background:var(--pc);color:var(--onpc);' if tick else ''
    return ('<div style="display:flex;align-items:center;gap:14px;min-height:64px;padding:8px 12px;border-radius:16px;%s">'
            '<div style="width:44px;height:44px;border-radius:12px;background:%s;display:flex;align-items:center;justify-content:center;flex:none">%s</div>'
            '<div style="flex:1;min-width:0"><div style="font-size:16px;font-weight:600">%s</div><div class="cap" style="font-size:13px;%s">%s</div></div>%s%s</div>') % (
        bg, '#0a5f75' if tick else 'var(--sch)', ic(icon), name, 'color:#9fdcec' if tick else '', sub, extra, ic('check') if tick else '')

LINKS = ('<div class="cap" style="padding:8px 12px 4px;font-size:13px">Phones show up here while Ferry is open on their screen.</div>'
         '<div style="display:flex;gap:8px;padding:8px 8px 0"><span class="btn tonal" style="flex:1;height:48px;font-size:15px">Look again</span><span class="btn tonal" style="flex:1;height:48px;font-size:15px">Cancel</span></div>')

def phone_sendto():
    base = phone_send(False)
    body = base[base.index('<body>') + 6:base.index('</body>')].replace(nav('Send'), nav23('Send'))
    b = drow('pc', 'Home PC', 'Folder: Ferry inbox', True)
    b += '<div style="display:flex;align-items:center;gap:10px;height:48px;padding:0 12px 0 70px;color:var(--primary);font-weight:600;font-size:15px">Choose a folder on this PC…</div>'
    b += drow('pc', 'Study PC', 'Folder: Ferry inbox') + drow('phone', 'Mia’s phone', 'Photos go to its gallery, other files to Downloads') + drow('tv', 'Living room TV', 'Kept in Ferry on the TV')
    return page('Ferry 2.3 — Send to', PHONE, body.replace('Saurabhs-PC', 'Home PC') + DIM + sheet('Send to', b + LINKS))

def phone_device_files():
    s = status() + '<div class="screen"><div class="top"><div class="ib">%s</div><div style="flex:1"><div class="title">Downloads</div></div><div class="ib">%s</div></div>' % (ic('back'), ic('dots'))
    s += '<div style="display:flex;align-items:center;gap:4px;padding:0 16px 10px"><span class="chip sel">%s Mia’s phone %s</span>%s<span class="chip">Downloads</span></div>' % (ic('phone'), ic('down'), ic('chev', style='width:18px;height:18px;color:var(--onv)'))
    s += '<div style="display:flex;gap:8px;padding:0 16px 10px"><span class="chip">Name ↑</span><span class="chip sel">Date ↓</span></div>'
    s += '<div class="banner" style="align-items:flex-start;background:var(--sc);border-color:var(--ov);line-height:1.35">%s<span>Only Ferry’s own files, photos and videos are shown here. For the rest, turn on Downloads for other devices in Ferry’s settings on that phone.</span></div>' % ic('info', style='width:20px;height:20px;color:var(--warn)')
    for i, n, t in (('folder', 'Ferry', '24 Dec'), ('photo', 'IMG_2041.jpg', '4.1 MB · 21 Dec'), ('movie', 'Birthday.mp4', '212 MB · 20 Dec'), ('photo', 'Garden.jpg', '2.8 MB · 18 Dec'), ('photo', 'Diwali.png', '3.3 MB · 9 Nov'), ('movie', 'Rangoli.mp4', '88 MB · 8 Nov')):
        s += '<div class="row"><div class="ic">%s</div><div class="tx"><div class="t1">%s</div><div class="t2">%s</div></div>%s</div>' % (ic(i), n, t, ic('chev' if i == 'folder' else 'dots', style='color:var(--onv)'))
    return page('Ferry 2.3 — Another phone', PHONE, s + '</div>' + nav23('Devices'))

def phone_done(asking=False):
    s = status() + '<div class="screen"><div class="top"><div class="ib">%s</div><div class="title" style="flex:1">Sending</div><div class="ib">%s</div></div><div style="padding:0 16px">' % (ic('back'), ic('dots'))
    s += '<div style="display:flex;gap:12px;align-items:center;margin:4px 0 14px"><div style="width:48px;height:48px;border-radius:50%%;background:#12301d;color:var(--ok);display:flex;align-items:center;justify-content:center">%s</div><div><div class="title">240 files sent to Home PC</div><div class="cap" style="font-size:14px">5.9 GB · every file checked</div></div></div>' % ic('check')
    s += '<span class="btn" style="width:100%">Done</span>'
    s += '<div style="margin-top:14px;padding:16px;border-radius:16px;background:var(--sc)"><div style="font-size:15px;margin-bottom:12px">Ferry first checks that each copy on Home PC is complete.</div><span class="btn tonal" style="width:100%%">%s Delete from this phone…</span></div></div>' % ic('bin')
    s += '<div class="sec-h">Files</div>'
    for k in range(6):
        s += '<div class="row"><div class="tile" style="width:48px;height:48px;border-radius:8px;flex:none">%s</div><div class="tx"><div class="t1">IMG_20%d.jpg</div><div class="t2">4.%d MB · Saved</div></div></div>' % (photo(k), 41 + k, k)
    s += '</div><div class="gest"></div>'
    if asking:
        b = '<div style="padding:2px 12px 14px;font-size:15px;line-height:1.45" class="var"><b style="color:var(--on)">238 can be moved to this phone’s trash.</b><br>2 stay on the phone: 1 was sent without its location, 1 changed after sending.<br><br>Android empties the trash after about 30 days; the space is free after that.</div>'
        b += '<div style="display:flex;gap:8px;padding:0 8px"><span class="btn" style="flex:1">Cancel</span><span class="btn tonal" style="flex:none;padding:0 18px">Move 238 to trash</span></div>'
        s += DIM + sheet('Delete from this phone?', b)
    return page('Ferry 2.3 — Done', PHONE, s)

KIM = ('He sat, in defiance of municipal orders, astride the gun Zam-Zammah on her brick platform opposite the old Ajaib-Gher — the Wonder House, as the natives call the Lahore Museum.',
       'Who hold Zam-Zammah, that “fire-breathing dragon”, hold the Punjab; for the great green-bronze piece is always first of the conqueror’s loot.',
       'There was some justification for Kim — he had kicked Lala Dinanath’s boy off the trunnions — since the English held the Punjab and Kim was English.')
SERIF = "font-family:Georgia,'Noto Serif',serif"

def tv_reading():
    s = '<div class="safe"><div class="lab var">Kim — Rudyard Kipling</div><div style="width:720px;margin:16px auto 0;%s;font-size:24px;line-height:1.5"><div style="font-size:30px;font-weight:700;margin-bottom:8px">Chapter 1</div><p>%s</p><p style="text-indent:1.5em">%s</p></div></div>' % (SERIF, KIM[0], KIM[1])
    s += '<div style="position:absolute;left:0;right:0;bottom:0;padding:16px 48px 27px;background:var(--surface);box-shadow:0 -1px 0 var(--ov)">'
    s += '<div style="display:flex;align-items:center;gap:14px"><span class="btnf" style="width:76px;padding:0">A−</span><span class="title tnum" style="width:84px;text-align:center">120 %</span><span class="btnf focus" style="width:76px;padding:0">A+</span><span style="flex:1"></span><span class="btnf">Chapters</span><span class="btnf">Go to</span></div>'
    s += '<div style="display:flex;align-items:center;gap:16px;margin-top:14px"><span class="lab">Chapter 1 · page 1 of 24</span><div style="flex:1;height:6px;border-radius:3px;background:var(--sch)"><div style="width:3%;height:6px;border-radius:3px;background:var(--primary)"></div></div><span class="lab tnum">1 %</span></div></div>'
    return page('Ferry 2.3 TV — Reading bar', TV, s)

def phone_reader():
    s = status() + '<div class="screen"><div class="top" style="background:var(--surface)"><div class="ib">%s</div><div class="title" style="flex:1">Kim</div><div class="ib">%s</div><div class="ib">%s</div></div>' % (ic('back'), ic('cast'), ic('dl'))
    s += '<div style="padding:18px 26px;%s;font-size:19px;line-height:1.55"><div style="font-size:25px;font-weight:700;margin-bottom:10px">Chapter 1</div><p>%s</p><p style="text-indent:1.4em">%s</p><p style="text-indent:1.4em">%s</p></div></div>' % (SERIF, *KIM)
    s += '<div style="position:absolute;left:0;right:0;bottom:0;padding:14px 16px 30px;background:var(--surface)"><div style="display:flex;align-items:center;gap:8px"><span class="btn tonal" style="height:48px;width:56px;padding:0">A−</span><span class="lab tnum" style="width:48px;text-align:center">120 %</span><span class="btn tonal" style="height:48px;width:56px;padding:0">A+</span><span style="flex:1"></span><span class="btn tonal" style="height:48px;padding:0 14px;font-size:14px">Chapters</span><span class="btn tonal" style="height:48px;padding:0 14px;font-size:14px">Go to</span></div>'
    s += '<div style="display:flex;justify-content:space-between;margin-top:12px" class="cap"><span>Chapter 1 · page 1 of 31</span><span class="tnum">1 %</span></div></div><div class="gest"></div>'
    return page('Ferry 2.3 — Reader', PHONE, s)

def card(n, title, text, art):
    s = status() + '<div class="screen"><div class="top"><div class="title" style="flex:1">Guide</div><div class="ib">%s</div></div>' % ic('close')
    s += '<div style="margin:0 16px;height:470px;border-radius:24px;background:radial-gradient(circle at 50%% 40%%,#1d3442,var(--bg2) 75%%);position:relative;overflow:hidden;box-shadow:inset 0 0 0 1px var(--ov)">%s</div>' % art
    s += '<div style="padding:22px 24px 0"><div class="h">%s</div><div style="font-size:17px;line-height:1.45;margin-top:6px" class="var">%s</div></div>' % (title, text)
    s += '<div style="position:absolute;left:16px;right:16px;bottom:78px;display:flex;align-items:center;gap:10px"><div class="ib fill">%s</div><span class="btn" style="flex:1">Try it</span><div class="ib fill">%s</div></div>' % (ic('chev', style='transform:scaleX(-1)'), ic('chev'))
    s += '<div style="position:absolute;left:0;right:0;bottom:62px;display:flex;justify-content:center;gap:5px">' + ''.join('<span style="width:%dpx;height:6px;border-radius:3px;background:%s"></span>' % ((18, 'var(--primary)') if k == n else (6, 'var(--ov)')) for k in range(1, 12)) + '</div>'
    s += '<div style="position:absolute;left:0;right:0;bottom:24px;text-align:center;color:var(--primary);font-size:14px;font-weight:600">If something doesn’t work ›</div><div class="gest"></div></div>'
    return page('Ferry 2.3 — Guide', PHONE, s)

def dev(x, y, w, h, col, inner='', r=18):
    return '<div style="position:absolute;left:%dpx;top:%dpx;width:%dpx;height:%dpx;border-radius:%dpx;background:var(--surface);border:3px solid %s;overflow:hidden">%s</div>' % (x, y, w, h, r, col, inner)

def guide_pick():
    g = '<div style="display:grid;grid-template-columns:repeat(3,1fr);gap:6px;padding:22px 8px">'
    for k in range(12):
        on = k in (3, 4, 5, 6, 7)
        g += '<div class="tile%s" style="border-radius:8px">%s%s</div>' % (' picked' if on else '', photo(k), '<div class="tick">%s</div>' % ic('check') if on else '')
    art = dev(85, 44, 210, 382, 'var(--primary)', g + '</div>', 28)
    art += '<div style="position:absolute;left:172px;top:196px;width:52px;height:52px;border-radius:50%;background:rgba(61,220,255,.35);border:3px solid var(--primary)"></div>'
    return card(2, 'Pick photos', 'Press and hold one photo, then slide over the others.', art)

def guide_remote():
    art = dev(62, 40, 256, 150, 'var(--sec)', '<div style="display:flex;gap:10px;padding:44px 14px">' + ''.join('<div class="tile" style="width:66px;height:52px;border-radius:8px;%s">%s</div>' % ('box-shadow:0 0 0 3px var(--primary);transform:scale(1.1);overflow:visible' if k == 1 else '', photo(k + 3, 'border-radius:8px')) for k in range(3)) + '</div>', 14)
    art += '<div style="position:absolute;left:150px;top:193px;width:80px;height:6px;border-radius:3px;background:var(--sec)"></div>'
    pad = '<div style="margin:18px 12px;height:150px;border-radius:18px;background:var(--sch);position:relative"><div style="position:absolute;left:26px;top:72px;width:74px;height:6px;border-radius:3px;background:linear-gradient(90deg,transparent,var(--primary))"></div><div style="position:absolute;left:84px;top:54px;width:42px;height:42px;border-radius:50%;background:rgba(61,220,255,.35);border:3px solid var(--primary)"></div></div>'
    art += dev(108, 226, 164, 222, 'var(--primary)', pad, 24)
    return card(8, 'Your phone is the remote', 'Swipe on the pad to move, tap the middle for OK. In a video, step by frame, change the speed or repeat a part.', art)

def pc_devices():
    s = '<div class="side"><div style="display:flex;align-items:center;gap:10px;padding:0 10px 22px"><div style="width:34px;height:34px;border-radius:10px;background:var(--primary);display:flex;align-items:center;justify-content:center;color:var(--onp)">%s</div><span style="font-size:22px;font-weight:800">Ferry</span></div>' % ic('send', style='width:20px;height:20px')
    for i, nm in (('home', 'Status'), ('cast', 'Devices'), ('folder', 'Folders'), ('person', 'Add a device'), ('gear', 'Settings'), ('pdf', 'Logs'), ('info', 'About')):
        s += '<div class="nv%s">%s%s</div>' % (' on' if nm == 'Devices' else '', ic(i, style='width:20px;height:20px'), nm)
    s += '<div style="position:absolute;bottom:18px;left:22px" class="cap">Ferry 2.3</div></div><div class="main"><div class="h">Devices</div><div class="cap" style="margin:4px 0 18px">Send files to another device, or look inside it. Files can also be dropped on a card.</div>'
    b = lambda t, p=False: '<span style="height:40px;padding:0 18px;border-radius:20px;display:inline-flex;align-items:center;font-size:14px;font-weight:700;%s">%s</span>' % ('background:var(--primary);color:var(--onp)' if p else 'box-shadow:inset 0 0 0 1px var(--outline)', t)
    for i, n, t, busy in (('pc', 'Study PC', 'Windows PC', True), ('phone', 'Mia’s phone', 'Phone · Ferry is open', False), ('tv', 'Living room TV', 'Fire TV', False)):
        s += '<div class="card" style="margin-bottom:12px"><div style="display:flex;align-items:center;gap:14px"><div style="width:48px;height:48px;border-radius:12px;background:var(--sch);color:var(--primary);display:flex;align-items:center;justify-content:center">%s</div><div style="flex:1"><div class="t1" style="font-size:17px">%s</div><div class="cap">%s</div></div>%s%s</div>' % (ic(i), n, t, b('Cancel') if busy else b('Send files', True), b('Look inside'))
        if busy:
            s += '<div style="display:flex;justify-content:space-between;margin-top:14px;font-size:14px"><span>Sending Birthday.mp4 · 3 of 12</span><span class="tnum cap">41 %</span></div><div style="height:8px;border-radius:4px;background:var(--sch);margin-top:8px"><div style="width:41%;height:8px;border-radius:4px;background:var(--primary)"></div></div><div class="cap" style="margin-top:8px">Keep this window open until it’s done.</div>'
        s += '</div>'
    s += '<div class="cap" style="margin-top:4px">Phones show up while Ferry is open on their screen.<br>To let a phone fetch something later, put it into Ferry outbox.</div></div>'
    return page('Ferry 2.3 — Devices', PCCSS, s)

NEW = {'phone-send-to': phone_sendto(), 'phone-device-files': phone_device_files(), 'phone-done': phone_done(), 'phone-done-delete': phone_done(True),
       'tv-reading-bar': tv_reading(), 'phone-reader': phone_reader(), 'phone-guide-pick': guide_pick(), 'phone-guide-remote': guide_remote(), 'pc-devices': pc_devices()}
for k, v in NEW.items():
    with open(os.path.join(DEST, k + '.html'), 'w', encoding='utf-8') as f:
        f.write(v)
print(len(NEW), 'files')
