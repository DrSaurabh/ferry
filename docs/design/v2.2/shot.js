const { chromium } = require('playwright');
const fs = require('fs'), path = require('path');
(async () => {
  const dir = process.argv[2], out = path.join(dir, 'png');
  const b = await chromium.launch();
  for (const f of fs.readdirSync(dir).filter(f => f.endsWith('.html'))) {
    const tv = f.startsWith('tv-'), pc = f.startsWith('pc-');
    const vp = tv ? {width:1280,height:720} : pc ? {width:900,height:680} : {width:412,height:915};
    const p = await b.newPage({viewport: vp, deviceScaleFactor: 1});
    await p.goto('file://' + path.join(dir, f));
    await p.screenshot({path: path.join(out, f.replace('.html', '.png'))});
    await p.close();
  }
  await b.close();
})();
