package app.komori.data

import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CbzInventoryTest {
    @get:Rule val temporary = TemporaryFolder()

    private val page = byteArrayOf(1, 2, 3, 4)
    private val crc = CRC32().apply { update(page) }.value

    private fun archive(comment: String = "") = temporary.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            zip.setComment(comment)
            zip.putNextEntry(ZipEntry("nested/2.png").apply {
                method = ZipEntry.STORED
                size = page.size.toLong()
                this.crc = this@CbzInventoryTest.crc
            })
            zip.write(page)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("1.png"))
            zip.write(page)
            zip.closeEntry()
        }
    }

    private fun ByteArray.u32(offset: Int): Int =
        (0..3).fold(0) { value, i -> value or ((this[offset + i].toInt() and 255) shl (8 * i)) }

    private suspend fun reject(edit: (ByteArray) -> ByteArray) {
        val file = archive()
        file.writeBytes(edit(file.readBytes()))
        try {
            cbzInventory(file)
            fail("An incomplete or inconsistent directory must be rejected")
        } catch (_: ContentFailure) {}
    }

    @Test fun inventoriesStoredAndDescriptorEntriesWithAnArchiveComment() = runBlocking<Unit> {
        val entries = cbzInventory(archive("comment"))
        assertEquals(setOf("nested/2.png", "1.png"), entries.keys)
        assertEquals(CbzEntry(ZipEntry.STORED, 4, 4, crc), entries["nested/2.png"])
        assertEquals(ZipEntry.DEFLATED, entries.getValue("1.png").method)
        assertEquals(4L, entries.getValue("1.png").size)
        assertEquals(crc, entries.getValue("1.png").crc)
    }

    @Test fun rejectsTruncationAndFalseCentralRecordCount() = runBlocking<Unit> {
        reject { it.copyOf(it.u32(it.size - 6)) }
        reject { it.copyOf(it.size - 1) }
        reject { it.apply { this[size - 14] = 1; this[size - 12] = 1 } }
    }

    @Test fun ignoresAnEndSignatureEmbeddedInTheZipComment() = runBlocking<Unit> {
        val file = archive("PK\u0005\u0006" + "\u0000".repeat(18))
        assertEquals(setOf("nested/2.png", "1.png"), cbzInventory(file).keys)
        val bytes = file.readBytes()
        val end = bytes.size - 44
        val fakeEnd = bytes.size - 22
        bytes.putU32(fakeEnd + 8, 2 or (2 shl 16))
        bytes.putU32(fakeEnd + 12, bytes.u32(end + 12) + 22)
        bytes.putU32(fakeEnd + 16, bytes.u32(end + 16))
        file.writeBytes(bytes)
        assertEquals(setOf("nested/2.png", "1.png"), cbzInventory(file).keys)
    }

    @Test fun rejectsDescriptorEntriesWithInconsistentNonzeroLocalMetadata() = runBlocking<Unit> {
        reject { bytes ->
            val secondLocal = 30 + "nested/2.png".length + page.size
            bytes.apply { this[secondLocal + 18] = 1 }
        }
    }

    @Test fun rejectsCentralRecordsPointingAtTheWrongLocalHeader() = runBlocking<Unit> {
        reject { bytes ->
            val first = bytes.u32(bytes.size - 6)
            val second = first + 46 + "nested/2.png".length
            bytes.apply { fill(0, second + 42, second + 46) }
        }
    }

    @Test fun rejectsStoredCompressedSizeDisagreementAndUnindexedBytes() = runBlocking<Unit> {
        reject { bytes ->
            val central = bytes.u32(bytes.size - 6)
            bytes.apply { this[central + 20] = 3 }
        }
        reject { bytes ->
            val central = bytes.u32(bytes.size - 6)
            val firstRecord = bytes.copyOfRange(0, 30 + "nested/2.png".length + page.size)
            val forged = bytes.copyOfRange(0, central) + firstRecord + bytes.copyOfRange(central, bytes.size)
            forged.putU32(central + firstRecord.size + 42, central)
            forged.putU32(forged.size - 6, central + firstRecord.size)
            forged
        }
    }

    @Test fun skipsLargeCentralCommentsWithoutChangingTheInventory() = runBlocking<Unit> {
        val file = archive()
        val bytes = file.readBytes()
        val central = bytes.u32(bytes.size - 6)
        val second = central + 46 + "nested/2.png".length
        val commentSize = 65_535
        val expanded = bytes.copyOfRange(0, second) + ByteArray(commentSize) + bytes.copyOfRange(second, bytes.size)
        expanded[central + 32] = -1
        expanded[central + 33] = -1
        expanded.putU32(expanded.size - 10, bytes.u32(bytes.size - 10) + commentSize)
        file.writeBytes(expanded)
        assertEquals(setOf("nested/2.png", "1.png"), cbzInventory(file).keys)
    }

    @Test fun rejectsUnsupportedZip64EndRecordsInAnOtherwiseSmallArchive() = runBlocking<Unit> {
        reject { bytes ->
            val end = bytes.size - 22
            val central = bytes.u32(bytes.size - 6)
            val size = bytes.u32(bytes.size - 10)
            val extension = ByteArray(76).apply {
                putU32(0, 0x06064b50)
                putU32(4, 44)
                this[12] = 45
                this[14] = 45
                putU32(24, 2)
                putU32(32, 2)
                putU32(40, size)
                putU32(48, central)
                putU32(56, 0x07064b50)
                putU32(64, end)
                putU32(72, 1)
            }
            bytes.copyOf(end) + extension + bytes.copyOfRange(end, bytes.size)
        }
    }

    private fun ByteArray.putU32(offset: Int, value: Int) {
        repeat(4) { i -> this[offset + i] = (value ushr (i * 8)).toByte() }
    }
}
