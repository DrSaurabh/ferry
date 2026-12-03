#!/usr/bin/env python3
"""Generates the Ferry 2.2 design mockups (docs/design/v2.2/*.html) from the Ferry Night tokens."""
import os, sys

OUT = sys.argv[1]

TOKENS = """
:root{
 --bg:#0E1116; --bg2:#121826; --surface:#161B22; --sc:#1C232D; --sch:#242D3A;
 --on:#E8EDF4; --onv:#A9B4C2; --primary:#3DDCFF; --onp:#00202A; --pc:#00485A; --onpc:#BFF3FF;
 --sec:#A78BFA; --onsec:#1E1240; --secc:#3B2A75; --onsecc:#E4DBFF;
 --ok:#7CF29A; --warn:#FFC857; --err:#FF6B6B; --outline:#7A8AA3; --ov:#3A4656;
 --r-s:12px; --r-m:16px; --r-l:24px;
}
*{box-sizing:border-box;margin:0;padding:0}
body{background:var(--bg);color:var(--on);font-family:Roboto,"Segoe UI",system-ui,sans-serif;-webkit-font-smoothing:antialiased;overflow:hidden}
svg.i{width:24px;height:24px;fill:currentColor;flex:none}
.tnum{font-variant-numeric:tabular-nums}
.ph{position:absolute;inset:0}
"""

PHONE = """
html,body{width:412px;height:915px}
.status{height:28px;display:flex;align-items:center;justify-content:space-between;padding:0 20px;font-size:13px;font-weight:500;color:var(--on)}
.screen{position:absolute;top:28px;left:0;right:0;bottom:0;display:flex;flex-direction:column}
.top{display:flex;align-items:center;gap:8px;padding:8px 16px 8px 16px;min-height:60px}
.h{font-size:26px;font-weight:700;letter-spacing:-.2px}
.title{font-size:19px;font-weight:600}
.lab{font-size:14px;font-weight:600;letter-spacing:.2px}
.cap{font-size:12px;font-weight:500;color:var(--onv)}
.body{font-size:16px}
.var{color:var(--onv)}
.chip{display:inline-flex;align-items:center;gap:6px;height:36px;padding:0 12px;border-radius:12px;background:var(--sc);border:1px solid var(--ov);font-size:14px;font-weight:600;white-space:nowrap}
.chip.sel{background:var(--pc);color:var(--onpc);border-color:transparent}
.chip.tv{background:var(--secc);color:var(--onsecc);border-color:transparent}
.chip svg{width:18px;height:18px}
.btn{display:inline-flex;align-items:center;justify-content:center;gap:8px;height:56px;padding:0 24px;border-radius:28px;background:var(--primary);color:var(--onp);font-size:16px;font-weight:700;letter-spacing:.2px}
.btn.tonal{background:var(--sch);color:var(--on)}
.btn.tvb{background:var(--secc);color:var(--onsecc)}
.ib{width:48px;height:48px;border-radius:50%;display:flex;align-items:center;justify-content:center;color:var(--on)}
.ib.fill{background:var(--sch)}
.nav{position:absolute;left:0;right:0;bottom:0;height:96px;background:var(--sc);display:flex;justify-content:space-around;padding-top:12px;border-top:1px solid #222a35}
.nav .it{display:flex;flex-direction:column;align-items:center;gap:4px;width:80px;color:var(--onv);font-size:12px;font-weight:600}
.nav .pill{width:64px;height:32px;border-radius:16px;display:flex;align-items:center;justify-content:center}
.nav .it.on{color:var(--on)} .nav .it.on .pill{background:var(--pc);color:var(--onpc)}
.gest{position:absolute;bottom:6px;left:50%;width:108px;height:4px;margin-left:-54px;border-radius:2px;background:#5b6577}
.banner{margin:0 16px 8px;padding:10px 12px 10px 14px;border-radius:var(--r-m);background:#2a2412;border:1px solid #4a3d18;display:flex;align-items:center;gap:10px;font-size:14px}
.banner b{color:var(--warn)}
.grid{display:grid;grid-template-columns:repeat(4,1fr);gap:2px}
.tile{position:relative;aspect-ratio:1/1;overflow:hidden}
.tile .dur{position:absolute;right:5px;bottom:4px;font-size:11px;font-weight:700;text-shadow:0 1px 2px #000}
.tile .play{position:absolute;left:5px;bottom:3px;width:16px;height:16px;fill:#fff;filter:drop-shadow(0 1px 1px #000)}
.day{display:flex;align-items:center;justify-content:space-between;padding:14px 16px 8px}
.day .t{font-size:15px;font-weight:700}
.day .a{font-size:14px;font-weight:700;color:var(--primary)}
.sel-ring{position:absolute;left:6px;top:6px;width:22px;height:22px;border-radius:50%;border:2px solid #fff;background:rgba(0,0,0,.25)}
.tile.picked .ph{transform:scale(.86);border-radius:14px}
.tile.picked{background:var(--pc)}
.tick{position:absolute;left:5px;top:5px;width:24px;height:24px;border-radius:50%;background:var(--primary);display:flex;align-items:center;justify-content:center;box-shadow:0 0 0 2px var(--bg)}
.tick svg{width:18px;height:18px;fill:var(--onp)}
.ph{position:absolute;inset:0}
.card{background:var(--surface);border-radius:var(--r-l);padding:16px}
.row{display:flex;align-items:center;gap:14px;padding:12px 16px;min-height:64px}
.row .ic{width:40px;height:40px;border-radius:12px;background:var(--sch);display:flex;align-items:center;justify-content:center;color:var(--primary)}
.row .tx{flex:1;min-width:0}
.row .t1{font-size:16px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.row .t2{font-size:13px;color:var(--onv);margin-top:2px}
.sec-h{font-size:13px;font-weight:700;letter-spacing:.6px;text-transform:uppercase;color:var(--onv);padding:14px 16px 6px}
"""

TV = """
html{zoom:1.333334}
html,body{width:960px;height:540px}
body{background:linear-gradient(180deg,var(--bg) 0%,var(--bg2) 100%)}
.safe{position:absolute;inset:27px 48px}
.h{font-size:34px;font-weight:700}
.title{font-size:26px;font-weight:600}
.body{font-size:22px}
.lab{font-size:20px;font-weight:600}
.var{color:var(--onv)}
.chip{display:inline-flex;align-items:center;gap:8px;height:36px;padding:0 14px;border-radius:18px;background:var(--sc);font-size:20px;font-weight:600}
.dot{width:10px;height:10px;border-radius:50%}
.tile{position:relative;border-radius:12px;overflow:hidden;background:var(--sc);flex:none}
.tile .ph{position:absolute;inset:0}
.tile .nm{position:absolute;left:0;right:0;bottom:0;padding:22px 10px 6px;font-size:20px;font-weight:600;background:linear-gradient(transparent,rgba(0,0,0,.85));white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.focus{transform:scale(1.06);box-shadow:0 0 0 3px var(--primary);z-index:2}
.btnf{display:inline-flex;align-items:center;justify-content:center;gap:10px;height:52px;padding:0 28px;border-radius:26px;background:var(--sch);font-size:22px;font-weight:700}
.btnf.ghost{background:transparent;box-shadow:inset 0 0 0 2px var(--outline)}
.btnf.focus{background:var(--primary);color:var(--onp);transform:scale(1.04)}
svg.i{width:28px;height:28px}
"""

