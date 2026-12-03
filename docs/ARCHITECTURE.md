# Architecture

This document describes the current code structure and the path a file takes from capture to JPEG.

## High-level flow

```
BootReceiver / MainActivity
        │
        ▼
DngScanJob (JobScheduler, content trigger on MediaStore.Images)
        │  new image URI
        ▼
DngParseService (foreground IntentService, one job at a time)
        │
        ▼
DngParser ── TIFF/DNG tags ──► SensorParams + ProcessParams
        │
        ├─ CFA ──────────────► legacy v5 renderer (2019 shaders)
        └─ LinearRaw ────────► rejected
        │
        ▼
Bitmap → JPEG q95 → EXIF copy → MediaScanner
```

The original RAW is not modified unless **Delete original** is enabled. The output folder defaults to
`DCIM/Processed` and is configurable.

## Components

| Component | Responsibility |
|---|---|
| `scheduler/BootReceiver` | Re-arms the scan job after boot. |
| `scheduler/DngScanJob` | Receives MediaStore changes, filters DNG candidates, starts the service. |
| `scheduler/DngParseService` | Single-threaded conversion worker with a foreground notification. |
| `parser/ByteReader` | Reads the content URI into memory and builds an `ExifInterface`. |
| `parser/TagParser`, `parser/TIFF`, `parser/TIFFTag` | Minimal TIFF/IFD reader. |
| `parser/DngParser` | Extracts sensor metadata, device overrides, runs the pipeline, writes JPEG/EXIF. |
| `parser/OpcodeList` | Parses DNG opcode lists 1-3 (big-endian container) and applies gain, vignette, bad-pixel, line and table opcodes to the decoded samples. |
| `parser/LosslessJpeg` | Decodes SOF3 lossless JPEG blocks for `Compression = 7` DNGs. |
| `parser/UncompressedReader` | Expands uncompressed CFA strips (8/10/12/14/16-bit, packed as in TIFF 6.0) into the 16-bit pipeline buffer. |
| `parser/RawLevels` | Expands `BlackLevel`/`BlackLevelRepeatDim` to the CFA block and derives a neutral from `AsShotWhiteXY`. |
| `util/AtomicFile` | Writes JPEG output through a temporary sibling and renames it into place. |
| `legacy/RawConverter`, `legacy/GLCore`, `legacy/GLProgram` | Embedded upstream v5 (2019) CFA renderer, used for standard Bayer DNGs. |
| `legacy/Shaders`, `res/raw/legacy_*` | The six v5 fragment shaders and their loader. |
| `device/*` | Per-model sensor/process corrections. |

## CFA image pipeline (upstream v5)

Standard CFA DNGs are rendered by the embedded upstream v5 code under `legacy/`. It is a direct port
of the v5 `gl` package, `math/Histogram`, and the six `stage1_1` … `stage3_1` shaders, with the v5
Natural preset. The path is:

1. **PreProcess** — black/white normalisation and hot-pixel handling.
2. **GreenDemosaic** — directional green interpolation.
3. **ToIntermediate** — red/blue reconstruction, white balance, sensor RGB → XYZ → xyY.
4. **Analysis** — low-resolution histogram and sigma.
5. **Blur** — single luminance blur for LCE.
6. **Output** — v5 tone map, saturation, sRGB gamma, optional film emulation.

It has no exposure fusion, AHE or gain-map texture stage. Its output is pixel-identical to the official
v5 APK for the same DNG and device when film emulation is off. `legacy/Shaders` expands the shared
`#include film` from `import_film.glsl`, so the v5 output shader is the only film path. The optional
file-name tag (`_Portra400`, `_Velvia50`, `_HP5Plus`) is derived from the applied profile id in
`Preferences.filmFileTag`. This is the only image path; LinearRaw is rejected by the parser.

The 2021 `StagePipeline` (`pipeline/`, `gl/`, `colorspace/`, `math/`, its shaders and
`util/ShaderLoader`) was removed. It produced a noticeably flatter, brighter image than v5 and had no
renderer-independent use.

## DNG coverage

The parser reads the following tags:

- Image dimensions, compression, strip offsets/counts, and tile offsets/counts with their grid size.
- CFA pattern and black/white levels.
- Calibration illuminants, camera calibration matrices, colour matrices, forward matrices.
- `AsShotNeutral`, `NoiseProfile` (parsed), `DefaultCropOrigin/Size`.
- `OpcodeList1/2/3`: gain maps, radial vignette, bad-pixel constant and lists, per-row/column deltas and scales, `MapTable` and `MapPolynomial`. `WarpRectilinear` is parsed and used only when it is the identity; fisheye, `TrimBounds` and `WarpRectilinear2` are parsed and skipped.
- `Model`, plus EXIF fields such as focal length, aperture, exposure time, and ISO.

