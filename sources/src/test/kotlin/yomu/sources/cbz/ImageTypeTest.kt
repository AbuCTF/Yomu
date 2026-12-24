package yomu.sources.cbz

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ImageTypeTest {
    @Test fun `knows each format by its first bytes`() {
        assertEquals(ImageType.JPEG, ImageType.of(Samples.jpeg()))
        assertEquals(ImageType.PNG, ImageType.of(Samples.png()))
        assertEquals(ImageType.GIF, ImageType.of(Samples.gif()))
        assertEquals(ImageType.WEBP, ImageType.of(Samples.webp()))
        assertEquals(ImageType.AVIF, ImageType.of(Samples.ftyp("avif", "mif1")))
        assertEquals(ImageType.AVIF, ImageType.of(Samples.ftyp("mif1", "miaf", "avif")))
    }

    @Test fun `heic is not avif, even with the word further on`() = assertNull(ImageType.of(Samples.ftyp("heic", "mif1")))

    @Test fun `anything else is not a picture`() {
        assertNull(ImageType.of(ByteArray(0)))
        assertNull(ImageType.of("<html>".encodeToByteArray()))
        assertNull(ImageType.of("RIFF....WAVE".encodeToByteArray()))
        assertNull(ImageType.of(Samples.bytes(0xFF, 0xD8)))
    }
}