P = {  # Material Symbols-like paths (24 px grid), simplified
 'send':'M3 20V4l19 8zm2-3 11.9-5L5 7v3.5l6 1.5-6 1.5z',
 'folder':'M4 20q-.8 0-1.4-.6T2 18V6q0-.8.6-1.4T4 4h6l2 2h8q.8 0 1.4.6T22 8v10q0 .8-.6 1.4T20 20z',
 'pc':'M4 17q-.8 0-1.4-.6T2 15V5q0-.8.6-1.4T4 3h16q.8 0 1.4.6T22 5v10q0 .8-.6 1.4T20 17h-5v2h2v2H7v-2h2v-2z',
 'tv':'M8 21v-2H4q-.8 0-1.4-.6T2 17V5q0-.8.6-1.4T4 3h16q.8 0 1.4.6T22 5v12q0 .8-.6 1.4T20 19h-4v2zm-4-4h16V5H4z',
 'more':'M6 14a2 2 0 1 1 0-4 2 2 0 0 1 0 4zm6 0a2 2 0 1 1 0-4 2 2 0 0 1 0 4zm6 0a2 2 0 1 1 0-4 2 2 0 0 1 0 4z',
 'play':'M8 5.5v13a1 1 0 0 0 1.5.9l10.2-6.5a1 1 0 0 0 0-1.7L9.5 4.6A1 1 0 0 0 8 5.5z',
 'pause':'M6 19h4V5H6zm8-14v14h4V5z',
 'prev':'M6 6h2.2v12H6zm3.7 6 8.3 6V6z',
 'next':'M6 18l8.3-6L6 6zm9.8-12H18v12h-2.2z',
 'check':'M9 16.2 4.8 12l-1.4 1.4L9 19 21 7l-1.4-1.4z',
 'close':'M19 6.4 17.6 5 12 10.6 6.4 5 5 6.4 10.6 12 5 17.6 6.4 19 12 13.4 17.6 19 19 17.6 13.4 12z',
 'back':'M20 11H7.8l5.6-5.6L12 4l-8 8 8 8 1.4-1.4L7.8 13H20z',
 'chev':'M10 6 8.6 7.4 13.2 12l-4.6 4.6L10 18l6-6z',
 'down':'M7.4 8.6 12 13.2l4.6-4.6L18 10l-6 6-6-6z',
 'search':'M15.5 14h-.8l-.3-.3A6.5 6.5 0 1 0 9.5 16a6.5 6.5 0 0 0 4.2-1.6l.3.3v.8l5 5 1.5-1.5zm-6 0a4.5 4.5 0 1 1 0-9 4.5 4.5 0 0 1 0 9z',
 'vol':'M3 9v6h4l5 5V4L7 9zm13.5 3A4.5 4.5 0 0 0 14 8v8a4.5 4.5 0 0 0 2.5-4zM14 3.2v2.1a7 7 0 0 1 0 13.4v2.1a9 9 0 0 0 0-17.6z',
 'mute':'M16.5 12A4.5 4.5 0 0 0 14 8v2.2l2.5 2.5zM19 12c0 .9-.2 1.8-.5 2.6l1.5 1.5A8.8 8.8 0 0 0 21 12a9 9 0 0 0-7-8.8v2.1a7 7 0 0 1 5 6.7zM4.3 3 3 4.3 7.7 9H3v6h4l5 5v-6.7l4.3 4.3c-.7.5-1.4.9-2.3 1.2v2.1a9 9 0 0 0 3.7-1.8l2 2 1.3-1.3zM12 4 9.9 6.1 12 8.2z',
 'zoom':'M15.5 14h-.8l-.3-.3A6.5 6.5 0 1 0 9.5 16a6.5 6.5 0 0 0 4.2-1.6l.3.3v.8l5 5 1.5-1.5zm-6 0a4.5 4.5 0 1 1 0-9 4.5 4.5 0 0 1 0 9zm.5-7H9v2H7v1h2v2h1v-2h2V9h-2z',
 'gear':'M12 8.5a3.5 3.5 0 1 0 0 7 3.5 3.5 0 0 0 0-7zm8.4 2.4-2-.3a6.6 6.6 0 0 0-.7-1.6l1.2-1.6-1.7-1.7-1.6 1.2a6.6 6.6 0 0 0-1.6-.7l-.3-2h-2.4l-.3 2a6.6 6.6 0 0 0-1.6.7L7.8 5.7 6.1 7.4l1.2 1.6a6.6 6.6 0 0 0-.7 1.6l-2 .3v2.4l2 .3c.2.6.4 1.1.7 1.6l-1.2 1.6 1.7 1.7 1.6-1.2c.5.3 1 .5 1.6.7l.3 2h2.4l.3-2c.6-.2 1.1-.4 1.6-.7l1.6 1.2 1.7-1.7-1.2-1.6c.3-.5.5-1 .7-1.6l2-.3z',
 'info':'M11 17h2v-6h-2zm1-8.2a1.2 1.2 0 1 0 0-2.4 1.2 1.2 0 0 0 0 2.4zM12 22a10 10 0 1 1 0-20 10 10 0 0 1 0 20zm0-2a8 8 0 1 0 0-16 8 8 0 0 0 0 16z',
 'bug':'M20 8h-2.8a6 6 0 0 0-1.8-2l1.6-1.6L15.6 3l-2.2 2.2a6 6 0 0 0-2.8 0L8.4 3 7 4.4 8.6 6a6 6 0 0 0-1.8 2H4v2h2.1a6 6 0 0 0 0 1H4v2h2.1v1H4v2h2.8A6 6 0 0 0 17.2 16H20v-2h-2.1v-1H20v-2h-2.1a6 6 0 0 0 0-1H20zm-6 8h-4v-2h4zm0-4h-4v-2h4z',
 'help':'M11 18h2v-2h-2zm1-16a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm0 18a8 8 0 1 1 0-16 8 8 0 0 1 0 16zm0-14a4 4 0 0 0-4 4h2a2 2 0 1 1 4 0c0 2-3 1.8-3 5h2c0-2.3 3-2.5 3-5a4 4 0 0 0-4-4z',
 'speed':'M20.4 8.6 19.2 10.4a8 8 0 0 1-.2 7.6H5A8 8 0 0 1 15.6 6.8l1.8-1.2A10 10 0 0 0 3.3 19a2 2 0 0 0 1.7 1h14a2 2 0 0 0 1.7-1 10 10 0 0 0-.3-10.4zm-9.8 6.8a2 2 0 0 0 2.8 0l5.7-8.5-8.5 5.7a2 2 0 0 0 0 2.8z',
 'repeat':'M7 7h10v3l4-4-4-4v3H5v6h2zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2z',
 'photo':'M5 21q-.8 0-1.4-.6T3 19V5q0-.8.6-1.4T5 3h14q.8 0 1.4.6T21 5v14q0 .8-.6 1.4T19 21zm1-4h12l-3.8-5-3 4-2.2-3z',
 'movie':'M4 4l2 4h3L7 4h2l2 4h3l-2-4h2l2 4h3l-2-4h3q.8 0 1.4.6T22 6v12q0 .8-.6 1.4T20 20H4q-.8 0-1.4-.6T2 18V6q0-.8.6-1.4T4 4z',
 'pdf':'M8 16h8v2H8zm0-4h8v2H8zm6-10H6q-.8 0-1.4.6T4 4v16q0 .8.6 1.4T6 22h12q.8 0 1.4-.6T20 20V8zm4 18H6V4h7v5h5z',
 'book':'M21 5c-1.1-.4-2.3-.5-3.5-.5-2 0-4 .4-5.5 1.5-1.5-1.1-3.5-1.5-5.5-1.5S2.5 4.9 1 6v14.6c0 .3.3.5.5.5h.3C3.1 20.4 5 20 6.5 20c2 0 4 .4 5.5 1.5 1.4-.8 3.8-1.5 5.5-1.5 1.6 0 3.3.3 4.7 1h.3c.3 0 .5-.3.5-.5V6c-.6-.4-1.3-.7-2-1zm0 13.5c-1.1-.3-2.3-.5-3.5-.5-1.7 0-4.1.6-5.5 1.5V8c1.4-.9 3.8-1.5 5.5-1.5 1.2 0 2.4.2 3.5.5z',
 'apk':'M17.6 9.5l1.8-3.2-.9-.5-1.8 3.2a10.5 10.5 0 0 0-9.4 0L5.5 5.8l-.9.5 1.8 3.2A9.5 9.5 0 0 0 2 17h20a9.5 9.5 0 0 0-4.4-7.5zM7 14.3a1.3 1.3 0 1 1 0-2.6 1.3 1.3 0 0 1 0 2.6zm10 0a1.3 1.3 0 1 1 0-2.6 1.3 1.3 0 0 1 0 2.6z',
 'newf':'M14 16h2v-2h2v-2h-2v-2h-2v2h-2v2h2zM4 20q-.8 0-1.4-.6T2 18V6q0-.8.6-1.4T4 4h6l2 2h8q.8 0 1.4.6T22 8v10q0 .8-.6 1.4T20 20z',
 'dl':'M12 16l-5-5 1.4-1.4 2.6 2.6V4h2v8.2l2.6-2.6L17 11zm-6 4q-.8 0-1.4-.6T4 18v-3h2v3h12v-3h2v3q0 .8-.6 1.4T18 20z',
 'front':'M19 19H5V5h7V3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7h-2zM14 3v2h3.6l-9.8 9.8 1.4 1.4L19 6.4V10h2V3z',
 'home':'M4 21V9l8-6 8 6v12h-6v-7h-4v7z',
 'menu':'M3 18h18v-2H3zm0-5h18v-2H3zm0-7v2h18V6z',
 'drive':'M4 19q-.8 0-1.4-.6T2 17v-3h20v3q0 .8-.6 1.4T20 19zm13-3.5a1.5 1.5 0 1 0 0 0zM2.6 12 5.4 5.6q.3-.6.8-1.1T7.4 4h9.2q.6 0 1.2.5t.8 1.1l2.8 6.4z',
 'usb':'M15 7v4h1v2h-3V5h2l-3-4-3 4h2v8H8v-2.1a2 2 0 1 0-2 0V13a2 2 0 0 0 2 2h3v3.1a2.3 2.3 0 1 0 2 0V15h3a2 2 0 0 0 2-2v-2h1V7z',
 'star':'M12 17.3 18.2 21l-1.6-7L22 9.2l-7.2-.6L12 2 9.2 8.6 2 9.2 7.5 14l-1.7 7z',
 'desk':'M4 19q-.8 0-1.4-.6T2 17V5q0-.8.6-1.4T4 3h16q.8 0 1.4.6T22 5v12q0 .8-.6 1.4T20 19zm0-2h16V7H4z',
 'grid':'M3 11V3h8v8zm0 10v-8h8v8zm10-10V3h8v8zm0 10v-8h8v8z',
 'sort':'M3 18v-2h6v2zm0-5v-2h12v2zm0-5V6h18v2z',
 'cast':'M1 18v3h3a3 3 0 0 0-3-3zm0-4v2a5 5 0 0 1 5 5h2a7 7 0 0 0-7-7zm0-4v2a9 9 0 0 1 9 9h2A11 11 0 0 0 1 10zm20-7H3a2 2 0 0 0-2 2v3h2V5h18v14h-7v2h7a2 2 0 0 0 2-2V5a2 2 0 0 0-2-2z',
 'wifi':'M12 21 0 6.5Q2.5 4.4 5.6 3.2T12 2t6.4 1.2T24 6.5z',
 'bat':'M8 22q-.4 0-.7-.3T7 21V5q0-.4.3-.7T8 4h2V2h4v2h2q.4 0 .7.3t.3.7v16q0 .4-.3.7T16 22z',
 'person':'M12 12q-1.7 0-2.8-1.2T8 8t1.2-2.8T12 4t2.8 1.2T16 8t-1.2 2.8T12 12zm-8 8v-2.8q0-.9.4-1.6t1.2-1.1q1.5-.8 3.1-1.1T12 13t3.3.4 3.1 1.1q.7.4 1.2 1.1t.4 1.6V20z',
 'up':'M7.4 15.4 12 10.8l4.6 4.6L18 14l-6-6-6 6z',
}

