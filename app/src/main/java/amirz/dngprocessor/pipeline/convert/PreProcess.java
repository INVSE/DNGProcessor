package amirz.dngprocessor.pipeline.convert;

import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

import amirz.dngprocessor.R;
import amirz.dngprocessor.gl.GLPrograms;
import amirz.dngprocessor.gl.Texture;
import amirz.dngprocessor.gl.TexturePool;
import amirz.dngprocessor.params.SensorParams;
import amirz.dngprocessor.pipeline.Stage;
import amirz.dngprocessor.pipeline.StagePipeline;

import static android.opengl.GLES20.*;

public class PreProcess extends Stage {
    private byte[] mRaw;

    private Texture mSensorTex, mGainMapTex;
    /** LinearRaw only: three-channel sensor RGB, the intermediate the pipeline consumes. */
    private Texture mIntermediate;

    public PreProcess(byte[] raw) {
        mRaw = raw;
    }

    public Texture getSensorTex() {
        return mSensorTex;
    }

    /** LinearRaw only: normalized sensor RGB, bypassing GreenDemosaic and ToIntermediate. */
    public Texture getIntermediate() {
        return mIntermediate;
    }

    public boolean isLinearRaw() {
        return getSensorParams().linearRaw;
    }

    public int getInWidth() {
        return getSensorParams().inputWidth;
    }

    public int getInHeight() {
        return getSensorParams().inputHeight;
    }

    public int getCfaPattern() {
        return getSensorParams().cfa;
    }

    public Texture getGainMapTex() {
        return mGainMapTex;
    }

    @Override
    protected void execute(StagePipeline.StageMap previousStages) {
        if (isLinearRaw()) {
            executeLinearRaw();
            return;
        }

        GLPrograms converter = getConverter();
        SensorParams sensor = getSensorParams();

        // First texture is just for normalization
        mSensorTex = TexturePool.get(getInWidth(), getInHeight(), 1,
                Texture.Format.Float16);

        try (Texture sensorUITex = TexturePool.get(getInWidth(), getInHeight(), 1,
                Texture.Format.UInt16)) {
            sensorUITex.setPixels(mRaw);
            // The raw bytes have been copied into the GL texture; keeping them alive until
            // close() would pin a full image-sized array for the rest of the pipeline.
            mRaw = null;

            converter.setTexture("rawBuffer", sensorUITex);
            converter.seti("rawWidth", getInWidth());
            converter.seti("rawHeight", getInHeight());
            converter.seti("cfaPattern", sensor.cfa);

            float[] gainMap = sensor.gainMap;
            int[] gainMapSize = sensor.gainMapSize;
            if (gainMap == null) {
                gainMap = new float[] { 1f, 1f, 1f, 1f };
                gainMapSize = new int[] { 1, 1 };
            }

            mGainMapTex = new Texture(gainMapSize[0], gainMapSize[1], 4, Texture.Format.Float16,
                    FloatBuffer.wrap(gainMap), GL_LINEAR);
            converter.setTexture("gainMap", mGainMapTex);

            int[] blackLevel = sensor.blackLevelPattern;
            converter.setf("blackLevel", blackLevel[0], blackLevel[1], blackLevel[2], blackLevel[3]);
            converter.setf("whiteLevel", sensor.whiteLevel);
            converter.seti("cfaPattern", getCfaPattern());
            converter.seti("hotPixelsSize", sensor.hotPixelsSize);

            int[] hotPixelsSize = sensor.hotPixelsSize;
            try (Texture hotPx = new Texture(hotPixelsSize[0], hotPixelsSize[1], 1, Texture.Format.UInt16,
                    ShortBuffer.wrap(sensor.hotPixels), GL_NEAREST, GL_REPEAT)) {
                converter.setTexture("hotPixels", hotPx);
                converter.drawBlocks(mSensorTex);
            }
        }
    }

    /**
     * LinearRaw path: the samples are already demosaiced RGB, so one pass
     * normalizes each channel against its own black and white level, applies
     * the gain map and runs the same highlight reconstruction the Bayer
     * intermediate stage uses. The result is the three-channel sensor RGB
     * texture the next stage expects.
     */
    private void executeLinearRaw() {
        GLPrograms converter = getConverter();
        SensorParams sensor = getSensorParams();

        mIntermediate = TexturePool.get(getInWidth(), getInHeight(), 3,
                Texture.Format.Float16);

        try (Texture sensorUITex = TexturePool.get(getInWidth(), getInHeight(), 3,
                Texture.Format.UInt16)) {
            sensorUITex.setPixels(mRaw);
            mRaw = null;

            converter.setTexture("rawBuffer", sensorUITex);
            converter.seti("rawWidth", getInWidth());
            converter.seti("rawHeight", getInHeight());

            float[] gainMap = sensor.gainMap;
            int[] gainMapSize = sensor.gainMapSize;
            if (gainMap == null) {
                gainMap = new float[] { 1f, 1f, 1f, 1f };
                gainMapSize = new int[] { 1, 1 };
            }

            // The gain map is only needed for this draw, so it is owned by this
            // method instead of being handed to a later stage.
            try (Texture gainMapTex = new Texture(gainMapSize[0], gainMapSize[1], 4,
                    Texture.Format.Float16, FloatBuffer.wrap(gainMap), GL_LINEAR)) {
                converter.setTexture("gainMap", gainMapTex);

                int[] black = sensor.channelBlackLevel;
                int[] white = sensor.channelWhiteLevel;
                converter.setf("blackLevel", black[0], black[1], black[2]);
                converter.setf("whiteLevel", white[0], white[1], white[2]);
                converter.setf("neutralPoint", sensor.neutralColorPoint);

                converter.drawBlocks(mIntermediate);
            }
        }
    }

    @Override
    public int getShader() {
        return isLinearRaw() ? R.raw.stage1_1_linearraw_fs : R.raw.stage1_1_fs;
    }
}
