# Third-Party Data Licenses

This project embeds offline Chinese character stroke-order and reading data derived from open-source datasets:

1. **Conway Stroke Data**
   - License: CC0-1.0 / CC-BY-4.0
   - Used via `stroke.dict.yaml` for GB/T 13000.1 / national-standard 5-stroke sequences (`h/s/p/n/z`).

2. **單手筆順輸入法 3.1 碼表 (rime-stroke)**
   - License: GPL-3.0-or-later
   - Used via `stroke.dict.yaml` for single-character stroke sequences and frequency weights.

3. **Make Me a Hanzi (`graphics.txt`, optional vector stroke animation asset `hanzi_graphics.mhzg`)**
   - Source: https://github.com/skishore/makemeahanzi
   - License: Arphic Public License / LGPL (derived from Arphic PL fonts)
   - Used only for optional step-by-step SVG brush-stroke outline and median animation in `stroke-lookup-app`.