def ic(name, cls='i', style=''):
    return '<svg class="%s" viewBox="0 0 24 24" style="%s"><path fill-rule="evenodd" d="%s"/></svg>' % (cls, style, P[name])

def ic10(back, size=28):
    arrow = 'M12 5V2L7 6l5 4V7a6 6 0 1 1-6 6H4a8 8 0 1 0 8-8z' if back else 'M12 5V2l5 4-5 4V7a6 6 0 1 0 6 6h2a8 8 0 1 1-8-8z'
    return ('<svg class="i" viewBox="0 0 24 24" style="width:%dpx;height:%dpx"><path d="%s"/>'
            '<text x="12" y="16.3" font-size="7" font-weight="800" text-anchor="middle" fill="currentColor" font-family="Roboto,sans-serif">10</text></svg>') % (size, size, arrow)

def icframe(back, size=26):
    if back:
        shape = '<rect x="3" y="5" width="2.4" height="14" rx="1"/><path d="M15 5.5v13L6.8 12z"/>'
        tx = 'x="19.5"'
    else:
        shape = '<rect x="18.6" y="5" width="2.4" height="14" rx="1"/><path d="M9 5.5v13l8.2-6.5z"/>'
        tx = 'x="4.5"'
    return ('<svg class="i" viewBox="0 0 24 24" style="width:%dpx;height:%dpx">%s<text %s y="21.5" font-size="8" font-weight="800" text-anchor="middle" fill="currentColor" font-family="Roboto,sans-serif">1</text></svg>') % (size, size, shape, tx)

PALETTE = [(205, 'sky'), (28, 'sunset'), (140, 'park'), (260, 'night'), (190, 'sea'), (45, 'sand'), (330, 'flowers'), (100, 'field'), (15, 'warm'), (220, 'city')]

def photo(i, extra=''):
    h, kind = PALETTE[i % len(PALETTE)]
    h2 = (h + 35 + (i * 7) % 30) % 360
    sun = 20 + (i * 37) % 60
    hor = 45 + (i * 13) % 30
    return ('<div class="ph" style="background:'
            'radial-gradient(circle at %d%% %d%%, hsla(%d,90%%,85%%,.9) 0 7%%, transparent 8%%),'
            'linear-gradient(180deg, hsl(%d,55%%,62%%) 0%%, hsl(%d,45%%,40%%) %d%%, hsl(%d,40%%,22%%) %d%%, hsl(%d,35%%,14%%) 100%%);%s"></div>') % (
        sun, 18 + (i * 11) % 20, (h + 20) % 360, h, h, hor, h2, hor + 1, h2, extra)

def page(title, css, body):
    return '<!doctype html><html lang="en"><head><meta charset="utf-8"><title>%s</title><style>%s%s</style></head><body>%s</body></html>' % (title, TOKENS, css, body)

def status():
    return '<div class="status"><span class="tnum">21:04</span><span style="display:flex;gap:6px">%s%s</span></div>' % (ic('wifi', style='width:16px;height:16px'), ic('bat', style='width:16px;height:16px'))

def nav(on):
    items = [('send', 'Send'), ('pc', 'PC'), ('tv', 'TV'), ('more', 'More')]
    s = '<div class="nav">'
    for k, l in items:
        s += '<div class="it%s"><div class="pill">%s</div>%s</div>' % (' on' if l == on else '', ic(k), l)
    return s + '<div class="gest"></div></div>'

