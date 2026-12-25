// Page side of the proof: what a page sees of picked and dropped files, and a fetch with the File itself as body.
"use strict";
const S = { files: [], events: [], got: 0 };
const pick = document.getElementById("pick"), card = document.getElementById("card");
const info = f => ({ name: f.name, size: f.size, date: f.lastModified });
function take(how, list, trusted, dirs) {
  S.files = Array.from(list); S.got++;
  S.last = { how, trusted, dirs, files: S.files.map(info) };
}
document.getElementById("send").onclick = e => { S.events.push("click trusted=" + e.isTrusted); pick.value = ""; pick.click(); };
pick.onchange = e => take("input", pick.files, e.isTrusted, []);
card.ondragover = e => { e.preventDefault(); e.dataTransfer.dropEffect = "copy"; };
card.ondrop = e => {
  e.preventDefault();
  const dirs = Array.from(e.dataTransfer.items).map(i => { const x = i.webkitGetAsEntry(); return x ? x.isDirectory : null; });
  take("drop", e.dataTransfer.files, e.isTrusted, dirs);
};
async function sendAll(q) {
  const out = [];
  for (const f of S.files) {
    const t = performance.now();
    try {
      const r = await fetch("/up?name=" + encodeURIComponent(f.name) + (q || ""),
        { method: "POST", body: f, headers: { "X-Ferry-Local": "token" } });
      const j = await r.json(); j.page_ms = Math.round(performance.now() - t); out.push(j);
    } catch (e) { out.push({ error: String(e) }); }
  }
  return out;
}
