/*
 * Lossless JPEG (ITU-T T.81 process 14, SOF3) decoder, as used by DNG files with
 * Compression = 7.
 *
 * Based on stevenswall/AutoDigNeGrader, app/src/main/java/amirz/dngprocessor/
 * parser/LosslessJpeg.java, commit 0283922 (LGPL-3.0).
 * Reworked for DNG Processor while porting:
 *   - canonical min-code/max-code Huffman decoding instead of four 65,536-entry
 *     lookahead tables per tile (those cost 256 KB each and were rebuilt for
 *     every tile);
 *   - restart intervals counted per MCU (one sample for lossless), so a restart
 *     marker may fall inside a row, not only on a row boundary;
 *   - strict validation of markers, precision, component count and block size,
 *     and ParseException on all malformed input instead of silent zeros;
 *   - point transform applied in int arithmetic, byte stuffing and EOI guarded;
 *   - no Android dependencies, so it is testable on the JVM.
 */

package amirz.dngprocessor.parser;

/**
 * Decoder for lossless JPEG (ITU-T T.81 process 14, SOF3).
 *
 * <p>The decoder accepts one interleaved scan whose component count matches the
 * frame header, which is the layout DNG uses for both strips and tiles. Output
 * samples are unsigned 16-bit values in row-major order, interleaved per pixel.
 * Reconstruction is modulo 2^16, exactly as T.81 specifies; values are not
 * clamped to the input precision.</p>
 */
final class LosslessJpeg {
    static final class Image {
        final int width;
        final int height;
        final int components;
        final int precision;
        final char[] samples;

        Image(int width, int height, int components, int precision, char[] samples) {
            this.width = width;
            this.height = height;
            this.components = components;
            this.precision = precision;
            this.samples = samples;
        }
    }

    private static final int MARKER_SOF3 = 0xC3;
    private static final int MARKER_DHT = 0xC4;
    private static final int MARKER_SOS = 0xDA;
    private static final int MARKER_EOI = 0xD9;
    private static final int MARKER_DRI = 0xDD;

    private static final int MAX_COMPONENTS = 4;
    private static final int MAX_TABLES = 4;

    private static final int[] MASKS = new int[17];
    static {
        for (int i = 1; i <= 16; i++) {
            MASKS[i] = (1 << i) - 1;
        }
    }

    private LosslessJpeg() {
    }

    static Image decode(byte[] data, int pos, int end) {
        return decode(data, pos, end, null);
    }