# ---------------------------------------------------------------- phone: send
def phone_send(selecting=False):
    picked = {1, 2, 3, 4, 6, 7, 8} if selecting else set()
    s = status() + '<div class="screen">'
    if selecting:
        s += ('<div class="top" style="background:var(--surface)"><div class="ib">%s</div><div class="h tnum" style="flex:1;font-size:24px">7 selected</div>'
              '<div class="lab" style="color:var(--primary);padding:0 8px">Select all</div></div>') % ic('close')
    else:
        s += '<div class="top"><div class="h" style="flex:1">Send</div></div>'
        s += ('<div style="display:flex;gap:8px;padding:0 16px 12px;overflow:hidden">'
              '<span class="chip sel">%s To: Saurabhs-PC › Ferry inbox %s</span>'
              '<span class="chip">All photos %s</span></div>') % (ic('pc'), ic('down'), ic('down'))
        s += '<div class="banner">%s<span style="flex:1"><b>1 send waiting</b> for Saurabhs-PC</span><span class="lab" style="color:var(--primary)">Cancel</span></div>' % ic('pc', style='color:var(--warn);width:20px;height:20px')
    s += '<div style="flex:1;overflow:hidden;position:relative">'
    n = 0
    for day, cnt in (('Today', 7), ('Yesterday', 12), ('Sat 28 Nov', 8)):
        act = ('Select all' if selecting else 'Select')
        if selecting and day == 'Today':
            act = 'Clear day'
        s += '<div class="day"><span class="t">%s</span><span class="a">%s</span></div><div class="grid">' % (day, act)
        for k in range(cnt):
            vid = (n % 5 == 2)
            cls = 'tile picked' if n in picked else 'tile'
            s += '<div class="%s">%s' % (cls, photo(n))
            if vid:
                s += '<span class="dur tnum">0:%02d</span><svg class="play" viewBox="0 0 24 24"><path d="%s"/></svg>' % (12 + n % 40, P['play'])
            if selecting:
                if n in picked:
                    s += '<div class="tick">%s</div>' % ic('check')
                else:
                    s += '<div class="sel-ring"></div>'
            s += '</div>'
            n += 1
        s += '</div>'
    if selecting:
        # finger + range hint
        s += ('<div style="position:absolute;left:300px;top:196px;width:44px;height:44px;border-radius:50%;background:rgba(61,220,255,.35);border:2px solid var(--primary)"></div>'
              '<div style="position:absolute;left:150px;top:262px;padding:6px 10px;border-radius:10px;background:var(--sch);font-size:12px;font-weight:600;box-shadow:0 0 0 1px var(--ov)">Drag to select a range</div>')
    s += '</div>'
    if selecting:
        s += ('<div style="position:absolute;left:0;right:0;bottom:96px;padding:12px 16px;display:flex;gap:10px;background:linear-gradient(transparent,var(--bg) 30%%)">'
              '<span class="btn" style="flex:1">%s Send 7</span><span class="btn tvb">%s Play on TV</span></div>') % (ic('send'), ic('cast'))
    s += '</div>' + nav('Send')
    return page('Ferry — Send' + (' (selecting)' if selecting else ''), PHONE, s)

# ---------------------------------------------------------------- phone: preview
def phone_preview():
    s = status() + '<div class="screen" style="background:#000">'
    s += ('<div style="position:absolute;inset:0">%s</div>' % photo(3, 'top:150px;bottom:210px;'))
    s += ('<div class="top" style="position:relative;z-index:2;background:linear-gradient(#000c,transparent)"><div class="ib">%s</div>'
          '<div style="flex:1"><div class="title">IMG_20261203_1804.jpg</div><div class="cap tnum">4000×3000 · 3.1 MB · Today 18:04</div></div>'
          '<div style="width:48px;height:48px;border-radius:50%%;background:var(--primary);display:flex;align-items:center;justify-content:center;box-shadow:0 0 0 3px #000">%s</div></div>') % (
        ic('back'), ic('check', style='fill:var(--onp);width:28px;height:28px'))
    s += '<div style="position:absolute;top:78px;right:12px;font-size:12px;font-weight:700;color:var(--primary)">Selected</div>'
    s += ('<div style="position:absolute;left:0;right:0;bottom:118px;display:flex;justify-content:center;gap:6px">' +
          ''.join('<span style="width:%dpx;height:6px;border-radius:3px;background:%s"></span>' % ((18, 'var(--on)') if k == 3 else (6, '#5b6577')) for k in range(7)) + '</div>')
    s += ('<div style="position:absolute;left:0;right:0;bottom:24px;padding:16px;display:flex;gap:10px">'
          '<span class="btn" style="flex:1">%s Send 8</span><span class="btn tvb">%s Play on TV</span></div>') % (ic('send'), ic('cast'))
    s += '<div class="gest"></div></div>'
    return page('Ferry — Preview', PHONE, s)

# ---------------------------------------------------------------- phone: PC tab
def phone_pc():
    s = status() + '<div class="screen">'
    s += '<div class="top"><div class="ib">%s</div><div style="flex:1;min-width:0"><div class="title">2024</div><div class="cap">Saurabhs-PC</div></div><div class="ib">%s</div></div>' % (ic('back'), ic('search'))
    crumbs = ['Pictures', 'Holidays', '2024']
    s += '<div style="display:flex;align-items:center;gap:2px;padding:0 12px 10px;white-space:nowrap">'
    s += '<span class="chip" style="height:32px">%s</span>' % ic('star', style='width:16px;height:16px;color:var(--primary)')
    for k, c in enumerate(crumbs):
        s += ic('chev', style='width:18px;height:18px;color:var(--onv)') + '<span class="chip%s" style="height:32px">%s</span>' % (' sel' if k == 2 else '', c)
    s += '</div>'
    s += '<div style="display:flex;gap:8px;padding:0 16px 10px"><span class="chip">Name ↑</span><span class="chip sel">Date ↓</span></div>'
    s += '<div style="padding:0 16px;display:grid;grid-template-columns:1fr 1fr;gap:8px">'
    for nm, cnt in (('Goa', '214 items'), ('Shimla', '88 items')):
        s += '<div style="display:flex;align-items:center;gap:10px;height:56px;padding:0 12px;border-radius:12px;background:var(--sc)">%s<div><div class="lab">%s</div><div class="cap">%s</div></div></div>' % (ic('folder', style='color:var(--primary)'), nm, cnt)
    s += '</div><div style="padding:10px 16px 0;display:grid;grid-template-columns:repeat(3,1fr);gap:8px">'
    names = ['beach.jpg', 'sunset.jpg', 'boat.mp4', 'fort.jpg', 'market.jpg', 'kids.mp4', 'temple.jpg', 'rain.jpg', 'train.mp4', 'hills.jpg', 'tea.jpg', 'snow.jpg']
    for k, nm in enumerate(names):
        vid = nm.endswith('mp4')
        s += '<div><div class="tile" style="aspect-ratio:1/1;border-radius:12px">%s%s</div><div class="cap" style="padding:4px 2px 0;color:var(--on);white-space:nowrap;overflow:hidden;text-overflow:ellipsis">%s</div></div>' % (
            photo(k + 4), ('<span class="dur tnum">1:%02d</span><svg class="play" viewBox="0 0 24 24"><path d="%s"/></svg>' % (k * 7 % 60, P['play'])) if vid else '', nm)
    s += '</div>'
    s += '<div style="position:absolute;left:0;right:0;top:0;bottom:96px;background:rgba(0,0,0,.55)"></div>'
    s += '<div style="position:absolute;left:16px;right:16px;bottom:112px;padding:14px;border-radius:24px;background:var(--surface);box-shadow:0 0 0 1px var(--ov)">'
    s += '<div style="display:flex;align-items:center;gap:12px">%s<div style="flex:1"><div class="title" style="font-size:17px">Goa tickets.pdf</div><div class="cap">PDF · 4 pages · 1.2 MB</div></div></div>' % ('<div style="width:52px;height:52px;border-radius:12px;background:var(--sch);display:flex;align-items:center;justify-content:center;color:var(--primary)">%s</div>' % ic('pdf'))
    s += '<div style="display:flex;gap:8px;margin-top:12px"><span class="btn tvb" style="flex:1;height:48px;padding:0 10px;font-size:15px">%s Show on TV</span><span class="btn tonal" style="flex:1;height:48px;padding:0 10px;font-size:15px">%s Save to phone</span></div></div>' % (ic('cast'), ic('dl'))
    s += '</div>' + nav('PC')
    return page('Ferry — PC explorer', PHONE, s)

