package amirz.dngprocessor.util;

import android.content.Context;
import android.support.test.InstrumentationRegistry;
import android.support.test.runner.AndroidJUnit4;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

import amirz.dngprocessor.Preferences;
import amirz.dngprocessor.R;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class PathInstrumentedTest {
    private Context mContext;
    private String mDir;
    private boolean mOriginalSuffix;

    @Before
    public void setUp() {
        mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Preferences.global().applyAll(Utilities.prefs(mContext), mContext.getResources());
        mOriginalSuffix = Preferences.global().suffix.get();
        mDir = "DNGProcessorTest-" + System.nanoTime();
    }

    @After
    public void tearDown() {
        Utilities.prefs(mContext).edit()
                .putBoolean(mContext.getString(R.string.pref_suffix), mOriginalSuffix)
                .commit();
        Preferences.global().applyAll(Utilities.prefs(mContext), mContext.getResources());
        deleteRecursively(new File(Path.ROOT, mDir));
    }

    private void setSuffix(boolean enabled) {
        Utilities.prefs(mContext).edit()
                .putBoolean(mContext.getString(R.string.pref_suffix), enabled)
                .commit();
        Preferences.global().applyAll(Utilities.prefs(mContext), mContext.getResources());
    }

    @Test
    public void createsOutputDirectoryAndNormalisesName() {
        setSuffix(false);
        String path = Path.processedPath(mDir, "IMG_0001.DNG");

        assertEquals(Path.ROOT + File.separator + mDir + File.separator + "IMG_0001.jpg", path);
        assertTrue(new File(Path.ROOT, mDir).isDirectory());
    }

    @Test
    public void honoursSuffixPreference() {
        setSuffix(true);
        assertEquals(Path.ROOT + File.separator + mDir + File.separator + "IMG_0001_DNGP.jpg",
                Path.processedPath(mDir, "IMG_0001.DNG"));
    }

    @Test
    public void keepsAnExistingJpegName() {
        setSuffix(true);
        assertEquals(Path.ROOT + File.separator + mDir + File.separator + "already.jpg",
                Path.processedPath(mDir, "already.jpg"));
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
