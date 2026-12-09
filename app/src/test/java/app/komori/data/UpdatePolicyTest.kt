package app.komori.data

import java.io.File
import java.security.MessageDigest
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdatePolicyTest {
    private fun offer(tag: String, preview: Boolean = false, hasMetadata: Boolean = true) =
        JSONObject().put("tag_name", tag).put("prerelease", preview).put("body", "Notes for $tag")
            .put("assets", JSONArray().apply { if (hasMetadata) put(JSONObject().put("name", "update.json")) })

    private fun offerManifest(tag: String, code: Int) =
        metadata().put("versionName", tag.removePrefix("v")).put("versionCode", code)
            .put("apkUrl", "$UPDATE_REPO/releases/download/$tag/komori-${tag.removePrefix("v")}.apk")

    @Test fun releaseSelectionFindsStableAfterPreviewsAndTriesLowerValidCandidates() = runBlocking {
        val pages = mutableListOf<Int>()
        val requests = mutableListOf<String>()
        val previews = JSONArray((1..30).map { offer("v2.0.0-beta.$it", preview = true) })
        val stable = JSONArray(listOf(offer("v1.8.0", hasMetadata = false), offer("v1.7.0"), offer("v1.5.0"), offer("v1.6.0")))
        val selected = findUpdateOffer("1.4.0", 100, "stable", listing = { page ->
            pages += page
            if (page == 1) UpdateReleasePage(previews, true) else UpdateReleasePage(stable, false)
        }, manifest = { tag ->
            requests += tag
            when (tag) {
                "v1.7.0" -> offerManifest(tag, 120).put("packageName", "wrong.package")
                "v1.6.0" -> offerManifest(tag, 100)
                else -> offerManifest(tag, 101)
            }
        })
        assertEquals(listOf(1, 2), pages)
        assertEquals(listOf("v1.7.0", "v1.6.0", "v1.5.0"), requests)
        assertEquals("1.5.0", selected?.version)
        assertEquals("Notes for v1.5.0", selected?.releaseNotes)
    }

    @Test fun unavailableMetadataIsNotReportedAsUpToDate() = runBlocking {
        val listing = UpdateReleasePage(JSONArray(listOf(offer("v1.5.0"))), false)
        assertNull(findUpdateOffer("1.4.0", 100, "stable", { listing }, { offerManifest(it, 99) }))
        try {
            findUpdateOffer("1.4.0", 100, "stable", { listing }, { throw IOException("Fixture unavailable") })
            fail("Expected a failed check, not an up-to-date result")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("release metadata"))
        }
        var pages = 0
        try {
            findUpdateOffer("1.4.0", 100, "stable", { pages++; UpdateReleasePage(JSONArray(), true) }, { error("No candidates") })
            fail("Expected bounded incomplete listing to be reported")
        } catch (_: IOException) {
            assertEquals(MAX_RELEASE_PAGES, pages)
        }
    }

    private fun metadata() =
        JSONObject()
            .put("versionName", "0.5.0-alpha.1")
            .put("versionCode", 106)
            .put("packageName", "app.komori.reader")
            .put("apkUrl", "$UPDATE_REPO/releases/download/v0.5.0-alpha.1/komori-0.5.0-alpha.1.apk")
            .put("size", 4)
            .put("sha256", "a".repeat(64))

    @Test
    fun alphaNumbersSortNumerically() {
        assertTrue(UpdatePolicy.compareVersions("v0.5.0-alpha.10", "0.5.0-alpha.2") > 0)
        assertTrue(UpdatePolicy.compareVersions("0.5.0", "0.5.0-alpha.10") > 0)
        assertTrue(UpdatePolicy.compareVersions("0.4.9", "0.5.0-alpha.1") < 0)
        assertEquals(0, UpdatePolicy.compareVersions("v0.5.0-alpha.1", "0.5.0-alpha.1"))
    }

    @Test
    fun acceptsMatchingReleaseManifest() {
        assertEquals(106L, UpdatePolicy.manifest(metadata(), "v0.5.0-alpha.1").code)
    }

    @Test
    fun rejectsWrongRepositoryPackageTagAndOversize() {
        listOf(
                metadata().put("apkUrl", "https://example.com/app.apk"),
                metadata().put("packageName", "other.app"),
                metadata().put("size", 90L * 1024 * 1024),
                metadata().put("sha256", "bad"),
                metadata().put("versionCode", -1),
                metadata().put("versionName", "0.5.0-alpha.2"),
            )
            .forEach { json ->
                assertThrows(IllegalArgumentException::class.java) {
                    UpdatePolicy.manifest(json, "v0.5.0-alpha.1")
                }
            }
    }

    @Test
    fun rejectsInvalidVersionTags() {
        listOf("latest", "1.2", "1.2.3-../../evil", "-1.2.3").forEach {
            assertThrows(IllegalArgumentException::class.java) {
                UpdatePolicy.compareVersions(it, "0.5.0")
            }
        }
    }

    @Test
    fun rejectsCorruptedOrTruncatedDownloads() {
        val file = File.createTempFile("komori-update", ".apk")
        try {
            file.writeText("good")
            val sha =
                MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
                    "%02x".format(it)
                }
            val update = UpdatePolicy.manifest(metadata().put("sha256", sha), "v0.5.0-alpha.1")
            UpdatePolicy.verifyDigest(file, update)
            file.writeText("evil")
            assertThrows(IllegalArgumentException::class.java) {
                UpdatePolicy.verifyDigest(file, update)
            }
            file.writeText("go")
            assertThrows(IllegalArgumentException::class.java) {
                UpdatePolicy.verifyDigest(file, update)
            }
        } finally {
            file.delete()
        }
    }
}
