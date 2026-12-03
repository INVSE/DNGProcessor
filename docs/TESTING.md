# Testing

Three layers are used: JVM unit tests for pure parsing/output code, a standalone TIFF/DNG container
checker, and a manual device smoke test for the OpenGL pipeline. CI builds the APK, runs the JVM unit
tests, and builds and tests `dng-check` on every push to `dev` and every pull request.

## JVM unit tests

```bash
./gradlew testDebugUnitTest
```

Covered:

- `util/OutputNameTest` — `.dng`/`.jpg` extension rules, the `_DNGP` suffix, null/empty names, path
  separators from provider names, non-ASCII names, and preserving an existing JPEG name.
- `util/AtomicFileTest` — temporary-file write, replacement of an existing target, missing directory,
  writer failure, rename collision, and preservation of the previous output.
- `parser/TIFFTagTest` — byte/undef and unsigned integer arrays, double arrays, string rendering,
  numeric-list truncation, and missing-tag exceptions.
- `parser/CFAPatternTest` — all four Bayer layouts plus unknown, wrong-length, and null patterns.
- `parser/ByteReaderTest` — little- and big-endian buffer wrapping without copying.
- `parser/UncompressedReaderTest` — 8/16-bit rows, strip coverage, short strips, and the
  `LinearizationTable` path.
- `parser/Packed12Test` — packed 12-bit rows: even and odd widths, several strips, a linearisation
  table, and truncated strips.
- `parser/PackedWideBitsTest` — packed 10- and 14-bit rows: roundtrip against an independent packer,
  odd widths, single-sample rows, several strips, boundary values, row padding, and short data.
- `parser/LinearRawReaderTest` — interleaved RGB strips and tiles, 8/16-bit samples, per-channel black
  and white levels, tile padding, wrong `SamplesPerPixel`, and short data.
- `parser/RawLevelsTest` — `BlackLevel` expansion for `BlackLevelRepeatDim`, per-channel levels, and
  the `AsShotWhiteXY` neutral.
- `math/BlockDividerTest` — full blocks, exact multiples, short final blocks, empty/negative sizes.
- `math/ConvolveTest` — identity and moving-sum kernels, edge replication, cut/non-cut lengths, empty
  input.
- `math/HistogramTest` — channel means, geometric-mean luminance, flat/black-image gamma fallback,
  out-of-range luminance clamping, and the `whPixels` normalisation contract.
- `params/ProcessParamsTest` — the Disabled/Natural/Boosted presets and default pipeline flags.
- `parser/LosslessJpegTest` — SOF3 lossless JPEG decoding: 8/12/16-bit samples, predictors 1–7, byte
  stuffing, point transforms, restart markers inside rows and on row boundaries, interleaved
  multi-component scans, `SSSS = 16`, 12-bit edge values, truncated/invalid streams. Includes a real
  256x256 tile from a Pixel 4a `Compression = 7` DNG (see `THIRD_PARTY.md`).

`./gradlew testDebugUnitTest` currently runs 124 tests.

## Device instrumentation tests

```bash
./gradlew assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/DNGProcessor-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant amirz.dngprocessor android.permission.WRITE_EXTERNAL_STORAGE
adb shell am instrument -w amirz.dngprocessor.test/android.support.test.runner.AndroidJUnitRunner
```

Covered: `Path.processedPath` directory creation, `.DNG` → `.jpg` naming, the suffix preference,
preserving an existing `.jpg` name; and `LocaleHelper` language persistence/fallback plus
`wrap()` locale configuration. Six device tests. They write only under
`DNGProcessorTest-<timestamp>` and delete it afterwards.

## dng-check (dev only)

`tools/dng-check/` contains a small Haskell program that validates the TIFF/DNG container against the
specification. It is the independent oracle for parser work: the app's own reader cannot be used to
decide whether a file is malformed. It does not decode pixels and is **not shipped in the APK**; the
app keeps its offline, dependency-free runtime.

It checks byte order, the IFD graph, entry types and offsets, truncated files, strip/tile layout,
compression codes, required DNG tags, colour-matrix/white-balance presence, CFA and black-level rules,
active area and crop ranges, and opcode lists (always big-endian, even in a little-endian TIFF). The
`APP-*` codes flag valid DNG features the app parser does not handle, such as CMYK LinearRaw or
non-LJPEG tiles.

Build and test with Docker, so no host GHC is required:

```bash
cd tools/dng-check
make build    # or the docker run from the tool's README
make test
```

Usage:

```bash
./dng-check photo.dng                 # human-readable report
./dng-check --json photo.dng          # one JSON object per file
./dng-check --summary photo.dng       # canonical tag dump, for diffing
./dng-check --strict photos/*.dng     # warnings make the exit code 1
```

Exit codes are `0` clean, `1` warnings under `--strict`, and `2` structural errors or an unreadable
file. The fixture suite (`test/gen_fixtures.py` plus `test/run-tests.sh`) writes synthetic little- and
big-endian DNGs and asserts both exit codes and issue codes. See `tools/dng-check/README.md` for the
full check list and limits.

## Device smoke test

Requirements: a debug build, `adb`, and a DNG with `Compression = 7` (lossless JPEG) or an
uncompressed 16-bit DNG.

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/DNGProcessor-debug.apk
adb push sample.dng /data/local/tmp/sample.dng
adb shell "cat /data/local/tmp/sample.dng | run-as amirz.dngprocessor sh -c 'cat > files/sample.dng'"
adb shell run-as amirz.dngprocessor /system/bin/am start-foreground-service --user 0 \
  -n amirz.dngprocessor/.scheduler.DngParseService \
  -d file:///data/user/0/amirz.dngprocessor/files/sample.dng
adb logcat -s DngParseService DngParser AndroidRuntime
```

The debug build accepts this because the service is started as the app UID; the service itself is not
exported. A release build has to go through the normal MediaStore scan flow.

Expected result: `DCIM/Processed/sample.jpg` exists, is a valid JPEG at the `DefaultCropSize`
dimensions, and `DngParser` logs all twelve pipeline steps. `adb logcat | grep -E 'GL_INVALID|
GL_OUT_OF_MEMORY'` should be empty. Run the same file twice and compare the output: the pipeline is
deterministic for identical input.

Note for emulators: a software GL implementation may return a black image even though every shader
compiles and every stage runs. Use a hardware-accelerated emulator (`-gpu host`) when validating image
content; a black JPEG from `-gpu swiftshader_indirect` is an emulator limitation, not a parser result.
