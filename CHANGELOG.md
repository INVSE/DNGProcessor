# Changelog

All notable changes to this fork are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.0.0/), and versions use the upstream
`versionCode` plus a fork suffix.

## [Unreleased]

### Fixed

- A flat or fully black image no longer produces a `NaN` auto-gamma value and an all-`NaN` histogram;
  the gamma fit falls back to `1` when it has no usable samples, so the tone curve stays finite.
- JPEG output is written atomically through a temporary file in the output directory and renamed into
  place only after the encoder succeeds. A failed or aborted write deletes the temporary file, throws
  instead of being swallowed, and never leaves a partial JPEG at the final path. The decoded bitmap is
  recycled on all paths.
- The sensor-linearisation shader clamps its normalised output to `[0,1]` and uses `highp` only when the
  fragment shader reports `GL_FRAGMENT_PRECISION_HIGH`, with a `mediump` fallback.
- Texture framebuffers are created once per texture and deleted when the texture is destroyed instead of
  being allocated on every draw. Large `byte[]` texture uploads use a single reused buffer and bounded
  row batches.

### Changed

- Conversion latency is lower: shader programs are linked once instead of on every `useProgram` call,
  uniform and vertex-attribute locations are cached per program, and the block loop now sets up the
  vertex array once and flushes once per stage instead of calling `glFlush` plus a 1x1
  `glReadPixels` after every 48-row block. On the emulator a 12 MP DNG dropped from 1.77 s to about
  1.3 s; the output JPEG bytes are unchanged.
- Lossless JPEG entropy data is read in 64-bit chunks when the next eight bytes contain no `0xFF`
  stuffing byte, reducing bit-reader overhead. Decoded samples are unchanged.
- The disk flush before the atomic JPEG rename is now the **Durable writes** setting, enabled by
  default. Turning it off can save up to ~200 ms per conversion, but a sudden power loss may lose
  the last written file.

### Added

- JVM unit tests for output filename normalisation, TIFF tag access, CFA pattern mapping, byte order,
  48-row block division, convolution edge handling, histogram/gamma behaviour, and post-processing
  presets. Instrumentation tests cover output-directory creation and name normalisation through
  `Path.processedPath` plus language persistence and context wrapping. The suite is now 61 JVM tests and
  6 device tests.
- Lossless JPEG decoding for CFA DNG `Compression = 7` data, for both strip- and tile-based images.
  Supports 8/12/16-bit samples, all seven T.81 predictors, byte stuffing, point transforms, restart
  intervals (including markers inside a row), and multi-component JPEG interleave (for example the
  Pixel 4a encodes a 256x256 tile as 128x256 with two components). Malformed or unsupported compressed
  data now fails with an explicit parse error instead of producing a corrupt image.
- `util/AtomicFile` with JVM unit tests for successful writes, missing directories, writer failure, and
  rename collisions.
- `docs/TESTING.md` with the JVM test commands and a repeatable device smoke-test procedure.
- `tools/dng-check`, a dev-only Haskell checker for TIFF/DNG structure and metadata. It validates the
  IFD graph, strip/tile layout, required tags, colour matrices, white balance, black levels, active
  area, crop, and opcode lists, and flags valid DNG features the app parser does not support. Not
  shipped in the APK.
- Russian localization (`values-ru`) for the settings screen, notification, and transient error
  messages. User-visible text that was hardcoded in `NotifHandler` and `DngParseService` now comes from
  string resources with positional format arguments.
- In-app language picker (System default / English / Russian) under **Other**. The choice is applied
  through `LocaleHelper` in `attachBaseContext` for `MainActivity` and `DngParseService`; the settings
  screen and notification text update without an app restart.

### Changed

- Reduced conversion peak memory without changing output pixels: the full DNG byte buffer is released
  after the TIFF tags and raw samples have been copied out, the raw array is dropped after its texture
  upload, and the final bitmap is filled one 48-row block at a time instead of through a second
  full-image `int[]`. On a synthetic 12 MP uncompressed DNG in the Pixel 7 emulator, peak PSS fell from
  about 171 MB to about 103 MB (Java heap 108 MB → 38 MB) and the output JPEG was byte-identical.
- Refreshed `README.md` after a review of upstream issues, forks, and F-Droid: corrected the API level
  wording (requires API 24, targets API 28), documented the maintenance-fork status, listed the settings
  that exist, and expanded known limitations (parser coverage, silent write errors, retry behaviour,
  memory, and the disabled noise-reduction stages).
- Preference keys, enum values, the default output path, and the donation URL are marked
  `translatable="false"` so localization cannot change persisted setting keys or functional values.
- CI now runs the JVM unit tests and a separate `dng-check` job (GHC 9.4.7, synthetic fixtures) in
  addition to the debug APK build.

## [5-fork.1] - 2026-12-02

### Fixed

- Output files no longer keep a `.DNG` extension when the source filename uses uppercase or mixed-case
  `.DNG`. The written file is always a JPEG (`.jpg`, or `_DNGP.jpg` when the suffix option is enabled).
- RAW detection is now case-insensitive, so uppercase `.DNG` files are recognised by the background
  scanner.
- Provider-supplied output names are sanitised to prevent path separators from escaping the configured
  output directory.
- Null or empty display names fall back to a safe base name instead of crashing during output path
  construction.

### Changed

- Fork version bumped to `5-fork.1` (`versionCode` 6).
- Gradle wrapper is tracked as executable so `./gradlew` works after checkout.

### Added

- README with project overview, build instructions, pipeline summary, and known limitations.
- `docs/ARCHITECTURE.md` with component and pipeline notes.
- `CONTRIBUTING.md`, `SECURITY.md`, and `THIRD_PARTY.md`.
- GitHub Actions Android build workflow.
- Issue templates and pull-request template.

### Baseline

- Forked from `amirzaidi/DNGProcessor` at upstream `dev` commit `29a188b` ("Add launcher web icon",
  2021-04-18).
