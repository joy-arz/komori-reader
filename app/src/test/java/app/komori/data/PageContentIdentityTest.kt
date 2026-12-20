package app.komori.data

import org.junit.Assert.*
import org.junit.Test

class PageContentIdentityTest {
    @Test fun downloadRejectsManifestThatWouldFailCheckpointRecovery() {
        val publication = PublishedChapter(java.io.File("unused"))
        publication.requireWritableManifest("first\nsecond", 2)
        for (manifest in listOf("first\nsecond\nunexpected", "first\n ", "first")) {
            assertThrows(ContentFailure::class.java) { publication.requireWritableManifest(manifest, 2) }
        }
    }

    @Test fun nhentaiMediaPathsSurviveDeliveryRotationButContentOrderCountAndExtensionChange() {
        val first = listOf("https://i.nhentai.net/galleries/123/1.jpg", "https://i.nhentai.net/galleries/123/2.png")
        val rotated = first.map { it.replace("i.nhentai.net", "i3.nhentai.net") }
        assertEquals(PageContentIdentity.manifest("nhentai", first), PageContentIdentity.manifest("nhentai", rotated))
        assertTrue(PageContentIdentity.legacyCompatible("nhentai", first.joinToString("\n"), rotated))
        for (changed in listOf(rotated.reversed(), rotated.take(1), rotated.map { it.replace("123", "124") }, rotated.map { it.replace(".jpg", ".webp") }))
            assertNotEquals(PageContentIdentity.manifest("nhentai", first), PageContentIdentity.manifest("nhentai", changed))
    }
    @Test fun parsedNhentaiFixtureDemonstratesTheOldHostSensitiveIdentity() {
        val source = WebSource("nhentai", "https://nhentai.net", okhttp3.OkHttpClient())
        val fixture = checkNotNull(javaClass.getResource("/sources/nhentai-reader.html")).readText()
            .replace("images.example.com", "i.nhentai.net").replace("2.webp.webp", "2.webp")
        val first = source.parsePages(org.jsoup.Jsoup.parse(fixture, "https://nhentai.net/g/9/1/"))
        val rotated = source.parsePages(org.jsoup.Jsoup.parse(fixture.replace("i.nhentai.net", "i3.nhentai.net"), "https://nhentai.net/g/9/1/"))
        assertNotEquals(first.joinToString("\n"), rotated.joinToString("\n"))
        assertEquals(PageContentIdentity.manifest("nhentai", first), PageContentIdentity.manifest("nhentai", rotated))
    }
    @Test fun manhwa18VerifiedImageHostsSurviveRotationButSignedAndCcUrlsStayExact() {
        val first = listOf(
            "https://cdn.manhwa18.com/chapters/manga/chapters/chap-106/1.jpg",
            "https://cdn.manhwa18.net/manhwa18/vnwa/chapters/99597/2.png",
        )
        val rotated = listOf(
            "https://min.manhwa18.net/chapters/manga/chapters/chap-106/1.jpg",
            "https://min.manhwa18.net/manhwa18/vnwa/chapters/99597/2.png",
        )
        assertEquals(PageContentIdentity.manifest("manhwa18", first), PageContentIdentity.manifest("manhwa18", rotated))
        assertTrue(PageContentIdentity.legacyCompatible("manhwa18", first.joinToString("\n"), rotated))
        for (changed in listOf(rotated.reversed(), rotated.take(1), rotated.map { it.replace("1.jpg", "2.jpg") }))
            assertNotEquals(PageContentIdentity.manifest("manhwa18", first), PageContentIdentity.manifest("manhwa18", changed))
        assertNotEquals(
            PageContentIdentity.page("manhwa18", "${first.first()}?token=first"),
            PageContentIdentity.page("manhwa18", "${rotated.first()}?token=second"),
        )
        assertNotEquals(
            PageContentIdentity.page("manhwa18cc", "https://img11.manhwa18.cc/chapters/1.jpg"),
            PageContentIdentity.page("manhwa18cc", "https://img12.manhwa18.cc/chapters/1.jpg"),
        )
        assertNotEquals(
            PageContentIdentity.page("manhwa18", "https://cdn.pornwa.club/643/1/1.jpg"),
            PageContentIdentity.page("manhwa18", "https://cdn.pornwa.us/643/1/1.jpg"),
        )
    }