    /**
     * @param data  buffer holding the JPEG stream
     * @param pos   first byte of the stream (must be 0xFF 0xD8)
     * @param end   exclusive end of the stream
     * @param reuse optional destination for the decoded samples; reused when
     *              large enough. The returned image owns this array.
     */
    static Image decode(byte[] data, int pos, int end, char[] reuse) {
        if (data == null) {
            throw new ParseException("Lossless JPEG: no input data");
        }
        if (pos < 0 || end > data.length || end - pos < 2) {
            throw new ParseException("Lossless JPEG: truncated stream header");
        }
        if (u8(data, pos) != 0xFF || u8(data, pos + 1) != 0xD8) {
            throw new ParseException("Lossless JPEG: missing SOI marker");
        }

        HuffTable[] tables = new HuffTable[MAX_TABLES];
        int[] componentIds = new int[MAX_COMPONENTS];
        int precision = 0;
        int width = 0;
        int height = 0;
        int components = 0;
        int restartInterval = 0;

        pos += 2;

        while (true) {
            if (pos >= end) {
                throw new ParseException("Lossless JPEG: truncated before scan data");
            }
            if (u8(data, pos) != 0xFF) {
                throw new ParseException("Lossless JPEG: expected marker at offset " + pos);
            }
            // T.81 permits fill bytes (0xFF) before a marker.
            while (pos < end && u8(data, pos) == 0xFF) {
                pos++;
            }
            if (pos >= end) {
                throw new ParseException("Lossless JPEG: truncated marker");
            }
            int marker = u8(data, pos++);
            if (marker == 0x00) {
                throw new ParseException("Lossless JPEG: stuffed byte outside entropy data");
            }
            if (marker == MARKER_EOI) {
                throw new ParseException("Lossless JPEG: EOI before scan");
            }
            if (marker >= 0xD0 && marker <= 0xD7) {
                throw new ParseException("Lossless JPEG: restart marker outside scan");
            }

            if (end - pos < 2) {
                throw new ParseException("Lossless JPEG: truncated marker segment");
            }
            int length = u16(data, pos);
            if (length < 2 || pos + length > end) {
                throw new ParseException("Lossless JPEG: bad marker segment length " + length);
            }
            int seg = pos + 2;
            int segEnd = pos + length;

            switch (marker) {
                case MARKER_SOF3: {
                    if (segEnd - seg < 6) {
                        throw new ParseException("Lossless JPEG: short SOF3 segment");
                    }
                    precision = u8(data, seg);
                    height = u16(data, seg + 1);
                    width = u16(data, seg + 3);
                    components = u8(data, seg + 5);
                    if (precision < 2 || precision > 16) {
                        throw new ParseException("Lossless JPEG: invalid precision " + precision);
                    }
                    if (width == 0 || height == 0) {
                        throw new ParseException("Lossless JPEG: empty image "
                                + width + "x" + height);
                    }
                    if (components < 1 || components > MAX_COMPONENTS) {
                        throw new ParseException("Lossless JPEG: invalid component count "
                                + components);
                    }
                    if (segEnd - seg < 6 + 3 * components) {
                        throw new ParseException("Lossless JPEG: truncated SOF3 components");
                    }
                    for (int i = 0; i < components; i++) {
                        int at = seg + 6 + 3 * i;
                        componentIds[i] = u8(data, at);
                        int sampling = u8(data, at + 1);
                        if (sampling != 0x11) {
                            throw new ParseException("Lossless JPEG: unsupported sampling "
                                    + ((sampling >> 4) & 0x0F) + "x" + (sampling & 0x0F));
                        }
                    }
                    break;
                }
                case MARKER_DHT: {
                    int p = seg;
                    while (p < segEnd) {
                        if (segEnd - p < 17) {
                            throw new ParseException("Lossless JPEG: truncated Huffman table");
                        }
                        int tcTb = u8(data, p);
                        int tc = (tcTb >> 4) & 0x0F;
                        int tb = tcTb & 0x0F;
                        if (tb >= MAX_TABLES) {
                            throw new ParseException("Lossless JPEG: Huffman table id " + tb);
                        }
                        int[] bits = new int[17];
                        int count = 0;
                        for (int i = 1; i <= 16; i++) {
                            bits[i] = u8(data, p + i);
                            count += bits[i];
                        }
                        p += 17;
                        if (count > 256 || p + count > segEnd) {
                            throw new ParseException("Lossless JPEG: truncated Huffman values");
                        }
                        // Lossless JPEG uses DC tables only; AC tables are ignored.
                        if (tc == 0) {
                            tables[tb] = new HuffTable(bits, data, p, count);
                        }
                        p += count;
                    }
                    break;
                }
                case MARKER_DRI: {
                    if (length != 4) {
                        throw new ParseException("Lossless JPEG: bad DRI length " + length);
                    }
                    restartInterval = u16(data, seg);
                    break;
                }
                case MARKER_SOS: {
                    if (width == 0 || height == 0 || components == 0) {
                        throw new ParseException("Lossless JPEG: scan before SOF3");
                    }
                    if (segEnd - seg < 3) {
                        throw new ParseException("Lossless JPEG: truncated SOS");
                    }
                    int scans = u8(data, seg);
                    if (scans < 1 || scans > MAX_COMPONENTS) {
                        throw new ParseException("Lossless JPEG: invalid scan component count "
                                + scans);
                    }
                    if (segEnd - seg < 1 + 2 * scans + 3) {
                        throw new ParseException("Lossless JPEG: truncated SOS components");
                    }
                    if (scans != components) {
                        throw new ParseException("Lossless JPEG: non-interleaved scan "
                                + "(" + scans + " of " + components + " components)");
                    }
                    HuffTable[] scanTables = new HuffTable[scans];
                    for (int i = 0; i < scans; i++) {
                        int cs = u8(data, seg + 1 + 2 * i);
                        int tdTa = u8(data, seg + 2 + 2 * i);
                        if (cs != componentIds[i]) {
                            throw new ParseException("Lossless JPEG: scan component " + cs
                                    + " does not match frame component " + componentIds[i]);
                        }
                        int td = (tdTa >> 4) & 0x0F;
                        if (td >= MAX_TABLES || tables[td] == null) {
                            throw new ParseException("Lossless JPEG: missing Huffman table " + td);
                        }
                        scanTables[i] = tables[td];
                    }
                    int q = seg + 1 + 2 * scans;
                    int predictor = u8(data, q);
                    int se = u8(data, q + 1);
                    int ahAl = u8(data, q + 2);
                    int ah = (ahAl >> 4) & 0x0F;
                    int pt = ahAl & 0x0F;
                    if (predictor < 1 || predictor > 7) {
                        throw new ParseException("Lossless JPEG: invalid predictor " + predictor);
                    }
                    if (se != 0 || ah != 0) {
                        throw new ParseException("Lossless JPEG: not a sequential lossless scan");
                    }
                    if (pt >= precision) {
                        throw new ParseException("Lossless JPEG: point transform " + pt
                                + " exceeds precision " + precision);
                    }
                    return decodeScan(data, segEnd, end, width, height, components, precision,
                            predictor, pt, scanTables, restartInterval, reuse);
                }
                case 0xC0: case 0xC1: case 0xC2: case 0xC5: case 0xC6: case 0xC7:
                case 0xC9: case 0xCA: case 0xCB: case 0xCD: case 0xCE: case 0xCF:
                    throw new ParseException("Lossless JPEG: unsupported JPEG process SOF"
                            + (marker - 0xC0));
                default:
                    // APPn, COM, DQT and other segments carry nothing we need.
                    break;
            }

            pos = segEnd;
        }
    }

