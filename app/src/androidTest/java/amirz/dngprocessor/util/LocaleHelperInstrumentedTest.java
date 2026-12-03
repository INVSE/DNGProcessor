package amirz.dngprocessor.util;

import android.content.Context;
import android.content.res.Configuration;
import android.support.test.InstrumentationRegistry;
import android.support.test.runner.AndroidJUnit4;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

@RunWith(AndroidJUnit4.class)
public class LocaleHelperInstrumentedTest {
    private Context mContext;
    private String mOriginal;

    @Before
    public void setUp() {
        mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        mOriginal = LocaleHelper.getLanguage(mContext);
    }

    @After
    public void tearDown() {
        LocaleHelper.setLanguage(mContext, mOriginal);
    }

    @Test
    public void persistsAndWrapsSupportedLanguages() {
        LocaleHelper.setLanguage(mContext, LocaleHelper.RUSSIAN);
        assertEquals(LocaleHelper.RUSSIAN, LocaleHelper.getLanguage(mContext));

        Context wrapped = LocaleHelper.wrap(mContext);
        Configuration configuration = wrapped.getResources().getConfiguration();
        assertEquals(new Locale("ru"), configuration.getLocales().get(0));
        assertNotEquals(mContext, wrapped);
    }

    @Test
    public void unsupportedLanguageFallsBackToSystem() {
        LocaleHelper.setLanguage(mContext, "xx");
        assertEquals(LocaleHelper.SYSTEM, LocaleHelper.getLanguage(mContext));
        assertEquals(mContext, LocaleHelper.wrap(mContext));
    }
}
