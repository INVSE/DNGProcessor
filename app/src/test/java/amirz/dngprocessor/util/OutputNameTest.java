package amirz.dngprocessor.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class OutputNameTest {
    @Test
    public void replacesDngExtensionCaseInsensitively() {
        assertEquals("IMG_0001.jpg", OutputName.processed("IMG_0001.DNG", false));
        assertEquals("IMG_0001.jpg", OutputName.processed("IMG_0001.dng", false));
        assertEquals("IMG_0001_DNGP.jpg", OutputName.processed("IMG_0001.DNG", true));
    }

    @Test
    public void keepsExistingJpegNameEvenWithSuffixEnabled() {
        assertEquals("photo.jpg", OutputName.processed("photo.jpg", false));
        assertEquals("photo.jpg", OutputName.processed("photo.jpg", true));
        assertEquals("photo.JPG", OutputName.processed("photo.JPG", true));
    }

    @Test
    public void appendsExtensionToNamesWithoutOne() {
        assertEquals("photo.jpg", OutputName.processed("photo", false));
        assertEquals("photo_DNGP.jpg", OutputName.processed("photo", true));
        assertEquals("photo.jpeg.jpg", OutputName.processed("photo.jpeg", false));
    }

    @Test
    public void nullAndEmptyNamesFallBackToImage() {
        assertEquals("image.jpg", OutputName.processed(null, false));
        assertEquals("image_DNGP.jpg", OutputName.processed(null, true));
        assertEquals("image.jpg", OutputName.processed("", false));
    }

    @Test
    public void stripsPathSeparatorsFromProviderNames() {
        assertEquals("a_b_c.jpg", OutputName.processed("a/b\\c.dng", false));
        assertEquals(".._.._evil.jpg", OutputName.processed("../..\\evil.DNG", false));
    }

    @Test
    public void bareExtensionGetsASuffix() {
        assertEquals(".jpg", OutputName.processed(".dng", false));
        assertEquals("_DNGP.jpg", OutputName.processed(".dng", true));
    }

    @Test
    public void handlesNonAsciiNames() {
        assertEquals("фото.jpg", OutputName.processed("фото.DNG", false));
        assertEquals("фото_DNGP.jpg", OutputName.processed("фото.dng", true));
    }

    @Test
    public void appendsFilmTagBeforeJpegExtension() {
        assertEquals("IMG_0001_Portra400.jpg",
                OutputName.processed("IMG_0001.DNG", false, "Portra400"));
        assertEquals("IMG_0001_DNGP_Velvia50.jpg",
                OutputName.processed("IMG_0001.DNG", true, "Velvia50"));
        assertEquals("IMG_0001_HP5Plus.jpg",
                OutputName.processed("IMG_0001", false, "HP5Plus"));
    }

    @Test
    public void emptyFilmTagKeepsTheOldName() {
        assertEquals("IMG_0001.jpg", OutputName.processed("IMG_0001.DNG", false, ""));
        assertEquals("IMG_0001_DNGP.jpg", OutputName.processed("IMG_0001.DNG", true, ""));
        assertEquals("photo.jpg", OutputName.processed("photo.jpg", false, "Portra400"));
    }
}
