package amirz.dngprocessor.parser;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Container and arithmetic tests for {@link OpcodeList}. The sample lists are
 * built by hand, except for the two Sony-shaped ones whose bytes are recorded
 * from a real Xperia SOG05 DNG.
 */
public class OpcodeListTest {
    private static final int WHITE = 100;
    private static final int[] BLACK = { 0, 0, 0, 0 };

    // ------------------------------------------------------------------ helpers

    private static int u32(ByteArrayOutputStream out, long v) {
        out.write((int) (v >> 24) & 0xff);
        out.write((int) (v >> 16) & 0xff);
        out.write((int) (v >> 8) & 0xff);
        out.write((int) v & 0xff);
        return 4;
    }

    private static void f64(ByteArrayOutputStream out, double v) {
        long bits = Double.doubleToLongBits(v);
        u32(out, bits >>> 32);
        u32(out, bits & 0xffffffffL);
    }

    private static void u16(ByteArrayOutputStream out, int v) {
        out.write((v >> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void f32(ByteArrayOutputStream out, float v) {
        u32(out, Float.floatToIntBits(v) & 0xffffffffL);
    }

    /** Builds a list: count, then per opcode a 16-byte header and its params. */
    private static byte[] list(OpBuilder... ops) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        u32(out, ops.length);
        for (OpBuilder op : ops) {
            byte[] params = op.params();
            u32(out, op.id);
            u32(out, V1_3);
            u32(out, op.flags);
            u32(out, params.length);
            out.write(params, 0, params.length);
        }
        return out.toByteArray();
    }

    private static final long V1_3 = 0x01030000L; // DNG 1.3.0.0, as cameras write it

    private abstract static class OpBuilder {
        final int id;
        final int flags;

        OpBuilder(int id, int flags) {
            this.id = id;
            this.flags = flags;
        }

        abstract byte[] params();
    }

    private static OpBuilder op(int id, final byte[] params) {
        return new OpBuilder(id, 0) {
            @Override
            byte[] params() {
                return params;
            }
        };
    }

    private static byte[] area(int top, int left, int bottom, int right,
                               int plane, int planes, int rowPitch, int colPitch) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        u32(out, top);
        u32(out, left);
        u32(out, bottom);
        u32(out, right);
        u32(out, plane);
        u32(out, planes);
        u32(out, rowPitch);
        u32(out, colPitch);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.write(p, 0, p.length);
        }
        return out.toByteArray();
    }

