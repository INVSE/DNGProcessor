package amirz.dngprocessor.parser;

/**
 * Expands uncompressed CFA strips into the little-endian 16-bit buffer the
 * pipeline uploads as a texture.
 *
 * <p>DNG permits 8-bit samples, optionally with a {@code LinearizationTable}
 * that maps each stored value to a 16-bit linear value. Packed 12-bit samples
 * follow TIFF 6.0 "Packed 12-bit": samples are a most-significant-bits-first
 * stream, two per three bytes, and every row starts on a byte boundary (the
 * padding bits at the end of an odd-width row are discarded, as in dcraw's
 * {@code packed_load_raw}). The original parser assumed every uncompressed
 * sample was 16-bit and copied strip bytes verbatim, which corrupted 8-bit
 * files such as the Leica M8 DNG.</p>
 */
final class UncompressedReader {
    private UncompressedReader() {
    }

    static byte[] read(byte[] src, int base, int limit,
                       int[] stripOffsets, int[] stripByteCounts,
                       int width, int height, int rowsPerStrip,
                       int bitsPerSample, int[] linearizationTable) {
        if (bitsPerSample != 8 && bitsPerSample != 12 && bitsPerSample != 16) {
            throw new ParseException("Uncompressed " + bitsPerSample
                    + "-bit CFA data is not supported");
        }
        if (stripOffsets.length != stripByteCounts.length || stripOffsets.length == 0) {
            throw new ParseException("Invalid uncompressed strip table");
        }

        int bytesPerSample = bitsPerSample / 8;
        int rowBytes = bitsPerSample == 12
                ? (width * 12 + 7) / 8
                : width * bytesPerSample;
        int rows = rowsPerStrip > 0 && rowsPerStrip < height ? rowsPerStrip : height;

        long outputBytes = (long) width * height * 2;
        if (outputBytes > Integer.MAX_VALUE - 8) {
            throw new ParseException("Image is too large to decode: " + width + "x" + height);
        }
        byte[] out = new byte[(int) outputBytes];

        int row0 = 0;
        for (int i = 0; i < stripOffsets.length && row0 < height; i++) {
            int offset = stripOffsets[i];
            int byteCount = stripByteCounts[i];
            int start = base + offset;
            int stop = start + byteCount;
            if (offset < 0 || byteCount <= 0 || start < base || stop > limit) {
                throw new ParseException("Uncompressed strip " + i
                        + " lies outside the image data");
            }

            int stripRows = Math.min(rows, height - row0);
            if (byteCount < stripRows * rowBytes) {
                throw new ParseException("Uncompressed strip " + i + " is too short: "
                        + byteCount + " bytes for " + stripRows + " rows of " + rowBytes);
            }

            for (int r = 0; r < stripRows; r++) {
                int srcRow = start + r * rowBytes;
                int dstRow = (row0 + r) * width * 2;
                if (bitsPerSample == 16 && linearizationTable == null) {
                    System.arraycopy(src, srcRow, out, dstRow, rowBytes);
                } else if (bitsPerSample == 12) {
                    copyPackedRow(src, srcRow, srcRow + rowBytes, out, dstRow,
                            width, linearizationTable);
                } else {
                    copyRow(src, srcRow, out, dstRow, width, bytesPerSample, linearizationTable);
                }
            }
            row0 += rows;
        }

        if (row0 < height) {
            throw new ParseException("Uncompressed strips cover only " + row0
                    + " of " + height + " rows");
        }
        return out;
    }

    /** Unpacks one 12-bit row: MSB first, two samples per three bytes. */
    private static void copyPackedRow(byte[] src, int start, int end,
                                      byte[] out, int dstRow, int width, int[] table) {
        int bit = 0;
        for (int x = 0; x < width; x++) {
            int at = start + (bit >>> 3);
            int shift = bit & 7;
            int hi = at < end ? src[at] & 0xFF : 0;
            int lo = at + 1 < end ? src[at + 1] & 0xFF : 0;
            int value = (((hi << 8) | lo) >>> (4 - shift)) & 0xFFF;
            if (table != null && value < table.length) {
                value = table[value];
            }
            int d = dstRow + x * 2;
            out[d] = (byte) value;
            out[d + 1] = (byte) (value >>> 8);
            bit += 12;
        }
    }

    private static void copyRow(byte[] src, int srcRow, byte[] out, int dstRow,
                                int width, int bytesPerSample, int[] table) {
        for (int x = 0; x < width; x++) {
            int value;
            if (bytesPerSample == 1) {
                value = src[srcRow + x] & 0xFF;
            } else {
                int p = srcRow + x * 2;
                value = (src[p] & 0xFF) | ((src[p + 1] & 0xFF) << 8);
            }
            if (table != null && value < table.length) {
                value = table[value];
            }
            int d = dstRow + x * 2;
            out[d] = (byte) value;
            out[d + 1] = (byte) (value >>> 8);
        }
    }
}
