package amirz.dngprocessor.util;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.SyncFailedException;

/**
 * Writes a file through a temporary sibling and renames it into place, so a failed or aborted write
 * never leaves a partial file at the final path.
 *
 * <p>The temporary file is created in the target's own directory, which keeps the rename on the same
 * filesystem. {@link File#renameTo(File)} is atomic on POSIX filesystems as long as the target does
 * not exist; when it refuses to replace an existing target, the helper deletes the target and retries
 * the rename (that fallback is not atomic, but it is the best a plain {@code java.io} API offers).
 *
 * <p>The class is plain Java and does not depend on Android, so it can be tested on a JVM.
 */
public final class AtomicFile {
    private static final String TEMP_SUFFIX = ".tmp-";

    /**
     * Writes the contents of the file. Returning {@code false} means the encoder failed to produce
     * output (for example {@code Bitmap.compress()}); the write is then treated as failed.
     */
    public interface ContentWriter {
        boolean writeTo(OutputStream out) throws IOException;
    }

    private AtomicFile() {
    }

    public static void write(File target, ContentWriter writer) throws IOException {
        write(target, true, writer);
    }

    /**
     * @param syncToDisk when true, flush the file to the storage device before
     *                   renaming it into place. Disabling this trades durability
     *                   after a power loss for a shorter write latency.
     */
    public static void write(File target, boolean syncToDisk, ContentWriter writer)
            throws IOException {
        File file = target.getAbsoluteFile();
        File dir = file.getParentFile();
        if (dir == null || !dir.isDirectory()) {
            throw new IOException("Directory does not exist: " + dir);
        }

        File temp = File.createTempFile(file.getName() + TEMP_SUFFIX, null, dir);
        boolean moved = false;
        try {
            FileOutputStream out = new FileOutputStream(temp);
            try {
                if (!writer.writeTo(out)) {
                    throw new IOException("No data was written for " + file);
                }
                out.flush();
                if (syncToDisk) {
                    try {
                        out.getFD().sync();
                    } catch (SyncFailedException ignored) {
                        // Durability is not required for the rename to be atomic; some
                        // external-storage mounts do not support fsync. The close() below
                        // still reports real write errors.
                    }
                }
            } finally {
                out.close();
            }

            if (file.isDirectory()) {
                throw new IOException("Target is a directory: " + file);
            }

            if (!temp.renameTo(file)) {
                // Some filesystems refuse to rename over an existing file. Move the old output
                // aside instead of deleting it, so a second failure cannot lose both files.
                File backup = null;
                if (file.exists()) {
                    backup = new File(dir, file.getName() + ".bak-" + System.nanoTime());
                    if (!file.renameTo(backup)) {
                        throw new IOException("Cannot replace " + file);
                    }
                }
                if (!temp.renameTo(file)) {
                    if (backup != null && !backup.renameTo(file)) {
                        // Last resort: keep the previous output under its backup name.
                        throw new IOException("Cannot replace " + file
                                + "; previous output kept as " + backup);
                    }
                    throw new IOException("Cannot rename " + temp + " to " + file);
                }
                if (backup != null) {
                    //noinspection ResultOfMethodCallIgnored
                    backup.delete();
                }
            }
            moved = true;
        } finally {
            if (!moved) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
    }
}