    private static byte[] buffer(int... values) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int v : values) {
            out.write(v & 0xff);
            out.write((v >> 8) & 0xff);
        }
        return out.toByteArray();
    }

    private static int[] samples(byte[] buffer) {
        int[] out = new int[buffer.length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (buffer[i * 2] & 0xff) | ((buffer[i * 2 + 1] & 0xff) << 8);
        }
        return out;
    }

    private static byte[] gainMapParam(int pointsV, int pointsH, float[] gains) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(area(0, 0, 2, 4, 0, 1, 1, 1), 0, 32);
        u32(out, pointsV);
        u32(out, pointsH);
        f64(out, 1.0 / pointsH);
        f64(out, 1.0 / pointsH);
        f64(out, 0);
        f64(out, 0);
        u32(out, 1);
        for (float g : gains) {
            f32(out, g);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ container

    @Test
    public void parsesRealSonyWarpRectilinearAsIdentity() {
        // 88 bytes from corpus/s1.dng OpcodeList3: one WarpRectilinear opcode,
        // k_r0 = 1, the rest zero, optical centre (0.5, 0.5).
        ByteArrayOutputStream params = new ByteArrayOutputStream();
        u32(params, 1);
        for (double v : new double[] { 1, 0, 0, 0, 0, 0 }) {
            f64(params, v);
        }
        f64(params, 0.5);
        f64(params, 0.5);
        byte[] data = list(op(1, params.toByteArray()));
        assertEquals(88, data.length);

        OpcodeList parsed = OpcodeList.parse(data);
        assertEquals("1", parsed.ids());
        assertTrue(parsed.isIdentity());
        assertFalse(parsed.isEmpty());

        byte[] raw = buffer(10, 20, 30, 40, 50, 60, 70, 80);
        byte[] before = raw.clone();
        parsed.apply(raw, 4, 2, BLACK, WHITE, true);
        assertArrayEquals(before, raw);
    }

    @Test
    public void parsesFourPlaneGainMapAsIdentity() {
        StringBuilder ids = new StringBuilder();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        u32(out, 4);
        for (int plane = 0; plane < 4; plane++) {
            float[] gains = new float[12 * 16];
            Arrays.fill(gains, 1f);
            ByteArrayOutputStream p = new ByteArrayOutputStream();
            p.write(area(0, plane & 1, 3024, 4032, 0, 1, 1, 1), 0, 32);
            u32(p, 12);
            u32(p, 16);
            f64(p, 1.0 / 16);
            f64(p, 1.0 / 12);
            f64(p, 0);
            f64(p, 0);
            u32(p, 1);
            for (float g : gains) {
                f32(p, g);
            }
            byte[] params = p.toByteArray();
            assertEquals(844, params.length);
            u32(out, 9);
            u32(out, V1_3);
            u32(out, 1);
            u32(out, params.length);
            out.write(params, 0, params.length);
            ids.append('9');
        }
        assertEquals(3444, out.size());

        OpcodeList parsed = OpcodeList.parse(out.toByteArray());
        assertEquals("9,9,9,9", parsed.ids());
        assertTrue(parsed.isIdentity());
    }

    @Test
    public void rejectsTruncatedList() {
        byte[] data = list(op(9, gainMapParam(1, 1, new float[] { 1f })));
        byte[] cut = Arrays.copyOf(data, data.length - 3);
        try {
            OpcodeList.parse(cut);
            fail("expected ParseException");
        } catch (ParseException expected) {
            // the declared opcode size no longer fits
        }
    }

    @Test
    public void rejectsTrailingBytes() {
        byte[] data = list(op(9, gainMapParam(1, 1, new float[] { 1f })));
        byte[] padded = Arrays.copyOf(data, data.length + 4);
        try {
            OpcodeList.parse(padded);
            fail("expected ParseException");
        } catch (ParseException expected) {
            // exact length is part of the container contract
        }
    }

    @Test
    public void rejectsImplausibleCount() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        u32(out, 0x01000000L);
        try {
            OpcodeList.parse(out.toByteArray());
            fail("expected ParseException");
        } catch (ParseException expected) {
            // the little-endian misread of a big-endian list
        }
    }

    @Test
    public void unknownOptionalOpcodeIsSkippedAndRequiredOneFails() {
        byte[] optional = list(new OpBuilder(4242, OpcodeList.FLAG_OPTIONAL) {
            @Override
            byte[] params() {
                return new byte[] { 1, 2, 3, 4 };
            }
        });
        OpcodeList parsed = OpcodeList.parse(optional);
        assertEquals("4242", parsed.unsupportedIds());
        assertTrue(parsed.unsupportedIds().length() > 0);

        byte[] required = list(new OpBuilder(4242, 0) {
            @Override
            byte[] params() {
                return new byte[] { 1, 2, 3, 4 };
            }
        });
        try {
            OpcodeList.parse(required);
            fail("expected ParseException");
        } catch (ParseException expected) {
            assertTrue(expected.getMessage().contains("4242"));
        }
    }

    // ------------------------------------------------------------------ arithmetic

    @Test
    public void gainMapInterpolatesBetweenPoints() {
        OpcodeList parsed = OpcodeList.parse(
                list(op(9, gainMapParam(1, 2, new float[] { 1f, 2f }))));
        assertFalse(parsed.isIdentity());

        byte[] raw = buffer(10, 10, 10, 10, 10, 10, 10, 10);
        parsed.apply(raw, 4, 2, BLACK, WHITE, true);
        // width 4, two map points, spacing 0.5: index = (x + 0.5) / 2.
        assertEquals(13, samples(raw)[0]); // index 0.25, gain 1.25
        assertEquals(18, samples(raw)[1]); // index 0.75, gain 1.75
    }

    @Test
    public void gainMapIsSkippedWhenThePreferenceIsOff() {
        OpcodeList parsed = OpcodeList.parse(
                list(op(9, gainMapParam(1, 2, new float[] { 1f, 2f }))));
        byte[] raw = buffer(10, 10, 10, 10, 10, 10, 10, 10);
        byte[] before = raw.clone();
        parsed.apply(raw, 4, 2, BLACK, WHITE, false);
        assertArrayEquals(before, raw);
    }

    @Test
    public void vignetteGainUsesNormalisedRadius() {
        ByteArrayOutputStream params = new ByteArrayOutputStream();
        for (double v : new double[] { 0.25, 0, 0, 0, 0 }) {
            f64(params, v);
        }
        f64(params, 0.5);
        f64(params, 0.5);
        OpcodeList parsed = OpcodeList.parse(list(op(3, params.toByteArray())));
        assertFalse(parsed.isIdentity());

        byte[] raw = buffer(50, 50, 50, 50);
        parsed.apply(raw, 2, 2, BLACK, WHITE, true);
        // 2x2, centre (1,1), radius hypot(1,1)=1.414; corner r^2 = 0.25.
        // gain = 1 + 0.25 * 0.25 = 1.0625 -> 0.53125 -> 53.
        assertEquals(53, samples(raw)[0]);
    }

    @Test
    public void deltaPerRowAddsInLinearUnits() {
        ByteArrayOutputStream params = new ByteArrayOutputStream();
        params.write(area(0, 0, 2, 2, 0, 1, 1, 1), 0, 32);
        u32(params, 2);
        f32(params, 0.1f);
        f32(params, -0.1f);
        OpcodeList parsed = OpcodeList.parse(list(op(10, params.toByteArray())));

        byte[] raw = buffer(50, 50, 50, 50);
        parsed.apply(raw, 2, 2, BLACK, WHITE, true);
        int[] out = samples(raw);
        assertEquals(60, out[0]);
        assertEquals(60, out[1]);
        assertEquals(40, out[2]);
        assertEquals(40, out[3]);
    }

    @Test
    public void scalePerColumnMultiplies() {
        ByteArrayOutputStream params = new ByteArrayOutputStream();
        params.write(area(0, 0, 2, 2, 0, 1, 1, 1), 0, 32);
        u32(params, 2);
        f32(params, 0.5f);
        f32(params, 2f);
        OpcodeList parsed = OpcodeList.parse(list(op(13, params.toByteArray())));

        byte[] raw = buffer(40, 40, 40, 40);
        parsed.apply(raw, 2, 2, BLACK, WHITE, true);
        int[] out = samples(raw);
        assertEquals(20, out[0]);
        assertEquals(80, out[1]);
        assertEquals(20, out[2]);
        assertEquals(80, out[3]);
    }

    @Test
    public void mapTableMapsTheLinearRange() {
        ByteArrayOutputStream params = new ByteArrayOutputStream();
        params.write(area(0, 0, 2, 2, 0, 1, 1, 1), 0, 32);
        u32(params, 2);
        u16(params, 0);              // 0.0
        u16(params, 0xffff);         // 1.0
        OpcodeList parsed = OpcodeList.parse(list(op(7, params.toByteArray())));

        byte[] raw = buffer(0, 50, 100, 0);
        parsed.apply(raw, 2, 2, BLACK, WHITE, true);
        int[] out = samples(raw);
        assertEquals(0, out[0]);
        assertEquals(100, out[1]);
        assertEquals(100, out[2]);
    }

    @Test
    public void fixBadPixelsConstantInterpolatesNeighbours() {
        ByteArrayOutputStream params = new ByteArrayOutputStream();
        u32(params, 1000); // stored value that marks a bad pixel
        u32(params, 0);    // Bayer phase
        OpcodeList parsed = OpcodeList.parse(list(op(4, params.toByteArray())));

        byte[] raw = buffer(20, 20, 20,
                            20, 20, 20,
                            20, 20, 1000);
        parsed.apply(raw, 3, 3, BLACK, WHITE, true);
        // (2,2) is CFA phase 0; its neighbours all read 20.
        assertEquals(20, samples(raw)[8]);
    }

    @Test
    public void fixBadPixelsListReplacesOnlyListedPixels() {
        ByteArrayOutputStream params = new ByteArrayOutputStream();
        u32(params, 0);
        u32(params, 1); // one point
        u32(params, 1); // one rectangle
        u32(params, 0); // row
        u32(params, 0); // column
        u32(params, 2);
        u32(params, 2);
        u32(params, 2);
        u32(params, 2); // rectangle params, ignored
        OpcodeList parsed = OpcodeList.parse(list(op(5, params.toByteArray())));

        byte[] raw = buffer(99, 10, 10,
                            10, 10, 10,
                            10, 10, 10);
        parsed.apply(raw, 3, 3, BLACK, WHITE, true);
        assertEquals(10, samples(raw)[0]);
    }
}
