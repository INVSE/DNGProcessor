package amirz.dngprocessor.math;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BlockDividerTest {
    private static void assertBlock(BlockDivider divider, int pos, int size) {
        int[] out = new int[2];
        assertTrue(divider.nextBlock(out));
        assertArrayEquals(new int[] { pos, size }, out);
    }

    @Test
    public void splitsIntoFullBlocksAndRemainder() {
        BlockDivider divider = new BlockDivider(100, 48);
        assertBlock(divider, 0, 48);
        assertBlock(divider, 48, 48);
        assertBlock(divider, 96, 4);
        assertFalse(divider.nextBlock(new int[2]));
    }

    @Test
    public void exactMultipleHasNoEmptyLastBlock() {
        BlockDivider divider = new BlockDivider(96, 48);
        assertBlock(divider, 0, 48);
        assertBlock(divider, 48, 48);
        assertFalse(divider.nextBlock(new int[2]));
    }

    @Test
    public void smallerThanOneBlockIsEmittedOnce() {
        BlockDivider divider = new BlockDivider(10, 48);
        assertBlock(divider, 0, 10);
        assertFalse(divider.nextBlock(new int[2]));
    }

    @Test
    public void emptyAndNegativeInputsProduceNoBlocks() {
        assertFalse(new BlockDivider(0, 48).nextBlock(new int[2]));
        assertFalse(new BlockDivider(-1, 48).nextBlock(new int[2]));
    }

    @Test
    public void exhaustedDividerStaysExhausted() {
        BlockDivider divider = new BlockDivider(1, 48);
        assertBlock(divider, 0, 1);
        assertFalse(divider.nextBlock(new int[2]));
        assertFalse(divider.nextBlock(new int[2]));
    }
}
