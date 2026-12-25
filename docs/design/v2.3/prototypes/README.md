# Paged-reader prototype (research for 2.3)
- `reader.css`: the page layout. `make_fixtures.py OUTDIR`: test chapters with invented text.
- `measure.js PORT OUTDIR WIDTH HEIGHT DPR FONTPX [names]`: starts a small server, drives a Chromium started with
  `--remote-debugging-port=PORT`, and prints pages, cut lines, cut images, text outside its page. `PLACE=1` measures the
  place after a text-size change, `SHOTS=dir` saves page pictures. Needs Node and the `ws` package.
- `unsafe-book-page.html`: tries to run scripts and reach the network; the title must stay "clean".
Old Chromium versions came from Electron releases (3.1 = 66, 4.2 = 69, 6.1 = 76, 9.4 = 83, 13.6 = 91, 17.4 = 98, 22.3 = 108).
