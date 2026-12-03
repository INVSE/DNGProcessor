<p align="center">
  <img src="docs/assets/banner.svg" alt="DNG Processor 26 — RAW to JPEG on the GPU" width="100%">
</p>

<p align="center">
  <a href="https://github.com/INVSE/DNGProcessor26/releases/latest"><img src="https://img.shields.io/github/v/release/INVSE/DNGProcessor26?label=download&color=35d0ba" alt="Latest release"></a>
  <a href="https://github.com/INVSE/DNGProcessor26/actions/workflows/android.yml"><img src="https://github.com/INVSE/DNGProcessor26/actions/workflows/android.yml/badge.svg?branch=dev" alt="Android CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-LGPL--3.0-blue.svg" alt="License: LGPL-3.0"></a>
  <img src="https://img.shields.io/badge/Android-7.0%2B-3ddc84.svg" alt="Android 7.0+">
  <img src="https://img.shields.io/badge/OpenGL%20ES-3.0-5b8cff.svg" alt="OpenGL ES 3.0">
  <img src="https://img.shields.io/badge/network-offline-35d0ba.svg" alt="No network">
</p>

<p align="center">
  <b>DNG/RAW → JPEG q95 on the GPU.</b><br>
  Offline. No analytics. One renderer: upstream v5.
</p>

---

## What this is

An Android app that watches for DNG files, renders them through OpenGL ES 3.0, copies EXIF, and writes
JPEG quality 95 to a folder you choose. The original RAW is kept unless **Delete original** is enabled.
No `INTERNET` permission, no telemetry, no hidden dependencies.

