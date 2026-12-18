package com.hippo.ehviewer.chapters

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class PandaPagesTest {
    private fun zip(vararg names: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            names.forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(name.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun readsTheIndexFromTheEnd() {
        val bytes = zip("_010.jpg", "_002.jpg", "_001.jpg", "info.txt", "__MACOSX/._001.jpg")
        val (offset, size) = assertNotNull(PandaPages.centralDirectory(bytes))
        val entries = PandaPages.entries(bytes.copyOfRange(offset.toInt(), offset.toInt() + size))
        assertEquals(5, entries.size)
        assertEquals(listOf("_001.jpg", "_002.jpg", "_010.jpg"), PandaPages.pages(entries).map { it.name })
        assertEquals(0L, entries.first().offset)
    }

    @Test
    fun spreadsThePagesTaken() {
        assertEquals(listOf(9, 27, 46, 64, 82), PandaPages.spread(92, 5))
        assertEquals(listOf(0, 1, 2), PandaPages.spread(3, 5))
    }

    @Test
    fun readsFullWidthSignsAsPlainOnes() {
        assertEquals(ChapterTitles.core("[フグタ家] #純愛カノジョ"), ChapterTitles.core("[フグタ家] ＃純愛カノジョ [DL版]"))
    }

    @Test
    fun readsLocalZipIndexAndEntries() {
        val temp = File.createTempFile("pandapages", ".zip")
        try {
            val storedBytes = "stored-image-data".toByteArray()
            val deflatedBytes = "deflated-image-data-".repeat(20).toByteArray()
            ZipOutputStream(temp.outputStream()).use { zos ->
                val stored = ZipEntry("002.png").apply {
                    method = ZipEntry.STORED
                    size = storedBytes.size.toLong()
                    compressedSize = storedBytes.size.toLong()
                    crc = CRC32().apply { update(storedBytes) }.value
                }
                zos.putNextEntry(stored)
                zos.write(storedBytes)
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("001.jpg"))
                zos.write(deflatedBytes)
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("readme.txt"))
                zos.write("ignore".toByteArray())
                zos.closeEntry()
            }
            RandomAccessFile(temp, "r").use { raf ->
                val zip = assertNotNull(PandaPages.indexLocal(raf.channel))
                assertEquals(temp.length(), zip.size)
                assertEquals(listOf("001.jpg", "002.png"), zip.pages.map { it.name })
                assertContentEquals(deflatedBytes, PandaPages.readLocal(raf.channel, zip.pages[0]))
                assertContentEquals(storedBytes, PandaPages.readLocal(raf.channel, zip.pages[1]))
            }
        } finally {
            temp.delete()
        }
    }
}
