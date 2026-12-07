#!/usr/bin/env python3
"""Generate compact offline stroke-order dictionaries for both:
  1. Standalone Android APP: assets/stroke_order.bin (MSTK v1) + optional assets/hanzi_graphics.mhzg (MHZG v1)
  2. Baidu IME Xposed module: src/app/moli/baidutoolbar/StrokeData.java (gzip + Base64 chunks of MSTK v1)
"""

import argparse
import base64
import gzip
import json
import os
import re
import sqlite3
import struct
import sys
import zlib

DEFAULT_STROKE_YAML = "/home/user/Documents/Codex/2026-11-21/pvu/msime-source/target/stroke-phrase-source/stroke.dict.yaml"
DEFAULT_PINYIN_DB = "/home/user/Documents/Codex/2026-11-21/pvu/msime-source/target/resources-full/msime-pinyin.db"

STROKE_MAP = {"h": 0, "s": 1, "p": 2, "n": 3, "z": 4}
REV_STROKE = "hspnz"
BLOCK_SIZE = 64
MAX_JAVA_CHUNK = 24000
MAX_MHZG_BYTES = 25 * 1024 * 1024

SPOT_CHECK_CHARS = list("一火方万兜凸凹爽匕戈乃九力必母贯里重出肃鼎饕")

TOKEN_RE = re.compile(r"[MmLlHhVvQqTtCcSsZzAa]|[-+]?(?:\d*\.\d+|\d+)(?:[eE][-+]?\d+)?")


