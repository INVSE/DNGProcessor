#!/bin/bash
set -euo pipefail

if [ "$#" -ne 2 ]; then
    echo "usage: render.sh input.dng output-dir" >&2
    exit 2
fi

input=$1
out=$2
mkdir -p "$out"

base=$(basename "$input")
base=${base%.*}

# Linear 16-bit scene data: camera white balance, AHD demosaic, unclipped highlights.
dcraw_emu -T -4 -w -q 3 -H 1 -Z "$out/$base.linear.tiff" "$input" >/dev/null

# Display reference: sRGB, gamma 2.2, 16-bit TIFF.
dcraw_emu -T -6 -w -q 3 -o 1 -g 2.222 4.5 -Z "$out/$base.srgb.tiff" "$input" >/dev/null

raw-identify -v "$input" > "$out/$base.ident.txt"
echo "$base"
