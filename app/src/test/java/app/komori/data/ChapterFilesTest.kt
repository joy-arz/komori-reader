package app.komori.data

import java.util.UUID
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ChapterFilesTest {
    @Test fun interruptedFirstManifestCanRestartButUnknownOrPublishedFilesCannotBeAdopted() {
        val root = Files.createTempDirectory("komori-manifest").toFile()
        try {
            val chapter = PublishedChapter(root)
            val old = File(root, "0.img").apply { writeText("saved") }
            val stage = chapter.replacement("next").apply { mkdirs() }
            val temp = File(stage, "chapter-control-1234.part").apply { writeText("interrupted") }
            for (name in listOf("0.img", "page-0-123.part", "pending-room-checkpoint", "unknown")) {
                val extra = File(stage, name).apply { writeText("keep") }
                assertThrows(StorageFailure::class.java) { chapter.requireUsableReplacement(stage, 1) }
                assertEquals("keep", extra.readText())
                assertTrue(extra.delete())
            }
            val pointer = File(root, "active-generation").apply { writeText(stage.name) }
            assertThrows(StorageFailure::class.java) { chapter.requireUsableReplacement(stage, 1) }
            assertTrue(pointer.delete())
            chapter.requireUsableReplacement(stage, 1)
            chapter.removeTransferTemporaries(stage)
            assertFalse(temp.exists())
            writeChapterControlFile(File(stage, "manifest"), "next")
            chapter.requireUsableReplacement(stage, 1)
            assertEquals(root, chapter.current())
            assertEquals("saved", old.readText())
        } finally { root.deleteRecursively() }
    }

    @Test
    fun damagedPointerAndAmbiguousStagesAreNotPermissionToDelete() {
        val root = Files.createTempDirectory("komori-stage").toFile()
        val other = Files.createTempDirectory("komori-unknown").toFile()
        try {
            val chapter = PublishedChapter(root)
            val candidate = chapter.replacement("revision").apply { mkdirs() }
            val sentinel = File(other, "unknown").apply { writeText("keep") }
            File(candidate, "manifest").writeText("revision")
            val active = File(root, "active-generation")
            for (name in listOf("../unknown", chapter.replacement("missing").name)) {
                active.writeText(name)
                assertThrows(StorageFailure::class.java) { chapter.pruneSupersededStages("fixture", root) }
                assertTrue(candidate.isDirectory)
                assertEquals("keep", sentinel.readText())
            }
            assertTrue(active.delete())
            Files.createSymbolicLink(File(candidate, "0.img").toPath(), sentinel.toPath())
            chapter.pruneSupersededStages("fixture", root)
            assertThrows(StorageFailure::class.java) { chapter.requireUsableReplacement(candidate, 1) }
            assertTrue(candidate.isDirectory)
            assertEquals("keep", sentinel.readText())
        } finally {
            root.deleteRecursively()
            other.deleteRecursively()
        }
    }

    @Test
    fun deletionWaitsForWriterAndRejectsOldRepair() = runBlocking {
        val id = UUID.randomUUID().toString()
        val token = ChapterFiles.version(id)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val writer = launch {
            ChapterFiles.locked(id) {
                entered.complete(Unit)
                release.await()
                events.add("writer")
            }
        }
        entered.await()
        val deletion =
            launch(start = CoroutineStart.UNDISPATCHED) {
                ChapterFiles.locked(id) {
                    ChapterFiles.invalidate(id)
                    events.add("deleted")
                }
            }
        assertTrue(events.isEmpty())
        release.complete(Unit)
        writer.join()
        deletion.join()
        assertEquals(listOf("writer", "deleted"), events)
        assertNotEquals(token, ChapterFiles.version(id))
    }

    @Test
    fun cancelledWriterReleasesChapterLock() = runBlocking {
        val id = UUID.randomUUID().toString()
        val entered = CompletableDeferred<Unit>()
        val writer = launch {
            ChapterFiles.locked(id) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        writer.cancelAndJoin()
        withTimeout(1000) { ChapterFiles.locked(id) { ChapterFiles.invalidate(id) } }
    }
}
