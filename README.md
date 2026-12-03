# DNG Processor

[![Android CI](https://github.com/INVSE/DNGProcessor/actions/workflows/android.yml/badge.svg?branch=dev)](https://github.com/INVSE/DNGProcessor/actions/workflows/android.yml)
[![License: LGPL-3.0](https://img.shields.io/badge/license-LGPL--3.0-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3ddc84.svg)

DNG Processor is an Android app that converts DNG/RAW photos to JPEG on the GPU. It watches for new
DNG files created by the camera app, renders them through an OpenGL ES 3.0 pipeline, and writes a
quality-95 JPEG to a folder you choose (default `DCIM/Processed`). Processing is fully on-device:
the app has no `INTERNET` permission and no analytics. The original RAW is kept by default, so a
failed conversion never costs you the shot.

## Project status

This repository is a **maintenance fork** of [amirzaidi/DNGProcessor](https://github.com/amirzaidi/DNGProcessor).
Upstream `dev` was last updated on 2021-04-18 (commit `29a188b`); its maintainer has said publicly
that the project is a hobby he is not actively developing. This fork keeps that code buildable,
documents what it actually does, and fixes maintenance-level defects. It does **not** claim a new
or improved image pipeline: the shaders and colour maths are upstream's.

The fork is versioned `5-fork.1` (`versionCode` 6) and is distributed as source and CI-built debug
APKs, not through an app store. Upstream's last tagged release is `v5` (2019), which is also the
version F-Droid builds; see [Upstream and F-Droid](#upstream-and-f-droid).

## Features

- Automatic detection of new DNG files through a `JobScheduler` content trigger, re-armed after boot.
- Manual selection of one or more DNG files, and reprocessing of the last converted image.
- GPU pipeline: black-level normalisation, Bayer demosaic, white balance, exposure fusion, local
  contrast, tone mapping, and JPEG encoding.
- Device profiles for OnePlus 3/5/6/7, Xiaomi Mi 9 and Redmi, and Moto G6, plus a generic profile used
  for any other model.
- Settings for output folder, a `_DNGP` filename suffix, deleting successfully processed originals,
  post-processing strength, exposure fusion, local contrast, gain map, forward matrix, and a
  per-hue saturation map.
- English and Russian interface strings, with a language picker in Settings → Other → Language.
- Keeps the RAW file by default. The app has no network permission and no telemetry.

## How it works

1. `BootReceiver` and `MainActivity` schedule a content-trigger job on `MediaStore.Images`.
2. `DngScanJob` receives changed image URIs and filters DNG candidates.
3. `DngParseService` is a foreground `IntentService`; conversions run one at a time on a worker thread
   and report progress in a notification.
4. `DngParser` reads the TIFF/DNG structure into `SensorParams`/`ProcessParams` and starts the pipeline.
5. `StagePipeline` renders the image in 48-row blocks through a fixed sequence of fragment shaders.
6. The result is encoded as JPEG quality 95, EXIF metadata is copied, and the file is published to
   MediaStore.

The app requires Android 7.0 (API 24) or newer, a camera that can capture DNG, and OpenGL ES 3.0. It
is built against API 28 (`targetSdkVersion 28`) and uses the legacy external-storage model.

## Localization

User-visible text lives in `app/src/main/res/values/strings.xml`; Russian translations are in
`app/src/main/res/values-ru/strings.xml`. **Settings → Other → Language** offers System default,
English, and Russian. The selection is persisted under a non-translatable key and applied by
`LocaleHelper.wrap()` from `attachBaseContext` in `MainActivity` and `DngParseService`, so both the
settings screen and the foreground notification switch immediately without restarting the app.
Preference keys are stored in `strings_prefs.xml` with `translatable="false"` because they are
persisted SharedPreferences keys, not display text; the same applies to enum values, file paths, and
the donation URL. Do not localize those resources.

## Processing pipeline

| Stage | Shader | Purpose |
|---|---|---|
| `PreProcess` | `stage1_1_fs` | Black/white level normalisation, gain map, bad-pixel handling |
| `GreenDemosaic` | `stage1_2_fs` | Green channel interpolation (Laroche–Prescott gradients + Su correction) |
| `ToIntermediate` | `stage1_3_fs` | Red/blue interpolation, white balance, sensor → XYZ → xyY |
| `EdgeMirror` | `stage1_4_edge_mirror_fs` | Mirrors image borders before blur operations |
| `DoubleExpose` | `stage4_1_doubleexpose` | Builds under/over-exposed luma versions |
| `Laplace` | `stage4_2`–`stage4_4` | Laplacian pyramid construction |
| `Merge` | `stage4_5`–`stage4_9` | Exposure fusion and detail recombination |
| `Analysis` | `stage2_2_analysis_fs` | Low-resolution luminance statistics for auto-gamma |
| `BilateralFilter` | `stage2_3_bilateral` | Optional edge-aware smoothing (disabled in the default path) |
| `MergeDetail` | `stage2_4_merge_detail` | Histogram-based local contrast and detail merge |
| `BlurLCE` | `stage3_2_blur_fs` | Multi-scale local contrast enhancement |
| `ToneMap` | `stage3_3_tonemap_fs` | xyY → XYZ → ProPhoto → sRGB, saturation, ACR3 tone curve, dithering |

Exposure fusion, local contrast, and the tone map can be toggled in settings; `Disabled`, `Natural`,
and `Boosted` presets change sharpening, histogram strength, and saturation. A more detailed
description is in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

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
```

The debug APK is written to `app/build/outputs/apk/debug/DNGProcessor-debug.apk`.

The project uses the original Gradle 6.1.1 / Android Gradle Plugin 4.0.1 toolchain. The GitHub Actions
workflow builds the debug APK and runs the JVM unit tests on every push to `dev` and on pull requests;
a separate job builds and tests `tools/dng-check`. Because current `sdkmanager` releases refuse to run
on JDK 11, CI installs SDK packages under JDK 17 and then builds with JDK 11.

## Install

Install the debug APK with `adb install` or a file manager. Builds signed with a different key cannot be
installed over an existing copy; uninstall the previous version first. The application ID is the same as
upstream (`amirz.dngprocessor`), so a properly signed release can replace the upstream app.

## Changes in this fork

- Output files always get a JPEG extension. Source names with uppercase or mixed-case `.DNG` no longer
  produce a JPEG file named `.DNG`.
- RAW detection is case-insensitive, so uppercase `.DNG` files are recognised by the background scanner.
- Provider-supplied output names are sanitised so they cannot escape the configured output directory;
  empty names fall back to a safe base name.
- Lossless JPEG (`Compression` 7) DNGs are decoded for strip- and tile-based images. The decoder
  handles 8/12/16-bit samples, all seven T.81 predictors, byte stuffing, point transforms, and restart
  markers, including multi-component JPEG interleave used by phones such as the Pixel 4a.
- JPEG output is written to a temporary file and renamed into place only after the encoder succeeds; a
  failed write is reported instead of being swallowed.
- Framebuffers are cached per texture and deleted with it instead of being allocated on every draw; the
  `byte[]` texture upload path writes rows in bounded batches.
- The sensor-linearisation shader clamps its output and uses `highp` only when the driver exposes
  `GL_FRAGMENT_PRECISION_HIGH`.
- JVM unit tests cover the lossless-JPEG decoder (synthetic streams plus a real Pixel 4a tile), the
  atomic output helper, filename normalisation, TIFF tags, CFA patterns, block division, convolution,
  and histogram/gamma behaviour. Device instrumentation tests cover output-path naming and language
  persistence.
- A standalone dev-only checker, [`tools/dng-check`](tools/dng-check/README.md), validates TIFF/DNG
  structure and metadata with an independent Haskell reader and flags valid features the app parser does
  not handle. It is built and tested in CI and is not shipped in the APK.
- Fork version is `5-fork.1` (`versionCode` 6); the Gradle wrapper is tracked as executable.
- Added this README, architecture notes, changelog, contributing guide, security policy, third-party
  notices, GitHub Actions build, and issue/PR templates.

Pipeline stages are unchanged from upstream; the changes above are parser, output, and GL resource
handling, plus the precision guard in the first-stage shader.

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
  expanded; `DefaultScale` is not interpreted. Opcode lists 1-3 are read: gain maps, radial vignette,
  bad-pixel lists, per-row/column deltas and scales, map tables and polynomials are applied, while a
  non-identity warp, fisheye and `TrimBounds` are skipped with a log entry. Opcode lists are not applied
  to LinearRaw, where their CFA-order black levels and scalar white level do not describe interleaved
  RGB; the skip is logged.
- **Metadata assumptions.** A missing `WhiteLevel` falls back to `BitsPerSample`, a single `BlackLevel`
  value or `BlackLevelRepeatDim` block is expanded to the four CFA positions, and `AsShotWhiteXY` is
  accepted when `AsShotNeutral` is absent. An unknown calibration illuminant uses `ColorMatrix1`
  without interpolation, so such files may render slightly off. `DefaultScale` is not interpreted.
- **Output errors are reported, not silent.** JPEG encoding goes to a temporary file next to the target
  and is renamed into place only after a successful encode. A failed write deletes the temporary file and
  surfaces through the existing error toast, so a partial JPEG cannot remain at the output path.
- **Retry behaviour.** The background scanner marks a file as seen before conversion. If a conversion
  fails, that file is not retried automatically; use **Select manually** to process it again.
- **Memory.** The pipeline holds several full-resolution FP16 textures and uses `largeHeap`. Very large
  images (for example 50 MP) can still fail with `OutOfMemoryError` on devices with a 512 MB heap limit.
  Framebuffers are cached per texture and deleted with it, so they no longer accumulate across draws.
- **Storage model.** The app uses legacy shared storage and asks for `WRITE_EXTERNAL_STORAGE`. On newer
  Android versions the configured folder must be writable for the app; scoped-storage behaviour is not
  adapted to API 29+.
- **Noise reduction.** The dedicated `noisereduce` stages are commented out in `StagePipeline`, so the
  **Noise reduction** setting currently has no visible effect.
- **Exposure.** Output is often darker than the OEM JPEG; upstream reports range from about 0.5 to
  2 EV depending on device (issues #5, #7, #16). This is a characteristic of the tone curve, not a
  per-device defect.
- **Tests.** JVM tests cover the lossless-JPEG decoder, `AtomicFile`, filename normalisation, TIFF tag
  access, CFA patterns, block division, convolution, and histogram/gamma logic; device tests cover
  output naming and locale handling, and `tools/dng-check` validates the container structure of sample
  files. There are still no automated image-quality tests. Shader, GL-resource, and colour changes
  still need testing on real devices with real DNGs.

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
  src/main/res/raw/          GLSL shaders
  src/main/res/xml/          Preference screen
docs/                        Architecture and maintenance notes
tools/dng-check/             Dev-only TIFF/DNG structure checker (Haskell, not shipped)
.github/                     CI, issue templates, PR template
```

## Contributing

See [`CONTRIBUTING.md`](CONTRIBUTING.md) and [`docs/TESTING.md`](docs/TESTING.md) for the JVM test
suite and the device smoke test. Bug reports should include the device model, Android version,
app version, reproduction steps, and `adb logcat` output from `DngParseService`, `DngParser`, and
`DngScanJob`. A sample DNG is helpful when the issue is format-specific. Parser fixes should come with
a sample file and a test; see the audit notes for the current coverage gaps.

## License

DNG Processor is licensed under the GNU Lesser General Public License v3.0. See [`LICENSE`](LICENSE).
Third-party components and attribution are listed in [`THIRD_PARTY.md`](THIRD_PARTY.md).

## Credits

- Original project: Amir Zaidi and contributors.
- Device calibration data and testing: upstream contributors, including Urnyx05.
- Tone-mapping curve material derived from AOSP/CTS and Adobe Camera Raw references; see
  [`THIRD_PARTY.md`](THIRD_PARTY.md).
- Launcher artwork inherited from the upstream project.