Known limitations:

- Uncompressed (`Compression` 1) and lossless JPEG (`Compression` 7, SOF3) strips or tiles are
  supported. Uncompressed samples may be 8, 10, 12, 14 or 16-bit; packed samples use the TIFF 6.0
  most-significant-bits-first layout with a byte-aligned row start. A lossless JPEG block may
  interleave several components per JPEG pixel; the decoded samples are a flat row-major stream
  wrapped at the block row width. Only Bayer CFA data has a renderer: LinearRaw
  (`PhotometricInterpretation` 34892), `SamplesPerPixel` > 1 and other photometric interpretations
  are rejected up front. Other compression values are rejected. `ActiveArea` sets the default crop and
  `BlackLevelRepeatDim` is expanded, but `DefaultScale` is not interpreted. A non-identity
  `WarpRectilinear`, fisheye, `TrimBounds` and `WarpRectilinear2` are skipped with a log entry rather
  than applied. Opcode values are evaluated against the decoded samples, so for a file with a
  `LinearizationTable` OpcodeList1 runs after the table expansion instead of before it.
- Only little-endian (`II`) TIFF files are accepted.

These are parser limitations, not camera-specific bugs. Improvements should include tests and real sample
files.

## Threading and lifecycle

- `DngScanJob.onStartJob` runs on the JobScheduler thread and starts `DngParseService`.
- `DngParseService` is an `IntentService`, so conversions are serialised on one worker thread.
- The GL context is owned by `GLCore` and reused across images.
- A foreground notification reports progress; the notification channel is created by `MainActivity`.
- The app declares `largeHeap` because the pipeline holds several full-resolution FP16 textures.

## Colour and device profiles

`legacy/RawConverter` builds a sensor → XYZ matrix from the DNG colour matrices and calibration
illuminants, interpolating between the two reference illuminants. `DeviceMap` applies optional per-model
overrides for colour matrices, saturation, and gain maps. The generic profile is used when the model is
not listed.

## Output

`DngParser` encodes the bitmap at quality 95 into a private cache JPEG first, writes EXIF there, and
then copies the finished file to the output path through `util/AtomicFile`. Working in the cache keeps
`ExifInterface` independent of external-storage read permissions and avoids reopening the final file.
`AtomicFile` still writes a temporary sibling and renames over the final path only after the copy
returns true; a failed encode, metadata write, or copy deletes the temporary file and throws, so the
final path never contains a partial JPEG. EXIF includes orientation, date/time original, make/model,
software, resolution, focal length, aperture, exposure time, ISO, flash, metering, white balance, lens
and GPS when the DNG carries them. Output naming is handled by `util/Path`.

Memory: the full DNG file buffer is released after the TIFF tags and raw samples are copied out, and
the raw array is dropped after its one-time texture upload. The original file bytes are not needed by
the pipeline, and `ExifInterface` keeps its parsed metadata independently, which keeps the peak below
the sum of the file, raw array, bitmap, and GL textures.

## Resources and localization

Display text is resolved from resources, never from literals in code or persisted values:

- `values/strings.xml` — default (English) UI text, including notification and error messages.
- `values/strings_prefs.xml` — SharedPreferences keys. Every entry is `translatable="false"`, because
  `GlobalPreferences.apply` reads keys with `Resources.getString`; a localized key would silently point
  at a different preference.
- `values/config.xml` — functional defaults such as the output path and the post-processing enum value;
  these are `translatable="false"` as well. `post_processing_preset_names` stays untranslated as an
  array but references translatable strings, so the list itself is localized while its values are not.
- `values-ru/strings.xml` — Russian UI text.

`util/LocaleHelper` stores the selected language (`system`, `en`, `ru`) under a non-translatable
preference key and wraps the base context with `createConfigurationContext`. `MainActivity` and
`DngParseService` override `attachBaseContext` and call it, so the settings UI and the foreground
notification use the same locale. The picker is a `ListPreference` in `preferences.xml`; changing it
persists the value, refreshes the notification channel name, and recreates the activity. No global
`Locale.setDefault` override is used, so number and date parsing keep the platform defaults.