    private static Image decodeScan(byte[] data, int start, int end, int width, int height,
                                    int components, int precision, int predictor, int pt,
                                    HuffTable[] tables, int restartInterval, char[] reuse) {
        long total = (long) width * height * components;
        if (total > Integer.MAX_VALUE - 8) {
            throw new ParseException("Lossless JPEG: image too large (" + width + "x" + height
                    + "x" + components + ")");
        }
        int count = (int) total;
        char[] out = (reuse != null && reuse.length >= count) ? reuse : new char[count];

        int rowLen = width * components;
        int initial = 1 << (precision - pt - 1);
        // T.81 reconstructs modulo 2^16. For P < 16 a conforming stream never
        // exceeds P bits, so masking to P bits is a no-op there; it also bounds
        // encoders that wrap their differences at 2^P instead of 2^16.
        int sampleMask = (1 << precision) - 1;
        BitReader bits = new BitReader(data, start, end);

        int mcusUntilRestart = restartInterval;
        boolean firstPixel = true;
        boolean firstRow = true;
        int idx = 0;

        for (int y = 0; y < height; y++) {
            boolean restartedAtRowEnd = false;
            for (int x = 0; x < width; x++) {
                for (int c = 0; c < components; c++) {
                    int pred;
                    if (firstPixel) {
                        // T.81 H.1.2.1: first sample of the scan or of a restart
                        // interval, for every component, predicts 2^(P-Pt-1).
                        pred = initial;
                    } else if (firstRow) {
                        // Rest of the first line uses the one-dimensional
                        // horizontal predictor (Ra).
                        pred = x == 0 ? initial : out[idx - components];
                    } else if (x == 0) {
                        // Start of any other line: Rb (sample above).
                        pred = out[idx - rowLen];
                    } else {
                        int ra = out[idx - components];
                        int rb = out[idx - rowLen];
                        switch (predictor) {
                            case 2:
                                pred = rb;
                                break;
                            case 3:
                                pred = out[idx - rowLen - components];
                                break;
                            case 4:
                                pred = ra + rb - out[idx - rowLen - components];
                                break;
                            case 5:
                                pred = ra + ((rb - out[idx - rowLen - components]) >> 1);
                                break;
                            case 6:
                                pred = rb + ((ra - out[idx - rowLen - components]) >> 1);
                                break;
                            case 7:
                                pred = (ra + rb) >> 1;
                                break;
                            default:
                                pred = ra;
                                break;
                        }
                    }

                    int diff = decodeDifference(bits, tables[c]);
                    out[idx++] = (char) ((pred + diff) & sampleMask);
                }
                firstPixel = false;

                if (restartInterval > 0 && (y != height - 1 || x != width - 1)) {
                    if (--mcusUntilRestart == 0) {
                        bits.restart();
                        mcusUntilRestart = restartInterval;
                        firstPixel = true;
                        firstRow = true;
                        restartedAtRowEnd = x == width - 1;
                    }
                }
            }
            // The next row is only the "first line" of an interval when a
            // restart marker separated it from the previous row.
            firstRow = restartedAtRowEnd;
        }

        if (pt > 0) {
            for (int i = 0; i < count; i++) {
                out[i] = (char) ((out[i] << pt) & 0xFFFF);
            }
        }
        return new Image(width, height, components, precision, out);
    }

