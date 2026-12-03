# Contributing

Thanks for taking a look at DNG Processor. This is a small Android/OpenGL project, so focused patches
and reproducible bug reports are more useful than large refactors.

## Building

Requirements:

- JDK 11
- Android SDK platform 28 and build-tools 29.0.2
- `ANDROID_HOME` pointing at the SDK

```bash
echo "sdk.dir=$ANDROID_HOME" > local.properties
chmod +x gradlew
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/`.

Run the JVM tests with `./gradlew testDebugUnitTest`. The dev-only TIFF/DNG checker in
`tools/dng-check/` builds with GHC 9.4.7 or Docker; usage and limits are in `docs/TESTING.md` and
`tools/dng-check/README.md`.

## Pull requests

- Keep changes focused. One fix or feature per pull request.
- Match the existing Java style: four-space indentation, no wildcard imports, small helper methods.
- Do not add third-party dependencies unless they are necessary and their licence is compatible with
  LGPL-3.0.
- Shader changes need a short note about the expected visual effect and the device/GPU used for testing.
- If you change the DNG parser, include a sample file or a synthetic test that covers the new case.
- Update `CHANGELOG.md` under `Unreleased` for user-visible changes.

## Bug reports

Include:

- Device model and Android version.
- App version (`5-fork.1`, or the commit you built).
- Whether the file was picked manually or detected in the background.
- The output of:

  ```bash
  adb logcat -s DngParseService DngParser DngScanJob AndroidRuntime
  ```

- A sample DNG when the problem is format-specific. If the file is private, describe the camera app,
  resolution, and whether the DNG is compressed or tiled.

Do not paste private photos or personal metadata into a public issue. Use a synthetic or cropped sample
where possible.

## Licensing

By contributing, you agree that your changes are licensed under the project's LGPL-3.0 licence. If you
port code or shader material from another project, add the source and licence to `THIRD_PARTY.md`.
