package amirz.dngprocessor.parser;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.support.media.ExifInterface;
import android.net.Uri;
import android.util.Log;
import android.util.Rational;
import android.util.SparseArray;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

import amirz.dngprocessor.pipeline.StagePipeline;
import amirz.dngprocessor.util.AtomicFile;
import amirz.dngprocessor.util.Prof;
import amirz.dngprocessor.util.NotifHandler;
import amirz.dngprocessor.util.Path;
import amirz.dngprocessor.Preferences;
import amirz.dngprocessor.device.DeviceMap;
import amirz.dngprocessor.util.ShaderLoader;
import amirz.dngprocessor.params.ProcessParams;
import amirz.dngprocessor.params.SensorParams;

import static amirz.dngprocessor.util.Constants.DIAGONAL;

public class DngParser {
    private static final String TAG = "DngParser";
    private static final int JPEG_QUALITY = 95;

    private static int ADD_STEPS = 0;
    private static int STEP_SAVE = ADD_STEPS++;
    private static int STEP_META = ADD_STEPS++;

    private final Context mContext;
    private final Uri mUri;
    private final String mFile;

    public DngParser(Context context, Uri uri, String file) {
        mContext = context;
        mUri = uri;
        mFile = file;
    }

    private TIFFTag getTag(SparseArray<TIFFTag> tags, int id) {
        return tags.get(id, TIFFTag.exceptionWrapper(id));
    }

