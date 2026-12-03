#!/usr/bin/env python3
"""Replace the raw strips of an uncompressed 16-bit DNG with a Siemens star.

The metadata (CFA, black/white level, matrices) is left untouched, so the app
and LibRaw process the same container. Used only by the reference harness.
"""

import math
import struct
import sys

TYPE_SIZE = {1: 1, 2: 1, 3: 2, 4: 4, 5: 8, 7: 1, 10: 8, 12: 8}


def read_values(data, endian, typ, count, offset):
    fmt = {1: "B", 3: "H", 4: "I", 7: "B", 12: "d"}.get(typ)
    if fmt is None:
        return None
    return list(struct.unpack_from(endian + str(count) + fmt, data, offset))


def parse_ifd(data, endian, offset):
    count = struct.unpack_from(endian + "H", data, offset)[0]
    entries = {}
    for i in range(count):
        e = offset + 2 + i * 12
        tag, typ, n = struct.unpack_from(endian + "HHI", data, e)
        size = TYPE_SIZE.get(typ, 1) * n
        value_offset = e + 8 if size <= 4 else struct.unpack_from(endian + "I", data, e + 8)[0]
        entries[tag] = (typ, n, value_offset)
    next_ifd = struct.unpack_from(endian + "I", data, offset + 2 + count * 12)[0]
    return entries, next_ifd


def collect_ifds(data, endian):
    first = struct.unpack_from(endian + "I", data, 4)[0]
    result = []
    todo = [first]
    seen = set()
    while todo:
        off = todo.pop()
        if off == 0 or off in seen:
            continue
        seen.add(off)
        entries, nxt = parse_ifd(data, endian, off)
        result.append(entries)
        todo.append(nxt)
        if 330 in entries:
            typ, n, voff = entries[330]
            todo.extend(read_values(data, endian, typ, n, voff))
    return result


def value(entries, endian, tag, data, default=None):
    if tag not in entries:
        return default
    typ, n, off = entries[tag]
    vals = read_values(data, endian, typ, n, off)
    return vals[0] if n == 1 else vals


def rationals(entries, endian, tag, data):
    if tag not in entries:
        return None
    typ, n, off = entries[tag]
    out = []
    for i in range(n):
        num, den = struct.unpack_from(endian + "II", data, off + i * 8)
        out.append(num / den if den else 0.0)
    return out


def main():
    if len(sys.argv) != 3:
        raise SystemExit("usage: make_star_dng.py source.dng output.dng")
    src, dst = sys.argv[1], sys.argv[2]
    data = bytearray(open(src, "rb").read())
    endian = "<" if data[:2] == b"II" else ">"
    if data[:2] not in (b"II", b"MM"):
        raise SystemExit("not a TIFF file")

    raw = None
    for entries in collect_ifds(data, endian):
        width = value(entries, endian, 256, data)
        photometric = value(entries, endian, 262, data)
        if photometric == 32803 and width and width > 1000:
            raw = entries
            break
    if raw is None:
        raise SystemExit("no CFA IFD found")

    width = value(raw, endian, 256, data)
    height = value(raw, endian, 257, data)
    bits = value(raw, endian, 258, data)
    compression = value(raw, endian, 259, data)
    spp = value(raw, endian, 277, data, 1)
    rows_per_strip = value(raw, endian, 278, data) or height
    offsets = value(raw, endian, 273, data)
    counts = value(raw, endian, 279, data)
    if not isinstance(offsets, list):
        offsets = [offsets]
    if not isinstance(counts, list):
        counts = [counts]
    if compression != 1 or bits != 16 or spp != 1:
        raise SystemExit("need uncompressed 16-bit single-sample CFA data")

    print("image %dx%d, rows/strip %d, strips %d" % (width, height, rows_per_strip, len(offsets)))

    black = 512
    white = min(15000, (1 << bits) - 1)
    cx = (width - 1) / 2.0
    cy = (height - 1) / 2.0
    spokes = 72

    neutral = rationals(raw, endian, 50728, data)
    cfa = value(raw, endian, 33422, data)
    black_levels = value(raw, endian, 50714, data, 0)
    if not isinstance(black_levels, list):
        black_levels = [black_levels] * 4
    if any(v is None for v in black_levels):
        black_levels = [0, 0, 0, 0]
    if neutral is None or len(neutral) != 3 or not cfa or len(cfa) != 4:
        raise SystemExit("need AsShotNeutral and CFAPattern for a neutral test target")
    green = neutral[1]
    # Neutral sensor signal: R,G,B proportional to AsShotNeutral, so white
    # balance maps all three channels to the same value.
    channel_level = [neutral[0] / green, 1.0, neutral[2] / green]
    max_level = max(channel_level)
    level_white = int(min(white, 16000) / max_level)

    for y in range(height):
        strip = y // rows_per_strip
        row_in_strip = y % rows_per_strip
        pos = offsets[strip] + row_in_strip * width * 2
        if pos + width * 2 > len(data):
            raise SystemExit("strip outside file at row %d" % y)
        row = bytearray(width * 2)
        dy = y - cy
        for x in range(width):
            dx = x - cx
            angle = math.atan2(dy, dx)
            idx = ((y & 1) << 1) | (x & 1)
            color = cfa[idx]
            base = black_levels[idx] if idx < len(black_levels) else black
            high = 0 if math.sin(spokes * angle) >= 0 else level_white
            v = int(base + high * channel_level[color])
            v = max(0, min(65535, v))
            struct.pack_into("<H", row, x * 2, v)
        data[pos:pos + len(row)] = row

    open(dst, "wb").write(data)
    print("wrote", dst)


if __name__ == "__main__":
    main()