def load_strokes(yaml_path: str):
    singles = {}
    in_data = False
    with open(yaml_path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not in_data:
                if line == "...":
                    in_data = True
                continue
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            text = parts[0]
            if len(text) != 1:
                continue
            code = parts[1].strip()
            if not code or not (set(code) <= set("hspnz")):
                continue
            wt = int(parts[2]) if len(parts) >= 3 and parts[2].isdigit() else 0
            cp = ord(text)
            prev = singles.get(cp)
            if prev is None or wt > prev[1]:
                singles[cp] = (code, wt)
    return singles


def load_pinyin(db_path: str, valid_cps: set):
    py_map = {}
    con = sqlite3.connect(db_path)
    try:
        tables = [
            r[0]
            for r in con.execute(
                "SELECT name FROM sqlite_master WHERE type='table' AND name LIKE 'tbl_1_%'"
            ).fetchall()
        ]
        for t in tables:
            for key, val, wt in con.execute(f'SELECT "key", "value", "weight" FROM "{t}"'):
                if not val or len(val) != 1:
                    continue
                cp = ord(val)
                if cp not in valid_cps:
                    continue
                k = key.strip().lower()
                if not k:
                    continue
                try:
                    k.encode("ascii")
                except UnicodeEncodeError:
                    continue
                entry = py_map.setdefault(cp, {})
                w = int(wt) if wt is not None else 0
                if w > entry.get(k, -1):
                    entry[k] = w
    finally:
        con.close()

    result = {}
    for cp, readings in py_map.items():
        top = [k for k, _ in sorted(readings.items(), key=lambda kv: (-kv[1], kv[0]))[:2]]
        result[cp] = "/".join(top)
    return result


def build_mstk(singles: dict, py_map: dict) -> bytes:
    py_list = sorted(set(py_map.values()))
    if len(py_list) >= 0xFFFF:
        raise ValueError(f"Too many unique pinyin strings: {len(py_list)}")
    py_idx = {s: i for i, s in enumerate(py_list)}

    buf = bytearray(b"MSTK\x01")
    buf += struct.pack(">IH", len(singles), len(py_list))
    for s in py_list:
        b = s.encode("ascii")
        if len(b) > 255:
            raise ValueError(f"Pinyin entry too long: {s}")
        buf.append(len(b))
        buf += b

    prev_cp = 0
    for cp in sorted(singles.keys()):
        delta = cp - prev_cp
        prev_cp = cp
        while delta >= 0x80:
            buf.append((delta & 0x7F) | 0x80)
            delta >>= 7
        buf.append(delta)

        code, wt = singles[cp]
        if len(code) == 0 or len(code) > 63:
            raise ValueError(f"Unexpected stroke length {len(code)} for U+{cp:04X}")
        buf.append(len(code))
        for i in range(0, len(code), 3):
            v = STROKE_MAP[code[i]]
            if i + 1 < len(code):
                v += STROKE_MAP[code[i + 1]] * 5
            if i + 2 < len(code):
                v += STROKE_MAP[code[i + 2]] * 25
            buf.append(v)

        pstr = py_map.get(cp)
        buf += struct.pack(">H", py_idx[pstr] if pstr is not None else 0xFFFF)
        freq = max(0, min(255, round(wt * 255 / 100000)))
        buf.append(freq)

    return bytes(buf)


def verify_mstk(data: bytes, singles: dict, py_map: dict):
    assert data[:5] == b"MSTK\x01", "Bad MSTK header"
    pos = 5
    count, py_count = struct.unpack_from(">IH", data, pos)
    pos += 6
    assert count == len(singles), f"Count mismatch: {count} != {len(singles)}"
    py_table = []
    for _ in range(py_count):
        ln = data[pos]
        pos += 1
        py_table.append(data[pos : pos + ln].decode("ascii"))
        pos += ln

    prev = 0
    decoded = {}
    for _ in range(count):
        delta = 0
        shift = 0
        while True:
            b = data[pos]
            pos += 1
            delta |= (b & 0x7F) << shift
            if not (b & 0x80):
                break
            shift += 7
        cp = prev + delta
        prev = cp
        slen = data[pos]
        pos += 1
        nbytes = (slen + 2) // 3
        chars = []
        for bi in range(nbytes):
            v = data[pos + bi]
            chars.append(REV_STROKE[v % 5])
            if len(chars) < slen:
                chars.append(REV_STROKE[(v // 5) % 5])
            if len(chars) < slen:
                chars.append(REV_STROKE[(v // 25) % 5])
        pos += nbytes
        pidx = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        freq = data[pos]
        pos += 1
        pstr = py_table[pidx] if pidx != 0xFFFF else ""
        decoded[cp] = ("".join(chars), pstr, freq)

    assert pos == len(data), f"Trailing bytes: {pos} != {len(data)}"
    for cp, (code, wt) in singles.items():
        dc, dp, df = decoded[cp]
        assert dc == code, f"Stroke mismatch U+{cp:04X}: {dc} != {code}"
        assert dp == py_map.get(cp, ""), f"Pinyin mismatch U+{cp:04X}: {dp}"
        expected_f = max(0, min(255, round(wt * 255 / 100000)))
        assert df == expected_f, f"Freq mismatch U+{cp:04X}: {df} != {expected_f}"
    print(f"[OK] MSTK v1 round-trip verified ({count} chars, {py_count} pinyin combos, {len(data)} bytes)")


def write_stroke_data_java(mstk_bytes: bytes, out_path: str):
    gz = gzip.compress(mstk_bytes, compresslevel=9, mtime=0)
    b64 = base64.b64encode(gz).decode("ascii")
    chunks = [b64[i : i + MAX_JAVA_CHUNK] for i in range(0, len(b64), MAX_JAVA_CHUNK)]
    for idx, ch in enumerate(chunks):
        if len(ch) > MAX_JAVA_CHUNK:
            raise AssertionError(f"Chunk {idx} exceeds limit: {len(ch)}")

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as f:
        f.write("package app.moli.baidutoolbar;\n\n")
        f.write("// Auto-generated by tools/gen_stroke_table.py — DO NOT EDIT.\n")
        f.write("// Contains gzip-compressed MSTK v1 binary table encoded as Base64 chunks (<= 24000 chars each).\n")
        f.write(f"// Raw MSTK: {len(mstk_bytes)} bytes, Gzip: {len(gz)} bytes, Base64: {len(b64)} chars.\n")
        f.write("final class StrokeData {\n")
        f.write("    private StrokeData() {}\n\n")
        f.write("    static final String[] CHUNKS = {\n")
        for i, ch in enumerate(chunks):
            comma = "," if i < len(chunks) - 1 else ""
            f.write(f'        "{ch}"{comma}\n')
        f.write("    };\n")
        f.write("}\n")
    print(f"[OK] Wrote {out_path} ({len(chunks)} chunks, gzip={len(gz)} B, b64={len(b64)} B)")


def _i16(val: float) -> int:
    iv = int(round(val))
    if iv < -32768 or iv > 32767:
        raise ValueError(f"Coordinate out of int16 range: {val}")
    return iv


def parse_svg_path(d: str):
    """Parse SVG path into list of tuples:
      (0, x, y)                     -> M
      (1, x, y)                     -> L
      (2, cx, cy, x, y)             -> Q
      (3, c1x, c1y, c2x, c2y, x, y) -> C
      (4,)                          -> Z
    """
    tokens = TOKEN_RE.findall(d)
    ops = []
    i = 0
    n = len(tokens)
    cmd = None
    cx = cy = 0.0
    sx = sy = 0.0
    last_ctrl_x = last_ctrl_y = None
    last_cmd = None

    def is_cmd(tok: str) -> bool:
        return len(tok) == 1 and tok.isalpha()

    def next_f() -> float:
        nonlocal i
        if i >= n or is_cmd(tokens[i]):
            raise ValueError(f"Expected float at token {i} in path: {d[:80]}")
        v = float(tokens[i])
        i += 1
        return v

    while i < n:
        if is_cmd(tokens[i]):
            cmd = tokens[i]
            i += 1
        elif cmd is None:
            raise ValueError(f"Path does not start with command: {d[:80]}")

        if cmd in ("M", "m"):
            x = next_f()
            y = next_f()
            if cmd == "m":
                x += cx
                y += cy
            cx, cy = x, y
            sx, sy = x, y
            ops.append((0, _i16(cx), _i16(cy)))
            last_cmd = cmd
            last_ctrl_x = last_ctrl_y = None
            cmd = "L" if cmd == "M" else "l"
        elif cmd in ("L", "l"):
            x = next_f()
            y = next_f()
            if cmd == "l":
                x += cx
                y += cy
            cx, cy = x, y
            ops.append((1, _i16(cx), _i16(cy)))
            last_cmd = cmd
            last_ctrl_x = last_ctrl_y = None
        elif cmd in ("H", "h"):
            x = next_f()
            if cmd == "h":
                x += cx
            cx = x
            ops.append((1, _i16(cx), _i16(cy)))
            last_cmd = cmd
            last_ctrl_x = last_ctrl_y = None
        elif cmd in ("V", "v"):
            y = next_f()
            if cmd == "v":
                y += cy
            cy = y
            ops.append((1, _i16(cx), _i16(cy)))
            last_cmd = cmd
            last_ctrl_x = last_ctrl_y = None
        elif cmd in ("Q", "q"):
            qx, qy = next_f(), next_f()
            x, y = next_f(), next_f()
            if cmd == "q":
                qx += cx
                qy += cy
                x += cx
                y += cy
            ops.append((2, _i16(qx), _i16(qy), _i16(x), _i16(y)))
            last_ctrl_x, last_ctrl_y = qx, qy
            cx, cy = x, y
            last_cmd = cmd
        elif cmd in ("T", "t"):
            x, y = next_f(), next_f()
            if cmd == "t":
                x += cx
                y += cy
            if last_cmd in ("Q", "q", "T", "t") and last_ctrl_x is not None:
                qx = 2.0 * cx - last_ctrl_x
                qy = 2.0 * cy - last_ctrl_y
            else:
                qx, qy = cx, cy
            ops.append((2, _i16(qx), _i16(qy), _i16(x), _i16(y)))
            last_ctrl_x, last_ctrl_y = qx, qy
            cx, cy = x, y
            last_cmd = cmd
        elif cmd in ("C", "c"):
            c1x, c1y = next_f(), next_f()
            c2x, c2y = next_f(), next_f()
            x, y = next_f(), next_f()
            if cmd == "c":
                c1x += cx
                c1y += cy
                c2x += cx
                c2y += cy
                x += cx
                y += cy
            ops.append((3, _i16(c1x), _i16(c1y), _i16(c2x), _i16(c2y), _i16(x), _i16(y)))
            last_ctrl_x, last_ctrl_y = c2x, c2y
            cx, cy = x, y
            last_cmd = cmd
        elif cmd in ("S", "s"):
            c2x, c2y = next_f(), next_f()
            x, y = next_f(), next_f()
            if cmd == "s":
                c2x += cx
                c2y += cy
                x += cx
                y += cy
            if last_cmd in ("C", "c", "S", "s") and last_ctrl_x is not None:
                c1x = 2.0 * cx - last_ctrl_x
                c1y = 2.0 * cy - last_ctrl_y
            else:
                c1x, c1y = cx, cy
            ops.append((3, _i16(c1x), _i16(c1y), _i16(c2x), _i16(c2y), _i16(x), _i16(y)))
            last_ctrl_x, last_ctrl_y = c2x, c2y
            cx, cy = x, y
            last_cmd = cmd
        elif cmd in ("Z", "z"):
            ops.append((4,))
            cx, cy = sx, sy
            last_cmd = cmd
            last_ctrl_x = last_ctrl_y = None
            cmd = None
        else:
            raise ValueError(f"Unsupported SVG path command '{cmd}' in path: {d[:80]}")

    return ops


def downsample_median(pts):
    if len(pts) <= 255:
        return pts
    step = (len(pts) - 1) / 254.0
    out = [pts[int(round(k * step))] for k in range(254)]
    out.append(pts[-1])
    return out


def encode_glyph_entry(strokes_svg, medians):
    buf = bytearray()
    buf.append(len(strokes_svg))
    for d, med in zip(strokes_svg, medians):
        ops = parse_svg_path(d)
        if len(ops) > 65535:
            raise ValueError(f"Too many SVG ops: {len(ops)}")
        buf += struct.pack(">H", len(ops))
        for op in ops:
            code = op[0]
            buf.append(code)
            if code in (0, 1):
                buf += struct.pack(">hh", op[1], op[2])
            elif code == 2:
                buf += struct.pack(">hhhh", op[1], op[2], op[3], op[4])
            elif code == 3:
                buf += struct.pack(">hhhhhh", op[1], op[2], op[3], op[4], op[5], op[6])
        med2 = downsample_median(med)
        buf.append(len(med2))
        for pt in med2:
            buf += struct.pack(">hh", _i16(pt[0]), _i16(pt[1]))
    return bytes(buf)


def build_mhzg(graphics_path: str, singles: dict, out_path: str):
    total_lines = 0
    matched = {}
    mismatched_count = 0
    bad_medians = 0

    with open(graphics_path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            total_lines += 1
            obj = json.loads(line)
            ch = obj.get("character", "")
            if len(ch) != 1:
                continue
            cp = ord(ch)
            if cp not in singles:
                continue
            strokes = obj.get("strokes") or []
            medians = obj.get("medians") or []
            dict_code = singles[cp][0]
            if len(strokes) != len(dict_code):
                mismatched_count += 1
                continue
            if len(medians) != len(strokes) or len(strokes) == 0 or len(strokes) > 255:
                bad_medians += 1
                continue
            matched[cp] = encode_glyph_entry(strokes, medians)

    if total_lines < 8000:
        raise ValueError(f"graphics.txt looks incomplete: only {total_lines} JSONL lines")

    sorted_cps = sorted(matched.keys())
    char_count = len(sorted_cps)
    block_count = (char_count + BLOCK_SIZE - 1) // BLOCK_SIZE
    missing_count = len(singles) - char_count - mismatched_count - bad_medians

    compressed_blocks = []
    for b in range(block_count):
        start = b * BLOCK_SIZE
        end = min(char_count, start + BLOCK_SIZE)
        m = end - start
        offsets = []
        payload = bytearray()
        for cp in sorted_cps[start:end]:
            offsets.append(len(payload))
            payload += matched[cp]
        raw_block = struct.pack(f">{m}I", *offsets) + bytes(payload)
        comp = zlib.compress(raw_block, level=9)
        compressed_blocks.append((comp, len(raw_block)))

    header_len = 4 + 1 + 4 + 2 + 1
    cp_table_len = char_count * 4
    blk_table_len = block_count * 12
    data_start = header_len + cp_table_len + blk_table_len

    out = bytearray()
    out += b"MHZG\x01"
    out += struct.pack(">IHB", char_count, block_count, BLOCK_SIZE)
    out += struct.pack(f">{char_count}I", *sorted_cps)

    cur_off = data_start
    for comp, raw_len in compressed_blocks:
        out += struct.pack(">III", cur_off, len(comp), raw_len)
        cur_off += len(comp)
    for comp, _ in compressed_blocks:
        out += comp

    if len(out) > MAX_MHZG_BYTES:
        raise ValueError(f"MHZG output too large: {len(out)} bytes (> {MAX_MHZG_BYTES})")

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(out)

    print(
        f"[OK] Wrote {out_path}: {len(out)} bytes ({len(out)/1024/1024:.2f} MB) | "
        f"source={total_lines}, matched={char_count}/{len(singles)}, "
        f"count_mismatch={mismatched_count}, bad_medians={bad_medians}, missing={missing_count}, "
        f"blocks={block_count}"
    )

    spot_ok = [c for c in SPOT_CHECK_CHARS if ord(c) in matched]
    spot_miss = [c for c in SPOT_CHECK_CHARS if ord(c) not in matched]
    print(f"     Spot-check matched ({len(spot_ok)}/{len(SPOT_CHECK_CHARS)}): {''.join(spot_ok)}")
    if spot_miss:
        print(f"     Spot-check fallback: {''.join(spot_miss)}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--stroke-yaml", default=DEFAULT_STROKE_YAML)
    ap.add_argument("--pinyin-db", default=DEFAULT_PINYIN_DB)
    ap.add_argument("--graphics", default=None, help="Optional path to Make Me a Hanzi graphics.txt")
    ap.add_argument("--out-bin", required=True, help="Output path for stroke_order.bin")
    ap.add_argument("--out-java", required=True, help="Output path for StrokeData.java")
    ap.add_argument("--out-mhzg", default=None, help="Output path for hanzi_graphics.mhzg")
    args = ap.parse_args()

    singles = load_strokes(args.stroke_yaml)
    py_map = load_pinyin(args.pinyin_db, set(singles.keys()))
    bmp = sum(1 for cp in singles if cp <= 0xFFFF)
    non_bmp = len(singles) - bmp
    print(f"Loaded {len(singles)} single chars (BMP={bmp}, non-BMP={non_bmp}), pinyin={len(py_map)}")

    mstk = build_mstk(singles, py_map)
    verify_mstk(mstk, singles, py_map)

    os.makedirs(os.path.dirname(args.out_bin), exist_ok=True)
    with open(args.out_bin, "wb") as f:
        f.write(mstk)
    print(f"[OK] Wrote {args.out_bin} ({len(mstk)} bytes)")

    write_stroke_data_java(mstk, args.out_java)

    for ch in SPOT_CHECK_CHARS:
        cp = ord(ch)
        if cp in singles:
            print(f"  {ch} (U+{cp:04X}): strokes={singles[cp][0]} ({len(singles[cp][0])}) py={py_map.get(cp, '-')}")

    if args.graphics and args.out_mhzg:
        build_mhzg(args.graphics, singles, args.out_mhzg)


if __name__ == "__main__":
    sys.exit(main())