    private static int decodeDifference(BitReader bits, HuffTable table) {
        int s = bits.decodeSymbol(table);
        if (s == 0) {
            return 0;
        }
        if (s == 16) {
            // T.81 Table H.2: SSSS = 16 encodes -32768 with no magnitude bits.
            return -32768;
        }
        if (s > 16) {
            throw new ParseException("Lossless JPEG: invalid difference category " + s);
        }
        int v = bits.read(s);
        if (v < (1 << (s - 1))) {
            v -= (1 << s) - 1;
        }
        return v;
    }


    /**
     * Copies a flat decoded sample stream into a 16-bit little-endian image
     * buffer at the given block position.
     *
     * <p>DNG does not require the JPEG's own width/component split to match the
     * tile layout. A 256x256 one-sample-per-pixel tile can be coded as 128x256
     * with two interleaved components; the decoded samples still fill the tile
     * row by row. The stream is therefore wrapped at the tile row width, as
     * dcraw's lossless_dng_load_raw() does.</p>
     *
     * @return the number of samples written (padding beyond the visible area is
     *         skipped)
     * @throws ParseException if the stream cannot fill the block or is larger
     *                        than the block
     */
    static int copyBlockSamples(char[] samples, byte[] out, int imageWidth, int blockX, int blockY,
                                int blockWidth, int blockHeight, int visibleWidth,
                                int visibleHeight, int samplesPerPixel) {
        if (samplesPerPixel != 1) {
            throw new ParseException("Multicomponent DNG blocks are not supported");
        }
        int tileRowSamples = blockWidth * samplesPerPixel;
        long blockSamples = (long) tileRowSamples * blockHeight;
        if (samples.length > blockSamples) {
            throw new ParseException("Block decodes to " + samples.length
                    + " samples, more than " + blockSamples);
        }
        long neededSamples = (long) (visibleHeight - 1) * tileRowSamples
                + visibleWidth * samplesPerPixel;
        if (samples.length < neededSamples) {
            throw new ParseException("Block decodes to " + samples.length
                    + " samples, needs " + neededSamples + " to cover the image");
        }

        int copied = 0;
        for (int y = 0; y < visibleHeight; y++) {
            long source = (long) y * tileRowSamples;
            if (source >= samples.length) {
                break;
            }
            int count = (int) Math.min((long) visibleWidth * samplesPerPixel,
                    samples.length - source);
            int dest = ((blockY + y) * imageWidth + blockX) * samplesPerPixel * 2;
            for (int k = 0; k < count; k++) {
                char value = samples[(int) source + k];
                out[dest] = (byte) value;
                out[dest + 1] = (byte) (value >> 8);
                dest += 2;
            }
            copied += count;
        }
        return copied;
    }

    /**
     * Canonical Huffman table. Codes up to 8 bits are answered from a 256-entry
     * fast table; longer codes fall back to the canonical min/max search. Total
     * footprint is about 2 KB per table instead of 256 KB for a 16-bit LUT.
     */
    private static final class HuffTable {
        final int[] minCode = new int[17];
        final int[] maxCode = new int[17];
        final int[] valPtr = new int[17];
        final int[] values;
        final int[] fast = new int[256];