This is a maintenance fork of [amirzaidi/DNGProcessor](https://github.com/amirzaidi/DNGProcessor).
Upstream was last touched in 2021.

## The only renderer

Every image goes through the official upstream **v5 release** (2019-03-26), embedded under
`legacy/`. Nothing else renders.

- The 2021 `StagePipeline` is **deleted**, not disabled: `pipeline/`, `gl/`, `colorspace/`, `math/`,
  `util/ShaderLoader`, every `stage*.glsl` and its `import_*` helpers are gone. It produced a brighter,
  flatter image than v5. There was no reason to keep it.
- LinearRaw has no v5 renderer. It is rejected with a `ParseException`, not routed to a fallback.
- `SamplesPerPixel > 1`, LinearRaw and other non-CFA photometric interpretations are rejected up front.

**Parity check.** On the Sony SOG05 test DNG the output is pixel-identical to the official v5 APK:
mean RGB `70.9 / 63.0 / 47.5`, `meanAbs = 0`, `max = 0`.

CFA pipeline:

`PreProcess → GreenDemosaic → ToIntermediate → Analysis → Blur → v5 ToneMap`

Film emulation (optional) runs after the v5 tone map on display-referred sRGB: Portra 400, Velvia 50,
HP5 Plus. Off by default. An optional file-name tag appends the stock, e.g. `_Portra400`.

## Hard facts

| | |
|---|---|
| Input | Bayer CFA DNG, uncompressed or lossless JPEG |
| Output | JPEG q95, EXIF copied, original kept |
| Colour | upstream v5, `Natural` preset, saturation limit `0.95` |
| Not supported | LinearRaw, `SamplesPerPixel > 1`, non-CFA photometric, BigTIFF |
| Privacy | no network permission, no analytics |
| Platform | Android 7.0+ (API 24), OpenGL ES 3.0 |
| JVM tests | 95 |

## Screenshot

<p align="center">
  <img src="docs/assets/main.png" width="330" alt="DNG Processor 26 main screen">
</p>

## Install

1. Download the APK from [Releases](https://github.com/INVSE/DNGProcessor26/releases/latest).
2. Uninstall the official v5/F-Droid build first: different signing key. The fork APK is signed with the
   project **debug key**; it is a test build, not a Play Store artifact.
3. Grant storage access and set the output folder.

Application ID: `amirz.dngprocessor`.

## Build

| Requirement | Version |
|---|---|
| JDK | 11 |
| Android SDK | platform 28 |
| Build tools | 29.0.2 |
| Gradle / AGP | 6.1.1 / 4.0.1 |

```bash
export ANDROID_HOME=/path/to/android-sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties
chmod +x gradlew
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

APK: `app/build/outputs/apk/debug/DNGProcessor-debug.apk`. The JVM suite is 95 tests and needs no
device. Release builds are unsigned.

CI installs SDK packages under JDK 17 (current `sdkmanager` refuses JDK 11), then builds with JDK 11.
It runs the debug build, the JVM tests, and the separate `dng-check` job.

## DNG support

| Format | Status |
|---|---|
| CFA uncompressed | 8/10/12/14/16-bit, strips |
| Lossless JPEG (`Compression = 7`) | SOF3 strips and tiles, multi-component interleave |
| Packed samples | TIFF 6.0 MSB-first, byte-aligned row starts |
| Opcode lists 1-3 | gain, vignette, bad pixels, row/column deltas and scales, map table, map polynomial |
| Byte order | little-endian (`II`) only |
| Non-identity warp / fisheye / `TrimBounds` | parsed and skipped with a log entry |
| LinearRaw | rejected |
| BigTIFF | not supported |

## How it works

1. `BootReceiver` / `MainActivity` schedule a content-trigger job on `MediaStore.Images`.
2. `DngScanJob` filters DNG candidates from changed image URIs.
3. `DngParseService` is a foreground `IntentService`; conversions are serialised on one worker thread.
4. `DngParser` reads TIFF/DNG tags into `SensorParams`/`ProcessParams`, applies device overrides and
   opcode lists, and rejects anything that is not CFA.
5. The v5 renderer produces an ARGB bitmap.
6. The bitmap is encoded to a private cache JPEG, EXIF is written there, and the file is copied to the
   output folder through `AtomicFile` and published to MediaStore.

## Settings

- **Background processing** — scan for new DNGs.
- **Delete original** — off by default.
- **Add suffix** — write `_DNGP.jpg`.
- **Save directory** — default `DCIM/Processed`.
- **Durable writes** — flush before the atomic rename.
- **Post-processing** — `Disabled`, `Natural`, `Boosted` (v5 preset).
- **Saturation map**, **saturation limit**, **noise reduction**, **LCE**, **forward matrix**, **gain map**.
- **Film emulation** — Off, Portra 400, Velvia 50, HP5 Plus.
- **Film name in file name** — append `_Portra400` etc. when emulation is on.
- **Language** — system, English, Russian.

Exposure fusion and AHE were removed with the 2021 pipeline. They did nothing on the v5 path.

## Known limitations

- Little-endian TIFF/DNG only. Uncompressed CFA is strip-based. LinearRaw and `SamplesPerPixel > 1`
  are rejected. `DefaultScale` is not interpreted.
- Sample-space opcode lists are applied. Non-identity warp, fisheye and `TrimBounds` are skipped.
- The scanner marks a file as seen before conversion. A failed conversion is not retried automatically;
  use **Select manually**.
- The v5 renderer holds several full-resolution FP16 textures and uses `largeHeap`. Very large images
  can still hit `OutOfMemoryError`.
- Legacy shared storage with `WRITE_EXTERNAL_STORAGE`; scoped storage for API 29+ is not adapted.
- v5 output is often darker than the OEM JPEG. That is the chosen renderer, not a bug.
- No automated image-quality gate. Shader or colour changes still need a real device and a real DNG.

## Fork changes

- One image path: upstream v5 only. 2021 `StagePipeline` and LinearRaw support removed.
- Parser: lossless JPEG, packed 10/12/14-bit, opcode lists 1-3, metadata fallbacks.
- Output: atomic JPEG write, EXIF before the file reaches shared storage, loud write failures, `_DNGP`
  suffix, optional film-stock suffix.
- UI: English/Russian picker, durable-writes switch, film emulation.
- Tooling: `dng-check` Haskell checker, CI, issue/PR templates, architecture and testing docs.

## Repository layout

```
app/                         Android application module
  src/main/java/             Java sources (parser, v5 renderer, app)
  src/main/res/raw/          v5 shaders and the film include
  src/main/res/xml/          Preference screen
  src/test/                  JVM unit tests
  src/androidTest/           Device instrumentation tests
docs/                        Architecture, testing notes, README assets
tools/dng-check/             Dev-only TIFF/DNG structure checker (Haskell, not shipped)
tools/reference/             Docker reference renderer and image diff metrics (not shipped)
.github/                     CI, issue templates, PR template
```

## Upstream

- <https://github.com/amirzaidi/DNGProcessor> — `dev` at `29a188b` (2021-04-18). Its 2021 pipeline is
  not used here.
- F-Droid: version `5`, built from the `v5` tag (2019-03-26). This fork matches that renderer.
- Upstream issues: #4 (load / `.DNG` output), #9 (black JPEG), #13 (autoprocessing), #14 (50 MP OOM),
  #16 (maintainer status).

## Contributing

See [`CONTRIBUTING.md`](CONTRIBUTING.md) and [`docs/TESTING.md`](docs/TESTING.md). Bug reports need the
device model, Android version, app version, reproduction steps, and `adb logcat` from
`DngParseService`, `DngParser`, `DngScanJob`. A sample DNG helps.

## License

LGPL-3.0. See [`LICENSE`](LICENSE). Attribution is in [`THIRD_PARTY.md`](THIRD_PARTY.md).

## Credits

- Amir Zaidi and upstream contributors.
- Device calibration data and testing: upstream contributors, including Urnyx05.
- Tone-mapping curve material from AOSP/CTS and Adobe Camera Raw references.
- Launcher artwork inherited from upstream.