    /**
     * Decodes tiled or strip-based lossless JPEG (Compression = 7) into the
     * little-endian 16-bit buffer the pipeline expects. Strips are treated as
     * full-width blocks, tiles as a regular grid of TileWidth x TileLength
     * blocks; both share the same block-copy path. The decoded JPEG samples are
     * a flat stream and are wrapped at the block row width, not at the JPEG's
     * own width (a CFA tile may be coded with several interleaved components).
     */
    private static byte[] readLosslessJpeg(ByteBuffer wrap, SparseArray<TIFFTag> tags,
                                           int width, int height) {
        TIFFTag sppTag = tags.get(TIFF.TAG_SamplesPerPixel);
        int samplesPerPixel = sppTag != null ? sppTag.getInt() : 1;
        if (samplesPerPixel != 1) {
            throw new ParseException("Lossless JPEG DNG with " + samplesPerPixel
                    + " samples per pixel is not supported");
        }

        int[] offsets;
        int[] byteCounts;
        int blockWidth;
        int blockHeight;

        TIFFTag tileOffsets = tags.get(TIFF.TAG_TileOffsets);
        TIFFTag tileByteCounts = tags.get(TIFF.TAG_TileByteCounts);
        if (tileOffsets != null && tileByteCounts != null) {
            offsets = tileOffsets.getIntArray();
            byteCounts = tileByteCounts.getIntArray();
            TIFFTag tileWidth = tags.get(TIFF.TAG_TileWidth);
            TIFFTag tileLength = tags.get(TIFF.TAG_TileLength);
            if (tileWidth == null || tileLength == null) {
                throw new ParseException("Tiled DNG is missing TileWidth or TileLength");
            }
            blockWidth = tileWidth.getInt();
            blockHeight = tileLength.getInt();
        } else {
            TIFFTag stripOffsets = tags.get(TIFF.TAG_StripOffsets);
            TIFFTag stripByteCounts = tags.get(TIFF.TAG_StripByteCounts);
            if (stripOffsets == null || stripByteCounts == null) {
                throw new ParseException("Lossless JPEG DNG has neither tile nor strip data");
            }
            offsets = stripOffsets.getIntArray();
            byteCounts = stripByteCounts.getIntArray();
            blockWidth = width;
            TIFFTag rowsPerStrip = tags.get(TIFF.TAG_RowsPerStrip);
            int rows = rowsPerStrip != null ? rowsPerStrip.getInt() : 0;
            blockHeight = (rows > 0 && rows < height) ? rows : height;
        }

        if (blockWidth <= 0 || blockHeight <= 0) {
            throw new ParseException("Invalid DNG block size " + blockWidth + "x" + blockHeight);
        }
        if (offsets.length != byteCounts.length) {
            throw new ParseException("Image data offsets and byte counts differ in length");
        }

        int blocksAcross = (width + blockWidth - 1) / blockWidth;
        int blocksDown = (height + blockHeight - 1) / blockHeight;
        long expectedBlocks = (long) blocksAcross * blocksDown;
        if (expectedBlocks != offsets.length) {
            throw new ParseException("Block grid " + blocksAcross + "x" + blocksDown
                    + " does not match " + offsets.length + " blocks of image data");
        }

        long outputBytes = (long) width * height * samplesPerPixel * 2;
        if (outputBytes > Integer.MAX_VALUE - 8) {
            throw new ParseException("Image is too large to decode: " + width + "x" + height);
        }
        byte[] out = new byte[(int) outputBytes];

        byte[] src = wrap.array();
        int base = wrap.arrayOffset();
        int limit = base + wrap.limit();

        TIFFTag bitsPerSample = tags.get(TIFF.TAG_BitsPerSample);
        int tagPrecision = bitsPerSample != null ? bitsPerSample.getInt() : 0;
        int precision = 0;
        char[] scratch = null;

        for (int i = 0; i < offsets.length; i++) {
            int offset = offsets[i];
            int byteCount = byteCounts[i];
            int start = base + offset;
            int stop = start + byteCount;
            if (offset < 0 || byteCount <= 0 || start < base || stop > limit) {
                throw new ParseException("Lossless JPEG block " + i
                        + " lies outside the image data");
            }

            LosslessJpeg.Image image = LosslessJpeg.decode(src, start, stop, scratch);
            scratch = image.samples;

            if (precision == 0) {
                precision = image.precision;
                if (tagPrecision != 0 && tagPrecision != precision) {
                    throw new ParseException("BitsPerSample is " + tagPrecision
                            + " but lossless JPEG uses " + precision + " bits");
                }
            } else if (image.precision != precision) {
                throw new ParseException("Block " + i + " uses " + image.precision
                        + " bit precision, previous blocks use " + precision);
            }

            int bx = (i % blocksAcross) * blockWidth;
            int by = (i / blocksAcross) * blockHeight;
            int needWidth = Math.min(blockWidth, width - bx);
            int needHeight = Math.min(blockHeight, height - by);

            LosslessJpeg.copyBlockSamples(image.samples, out, width, bx, by,
                    blockWidth, blockHeight, needWidth, needHeight, samplesPerPixel);
        }

        return out;
    }