    @Test fun atsumaruFormatAlternatesKeepResumeIdentityButContentChangesDoNot() {
        val webp = listOf(
            "https://cdn.atsu.moe/static/pages/CtVMyw/8f6056dc8add0a00.webp",
            "https://cdn.atsu.moe/static/pages/CtVMyw/e0d70a08e4ada85a.webp",
        )
        val avif = webp.map { it.replace(".webp", ".avif") }
        assertEquals(PageContentIdentity.manifest("atsu", webp), PageContentIdentity.manifest("atsu", avif))
        assertTrue(PageContentIdentity.legacyCompatible("atsu", webp.joinToString("\n"), avif))
        for (changed in listOf(
            avif.reversed(),
            avif.take(1),
            avif.map { it.replace("CtVMyw", "OtherChapter") },
            avif.map { it.replace("8f6056dc8add0a00", "ffffffffffffffff") },
        )) assertNotEquals(PageContentIdentity.manifest("atsu", avif), PageContentIdentity.manifest("atsu", changed))
        assertNotEquals(
            PageContentIdentity.page("atsu", "https://images.example/static/pages/CtVMyw/8f6056dc8add0a00.webp"),
            PageContentIdentity.page("atsu", "https://images.example/static/pages/CtVMyw/8f6056dc8add0a00.avif"),
        )
    }

    @Test fun hentaiZapFormatAndImageHostRepairsKeepResumeIdentity() {
        val png = listOf(
            "https://m3.hentaizap.com/011/g6w1jvqank/1.png",
            "https://m3.hentaizap.com/011/g6w1jvqank/2.png",
        )
        val jpg = png.map { it.replace(".png", ".jpg") }
        val rotated = jpg.map { it.replace("m3.hentaizap.com", "m11.hentaizap.com") }
        assertEquals(PageContentIdentity.manifest("zap", png), PageContentIdentity.manifest("zap", jpg))
        assertEquals(PageContentIdentity.manifest("zap", png), PageContentIdentity.manifest("zap", rotated))
        assertTrue(PageContentIdentity.legacyCompatible("zap", png.joinToString("\n"), rotated))
        for (changed in listOf(
            rotated.reversed(),
            rotated.take(1),
            rotated.map { it.replace("/1.", "/2.") },
            rotated.map { it.replace("g6w1jvqank", "other") },
        )) assertNotEquals(PageContentIdentity.manifest("zap", png), PageContentIdentity.manifest("zap", changed))
    }

    @Test fun otherSourcesSignedQueriesAndUnrecognizedHostsRemainExact() {
        for (source in listOf("nhentai", "zap", "demonic", "weeb", "manhwa18", "manhwa18cc")) {
            val value = "https://i.nhentai.net/galleries/123/1.jpg?token=first"
            assertNotEquals(PageContentIdentity.page(source, value), PageContentIdentity.page(source, value.replace("first", "second")))
        }
        assertNotEquals(PageContentIdentity.page("zap", "https://i.nhentai.net/galleries/123/1.jpg"), PageContentIdentity.page("zap", "https://i3.nhentai.net/galleries/123/1.jpg"))
        assertEquals("https://evil.invalid/galleries/123/1.jpg", PageContentIdentity.page("nhentai", "https://evil.invalid/galleries/123/1.jpg"))
    }
    @Test fun mangadexQualityIsExplicitAndUnqualifiedLegacyPagesAreNotTrusted() {
        val urls = listOf("https://cdn.example/data/hash/1.jpg")
        assertFalse(PageContentIdentity.legacyCompatible("mangadex", "hash/1.jpg", urls))
        assertFalse(PageContentIdentity.legacyCompatible("mangadex", "hash/1.jpg", urls.map { it.replace("/data/", "/data-saver/") }))
        assertTrue(PageContentIdentity.legacyCompatible("mangadex", "/data/hash/1.jpg", urls))
        assertNotEquals(PageContentIdentity.manifest("mangadex", urls), PageContentIdentity.manifest("mangadex", urls.map { it.replace("/data/", "/data-saver/") }))
        assertFalse(PageContentIdentity.legacyCompatible("mangadex", "old/1.jpg", urls))
    }
}
