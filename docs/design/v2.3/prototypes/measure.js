// Measures the paged-reader prototype over the DevTools protocol in any Chromium (old ones too).
// Usage: node measure.js PORT FIXTUREDIR WIDTH HEIGHT DPR FONTPX [names]   (needs the `ws` package)
// The page itself runs under CSP script-src 'none'; only this tool's own Runtime.evaluate looks at the layout.
const http = require('http'), fs = require('fs'), path = require('path'), WebSocket = require('ws');
const [port, dir, W, H, dpr, font] = [process.argv[2], process.argv[3], ...process.argv.slice(4, 8).map(Number)];
const names = process.argv[8] ? process.argv[8].split(',') : ['plain', 'short', 'longwords', 'images', 'tables', 'rtl', 'hostile', 'nested', 'log', 'big'];
const shots = process.env.SHOTS;
const CSP = "default-src 'none'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; font-src 'self'; script-src 'none'";
const srv = http.createServer((q, r) => {
  const f = q.url.startsWith('/reader.css') ? path.join(__dirname, 'reader.css') : path.join(dir, path.basename(q.url.split('?')[0]));
  if (!fs.existsSync(f)) { r.writeHead(404); return r.end(); }
  const t = f.endsWith('.css') ? 'text/css' : f.endsWith('.png') ? 'image/png' : 'text/html; charset=utf-8';
  r.writeHead(200, { 'Content-Type': t, 'Content-Security-Policy': CSP, 'Cache-Control': 'no-store' });
  let b = fs.readFileSync(f);
  if (f.endsWith('.css')) b = b.toString().replace('font: 22px', `font: ${font}px`);
  r.end(b);
}).listen(0, '127.0.0.1', main);
const get = u => new Promise((a, b) => http.get(u, r => { let s = ''; r.on('data', d => s += d).on('end', () => a(JSON.parse(s))); }).on('error', b));
// Runs in the page: pages, lines cut at the top/bottom edge, text outside its page's column, blank pages.
const PROBE = `(() => { const W = document.documentElement.clientWidth, H = innerHeight, G = 48, P = W + G, se = document.scrollingElement;
  const sw = se.scrollWidth, pages = Math.round((sw - W) / P) + 1, resid = +(sw - ((pages - 1) * P + W)).toFixed(2);
  const sx = se.scrollLeft, sy = se.scrollTop; const used = new Set(); let lines = 0, cut = 0, out = 0, firstCut = null;
  const tw = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT); const r = document.createRange(); let n;
  while (n = tw.nextNode()) { if (!n.data.trim()) continue; r.selectNodeContents(n);
    for (const b of r.getClientRects()) { if (b.width < 1) continue; lines++;
      const l = b.left + sx, t = b.top + sy, p = Math.floor((l + 0.5) / P); used.add(p);
      if (t < -1.5 || t + b.height > H + 1.5) { cut++; firstCut = firstCut || [p, Math.round(t), Math.round(b.height), n.data.slice(0, 20)]; }
      if (l + b.width > p * P + W + 1.5) out++; } }
  let imgCut = 0, imgs = 0; for (const i of document.images) { const b = i.getClientRects(); imgs++; const c = b[0]; if (!c) continue;
      const p = Math.floor((c.left + sx + 0.5) / P); used.add(p); if (b.length > 1 || c.top + sy < -1.5 || c.bottom + sy > H + 1.5) imgCut++; }
  let blank = 0; for (let i = 0; i < pages; i++) if (!used.has(i)) blank++;
  return { W, H, pages, resid, lines, cut, out, imgs, imgCut, blank, vscroll: se.scrollHeight - H, firstCut }; })()`;
