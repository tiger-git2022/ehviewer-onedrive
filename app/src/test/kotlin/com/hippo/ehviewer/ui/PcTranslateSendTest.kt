package com.hippo.ehviewer.ui

import com.hippo.ehviewer.pctranslate.PcFolder
import com.hippo.ehviewer.pctranslate.PcLocateMatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PcTranslateSendTest {
    @Test
    fun parsesDateFolderKeysAndRejectsNonDates() {
        assertEquals(20261231, parseDateFolderKey("2026-12-31"))
        assertEquals(20270101, parseDateFolderKey("2027-01-01"))
        assertEquals(20260105, parseDateFolderKey("2026-1-5"))
        assertEquals(20261231, parseDateFolderKey("2026-12-31-2"))
        assertEquals(20261231, parseDateFolderKey("2026-12-31 补"))
        assertEquals(20261231, parseDateFolderKey("2026.12.31"))
        assertEquals(20261231, parseDateFolderKey("2026_12_31"))
        assertEquals(20261231, parseDateFolderKey("20261231"))

        assertNull(parseDateFolderKey("翻译中"))
        assertNull(parseDateFolderKey("misc"))
        assertNull(parseDateFolderKey("2026-13-01"))
        assertNull(parseDateFolderKey("2026-00-10"))
        assertNull(parseDateFolderKey("2026-12-32"))
        assertNull(parseDateFolderKey("2026010199"))
        assertNull(parseDateFolderKey("2026"))
    }

    @Test
    fun dateFoldersComeFirstNewestToOldestThenOtherFoldersInOrder() {
        val input = listOf(
            PcFolder("翻译中"),
            PcFolder("合集"),
            PcFolder("2026-12-28"),
            PcFolder("temp"),
            PcFolder("2026-12-31"),
            PcFolder("2027-01-01"),
            PcFolder("2026-12-31-2"),
            PcFolder("2026-05-03"),
        )
        val ordered = sortPcFolders(input, today = "2027-01-01").map { it.name }
        assertEquals(
            listOf(
                "2027-01-01",
                "2026-12-31-2",
                "2026-12-31",
                "2026-12-28",
                "2026-05-03",
                "翻译中",
                "合集",
                "temp",
            ),
            ordered,
        )
    }

    @Test
    fun todayFolderIsPinnedFirstEvenWhenSameDaySuffixExists() {
        val input = listOf(
            PcFolder("2027-01-01-2"),
            PcFolder("其他"),
            PcFolder("2027-01-01"),
            PcFolder("2026-12-31"),
        )
        val ordered = sortPcFolders(input, today = "2027-01-01").map { it.name }
        assertEquals(
            listOf("2027-01-01", "2027-01-01-2", "2026-12-31", "其他"),
            ordered,
        )
    }

    @Test
    fun preferredLocateFolderSelectsSingleMatchedFolder() {
        val located = mapOf(
            100L to PcLocateMatch(gid = 100L, folder = "2026-12-12", match = "gid"),
            200L to PcLocateMatch(gid = 200L, folder = "2026-12-12", match = "same_work"),
        )
        assertEquals("2026-12-12", resolvePreferredLocateFolder(listOf(100L), located))
        assertEquals("2026-12-12", resolvePreferredLocateFolder(listOf(100L, 200L), located))
        assertEquals("2026-12-12", resolvePreferredLocateFolder(listOf(100L, 300L), located))
    }

    @Test
    fun preferredLocateFolderReturnsNullWhenNoneOrMultipleFolders() {
        val located = mapOf(
            100L to PcLocateMatch(gid = 100L, folder = "2026-12-12"),
            200L to PcLocateMatch(gid = 200L, folder = "2026-12-23"),
        )
        assertNull(resolvePreferredLocateFolder(listOf(300L), located))
        assertNull(resolvePreferredLocateFolder(listOf(100L, 200L), located))
    }
}