def phone_pc_root():
    s = status() + '<div class="screen">'
    s += '<div class="top"><div class="h" style="flex:1">Saurabhs-PC</div><div class="ib">%s</div></div>' % ic('search')
    s += '<div style="margin:0 16px 4px;display:flex;align-items:center;gap:8px"><span style="width:8px;height:8px;border-radius:50%;background:var(--ok)"></span><span class="cap" style="color:var(--on)">Connected · read-only browsing</span></div>'
    s += '<div class="row" style="margin:8px 16px 0;padding:12px;border-radius:16px;background:var(--pc);color:var(--onpc)"><div class="ic" style="background:#0a5f75;color:var(--onpc)">%s</div><div class="tx"><div class="t1">Continue: Pictures › Holidays › 2024</div><div class="t2" style="color:#9fdcec">Last folder</div></div>%s</div>' % (ic('folder'), ic('chev'))
    s += '<div class="sec-h">Quick links</div><div style="padding:0 16px;display:grid;grid-template-columns:repeat(4,1fr);gap:8px">'
    for nm, i in (('Desktop', 'desk'), ('Downloads', 'dl'), ('Pictures', 'photo'), ('Videos', 'movie'), ('Documents', 'pdf'), ('Ferry inbox', 'send'), ('Ferry outbox', 'tv')):
        s += '<div style="height:84px;border-radius:16px;background:var(--sc);display:flex;flex-direction:column;align-items:center;justify-content:center;gap:6px">%s<span class="cap" style="color:var(--on);font-size:12px">%s</span></div>' % (ic(i, style='color:var(--primary)'), nm)
    s += '</div><div class="sec-h">Drives</div>'
    for nm, sub, i in (('Local Disk (C:)', '212 GB free of 476 GB', 'drive'), ('Data (D:)', '1.2 TB free of 1.8 TB', 'drive'), ('USB stick (E:)', '28 GB free of 64 GB', 'usb')):
        s += '<div class="row"><div class="ic">%s</div><div class="tx"><div class="t1">%s</div><div class="t2">%s</div></div>%s</div>' % (ic(i), nm, sub, ic('chev', style='color:var(--onv)'))
    s += '</div>' + nav('PC')
    return page('Ferry — PC tab', PHONE, s)

def phone_chooser():
    s = status() + '<div class="screen">'
    s += '<div class="top" style="background:var(--surface)"><div class="ib">%s</div><div style="flex:1"><div class="title">Choose where to send</div><div class="cap">Saurabhs-PC › Pictures › Holidays</div></div></div>' % ic('close')
    s += '<div style="height:8px"></div>'
    for nm, sub in (('2023', '412 items'), ('2024', '1 380 items'), ('Goa trip', '214 items'), ('Wedding', '960 items'), ('Old phone', '3 102 items')):
        s += '<div class="row"><div class="ic">%s</div><div class="tx"><div class="t1">%s</div><div class="t2">%s</div></div>%s</div>' % (ic('folder'), nm, sub, ic('chev', style='color:var(--onv)'))
    s += '<div class="row" style="color:var(--primary)"><div class="ic">%s</div><div class="tx"><div class="t1" style="color:var(--primary)">New folder</div></div></div>' % ic('newf')
    s += ('<div style="position:absolute;left:16px;right:16px;bottom:118px;padding:16px;border-radius:24px;background:var(--surface);box-shadow:0 0 0 1px var(--ov)">'
          '<div class="cap">New folder in Holidays</div><div style="margin:8px 0 14px;height:52px;border-radius:12px;border:2px solid var(--primary);display:flex;align-items:center;padding:0 14px;font-size:17px">Diwali 2026<span style="width:2px;height:24px;background:var(--primary);margin-left:2px"></span></div>'
          '<div style="display:flex;gap:8px;justify-content:flex-end"><span class="btn tonal" style="height:44px">Cancel</span><span class="btn" style="height:44px">Create</span></div></div>')
    s += ('<div style="position:absolute;left:0;right:0;bottom:24px;padding:12px 16px;display:flex"><span class="btn" style="flex:1">%s Send here (Holidays)</span></div>') % ic('send')
    s += '<div class="gest"></div></div>'
    return page('Ferry — Choose folder', PHONE, s)

# ---------------------------------------------------------------- phone: controller
def control(mode):
    zoom = mode == 'zoom'
    col = 'var(--primary)' if zoom else 'var(--sec)'
    s = '<div class="card" style="margin:0 16px;padding:12px 16px 14px">'
    s += '<div style="display:flex;background:var(--sc);border-radius:22px;padding:4px;gap:4px">'
    s += '<div style="flex:1;height:36px;border-radius:18px;display:flex;align-items:center;justify-content:center;gap:6px;font-size:15px;font-weight:700;%s">%s Zoom</div>' % (
        'background:var(--pc);color:var(--onpc)' if zoom else 'color:var(--onv)', ic('zoom', style='width:20px;height:20px'))
    s += '<div style="flex:1;height:36px;border-radius:18px;display:flex;align-items:center;justify-content:center;gap:6px;font-size:15px;font-weight:700;%s">%s Fire TV volume</div></div>' % (
        'background:var(--secc);color:var(--onsecc)' if not zoom else 'color:var(--onv)', ic('vol', style='width:20px;height:20px'))
    if zoom:
        label = '<span style="font-size:15px;font-weight:600;color:var(--onv)">Zoom</span> <span class="tnum" style="font-size:40px;font-weight:700;color:var(--primary)">2.3×</span>'
        right = '<span class="chip" style="height:34px">Fit</span>'
        frac = (2.3 - 1) / 3
        ticks = ''
    else:
        label = '<span style="font-size:15px;font-weight:600;color:var(--onv)">Fire TV volume</span> <span class="tnum" style="font-size:40px;font-weight:700;color:var(--sec)">7<span style="font-size:24px;color:var(--onv)"> / 15</span></span>'
        right = '<span class="chip" style="height:34px">%s Mute</span>' % ic('mute', style='width:18px;height:18px')
        frac = 7 / 15
        ticks = ''.join('<span style="position:absolute;top:50%%;left:%.2f%%;width:2px;height:10px;margin:-5px 0 0 -1px;background:%s"></span>' % (k / 15 * 100, '#00000055' if k / 15 <= frac else 'var(--outline)') for k in range(1, 15))
    s += '<div style="display:flex;align-items:baseline;justify-content:space-between;margin:8px 2px 2px">' + '<span>%s</span>%s</div>' % (label, right)
    s += '<div style="display:flex;align-items:center;gap:10px">'
    s += '<span class="ib fill" style="width:40px;height:40px;font-size:24px;font-weight:700">−</span>'
    s += '<div style="position:relative;flex:1;height:36px"><div style="position:absolute;left:0;right:0;top:12px;height:12px;border-radius:6px;background:var(--sch);box-shadow:inset 0 0 0 1px var(--outline)"></div>'
    s += '<div style="position:absolute;left:0;top:12px;height:12px;width:%.1f%%;border-radius:6px;background:%s"></div>%s' % (frac * 100, col, ticks)
    s += '<div style="position:absolute;top:2px;left:calc(%.1f%% - 16px);width:32px;height:32px;border-radius:50%%;background:%s;box-shadow:0 0 0 4px rgba(14,17,22,.9)"></div></div>' % (frac * 100, col)
    s += '<span class="ib fill" style="width:40px;height:40px;font-size:24px;font-weight:700">+</span></div></div>'
    return s