    public void run() {
        long[] prof = Prof.start();
        long[] totalTime = Prof.start();
        NotifHandler.progress(mContext, 1, 0);

        Preferences pref = Preferences.global();

        ByteReader.ReaderWithExif reader = ByteReader.fromUri(mContext, mUri);
        Prof.mark("io-read", prof);
        Log.e(TAG, "Starting processing of " + mFile + " (" + mUri.getPath() + ") size " +
                reader.length);

        ByteBuffer wrap = reader.wrap;

        byte[] format = { wrap.get(), wrap.get() };
        if (!new String(format).equals("II"))
            throw new ParseException("Can only parse Intel byte order");

        short version = wrap.getShort();
        if (version != 42)
            throw new ParseException("Can only parse v42");

        int start = wrap.getInt();
        wrap.position(start);

        SparseArray<TIFFTag> tags = TagParser.parse(wrap);

        TIFFTag subIFD = tags.get(TIFF.TAG_SubIFDs);
        TIFFTag type = tags.get(TIFF.TAG_NewSubfileType);
        if (subIFD != null && type != null && type.getInt() == 1) {
            wrap.position(subIFD.getInt());
            SparseArray<TIFFTag> subTags = TagParser.parse(wrap);
            // IFD0 describes a reduced-resolution preview here; drop its image
            // layout so a preview tile/strip layout cannot override the raw
            // image layout stored in the SubIFD.
            for (int id : new int[] { TIFF.TAG_StripOffsets, TIFF.TAG_StripByteCounts,
                    TIFF.TAG_RowsPerStrip, TIFF.TAG_TileOffsets, TIFF.TAG_TileByteCounts,
                    TIFF.TAG_TileWidth, TIFF.TAG_TileLength, TIFF.TAG_Compression,
                    TIFF.TAG_BitsPerSample, TIFF.TAG_SamplesPerPixel,
                    TIFF.TAG_PhotometricInterpretation }) {
                tags.remove(id);
            }
            for (int i = 0; i < subTags.size(); i++) {
                tags.put(subTags.keyAt(i), subTags.valueAt(i));
            }
        }

        //int rowsPerStrip = tags.get(TIFF.TAG_RowsPerStrip).getInt();
        //if (rowsPerStrip != 1)
        //    throw new ParseException("Can only parse RowsPerStrip = 1");

        SensorParams sensor = new SensorParams();

        // Continue image parsing.
        sensor.inputHeight = getTag(tags, TIFF.TAG_ImageLength).getInt();
        sensor.inputWidth = getTag(tags, TIFF.TAG_ImageWidth).getInt();

        TIFFTag compressionTag = tags.get(TIFF.TAG_Compression);
        int compression = compressionTag != null ? compressionTag.getInt() : 1;

        byte[] rawImageInput;
        if (compression == 1) {
            // Uncompressed strips: unchanged from the original parser.
            int[] stripOffsets = getTag(tags, TIFF.TAG_StripOffsets).getIntArray();
            int[] stripByteCounts = getTag(tags, TIFF.TAG_StripByteCounts).getIntArray();

            if (stripOffsets.length != stripByteCounts.length) {
                throw new RuntimeException("StripOffsets was not equal to StripByteCounts");
            }

            sensor.inputStride = stripByteCounts[0];

            rawImageInput = new byte[sensor.inputWidth * sensor.inputHeight * 2];
            int rawImageOffset = 0;
            for (int i = 0; i < stripOffsets.length; i++) {
                ((ByteBuffer) wrap.position(stripOffsets[i]))
                        .get(rawImageInput, rawImageOffset, stripByteCounts[i]);
                rawImageOffset += stripByteCounts[i];
            }
        } else if (compression == 7) {
            rawImageInput = readLosslessJpeg(wrap, tags, sensor.inputWidth, sensor.inputHeight);
            sensor.inputStride = sensor.inputWidth * 2;
        } else {
            throw new ParseException("Unsupported DNG compression " + compression);
        }
        Prof.mark("raw-decode", prof);

        sensor.cfaVal = getTag(tags, TIFF.TAG_CFAPattern).getByteArray();
        sensor.cfa = CFAPattern.get(sensor.cfaVal);
        sensor.blackLevelPattern = getTag(tags, TIFF.TAG_BlackLevel).getIntArray();
        sensor.whiteLevel = getTag(tags, TIFF.TAG_WhiteLevel).getInt();
        sensor.referenceIlluminant1 = getTag(tags, TIFF.TAG_CalibrationIlluminant1).getInt();
        sensor.referenceIlluminant2 = getTag(tags, TIFF.TAG_CalibrationIlluminant2).getInt();
        TIFFTag CC1 = tags.get(TIFF.TAG_CameraCalibration1);
        TIFFTag CC2 = tags.get(TIFF.TAG_CameraCalibration2);
        if (CC1 != null && CC2 != null) {
            sensor.calibrationTransform1 = CC1.getFloatArray();
            sensor.calibrationTransform2 = CC2.getFloatArray();
        }
        sensor.colorMatrix1 = getTag(tags, TIFF.TAG_ColorMatrix1).getFloatArray();
        sensor.colorMatrix2 = getTag(tags, TIFF.TAG_ColorMatrix2).getFloatArray();
        if (pref.forwardMatrix.get()) {
            TIFFTag fm1 = tags.get(TIFF.TAG_ForwardMatrix1);
            TIFFTag fm2 = tags.get(TIFF.TAG_ForwardMatrix2);
            if (fm1 != null && fm2 != null) {
                sensor.forwardTransform1 = fm1.getFloatArray();
                sensor.forwardTransform2 = fm2.getFloatArray();
            }
        }
        Rational[] asShotNeutral = getTag(tags, TIFF.TAG_AsShotNeutral).getRationalArray();
        sensor.neutralColorPoint = new float[] {
                asShotNeutral[0].floatValue(),
                asShotNeutral[1].floatValue(),
                asShotNeutral[2].floatValue()
        };

        TIFFTag noiseProfile = tags.get(TIFF.TAG_NoiseProfile);
        if (noiseProfile == null) {
            sensor.noiseProfile = new float[6];
        } else {
            sensor.noiseProfile = noiseProfile.getFloatArray();
        }

        int[] defaultCropOrigin = getTag(tags, TIFF.TAG_DefaultCropOrigin).getIntArray();
        sensor.outputOffsetX = defaultCropOrigin[0];
        sensor.outputOffsetY = defaultCropOrigin[1];

        int[] defaultCropSize = getTag(tags, TIFF.TAG_DefaultCropSize).getIntArray();
        Bitmap argbOutput = Bitmap.createBitmap(defaultCropSize[0], defaultCropSize[1], Bitmap.Config.ARGB_8888);

        TIFFTag Op2 = tags.get(TIFF.TAG_OpcodeList2);
        if (Op2 != null) {
            Object[] opParsed = OpParser.parseAll(Op2.getByteArray());
            OpParser.GainMap[] mapPlanes = new OpParser.GainMap[4];

            for (Object o : opParsed) {
                Log.e(TAG, "Parsed opcode: " + o.toString());
                if (o instanceof OpParser.GainMap) {
                    OpParser.GainMap mapPlane = (OpParser.GainMap) o;
                    mapPlanes[(mapPlane.top << 1) | mapPlane.left] = mapPlane;
                }
            }

            if (mapPlanes[0] != null && mapPlanes[1] != null
                    && mapPlanes[2] != null && mapPlanes[3] != null) {
                sensor.gainMapSize = new int[] { mapPlanes[0].mapPointsH, mapPlanes[0].mapPointsV };
                sensor.gainMap = new float[sensor.gainMapSize[0] * sensor.gainMapSize[1] * 4];
                for (int i = 0; i < sensor.gainMap.length; i++) {
                    sensor.gainMap[i] = mapPlanes[i % 4].px[i / 4];
                }
            }
        }

        ProcessParams process = ProcessParams.getPreset(Preferences.postProcess());
        process.saturationMap = new float[] {
                pref.saturationRed.get(),
                pref.saturationYellow.get(),
                pref.saturationGreen.get(),
                pref.saturationCyan.get(),
                pref.saturationBlue.get(),
                pref.saturationIndigo.get(),
                pref.saturationViolet.get(),
                pref.saturationMagenta.get()
        };
        process.satLimit = pref.saturationLimit.get();
        process.denoiseFactor = pref.noiseReduce.get() ? 100 : 0;
        process.exposeFuse = pref.exposeFuse.get();
        process.lce = pref.lce.get();
        process.ahe = pref.ahe.get();

        // Override sensor and process settings with model specific ones
        TIFFTag modelTag = tags.get(TIFF.TAG_Model);
        DeviceMap.Device device = DeviceMap.get(modelTag == null ? "" : modelTag.toString());
        device.sensorCorrection(tags, sensor);
        device.processCorrection(tags, process);

        if (!pref.gainMap.get()) {
            sensor.gainMap = null;
            sensor.gainMapSize = null;
        }

        if (sensor.calibrationTransform1 == null || sensor.calibrationTransform2 == null) {
            sensor.calibrationTransform1 = DIAGONAL;
            sensor.calibrationTransform2 = DIAGONAL;
        }
        Prof.mark("metadata", prof);

        ShaderLoader loader = ShaderLoader.getInstance(mContext);

        final int[] steps = { 0 };
        final long[] lastTimestamp = { System.currentTimeMillis() };
        // The TIFF tags and the raw samples are now copied out of the file buffer. Drop the
        // full DNG byte[] before the GL pipeline allocates textures for a large image.
        wrap = null;
        reader.releaseBuffer();
        try (StagePipeline pipeline = new StagePipeline(
                sensor, process, rawImageInput, argbOutput, loader)) {
            // StagePipeline's PreProcess owns the array until it uploads it; the local reference
            // is not needed and would otherwise keep it alive for the whole conversion.
            rawImageInput = null;
            pipeline.execute((completed, total, tag) -> {
                if (completed > 0) {
                    long ts = System.currentTimeMillis();
                    Log.w(TAG, "Took " + (ts - lastTimestamp[0]) + " ms");
                    lastTimestamp[0] = ts;
                }

                steps[0] = total;
                NotifHandler.progress(mContext, total + ADD_STEPS, completed);
                Log.w(TAG, "Raw conversion step " + tag + ": " + completed + "/" + total);
            });
        }
        Prof.mark("pipeline+close", prof);

        NotifHandler.progress(mContext, steps[0] + ADD_STEPS, steps[0] + STEP_SAVE);
        String savePath = Path.processedPath(pref.savePath.get(), mFile);
        try {
            AtomicFile.write(new File(savePath), out ->
                    argbOutput.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out));
        } catch (IOException e) {
            Log.e(TAG, "Failed to write " + savePath, e);
            throw new ParseException("Could not write JPEG to " + savePath + ": " + e.getMessage());
        } finally {
            argbOutput.recycle();
        }
        Prof.mark("encode-write", prof);

