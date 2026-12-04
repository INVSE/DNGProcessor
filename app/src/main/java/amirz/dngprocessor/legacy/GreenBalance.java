package amirz.dngprocessor.legacy;

import java.util.Arrays;

/**
 * Estimates and stores the per-position G1/G2 sensitivity ratio of a Bayer
 * sensor before demosaic.
 *
 * <p>On some sensors the two green sites do not have the same response. The
 * difference is smooth across the frame (lens shading and pixel geometry), so
 * a single global multiplier is wrong; a small low-resolution map is enough.
 * The map stores {@code G1 / G2}; the shader applies {@code 1/sqrt(r)} to G1
 * and {@code sqrt(r)} to G2, which keeps the mean green level unchanged.</p>
 *
 * <p>The estimator only looks at locally flat patches. A tile without enough
 * flat samples borrows from its neighbours; the final map is smoothed. Images
 * whose median imbalance is below one percent return {@code null}, so a
 * balanced sensor keeps the untouched v5 output.</p>
 */
public final class GreenBalance {
    public static final int TILE_WIDTH = 32;
    public static final int TILE_HEIGHT = 24;

    private static final int HIST_BINS = 128;
    private static final float HIST_MIN = 0.80f;
    private static final float HIST_MAX = 1.20f;
    private static final int MIN_FLAT_SAMPLES = 8;
    private static final float MAX_LOCAL_RANGE = 0.06f;
    private static final float MAX_CORRECTION = 0.15f;
    private static final float APPLY_THRESHOLD = 0.01f;
    private static final int FILL_PASSES = 16;
    private static final int SMOOTH_PASSES = 2;

    /** A low-resolution map of G1/G2 ratios, row-major. */
    public static final class Map {
        public final int width;
        public final int height;
        public final float[] ratios;
        public final float medianRatio;

        Map(int width, int height, float[] ratios, float medianRatio) {
            this.width = width;
            this.height = height;
            this.ratios = ratios;
            this.medianRatio = medianRatio;
        }
    }

    private GreenBalance() {
    }

    /**
     * @param raw       little-endian 16-bit CFA samples
     * @param width     raw image width
     * @param height    raw image height
     * @param cfa       four CFA values in TIFF order (0=R, 1=G, 2=B)
     * @param black     four black levels in the same order, or null
     * @param whiteLevel sensor white level, used to ignore clipped samples
     * @return a ratio map, or null when the sensor is balanced or the CFA is
     *         not a supported Bayer layout
     */
    public static Map analyze(byte[] raw, int width, int height, byte[] cfa,
                              int[] black, int whiteLevel) {
        if (raw == null || width < 4 || height < 4 || cfa == null || cfa.length < 4
                || raw.length < (long) width * height * 2) {
            return null;
        }

        // Two greens on the same diagonal: GRBG/GBRG. Otherwise RGGB/BGGR.
        boolean greenEvenEven = cfa[0] == 1 && cfa[3] == 1;
        boolean greenOddEven = cfa[1] == 1 && cfa[2] == 1;
        if (greenEvenEven == greenOddEven) {
            return null;
        }

        int tilesX = (width + TILE_WIDTH - 1) / TILE_WIDTH;
        int tilesY = (height + TILE_HEIGHT - 1) / TILE_HEIGHT;
        int tileCount = tilesX * tilesY;
        if (tileCount <= 0) {
            return null;
        }

        short[] flatHist = new short[tileCount * HIST_BINS];
        short[] allHist = new short[tileCount * HIST_BINS];
        int[] flatCount = new int[tileCount];

        int xStart = greenEvenEven ? 2 : 1;
        // A 32x24 tile still gets 48 samples with this stride; the map is
        // smoothed afterwards, so a quarter of the green sites is plenty and
        // keeps the one-off analysis well below the render time.
        for (int y = 2; y < height - 1; y += 4) {
            for (int x = xStart; x < width - 1; x += 4) {
                int g1 = sample(raw, width, x, y) - blackAt(black, x, y);
                int g2a = sample(raw, width, x - 1, y - 1) - blackAt(black, x - 1, y - 1);
                int g2b = sample(raw, width, x + 1, y - 1) - blackAt(black, x + 1, y - 1);
                int g2c = sample(raw, width, x - 1, y + 1) - blackAt(black, x - 1, y + 1);
                int g2d = sample(raw, width, x + 1, y + 1) - blackAt(black, x + 1, y + 1);
                if (g1 <= 0 || g2a <= 0 || g2b <= 0 || g2c <= 0 || g2d <= 0) {
                    continue;
                }
                if (whiteLevel > 0 && (g1 >= whiteLevel - 2 || g2a >= whiteLevel - 2
                        || g2b >= whiteLevel - 2 || g2c >= whiteLevel - 2
                        || g2d >= whiteLevel - 2)) {
                    continue;
                }
                int sum = g2a + g2b + g2c + g2d;
                float ratio = (4f * g1) / sum;
                if (ratio < HIST_MIN || ratio >= HIST_MAX) {
                    continue;
                }
                int tile = (y / TILE_HEIGHT) * tilesX + (x / TILE_WIDTH);
                int bin = (int) ((ratio - HIST_MIN) * (HIST_BINS / (HIST_MAX - HIST_MIN)));
                if (bin < 0) bin = 0;
                if (bin >= HIST_BINS) bin = HIST_BINS - 1;
                add(allHist, tile * HIST_BINS + bin);

                // Flatness is a property of the scene, not of the G1/G2
                // difference: judge it from the four second-green samples.
                int min = Math.min(Math.min(g2a, g2b), Math.min(g2c, g2d));
                int max = Math.max(Math.max(g2a, g2b), Math.max(g2c, g2d));
                int mean = sum / 4;
                if (max - min <= MAX_LOCAL_RANGE * Math.max(1, mean) + 2) {
                    add(flatHist, tile * HIST_BINS + bin);
                    flatCount[tile]++;
                }
            }
        }

        float[] ratios = new float[tileCount];
        boolean[] valid = new boolean[tileCount];
        int validCount = 0;
        for (int tile = 0; tile < tileCount; tile++) {
            boolean useFlat = flatCount[tile] >= MIN_FLAT_SAMPLES;
            float ratio = median(useFlat ? flatHist : allHist, tile);
            if (!Float.isNaN(ratio)) {
                ratios[tile] = clamp(ratio, 1f - MAX_CORRECTION, 1f + MAX_CORRECTION);
                valid[tile] = true;
                validCount++;
            }
        }
        if (validCount == 0) {
            return null;
        }

        fillHoles(ratios, valid, tilesX, tilesY);
        float fallback = median(ratios, valid);
        for (int i = 0; i < ratios.length; i++) {
            if (!valid[i]) {
                ratios[i] = fallback;
            }
        }
        smooth(ratios, tilesX, tilesY);

        float median = median(ratios);
        float deviation = 0f;
        for (float ratio : ratios) {
            deviation += Math.abs(ratio - 1f);
        }
        deviation /= ratios.length;
        if (Math.abs(median - 1f) < APPLY_THRESHOLD && deviation < APPLY_THRESHOLD) {
            return null;
        }
        return new Map(tilesX, tilesY, ratios, median);
    }