def phone_tv(mode='volume', more=False):
    s = status() + '<div class="screen">'
    s += ('<div class="top" style="min-height:52px"><span class="chip tv">%s Living room TV %s</span><div style="flex:1"></div><div class="ib">%s</div></div>') % (ic('tv'), ic('down'), ic('more'))
    # video card
    s += '<div class="card" style="margin:0 16px 10px;padding:14px 16px 12px">'
    s += '<div style="display:flex;align-items:center;gap:8px"><span style="width:8px;height:8px;border-radius:50%;background:var(--ok)"></span><span class="cap" style="color:var(--on)">Paused on the TV</span><span style="flex:1"></span><span class="cap tnum">2 / 9 in Goa</span></div>'
    s += '<div class="title" style="margin:4px 0 10px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">boat_ride_harbour.mp4</div>'
    # seek bar with loop marks (amber, M235)
    a, b, p = 22, 61, 47
    s += '<div style="position:relative;height:34px">'
    s += '<div style="position:absolute;left:0;right:0;top:15px;height:6px;border-radius:3px;background:var(--sch)"></div>'
    s += '<div style="position:absolute;left:%d%%;width:%d%%;top:13px;height:10px;border-radius:5px;background:rgba(255,200,87,.40)"></div>' % (a, b - a)
    s += '<div style="position:absolute;left:0;width:%d%%;top:15px;height:6px;border-radius:3px;background:var(--primary)"></div>' % p
    for x, l in ((a, 'A'), (b, 'B')):
        s += '<div style="position:absolute;left:calc(%d%% - 10px);top:-6px;width:20px;height:20px;border-radius:6px 6px 6px 0;background:var(--warn);color:#2A1E00;font-size:12px;font-weight:800;display:flex;align-items:center;justify-content:center">%s</div><div style="position:absolute;left:calc(%d%% - 1px);top:12px;width:2px;height:12px;background:var(--warn)"></div>' % (x, l, x)
    s += '<div style="position:absolute;left:calc(%d%% - 11px);top:7px;width:22px;height:22px;border-radius:50%%;background:var(--primary);box-shadow:0 0 0 3px var(--surface)"></div></div>' % p
    s += '<div style="display:flex;justify-content:space-between" class="cap tnum"><span>0:34</span><span>1:14</span></div>'
    s += '<div style="display:flex;align-items:center;justify-content:space-between;margin:8px 0 6px">'
    s += '<span class="ib">%s</span><span class="ib">%s</span>' % (ic('prev', style='width:30px;height:30px'), ic10(True, 30))
    s += '<span style="width:72px;height:72px;border-radius:50%%;background:var(--primary);display:flex;align-items:center;justify-content:center;color:var(--onp)">%s</span>' % ic('play', style='width:38px;height:38px')
    s += '<span class="ib">%s</span><span class="ib">%s</span></div>' % (ic10(False, 30), ic('next', style='width:30px;height:30px'))
    loopchip = '<span class="chip" style="background:#3a2e0c;color:var(--warn);border-color:transparent">%s Loop 0:16–0:45</span>' % ic('repeat', style='width:18px;height:18px')
    speedchip = '<span class="chip sel">%s 1.5×</span>' % ic('speed', style='width:18px;height:18px')
    if more:
        s += '<div style="display:flex;align-items:center;gap:8px;margin-top:4px"><span class="lab" style="color:var(--primary);flex:1;display:inline-flex;align-items:center;gap:4px;white-space:nowrap">More controls %s</span></div>' % ic('down', style='width:18px;height:18px;transform:rotate(180deg)')
        s += '<div style="display:flex;gap:8px;margin-top:8px">'
        s += '<span class="chip" style="flex:1;justify-content:center">%s 1 frame</span><span class="chip" style="flex:1;justify-content:center">1 frame %s</span></div>' % (icframe(True, 20), icframe(False, 20))
        s += '<div style="display:flex;gap:8px;margin-top:8px">%s<span class="chip" style="flex:1;background:#3a2e0c;color:var(--warn);border-color:transparent">%s Loop 0:16–0:45 · Clear</span></div>' % (speedchip, ic('repeat', style='width:18px;height:18px'))
        s += '</div>'
    else:
        s += '<div style="display:flex;align-items:center;gap:8px;margin-top:4px"><span class="lab" style="color:var(--primary);flex:1;display:inline-flex;align-items:center;gap:4px;white-space:nowrap">More controls %s</span>%s%s</div></div>' % (ic('down', style='width:18px;height:18px'), speedchip, loopchip)
    s += control(mode)
    # pad
    s += '<div style="margin:10px 16px 0;height:%dpx;border-radius:24px;background:var(--sc);position:relative;box-shadow:inset 0 0 0 1px var(--ov)">' % (150 if more else 236)
    for st, ar in (('top:6px;left:50%;margin-left:-20px', 'up'), ('bottom:6px;left:50%;margin-left:-20px;transform:rotate(180deg)', 'up'), ('left:6px;top:50%;margin-top:-20px;transform:rotate(-90deg)', 'up'), ('right:6px;top:50%;margin-top:-20px;transform:rotate(90deg)', 'up')):
        s += '<div style="position:absolute;%s;width:40px;height:40px;display:flex;align-items:center;justify-content:center;color:var(--onv)">%s</div>' % (st, ic(ar, style='width:32px;height:32px'))
    s += '<div style="position:absolute;inset:50px 60px;border-radius:18px;border:1px dashed var(--ov);display:flex;flex-direction:column;align-items:center;justify-content:center;gap:4px"><span style="font-size:20px;font-weight:800;color:var(--on)">OK</span><span class="cap">swipe to move · pinch to zoom</span></div></div>'
    s += '<div style="display:flex;gap:8px;margin:10px 16px 0">'
    for i, l in (('back', 'TV Back'), ('home', 'Ferry home'), ('menu', 'TV Menu')):
        s += '<span class="chip" style="flex:1;justify-content:center;height:44px">%s %s</span>' % (ic(i), l)
    s += '</div></div>' + nav('TV')
    return page('Ferry — TV controller (%s)' % mode, PHONE, s)

def phone_more():
    s = status() + '<div class="screen"><div class="top"><div class="h">More</div></div>'
    s += '<div class="row" style="margin:0 16px 8px;border-radius:16px;background:var(--sc)"><div class="ic" style="color:var(--warn)">%s</div><div class="tx"><div class="t1">Something\'s wrong</div><div class="t2">Marks this moment so the problem can be found in Ferry\'s logs</div></div></div>' % ic('bug')
    rows = [('person', 'Set up another device', 'A PC, a Fire TV or another phone'), ('dl', 'Update Ferry', 'Version 2.2.214 is ready'), ('gear', 'Settings', 'Device name, location, folders, logging'), ('help', 'Guide', 'How Ferry works, with pictures'), ('info', 'About', 'Ferry 2.2.201 · MIT licence')]
    for i, t, sub in rows:
        extra = '<span style="width:10px;height:10px;border-radius:50%;background:var(--primary)"></span>' if t == 'Update Ferry' else ic('chev', style='color:var(--onv)')
        s += '<div class="row"><div class="ic">%s</div><div class="tx"><div class="t1">%s</div><div class="t2">%s</div></div>%s</div>' % (ic(i), t, sub, extra)
    s += '</div>' + nav('More')
    return page('Ferry — More', PHONE, s)

# ---------------------------------------------------------------- TV
def tv_header(title='Ferry', right=''):
    return ('<div style="display:flex;align-items:center;gap:16px;height:44px"><span style="font-size:30px;font-weight:800;letter-spacing:-.5px">%s</span>%s<span style="flex:1"></span>%s<span class="lab tnum var">21:04</span></div>') % (title, right, '')

