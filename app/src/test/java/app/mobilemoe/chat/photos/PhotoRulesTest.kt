package app.mobilemoe.chat.photos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class PhotoRulesTest {
    @Test
    fun usesCaptureDateBeforeFilenameAndModification() {
        val modified = Instant.parse("2025-08-16T14:00:00Z").toEpochMilli()
        assertEquals("2023-02", PhotoRules.month("2023:02:14 12:00:00", "IMG_20261207.jpg", modified))
        assertEquals("2026-12", PhotoRules.month(null, "Screenshot_20261207_200100.jpg", modified))
        assertEquals("2025-08", PhotoRules.month(null, "IMG_20260230.jpg", modified, ZoneOffset.UTC))
        assertEquals("日期未知", PhotoRules.month(null, "IMG_1234.jpg", null))
    }

    @Test
    fun labelsScreenshotsAndTextUsingAvailableEvidence() {
        assertEquals(PhotoCategory.SCREENSHOT, PhotoRules.guessedCategory("Screenshot-1207.png", 100))
        assertEquals(PhotoCategory.TEXT, PhotoRules.guessedCategory("发票.jpg", 0))
        assertEquals(PhotoCategory.TEXT, PhotoRules.guessedCategory("IMG_0099.jpg", 24))
        assertEquals(PhotoCategory.OTHER, PhotoRules.guessedCategory("IMG_0099.jpg", 0))
    }

    @Test
    fun matchesOcrWordsTogetherWithTheMonth() {
        val fields = arrayOf("IMG_001.png", "2026-12", "文字资料", "含碳量 0.45%\nFerrite")
        assertTrue(PhotoRules.matches("含碳量 2026-12 fErRiTe", *fields))
        assertFalse(PhotoRules.matches("含碳量 2026-11", *fields))
        assertTrue(PhotoRules.snippet(fields.last(), "含碳量")!!.contains("0.45%"))
        assertNull(PhotoRules.snippet(fields.last(), "2026-12"))
    }

    @Test
    fun preservesFileTypeAndAvoidsCaseInsensitiveNameCollisions() {
        val used = mutableSetOf<String>()
        assertEquals("IMG.jpg", PhotoRules.exportName("IMG.jpg", used))
        assertEquals("img-2.JPG", PhotoRules.exportName("img.JPG", used))
        assertEquals("_folder_bad_name.png", PhotoRules.exportName("/folder/bad:name.png", used))
        assertEquals("图片", PhotoRules.exportName("..", used))
    }
}
