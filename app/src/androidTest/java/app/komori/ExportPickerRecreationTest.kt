package app.komori

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.Download
import app.komori.data.LocalFiles
import app.komori.data.chapterDirectory
import app.komori.data.pageFile
import app.komori.ui.ReaderViewModel
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ExportPickerRecreationTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as KomoriApp
    private val authority get() = "${app.packageName}.backup-fixtures"
    private val tree get() = DocumentsContract.buildTreeDocumentUri(authority, "root")
    private val providerRoot get() = File(app.cacheDir, "backup-provider-fixture")
    private val sentinel = "Picker fixture before export".toByteArray()

    @Test fun pickerResultAfterRecreationExportsOriginalChapter() = runBlocking<Unit> {
        fixture {
            val source = seed()
            val destination = document()
            host().use { host ->
                val launch = host.choose(source)
                host.recreateWithoutRelaunch()
                host.result(launch, Activity.RESULT_OK, destination)
                host.assertSuccess()
                assertArchive(source, destination)
            }
        }
    }

    @Test fun cancellationAfterRecreationIsReportedAndNextExportWorks() = runBlocking<Unit> {
        fixture {
            val source = seed()
            val cancelled = document()
            val retry = document()
            host().use { host ->
                val launch = host.choose(source)
                host.recreateWithoutRelaunch()
                host.result(launch, Activity.RESULT_CANCELED, cancelled)
                val message = host.feedback()
                assertTrue("Expected cancellation feedback, got: $message", message.contains("cancel", ignoreCase = true))
                assertUntouched(cancelled)
                host.clearNotice()

                val next = host.choose(source)
                host.result(next, Activity.RESULT_OK, retry)
                host.assertSuccess()
                assertArchive(source, retry)
            }
        }
    }

    @Test fun changedDownloadCannotWriteToPickedDocument() = runBlocking<Unit> {
        assertIneligible("no longer complete") { app.dao.putDownload(it.copy(state = "Paused")) }
    }

    @Test fun deletedDownloadCannotWriteToPickedDocument() = runBlocking<Unit> {
        // Leave the pages readable so a successful write could only come from trusting stale state.
        assertIneligible("no longer exists") { app.dao.removeDownload(it.releaseId) }
    }

    @Test fun restoredTokenWithoutReleaseReportsLostRequestAndKeepsDocument() = runBlocking<Unit> {
        fixture {
            val destination = document()
            val token = UUID.randomUUID().toString()
            // Simulate only the persisted picker token surviving, not its source association.
            val savedState = SavedStateHandle(mapOf("cbzExportPicker" to Bundle().apply {
                putString("token", token)
                putBoolean("launched", true)
            }))
            withContext(Dispatchers.Main) {
                val vm = ReaderViewModel(app, savedState)
                try {
                    vm.completeComicExport(token, destination.uri)
                    val message = vm.notice.value.orEmpty()
                    assertTrue("Expected lost request feedback, got: $message", message.contains("lost", ignoreCase = true))
                    assertNull("A lost request must still be consumed", vm.exportPicker.pending.value)
                    assertNull(vm.localFileStatus.value)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
            assertUntouched(destination)
        }
    }

    @Test fun unavailableProviderReportsFailureAndKeepsDocument() = runBlocking<Unit> {
        fixture {
            val source = seed()
            val destination = document()
            val unavailable = destination.copy(uri = destination.uri.buildUpon()
                .authority("${app.packageName}.absent-export-fixture").build())
            host().use { host ->
                val launch = host.choose(source)
                host.result(launch, Activity.RESULT_OK, unavailable)
                val message = host.feedback()
                assertTrue("Expected destination open failure, got: $message",
                    message.contains("open the export destination", ignoreCase = true))
                assertEquals(message, host.activity().vm.error.value)
                assertUntouched(destination)
            }
        }
    }

    @Test fun secondTapAndLateDuplicateCannotStealAnotherExport() = runBlocking<Unit> {
        fixture {
            val first = seed()
            val second = seed(reversePages = true)
            val duplicate = document()
            val destination = document()
            host().use { host ->
                val launch = host.choose(first)
                host.tap(second)
                assertEquals("Keep a single picker in flight", listOf(launch), host.launches())

                host.recreateWithoutRelaunch()
                host.result(launch, Activity.RESULT_CANCELED)
                assertTrue(host.feedback().contains("cancel", ignoreCase = true))
                host.clearNotice()

                val next = host.choose(second)
                assertNotEquals(launch.requestCode, next.requestCode)
                host.result(launch, Activity.RESULT_OK, duplicate, requireRegistered = false)
                host.result(next, Activity.RESULT_OK, destination)
                host.assertSuccess()
                assertUntouched(duplicate)
                assertArchive(second, destination)
            }
        }
    }

    @Test fun preferredFolderCreatesValidCbzWithoutLaunchingPicker() = runBlocking<Unit> {
        fixture(preferredFolder = tree.toString()) {
            val source = seed()
            val document = document(LocalFiles.exportName(source), create = false)
            host().use { host ->
                host.tap(source)
                host.assertSuccess()
                assertTrue("A preferred folder must bypass CreateDocument", host.launches().isEmpty())
                assertArchive(source, document)
            }
        }
    }

    private suspend fun assertIneligible(reason: String, mutate: suspend (Download) -> Unit) {
        fixture {
            val source = seed()
            val destination = document()
            host().use { host ->
                val launch = host.choose(source)
                host.recreateWithoutRelaunch()
                mutate(source)
                host.result(launch, Activity.RESULT_OK, destination)
                val message = host.feedback()
                assertTrue("Expected '$reason', got: $message", message.contains(reason, ignoreCase = true))
                assertUntouched(destination)
            }
        }
    }

    private data class Page(val extension: String, val bytes: ByteArray)
    private data class Document(val file: File, val uri: Uri)

    private inner class Fixture(private val preferredFolder: String) {
        private val mangaId = "export-picker-${UUID.randomUUID()}"
        private val rows = mutableMapOf<String, List<Page>>()
        private val documents = mutableListOf<File>()

        suspend fun seed(reversePages: Boolean = false): Download {
            val pages = listOf("png", "jpg").map { extension ->
                Page(extension, instrumentation.context.assets.open("images/sample.$extension").use { it.readBytes() })
            }.let { if (reversePages) it.reversed() else it }
            val id = "export-picker-${UUID.randomUUID()}"
            val row = Download(id, mangaId, id, pages.size, pages.size, state = "Complete")
            rows[id] = pages
            pages.forEachIndexed { index, page ->
                pageFile(app, id, index).apply { parentFile!!.mkdirs(); writeBytes(page.bytes) }
            }
            app.dao.putDownload(row)
            return row
        }

        fun document(name: String = "export-picker-${UUID.randomUUID()}.cbz", create: Boolean = true): Document {
            val file = File(providerRoot.apply { mkdirs() }, name)
            assertTrue("Must not reuse a provider document", !file.exists())
            documents += file
            if (create) file.writeBytes(sentinel)
            return Document(file, DocumentsContract.buildDocumentUri(authority, name))
        }

        suspend fun host(): ActivityScenario<ExportPickerTestActivity> {
            val intent = Intent(app, ExportPickerTestActivity::class.java).putExtra("fixture.mangaId", mangaId)
            val scenario = ActivityScenario.launch<ExportPickerTestActivity>(intent)
            try {
                withTimeout(5_000) { scenario.activity().vm.settings.first { it.exportFolder == preferredFolder } }
                compose.waitForIdle()
                return scenario
            } catch (failure: Throwable) {
                scenario.close()
                throw failure
            }
        }

        fun assertArchive(source: Download, destination: Document) {
            val pages = rows.getValue(source.releaseId)
            ZipFile(destination.file).use { zip ->
                val names = pages.mapIndexed { index, page -> "0000${index + 1}.${page.extension}" }
                assertEquals(names, zip.entries().asSequence().map { it.name }.toList())
                names.zip(pages).forEach { (name, page) ->
                    assertArrayEquals(page.bytes, zip.getInputStream(zip.getEntry(name)).use { it.readBytes() })
                }
            }
        }

        suspend fun clean() {
            rows.keys.forEach { id ->
                app.dao.removeDownload(id)
                chapterDirectory(app, id).deleteRecursively()
            }
            documents.forEach { it.delete() }
        }
    }

    private suspend fun fixture(preferredFolder: String = "", block: suspend Fixture.() -> Unit) {
        app.startupRecovery?.join()
        val original = app.settings.flow.first().exportFolder
        val fixture = Fixture(preferredFolder)
        try {
            app.settings.exportFolder(preferredFolder)
            fixture.block()
        } finally {
            try { fixture.clean() } finally { app.settings.exportFolder(original) }
        }
    }

    private fun ActivityScenario<ExportPickerTestActivity>.activity(): ExportPickerTestActivity {
        lateinit var instance: ExportPickerTestActivity
        onActivity { instance = it }
        return instance
    }

    private fun ActivityScenario<ExportPickerTestActivity>.launches(): List<ExportPickerTestActivity.Launch> {
        lateinit var result: List<ExportPickerTestActivity.Launch>
        onActivity { result = it.launches.toList() }
        return result
    }

    private fun ActivityScenario<ExportPickerTestActivity>.recreateWithoutRelaunch() {
        val before = activity()
        recreate()
        compose.waitForIdle()
        assertNotSame("Result must go to a new activity", before, activity())
        assertTrue("Restoring a pending request must not open another picker", launches().isEmpty())
    }

    private fun ActivityScenario<ExportPickerTestActivity>.tap(source: Download) {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(source.releaseId).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag(source.releaseId).performClick()
        compose.waitForIdle()
    }

    private fun ActivityScenario<ExportPickerTestActivity>.choose(source: Download): ExportPickerTestActivity.Launch {
        val count = launches().size
        tap(source)
        val after = launches()
        assertEquals("Exactly one picker launch", count + 1, after.size)
        return after.last().also {
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, it.intent.action)
            assertEquals("application/vnd.comicbook+zip", it.intent.type)
            assertEquals(LocalFiles.exportName(source), it.intent.getStringExtra(Intent.EXTRA_TITLE))
        }
    }

    private fun ActivityScenario<ExportPickerTestActivity>.result(
        launch: ExportPickerTestActivity.Launch,
        resultCode: Int,
        document: Document? = null,
        requireRegistered: Boolean = true,
    ) {
        onActivity {
            val dispatched = it.picker.dispatchResult(launch.requestCode, resultCode, document?.let { Intent().setData(it.uri) })
            if (requireRegistered) assertTrue("The registry lost the launched request code", dispatched)
        }
        compose.waitForIdle()
    }

    private fun ActivityScenario<ExportPickerTestActivity>.clearNotice() = onActivity { it.vm.notice.value = null }

    private suspend fun ActivityScenario<ExportPickerTestActivity>.feedback(): String {
        val vm: ReaderViewModel = activity().vm
        return withTimeoutOrNull(5_000) {
            combine(vm.notice, vm.error) { notice, error -> error ?: notice }.first { it != null }
        } ?: throw AssertionError("No export feedback after the picker result reached the registry")
    }

    private suspend fun ActivityScenario<ExportPickerTestActivity>.assertSuccess() {
        assertEquals("File operation completed", feedback())
    }

    private fun assertUntouched(document: Document) = assertArrayEquals(sentinel, document.file.readBytes())
}