def tv_home():
    s = '<div class="safe">' + tv_header('Ferry', '<span class="chip"><span class="dot" style="background:var(--ok)"></span>Connected to Saurabhs-PC</span>')
    rows = [('Continue', [('boat_ride.mp4', 3, '0:34 left', 0.45), ('Kim — R. Kipling', 7, 'Book · 34 %', 0.34), ('Diwali party.mp4', 1, '12:03 left', 0.2)]),
            ('Saurabhs-PC', [('Browse PC', -1, '', 0), ('Videos · 12', 5, '', 0), ('Photos · 340', 2, '', 0), ('Documents · 4', -2, '', 0), ('Books · 3', -3, '', 0)]),
            ('From phones', [('Recipe.pdf', -2, '', 0), ('Ferry 2.2.214.apk', -4, '', 0)])]
    y = 62
    for ri, (rt, items) in enumerate(rows):
        s += '<div style="position:absolute;top:%dpx;left:0;right:0"><div class="title" style="margin-bottom:10px">%s</div><div style="display:flex;gap:16px">' % (y, rt)
        for ii, (nm, pi, sub, prog) in enumerate(items):
            w, h = (204, 112)
            foc = (ri == 1 and ii == 0)
            if pi >= 0:
                inner = photo(pi)
            else:
                icon = {-1: 'folder', -2: 'pdf', -3: 'book', -4: 'apk'}[pi]
                inner = '<div class="ph" style="display:flex;align-items:center;justify-content:center;background:%s;color:%s">%s</div>' % ('var(--pc)' if foc else 'var(--sch)', 'var(--onpc)' if foc else 'var(--primary)', ic(icon, style='width:52px;height:52px;margin-top:-22px'))
            bar = ''
            if prog:
                bar = '<div style="position:absolute;left:0;right:0;bottom:0;height:5px;background:#0008"><div style="height:5px;width:%d%%;background:var(--primary)"></div></div>' % (prog * 100)
            s += '<div class="tile%s" style="width:%dpx;height:%dpx">%s<div class="nm">%s%s</div>%s</div>' % (' focus' if foc else '', w, h, inner, nm, ('<div style="font-size:20px;font-weight:500;color:var(--onv)">%s</div>' % sub) if sub else '', bar)
        s += '</div></div>'
        y += 172
    s += '</div>'
    return page('Ferry TV — Home', TV, s)

def tv_explorer():
    s = '<div class="safe">' + tv_header('Saurabhs-PC', '<span class="chip">Pictures › Holidays › 2024</span>')
    s += '<div style="position:absolute;top:62px;left:0;width:250px;bottom:0;display:flex;flex-direction:column;gap:6px">'
    for i, nm, on in (('star', 'Pictures', True), ('movie', 'Videos', False), ('dl', 'Downloads', False), ('desk', 'Desktop', False), ('pdf', 'Documents', False), ('send', 'Ferry inbox', False), ('tv', 'Ferry outbox', False), ('drive', 'Local Disk (C:)', False), ('usb', 'USB stick (E:)', False)):
        s += '<div style="display:flex;align-items:center;gap:12px;height:44px;padding:0 14px;border-radius:14px;%s;font-size:22px;font-weight:600">%s%s</div>' % ('background:var(--sc);color:var(--primary)' if on else 'color:var(--onv)', ic(i), nm)
    s += '</div><div style="position:absolute;top:62px;left:274px;right:0;bottom:0">'
    s += '<div style="display:grid;grid-template-columns:repeat(4,1fr);gap:16px">'
    items = [('Goa', -1), ('Shimla', -1), ('beach.jpg', 4), ('sunset.jpg', 5), ('boat.mp4', 6), ('fort.jpg', 7), ('market.jpg', 8), ('kids.mp4', 9)]
    for k, (nm, pi) in enumerate(items):
        foc = k == 4
        inner = photo(pi) if pi >= 0 else '<div class="ph" style="display:flex;align-items:center;justify-content:center;background:var(--sch);color:var(--primary)">%s</div>' % ic('folder', style='width:52px;height:52px;margin-top:-20px')
        vid = nm.endswith('.mp4')
        badge = ('<div style="position:absolute;right:8px;top:8px;padding:2px 8px;border-radius:8px;background:#000a;font-size:20px;font-weight:700" class="tnum">1:14</div>') if vid else ''
        s += '<div class="tile%s" style="height:118px">%s%s<div class="nm">%s</div></div>' % (' focus' if foc else '', inner, badge, nm)
    s += '</div><div style="margin-top:22px;display:flex;align-items:center;gap:14px" class="lab var"><span style="color:var(--on)">OK</span> open <span style="width:10px"></span><span style="color:var(--on)">☰</span> sort, slideshow <span style="width:10px"></span><span style="color:var(--on)">Back</span> up one folder</div></div></div>'
    return page('Ferry TV — Explorer', TV, s)

def tv_player():
    s = '<div style="position:absolute;inset:0">%s</div>' % photo(6)
    s += '<div style="position:absolute;inset:0;background:linear-gradient(transparent 55%,rgba(0,0,0,.88))"></div>'
    s += '<div class="safe">'
    s += '<div style="position:absolute;top:0;right:0;display:flex;gap:10px"><span class="chip" style="background:#000a">%s Zoom 1.6×</span><span class="chip" style="background:var(--pc);color:var(--onpc)">%s 1.5×</span><span class="chip" style="background:#3a2e0c;color:var(--warn)">%s Loop</span></div>' % (ic('zoom'), ic('speed'), ic('repeat'))
    s += '<div style="position:absolute;top:150px;left:50%;margin-left:-110px;width:220px;height:84px;border-radius:24px;background:#000b;display:flex;align-items:center;justify-content:center;gap:10px;font-size:30px;font-weight:800">' + icframe(False, 40) + '<span class="tnum">0:34.07</span></div>'
    s += '<div style="position:absolute;left:0;right:0;bottom:0">'
    s += '<div style="display:flex;align-items:baseline;gap:14px;margin-bottom:10px"><span class="title">boat_ride_harbour.mp4</span><span class="lab var">Paused · 2 of 9 in Goa</span></div>'
    a, b, p = 22, 61, 46
    s += '<div style="position:relative;height:40px">'
    s += '<div style="position:absolute;left:0;right:0;top:18px;height:8px;border-radius:4px;background:#ffffff33"></div>'
    s += '<div style="position:absolute;left:%d%%;width:%d%%;top:15px;height:14px;border-radius:7px;background:rgba(255,200,87,.45)"></div>' % (a, b - a)
    s += '<div style="position:absolute;left:0;width:%d%%;top:18px;height:8px;border-radius:4px;background:var(--primary)"></div>' % p
    for x, l in ((a, 'A'), (b, 'B')):
        s += '<div style="position:absolute;left:calc(%d%% - 14px);top:-14px;width:28px;height:28px;border-radius:8px 8px 8px 0;background:var(--warn);color:#2A1E00;font-size:20px;font-weight:800;display:flex;align-items:center;justify-content:center">%s</div><div style="position:absolute;left:calc(%d%% - 1.5px);top:14px;width:3px;height:16px;background:var(--warn)"></div>' % (x, l, x)
    s += '<div style="position:absolute;left:calc(%d%% - 13px);top:9px;width:26px;height:26px;border-radius:50%%;background:var(--primary);box-shadow:0 0 0 4px #000"></div></div>' % p
    s += '<div style="display:flex;justify-content:space-between;margin-top:4px" class="lab tnum"><span>0:34</span><span style="color:var(--warn)">Loop 0:16 – 0:45</span><span class="var">1:14</span></div>'
    s += '<div style="display:flex;gap:14px;margin-top:12px;align-items:center" class="lab var"><span style="color:var(--on)">← →</span> 10 s <span style="width:14px"></span><span style="color:var(--on)">Rewind / Fast-fwd</span> 30 s <span style="width:14px"></span><span style="color:var(--on)">☰</span> speed, loop, frame by frame, zoom</div>'
    s += '</div></div>'
    return page('Ferry TV — Player', TV, s)

