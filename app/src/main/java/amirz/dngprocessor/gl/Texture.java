package amirz.dngprocessor.gl;

import java.nio.Buffer;
import java.nio.ByteBuffer;

import static android.opengl.GLES20.*;
import static android.opengl.GLES30.*;
import static javax.microedition.khronos.opengles.GL10.GL_TEXTURE_2D;
import static javax.microedition.khronos.opengles.GL10.GL_TEXTURE_MAG_FILTER;
import static javax.microedition.khronos.opengles.GL10.GL_TEXTURE_MIN_FILTER;

public class Texture implements AutoCloseable {
    public enum Format {
        Float16,
        UInt16
    }

    public static class Config {
        public int w, h;
        public Buffer pixels;

        public int channels = 1;
        public Format format = Format.Float16;
        public int texFilter = GL_NEAREST;
        public int texWrap = GL_CLAMP_TO_EDGE;
    }

    private final int mWidth, mHeight;
    private final int mChannels;
    private final Format mFormat;
    private final int mTexId;
    /**
     * Framebuffer attaching {@link #mTexId} as color attachment 0. Created lazily by
     * {@link #setFrameBuffer()}, so that drawing into a texture does not allocate a new
     * framebuffer on every draw call.
     */
    private int mFrameBufferId = -1;
    /** Reused staging buffer for {@link #setPixels(byte[])} uploads. */
    private ByteBuffer mBuffer;
    private Runnable mCloseOverride;

    /** Upper bound for one glTexSubImage2D upload from {@link #setPixels(byte[])}. */
    private static final int UPLOAD_CHUNK_BYTES = 4 * 1024 * 1024;

    public Texture(Config config) {
        this(config.w, config.h, config.channels, config.format, config.pixels, config.texFilter,
                config.texWrap);
    }

    @SuppressWarnings("CopyConstructorMissesField")
    public Texture(Texture texture) {
        this(texture.getWidth(), texture.getHeight(), texture.mChannels, texture.mFormat, null);
    }

    public Texture(int w, int h, int channels, Format format, Buffer pixels) {
        this(w, h, channels, format, pixels, GL_NEAREST);
    }

    public Texture(int w, int h, int channels, Format format, Buffer pixels, int texFilter) {
        this(w, h, channels, format, pixels, texFilter, GL_CLAMP_TO_EDGE);
    }

