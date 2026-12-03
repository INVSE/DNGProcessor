# Third-party notices

DNG Processor is distributed under the GNU Lesser General Public License v3.0. See `LICENSE`.

The project also contains or depends on the following material. This file records known provenance;
it is not a legal opinion.

## AndroidX / support library

- `com.android.support:exifinterface:28.0.0` — Apache License 2.0.
- `androidx.exifinterface:exifinterface` in modernised builds — Apache License 2.0.

## Gradle wrapper

- `gradle/wrapper/gradle-wrapper.jar` and the Gradle wrapper scripts — Apache License 2.0.

## Lossless JPEG decoder

`app/src/main/java/amirz/dngprocessor/parser/LosslessJpeg.java` is based on the lossless JPEG
decoder in [stevenswall/AutoDigNeGrader](https://github.com/stevenswall/AutoDigNeGrader) at commit
`0283922` (LGPL-3.0). The fork rewrote the Huffman decoding (canonical min/max-code tables instead
of 64K-entry lookahead tables), counts restart intervals per MCU so markers may fall inside a row,
validates precision/components/block geometry, and reports malformed streams through `ParseException`.
The adapted file remains under LGPL-3.0 as part of this project.

## Test image data

`app/src/test/resources/ljpeg/pixel4a-tile.bin` is a 256x256 lossless JPEG tile extracted from a
Google Pixel 4a DNG sample (`PXL_20201121_100251397.dng`, sample id 4176) published on raw.pixls.us.
The sample is released under CC0 (public domain dedication). The tile is used only as a decoder
regression vector. SHA-256:
`7f3563ea9049271b93e4dad80681110231dc7ff92b65f9b2ad5a5b681c647f5a`.

## Shader material

`res/raw/stage1_1_fs.glsl` follows the black-level/white-level linearisation from upstream, with the
precision guard and output clamp adapted from `eszdman/DNGProcessor` commit `260031e`.

The CFA renderer under `app/src/main/java/amirz/dngprocessor/legacy/` and the matching
`res/raw/legacy_*.glsl` shaders are copied from the upstream DNG Processor v5 release
(tag `v5`, commit `c8b5841`, 2019-03-26). They remain under LGPL-3.0 as part of this project. The
ported classes are `RawConverter`, `GLCore`, `GLProgram`, `Shaders`, the `generic/*` GL helpers, and
`math/Histogram`, `math/Convolve` and `math/BlockDivider`.

Portions of the tone-mapping code and curve constants are derived from AOSP/CTS sources and Adobe Camera
Raw reference curves. AOSP material is Apache License 2.0. The relevant commits are visible in the
upstream history (`Use Google's old ACR3 tonemap curve`, `Use Google's newer CTS tonemap`). The exact
provenance of every constant has not been independently audited; treat this section as attribution, not
as a warranty.

## Device calibration data

Some per-device colour matrices and calibration values were contributed or documented by upstream
contributors. In particular, `device/OnePlus.java` contains a reference to Savitar for the OnePlus matrix
values, and Mi 9 calibration data was contributed by Urnyx05. See the source comments and upstream commit
history for details.

## Launcher artwork

The launcher icon and `ic_launcher-web.png` were inherited from the upstream project. The upstream commit
history records the original artwork contributor. No separate licence file was included upstream.

## Reporting missing attribution

If you believe a file or code fragment is missing attribution, open an issue with the file path, the
source, and the licence. We will correct the notice or remove the material.
