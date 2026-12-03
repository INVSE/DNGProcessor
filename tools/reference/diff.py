#!/usr/bin/env python3
"""Compare two linear-light PPM images: PSNR, max error and CIEDE2000."""

import json
import sys

import numpy as np


def read_ppm(path):
    with open(path, "rb") as handle:
        data = handle.read()
    if not data.startswith(b"P6"):
        raise ValueError("not a P6 PPM: " + path)
    tokens = []
    i = 2
    while len(tokens) < 3:
        while i < len(data) and data[i:i + 1].isspace():
            i += 1
        if data[i:i + 1] == b"#":
            while i < len(data) and data[i:i + 1] != b"\n":
                i += 1
            continue
        start = i
        while i < len(data) and not data[i:i + 1].isspace():
            i += 1
        tokens.append(int(data[start:i]))
    if data[i:i + 2] == b"\r\n":
        i += 2
    elif data[i:i + 1].isspace():
        i += 1
    width, height, maxval = tokens
    pixels = np.frombuffer(data, dtype=">u2", count=width * height * 3, offset=i)
    return pixels.reshape(height, width, 3).astype(np.float32) / 65535.0


def to_lab(rgb):
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    x = 0.4124564 * r + 0.3575761 * g + 0.1804375 * b
    y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b
    z = 0.0193339 * r + 0.1191920 * g + 0.9503041 * b
    x /= 0.95047
    z /= 1.08883

    def f(t):
        return np.where(t > 0.008856, np.cbrt(t), 7.787 * t + 16.0 / 116.0)

    fx, fy, fz = f(x), f(y), f(z)
    return np.stack([116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz)], axis=-1)


def delta_e_2000(lab1, lab2):
    L1, a1, b1 = lab1[..., 0], lab1[..., 1], lab1[..., 2]
    L2, a2, b2 = lab2[..., 0], lab2[..., 1], lab2[..., 2]
    C1 = np.hypot(a1, b1)
    C2 = np.hypot(a2, b2)
    Cbar = (C1 + C2) / 2.0
    G = 0.5 * (1.0 - np.sqrt(Cbar ** 7 / (Cbar ** 7 + 25.0 ** 7)))
    a1p = (1.0 + G) * a1
    a2p = (1.0 + G) * a2
    C1p = np.hypot(a1p, b1)
    C2p = np.hypot(a2p, b2)
    h1p = np.degrees(np.arctan2(b1, a1p)) % 360.0
    h2p = np.degrees(np.arctan2(b2, a2p)) % 360.0

    dLp = L2 - L1
    dCp = C2p - C1p
    dhp = h2p - h1p
    dhp = np.where(dhp > 180.0, dhp - 360.0, dhp)
    dhp = np.where(dhp < -180.0, dhp + 360.0, dhp)
    dHp = 2.0 * np.sqrt(C1p * C2p) * np.sin(np.radians(dhp) / 2.0)

    Lbar = (L1 + L2) / 2.0
    Cbarp = (C1p + C2p) / 2.0
    hsum = h1p + h2p
    hbarp = hsum / 2.0
    hbarp = np.where(np.abs(h1p - h2p) > 180.0, np.where(hsum < 360.0, hbarp + 180.0, hbarp - 180.0), hbarp)
    hbarp = hbarp % 360.0

    T = (1.0
         - 0.17 * np.cos(np.radians(hbarp - 30.0))
         + 0.24 * np.cos(np.radians(2.0 * hbarp))
         + 0.32 * np.cos(np.radians(3.0 * hbarp + 6.0))
         - 0.20 * np.cos(np.radians(4.0 * hbarp - 63.0)))
    dTheta = 30.0 * np.exp(-(((hbarp - 275.0) / 25.0) ** 2))
    Rc = 2.0 * np.sqrt(Cbarp ** 7 / (Cbarp ** 7 + 25.0 ** 7))
    Sl = 1.0 + 0.015 * (Lbar - 50.0) ** 2 / np.sqrt(20.0 + (Lbar - 50.0) ** 2)
    Sc = 1.0 + 0.045 * Cbarp
    Sh = 1.0 + 0.015 * Cbarp * T
    Rt = -np.sin(np.radians(2.0 * dTheta)) * Rc

    return np.sqrt((dLp / Sl) ** 2 + (dCp / Sc) ** 2 + (dHp / Sh) ** 2
                   + Rt * (dCp / Sc) * (dHp / Sh))


def main():
    if len(sys.argv) != 3:
        raise SystemExit("usage: diff.py a.ppm b.ppm")
    a = read_ppm(sys.argv[1])
    b = read_ppm(sys.argv[2])
    if a.shape != b.shape:
        raise SystemExit("size mismatch: %s vs %s" % (a.shape, b.shape))

    diff = np.abs(a - b)
    mse = float(np.mean((a - b) ** 2))
    psnr = 99.0 if mse == 0 else float(10.0 * np.log10(1.0 / mse))
    de = delta_e_2000(to_lab(a), to_lab(b))

    result = {
        "psnr": psnr,
        "max_abs": float(diff.max()),
        "mean_abs": float(diff.mean()),
        "mean_de2000": float(de.mean()),
        "p95_de2000": float(np.percentile(de, 95)),
        "max_de2000": float(de.max()),
        "pct_de_gt2": float(np.mean(de > 2.0) * 100.0),
    }
    json.dump(result, sys.stdout, indent=2)
    sys.stdout.write("\n")


if __name__ == "__main__":
    main()