def tv_epub():
    s = '<div style="position:absolute;inset:0;background:var(--bg)"></div><div class="safe">'
    s += '<div style="display:flex;justify-content:space-between" class="lab var"><span>Kim — Rudyard Kipling</span><span class="chip" style="height:32px;font-size:20px">Text size 130 %</span></div>'
    s += '<div style="width:600px;margin:18px auto 0;font-family:Georgia,\'Noto Serif\',serif;font-size:24px;line-height:1.55;color:var(--on)">'
    s += '<div style="font-size:30px;font-weight:700;margin-bottom:12px">Chapter III</div>'
    s += '<p>He sat, in defiance of municipal orders, astride the gun Zam-Zammah on her brick platform opposite the old Ajaib-Gher — the Wonder House, as the natives call the Lahore Museum. Who hold Zam-Zammah, that “fire-breathing dragon”, hold the Punjab; for the great green-bronze piece is always first of the conqueror’s loot.</p></div>'
    s += '<div style="position:absolute;left:0;right:0;bottom:0;display:flex;align-items:center;gap:16px"><span class="lab">Chapter 3 of 21</span><div style="flex:1;height:6px;border-radius:3px;background:var(--sch)"><div style="width:34%;height:6px;border-radius:3px;background:var(--primary)"></div></div><span class="lab tnum">34 %</span></div>'
    s += '</div>'
    return page('Ferry TV — Book', TV, s)

def tv_dialog():
    s = '<div style="position:absolute;inset:0">%s</div><div style="position:absolute;inset:0;background:rgba(0,0,0,.62)"></div>' % photo(1)
    s += '<div style="position:absolute;left:50%;top:50%;width:520px;margin-left:-260px;transform:translateY(-50%);padding:30px 34px;border-radius:24px;background:var(--sch)">'
    s += '<div class="h" style="font-size:32px">Resume?</div><div class="body var" style="margin:10px 0 24px">boat_ride_harbour.mp4 was stopped at <b style="color:var(--on)" class="tnum">0:34</b>.</div>'
    s += '<div style="display:flex;flex-direction:column;gap:12px"><span class="btnf focus">%s Resume from 0:34</span><span class="btnf ghost">Start over</span></div>' % ic('play')
    s += '<div class="lab var" style="margin-top:20px;font-size:20px">Play on the phone also resumes</div></div>'
    return page('Ferry TV — Resume overlay', TV, s)

PCCSS = """
html,body{width:900px;height:680px}
body{background:var(--bg)}
.side{position:absolute;left:0;top:0;bottom:0;width:210px;background:var(--surface);padding:20px 12px}
.nv{display:flex;align-items:center;gap:12px;height:44px;padding:0 14px;border-radius:22px;font-size:15px;font-weight:600;color:var(--onv)}
.nv.on{background:var(--pc);color:var(--onpc)}
.main{position:absolute;left:210px;top:0;right:0;bottom:0;padding:24px 28px}
.h{font-size:26px;font-weight:700}
.card{background:var(--surface);border-radius:16px;padding:16px 18px}
.cap{font-size:13px;color:var(--onv)}
.t1{font-size:15px;font-weight:600}
"""

def pc_window():
    s = '<div class="side"><div style="display:flex;align-items:center;gap:10px;padding:0 10px 22px"><div style="width:34px;height:34px;border-radius:10px;background:var(--primary);display:flex;align-items:center;justify-content:center;color:var(--onp)">%s</div><span style="font-size:22px;font-weight:800">Ferry</span></div>' % ic('send', style='width:20px;height:20px')
    for i, nm in (('home', 'Status'), ('folder', 'Folders'), ('person', 'Add a device'), ('gear', 'Settings'), ('pdf', 'Logs'), ('info', 'About')):
        s += '<div class="nv%s">%s%s</div>' % (' on' if nm == 'Status' else '', ic(i, style='width:20px;height:20px'), nm)
    s += '<div style="position:absolute;bottom:18px;left:22px" class="cap">Ferry 2.2.201<br>Closing this window keeps<br>Ferry running in the tray.</div></div>'
    s += '<div class="main"><div style="display:flex;align-items:center;gap:12px"><div class="h">Ready</div><span style="display:inline-flex;align-items:center;gap:6px;padding:4px 10px;border-radius:12px;background:#12301d;color:var(--ok);font-size:13px;font-weight:700"><span style="width:8px;height:8px;border-radius:50%;background:var(--ok)"></span>Receiving from phones</span></div>'
    s += '<div class="cap" style="margin:4px 0 18px">Phones and TVs on this Wi-Fi find this PC by themselves.</div>'
    s += '<div class="card" style="margin-bottom:14px"><div style="display:flex;justify-content:space-between"><span class="t1">vivo X200 Pro is sending</span><span class="cap tnum">34 of 105 · 24.1 MB/s</span></div><div style="height:8px;border-radius:4px;background:var(--sch);margin-top:10px"><div style="width:32%;height:8px;border-radius:4px;background:var(--primary)"></div></div><div class="cap" style="margin-top:8px">To Pictures › Holidays › 2024 · every file checked: arrived complete and unchanged</div></div>'
    s += '<div style="display:grid;grid-template-columns:1fr 1fr;gap:14px"><div class="card"><div class="t1" style="margin-bottom:10px">Devices seen</div>'
    for nm, t, c in (('vivo X200 Pro', 'now', 'var(--ok)'), ('Living room TV', '2 min ago', 'var(--ok)'), ('Galaxy A54 (Asha)', 'yesterday', 'var(--outline)')):
        s += '<div style="display:flex;align-items:center;gap:10px;height:34px"><span style="width:8px;height:8px;border-radius:50%%;background:%s"></span><span style="flex:1;font-size:14px">%s</span><span class="cap">%s</span></div>' % (c, nm, t)
    s += '</div><div class="card"><div class="t1" style="margin-bottom:10px">Recent</div>'
    for nm, t in (('105 photos from vivo X200 Pro', '21:02 · 5.9 GB · 24.3 MB/s'), ('boat.mp4 played on TV', '20:41'), ('Recipe.pdf saved to phone', '19:15')):
        s += '<div style="padding:5px 0"><div style="font-size:14px">%s</div><div class="cap">%s</div></div>' % (nm, t)
    s += '</div></div>'
    s += '<div class="card" style="margin-top:14px;display:flex;align-items:center;gap:14px"><div style="flex:1"><div class="t1">Update ready: Ferry 2.2.214</div><div class="cap">Downloaded from GitHub and checked. Phones and the TV are offered it next.</div></div><span style="height:40px;padding:0 20px;border-radius:20px;background:var(--primary);color:var(--onp);display:flex;align-items:center;font-weight:700">Install</span></div>'
    s += '</div>'
    return page('Ferry — PC window', PCCSS, s)

SCREENS = {
    'phone-send': phone_send(False), 'phone-select': phone_send(True), 'phone-preview': phone_preview(),
    'phone-pc': phone_pc(), 'phone-pc-root': phone_pc_root(), 'phone-folder-chooser': phone_chooser(),
    'phone-tv': phone_tv('volume'), 'phone-tv-more': phone_tv('zoom', more=True), 'phone-more': phone_more(),
    'tv-home': tv_home(), 'tv-explorer': tv_explorer(), 'tv-player': tv_player(), 'tv-epub': tv_epub(), 'tv-dialog': tv_dialog(),
    'pc-window': pc_window(),
}
os.makedirs(OUT, exist_ok=True)
for k, v in SCREENS.items():
    with open(os.path.join(OUT, k + '.html'), 'w') as f:
        f.write(v)
print(len(SCREENS), 'files')
