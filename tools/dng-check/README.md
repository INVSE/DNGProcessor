# dng-check

Dev-only TIFF/DNG conformance checker. Haskell, no dependencies outside GHC's
boot libraries. **Not shipped in the APK**: the app stays offline and unchanged.

The app parser has no container-level automated tests. This tool is the spec oracle: it walks a
DNG the way a strict TIFF/DNG reader must, and reports structural defects and
metadata combinations the current pipeline cannot handle (see `notes/audit/`).

It does not decode pixels. It checks the container: header, IFD graph, value
ranges, required DNG tags, CFA/black-level rules, strip/tile layout, opcode
lists, and app-specific limitations.

## Build

Recommended (no host GHC required):

```bash
docker run --rm --user "$(id -u):$(id -g)" -e HOME=/tmp \
  -v "$PWD":/src -w /src haskell:9.4.7-slim \
  ghc -O2 -optl-s -outputdir /tmp/build -o dng-check dng-check.hs
```

Local GHC 9.4+ works too (`ghc -O2 -o dng-check dng-check.hs`). The bindist
installer needs a C compiler; a plain `ghc` package from the distro is enough.

`make build`, `make test`, `make clean` wrap the same commands.
`make clean` also removes the generated fixtures. The binary is ignored by git;
the build keeps `.o`/`.hi` inside the container and strips the executable
(about 10 MB instead of 20 MB with debug info).

CI builds the checker with GHC 9.4.7 and runs the fixture suite in the
`dng-check` job of `.github/workflows/android.yml`.

## Usage

```bash
./dng-check photo.dng                 # human report
./dng-check --json photo.dng          # one JSON object, for CI / diffing
./dng-check --summary photo.dng       # canonical tag dump, diffable
./dng-check --strict photos/*.dng     # warnings become exit 1
```

Exit codes: `0` clean, `1` warnings under `--strict`, `2` structural errors or
unreadable file.

`--summary` is the hook for comparing against the app parser: dump tags here,
dump the same from `DngParser`, diff. Same tag order, same hex casing.

## What it checks

Container / structure:

- `HEADER-*`, `BIGTIFF`, `IFD-*`, `TAG-*`: byte order, magic, IFD offsets,
  entry counts, TIFF type sizes, value offsets, alignment, truncation, loops.
- `STRIP-*`, `COMPRESSION-*`: strip/tile offset and byte-count arrays, ranges,
  zero counts, unknown compression codes.
- `SIZE-MISMATCH`: uncompressed CFA/LinearRaw strip bytes vs expected size.
- `DNG-*`, `MODEL-*`, `CM-MISSING`, `WB-MISSING`, `ILLUM-MISSING`: DNG version,
  `UniqueCameraModel`, color matrices, white balance, illuminants.
- `CFA-*`: CFA repeat/pattern tags, `SamplesPerPixel`.
- `BLACKLEVEL-COUNT`, `LEVELS`: `BlackLevel` array count vs spec rules and
  `SamplesPerPixel` / `BlackLevelRepeatDim`; black vs white level.
- `ACTIVE-AREA`, `CROP-*`: active area and default crop inside the image.
- `OPCODE-*`: opcode list structure (`OpcodeList1/2/3`, always big-endian
  regardless of the TIFF byte order), known opcode ids.

App limitations, mapped to `notes/audit/` and the parser:

- `APP-PACKED12`: packed 12-bit samples (unsupported).
- `APP-TILED`: tiled raw with compression other than lossless JPEG
  (unsupported; LJPEG tiles are decoded and reported as `APP-LJPEG` info).
- `APP-DEFLATE`: Deflate-compressed raw (verify parser support).
- `APP-LOSSY-JPEG`: lossy JPEG raw 34892 (pipeline expects lossless).
- `APP-ROWINTERLEAVE`, `APP-SUBTILE`: interleave factors (unsupported).
- `APP-LJPEG`: info only, lossless JPEG is handled by `LosslessJpeg`.

## Tests

```bash
./test/run-tests.sh
```

`test/gen_fixtures.py` writes synthetic files (valid LE/BE DNG, a big-endian
opcode list, truncation, bad offset, IFD loop, packed 12-bit, tiled, tiled
lossless JPEG, short `BlackLevel`, bad compression, missing metadata, future
DNG version). The runner asserts exit codes and issue codes, plus `--strict`
and `--summary` behavior. 16 checks, no third-party Python packages.

Also validated against a real 10.5 MB Leica M8 DNG (`f-spot/raw-samples`):
3 IFDs, 82 entries, clean report.

## Limits

- Classic TIFF only; BigTIFF is reported as unsupported.
- Metadata/structure only; no pixel decoding, no color math validation.
- No direct comparison with the Java parser yet; `--summary` is the intended
  seam.
- Bounds-checked reads; IFD entry count is capped at 4096, value size at 1e9
  bytes. No network access.
