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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

import amirz.dngprocessor.pipeline.StagePipeline;
import amirz.dngprocessor.util.AtomicFile;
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
     * Applies DNG opcode lists in place to the decoded sample buffer. The
     * opcode container is big-endian regardless of the TIFF byte order.
     *
     * <p>A file whose opcode list is malformed or uses an opcode this build
     * cannot apply must still convert: such a list is logged and skipped
     * instead of turning a working DNG into a parse failure.</p>
     */
    private static void applyOpcodeLists(SparseArray<TIFFTag> tags, byte[] raw,
                                         SensorParams sensor, boolean applyGainMap) {
        int[] ids = { TIFF.TAG_OpcodeList1, TIFF.TAG_OpcodeList2, TIFF.TAG_OpcodeList3 };
        for (int n = 0; n < ids.length; n++) {
            TIFFTag tag = tags.get(ids[n]);
            if (tag == null) {
                continue;
            }
            String name = "OpcodeList" + (n + 1);
            try {
                OpcodeList list = OpcodeList.parse(tag.getByteArray());
                if (list.isEmpty()) {
                    continue;
                }
                Log.w(TAG, name + ": ids " + list.ids());
                if (list.isIdentity()) {
                    Log.w(TAG, name + " is identity, skipped");
                    continue;
                }
                String unsupported = list.unsupportedIds();
                if (unsupported.length() > 0) {
                    Log.w(TAG, name + " has opcodes this build does not apply: " + unsupported);
                }
                list.apply(raw, sensor.inputWidth, sensor.inputHeight,
                        sensor.blackLevelPattern, sensor.whiteLevel, applyGainMap);
            } catch (RuntimeException e) {
                Log.w(TAG, name + " ignored: " + e.getMessage());
            }
        }
    }

    /**
     * Decodes tiled or strip-based lossless JPEG (Compression = 7) into the
     * little-endian 16-bit buffer the pipeline expects. Strips are treated as
     * full-width blocks, tiles as a regular grid of TileWidth x TileLength
     * blocks; both share the same block-copy path. The decoded JPEG samples are
     * a flat stream and are wrapped at the block row width, not at the JPEG's
     * own width (a CFA tile may be coded with several interleaved components).
     *
     * @param samplesPerPixel samples per pixel the block grid is assembled for:
     *                        one for CFA, three for LinearRaw RGB
     */
    private static byte[] readLosslessJpeg(ByteBuffer wrap, SparseArray<TIFFTag> tags,
                                           int width, int height, int samplesPerPixel) {
        if (samplesPerPixel < 1) {
            throw new ParseException("Invalid DNG SamplesPerPixel " + samplesPerPixel);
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

    /**
     * Reads uncompressed samples. CFA data is strip-based in this build;
     * LinearRaw may use strips or the tile grid the lossless JPEG reader also
     * accepts.
     */
    private byte[] readUncompressed(ByteBuffer wrap, SparseArray<TIFFTag> tags,
                                    SensorParams sensor, int samplesPerPixel,
                                    int bitsPerSample) {
        int base = wrap.arrayOffset();
        int limit = base + wrap.limit();
        TIFFTag linearizationTag = tags.get(TIFF.TAG_LinearizationTable);
        int[] linearizationTable = linearizationTag != null
                ? linearizationTag.getIntArray() : null;

        if (sensor.linearRaw) {
            int blockWidth = sensor.inputWidth;
            int blockHeight = sensor.inputHeight;
            int[] offsets;
            int[] byteCounts;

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
                offsets = getTag(tags, TIFF.TAG_StripOffsets).getIntArray();
                byteCounts = getTag(tags, TIFF.TAG_StripByteCounts).getIntArray();
                if (offsets.length != byteCounts.length) {
                    throw new ParseException("StripOffsets was not equal to StripByteCounts");
                }
                TIFFTag rowsTag = tags.get(TIFF.TAG_RowsPerStrip);
                int rows = rowsTag != null ? rowsTag.getInt() : 0;
                if (rows > 0 && rows < sensor.inputHeight) {
                    blockHeight = rows;
                }
            }

            return LinearRawReader.read(wrap.array(), base, limit, offsets, byteCounts,
                    sensor.inputWidth, sensor.inputHeight, blockWidth, blockHeight,
                    samplesPerPixel, bitsPerSample, linearizationTable);
        }

        int[] stripOffsets = getTag(tags, TIFF.TAG_StripOffsets).getIntArray();
        int[] stripByteCounts = getTag(tags, TIFF.TAG_StripByteCounts).getIntArray();
        if (stripOffsets.length != stripByteCounts.length) {
            throw new ParseException("StripOffsets was not equal to StripByteCounts");
        }

        TIFFTag rowsTag = tags.get(TIFF.TAG_RowsPerStrip);
        int rowsPerStrip = rowsTag != null ? rowsTag.getInt() : sensor.inputHeight;

        return UncompressedReader.read(wrap.array(), base, limit,
                stripOffsets, stripByteCounts,
                sensor.inputWidth, sensor.inputHeight, rowsPerStrip,
                bitsPerSample, linearizationTable);
    }

    public void run() {
        NotifHandler.progress(mContext, 1, 0);

        Preferences pref = Preferences.global();

        ByteReader.ReaderWithExif reader = ByteReader.fromUri(mContext, mUri);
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

        TIFFTag photometricTag = tags.get(TIFF.TAG_PhotometricInterpretation);
        int photometric = photometricTag != null
                ? photometricTag.getInt() : TIFF.PHOTOMETRIC_CFA;
        // LinearRaw is already demosaiced camera-native colour: three samples
        // per pixel and no CFA pattern. Everything after the sample buffer
        // differs from the Bayer path, so the flag travels in SensorParams.
        sensor.linearRaw = photometric == TIFF.PHOTOMETRIC_LINEAR_RAW;
        if (!sensor.linearRaw && photometricTag != null
                && photometric != TIFF.PHOTOMETRIC_CFA) {
            throw new ParseException("Unsupported DNG photometric interpretation "
                    + photometric + " (only CFA and LinearRaw are supported)");
        }

        TIFFTag bitsTag = tags.get(TIFF.TAG_BitsPerSample);
        int bitsPerSample = bitsTag != null ? bitsTag.getInt() : 16;
        if (bitsTag != null) {
            for (int bits : bitsTag.getIntArray()) {
                if (bits != bitsPerSample) {
                    throw new ParseException("DNG has mixed BitsPerSample values");
                }
            }
        }

        TIFFTag sppTag = tags.get(TIFF.TAG_SamplesPerPixel);
        int samplesPerPixel = sppTag != null ? sppTag.getInt() : 1;
        int decodedSamplesPerPixel = sensor.linearRaw ? LinearRawReader.CHANNELS : 1;
        if (sensor.linearRaw) {
            LinearRawReader.checkSamplesPerPixel(samplesPerPixel);
        } else if (samplesPerPixel != 1) {
            throw new ParseException("CFA DNG with SamplesPerPixel="
                    + samplesPerPixel + " is not supported");
        }

        byte[] rawImageInput;
        if (compression == 1) {
            rawImageInput = readUncompressed(wrap, tags, sensor, samplesPerPixel,
                    bitsPerSample);
            sensor.inputStride = sensor.inputWidth * decodedSamplesPerPixel * 2;
        } else if (compression == 7) {
            rawImageInput = readLosslessJpeg(wrap, tags, sensor.inputWidth, sensor.inputHeight,
                    decodedSamplesPerPixel);
            sensor.inputStride = sensor.inputWidth * decodedSamplesPerPixel * 2;
        } else {
            throw new ParseException("Unsupported DNG compression " + compression);
        }

        TIFFTag blackLevelTag = tags.get(TIFF.TAG_BlackLevel);
        TIFFTag repeatDimTag = tags.get(TIFF.TAG_BlackLevelRepeatDim);
        TIFFTag whiteLevelTag = tags.get(TIFF.TAG_WhiteLevel);
        int defaultWhiteLevel = (1 << bitsPerSample) - 1;
        if (sensor.linearRaw) {
            // A demosaiced image has no 2x2 CFA block: levels are per RGB sample.
            int[] repeatDim = repeatDimTag != null ? repeatDimTag.getIntArray() : null;
            if (repeatDim != null && repeatDim.length >= 2
                    && (long) repeatDim[0] * repeatDim[1] != 1) {
                throw new ParseException("LinearRaw with a "
                        + repeatDim[0] + "x" + repeatDim[1]
                        + " BlackLevelRepeatDim is not supported");
            }
            sensor.channelBlackLevel = RawLevels.expandChannelLevel(
                    blackLevelTag != null ? blackLevelTag.getIntArray() : null,
                    LinearRawReader.CHANNELS, 0);
            sensor.channelWhiteLevel = RawLevels.expandChannelLevel(
                    whiteLevelTag != null ? whiteLevelTag.getIntArray() : null,
                    LinearRawReader.CHANNELS, defaultWhiteLevel);
            for (int c = 0; c < LinearRawReader.CHANNELS; c++) {
                if (sensor.channelWhiteLevel[c] <= sensor.channelBlackLevel[c]) {
                    throw new ParseException("WhiteLevel " + sensor.channelWhiteLevel[c]
                            + " is not above black level " + sensor.channelBlackLevel[c]);
                }
            }
            // Keep the scalar field meaningful for logging and the opcode path.
            sensor.whiteLevel = Math.max(sensor.channelWhiteLevel[0],
                    Math.max(sensor.channelWhiteLevel[1], sensor.channelWhiteLevel[2]));
            sensor.cfa = -1;
        } else {
            sensor.cfaVal = getTag(tags, TIFF.TAG_CFAPattern).getByteArray();
            sensor.cfa = CFAPattern.get(sensor.cfaVal);
            if (sensor.cfa < 0) {
                throw new ParseException("Unsupported CFA pattern "
                        + Arrays.toString(sensor.cfaVal));
            }
            sensor.blackLevelPattern = RawLevels.expandBlackLevel(
                    blackLevelTag != null ? blackLevelTag.getIntArray() : null,
                    repeatDimTag != null ? repeatDimTag.getIntArray() : null);
            sensor.whiteLevel = whiteLevelTag != null
                    ? whiteLevelTag.getInt() : defaultWhiteLevel;
            for (int level : sensor.blackLevelPattern) {
                if (sensor.whiteLevel <= level) {
                    throw new ParseException("WhiteLevel " + sensor.whiteLevel
                            + " is not above black level " + level);
                }
            }
        }

        TIFFTag illuminant1Tag = tags.get(TIFF.TAG_CalibrationIlluminant1);
        TIFFTag illuminant2Tag = tags.get(TIFF.TAG_CalibrationIlluminant2);
        sensor.referenceIlluminant1 = illuminant1Tag != null ? illuminant1Tag.getInt() : 0;
        sensor.referenceIlluminant2 = illuminant2Tag != null
                ? illuminant2Tag.getInt() : sensor.referenceIlluminant1;
        TIFFTag CC1 = tags.get(TIFF.TAG_CameraCalibration1);
        TIFFTag CC2 = tags.get(TIFF.TAG_CameraCalibration2);
        if (CC1 != null && CC2 != null) {
            sensor.calibrationTransform1 = CC1.getFloatArray();
            sensor.calibrationTransform2 = CC2.getFloatArray();
        }
        sensor.colorMatrix1 = getTag(tags, TIFF.TAG_ColorMatrix1).getFloatArray();
        if (sensor.colorMatrix1.length < 9) {
            throw new ParseException("ColorMatrix1 has " + sensor.colorMatrix1.length
                    + " values, expected 9");
        }
        TIFFTag colorMatrix2Tag = tags.get(TIFF.TAG_ColorMatrix2);
        if (colorMatrix2Tag != null) {
            sensor.colorMatrix2 = colorMatrix2Tag.getFloatArray();
            if (sensor.colorMatrix2.length < 9) {
                throw new ParseException("ColorMatrix2 has " + sensor.colorMatrix2.length
                        + " values, expected 9");
            }
        } else {
            // A single-illuminant profile is valid; reuse the first matrix.
            sensor.colorMatrix2 = Arrays.copyOf(sensor.colorMatrix1, 9);
        }
        if (pref.forwardMatrix.get()) {
            TIFFTag fm1 = tags.get(TIFF.TAG_ForwardMatrix1);
            TIFFTag fm2 = tags.get(TIFF.TAG_ForwardMatrix2);
            if (fm1 != null && fm2 != null) {
                sensor.forwardTransform1 = fm1.getFloatArray();
                sensor.forwardTransform2 = fm2.getFloatArray();
            }
        }
        TIFFTag asShotNeutralTag = tags.get(TIFF.TAG_AsShotNeutral);
        Rational[] legacyNeutral = null;
        if (asShotNeutralTag != null) {
            Rational[] asShotNeutral = asShotNeutralTag.getRationalArray();
            if (asShotNeutral.length < 3
                    || asShotNeutral[0] == null || asShotNeutral[1] == null
                    || asShotNeutral[2] == null) {
                throw new ParseException("AsShotNeutral has fewer than 3 values");
            }
            float red = asShotNeutral[0].floatValue();
            float green = asShotNeutral[1].floatValue();
            float blue = asShotNeutral[2].floatValue();
            if (!(red > 0f) || !(green > 0f) || !(blue > 0f)) {
                throw new ParseException("AsShotNeutral contains a non-positive value");
            }
            sensor.neutralColorPoint = new float[]{red, green, blue};
            legacyNeutral = new Rational[] {
                    asShotNeutral[0], asShotNeutral[1], asShotNeutral[2]
            };
        } else {
            TIFFTag whiteXYTag = tags.get(TIFF.TAG_AsShotWhiteXY);
            if (whiteXYTag == null) {
                throw new ParseException(
                        "DNG has neither AsShotNeutral nor AsShotWhiteXY");
            }
            float[] xy = whiteXYTag.getFloatArray();
            if (xy.length < 2) {
                throw new ParseException("AsShotWhiteXY has fewer than 2 values");
            }
            sensor.neutralColorPoint =
                    RawLevels.neutralFromWhiteXY(xy[0], xy[1], sensor.colorMatrix1);
            if (sensor.neutralColorPoint == null) {
                throw new ParseException("Cannot derive the camera neutral from AsShotWhiteXY "
                        + xy[0] + "," + xy[1]);
            }
            legacyNeutral = new Rational[] {
                    toRational(sensor.neutralColorPoint[0]),
                    toRational(sensor.neutralColorPoint[1]),
                    toRational(sensor.neutralColorPoint[2])
            };
        }

        TIFFTag noiseProfile = tags.get(TIFF.TAG_NoiseProfile);
        if (noiseProfile == null) {
            sensor.noiseProfile = new float[6];
        } else {
            sensor.noiseProfile = noiseProfile.getFloatArray();
        }

        TIFFTag activeAreaTag = tags.get(TIFF.TAG_ActiveArea);
        TIFFTag cropOriginTag = tags.get(TIFF.TAG_DefaultCropOrigin);
        TIFFTag cropSizeTag = tags.get(TIFF.TAG_DefaultCropSize);
        int[] crop = RawLevels.defaultCrop(
                activeAreaTag != null ? activeAreaTag.getIntArray() : null,
                cropOriginTag != null ? cropOriginTag.getIntArray() : null,
                cropSizeTag != null ? cropSizeTag.getIntArray() : null,
                sensor.inputWidth, sensor.inputHeight);
        sensor.outputOffsetX = crop[0];
        sensor.outputOffsetY = crop[1];
        Bitmap argbOutput = Bitmap.createBitmap(crop[2], crop[3], Bitmap.Config.ARGB_8888);

        if (sensor.linearRaw) {
            // OpcodeList applies CFA-order black levels and a scalar white level to
            // each sample; that geometry does not exist for interleaved RGB. Skipping
            // the list keeps the image linear and unvignetted instead of corrupting it.
            if (tags.get(TIFF.TAG_OpcodeList1) != null
                    || tags.get(TIFF.TAG_OpcodeList2) != null
                    || tags.get(TIFF.TAG_OpcodeList3) != null) {
                Log.w(TAG, "LinearRaw: opcode lists are not applied");
            }
        } else {
            applyOpcodeLists(tags, rawImageInput, sensor, pref.gainMap.get());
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
        process.filmProfile = Preferences.filmProfile().ordinal();

        // Override sensor and process settings with model specific ones
        TIFFTag modelTag = tags.get(TIFF.TAG_Model);
        DeviceMap.Device device = DeviceMap.get(modelTag == null ? "" : modelTag.toString());
        device.sensorCorrection(tags, sensor);
        device.processCorrection(tags, process);

        if (sensor.calibrationTransform1 == null || sensor.calibrationTransform2 == null) {
            sensor.calibrationTransform1 = DIAGONAL;
            sensor.calibrationTransform2 = DIAGONAL;
        }

        final int[] steps = { 0 };
        final long[] lastTimestamp = { System.currentTimeMillis() };
        // The TIFF tags and the raw samples are now copied out of the file buffer. Drop the
        // full DNG byte[] before the GL pipeline allocates textures for a large image.
        wrap = null;
        reader.releaseBuffer();
        if (!sensor.linearRaw) {
            // The upstream v5 release is the reference image path for this fork. It renders
            // standard CFA DNGs into the same ARGB bitmap with the original 2019 shaders and
            // tone map. LinearRaw stays on the newer StagePipeline.
            amirz.dngprocessor.legacy.Shaders.load(mContext);
            amirz.dngprocessor.legacy.params.SensorParams legacySensor =
                    toLegacySensor(sensor, legacyNeutral);
            amirz.dngprocessor.legacy.params.ProcessParams legacyProcess =
                    amirz.dngprocessor.legacy.params.ProcessParams.getPreset(
                            Preferences.postProcess());
            legacyProcess.saturationMap = process.saturationMap;
            legacyProcess.satLimit = process.satLimit;
            legacyProcess.denoiseFactor = process.denoiseFactor;
            legacyProcess.lce = process.lce;
            legacyProcess.filmProfile = process.filmProfile;

            steps[0] = 4;
            NotifHandler.progress(mContext, steps[0] + ADD_STEPS, 0);
            try (amirz.dngprocessor.legacy.RawConverter converter =
                         new amirz.dngprocessor.legacy.RawConverter(
                                 legacySensor, legacyProcess, rawImageInput, argbOutput)) {
                converter.sensorToIntermediate();
                NotifHandler.progress(mContext, steps[0] + ADD_STEPS, 1);
                converter.analyzeIntermediate();
                NotifHandler.progress(mContext, steps[0] + ADD_STEPS, 2);
                converter.blurIntermediate();
                NotifHandler.progress(mContext, steps[0] + ADD_STEPS, 3);
                converter.intermediateToOutput();
                NotifHandler.progress(mContext, steps[0] + ADD_STEPS, 4);
            }
        } else {
            ShaderLoader loader = ShaderLoader.getInstance(mContext);
            try (StagePipeline pipeline = new StagePipeline(
                    sensor, process, rawImageInput, argbOutput, loader)) {
                // StagePipeline's PreProcess owns the array until it uploads it; the local
                // reference is not needed and would otherwise keep it alive for the whole
                // conversion.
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
        }

        NotifHandler.progress(mContext, steps[0] + ADD_STEPS, steps[0] + STEP_SAVE);
        String filmTag = pref.filmSuffix.get()
                ? Preferences.filmFileTag(process.filmProfile)
                : "";
        String savePath = Path.processedPath(pref.savePath.get(), mFile, filmTag);
        File finalFile = new File(savePath);
        File tempJpeg = new File(mContext.getCacheDir(),
                "dngp-" + System.nanoTime() + ".jpg");

        try {
            try (FileOutputStream out = new FileOutputStream(tempJpeg)) {
                if (!argbOutput.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    throw new IOException("Bitmap.compress() produced no data");
                }
            }

            NotifHandler.progress(mContext, steps[0] + ADD_STEPS, steps[0] + STEP_META);
            writeExif(reader, tags, tempJpeg);

            try {
                AtomicFile.write(finalFile, pref.durableWrite.get(), out -> copy(tempJpeg, out));
            } catch (IOException e) {
                Log.e(TAG, "Failed to write " + savePath, e);
                throw new ParseException("Could not write JPEG to " + savePath + ": "
                        + e.getMessage());
            }
        } catch (IOException e) {
            throw new ParseException("Could not encode JPEG: " + e.getMessage());
        } finally {
            argbOutput.recycle();
            //noinspection ResultOfMethodCallIgnored
            tempJpeg.delete();
        }

        mContext.sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE,
                Uri.fromFile(new File(savePath))));

        NotifHandler.progress(mContext, steps[0] + ADD_STEPS, steps[0] + ADD_STEPS);
    }

    private static Rational toRational(float value) {
        return new Rational(Math.round(value * 1000000f), 1000000);
    }

    private static amirz.dngprocessor.legacy.params.SensorParams toLegacySensor(
            SensorParams sensor, Rational[] neutral) {
        amirz.dngprocessor.legacy.params.SensorParams legacy =
                new amirz.dngprocessor.legacy.params.SensorParams();
        legacy.inputWidth = sensor.inputWidth;
        legacy.inputHeight = sensor.inputHeight;
        legacy.inputStride = sensor.inputStride;
        legacy.cfa = sensor.cfa;
        legacy.cfaVal = sensor.cfaVal;
        legacy.blackLevelPattern = sensor.blackLevelPattern;
        legacy.whiteLevel = sensor.whiteLevel;
        legacy.referenceIlluminant1 = sensor.referenceIlluminant1;
        legacy.referenceIlluminant2 = sensor.referenceIlluminant2;
        legacy.calibrationTransform1 = sensor.calibrationTransform1;
        legacy.calibrationTransform2 = sensor.calibrationTransform2;
        legacy.colorMatrix1 = sensor.colorMatrix1;
        legacy.colorMatrix2 = sensor.colorMatrix2;
        legacy.forwardTransform1 = sensor.forwardTransform1;
        legacy.forwardTransform2 = sensor.forwardTransform2;
        legacy.neutralColorPoint = neutral;
        legacy.noiseProfile = sensor.noiseProfile;
        legacy.outputOffsetX = sensor.outputOffsetX;
        legacy.outputOffsetY = sensor.outputOffsetY;
        return legacy;
    }

    @SuppressWarnings("deprecation")
    private static void copyAttributes(ExifInterface oldExif, ExifInterface newExif) {
        String[] tags = {
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_SOFTWARE,
                ExifInterface.TAG_X_RESOLUTION,
                ExifInterface.TAG_Y_RESOLUTION,
                ExifInterface.TAG_RESOLUTION_UNIT,
                ExifInterface.TAG_FOCAL_LENGTH,
                ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
                ExifInterface.TAG_APERTURE_VALUE,
                ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_EXPOSURE_TIME,
                ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                ExifInterface.TAG_EXPOSURE_PROGRAM,
                ExifInterface.TAG_METERING_MODE,
                ExifInterface.TAG_FLASH,
                ExifInterface.TAG_WHITE_BALANCE,
                ExifInterface.TAG_LENS_MAKE,
                ExifInterface.TAG_LENS_MODEL,
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE,
                ExifInterface.TAG_GPS_ALTITUDE_REF,
                ExifInterface.TAG_GPS_TIMESTAMP,
                ExifInterface.TAG_GPS_DATESTAMP,
        };

        for (String tag : tags) {
            String value = oldExif.getAttribute(tag);
            if (value != null) {
                newExif.setAttribute(tag, value);
            }
        }
    }

    private static void writeExif(ByteReader.ReaderWithExif reader,
                                  SparseArray<TIFFTag> tags, File jpeg) {
        try {
            ExifInterface newExif = new ExifInterface(jpeg.getAbsolutePath());
            if (reader.exif != null) {
                copyAttributes(reader.exif, newExif);
            }

            setString(newExif, ExifInterface.TAG_MAKE, tags, TIFF.TAG_Make);
            setString(newExif, ExifInterface.TAG_MODEL, tags, TIFF.TAG_Model);
            setString(newExif, ExifInterface.TAG_SOFTWARE, tags, TIFF.TAG_Software);
            setString(newExif, ExifInterface.TAG_DATETIME, tags, TIFF.TAG_DateTime);
            setString(newExif, ExifInterface.TAG_DATETIME_ORIGINAL, tags,
                    TIFF.TAG_DateTimeOriginal);

            TIFFTag orientation = tags.get(TIFF.TAG_Orientation);
            if (orientation != null && newExif.getAttribute(ExifInterface.TAG_ORIENTATION) == null) {
                newExif.setAttribute(ExifInterface.TAG_ORIENTATION,
                        String.valueOf(orientation.getInt()));
            }

            TIFFTag focalLength = tags.get(TIFF.TAG_FocalLength);
            if (focalLength != null) {
                newExif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH,
                        focalLength.getRational().toString());
            }

            TIFFTag fNumber = tags.get(TIFF.TAG_FNumber);
            if (fNumber != null) {
                newExif.setAttribute(ExifInterface.TAG_APERTURE_VALUE,
                        fNumber.getRational().toString());
            }

            TIFFTag exposureTime = tags.get(TIFF.TAG_ExposureTime);
            if (exposureTime != null) {
                newExif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME,
                        String.valueOf(exposureTime.getFloat()));
            }

            TIFFTag iso = tags.get(TIFF.TAG_ISOSpeedRatings);
            if (iso != null) {
                newExif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                        String.valueOf(iso.getInt()));
            }

            newExif.saveAttributes();
        } catch (Exception e) {
            Log.e(TAG, "Failed to write EXIF metadata", e);
        }
    }

    private static void setString(ExifInterface exif, String exifTag,
                                  SparseArray<TIFFTag> tags, int tiffTag) {
        if (exif.getAttribute(exifTag) != null) {
            return;
        }
        TIFFTag value = tags.get(tiffTag);
        if (value != null) {
            exif.setAttribute(exifTag, value.toString());
        }
    }

    private static boolean copy(File source, OutputStream out) throws IOException {
        try (InputStream in = new FileInputStream(source)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
        return true;
    }

}
