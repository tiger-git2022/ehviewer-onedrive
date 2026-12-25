package com.hippo.ehviewer.restore

import com.hippo.ehviewer.download.PageRanges
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PandaChaikaDownloadTest {
    private fun buildZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            entries.forEach { (name, data) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun readZip(bytes: ByteArray): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                result[entry.name] = zis.readBytes()
                zis.closeEntry()
            }
        }
        return result
    }

    @Test
    fun selectsSubsetIndicesAndReturnsNullWhenAllPicked() {
        val partial = assertNotNull(PageRanges.parse("2-3, 5"))
        assertEquals(listOf(1, 2, 4), PandaChaikaDownload.selectIndices(partial, 6))

        val all = assertNotNull(PageRanges.parse("1-6"))
        assertNull(PandaChaikaDownload.selectIndices(all, 6))

        val openEndedAll = assertNotNull(PageRanges.parse("1-"))
        assertNull(PandaChaikaDownload.selectIndices(openEndedAll, 6))

        assertNull(PandaChaikaDownload.selectIndices(partial, 0))
    }

    @Test
    fun formatsEntryFilenameWithGalleryPageNumberAndLowercaseExtension() {
        assertEquals("00000001.jpg", PandaChaikaDownload.entryFilename(0, "001.JPG"))
        assertEquals("00000012.png", PandaChaikaDownload.entryFilename(11, "dir/page_12.PNG"))
        assertEquals("00000100.webp", PandaChaikaDownload.entryFilename(99, "sub/100.WeBp"))
        assertEquals("00000005.jpg", PandaChaikaDownload.entryFilename(4, "noext"))
    }

    @Test
    fun filtersZipStreamToOnlyPickedPagesInNaturalOrder() {
        // Deliberately unsorted in source archive + non-image & __MACOSX noise
        val source = buildZip(
            listOf(
                "ch1/page10.png" to "img-10".toByteArray(),
                "ch1/page2.JPG" to "img-2".toByteArray(),
                "ch1/page1.jpg" to "img-1".toByteArray(),
                "ch1/page3.webp" to "img-3".toByteArray(),
                "__MACOSX/._page1.jpg" to "mac-junk".toByteArray(),
                "readme.txt" to "notes".toByteArray(),
            ),
        )
        // Natural order of the 4 images: page1 (0), page2 (1), page3 (2), page10 (3)
        // Pick pages 2 and 4 -> page2.JPG (index 1) and page10.png (index 3)
        val ranges = assertNotNull(PageRanges.parse("2, 4"))
        val filteredOut = ByteArrayOutputStream()
        val result = assertNotNull(
            PandaChaikaDownload.filterZipStream(
                openInput = { ByteArrayInputStream(source) },
                output = filteredOut,
                ranges = ranges,
            ),
        )
        assertEquals(4, result.totalPages)
        assertEquals(2, result.writtenPages)
        assertTrue(result.filtered)

        val entries = readZip(filteredOut.toByteArray())
        assertEquals(setOf("00000002.jpg", "00000004.png"), entries.keys)
        assertContentEquals("img-2".toByteArray(), entries["00000002.jpg"])
        assertContentEquals("img-10".toByteArray(), entries["00000004.png"])
    }

    @Test
    fun skipsFilteringWhenRangesCoverWholeArchive() {
        val source = buildZip(
            listOf(
                "001.jpg" to "a".toByteArray(),
                "002.jpg" to "b".toByteArray(),
                "003.jpg" to "c".toByteArray(),
            ),
        )
        val ranges = assertNotNull(PageRanges.parse("1-3"))
        val out = ByteArrayOutputStream()
        val result = assertNotNull(
            PandaChaikaDownload.filterZipStream(
                openInput = { ByteArrayInputStream(source) },
                output = out,
                ranges = ranges,
            ),
        )
        assertEquals(3, result.totalPages)
        assertEquals(3, result.writtenPages)
        assertFalse(result.filtered)
        assertEquals(0, out.size())
    }
}
