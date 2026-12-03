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
        └─ LinearRaw ────────► StagePipeline (2021 architecture)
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
| `parser/LinearRawReader` | Expands interleaved uncompressed LinearRaw RGB from strips or tiles into the same buffer. |
| `parser/RawLevels` | Expands `BlackLevel`/`BlackLevelRepeatDim` to the CFA or per-channel block and derives a neutral from `AsShotWhiteXY`. |
| `util/AtomicFile` | Writes JPEG output through a temporary sibling and renames it into place. |
| `pipeline/StagePipeline` | Owns the ordered list of GPU stages and the stage-to-stage texture map. |
| `pipeline/GLBlockProcessing` | Renders the final image block by block and reads it into the output bitmap. |
| `gl/GLCore`, `gl/GLPrograms`, `gl/Texture`, `gl/TexturePool` | EGL context, shader programs, textures, and pooling. |
| `legacy/RawConverter`, `legacy/GLCore`, `legacy/GLProgram` | Embedded upstream v5 (2019) CFA renderer, used for standard Bayer DNGs. |
| `legacy/Shaders`, `res/raw/legacy_*` | The six v5 fragment shaders and their loader. |
| `colorspace/ColorspaceConverter` | Builds sensor → XYZ and output colour matrices from DNG tags. |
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
`#include film` from `import_film.glsl`, so the v5 output shader and the 2021 tone map use the same
profiles and grain code. This is the default for the owner's Sony SOG05 and other Bayer CFA files.

## LinearRaw image pipeline (2021)

The pipeline is a list of `Stage` objects. Each stage has one fragment shader and usually renders into a
new texture; later stages read earlier textures through `StageMap`.

1. **PreProcess** — normalises raw samples by black/white level, applies a gain map, handles bad pixels.
2. **GreenDemosaic** — interpolates green at red/blue sites using directional gradients and a Su-style
   correction (upstream Laroche/Prescott path).
3. **ToIntermediate** — interpolates red/blue against green with ratio bilinear weights, applies white
   balance, extends the white point in clipped highlights, converts sensor RGB to XYZ and then xyY.
   For LinearRaw, `PreProcess` writes the three-channel sensor RGB texture itself (per-channel black
   and white levels, gain map, the same highlight reconstruction); `GreenDemosaic` and
   `ToIntermediate` are not added to the stage list, and a pass-through `ChromaFilter` converts the
   `PreProcess` sensor RGB texture to xyY.
4. **EdgeMirror** — mirrors borders so later blurs do not sample invalid data.
5. **DoubleExpose / Laplace / Merge** — optional exposure fusion: two virtual exposures, a Laplacian
   pyramid, and weighted recombination of detail.
6. **Analysis** — renders a low-resolution luma/chroma statistics image, feeds a histogram and auto-gamma.
7. **BilateralFilter** — edge-aware smoothing; disabled by default in the current stage list.
8. **MergeDetail** — applies the histogram transfer function and detail merge.
9. **BlurLCE** — multi-scale local contrast enhancement on the luminance channel.
10. **ToneMap** — xyY → XYZ → ProPhoto → sRGB, saturation mapping, ACR3 tone curve, sRGB encoding,
    optional film emulation, dithering. Film emulation runs on the display-referred sRGB result:
    `import_film.glsl` defines Portra 400, Velvia 50 and HP5 Plus looks, selected by the
    `filmProfile` uniform and disabled at `0`. The same import is used by the legacy CFA output
    shader, and the optional file-name tag (`_Portra400`, `_Velvia50`, `_HP5Plus`) is derived from
    the applied profile id in `Preferences.filmFileTag`.

Rendering uses 48-row tiles. Intermediate textures are FP16; the final image is ARGB_8888 and is read
back with `glReadPixels` block by block, converted from RGBA to ARGB, and written directly into the
bitmap with `Bitmap.setPixels`. This avoids a second full-size `int[]` for the output image.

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
  wrapped at the block row width. LinearRaw (`PhotometricInterpretation` 34892,
  `SamplesPerPixel` 3) is decoded as interleaved RGB and bypasses the demosaic stages; CMYK and packed
  LinearRaw are rejected. Other compression values, `SamplesPerPixel` > 1 for CFA data, and other
  photometric interpretations are rejected. `ActiveArea` sets the default crop and
  `BlackLevelRepeatDim` is expanded, but `DefaultScale` is not interpreted. A non-identity
  `WarpRectilinear`, fisheye, `TrimBounds` and `WarpRectilinear2` are skipped with a log entry rather
  than applied. Opcode values are evaluated against the decoded samples, so for a file with a
  `LinearizationTable` OpcodeList1 runs after the table expansion instead of before it. Opcode lists
  are skipped entirely for LinearRaw.
- LinearRaw carries per-channel black/white levels; a `BlackLevelRepeatDim` other than 1×1 is
  rejected. Opcode lists are not applied, so vignette and gain corrections embedded there are lost.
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

`ColorspaceConverter` builds a sensor → XYZ matrix from the DNG colour matrices and calibration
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