    public Texture(int w, int h, int channels, Format format, Buffer pixels, int texFilter, int texWrap) {
        mWidth = w;
        mHeight = h;
        mChannels = channels;
        mFormat = format;

        int[] texId = new int[1];
        glGenTextures(texId.length, texId, 0);
        mTexId = texId[0];

        // Use a high ID to load buffer.
        glActiveTexture(GL_TEXTURE16);
        glBindTexture(GL_TEXTURE_2D, mTexId);
        glTexImage2D(GL_TEXTURE_2D, 0, internalFormat(), w, h, 0, format(), type(), pixels);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, texFilter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, texFilter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, texWrap);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, texWrap);
    }

    public void setCloseOverride(Runnable closeOverride) {
        mCloseOverride = closeOverride;
    }

    public void setPixels(byte[] bytes) {
        // The constructor allocates immutable storage with glTexImage2D, so this only
        // updates it. Upload in row batches so that a large image never needs a second
        // full-size direct buffer (which could OOM next to the caller's byte[]).
        final int rowStride = mWidth * bytesPerPixel();
        if (rowStride <= 0) {
            return;
        }
        // Ignore trailing bytes; a short array can only provide whole rows.
        final int rows = Math.min(mHeight, bytes.length / rowStride);
        if (rows <= 0) {
            return;
        }

        final int rowsPerChunk = Math.max(1, UPLOAD_CHUNK_BYTES / rowStride);
        final int chunkBytes = Math.min(rows, rowsPerChunk) * rowStride;
        if (mBuffer == null || mBuffer.capacity() < chunkBytes) {
            mBuffer = ByteBuffer.allocateDirect(chunkBytes);
        }

        // Use a high ID to update buffer.
        glActiveTexture(GL_TEXTURE16);
        glBindTexture(GL_TEXTURE_2D, mTexId);

        // Rows in a byte[] are tightly packed; make the chunk boundaries match.
        int[] prevAlignment = new int[1];
        glGetIntegerv(GL_UNPACK_ALIGNMENT, prevAlignment, 0);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        try {
            for (int y = 0; y < rows; y += rowsPerChunk) {
                int chunkRows = Math.min(rowsPerChunk, rows - y);
                int offset = y * rowStride;
                int count = chunkRows * rowStride;

                mBuffer.clear();
                mBuffer.put(bytes, offset, count);
                mBuffer.flip();

                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, y, mWidth, chunkRows, format(), type(),
                        mBuffer);
            }
        } finally {
            glPixelStorei(GL_UNPACK_ALIGNMENT, prevAlignment[0]);
        }
    }

    public void setPixels(Buffer buffer) {
        // Uploads the whole texture at once; storage was allocated by glTexImage2D in the
        // constructor, and the caller owns the buffer, so there is nothing to stage here.
        // Use a high ID to update buffer.
        glActiveTexture(GL_TEXTURE16);
        glBindTexture(GL_TEXTURE_2D, mTexId);
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, mWidth, mHeight, format(), type(), buffer);
    }

    public void setTexHandling(int texFilter, int texWrap) {
        // Use a high ID to update buffer.
        glActiveTexture(GL_TEXTURE16);
        glBindTexture(GL_TEXTURE_2D, mTexId);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, texFilter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, texFilter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, texWrap);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, texWrap);
    }

    void bind(int slot) {
        glActiveTexture(slot);
        glBindTexture(GL_TEXTURE_2D, mTexId);
    }

    /*
    public void enableMipmaps() {
        glGenerateMipmap(GL_TEXTURE_2D);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST_MIPMAP_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
    }
    */

    public void setFrameBuffer() {
        // Create the framebuffer once and reuse it for every draw into this texture.
        // The attachment never changes, so it only has to be set up on creation.
        if (mFrameBufferId == -1) {
            int[] frameBuffer = new int[1];
            glGenFramebuffers(1, frameBuffer, 0);
            mFrameBufferId = frameBuffer[0];
            glBindFramebuffer(GL_FRAMEBUFFER, mFrameBufferId);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, mTexId, 0);
        } else {
            glBindFramebuffer(GL_FRAMEBUFFER, mFrameBufferId);
        }

        glViewport(0, 0, mWidth, mHeight);
    }

    public int getWidth() {
        return mWidth;
    }

    public int getHeight() {
        return mHeight;
    }

    public int getType() {
        return type();
    }

    public Format getFormat() {
        return mFormat;
    }

    public int getFormatInt() {
        return format();
    }

    public int getChannels() {
        return mChannels;
    }

    @Override
    public void close() {
        if (mCloseOverride != null) {
            // Pooled texture: it stays alive with its texture id and framebuffer intact and
            // may be handed out again by TexturePool. Deleting the framebuffer here would
            // leak a new one on the next setFrameBuffer() and leave a stale binding.
            mCloseOverride.run();
            return;
        }
        // FBO ids belong to the current EGL context. GLCore tears the context down only
        // after TexturePool.release(), which clears the close override and routes pooled
        // textures through this branch, so ids are deleted before the context disappears.
        // Granted (non-pooled) textures are closed by the pipeline before the next
        // GLCore.setDimens() call; a texture leaked across contexts would reuse a stale id,
        // which TexturePool.logLeaks() is meant to catch.
        if (mFrameBufferId != -1) {
            glDeleteFramebuffers(1, new int[] { mFrameBufferId }, 0);
            mFrameBufferId = -1;
        }
        glDeleteTextures(1, new int[] { mTexId }, 0);
        mBuffer = null;
    }

    private int bytesPerPixel() {
        // The client-side type is what glTexImage2D/glTexSubImage2D read, not the internal
        // format: Float16 textures take GL_FLOAT (4 bytes) per channel even though they are
        // stored as half floats.
        return mChannels * (type() == GL_FLOAT ? 4 : 2);
    }

    private int internalFormat() {
        switch (mFormat) {
            case Float16:
                switch (mChannels) {
                    case 1: return GL_R16F;
                    case 2: return GL_RG16F;
                    case 3: return GL_RGB16F;
                    case 4: return GL_RGBA16F;
                }
            case UInt16:
                switch (mChannels) {
                    case 1: return GL_R16UI;
                    case 2: return GL_RG16UI;
                    case 3: return GL_RGB16UI;
                    case 4: return GL_RGBA16UI;
                }
        }
        return 0;
    }

    private int format() {
        switch (mFormat) {
            case Float16:
                switch (mChannels) {
                    case 1: return GL_RED;
                    case 2: return GL_RG;
                    case 3: return GL_RGB;
                    case 4: return GL_RGBA;
                }
            case UInt16:
                switch (mChannels) {
                    case 1: return GL_RED_INTEGER;
                    case 2: return GL_RG_INTEGER;
                    case 3: return GL_RGB_INTEGER;
                    case 4: return GL_RGBA_INTEGER;
                }
        }
        return 0;
    }

    private int type() {
        switch (mFormat) {
            case Float16: return GL_FLOAT;
            case UInt16: return GL_UNSIGNED_SHORT;
        }
        return 0;
    }
}
