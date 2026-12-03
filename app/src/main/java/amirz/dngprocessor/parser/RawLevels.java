package amirz.dngprocessor.parser;

/**
 * Normalises DNG level and crop metadata into the fixed shapes used by
 * {@link amirz.dngprocessor.params.SensorParams}.
 *
 * <p>Kept free of Android dependencies so the rules can be exercised by JVM
 * tests. DNG stores BlackLevel in CFA order; the pipeline works on a 2x2 CFA
 * pattern, so a single value or a BlackLevelRepeatDim block is expanded to four
 * values here instead of failing on short arrays.</p>
 */
public final class RawLevels {
    private RawLevels() {
    }

    /**
     * Expands a BlackLevel array to the four CFA positions of a 2x2 pattern.
     *
     * @param blackLevel values as stored in the DNG, in CFA order.
     * @param repeatDim  BlackLevelRepeatDim {rows, cols}, or null for 1x1.
     * @return four black levels in the shader's (x&amp;1)|((y&amp;1)&lt;&lt;1) order.
     */
    public static int[] expandBlackLevel(int[] blackLevel, int[] repeatDim) {
        if (blackLevel == null || blackLevel.length == 0) {
            return new int[]{0, 0, 0, 0};
        }

        int rows = repeatDim != null && repeatDim.length >= 1 && repeatDim[0] > 0
                ? repeatDim[0] : 1;
        int cols = repeatDim != null && repeatDim.length >= 2 && repeatDim[1] > 0
                ? repeatDim[1] : 1;
        if (blackLevel.length == 4) {
            // A 2x2 CFA is the only layout the pipeline accepts. Four values
            // always describe its four positions, even if RepeatDim is absent.
            rows = 2;
            cols = 2;
        } else if ((long) rows * cols > blackLevel.length) {
            // Malformed repeat dimensions: the first value is still a valid pedestal.
            rows = 1;
            cols = 1;
        }

        int[] out = new int[4];
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                out[y * 2 + x] = blackLevel[(y % rows) * cols + (x % cols)];
            }
        }
        return out;
    }

    /**
     * Expands a LinearRaw level array to one value per colour sample.
     *
     * <p>LinearRaw stores BlackLevel and WhiteLevel with one value per sample
     * ({@code Count = SamplesPerPixel}) or a single value shared by all
     * samples. A 2x2 CFA block or any other shortened array is malformed for a
     * demosaiced image and is rejected instead of being remapped arbitrarily.</p>
     *
     * @param values   level values as stored in the DNG, or null for the fallback
     * @param channels number of samples per pixel (three for RGB)
     * @param fallback value used for every channel when {@code values} is empty
     * @return one level per channel
     */
    public static int[] expandChannelLevel(int[] values, int channels, int fallback) {
        if (channels <= 0) {
            throw new IllegalArgumentException("Channel count must be positive");
        }
        int[] out = new int[channels];
        if (values == null || values.length == 0) {
            for (int c = 0; c < channels; c++) {
                out[c] = fallback;
            }
            return out;
        }
        if (values.length == 1) {
            for (int c = 0; c < channels; c++) {
                out[c] = values[0];
            }
            return out;
        }
        if (values.length < channels) {
            throw new ParseException("Level array has " + values.length
                    + " values for " + channels + " samples per pixel");
        }
        System.arraycopy(values, 0, out, 0, channels);
        return out;
    }

    /**
     * Resolves the output crop. DefaultCropOrigin defaults to the ActiveArea
     * origin and DefaultCropSize to the ActiveArea size, per the DNG spec.
     *
     * @return {x, y, width, height} clamped to the image.
     */
    public static int[] defaultCrop(int[] activeArea, int[] cropOrigin, int[] cropSize,
                                    int imageWidth, int imageHeight) {
        int areaX = 0;
        int areaY = 0;
        int areaWidth = imageWidth;
        int areaHeight = imageHeight;
        if (activeArea != null && activeArea.length >= 4) {
            // ActiveArea is {top, left, bottom, right}.
            int top = activeArea[0];
            int left = activeArea[1];
            int bottom = activeArea[2];
            int right = activeArea[3];
            if (right > left && bottom > top) {
                areaX = left;
                areaY = top;
                areaWidth = right - left;
                areaHeight = bottom - top;
            }
        }

        int x = cropOrigin != null && cropOrigin.length >= 2 ? cropOrigin[0] : areaX;
        int y = cropOrigin != null && cropOrigin.length >= 2 ? cropOrigin[1] : areaY;
        int width = cropSize != null && cropSize.length >= 2 ? cropSize[0] : areaWidth;
        int height = cropSize != null && cropSize.length >= 2 ? cropSize[1] : areaHeight;

        if (x < 0) {
            width += x;
            x = 0;
        }
        if (y < 0) {
            height += y;
            y = 0;
        }
        if (x >= imageWidth || y >= imageHeight || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid DNG crop " + x + "," + y
                    + " " + width + "x" + height + " for image " + imageWidth + "x" + imageHeight);
        }

        width = Math.min(width, imageWidth - x);
        height = Math.min(height, imageHeight - y);
        return new int[]{x, y, width, height};
    }

    /**
     * Derives the camera-space neutral (green = 1) from an AsShotWhiteXY
     * chromaticity and the DNG ColorMatrix1 (XYZ to camera).
     *
     * @return {r, 1, b}, or null when the input is not usable.
     */
    public static float[] neutralFromWhiteXY(float x, float y, float[] colorMatrix) {
        if (!(y > 0f) || colorMatrix == null || colorMatrix.length < 9) {
            return null;
        }
        float capitalX = x / y;
        float capitalY = 1f;
        float capitalZ = (1f - x - y) / y;

        float r = colorMatrix[0] * capitalX + colorMatrix[1] * capitalY + colorMatrix[2] * capitalZ;
        float g = colorMatrix[3] * capitalX + colorMatrix[4] * capitalY + colorMatrix[5] * capitalZ;
        float b = colorMatrix[6] * capitalX + colorMatrix[7] * capitalY + colorMatrix[8] * capitalZ;

        if (!(g > 0f) || !isFinite(r) || !isFinite(b)) {
            return null;
        }
        r /= g;
        b /= g;
        if (!(r > 0f) || !(b > 0f)) {
            return null;
        }
        return new float[]{r, 1f, b};
    }

    private static boolean isFinite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }
}
