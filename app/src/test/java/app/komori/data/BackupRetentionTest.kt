package app.komori.data

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking

class BackupRetentionTest {
    private val writer = UUID.fromString("7a36be33-8411-4b32-8d61-3541dcac2a0a")
    private val otherWriter = UUID.fromString("e86bd045-0bd1-40b4-9c77-2789f3bdaa87")
    private val epoch = 1700000000000L

    private class Folder : BackupFolder {
        val files = linkedMapOf<String, Pair<String, ByteArray>>()
        val directories = mutableSetOf<String>()
        val deletes = mutableListOf<String>()
        val reads = mutableListOf<String>()
        var corrupt = false
        var listing: (List<BackupDocument>) -> List<BackupDocument> = { it }
        override fun create(name: String, bytes: ByteArray): String {
            files[name] = name to bytes.copyOf()
            return name
        }
        override fun read(id: String): ByteArray {
            reads += id
            return files.getValue(id).second.let { if (corrupt) it + ' '.code.toByte() else it }
        }
        override fun list() = listing(files.map { BackupDocument(it.key, it.value.first, it.key !in directories) })
        override fun delete(id: String): Boolean {
            deletes += id
            return files.remove(id) != null
        }
    }
    private fun bytes(populated: Boolean = false) = BackupCodec.encode(MetadataBackup(
        1700000000000, "test",
        if (populated) listOf(Manga("title", "Saved title", "", "")) else emptyList(),
        if (populated) listOf(Shelf("title", saved = true)) else emptyList(),
        emptyList(), emptyList(), emptyList(), emptyList(),
    ))

    @Test fun emptySecondWriterCannotDisplaceFirstWritersPopulatedBackups() = runBlocking {
        val folder = Folder()
        repeat(3) { BackupRetention.save(folder, bytes(populated = true), 3, writer, epoch + it) }
        val first = folder.files.mapValues { it.value.second.copyOf() }
        repeat(3) { BackupRetention.save(folder, bytes(), 3, otherWriter, epoch + 3 + it) }

        assertEquals("All three populated backups from the first writer must survive",
            first.keys, folder.files.keys.intersect(first.keys))
        first.forEach { (id, bytes) -> assertArrayEquals(bytes, folder.read(id)) }
        assertEquals(3, folder.files.keys.minus(first.keys).size)
    }

    @Test fun verifiedRotationKeepsThreeAndPreservesManualLegacyAndDirectories() = runBlocking {
        val folder = Folder()
        val legacy = "komori-auto-1700000000000-00000000-0000-0000-0000-000000000000.json"
        val directory = fixtureName(writer, epoch - 1)
        folder.create("manual.json", byteArrayOf(1))
        folder.create("komori-auto-not-ours.json", byteArrayOf(2))
        folder.create(legacy, bytes(populated = true))
        folder.create(directory, bytes())
        folder.directories += directory
        repeat(6) { BackupRetention.save(folder, bytes(), 3, writer, epoch + it) }
        val excluded = setOf("manual.json", "komori-auto-not-ours.json", legacy, directory)
        assertTrue(folder.files.keys.containsAll(excluded))
        assertTrue(folder.reads.none { it in excluded })
        assertTrue(folder.deletes.none { it in excluded })
        val automatic = folder.files.keys - excluded
        val oldMatcher = Regex("komori-auto-[0-9]{13}-[a-f0-9-]{36}\\.json")
        assertTrue(oldMatcher.matches(legacy))
        assertTrue(automatic.none(oldMatcher::matches))
        assertEquals(3, automatic.size)
        for (time in epoch + 3..epoch + 5) assertTrue(automatic.any { it.startsWith(prefix(writer, time)) })
        automatic.forEach { assertEquals(epoch, BackupCodec.decode(folder.read(it)).createdAt) }
    }