        NotifHandler.progress(mContext, steps[0] + ADD_STEPS, steps[0] + STEP_META);
        try {
            ExifInterface newExif = new ExifInterface(savePath);
            copyAttributes(reader.exif, newExif);

            if (tags.get(TIFF.TAG_FocalLength) != null) {
                newExif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH,
                        tags.get(TIFF.TAG_FocalLength).getRational().toString());
            }

            if (tags.get(TIFF.TAG_FNumber) != null) {
                newExif.setAttribute(ExifInterface.TAG_APERTURE_VALUE,
                        tags.get(TIFF.TAG_FNumber).getRational().toString());
            }

            if (tags.get(TIFF.TAG_ExposureTime) != null) {
                newExif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME,
                        String.valueOf(tags.get(TIFF.TAG_ExposureTime).getFloat()));
            }

            if (tags.get(TIFF.TAG_ISOSpeedRatings) != null) {
                newExif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                        String.valueOf(tags.get(TIFF.TAG_ISOSpeedRatings).getInt()));
            }

            newExif.saveAttributes();
        } catch (Exception e) {
            e.printStackTrace();
        }

        mContext.sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE,
                Uri.fromFile(new File(savePath))));

        NotifHandler.progress(mContext, steps[0] + ADD_STEPS, steps[0] + ADD_STEPS);
        Prof.mark("exif+scan", prof);
        Prof.mark("TOTAL", totalTime);
    }

    @SuppressWarnings("deprecation")
    private static void copyAttributes(ExifInterface oldExif, ExifInterface newExif) {
        String[] tags = {
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_SOFTWARE,
                ExifInterface.TAG_X_RESOLUTION,
                ExifInterface.TAG_Y_RESOLUTION,
        };

        for (String tag : tags) {
            String value = oldExif.getAttribute(tag);
            if (value != null) {
                newExif.setAttribute(tag, value);
            }
        }
    }

}
