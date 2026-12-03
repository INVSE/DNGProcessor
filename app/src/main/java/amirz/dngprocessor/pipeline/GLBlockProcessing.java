package amirz.dngprocessor.pipeline;

import android.graphics.Bitmap;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

import amirz.dngprocessor.gl.GLPrograms;
import amirz.dngprocessor.math.BlockDivider;

import static amirz.dngprocessor.util.Constants.BLOCK_HEIGHT;
import static android.opengl.GLES20.*;

public class GLBlockProcessing {
    private final Bitmap mOut;
    private final int mOutWidth, mOutHeight;
    private final IntBuffer mBlockBuffer;
    /**
     * One block of ARGB pixels. The output bitmap is updated block by block instead of keeping a
     * second full-image {@code int[]}, which would cost another 4 bytes per output pixel.
     */
    private final int[] mBlockPixels;

    public GLBlockProcessing(Bitmap out) {
        mOut = out;
        mOutWidth = out.getWidth();
        mOutHeight = out.getHeight();

        // Direct buffer: glReadPixels can fill it without an extra JNI copy.
        mBlockBuffer = ByteBuffer.allocateDirect(mOutWidth * BLOCK_HEIGHT * 4)
                .order(ByteOrder.nativeOrder())
                .asIntBuffer();
        mBlockPixels = new int[mOutWidth * BLOCK_HEIGHT];
    }

    public void drawBlocksToOutput(GLPrograms gl) {
        BlockDivider divider = new BlockDivider(mOutHeight, BLOCK_HEIGHT);
        int[] row = new int[2];
        gl.beginDraw();
        while (divider.nextBlock(row)) {
            int y = row[0];
            int height = row[1];

            glViewport(0, 0, mOutWidth, height);
            gl.seti("yOffset", y);
            gl.drawOnly();

            mBlockBuffer.position(0);
            glReadPixels(0, 0, mOutWidth, height, GL_RGBA, GL_UNSIGNED_BYTE, mBlockBuffer);

            int pixels = mOutWidth * height;
            mBlockBuffer.get(mBlockPixels, 0, pixels);
            // glReadPixels returns RGBA bytes, which a little-endian IntBuffer exposes as
            // 0xAABBGGRR. Bitmap.setPixels expects 0xAARRGGBB.
            for (int i = 0; i < pixels; i++) {
                int value = mBlockPixels[i];
                mBlockPixels[i] = (value & 0xFF00FF00)
                        | ((value & 0x000000FF) << 16)
                        | ((value >>> 16) & 0x000000FF);
            }
            mOut.setPixels(mBlockPixels, 0, mOutWidth, 0, y, mOutWidth, height);
        }
        gl.endDraw();
        glFlush();
    }
}
