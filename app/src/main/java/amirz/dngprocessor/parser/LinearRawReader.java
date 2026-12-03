package amirz.dngprocessor.parser;

/**
 * Expands uncompressed LinearRaw samples (PhotometricInterpretation 34892) into
 * the little-endian 16-bit interleaved buffer the pipeline uploads as a
 * three-channel texture.
 *
 * <p>Unlike CFA data, LinearRaw pixels already carry one sample per colour
 * channel, stored interleaved in file order. The same block grid as the lossless
 * JPEG reader applies: strips are one full-width column of blocks, tiles are a
 * regular grid of TileWidth x TileLength blocks whose last row and column are
 * padded to the full tile size and must be cropped here.</p>
 *
 * <p>Only 8-bit and 16-bit samples are accepted. Packed 12-bit LinearRaw is
 * rare and its packing is not pinned down by the DNG spec; rejecting it is
 * better than silently mis-striding the image. A {@code LinearizationTable},
 * when present, maps every stored sample value.</p>
 */
final class LinearRawReader {
    /** Channels the pipeline understands for LinearRaw. */
    static final int CHANNELS = 3;

    private LinearRawReader() {
    }

    /**
     * Validates the DNG SamplesPerPixel tag for a LinearRaw image.
     *
     * @throws ParseException when the sample count is not RGB
     */
    static void checkSamplesPerPixel(int samplesPerPixel) {
        if (samplesPerPixel == CHANNELS) {
            return;
        }
        if (samplesPerPixel == 4) {
            throw new ParseException("LinearRaw with SamplesPerPixel=4 is CMYK, not RGB; "
                    + "CMYK DNGs are not supported");
        }
        throw new ParseException("LinearRaw with SamplesPerPixel=" + samplesPerPixel
                + " is not supported (expected 3, RGB)");
    }

    static byte[] read(byte[] src, int base, int limit,
                       int[] offsets, int[] byteCounts,
                       int width, int height,
                       int blockWidth, int blockHeight,
                       int samplesPerPixel, int bitsPerSample, int[] linearizationTable) {
        checkSamplesPerPixel(samplesPerPixel);
        if (bitsPerSample != 8 && bitsPerSample != 16) {
            throw new ParseException("Uncompressed LinearRaw " + bitsPerSample
                    + "-bit data is not supported");
        }
        if (offsets.length != byteCounts.length || offsets.length == 0) {
            throw new ParseException("Invalid LinearRaw block table");
        }
        if (blockWidth <= 0 || blockHeight <= 0 || width <= 0 || height <= 0) {
            throw new ParseException("Invalid LinearRaw size " + width + "x" + height
                    + " in blocks of " + blockWidth + "x" + blockHeight);
        }

        int bytesPerSample = bitsPerSample / 8;
        long rowBytesLong = (long) blockWidth * samplesPerPixel * bytesPerSample;
        if (rowBytesLong > Integer.MAX_VALUE) {
            throw new ParseException("LinearRaw block row is too large");
        }
        int rowBytes = (int) rowBytesLong;

        int blocksAcross = (width + blockWidth - 1) / blockWidth;
        int blocksDown = (height + blockHeight - 1) / blockHeight;
        long expectedBlocks = (long) blocksAcross * blocksDown;
        if (expectedBlocks != offsets.length) {
            throw new ParseException("Block grid " + blocksAcross + "x" + blocksDown
                    + " does not match " + offsets.length + " blocks of image data");
        }

        long outputBytes = (long) width * height * samplesPerPixel * 2;
        if (outputBytes > Integer.MAX_VALUE - 8) {
            throw new ParseException("Image is too large to decode: " + width + "x" + height);
        }
        byte[] out = new byte[(int) outputBytes];

        for (int i = 0; i < offsets.length; i++) {
            int offset = offsets[i];
            int byteCount = byteCounts[i];
            int start = base + offset;
            int stop = start + byteCount;
            if (offset < 0 || byteCount <= 0 || start < base || stop > limit) {
                throw new ParseException("LinearRaw block " + i
                        + " lies outside the image data");
            }

            int bx = (i % blocksAcross) * blockWidth;
            int by = (i / blocksAcross) * blockHeight;
            int needWidth = Math.min(blockWidth, width - bx);
            int needHeight = Math.min(blockHeight, height - by);
            if (byteCount < needHeight * rowBytes) {
                throw new ParseException("LinearRaw block " + i + " is too short: "
                        + byteCount + " bytes for " + needHeight + " rows of " + rowBytes);
            }

            int rowSamples = needWidth * samplesPerPixel;
            for (int r = 0; r < needHeight; r++) {
                int srcRow = start + r * rowBytes;
                int dstRow = ((by + r) * width + bx) * samplesPerPixel * 2;
                if (bitsPerSample == 16 && linearizationTable == null) {
                    System.arraycopy(src, srcRow, out, dstRow, rowSamples * 2);
                } else {
                    copyRow(src, srcRow, out, dstRow, rowSamples, bytesPerSample,
                            linearizationTable);
                }
            }
        }

        return out;
    }

    private static void copyRow(byte[] src, int srcRow, byte[] out, int dstRow,
                                int samples, int bytesPerSample, int[] table) {
        for (int s = 0; s < samples; s++) {
            int value = bytesPerSample == 1
                    ? src[srcRow + s] & 0xFF
                    : (src[srcRow + s * 2] & 0xFF) | ((src[srcRow + s * 2 + 1] & 0xFF) << 8);
            if (table != null && value < table.length) {
                value = table[value];
            }
            int d = dstRow + s * 2;
            out[d] = (byte) value;
            out[d + 1] = (byte) (value >>> 8);
        }
    }
}
