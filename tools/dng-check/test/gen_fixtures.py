#!/usr/bin/env python3
"""Generate synthetic TIFF/DNG fixtures for dng-check.

Each fixture is a minimal file that exercises one structural rule.
No third-party dependencies.
"""
import os
import struct

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "fixtures")

def packers(endian="<"):
    return (
        lambda v: struct.pack(endian + "H", v),
        lambda v: struct.pack(endian + "I", v),
        lambda a, b: struct.pack(endian + "II", a, b),
        lambda a, b: struct.pack(endian + "ii", a, b),
    )


def E(tag, typ, cnt, val):
    return {"tag": tag, "typ": typ, "cnt": cnt, "val": val}


def make(entries, raw=b"", strip_tag=0x0111, strip_cnt_tag=0x0117, strip_off=None,
         endian="<"):
    """Build a classic TIFF with IFD0 at offset 8.

    Two-pass: entry layout is fixed because strip offset is always LONG[1].
    """
    entries = sorted(entries, key=lambda e: e["tag"])
    n = len(entries)

    def build(off_value):
        ifd_size = 2 + n * 12 + 4
        extra_off = 8 + ifd_size
        extra = bytearray()
        body = bytearray(struct.pack(endian + "H", n))
        for e in entries:
            val = e["val"]
            if e["tag"] == strip_tag:
                val = struct.pack(endian + "I", off_value)
            body += struct.pack(endian + "HHI", e["tag"], e["typ"], e["cnt"])
            if len(val) <= 4:
                body += val + b"\0" * (4 - len(val))
            else:
                if (extra_off + len(extra)) % 2:
                    extra += b"\0"
                body += struct.pack(endian + "I", extra_off + len(extra))
                extra += val
        body += struct.pack(endian + "I", 0)
        magic = b"II" if endian == "<" else b"MM"
        return magic + struct.pack(endian + "HI", 42, 8) + bytes(body) + bytes(extra)

    if strip_off is None:
        probe = build(0)
        data_off = len(probe)
        blob = build(data_off)
        assert len(blob) == data_off
    else:
        blob = build(strip_off)
        data_off = len(blob)
    return blob + raw


def base_entries(raw_len=128, bits=16, comp=1, photo=32803,
                 model=b"TestCam\0", version=b"\x01\x04\x00\x00",
                 black=b"\0\0\0\0" * 2, black_count=4,
                 cm=True, wb=True, strip_tag=0x0111, strip_cnt_tag=0x0117,
                 endian="<"):
    U16, U32, RAT, SRAT = packers(endian)
    es = [
        E(0x0100, 4, 1, U32(8)),          # ImageWidth
        E(0x0101, 4, 1, U32(8)),          # ImageLength
        E(0x0102, 3, 1, U16(bits)),       # BitsPerSample
        E(0x0103, 3, 1, U16(comp)),       # Compression
        E(0x0106, 3, 1, U16(photo)),      # PhotometricInterpretation
        E(strip_tag, 4, 1, U32(0)),       # placeholder; fixed by make()
        E(0x0115, 3, 1, U16(1)),          # SamplesPerPixel
        E(0x0116, 4, 1, U32(8)),          # RowsPerStrip
        E(strip_cnt_tag, 4, 1, U32(raw_len)),
        E(0x011C, 3, 1, U16(1)),          # PlanarConfiguration
        E(0x0131, 2, len(b"fixture\0"), b"fixture\0"),
        E(0x828D, 3, 2, U16(2) + U16(2)),  # CFARepeatPatternDim
        E(0x828E, 1, 4, bytes([0, 1, 1, 2])),  # CFAPattern
        E(0xC612, 1, 4, version),         # DNGVersion
        E(0xC619, 3, 2, U16(2) + U16(2)), # BlackLevelRepeatDim
        E(0xC61A, 3, black_count, black), # BlackLevel
        E(0xC61D, 4, 1, U32(65535)),      # WhiteLevel
        E(0xC61F, 3, 2, U16(0) + U16(0)), # DefaultCropOrigin
        E(0xC620, 3, 2, U16(8) + U16(8)), # DefaultCropSize
        E(0xC65A, 3, 1, U16(21)),         # CalibrationIlluminant1
    ]
    if cm:
        es.append(E(0xC621, 10, 9, b"".join(SRAT(10000, 1) for _ in range(9))))
    if wb:
        es.append(E(0xC628, 5, 3, b"".join(RAT(1, 1) for _ in range(3))))
    if model is not None:
        es.append(E(0xC614, 2, len(model), model))  # UniqueCameraModel
    return es


def write(name, blob):
    with open(os.path.join(OUT, name), "wb") as f:
        f.write(blob)


def main():
    os.makedirs(OUT, exist_ok=True)
    raw16 = b"\0" * 128

    ok = make(base_entries(), raw16)
    write("ok.dng", ok)

    # OpcodeList2 with one opcode. DNG opcode lists are big-endian even in a
    # little-endian file; reading them in file order gives count 0x04000000.
    opcode = (struct.pack(">I", 1)
              + struct.pack(">IIII", 3, 0x01030000, 0, 0))
    write("opcodes.dng", make(base_entries() + [E(0xC741, 7, len(opcode), opcode)], raw16))

    # Same structure, big-endian.
    write("ok_be.dng", make(base_entries(endian=">"), raw16, endian=">"))

    # Truncated before the end of the IFD.
    write("truncated.dng", ok[: len(ok) // 2])

    # Strip offset far outside the file.
    write("bad_offset.dng", make(base_entries(), raw16, strip_off=10_000_000))

    # Next-IFD pointer loops to IFD0 (offset 8).
    loop = make(base_entries(), raw16)
    loop = bytearray(loop)
    # IFD0 starts at 8; next pointer sits after 2 + 21*12; find it robustly.
    n = struct.unpack_from("<H", loop, 8)[0]
    struct.pack_into("<I", loop, 8 + 2 + n * 12, 8)
    write("ifd_loop.dng", bytes(loop))

    # Packed 12-bit raw, uncompressed.
    write("packed12.dng", make(base_entries(raw_len=96, bits=12), b"\0" * 96))

    # Tiled raw.
    tiles = base_entries(strip_tag=0x0144, strip_cnt_tag=0x0145)
    write("tiled.dng", make(tiles, raw16))

    # Tiled lossless JPEG: the app's LosslessJpeg decoder handles tiles too.
    tiles_ljpeg = base_entries(comp=7, strip_tag=0x0144, strip_cnt_tag=0x0145)
    write("tiled_ljpeg.dng", make(tiles_ljpeg, raw16))

    # BlackLevel array with an invalid count (2, while spp=1 and repeat=2x2).
    write("blacklevel_short.dng", make(base_entries(black=b"\0\0" * 2, black_count=2), raw16))

    # Old JPEG compression (6) on raw data.
    write("bad_compression.dng", make(base_entries(comp=6), raw16))

    # Missing camera model and color matrix.
    write("missing_meta.dng", make(base_entries(model=None, cm=False, wb=False), raw16))

    # DNGVersion 2.0 (unknown major).
    write("future_version.dng", make(base_entries(version=b"\x02\x00\x00\x00"), raw16))

    print("fixtures written to", OUT)


if __name__ == "__main__":
    main()
