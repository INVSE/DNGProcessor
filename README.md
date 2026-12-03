# DNG Processor 26

[![Android CI](https://github.com/INVSE/DNGProcessor26/actions/workflows/android.yml/badge.svg?branch=dev)](https://github.com/INVSE/DNGProcessor26/actions/workflows/android.yml)
[![License: LGPL-3.0](https://img.shields.io/badge/license-LGPL--3.0-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3ddc84.svg)

DNG Processor 26 is an Android app that converts DNG/RAW photos to JPEG on the GPU. It watches for new
DNG files created by the camera app, renders them through an OpenGL ES 3.0 pipeline, and writes a
quality-95 JPEG to a folder you choose (default `DCIM/Processed`). Processing is fully on-device:
the app has no `INTERNET` permission and no analytics. The original RAW is kept by default, so a
failed conversion never costs you the shot.

## Project status

This repository is a **maintenance fork** of [amirzaidi/DNGProcessor](https://github.com/amirzaidi/DNGProcessor).
Upstream `dev` was last updated on 2021-04-18 (commit `29a188b`); its maintainer has said publicly
that the project is a hobby he is not actively developing. The fork keeps that code buildable,
documents what it actually does, and fixes maintenance-level defects.

Since the initial fork the code has also moved beyond upstream: the parser accepts more DNG layouts
(LinearRaw, packed 10/12/14-bit samples, opcode lists 1-3), the demosaic and the post-processing
around the tone curve were replaced, and output is written atomically. The colour matrices and the
ACR3 tone curve are still upstream's. Every change is listed under
[Changes in this fork](#changes-in-this-fork).

Versions are `26 v<MMDD>` with a date-based `versionCode` (`YYMMDD`): this build is `26 v1203`
(`versionCode` 261203). The launcher name is **DNG Processor 26**; the application ID stays
`amirz.dngprocessor`, so the app still replaces an installed upstream build and keeps its settings.
The project is distributed as source and CI-built debug APKs, not through an app store. Upstream's
last tagged release is `v5` (2019), which is also the version F-Droid builds; see
[Upstream and F-Droid](#upstream-and-f-droid).

## Features

- Automatic detection of new DNG files through a `JobScheduler` content trigger, re-armed after boot.
- Manual selection of one or more DNG files, and reprocessing of the last converted image.
- Parser coverage: little-endian CFA and LinearRaw DNGs, uncompressed 8/10/12/14/16-bit data,
  lossless JPEG (`Compression` 7) strips and tiles, DNG opcode lists 1-3. See
  [Known limitations](#known-limitations) for the exact boundaries.
- GPU pipeline: black/white level normalisation, directional green interpolation, ratio-bilinear
  red/blue reconstruction, white balance, highlight extension, local contrast and tone mapping. The
  image path matches upstream DNG Processor.
- Film emulation: Off, Kodak Portra 400, Fuji Velvia 50 and Ilford HP5 Plus looks, applied to the
  display-referred image after tone mapping. The profiles are original approximations, not measured
  LUTs, and are selected under Settings → Pipeline → Film emulation.
- Device profiles for OnePlus 3/5/6/7, Xiaomi Mi 9 and Redmi, and Moto G6, plus a generic profile
  used for any other model.
- Settings: manual selection, reprocess, background processing, output folder, `_DNGP` filename
  suffix, delete original, durable writes, per-hue saturation map, post-processing preset, noise
  reduction, exposure fusion, local contrast (LCE), adaptive histogram equalisation (AHE), forward
  matrix, gain map and film emulation.
- English and Russian interface strings, with a language picker in Settings → Other → Language.
- Keeps the RAW file by default. The app has no network permission and no telemetry.

## How it works

1. `BootReceiver` and `MainActivity` schedule a content-trigger job on `MediaStore.Images`.
2. `DngScanJob` receives changed image URIs and filters DNG candidates.
3. `DngParseService` is a foreground `IntentService`; conversions run one at a time on a worker thread
   and report progress in a notification.
4. `DngParser` reads the TIFF/DNG structure into `SensorParams`/`ProcessParams`, applies device
   overrides and opcode lists, and chooses a renderer.
5. Standard CFA DNGs go through the embedded upstream **v5** renderer (`legacy/`), which reproduces
   the official v5 APK output. LinearRaw uses the newer `StagePipeline`.
6. The bitmap is encoded as JPEG quality 95 into a private cache file, EXIF metadata is written there,
   and the finished file is copied to the output folder through an atomic rename and published to
   MediaStore.

The app requires Android 7.0 (API 24) or newer, a camera that can capture DNG, and OpenGL ES 3.0. It
is built against API 28 (`targetSdkVersion 28`) and uses the legacy external-storage model.

## Processing pipeline

There are two renderers. **Standard CFA DNGs** use the original upstream v5 (26 March 2019) renderer:
preprocess → green demosaic → intermediate → histogram analysis → blur → v5 tone map. It is a
straight port of the v5 `gl` classes and shaders (`legacy/`, `legacy_*` raw resources) and its output
is pixel-identical to the official v5 APK on the same device and file. The v5 renderer has no exposure
fusion, AHE or film emulation, and uses the v5 Natural preset (sharpen 0.3, histogram 0.25) and
saturation limit 0.95.

**LinearRaw** (`PhotometricInterpretation` 34892, `SamplesPerPixel` 3) uses the 2021 `StagePipeline`
below:

| Stage | Shader | Purpose |
|---|---|---|
| `PreProcess` | `stage1_1_fs` | Per-CFA black/white level normalisation, gain map, hot-pixel interpolation |
| `PreProcess` (LinearRaw) | `stage1_1_linearraw_fs` | Per-channel black/white normalisation, gain map; replaces the two demosaic stages |
| `GreenDemosaic` | `stage1_2_fs` | Directional green interpolation (Laroche/Prescott) at red and blue sites |
| `ToIntermediate` | `stage1_3_fs` | Ratio-bilinear red/blue reconstruction, white balance, highlight extension, sensor RGB → XYZ → xyY |
| `ChromaFilter` | `stage1_5_chroma_fs` | LinearRaw only: sensor RGB → XYZ → xyY |
| `EdgeMirror` | `stage1_4_edge_mirror_fs` | Mirrors image borders before blur operations |
| `DoubleExpose` / `Laplace` / `Merge` | `stage4_*` | Optional exposure fusion: two virtual exposures, a Laplacian pyramid, weighted recombination |
| `Analysis` | `stage2_1_noise_level_fs`, `stage2_2_analysis_fs` | Low-resolution luma/chroma statistics for the histogram and auto-gamma |
| `BilateralFilter` | `stage2_3_bilateral`, `stage2_3_median` | Optional edge-aware smoothing; disabled in the default path |
| `MergeDetail` | `stage2_4_merge_detail` | Histogram transfer function and detail merge |
| `BlurLCE` | `stage3_2_blur_fs` | Multi-scale local contrast enhancement |
| `ToneMap` | `stage3_3_tonemap_fs` | xyY → XYZ → ProPhoto → sRGB, saturation map, ACR3 tone curve, optional film emulation, dithering |

For LinearRaw, exposure fusion is on by default; local contrast, AHE and the other post-processing
switches are in Settings. `Disabled`, `Natural`, and `Boosted` presets change histogram strength and
saturation. Film emulation applies to this path.
A more detailed description is in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Requirements

- Android 7.0 (API 24) or newer.
- A camera/device that can capture DNG (RAW) files.
- OpenGL ES 3.0.
- For building: JDK 11 and Android SDK platform 28 with build-tools 29.0.2.

## Build

```bash
export ANDROID_HOME=/path/to/android-sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties
chmod +x gradlew
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

The debug APK is written to `app/build/outputs/apk/debug/DNGProcessor-debug.apk`. The JVM suite is
124 tests and needs no device.

The project uses the original Gradle 6.1.1 / Android Gradle Plugin 4.0.1 toolchain. The GitHub Actions
workflow builds the debug APK and runs the JVM unit tests on every push to `dev` and on pull requests;
a separate job builds and tests `tools/dng-check`. Because current `sdkmanager` releases refuse to run
on JDK 11, CI installs SDK packages under JDK 17 and then builds with JDK 11.

## Install

Install the debug APK with `adb install` or a file manager. Builds signed with a different key cannot be
installed over an existing copy; uninstall the previous version first. The application ID is the same as
upstream (`amirz.dngprocessor`), so a properly signed release can replace the upstream app.

## Changes in this fork

Parser:

- Output files always get a JPEG extension; uppercase or mixed-case `.DNG` no longer produces a JPEG
  named `.DNG`. Provider-supplied names are sanitised so they cannot escape the output directory, and
  raw detection is case-insensitive.
- Lossless JPEG (`Compression` 7) strips and tiles are decoded: 8/12/16-bit samples, all seven T.81
  predictors, byte stuffing, point transforms, restart markers inside a row, and multi-component
  interleave (the Pixel 4a encodes a 256x256 tile as 128x256 with two components).
- Uncompressed CFA data is decoded at 8, 10, 12, 14 and 16 bits, including the TIFF 6.0 packed
  layouts, with `LinearizationTable` applied on top.
- LinearRaw (`PhotometricInterpretation` 34892) is read as interleaved RGB, uncompressed or lossless
  JPEG, with per-channel black and white levels; the pipeline skips the demosaic stages.
- DNG opcode lists 1-3 are parsed with their big-endian container layout and applied to the decoded
  samples: gain maps, radial vignette, bad-pixel constants and lists, per-row/column deltas and scales,
  `MapTable` and `MapPolynomial`. A non-identity `WarpRectilinear`, fisheye and `TrimBounds` are skipped
  with a log entry.
- Incomplete but valid metadata no longer aborts a conversion: a single `BlackLevel` or a
  `BlackLevelRepeatDim` block is expanded, a missing `WhiteLevel` falls back to `BitsPerSample`,
  `AsShotWhiteXY` is accepted when `AsShotNeutral` is absent, and a missing second colour matrix uses
  the first illuminant.

Pipeline and output:

- The demosaic, highlight handling and tone map are the upstream DNG Processor path: directional
  green interpolation, ratio-bilinear red/blue reconstruction, white-point extension in highlights,
  and the ACR3 tone curve. Fork-only denoise, highlight compression and unsharp masking were removed
  because they produced false colour around defocused highlights and over-smoothed fine detail.
- Film emulation adds three optional looks in the final tone-mapping pass: Portra 400 (soft warm
  colour), Velvia 50 (strong contrast and saturation) and HP5 Plus (panchromatic black and white with
  fine grain). They are implemented as GLSL curves and colour mixes in `import_film.glsl`, not as
  downloaded LUTs, and can be turned off with the **Off** entry.
- Shader programs are linked once, uniform and attribute locations are cached, and the block loop
  flushes once per stage instead of after every 48-row block; a 12 MP conversion on the emulator went
  from 1.77 s to about 1.3 s with byte-identical output.
- JPEG output is encoded to a private cache file, EXIF is written there, and the file is copied to the
  output folder through `util/AtomicFile`; the disk flush before the rename is the **Durable writes**
  setting. A failed encode or write deletes the temporary file and reports an error instead of leaving
  a partial JPEG.
- Texture framebuffers are cached per texture and deleted with it; `byte[]` uploads use bounded row
  batches, and the full DNG buffer is released before the pipeline allocates its textures.

App and tooling:

- English and Russian strings with an in-app language picker, applied through `LocaleHelper` in
  `attachBaseContext` for `MainActivity` and `DngParseService`.
- 125 JVM tests covering the parser, packed sample layouts, LinearRaw, lossless JPEG (including a real
  Pixel 4a tile), `AtomicFile`, output naming, TIFF tags, CFA patterns, block division and histogram
  logic; 6 device tests for output paths and locale handling.
- `tools/dng-check`, a dev-only Haskell TIFF/DNG structure and metadata checker, built and tested in
  CI and not shipped in the APK.
- `tools/reference`, a Docker-based reference renderer plus `diff.py`/`metrics.py` for comparing the
  app's output with an independent raw converter on the same DNG.
- Added the README, architecture notes, changelog, contributing guide, security policy, third-party
  notices, GitHub Actions build, and issue/PR templates.

## Known limitations

These are properties of the current code, not device-specific bugs. They are documented so users and
contributors can judge whether a fix belongs here.

- **Parser coverage.** The reader accepts little-endian CFA and LinearRaw DNGs. Uncompressed data
  (`Compression` 1) may be 8, 10, 12, 14 or 16-bit and use strips or, for LinearRaw, tiles; packed
  samples follow the TIFF 6.0 most-significant-bits-first layout, with each row starting on a byte
  boundary. Lossless JPEG (`Compression` 7, SOF3) strips or tiles are decoded for both layouts, and a
  block may interleave several components per JPEG pixel. LinearRaw
  (`PhotometricInterpretation` 34892, `SamplesPerPixel` 3) is read as interleaved camera-native RGB and
  the pipeline skips green interpolation and demosaic. CMYK LinearRaw and packed LinearRaw are rejected
  with a parse error, as are other compression values, `SamplesPerPixel` > 1 for CFA data, and other
  photometric interpretations. `ActiveArea` sets the default crop and `BlackLevelRepeatDim` is
  expanded; `DefaultScale` is not interpreted.
- **Opcode lists.** Lists 1-3 are read and the sample-space opcodes are applied. A non-identity warp,
  fisheye and `TrimBounds` are skipped with a log entry. For LinearRaw the lists are skipped entirely,
  because their CFA-order black levels and scalar white level do not describe interleaved RGB; a
  vignette stored in `OpcodeList2` is therefore not corrected for those files.
- **Metadata assumptions.** A missing `WhiteLevel` falls back to `BitsPerSample`, a single `BlackLevel`
  value or `BlackLevelRepeatDim` block is expanded to the four CFA positions, and `AsShotWhiteXY` is
  accepted when `AsShotNeutral` is absent. An unknown calibration illuminant uses `ColorMatrix1`
  without interpolation, so such files may render slightly off. `DefaultScale` is not interpreted.
- **Output errors are reported, not silent.** JPEG encoding and EXIF writing happen in the app cache;
  the finished file is copied to the output folder through a temporary sibling and renamed into place.
  A failed encode, metadata write or copy deletes the temporary file and surfaces through the error
  toast, so a partial JPEG cannot remain at the output path.
- **Retry behaviour.** The background scanner marks a file as seen before conversion. If a conversion
  fails, that file is not retried automatically; use **Select manually** to process it again.
- **Memory.** The pipeline holds several full-resolution FP16 textures and uses `largeHeap`. Very large
  images (for example 50 MP) can still fail with `OutOfMemoryError` on devices with a 512 MB heap limit.
  Framebuffers are cached per texture and deleted with it, so they no longer accumulate across draws.
- **Storage model.** The app uses legacy shared storage and asks for `WRITE_EXTERNAL_STORAGE`. On newer
  Android versions the configured folder must be writable for the app; scoped-storage behaviour is not
  adapted to API 29+.
- **Noise reduction.** The dedicated `noisereduce` stages are commented out in `StagePipeline`, so the
  **Noise reduction** setting currently has no visible effect, as in upstream.
- **Exposure.** Output is often darker than the OEM JPEG; upstream reports range from about 0.5 to
  2 EV depending on device (issues #5, #7, #16). This is a characteristic of the tone curve, not a
  per-device defect.
- **Tests.** JVM tests cover the parser and the pure helpers; device tests cover output naming and
  locale handling. `tools/reference` can compare a render against an independent converter, but it is
  manual and not part of CI, so there is no automated image-quality gate. Shader, GL-resource, and
  colour changes still need testing on real devices with real DNGs.

## Upstream and F-Droid

- Upstream: <https://github.com/amirzaidi/DNGProcessor> (`dev` at `29a188b`, 2021-04-18).
- F-Droid: <https://f-droid.org/en/packages/amirz.dngprocessor/> — version `5` (`versionCode` 5), built
  from the `v5` tag of 2019-03-26, so it predates the 2020 pipeline rewrite.
- Open upstream issues most relevant to this fork: #4 (could not load / `.DNG` output), #9 (black JPEG),
  #13 (autoprocessing), #14 (50 MP OOM), #16 (maintainer status). Issue numbers are upstream's.

## Repository layout

```
app/                         Android application module
  src/main/java/             Java sources
  src/main/res/raw/          GLSL shaders and shared includes
  src/main/res/xml/          Preference screen
  src/test/                  JVM unit tests
  src/androidTest/           Device instrumentation tests
docs/                        Architecture and testing notes
tools/dng-check/             Dev-only TIFF/DNG structure checker (Haskell, not shipped)
tools/reference/             Docker reference renderer and image diff metrics (not shipped)
.github/                     CI, issue templates, PR template
```

## Contributing

See [`CONTRIBUTING.md`](CONTRIBUTING.md) and [`docs/TESTING.md`](docs/TESTING.md) for the JVM test
suite and the device smoke test. Bug reports should include the device model, Android version,
app version, reproduction steps, and `adb logcat` output from `DngParseService`, `DngParser`, and
`DngScanJob`. A sample DNG is helpful when the issue is format-specific.

## License

DNG Processor is licensed under the GNU Lesser General Public License v3.0. See [`LICENSE`](LICENSE).
Third-party components and attribution are listed in [`THIRD_PARTY.md`](THIRD_PARTY.md).

## Credits

- Original project: Amir Zaidi and contributors.
- Device calibration data and testing: upstream contributors, including Urnyx05.
- Tone-mapping curve material derived from AOSP/CTS and Adobe Camera Raw references; see
  [`THIRD_PARTY.md`](THIRD_PARTY.md).
- Launcher artwork inherited from the upstream project.
