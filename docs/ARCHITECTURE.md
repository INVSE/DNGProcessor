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
        ▼
StagePipeline (OpenGL ES 3.0, 48-row blocks)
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
| `parser/OpParser` | Reads `OpcodeList2` gain-map entries. |
| `parser/LosslessJpeg` | Decodes SOF3 lossless JPEG blocks for `Compression = 7` DNGs. |
| `util/AtomicFile` | Writes JPEG output through a temporary sibling and renames it into place. |
| `pipeline/StagePipeline` | Owns the ordered list of GPU stages and the stage-to-stage texture map. |
| `pipeline/GLBlockProcessing` | Renders the final image block by block and reads it into the output bitmap. |
| `gl/GLCore`, `gl/GLPrograms`, `gl/Texture`, `gl/TexturePool` | EGL context, shader programs, textures, and pooling. |
| `colorspace/ColorspaceConverter` | Builds sensor → XYZ and output colour matrices from DNG tags. |
| `device/*` | Per-model sensor/process corrections. |

## Image pipeline

The pipeline is a list of `Stage` objects. Each stage has one fragment shader and usually renders into a
new texture; later stages read earlier textures through `StageMap`.

1. **PreProcess** — normalises raw samples by black/white level, applies a gain map, handles bad pixels.
2. **GreenDemosaic** — interpolates green at red/blue sites using directional gradients and a Su-style
   correction.
3. **ToIntermediate** — interpolates red/blue against green, applies white balance, reconstructs
   highlights, converts sensor RGB to XYZ and then xyY.
4. **EdgeMirror** — mirrors borders so later blurs do not sample invalid data.
5. **DoubleExpose / Laplace / Merge** — optional exposure fusion: two virtual exposures, a Laplacian
   pyramid, and weighted recombination of detail.
6. **Analysis** — renders a low-resolution luma/chroma statistics image, feeds a histogram and auto-gamma.
7. **BilateralFilter** — edge-aware smoothing; disabled by default in the current stage list.
8. **MergeDetail** — applies the histogram transfer function and detail merge.
9. **BlurLCE** — multi-scale local contrast enhancement on the luminance channel.
10. **ToneMap** — xyY → XYZ → ProPhoto → sRGB, saturation mapping, ACR3 tone curve, sRGB encoding, dithering.

Rendering uses 48-row tiles. Intermediate textures are FP16; the final image is ARGB_8888 and is read
back with `glReadPixels` block by block, converted from RGBA to ARGB, and written directly into the
bitmap with `Bitmap.setPixels`. This avoids a second full-size `int[]` for the output image.

## DNG coverage

The parser reads the following tags:

- Image dimensions, compression, strip offsets/counts, and tile offsets/counts with their grid size.
- CFA pattern and black/white levels.
- Calibration illuminants, camera calibration matrices, colour matrices, forward matrices.
- `AsShotNeutral`, `NoiseProfile` (parsed), `DefaultCropOrigin/Size`.
- `OpcodeList2` gain map (four planes required).
- `Model`, plus EXIF fields such as focal length, aperture, exposure time, and ISO.

Known limitations:

- Uncompressed 16-bit strips (`Compression` 1) and lossless JPEG (`Compression` 7, SOF3) strips or
  tiles are supported. A lossless JPEG block may interleave several components per JPEG pixel; the
  decoded samples are a flat row-major stream wrapped at the block row width. Other compression values
  and `SamplesPerPixel` > 1 (LinearRaw) are rejected. `ActiveArea`, `DefaultScale`,
  `BlackLevelRepeatDim`, and `OpcodeList3` are not interpreted; packed 12-bit uncompressed samples are
  not supported (12-bit lossless JPEG is).
- A single-value `BlackLevel` is not expanded to a 2×2 pattern.
- Only little-endian (`II`) TIFF files are accepted.
- `AsShotWhiteXY` is not supported; `AsShotNeutral` is required.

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

`DngParser` writes a JPEG at quality 95 through `util/AtomicFile`: the bitmap is encoded into a
temporary file in the output directory and renamed over the final path only after the encoder returns
true. A failed encode or write deletes the temporary file and throws, so the final path never contains a
partial JPEG. After the rename, `DngParser` copies a small set of EXIF fields (orientation, date/time,
make/model, software, resolution), optionally writes focal length/aperture/exposure/ISO, and asks
MediaStore to index the final file. Output naming is handled by `util/Path`, whose pure naming rules
live in `util/OutputName`.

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
