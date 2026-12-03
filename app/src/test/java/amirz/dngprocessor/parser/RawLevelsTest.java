package amirz.dngprocessor.parser;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

public class RawLevelsTest {
    @Test
    public void missingBlackLevelBecomesZero() {
        assertArrayEquals(new int[]{0, 0, 0, 0},
                RawLevels.expandBlackLevel(null, null));
    }

    @Test
    public void singleBlackLevelAppliesToEveryCfaPosition() {
        assertArrayEquals(new int[]{512, 512, 512, 512},
                RawLevels.expandBlackLevel(new int[]{512}, null));
    }

    @Test
    public void twoByTwoBlackLevelKeepsCfaOrder() {
        assertArrayEquals(new int[]{10, 20, 30, 40},
                RawLevels.expandBlackLevel(new int[]{10, 20, 30, 40}, new int[]{2, 2}));
    }

    @Test
    public void fourValuesWithMissingRepeatDimStayTwoByTwo() {
        assertArrayEquals(new int[]{10, 20, 30, 40},
                RawLevels.expandBlackLevel(new int[]{10, 20, 30, 40}, null));
    }

    @Test
    public void fourValuesWithSingleRepeatDimStayTwoByTwo() {
        assertArrayEquals(new int[]{10, 20, 30, 40},
                RawLevels.expandBlackLevel(new int[]{10, 20, 30, 40}, new int[]{1, 1}));
    }

    @Test
    public void blackLevelRepeatDimIsHonoured() {
        assertArrayEquals(new int[]{10, 10, 20, 20},
                RawLevels.expandBlackLevel(new int[]{10, 20}, new int[]{2, 1}));
    }

    @Test
    public void malformedRepeatDimFallsBackToFirstValue() {
        assertArrayEquals(new int[]{7, 7, 7, 7},
                RawLevels.expandBlackLevel(new int[]{7}, new int[]{2, 2}));
    }

    @Test
    public void cropDefaultsToActiveArea() {
        assertArrayEquals(new int[]{20, 10, 200, 100},
                RawLevels.defaultCrop(new int[]{10, 20, 110, 220}, null, null, 400, 300));
    }

    @Test
    public void cropUsesExplicitOriginAndSize() {
        assertArrayEquals(new int[]{5, 6, 50, 60},
                RawLevels.defaultCrop(new int[]{10, 20, 110, 220},
                        new int[]{5, 6}, new int[]{50, 60}, 400, 300));
    }

    @Test
    public void cropIsClampedToImage() {
        assertArrayEquals(new int[]{0, 0, 40, 50},
                RawLevels.defaultCrop(null, new int[]{-10, -10},
                        new int[]{50, 60}, 400, 300));
        assertArrayEquals(new int[]{380, 280, 20, 20},
                RawLevels.defaultCrop(null, new int[]{380, 280},
                        new int[]{100, 100}, 400, 300));
    }

    @Test
    public void invalidCropIsRejected() {
        try {
            RawLevels.defaultCrop(null, new int[]{400, 0}, new int[]{10, 10}, 400, 300);
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    @Test
    public void missingLinearRawLevelUsesFallback() {
        assertArrayEquals(new int[]{0, 0, 0},
                RawLevels.expandChannelLevel(null, 3, 0));
        assertArrayEquals(new int[]{65535, 65535, 65535},
                RawLevels.expandChannelLevel(new int[0], 3, 65535));
    }

    @Test
    public void singleLinearRawLevelIsBroadcastPerChannel() {
        assertArrayEquals(new int[]{512, 512, 512},
                RawLevels.expandChannelLevel(new int[]{512}, 3, 0));
    }

    @Test
    public void linearRawLevelsKeepRgbOrder() {
        assertArrayEquals(new int[]{10, 20, 30},
                RawLevels.expandChannelLevel(new int[]{10, 20, 30}, 3, 0));
        assertArrayEquals(new int[]{4000, 4100, 4200},
                RawLevels.expandChannelLevel(new int[]{4000, 4100, 4200, 9}, 3, 0));
    }

    @Test
    public void shortenedLinearRawLevelIsRejected() {
        try {
            RawLevels.expandChannelLevel(new int[]{10, 20}, 3, 0);
            fail("Expected ParseException");
        } catch (ParseException expected) {
            // A 2x2 CFA block cannot describe three colour samples.
        }
    }

    @Test
    public void whiteXyDerivesGreenNormalisedNeutral() {
        float[] neutral = RawLevels.neutralFromWhiteXY(0.3127f, 0.3290f, new float[]{
                1, 0, 0,
                0, 1, 0,
                0, 0, 1
        });
        assertEquals(0.950456f, neutral[0], 0.0005f);
        assertEquals(1f, neutral[1], 0f);
        assertEquals(1.08875f, neutral[2], 0.0005f);
    }

    @Test
    public void whiteXyRejectsDegenerateInput() {
        assertNull(RawLevels.neutralFromWhiteXY(0.3127f, 0f, new float[9]));
        assertNull(RawLevels.neutralFromWhiteXY(0.3127f, 0.3290f, null));
        assertNull(RawLevels.neutralFromWhiteXY(0.3127f, 0.3290f, new float[]{1, 0, 0}));
    }
}
