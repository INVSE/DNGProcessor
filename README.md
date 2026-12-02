# DNG Processor

[![Android CI](https://github.com/INVSE/DNGProcessor/actions/workflows/android.yml/badge.svg?branch=dev)](https://github.com/INVSE/DNGProcessor/actions/workflows/android.yml)
[![License: LGPL-3.0](https://img.shields.io/badge/license-LGPL--3.0-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3ddc84.svg)

DNG Processor is a background RAW converter for Android. It watches for new DNG files produced by the
device camera, processes them on the GPU with OpenGL ES 3.0, and writes JPEGs to a configurable folder.
The original RAW file is kept unless **Delete original** is enabled in settings.

This repository is a fork of [amirzaidi/DNGProcessor](https://github.com/amirzaidi/DNGProcessor),
based on upstream `dev` at `29a188b`. It keeps the original image pipeline and adds maintenance fixes,
build/CI updates, and project documentation.

## Features

- Automatic detection of new DNG files through `JobScheduler` content triggers.
- Fully on-device processing; the app has no `INTERNET` permission and no analytics.
- GPU pipeline: black-level normalisation, Bayer demosaic, white balance, exposure fusion,
  local contrast, tone mapping, and JPEG encoding.
- Per-device sensor/colour profiles for several OnePlus, Xiaomi, Motorola, and generic devices.
- Configurable output folder, optional `_DNGP` filename suffix, optional original deletion.
- Keeps the RAW file by default, so a failed conversion never loses the shot.

## How it works

1. `BootReceiver` and the main activity schedule a content-trigger job on `MediaStore.Images`.
2. `DngScanJob` receives new image URIs and filters DNG candidates.
3. `DngParseService` runs the conversion on a background thread and shows a foreground notification.
4. `DngParser` reads the TIFF/DNG structure, builds `SensorParams`/`ProcessParams`, and starts the GPU pipeline.
5. `StagePipeline` renders the image in 48-row blocks through a fixed sequence of fragment shaders.
6. The result is encoded as JPEG quality 95, EXIF metadata is copied, and the file is published to MediaStore.

The app targets Android 7.0 (API 24) and expects a device with RAW capture and OpenGL ES 3.0 support.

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
```

The debug APK is written to `app/build/outputs/apk/debug/DNGProcessor-debug.apk`.

The project uses the original Gradle 6.1.1 / Android Gradle Plugin 4.0.1 toolchain. The GitHub Actions
workflow builds the debug APK on every push to `dev` and on pull requests.

## Install

Install the debug APK with `adb install` or a file manager. Builds signed with a different key cannot be
installed over an existing copy; uninstall the previous version first. The application ID is the same as
upstream (`amirz.dngprocessor`), so a properly signed release can replace the upstream app.

## Changes in this fork

- Output files always get a JPEG extension. Source names with uppercase or mixed-case `.DNG` no longer
  produce a JPEG file named `.DNG`.
- RAW detection is case-insensitive, so uppercase `.DNG` files are recognised by the background scanner.
- Provider-supplied output names are sanitised so they cannot escape the configured output directory.
- Fork version is `5-fork.1` (`versionCode` 6).
- Added README, architecture notes, changelog, contributing guide, security policy, third-party notices,
  GitHub Actions build, and issue/PR templates.

The image pipeline itself is unchanged from upstream in this release.

## Known limitations

- The parser expects uncompressed DNG strips. Tiled or losslessly compressed DNGs may decode incorrectly
  instead of reporting an error.
- Packed 12-bit samples and some `BlackLevel` layouts are not handled.
- Very large images can exceed memory limits on low-RAM devices; the app uses `largeHeap`.
- The app uses the legacy external-storage model. Newer Android versions may require a writable output
  folder and manual permission handling.
- There are no automated image-quality tests; changes to shaders or colour maths need device testing.

## Repository layout

```
app/                         Android application module
  src/main/java/             Java sources
  src/main/res/raw/          GLSL shaders
  src/main/res/xml/          Preference screen
docs/                        Architecture and maintenance notes
.github/                     CI, issue templates, PR template
```

## Contributing

See [`CONTRIBUTING.md`](CONTRIBUTING.md). Bug reports should include the device model, Android version,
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