        HuffTable(int[] counts, byte[] data, int valuePos, int valueCount) {
            values = new int[valueCount];
            for (int i = 0; i < valueCount; i++) {
                values[i] = u8(data, valuePos + i);
            }
            int code = 0;
            int k = 0;
            for (int len = 1; len <= 16; len++) {
                int n = counts[len];
                maxCode[len] = -1;
                if (n > 0) {
                    if (code + n > (1 << len)) {
                        throw new ParseException("Lossless JPEG: oversubscribed Huffman table");
                    }
                    valPtr[len] = k;
                    minCode[len] = code;
                    maxCode[len] = code + n - 1;
                    code += n;
                    k += n;
                }
                code <<= 1;
            }

            for (int len = 1; len <= 8; len++) {
                int n = counts[len];
                for (int i = 0; i < n; i++) {
                    int symbol = values[valPtr[len] + i];
                    int prefix = (minCode[len] + i) << (8 - len);
                    int repeat = 1 << (8 - len);
                    int entry = (len << 8) | symbol;
                    for (int j = 0; j < repeat; j++) {
                        fast[prefix + j] = entry;
                    }
                }
            }
        }
    }

    private static final class BitReader {
        private final byte[] data;
        private final java.nio.ByteBuffer bufferView;
        private final int end;
        private int pos;
        private long buffer;
        private int bits;

        BitReader(byte[] data, int pos, int end) {
            this.data = data;
            this.bufferView = java.nio.ByteBuffer.wrap(data);
            this.pos = pos;
            this.end = end;
        }

        private void fill() {
            while (bits <= 56) {
                // Fast path: eight bytes with no 0xFF can be appended in one step.
                if (pos + 8 <= end) {
                    long w = bufferView.getLong(pos);
                    long x = w ^ -1L;
                    if (((x - 0x0101010101010101L) & ~x & 0x8080808080808080L) == 0) {
                        int take = (64 - bits) & ~7;
                        if (take == 64) {
                            buffer = w;
                        } else {
                            buffer = (buffer << take) | (w >>> (64 - take));
                        }
                        bits += take;
                        pos += take >> 3;
                        continue;
                    }
                }
                if (pos >= end) {
                    return;
                }
                int b = data[pos] & 0xFF;
                if (b == 0xFF) {
                    if (pos + 1 >= end) {
                        return;
                    }
                    if ((data[pos + 1] & 0xFF) != 0x00) {
                        // Marker: entropy-coded data ends here.
                        return;
                    }
                    pos += 2;
                } else {
                    pos++;
                }
                buffer = (buffer << 8) | b;
                bits += 8;
            }
        }

        int read(int n) {
            if (bits < n) {
                fill();
                if (bits < n) {
                    throw new ParseException("Lossless JPEG: truncated entropy-coded data");
                }
            }
            bits -= n;
            return (int) ((buffer >>> bits) & MASKS[n]);
        }

        int decodeSymbol(HuffTable table) {
            if (bits < 16) {
                fill();
            }
            if (bits >= 8) {
                int entry = table.fast[(int) ((buffer >>> (bits - 8)) & 0xFF)];
                if (entry != 0) {
                    bits -= entry >> 8;
                    return entry & 0xFF;
                }
            }
            int available = bits < 16 ? bits : 16;
            int shortest = bits >= 8 ? 9 : 1;
            for (int len = shortest; len <= available; len++) {
                int code = (int) ((buffer >>> (bits - len)) & MASKS[len]);
                int max = table.maxCode[len];
                if (max >= 0 && code <= max) {
                    bits -= len;
                    return table.values[table.valPtr[len] + code - table.minCode[len]];
                }
            }
            if (bits >= 16) {
                throw new ParseException("Lossless JPEG: invalid Huffman code");
            }
            throw new ParseException("Lossless JPEG: truncated entropy-coded data");
        }

        void restart() {
            // Restart markers are byte-aligned. Any remaining bits in the
            // buffer belong to the padding of the previous partial byte.
            bits = 0;
            buffer = 0;
            while (pos + 1 < end && (data[pos] & 0xFF) == 0xFF
                    && (data[pos + 1] & 0xFF) == 0xFF) {
                pos++;
            }
            if (pos + 1 >= end || (data[pos] & 0xFF) != 0xFF) {
                throw new ParseException("Lossless JPEG: expected restart marker");
            }
            int marker = data[pos + 1] & 0xFF;
            if (marker < 0xD0 || marker > 0xD7) {
                throw new ParseException("Lossless JPEG: expected restart marker, found 0xFF"
                        + Integer.toHexString(marker));
            }
            pos += 2;
        }
    }

    private static int u8(byte[] data, int i) {
        return data[i] & 0xFF;
    }

    private static int u16(byte[] data, int i) {
        return ((data[i] & 0xFF) << 8) | (data[i + 1] & 0xFF);
    }
}