    @Test fun failedReadBackNeverPrunesPreviousBackupsEvenForValidDifferentBytes() = runBlocking {
        val folder = Folder()
        repeat(3) { BackupRetention.save(folder, bytes(), 3, writer, epoch + it) }
        val before = folder.files.toMap()
        folder.corrupt = true
        assertEquals(BackupCodec.decode(bytes()), BackupCodec.decode(folder.read(before.keys.first())))
        val failure = runCatching { BackupRetention.save(folder, bytes(), 3, writer, epoch + 4) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertTrue(failure!!.message!!.contains("read-back"))
        assertEquals(before, folder.files)
        assertEquals(1, folder.deletes.size)
        assertFalse(folder.deletes.single() in before)
    }

    @Test fun corruptOlderFilesNeverCountTowardQuotaOrGetPruned() = runBlocking {
        val folder = Folder()
        repeat(3) { BackupRetention.save(folder, bytes(), 3, writer, epoch + it) }
        val corrupt = listOf(epoch - 1, epoch + 4).map { folder.create(fixtureName(writer, it), byteArrayOf(1)) }.toSet()
        val failures = BackupRetention.save(folder, bytes(), 3, writer, epoch + 5)
        assertEquals(2, failures)
        assertTrue(folder.files.keys.containsAll(corrupt))
        assertEquals(3, (folder.files.keys - corrupt).size)
        assertEquals(1, folder.deletes.size)
    }

    @Test fun invalidBackupNeverCreatesOrDeletesAnything() = runBlocking {
        val folder = Folder()
        folder.create("manual.json", byteArrayOf(1))
        try { BackupRetention.save(folder, byteArrayOf(1), 3, writer); fail("Invalid backup must fail") }
        catch (_: InvalidBackup) { }
        assertEquals(setOf("manual.json"), folder.files.keys)
    }

    @Test fun interleavedQuotasAreIndependentWithSkewAndNewestWriteIsAlwaysKept() = runBlocking {
        val folder = Folder()
        repeat(8) {
            BackupRetention.save(folder, bytes(populated = true), 3, writer, epoch + it)
            BackupRetention.save(folder, bytes(), 7, otherWriter, epoch + 10_000 + it)
        }
        BackupRetention.save(folder, bytes(populated = true), 3, writer, epoch - 10_000)
        val current = folder.files.keys.last()
        assertTrue(current.startsWith(prefix(writer, epoch - 10_000)))
        assertEquals(3, folder.files.keys.count { it.startsWith("komori-auto-v2-$writer-") })
        assertEquals(7, folder.files.keys.count { it.startsWith("komori-auto-v2-$otherWriter-") })
        assertEquals(10, folder.files.size)
    }

    @Test fun uncertainOwnershipOrIncompleteListingNeverPrunesVerifiedBackups() = runBlocking {
        val folder = Folder()
        repeat(3) { BackupRetention.save(folder, bytes(), 3, writer, epoch + it) }
        val before = folder.files.keys.toSet()
        assertEquals(1, BackupRetention.save(folder, bytes(), 3, null, epoch + 4))
        assertTrue(folder.files.keys.any { it.startsWith("komori-auto-v2-unowned-") })
        folder.listing = { throw IOException("Incomplete provider results") }
        assertEquals(1, BackupRetention.save(folder, bytes(), 3, writer, epoch + 5))
        folder.listing = { rows -> rows.dropLast(1) } // Provider has not made the new verified write visible.
        assertEquals(1, BackupRetention.save(folder, bytes(), 3, writer, epoch + 6))
        folder.listing = { rows -> rows + rows.first() } // Ambiguous ID, despite successful read-back.
        assertEquals(1, BackupRetention.save(folder, bytes(), 3, writer, epoch + 7))
        assertTrue(folder.files.keys.containsAll(before))
        assertEquals(7, folder.files.size)
        assertTrue(folder.deletes.isEmpty())
    }

    @Test fun selectionChangingDuringVerificationSkipsPruning() = runBlocking {
        val folder = Folder()
        repeat(3) { BackupRetention.save(folder, bytes(), 3, writer, epoch + it) }
        var lists = 0
        folder.listing = { if (lists++ == 0) it else it.drop(1) }
        assertEquals(1, BackupRetention.save(folder, bytes(), 3, writer, epoch + 4))
        assertEquals(4, folder.files.size)
        assertTrue(folder.deletes.isEmpty())
    }

    @Test fun switchingFoldersDoesNotPruneThePreviousFolderAndRotationResumesOnReturn() = runBlocking {
        val first = Folder()
        val second = Folder()
        repeat(3) { BackupRetention.save(first, bytes(populated = true), 3, writer, epoch + it) }
        val previous = first.files.toMap()
        repeat(5) { BackupRetention.save(second, bytes(), 3, writer, epoch + 10 + it) }
        assertEquals(previous, first.files)
        assertEquals(3, second.files.size)
        val secondState = second.files.toMap()
        BackupRetention.save(first, bytes(populated = true), 3, writer, epoch + 20)
        assertEquals(3, first.files.size)
        assertEquals(1, first.deletes.size)
        assertEquals(secondState, second.files)
    }

    @Test fun configurationChangeAfterReadBackLeavesPreviousFolderUnpruned() = runBlocking {
        val folder = Folder()
        repeat(3) { BackupRetention.save(folder, bytes(), 3, writer, epoch + it) }
        val original = folder.files.toMap()
        val failures = BackupRetention.save(folder, bytes(), 3, writer, epoch + 4) {
            assertEquals(4, folder.files.size)
            assertTrue(folder.files.keys.last() in folder.reads)
            false
        }
        assertEquals(1, failures)
        assertTrue(folder.files.entries.containsAll(original.entries))
        assertTrue(folder.deletes.isEmpty())
    }

    @Test fun configurationChangeDuringFirstDeleteStopsTheRestOfRotation() = runBlocking {
        val folder = Folder()
        repeat(6) { BackupRetention.save(folder, bytes(), 7, writer, epoch + it) }
        val original = folder.files.toMap()
        // Model a folder switch occurring during the first provider delete.
        val failures = BackupRetention.save(folder, bytes(populated = true), 3, writer, epoch + 10) {
            folder.deletes.isEmpty()
        }
        assertEquals("No further delete may start after the switch", 1, folder.deletes.size)
        assertEquals(1, failures)
        assertEquals(6, folder.files.size)
        assertTrue(folder.files.entries.containsAll((original - folder.deletes.single()).entries))
        assertEquals("title", BackupCodec.decode(folder.files.values.last().second).manga.single().id)
    }

    private fun prefix(writer: UUID, now: Long) = "komori-auto-v2-$writer-${now.toString().padStart(19, '0')}-"
    private fun fixtureName(writer: UUID, now: Long) = "${prefix(writer, now)}00000000-0000-0000-0000-000000000000.json"
}
