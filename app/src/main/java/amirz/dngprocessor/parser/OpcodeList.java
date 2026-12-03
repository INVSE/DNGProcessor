package amirz.dngprocessor.parser;

import java.util.ArrayList;
import java.util.List;

/**
 * DNG opcode lists, DNG 1.4 chapter 7 ("Opcode List Processing").
 *
 * <p>The container is big-endian regardless of the TIFF byte order: a uint32
 * opcode count, then for every opcode a 16-byte header (id, version, flags,
 * size) and {@code size} bytes of parameters. Reading it with the file byte
 * order turns the first count into 0x04000000 (the "16777216 opcodes" a naive
 * checker reports) and rejects every real file.</p>
 *
 * <p>Opcodes are applied in the order they appear. Values are transformed in
 * the sensor's linear reference range: a stored sample is converted with
 * {@code (v - blackLevel) / (whiteLevel - blackLevel)}, the opcode runs on
 * that value, and the result is converted back. The identity fast path skips
 * the whole list, so a file whose opcodes cancel out decodes byte-for-byte as
 * before.</p>
 */
public final class OpcodeList {
    /** Flags bit 0: a reader may ignore the opcode. */
    public static final int FLAG_OPTIONAL = 1;

    private static final int ID_WARP_RECTILINEAR = 1;
    private static final int ID_WARP_FISHEYE = 2;
    private static final int ID_FIX_VIGNETTE_RADIAL = 3;
    private static final int ID_FIX_BAD_PIXELS_CONSTANT = 4;
    private static final int ID_FIX_BAD_PIXELS_LIST = 5;
    private static final int ID_TRIM_BOUNDS = 6;
    private static final int ID_MAP_TABLE = 7;
    private static final int ID_MAP_POLYNOMIAL = 8;
    private static final int ID_GAIN_MAP = 9;
    private static final int ID_DELTA_PER_ROW = 10;
    private static final int ID_DELTA_PER_COLUMN = 11;
    private static final int ID_SCALE_PER_ROW = 12;
    private static final int ID_SCALE_PER_COLUMN = 13;
    private static final int ID_WARP_RECTILINEAR2 = 14;

    private static final int MAX_OPCODES = 4096;
    private static final int MAX_MAP_POINTS = 4096;

    private final Op[] mOps;

    private OpcodeList(Op[] ops) {
        mOps = ops;
    }

    public boolean isEmpty() {
        return mOps.length == 0;
    }

    /** True when the list cannot change any sample. */
    public boolean isIdentity() {
        for (Op op : mOps) {
            if (!op.isIdentity()) {
                return false;
            }
        }
        return true;
    }