async function main() {
  let t; for (let i = 0; i < 40 && !t; i++) { try { t = (await get(`http://127.0.0.1:${port}/json`)).find(x => x.type === 'page'); } catch (e) {} if (!t) await new Promise(r => setTimeout(r, 250)); }
  const ver = (await get(`http://127.0.0.1:${port}/json/version`)).Browser;
  const ws = new WebSocket(t.webSocketDebuggerUrl, { maxPayload: 1 << 28 }); await new Promise(r => ws.on('open', r));
  let id = 0; const wait = new Map(), ev = {};
  ws.on('message', m => { m = JSON.parse(m); if (m.id) wait.get(m.id)(m); else if (ev[m.method]) ev[m.method](m.params); });
  const send = (method, params = {}) => new Promise((a, b) => { const i = ++id; wait.set(i, m => m.error ? b(new Error(method + ' ' + JSON.stringify(m.error))) : a(m.result)); ws.send(JSON.stringify({ id: i, method, params })); });
  const evalJs = async e => { const r = await send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }); if (r.exceptionDetails) throw new Error(JSON.stringify(r.exceptionDetails).slice(0, 400)); return r.result.value; };
  await send('Page.enable'); await send('Emulation.setDeviceMetricsOverride', { width: W, height: H, deviceScaleFactor: dpr, mobile: true, fitWindow: false });
  const base = `http://127.0.0.1:${srv.address().port}/`;
  for (const n of names) {
    const t0 = Date.now(); const loaded = new Promise(r => ev['Page.loadEventFired'] = r); await send('Page.navigate', { url: base + n + '.html' }); await loaded;
    const m = await evalJs(PROBE); const ms = Date.now() - t0;
    // place: which character starts page k; then the same fraction after a text-size change
    console.log(JSON.stringify(Object.assign({ ver, n, font, dpr, ms }, m)));
    if (process.env.PLACE) {
      const FIRST = `(() => { const W = document.documentElement.clientWidth; const r = document.caretRangeFromPoint(3, 14) || document.caretRangeFromPoint(W/2, 14); if (!r) return -1; const x = document.createRange(); x.setStart(document.body, 0); x.setEnd(r.startContainer, r.startOffset); return x.toString().length; })()`;
      const total = await evalJs('document.body.textContent.length'); const res = [];
      const setF = f => evalJs(`document.body.style.setProperty('font-size','${f}px','important'); new Promise(r=>setTimeout(r,60))`);
      const pagesNow = `Math.round((document.scrollingElement.scrollWidth-document.documentElement.clientWidth)/(document.documentElement.clientWidth+48))+1`;
      for (const f2 of [Math.round(font * 1.5), Math.round(font * 0.8)]) for (let k = 1; k < 20; k++) {
        await setF(font); const pg = await evalJs(pagesNow), page = Math.floor(pg * k / 20);
        await evalJs(`window.scrollTo(${page}*(document.documentElement.clientWidth+48),0)`); const c1 = await evalJs(FIRST);
        await setF(f2); const pg2 = await evalJs(pagesNow), page2 = Math.min(pg2 - 1, Math.floor((page + 0.5) / pg * pg2));
        await evalJs(`window.scrollTo(${page2}*(document.documentElement.clientWidth+48),0)`); const c2 = await evalJs(FIRST);
        res.push((c2 - c1) / (total / pg2)); }
      res.sort((a, b) => a - b); const abs = res.map(Math.abs).sort((a, b) => a - b);
      console.log('  place error after a text-size change, in new pages: median', abs[abs.length >> 1].toFixed(2), 'worst', abs[abs.length - 1].toFixed(2));
    }
    if (shots) { fs.mkdirSync(shots, { recursive: true }); const k = Math.min(m.pages, Number(process.env.SHOTPAGES || 40));
      for (let i = 0; i < k; i++) { const p = i < k - 1 ? i : m.pages - 1; await evalJs(`window.scrollTo(Math.round(${p}*(document.documentElement.clientWidth+48)*${dpr})/${dpr},0)`); await new Promise(r => setTimeout(r, 40));
        const s = await send('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(path.join(shots, `${ver.replace(/\W+/g, '_')}-${n}-${String(p).padStart(4, '0')}.png`), Buffer.from(s.data, 'base64')); } }
  }
  ws.close(); srv.close(); process.exit(0);
}
