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
  <b>RAW → JPEG on the GPU.</b><br>
  Offline, fast, and colour-matched to upstream v5.<br>
  <a href="https://github.com/INVSE/DNGProcessor26/releases/latest">Download APK</a> ·
  <a href="docs/ARCHITECTURE.md">Architecture</a> ·
  <a href="CHANGELOG.md">Changelog</a> ·
  <a href="docs/TESTING.md">Testing</a>
</p>

---

## Why this fork

DNG Processor 26 is a maintenance fork of [amirzaidi/DNGProcessor](https://github.com/amirzaidi/DNGProcessor), an Android app that turns camera DNG/RAW files into quality-95 JPEGs entirely on the GPU. The app watches for new DNGs, renders them through OpenGL ES 3.0, copies the EXIF metadata, and writes the result to a folder you choose. It keeps the original RAW by default, has **no `INTERNET` permission**, and contains no analytics.

The upstream project was last updated in 2021. This fork keeps it buildable, documents what it actually does, and fixes parser and output defects. There is one image path:

> **Quality contract.** Every image renders through the embedded upstream **v5 release** (2019-03-26), not the 2021 development tip. On the Sony SOG05 test DNG the result is pixel-identical to the official v5 APK: mean RGB `70.9 / 63.0 / 47.5`, `meanAbs = 0`, `max = 0`.

Upstream `29a188b` changed the tone map and made output noticeably brighter and flatter. That rewrite has been removed from this fork: its `pipeline/`, `gl/`, `colorspace/`, `math/` packages and shaders are gone, and LinearRaw files are rejected instead of being rendered by a second, lower-quality path.

## At a glance

| | |
|---|---|
| **Input** | DNG/RAW: Bayer CFA; uncompressed or lossless JPEG |
| **Output** | JPEG q95 in `DCIM/Processed` (configurable), EXIF copied, original kept |
| **Colour** | Exact upstream v5 |
| **Privacy** | No network permission, no analytics, no hidden downloads |
| **Platform** | Android 7.0+ (API 24), OpenGL ES 3.0 |

## Screenshot

<p align="center">
  <img src="docs/assets/main.png" width="330" alt="DNG Processor 26 main screen">
</p>

<p align="center"><sub>Main screen: background processing, output folder, durable writes, pipeline settings.</sub></p>

## Image pipeline

```mermaid
flowchart LR
    A([DNG / RAW]) --> B[TIFF / DNG parser]
    B -->|CFA| C[Upstream v5 renderer]
    B -->|LinearRaw| X([Rejected])
    C --> E([JPEG q95])
    E --> F[EXIF + MediaStore]
```

Bayer CFA files go through `app/src/main/java/amirz/dngprocessor/legacy/` and the `legacy_*` shaders, a direct port of the official v5 `gl` classes, histogram and tone map:

`PreProcess → GreenDemosaic → ToIntermediate → Analysis → Blur → v5 ToneMap`

The v5 path uses the v5 **Natural** preset (sharpen `0.3`, histogram `0.25`) and saturation limit `0.95`. Film emulation is applied in the v5 output shader and is off by default. See [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) for the stage list.

LinearRaw (`PhotometricInterpretation` 34892) has no v5 equivalent and is rejected with a clear parser error. The 2021 `StagePipeline` that used to render it was removed rather than kept as a second-quality path.

## Install

1. Download the latest APK from [Releases](https://github.com/INVSE/DNGProcessor26/releases/latest).
2. If the official v5/F-Droid build is installed, uninstall it first: it uses a different signing key. The current fork APK is signed with the project **debug key** and is an installable test build, not a Play Store artifact.
3. Grant storage access and choose the output folder in Settings.

The application ID is `amirz.dngprocessor`, so a properly signed build replaces the upstream app and keeps its settings. The app requires Android 7.0+ and a camera that can capture DNG.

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

The debug APK is written to `app/build/outputs/apk/debug/DNGProcessor-debug.apk`. The JVM suite is **95 tests** and needs no device. The release build is unsigned; sign it with your own keystore before publishing.

CI builds the debug APK and runs the JVM tests on every push to `dev` and on pull requests. A separate `dng-check` job builds and tests the Haskell TIFF/DNG structure checker. Because current `sdkmanager` releases refuse to run on JDK 11, CI installs SDK packages under JDK 17 and then builds with JDK 11.

## DNG support

| Format | Status |
|---|---|
| CFA uncompressed | 8/10/12/14/16-bit, strips |
| Lossless JPEG (`Compression = 7`) | SOF3 strips and tiles, multi-component interleave |
| Packed samples | TIFF 6.0 MSB-first, byte-aligned row starts |
| Opcode lists 1-3 | gain, vignette, bad pixels, row/column deltas and scales, map table, map polynomial |
| Byte order | little-endian (`II`) only |
| Non-identity warp / fisheye / `TrimBounds` | parsed and skipped with a log entry |
| LinearRaw (`PhotometricInterpretation` 34892) | rejected: no v5 renderer |
| BigTIFF | not supported |

## How it works

1. `BootReceiver` and `MainActivity` schedule a content-trigger job on `MediaStore.Images`.
2. `DngScanJob` receives changed image URIs and filters DNG candidates.
3. `DngParseService` is a foreground `IntentService`; conversions run one at a time on a worker thread and report progress in a notification.
4. `DngParser` reads the TIFF/DNG structure into `SensorParams`/`ProcessParams`, applies device overrides and opcode lists, and rejects anything that is not CFA.
5. The image goes through the embedded v5 renderer.
6. The bitmap is encoded as JPEG q95 into a private cache file, EXIF is written there, and the finished file is copied to the output folder through `AtomicFile` and published to MediaStore.

## Settings

- **Background processing** — automatic detection of new DNGs.
- **Delete original** — off by default; the RAW is kept unless you enable it.
- **Add suffix** — writes `_DNGP.jpg` instead of overwriting a same-named JPEG.
- **Save directory** — defaults to `DCIM/Processed`.
- **Durable writes** — flush the JPEG before the atomic rename.
- **Post-processing** — `Disabled`, `Natural`, `Boosted` for the v5 renderer.
- **Saturation map**, **saturation limit**, **noise reduction**, **LCE**, **forward matrix**, **gain map** — see the in-app descriptions.
- **Film emulation** — Off, Kodak Portra 400, Fuji Velvia 50, Ilford HP5 Plus.
- **Film name in file name** — append the stock tag, e.g. `_Portra400`, when emulation is on.
- **Language** — English, Russian, or system default.

## Known limitations

- **Parser boundaries.** Only little-endian TIFF/DNG with Bayer CFA. Uncompressed CFA is strip-based. LinearRaw, `SamplesPerPixel > 1` and other photometric interpretations are rejected. `DefaultScale` is not interpreted.
- **Opcode lists.** Sample-space opcodes are applied. A non-identity warp, fisheye and `TrimBounds` are skipped.
- **Retry behaviour.** The scanner marks a file as seen before conversion. A failed conversion is not retried automatically; use **Select manually**.
- **Memory.** The pipeline holds several full-resolution FP16 textures and uses `largeHeap`. Very large images (for example 50 MP) can still hit `OutOfMemoryError` on devices with a 512 MB heap limit.
- **Storage model.** The app uses legacy shared storage and `WRITE_EXTERNAL_STORAGE`; scoped-storage behaviour is not adapted to API 29+.
- **Tone curve.** Output follows v5, which is often darker than the OEM JPEG. This is a characteristic of the chosen renderer, not a per-device defect.
- **Tests.** JVM tests cover the parser, sample layouts, LJPEG, `AtomicFile`, output naming and helpers. Device tests cover output paths and locale. There is no automated image-quality gate; shader and colour changes still need a real device and a real DNG.

## Changes in this fork

| Area | What changed |
|---|---|
| **Image path** | Only the embedded upstream v5 renderer; the 2021 `StagePipeline` and LinearRaw were removed |
| **Parser** | Lossless JPEG, packed 10/12/14-bit, opcode lists 1-3, metadata fallbacks |
| **Output** | Atomic JPEG write, EXIF before the file reaches shared storage, loud write failures |
| **UI** | English/Russian language picker, durable-writes switch, film emulation on both image paths, optional film name in the output file name |
| **Tooling** | `dng-check` Haskell checker, CI, issue/PR templates, architecture and testing docs |

<details>
<summary><b>Full change list</b></summary>

### Parser

- Output files always get a JPEG extension; uppercase or mixed-case `.DNG` no longer produces a JPEG named `.DNG`. Provider-supplied names are sanitised so they cannot escape the output directory, and raw detection is case-insensitive.
- Lossless JPEG (`Compression` 7) strips and tiles are decoded: 8/12/16-bit samples, all seven T.81 predictors, byte stuffing, point transforms, restart markers inside a row, and multi-component interleave (the Pixel 4a encodes a 256×256 tile as 128×256 with two components).
- Uncompressed CFA data is decoded at 8, 10, 12, 14 and 16 bits, including the TIFF 6.0 packed layouts, with `LinearizationTable` applied on top.
- DNG opcode lists 1-3 are parsed with their big-endian container layout and applied to the decoded samples: gain maps, radial vignette, bad-pixel constants and lists, per-row/column deltas and scales, `MapTable` and `MapPolynomial`. A non-identity `WarpRectilinear`, fisheye and `TrimBounds` are skipped with a log entry.
- Incomplete but valid metadata no longer aborts a conversion: a single `BlackLevel` or a `BlackLevelRepeatDim` block is expanded, a missing `WhiteLevel` falls back to `BitsPerSample`, `AsShotWhiteXY` is accepted when `AsShotNeutral` is absent, and a missing second colour matrix uses the first illuminant.

### Pipeline and output

- CFA rendering is a direct port of the official v5 `gl` classes, histogram, shaders and tone map. On the Sony SOG05 test DNG the output is pixel-identical to the official v5 APK (`meanAbs = 0`, `max = 0`).
- The earlier fork-only Hamilton–Adams demosaic, green-guided bilateral denoise, clipped-highlight reconstruction, linear-sRGB highlight knee and luma unsharp mask were removed from the CFA path; they produced false colour around defocused highlights and over-smoothed fine detail.
- Film emulation adds three optional looks to the display-referred v5 output: Portra 400 (soft warm colour), Velvia 50 (strong contrast and saturation) and HP5 Plus (panchromatic black and white with fine grain). They are GLSL curves and colour mixes in `import_film.glsl`, not downloaded LUTs. An optional **Film name in file name** switch appends the stock tag, e.g. `IMG_0001_DNGP_Portra400.jpg`.
- Shader programs are linked once, uniform and attribute locations are cached, and the block loop flushes once per stage instead of after every 48-row block.
- JPEG output is encoded to a private cache file, EXIF is written there, and the file is copied to the output folder through `util/AtomicFile`; the disk flush before the rename is the **Durable writes** setting.
- Texture framebuffers are cached per texture and deleted with it; `byte[]` uploads use bounded row batches, and the full DNG buffer is released before the pipeline allocates its textures.

### App and tooling

- English and Russian strings with an in-app language picker, applied through `LocaleHelper` in `attachBaseContext` for `MainActivity` and `DngParseService`.
- 95 JVM tests covering the parser, packed sample layouts, lossless JPEG (including a real Pixel 4a tile), `AtomicFile`, output naming, TIFF tags, CFA patterns, crop and black-level logic.
- `tools/dng-check`, a dev-only Haskell TIFF/DNG structure and metadata checker, built and tested in CI and not shipped in the APK.
- `tools/reference`, a Docker-based reference renderer plus `diff.py`/`metrics.py` for comparing the app's output with an independent raw converter on the same DNG.
- README, architecture notes, changelog, contributing guide, security policy, third-party notices, GitHub Actions build, and issue/PR templates.

</details>

## Repository layout

```
app/                         Android application module
  src/main/java/             Java sources (parser, v5 renderer, app)
  src/main/res/raw/          GLSL shaders and shared includes
  src/main/res/xml/          Preference screen
  src/test/                  JVM unit tests
  src/androidTest/           Device instrumentation tests
docs/                        Architecture, testing notes, README assets
tools/dng-check/             Dev-only TIFF/DNG structure checker (Haskell, not shipped)
tools/reference/             Docker reference renderer and image diff metrics (not shipped)
.github/                     CI, issue templates, PR template
```

## Upstream and F-Droid

- Upstream: <https://github.com/amirzaidi/DNGProcessor> (`dev` at `29a188b`, 2021-04-18).
- F-Droid: <https://f-droid.org/en/packages/amirz.dngprocessor/> — version `5` (`versionCode` 5), built from the `v5` tag of 2019-03-26, so it predates the 2021 pipeline rewrite.
- The fork's CFA renderer is the v5 release path, which is why its colour matches the F-Droid build.
- Relevant upstream issues: #4 (could not load / `.DNG` output), #9 (black JPEG), #13 (autoprocessing), #14 (50 MP OOM), #16 (maintainer status). Issue numbers are upstream's.

## Contributing

See [`CONTRIBUTING.md`](CONTRIBUTING.md) and [`docs/TESTING.md`](docs/TESTING.md). Bug reports should include the device model, Android version, app version, reproduction steps, and `adb logcat` output from `DngParseService`, `DngParser`, and `DngScanJob`. A sample DNG is helpful when the issue is format-specific.

## License

DNG Processor is licensed under the GNU Lesser General Public License v3.0. See [`LICENSE`](LICENSE). Third-party components and attribution are listed in [`THIRD_PARTY.md`](THIRD_PARTY.md).

## Credits

- Original project: Amir Zaidi and contributors.
- Device calibration data and testing: upstream contributors, including Urnyx05.
- Tone-mapping curve material derived from AOSP/CTS and Adobe Camera Raw references; see [`THIRD_PARTY.md`](THIRD_PARTY.md).
- Launcher artwork inherited from the upstream project.