    /** Opcode ids present in the list, for logging, e.g. {@code "1,3,9"}. */
    public String ids() {
        StringBuilder sb = new StringBuilder();
        for (Op op : mOps) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(op.id());
        }
        return sb.toString();
    }

    /** Ids that this build parses but does not apply. */
    public String unsupportedIds() {
        StringBuilder sb = new StringBuilder();
        for (Op op : mOps) {
            if (!op.supported() && !op.isIdentity()) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(op.id());
            }
        }
        return sb.toString();
    }

    /**
     * Applies the list to a little-endian 16-bit CFA buffer in place.
     *
     * @param blackLevel four black levels in CFA plane order, or null for zero
     */
    public void apply(byte[] buffer, int width, int height,
                      int[] blackLevel, int whiteLevel, boolean applyGainMap) {
        if (isIdentity() || buffer.length < width * height * 2) {
            return;
        }
        Level level = new Level(buffer, width, height, blackLevel, whiteLevel);
        for (Op op : mOps) {
            if (!op.isIdentity() && op.supported()
                    && (applyGainMap || op.id() != ID_GAIN_MAP)) {
                op.apply(level);
            }
        }
    }

    // ------------------------------------------------------------------ parsing

    public static OpcodeList parse(byte[] data) {
        if (data == null) {
            return new OpcodeList(new Op[0]);
        }
        Reader reader = new Reader(data);
        long count = reader.u32();
        if (count > MAX_OPCODES) {
            throw new ParseException("Implausible opcode count " + count);
        }
        List<Op> ops = new ArrayList<Op>((int) count);
        for (int i = 0; i < count; i++) {
            ops.add(parseOp(reader));
        }
        if (reader.remaining() != 0) {
            throw new ParseException("Opcode list has " + reader.remaining()
                    + " trailing bytes");
        }
        return new OpcodeList(ops.toArray(new Op[0]));
    }

    private static Op parseOp(Reader reader) {
        long id = reader.u32();
        long version = reader.u32();
        long flags = reader.u32();
        long size = reader.u32();
        Reader params = reader.slice(size);
        Op op;
        boolean skipParams = false;
        switch ((int) id) {
            case ID_WARP_RECTILINEAR:
                op = WarpRectilinear.parse(params);
                break;
            case ID_WARP_FISHEYE:
            case ID_WARP_RECTILINEAR2:
            case ID_TRIM_BOUNDS:
                op = new Unsupported(id, "opcode not applied");
                skipParams = true;
                break;
            case ID_FIX_VIGNETTE_RADIAL:
                op = Vignette.parse(params);
                break;
            case ID_FIX_BAD_PIXELS_CONSTANT:
                op = BadPixelsConstant.parse(params);
                break;
            case ID_FIX_BAD_PIXELS_LIST:
                op = BadPixelsList.parse(params);
                break;
            case ID_MAP_TABLE:
                op = MapTable.parse(params);
                break;
            case ID_MAP_POLYNOMIAL:
                op = MapPolynomial.parse(params);
                break;
            case ID_GAIN_MAP:
                op = GainMap.parse(params);
                break;
            case ID_DELTA_PER_ROW:
                op = LineTable.parseRow(params, false);
                break;
            case ID_DELTA_PER_COLUMN:
                op = LineTable.parseColumn(params, false);
                break;
            case ID_SCALE_PER_ROW:
                op = LineTable.parseRow(params, true);
                break;
            case ID_SCALE_PER_COLUMN:
                op = LineTable.parseColumn(params, true);
                break;
            default:
                if ((flags & FLAG_OPTIONAL) == 0) {
                    throw new ParseException("Unknown required DNG opcode " + id
                            + " (version " + version + ")");
                }
                op = new Unsupported(id, "unknown optional opcode");
                skipParams = true;
                break;
        }
        if (skipParams) {
            params.skipAll();
        }
        if (params.remaining() != 0) {
            throw new ParseException("Opcode " + id + " has " + params.remaining()
                    + " unused parameter bytes");
        }
        return op;
    }

    // ------------------------------------------------------------------ geometry

    /** Opcode area: pixel rectangle, CFA plane window and the step of the map. */
    static final class Area {
        int top;
        int left;
        int bottom;
        int right;
        int plane;
        int planes;
        int rowPitch;
        int colPitch;

        static Area parse(Reader in) {
            Area a = new Area();
            a.top = (int) in.u32();
            a.left = (int) in.u32();
            a.bottom = (int) in.u32();
            a.right = (int) in.u32();
            a.plane = (int) in.u32();
            a.planes = (int) in.u32();
            a.rowPitch = (int) in.u32();
            a.colPitch = (int) in.u32();
            if (a.planes < 1 || a.rowPitch < 1 || a.colPitch < 1) {
                throw new ParseException("DNG opcode area is invalid");
            }
            if (a.bottom < a.top || a.right < a.left) {
                throw new ParseException("DNG opcode area is inverted");
            }
            return a;
        }
    }

    /** Buffer accessors in linear reference units. */
    static final class Level {
        final byte[] buffer;
        final int width;
        final int height;
        final int[] black;
        final int white;

        Level(byte[] buffer, int width, int height, int[] black, int white) {
            this.buffer = buffer;
            this.width = width;
            this.height = height;
            this.black = black;
            this.white = white;
        }

        int plane(int x, int y) {
            return (x & 1) | ((y & 1) << 1);
        }

        float blackAt(int x, int y) {
            return black != null && black.length == 4 ? black[plane(x, y)] : 0;
        }

        float rangeAt(int x, int y) {
            float b = blackAt(x, y);
            float r = white - b;
            return r > 0 ? r : 1;
        }

        float readLinear(int x, int y) {
            int i = (y * width + x) * 2;
            int raw = (buffer[i] & 0xff) | ((buffer[i + 1] & 0xff) << 8);
            return (raw - blackAt(x, y)) / rangeAt(x, y);
        }

        void writeLinear(int x, int y, float value) {
            float v = value < 0 ? 0 : (value > 1 ? 1 : value);
            float raw = blackAt(x, y) + v * rangeAt(x, y);
            int out = Math.round(raw);
            if (out < 0) {
                out = 0;
            } else if (out > white) {
                out = white;
            }
            int i = (y * width + x) * 2;
            buffer[i] = (byte) out;
            buffer[i + 1] = (byte) (out >> 8);
        }
    }

    // ------------------------------------------------------------------ opcodes

    private interface Op {
        int id();

        boolean isIdentity();

        boolean supported();

        void apply(Level level);
    }

    private static final class Unsupported implements Op {
        private final long mId;
        private final String mReason;

        Unsupported(long id, String reason) {
            mId = id;
            mReason = reason;
        }

        @Override
        public int id() {
            return (int) mId;
        }

        @Override
        public boolean isIdentity() {
            return false;
        }

        @Override
        public boolean supported() {
            return false;
        }

        @Override
        public void apply(Level level) {
        }

        @Override
        public String toString() {
            return "opcode " + mId + " skipped: " + mReason;
        }
    }

    private static final class WarpRectilinear implements Op {
        private final double[][] mCoeffs;
        private final double mCx;
        private final double mCy;

        WarpRectilinear(double[][] coeffs, double cx, double cy) {
            mCoeffs = coeffs;
            mCx = cx;
            mCy = cy;
        }

        static WarpRectilinear parse(Reader in) {
            long planes = in.u32();
            if (planes < 1 || planes > 4) {
                throw new ParseException("WarpRectilinear plane count " + planes);
            }
            double[][] coeffs = new double[(int) planes][];
            for (int i = 0; i < planes; i++) {
                coeffs[i] = new double[] {
                        in.f64(), in.f64(), in.f64(), in.f64(), in.f64(), in.f64()
                };
            }
            return new WarpRectilinear(coeffs, in.f64(), in.f64());
        }

        @Override
        public int id() {
            return ID_WARP_RECTILINEAR;
        }

        @Override
        public boolean isIdentity() {
            for (double[] c : mCoeffs) {
                if (c[0] != 1.0 || c[1] != 0.0 || c[2] != 0.0 || c[3] != 0.0
                        || c[4] != 0.0 || c[5] != 0.0) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean supported() {
            return false;
        }

        @Override
        public void apply(Level level) {
        }

        @Override
        public String toString() {
            return "WarpRectilinear planes=" + mCoeffs.length
                    + " centre=" + mCx + "," + mCy;
        }
    }

    private static final class Vignette implements Op {
        private final double[] mK;
        private final double mCx;
        private final double mCy;

        Vignette(double[] k, double cx, double cy) {
            mK = k;
            mCx = cx;
            mCy = cy;
        }

        static Vignette parse(Reader in) {
            double[] k = new double[5];
            for (int i = 0; i < k.length; i++) {
                k[i] = in.f64();
            }
            double cx = in.f64();
            double cy = in.f64();
            if (cx < 0 || cx > 1 || cy < 0 || cy > 1) {
                throw new ParseException("FixVignetteRadial centre " + cx + "," + cy
                        + " is outside the image");
            }
            return new Vignette(k, cx, cy);
        }

        @Override
        public int id() {
            return ID_FIX_VIGNETTE_RADIAL;
        }

        @Override
        public boolean isIdentity() {
            for (double k : mK) {
                if (k != 0.0) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean supported() {
            return true;
        }

        @Override
        public void apply(Level level) {
            double w = level.width;
            double h = level.height;
            double cx = mCx * w;
            double cy = mCy * h;
            double radius = Math.hypot(Math.max(cx, w - cx), Math.max(cy, h - cy));
            if (radius <= 0) {
                return;
            }
            for (int y = 0; y < level.height; y++) {
                double dy = (y + 0.5 - cy) / radius;
                for (int x = 0; x < level.width; x++) {
                    double dx = (x + 0.5 - cx) / radius;
                    double rr = Math.min(1.0, dx * dx + dy * dy);
                    level.writeLinear(x, y, level.readLinear(x, y) * (float) gain(rr));
                }
            }
        }

        /** gain = 1 + k0*r^2 + k1*r^4 + ... + k4*r^10, with r^2 clamped to 1. */
        private double gain(double rr) {
            double acc = 0;
            for (int i = mK.length - 1; i >= 0; i--) {
                acc = rr * (mK[i] + acc);
            }
            return 1.0 + acc;
        }

        @Override
        public String toString() {
            return "FixVignetteRadial centre=" + mCx + "," + mCy;
        }
    }

    private static final class GainMap implements Op {
        private final Area mArea;
        private final int mPointsV;
        private final int mPointsH;
        private final double mSpacingV;
        private final double mSpacingH;
        private final double mOriginV;
        private final double mOriginH;
        private final int mMapPlanes;
        private final float[] mGains;

        GainMap(Area area, int pointsV, int pointsH, double spacingV, double spacingH,
                double originV, double originH, int mapPlanes, float[] gains) {
            mArea = area;
            mPointsV = pointsV;
            mPointsH = pointsH;
            mSpacingV = spacingV;
            mSpacingH = spacingH;
            mOriginV = originV;
            mOriginH = originH;
            mMapPlanes = mapPlanes;
            mGains = gains;
        }

        static GainMap parse(Reader in) {
            Area area = Area.parse(in);
            int pointsV = (int) in.u32();
            int pointsH = (int) in.u32();
            if (pointsV < 1 || pointsH < 1
                    || pointsV > MAX_MAP_POINTS || pointsH > MAX_MAP_POINTS) {
                throw new ParseException("GainMap point count " + pointsV + "x" + pointsH);
            }
            double spacingV = in.f64();
            double spacingH = in.f64();
            double originV = in.f64();
            double originH = in.f64();
            int mapPlanes = (int) in.u32();
            if (mapPlanes < 1 || mapPlanes > 4) {
                throw new ParseException("GainMap map plane count " + mapPlanes);
            }
            if (!(spacingV > 0) || !(spacingH > 0)) {
                throw new ParseException("GainMap spacing must be positive");
            }
            long count = (long) pointsV * pointsH * mapPlanes;
            float[] gains = new float[(int) count];
            for (int i = 0; i < gains.length; i++) {
                gains[i] = in.f32();
            }
            return new GainMap(area, pointsV, pointsH, spacingV, spacingH,
                    originV, originH, mapPlanes, gains);
        }

        @Override
        public int id() {
            return ID_GAIN_MAP;
        }

        @Override
        public boolean isIdentity() {
            for (float g : mGains) {
                if (g != 1.0f) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean supported() {
            return true;
        }

        @Override
        public void apply(Level level) {
            int top = Math.max(0, mArea.top);
            int left = Math.max(0, mArea.left);
            int bottom = Math.min(level.height, mArea.bottom);
            int right = Math.min(level.width, mArea.right);
            for (int y = top; y < bottom; y += mArea.rowPitch) {
                double[] v = mapPosition(y, level.height, mPointsV, mSpacingV, mOriginV);
                for (int x = left; x < right; x += mArea.colPitch) {
                    double[] h = mapPosition(x, level.width, mPointsH, mSpacingH, mOriginH);
                    // Bilinear interpolation between the two map rows and columns.
                    int v0 = (int) v[0];
                    int v1 = (int) v[1];
                    int h0 = (int) h[0];
                    int h1 = (int) h[1];
                    float g = (float) ((1 - v[2]) * ((1 - h[2]) * at(v0, h0)
                            + h[2] * at(v0, h1))
                            + v[2] * ((1 - h[2]) * at(v1, h0)
                            + h[2] * at(v1, h1)));
                    level.writeLinear(x, y, level.readLinear(x, y) * g);
                }
            }
        }

        /** Map value at row {@code v} and column {@code h}, plane 0. */
        private float at(int row, int col) {
            int i = (row * mPointsH + col) * mMapPlanes;
            return mGains[i];
        }

        /**
         * Map coordinate for an image position: returns the two neighbouring map
         * indices and the interpolation fraction, clamped to the map edges.
         */
        static double[] mapPosition(int pos, int size, int points,
                                    double spacing, double origin) {
            int last = points - 1;
            if (last == 0) {
                return new double[] { 0, 0, 0 };
            }
            double index = ((pos + 0.5) / size - origin) / spacing;
            if (Double.isNaN(index) || index <= 0) {
                return new double[] { 0, 0, 0 };
            }
            if (index >= last) {
                return new double[] { last, last, 0 };
            }
            int i = (int) index;
            return new double[] { i, i + 1, index - i };
        }

        @Override
        public String toString() {
            return "GainMap " + mPointsV + "x" + mPointsH + " planes=" + mMapPlanes;
        }
    }

    private static final class BadPixelsConstant implements Op {
        private final int mConstant;
        private final int mPhase;

        BadPixelsConstant(int constant, int phase) {
            mConstant = constant;
            mPhase = phase;
        }

        static BadPixelsConstant parse(Reader in) {
            int constant = (int) in.u32();
            int phase = (int) in.u32();
            if (phase > 3) {
                throw new ParseException("FixBadPixelsConstant BayerPhase " + phase);
            }
            return new BadPixelsConstant(constant, phase);
        }

        @Override
        public int id() {
            return ID_FIX_BAD_PIXELS_CONSTANT;
        }

        @Override
        public boolean isIdentity() {
            // A constant of zero only matches zero-valued samples, which a
            // valid exposure can contain; treat it conservatively as active.
            return false;
        }

        @Override
        public boolean supported() {
            return true;
        }

        @Override
        public void apply(Level level) {
            for (int y = 0; y < level.height; y++) {
                for (int x = 0; x < level.width; x++) {
                    if (level.plane(x, y) != mPhase) {
                        continue;
                    }
                    int raw = raw(level, x, y);
                    if (raw != mConstant) {
                        continue;
                    }
                    level.writeLinear(x, y, neighbourMean(level, x, y));
                }
            }
        }
    }

    private static final class BadPixelsList implements Op {
        private final int mPhase;
        private final int[] mRows;
        private final int[] mCols;

        BadPixelsList(int phase, int[] rows, int[] cols) {
            mPhase = phase;
            mRows = rows;
            mCols = cols;
        }

        static BadPixelsList parse(Reader in) {
            int phase = (int) in.u32();
            long points = in.u32();
            long rects = in.u32();
            if (phase > 3) {
                throw new ParseException("FixBadPixelsList BayerPhase " + phase);
            }
            if (points > 1 << 20 || rects > 1 << 16) {
                throw new ParseException("FixBadPixelsList count " + points + "/" + rects);
            }
            int[] rows = new int[(int) points];
            int[] cols = new int[(int) points];
            for (int i = 0; i < points; i++) {
                rows[i] = (int) in.u32();
                cols[i] = (int) in.u32();
            }
            // Rectangles are rare; skip their parameters but keep the stream valid.
            for (int i = 0; i < rects; i++) {
                in.u32();
                in.u32();
                in.u32();
                in.u32();
            }
            return new BadPixelsList(phase, rows, cols);
        }

        @Override
        public int id() {
            return ID_FIX_BAD_PIXELS_LIST;
        }

        @Override
        public boolean isIdentity() {
            return mRows.length == 0;
        }

        @Override
        public boolean supported() {
            return true;
        }

        @Override
        public void apply(Level level) {
            for (int i = 0; i < mRows.length; i++) {
                int x = mCols[i];
                int y = mRows[i];
                if (x >= 0 && y >= 0 && x < level.width && y < level.height
                        && level.plane(x, y) == mPhase) {
                    level.writeLinear(x, y, neighbourMean(level, x, y));
                }
            }
        }
    }

    private static final class MapTable implements Op {
        private final Area mArea;
        private final int[] mTable;

        MapTable(Area area, int[] table) {
            mArea = area;
            mTable = table;
        }

        static MapTable parse(Reader in) {
            Area area = Area.parse(in);
            long count = in.u32();
            if (count < 1 || count > 65536) {
                throw new ParseException("MapTable size " + count);
            }
            int[] table = new int[(int) count];
            for (int i = 0; i < table.length; i++) {
                table[i] = (int) in.u16();
            }
            return new MapTable(area, table);
        }

        @Override
        public int id() {
            return ID_MAP_TABLE;
        }

        @Override
        public boolean isIdentity() {
            return false;
        }

        @Override
        public boolean supported() {
            return true;
        }

        @Override
        public void apply(Level level) {
            forEach(level, mArea, new Pixel() {
                @Override
                public float map(float v) {
                    int i = Math.round(v * (mTable.length - 1));
                    if (i < 0) {
                        i = 0;
                    } else if (i >= mTable.length) {
                        i = mTable.length - 1;
                    }
                    return mTable[i] / 65535f;
                }
            });
        }
    }

    private static final class MapPolynomial implements Op {
        private final Area mArea;
        private final double[] mCoeffs;

        MapPolynomial(Area area, double[] coeffs) {
            mArea = area;
            mCoeffs = coeffs;
        }

        static MapPolynomial parse(Reader in) {
            Area area = Area.parse(in);
            long degree = in.u32();
            if (degree > 16) {
                throw new ParseException("MapPolynomial degree " + degree);
            }
            double[] coeffs = new double[(int) degree + 1];
            for (int i = 0; i < coeffs.length; i++) {
                coeffs[i] = in.f64();
            }
            return new MapPolynomial(area, coeffs);
        }

        @Override
        public int id() {
            return ID_MAP_POLYNOMIAL;
        }

        @Override
        public boolean isIdentity() {
            if (mCoeffs.length != 2 || mCoeffs[0] != 0.0 || mCoeffs[1] != 1.0) {
                return false;
            }
            return true;
        }

        @Override
        public boolean supported() {
            return true;
        }

        @Override
        public void apply(Level level) {
            forEach(level, mArea, new Pixel() {
                @Override
                public float map(float v) {
                    double acc = 0;
                    for (int i = mCoeffs.length - 1; i >= 0; i--) {
                        acc = acc * v + mCoeffs[i];
                    }
                    return (float) acc;
                }
            });
        }
    }

    /** DeltaPerRow/Column and ScalePerRow/Column share the line-table layout. */
    private static final class LineTable implements Op {
        private final boolean mRows;
        private final boolean mScale;
        private final Area mArea;
        private final float[] mValues;

        LineTable(boolean rows, boolean scale, Area area, float[] values) {
            mRows = rows;
            mScale = scale;
            mArea = area;
            mValues = values;
        }

        static LineTable parseRow(Reader in, boolean scale) {
            Area area = Area.parse(in);
            return new LineTable(true, scale, area, values(in, area, true));
        }

        static LineTable parseColumn(Reader in, boolean scale) {
            Area area = Area.parse(in);
            return new LineTable(false, scale, area, values(in, area, false));
        }

        private static float[] values(Reader in, Area area, boolean rows) {
            int count = (int) in.u32();
            int span = rows ? area.bottom - area.top : area.right - area.left;
            int pitch = rows ? area.rowPitch : area.colPitch;
            int expected = span / pitch;
            if (count != expected) {
                throw new ParseException("Line table count " + count
                        + " does not match its area (" + expected + ")");
            }
            float[] values = new float[count];
            for (int i = 0; i < count; i++) {
                values[i] = in.f32();
                if (Float.isNaN(values[i]) || Float.isInfinite(values[i])) {
                    throw new ParseException("Line table value is not finite");
                }
            }
            return values;
        }

        @Override
        public int id() {
            if (mRows) {
                return mScale ? ID_SCALE_PER_ROW : ID_DELTA_PER_ROW;
            }
            return mScale ? ID_SCALE_PER_COLUMN : ID_DELTA_PER_COLUMN;
        }

        @Override
        public boolean isIdentity() {
            for (float v : mValues) {
                if (v != (mScale ? 1f : 0f)) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean supported() {
            return true;
        }

        @Override
        public void apply(Level level) {
            int start = mRows ? mArea.top : mArea.left;
            int end = mRows ? mArea.bottom : mArea.right;
            int pitch = mRows ? mArea.rowPitch : mArea.colPitch;
            for (int i = 0; i < mValues.length; i++) {
                int pos = start + i * pitch;
                if (pos < 0 || pos >= end || pos >= (mRows ? level.height : level.width)) {
                    continue;
                }
                for (int other = 0; other < (mRows ? level.width : level.height); other++) {
                    int x = mRows ? other : pos;
                    int y = mRows ? pos : other;
                    float v = level.readLinear(x, y);
                    level.writeLinear(x, y, mScale ? v * mValues[i] : v + mValues[i]);
                }
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private interface Pixel {
        float map(float value);
    }

    private static void forEach(Level level, Area area, Pixel pixel) {
        int top = Math.max(0, area.top);
        int left = Math.max(0, area.left);
        int bottom = Math.min(level.height, area.bottom);
        int right = Math.min(level.width, area.right);
        for (int y = top; y < bottom; y += area.rowPitch) {
            for (int x = left; x < right; x += area.colPitch) {
                level.writeLinear(x, y, pixel.map(level.readLinear(x, y)));
            }
        }
    }

    private static int raw(Level level, int x, int y) {
        int i = (y * level.width + x) * 2;
        return (level.buffer[i] & 0xff) | ((level.buffer[i + 1] & 0xff) << 8);
    }

    private static float neighbourMean(Level level, int x, int y) {
        float sum = 0;
        int n = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dy == 0) {
                    continue;
                }
                int nx = x + dx;
                int ny = y + dy;
                if (nx >= 0 && ny >= 0 && nx < level.width && ny < level.height) {
                    sum += level.readLinear(nx, ny);
                    n++;
                }
            }
        }
        return n > 0 ? sum / n : 0;
    }

    /** Big-endian reader over the opcode list. */
    private static final class Reader {
        private final byte[] mData;
        private final int mLimit;
        private int mPos;

        Reader(byte[] data) {
            mData = data;
            mLimit = data.length;
            mPos = 0;
        }

        int remaining() {
            return mLimit - mPos;
        }

        private void need(int n) {
            if (n < 0 || mPos + n > mLimit) {
                throw new ParseException("Opcode list is truncated");
            }
        }

        long u32() {
            need(4);
            long v = ((long) (mData[mPos] & 0xff) << 24)
                    | ((mData[mPos + 1] & 0xff) << 16)
                    | ((mData[mPos + 2] & 0xff) << 8)
                    | (mData[mPos + 3] & 0xff);
            mPos += 4;
            return v;
        }

        int u16() {
            need(2);
            int v = ((mData[mPos] & 0xff) << 8) | (mData[mPos + 1] & 0xff);
            mPos += 2;
            return v;
        }

        float f32() {
            return Float.intBitsToFloat((int) u32());
        }

        double f64() {
            long hi = u32();
            long lo = u32();
            return Double.longBitsToDouble((hi << 32) | lo);
        }

        void skipAll() {
            mPos = mLimit;
        }

        /** Bounded view of the next {@code size} bytes; the parent skips them. */
        Reader slice(long size) {
            if (size < 0 || size > Integer.MAX_VALUE) {
                throw new ParseException("Opcode size " + size + " is invalid");
            }
            need((int) size);
            Reader sub = new Reader(mData, mPos, mPos + (int) size);
            mPos += (int) size;
            return sub;
        }

        private Reader(byte[] data, int pos, int limit) {
            mData = data;
            mPos = pos;
            mLimit = limit;
        }
    }
}
