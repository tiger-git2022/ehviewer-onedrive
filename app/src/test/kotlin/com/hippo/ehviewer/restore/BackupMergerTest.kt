package com.hippo.ehviewer.restore

import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.client.parser.ParserUtils
import com.hippo.ehviewer.restore.BackupMerger.Load
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

class BackupMergerTest {
    @Test
    fun eachPageOfTheListFetchesMoreAndGetsThoseFetchedLate() = runBlocking {
        val fetched = mutableListOf<Int>()
        // One gallery a page on the other site, newest first
        val posted = listOf(990L, 970, 890)
        val merger = BackupMerger<Unit>(
            accept = { true },
            sources = listOf { page ->
                fetched += page
                val item = BackupItem(Unit, info(-page.toLong(), posted[page - 1]), minutes(posted[page - 1]))
                BackupPage(listOf(item), listOf(item.posted), hasNext = page < posted.size)
            },
            onFound = {},
            maxPages = 1,
        )
        // A page fetches one page of the other site at most: the first only
        val first = merger.merge(Load.Refresh, null, listOf(info(10, 1000), info(11, 950)), null, "2")
        assertEquals(listOf(10L, -1, 11), first.map { it.gid })
        // The next fetches one more, not all fetched before: the one fetched late for the page above shows on top
        val second = merger.merge(Load.Append, "2", listOf(info(12, 900), info(13, 880)), "1", null)
        assertEquals(listOf(-2L, 12, 13), second.map { it.gid })
        assertEquals(listOf(1, 2), fetched)
    }

    private fun info(gid: Long, minutes: Long) = BaseGalleryInfo(
        gid = gid,
        token = "t$gid",
        title = "g$gid",
        posted = ParserUtils.formatDate(minutes(minutes)),
    )

    private fun minutes(minutes: Long) = 1_700_000_000_000L + minutes * 60_000
}