    private static int sample(byte[] raw, int width, int x, int y) {
        int off = (y * width + x) * 2;
        return (raw[off] & 0xFF) | ((raw[off + 1] & 0xFF) << 8);
    }

    private static int blackAt(int[] black, int x, int y) {
        if (black == null || black.length < 4) {
            return 0;
        }
        return black[(x & 1) | ((y & 1) << 1)];
    }

    private static void add(short[] hist, int index) {
        if (hist[index] < Short.MAX_VALUE) {
            hist[index]++;
        }
    }

    private static float median(short[] hist, int tile) {
        int base = tile * HIST_BINS;
        int total = 0;
        for (int i = 0; i < HIST_BINS; i++) {
            total += hist[base + i];
        }
        if (total == 0) {
            return Float.NaN;
        }
        int half = (total + 1) / 2;
        int cumulative = 0;
        for (int i = 0; i < HIST_BINS; i++) {
            cumulative += hist[base + i];
            if (cumulative >= half) {
                return HIST_MIN + (i + 0.5f) * (HIST_MAX - HIST_MIN) / HIST_BINS;
            }
        }
        return Float.NaN;
    }

    private static float median(float[] values) {
        float[] copy = Arrays.copyOf(values, values.length);
        Arrays.sort(copy);
        int n = copy.length;
        if (n == 0) {
            return 1f;
        }
        return n % 2 == 1 ? copy[n / 2] : (copy[n / 2 - 1] + copy[n / 2]) * 0.5f;
    }

    private static float median(float[] values, boolean[] valid) {
        int count = 0;
        for (boolean value : valid) {
            if (value) {
                count++;
            }
        }
        if (count == 0) {
            return 1f;
        }
        float[] copy = new float[count];
        int at = 0;
        for (int i = 0; i < values.length; i++) {
            if (valid[i]) {
                copy[at++] = values[i];
            }
        }
        Arrays.sort(copy);
        return count % 2 == 1 ? copy[count / 2] : (copy[count / 2 - 1] + copy[count / 2]) * 0.5f;
    }

    private static void fillHoles(float[] ratios, boolean[] valid, int tilesX, int tilesY) {
        for (int pass = 0; pass < FILL_PASSES; pass++) {
            boolean changed = false;
            for (int y = 0; y < tilesY; y++) {
                for (int x = 0; x < tilesX; x++) {
                    int index = y * tilesX + x;
                    if (valid[index]) {
                        continue;
                    }
                    float sum = 0f;
                    int count = 0;
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = x + dx;
                            int ny = y + dy;
                            if (nx < 0 || ny < 0 || nx >= tilesX || ny >= tilesY) {
                                continue;
                            }
                            int neighbour = ny * tilesX + nx;
                            if (valid[neighbour]) {
                                sum += ratios[neighbour];
                                count++;
                            }
                        }
                    }
                    if (count > 0) {
                        ratios[index] = sum / count;
                        valid[index] = true;
                        changed = true;
                    }
                }
            }
            if (!changed) {
                break;
            }
        }
    }

    private static void smooth(float[] ratios, int tilesX, int tilesY) {
        float[] source = Arrays.copyOf(ratios, ratios.length);
        for (int pass = 0; pass < SMOOTH_PASSES; pass++) {
            for (int y = 0; y < tilesY; y++) {
                for (int x = 0; x < tilesX; x++) {
                    float sum = 0f;
                    int count = 0;
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = x + dx;
                            int ny = y + dy;
                            if (nx < 0 || ny < 0 || nx >= tilesX || ny >= tilesY) {
                                continue;
                            }
                            sum += source[ny * tilesX + nx];
                            count++;
                        }
                    }
                    ratios[y * tilesX + x] = sum / count;
                }
            }
            System.arraycopy(ratios, 0, source, 0, ratios.length);
        }
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
