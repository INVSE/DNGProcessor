#!/usr/bin/env python3
"""Measure a linear-light RGB image (PPM P6, 16-bit) and print JSON.

The caller is responsible for converting JPEG/TIFF into a linear PPM with
ImageMagick, so every number here is in the same scene-linear domain.
"""

import hashlib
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
    # Exactly one whitespace byte terminates the maxval token; pixel data may
    # itself start with a byte that looks like whitespace.
    if data[i:i + 2] == b"\r\n":
        i += 2
    elif data[i:i + 1].isspace():
        i += 1
    width, height, maxval = tokens
    if maxval != 65535:
        raise ValueError("expected 16-bit PPM, got maxval " + str(maxval))
    pixels = np.frombuffer(data, dtype=">u2", count=width * height * 3, offset=i)
    if pixels.size != width * height * 3:
        raise ValueError("truncated PPM")
    return pixels.reshape(height, width, 3).astype(np.float32) / 65535.0


def main():
    if len(sys.argv) < 2:
        raise SystemExit("usage: metrics.py image.ppm")
    path = sys.argv[1]
    img = read_ppm(path)
    h, w, _ = img.shape
    r, g, b = img[..., 0], img[..., 1], img[..., 2]
    luma = 0.2126 * r + 0.7152 * g + 0.0722 * b

    flat_luma = luma.ravel()
    shadow_cut = np.percentile(flat_luma, 5)
    shadow = luma <= shadow_cut
    mid = (luma >= 0.10) & (luma <= 0.60)

    def mean(x):
        return float(np.mean(x))

    def std(x):
        return float(np.std(x))

    chroma_rg = r - g
    chroma_bg = b - g

    result = {
        "file": path,
        "width": int(w),
        "height": int(h),
        "sha256": hashlib.sha256(open(path, "rb").read()).hexdigest()[:16],
        "mean_r": mean(r),
        "mean_g": mean(g),
        "mean_b": mean(b),
        "mean_luma": mean(luma),
        "std_luma": std(luma),
        "clip_any_pct": float(np.mean(np.max(img, axis=2) >= 0.999) * 100.0),
        "clip_white_pct": float(np.mean(luma >= 0.999) * 100.0),
        "black_pct": float(np.mean(luma <= 0.002) * 100.0),
        "shadow_chroma_rg_sigma": std(chroma_rg[shadow]),
        "shadow_chroma_bg_sigma": std(chroma_bg[shadow]),
        "shadow_luma_sigma": std(luma[shadow]),
        "mid_neutral_rg": mean(r[mid] / np.maximum(g[mid], 1e-6)),
        "mid_neutral_bg": mean(b[mid] / np.maximum(g[mid], 1e-6)),
    }
    json.dump(result, sys.stdout, indent=2)
    sys.stdout.write("\n")


if __name__ == "__main__":
    main()
