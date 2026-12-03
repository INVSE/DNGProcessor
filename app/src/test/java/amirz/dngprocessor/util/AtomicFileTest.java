package amirz.dngprocessor.util;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class AtomicFileTest {
    private static final String TEMP_SUFFIX = ".tmp-";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static AtomicFile.ContentWriter writer(final String content) {
        return out -> {
            out.write(bytes(content));
            return true;
        };
    }

    private static void assertNoTempFiles(File dir) {
        List<String> names = Arrays.asList(dir.list());
        for (String name : names) {
            assertFalse("stale temp file left behind: " + name, name.contains(TEMP_SUFFIX));
        }
    }

    @Test
    public void writesContentAndLeavesNoTempFile() throws Exception {
        File dir = folder.newFolder("out");
        File target = new File(dir, "image.jpg");

        AtomicFile.write(target, writer("jpeg-bytes"));

        assertTrue(target.isFile());
        assertArrayEquals(bytes("jpeg-bytes"), Files.readAllBytes(target.toPath()));
        assertNoTempFiles(dir);
    }

    @Test
    public void replacesExistingTarget() throws Exception {
        File dir = folder.newFolder("replace");
        File target = new File(dir, "image.jpg");
        assertTrue(target.createNewFile());

        AtomicFile.write(target, writer("new"));

        assertArrayEquals(bytes("new"), Files.readAllBytes(target.toPath()));
        assertNoTempFiles(dir);
    }

    @Test
    public void writesWithoutDiskSync() throws Exception {
        File dir = folder.newFolder("nosync");
        File target = new File(dir, "image.jpg");

        AtomicFile.write(target, false, writer("jpeg-bytes"));

        assertArrayEquals(bytes("jpeg-bytes"), Files.readAllBytes(target.toPath()));
        assertNoTempFiles(dir);
    }

    @Test
    public void missingDirectoryFailsWithoutCreatingAnything() throws Exception {
        File missing = new File(folder.getRoot(), "missing");
        File target = new File(missing, "image.jpg");

        try {
            AtomicFile.write(target, writer("data"));
            fail("expected IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Directory does not exist"));
        }

        assertFalse(missing.exists());
        assertFalse(target.exists());
    }

    @Test
    public void falseFromWriterFailsAndKeepsTargetUntouched() throws Exception {
        File dir = folder.newFolder("false-writer");
        File target = new File(dir, "image.jpg");
        Files.write(target.toPath(), bytes("previous"));

        try {
            AtomicFile.write(target, out -> false);
            fail("expected IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("No data was written"));
        }

        assertArrayEquals(bytes("previous"), Files.readAllBytes(target.toPath()));
        assertNoTempFiles(dir);
    }

    @Test
    public void exceptionFromWriterCleansTempAndKeepsTargetUntouched() throws Exception {
        File dir = folder.newFolder("throwing-writer");
        File target = new File(dir, "image.jpg");
        Files.write(target.toPath(), bytes("previous"));

        try {
            AtomicFile.write(target, out -> {
                out.write(bytes("partial"));
                throw new IOException("encoder failed");
            });
            fail("expected IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("encoder failed"));
        }

        assertArrayEquals(bytes("previous"), Files.readAllBytes(target.toPath()));
        assertNoTempFiles(dir);
    }

    @Test
    public void targetDirectoryIsNotReplaced() throws Exception {
        File dir = folder.newFolder("collision");
        File target = new File(dir, "image.jpg");
        assertTrue(target.mkdir());
        // A non-empty directory cannot be deleted, so the delete+rename fallback must fail too.
        File blocker = new File(target, "keep");
        assertTrue(blocker.createNewFile());

        try {
            AtomicFile.write(target, writer("data"));
            fail("expected IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Target is a directory"));
        }

        assertTrue(target.isDirectory());
        assertTrue(blocker.isFile());
        assertNoTempFiles(dir);
    }
}
