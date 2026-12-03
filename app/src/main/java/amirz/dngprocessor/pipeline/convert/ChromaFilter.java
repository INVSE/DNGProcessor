package amirz.dngprocessor.pipeline.convert;

import amirz.dngprocessor.R;
import amirz.dngprocessor.gl.GLPrograms;
import amirz.dngprocessor.gl.Texture;
import amirz.dngprocessor.gl.TexturePool;
import amirz.dngprocessor.pipeline.Stage;
import amirz.dngprocessor.pipeline.StagePipeline;

/**
 * Suppresses demosaic false colour: a 3x3 median on the R-G and B-G colour
 * differences removes isolated chroma outliers without touching luminance.
 * The cleaned sensor RGB is then converted to xyY for the rest of the pipeline.
 */
public class ChromaFilter extends Stage {
    private final float[] mSensorToXYZ_D50;

    private Texture mIntermediate;

    public ChromaFilter(float[] sensorToXYZ_D50) {
        mSensorToXYZ_D50 = sensorToXYZ_D50;
    }

    public Texture getIntermediate() {
        return mIntermediate;
    }

    @Override
    protected void execute(StagePipeline.StageMap previousStages) {
        GLPrograms converter = getConverter();

        Texture rgb;
        if (getSensorParams().linearRaw) {
            // LinearRaw already produced the three-channel sensor RGB texture.
            rgb = previousStages.getStage(PreProcess.class).getIntermediate();
        } else {
            rgb = previousStages.getStage(ToIntermediate.class).getIntermediate();
        }
        int w = rgb.getWidth();
        int h = rgb.getHeight();

        mIntermediate = TexturePool.get(w, h, 3, Texture.Format.Float16);

        converter.setTexture("rgbBuffer", rgb);
        converter.seti("bufWidth", w);
        converter.seti("bufHeight", h);
        converter.setf("sensorToXYZ", mSensorToXYZ_D50);
        converter.drawBlocks(mIntermediate);
    }

    @Override
    public int getShader() {
        return R.raw.stage1_5_chroma_fs;
    }
}
