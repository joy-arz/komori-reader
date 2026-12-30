package app.komori.data

import kotlin.coroutines.resume

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import java.io.IOException
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val sourceOrigins =
    linkedMapOf(
        "asura" to "https://asurascans.com",
        "hive" to "https://hivetoons.org",
        "demonic" to "https://demonicscans.org",
        "weeb" to "https://weebcentral.com",
        "atsu" to "https://atsu.moe",
        "atsuadult" to "https://atsu.moe",
        "zap" to "https://hentaizap.com",
        "imhentai" to "https://imhentai.xxx",
        "nhentai" to "https://nhentai.net",
        "manhwa18" to "https://manhwa18.com",
        "manhwa18cc" to "https://manhwa18.cc",
        "manhwadesu" to "https://manhwadesu.email",
        "mangapoi" to "https://mangapoi.cloud",
        "komikdewasa" to "https://komikdewasa.art",
    )

internal data class SourceRequestContext(val key: String, val image: Boolean = false)

internal fun requestSourceForOrigin(url: HttpUrl): String? =
    if (!isSecureSourceOrigin(url)) null else sourceOrigins.keys.firstOrNull { url.host in sourceSessionHosts(it) }

private fun requestSource(request: Request): String? =
    request.tag(SourceRequestContext::class.java)?.key ?: requestSourceForOrigin(request.url) ?:
        request.header("Referer")?.toHttpUrlOrNull()?.let(::requestSourceForOrigin)

interface SourceCookieStore {
    fun read(url: String): String?

    fun write(url: String, cookie: String)

    fun flush()
}

/**
 * The site's own age gate writes this cookie before revealing any server-rendered page. Seeding it
 * keeps the shared browser/native session past the date-of-birth form the user already confirmed.
 * Older WebView CookieManager versions drop cookies carrying SameSite, so leave that attribute off;
 * this top-level navigation is same-site by default.
 */
internal fun sourceVerificationCookie(key: String): String? =
    if (key == "nhentai") "age_verified=1; Max-Age=31536000; Path=/; Secure" else null

private fun ageVerificationHost(host: String) = host == "nhentai.net" || host == "www.nhentai.net"

/** CookieManager applies expiry, domain, path and Secure rules before returning cookies. */
class SourceCookieJar(private val store: SourceCookieStore) : CookieJar {
    private fun allowed(url: HttpUrl) =
        requestSourceForOrigin(url) != null

    private fun ageVerification(url: HttpUrl): Cookie? {
        if (!ageVerificationHost(url.host)) return null
        return runCatching {
                Cookie.Builder()
                    .name("age_verified")
                    .value("1")
                    .hostOnlyDomain(url.host)
                    .path("/")
                    .secure()
                    .build()
            }
            .getOrNull()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!allowed(url)) return emptyList()
        val cookies = store.read(url.toString()).orEmpty().split(';').mapNotNull { part ->
            val name = part.substringBefore('=').trim()
            if (name.isEmpty() || !part.contains('=')) null
            else
                runCatching {
                        Cookie.Builder()
                            .name(name)
                            .value(part.substringAfter('=').trim())
                            .hostOnlyDomain(url.host)
                            .path("/")
                            .secure()
                            .build()
                    }
                    .getOrNull()
        }
        if (cookies.any { it.name == "age_verified" }) return cookies
        return ageVerification(url)?.let { cookies + it } ?: cookies
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!allowed(url)) return
        cookies
            .filter {
                url.host == it.domain || (!it.hostOnly && url.host.endsWith("." + it.domain))
            }
            .forEach { store.write(url.toString(), it.toString()) }
        store.flush()
    }
}

class SourceVerificationRequired(val source: String) :
    IOException(
        "${sourceNames[source] ?: "The source"} requires browser verification. Choose Verify source, complete verification, then retry."
    )

class SourceHttpException(
    val status: Int,
    val source: String,
    val retryAtMillis: Long? = null,
    val deferred: Boolean = false,
    /** CDN image requests are not source pages; a 401/403 there is usually hotlink/WAF noise. */
    val image: Boolean = false,
    /** Final response host only; safe for diagnostics, with no path, query or cookies. */
    val host: String? = null,
    /** Final response URL, used only to select a verified replacement and never presented or logged. */
    internal val location: HttpUrl? = null,
) :
    IOException(
        when (status) {
            403 ->
                if (image) "${sourceNames[source] ?: "The source"} image server denied this page (HTTP 403). Retry the download or try another network."
                else if (source == "mangadex") "MangaDex could not serve this chapter or image (HTTP 403). Refresh the chapter, try another release or try another network."
                else "${sourceNames[source] ?: "The source"} denied access (HTTP 403). Try Verify source. The site may still restrict native access."
            429 ->
                "${sourceNames[source] ?: "The source"} is rate limiting requests (HTTP 429). Wait before retrying."
            404,
            410 ->
                "${sourceNames[source] ?: "The source"} no longer has this page (HTTP $status). Refresh the chapter or try another release."
            503 ->
                "${sourceNames[source] ?: "The source"} is temporarily unavailable (HTTP 503). Wait before retrying."
            526 ->
                "${sourceNames[source] ?: "The source"}'s origin certificate failed Cloudflare's check${host?.let { " for $it" }.orEmpty()} (HTTP 526). This is a source-side outage, not your connection. Retry later."
            else ->
                "${sourceNames[source] ?: "The source"} returned HTTP $status. Please retry later."
        }
    )

fun requiresSourceAction(error: Exception?): Boolean = originalFailure(error).let {
    it is SourceVerificationRequired ||
        (it is SourceHttpException && !it.image && it.source != "mangadex" && it.status in listOf(401, 403))
}

class SourceSessions(context: Context) {
    val userAgent: String = WebSettings.getDefaultUserAgent(context)
    private val manager = CookieManager.getInstance().apply { setAcceptCookie(true) }
    private val paths = context.getSharedPreferences("source-session-paths", Context.MODE_PRIVATE)
    private val pathLock = Any()
    private val resetLock = Mutex()
    private val cookieWrites = SourceCookieEpochs()

    /** Do not hold the reset lock during network I/O. Publish only in the same session. */
    internal suspend fun verifyNative(key: String, test: suspend () -> Unit, publish: suspend () -> Unit) {
        val hosts = sourceSessionHosts(key)
        val before = resetLock.withLock { cookieWrites.snapshot(hosts) }
        test()
        resetLock.withLock {
            currentCoroutineContext().ensureActive()
            if (before == cookieWrites.snapshot(hosts)) publish()
        }
    }

    private fun rememberPath(url: String) {
        val parsed = url.toHttpUrlOrNull() ?: return
        if (parsed.encodedPath.length > 512 || ';' in parsed.encodedPath) return
        synchronized(pathLock) {
            val known = paths.getStringSet(parsed.host, emptySet()).orEmpty().toMutableSet()
            if (parsed.encodedPath !in known) {
                if (known.size >= 64) known.remove(known.first())
                known.add(parsed.encodedPath)
                paths.edit().putStringSet(parsed.host, known).apply()
            }
        }
    }

    /** Persists an automatic source acknowledgement before its browser verification page loads. */
    suspend fun prepareVerification(key: String) = resetLock.withLock {
        withContext(Dispatchers.Main.immediate) {
            val cookie = sourceVerificationCookie(key) ?: return@withContext
            val origin = sourceOrigins.getValue(key).trimEnd('/') + "/"
            suspendCancellableCoroutine<Unit> { continuation ->
                manager.setCookie(origin, cookie) { if (continuation.isActive) continuation.resume(Unit) }
            }
            withContext(Dispatchers.IO) { manager.flush() }
        }
    }

    /** Expires source cookies on root, supported routes and paths used by native requests. */
    suspend fun resetSource(key: String) = resetCookies(sourceSessionHosts(key)) { hosts ->
        val deletes = linkedSetOf<Pair<String, String>>()
        for (host in hosts) {
            val candidates = linkedSetOf("/", "/g/", "/gallery/", "/artist/", "/author/", "/search/", "/login/", "/reader/")
            paths.getStringSet(host, emptySet()).orEmpty().forEach { path ->
                candidates.add(path)
                path.indices.filter { path[it] == '/' }.forEach { candidates.add(path.take(it + 1)) }
            }
            // Cookie matching accepts /g for /g/1/, but expiry requires the exact path.
            candidates.toList().filter { it.length > 1 && it.endsWith('/') }
                .forEach { candidates.add(it.dropLast(1)) }
            val names = candidates.take(256).flatMap { path ->
                manager.getCookie("https://$host$path").orEmpty().split(';').map { it.substringBefore('=').trim() }
            }.filter { it.matches(Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,256}")) }.distinct().take(64)
            for (path in candidates.take(256)) for (name in names) for (domain in listOf("", "; Domain=$host", "; Domain=${host.removePrefix("www.")}")) {
                deletes.add("https://$host$path" to "$name=; Max-Age=0; Path=$path; Secure; HttpOnly$domain")
            }
            android.webkit.WebStorage.getInstance().deleteOrigin("https://$host")
        }
        for ((url, cookie) in deletes) suspendCancellableCoroutine<Unit> { continuation ->
            manager.setCookie(url, cookie) { if (continuation.isActive) continuation.resume(Unit) }
        }
    }

    suspend fun resetAll() = resetCookies(sourceOrigins.keys.flatMap(::sourceSessionHosts).toSet()) {
        suspendCancellableCoroutine<Unit> { continuation ->
            manager.removeAllCookies { if (continuation.isActive) continuation.resume(Unit) }
        }
        android.webkit.WebStorage.getInstance().deleteAllData()
    }

    private suspend fun resetCookies(hosts: Set<String>, clear: suspend (Set<String>) -> Unit) = resetLock.withLock {
        require(hosts.isNotEmpty())
        // Once started, finish the reset even if the calling activity recreates or closes.
        withContext(Dispatchers.Main.immediate + NonCancellable) {
            cookieWrites.beginReset(hosts)
            try {
                clear(hosts)
                withContext(Dispatchers.IO) { manager.flush() }
                synchronized(pathLock) { val edit = paths.edit(); hosts.forEach { edit.remove(it) }; edit.apply() }
            } finally {
                cookieWrites.finishReset(hosts)
            }
        }
    }
    private val jar =
        SourceCookieJar(
            object : SourceCookieStore {
                override fun read(url: String): String? = cookieWrites.current(url) {
                    rememberPath(url)
                    manager.getCookie(url)
                }

                override fun write(url: String, cookie: String) {
                    cookieWrites.current(url) { rememberPath(url); manager.setCookie(url, cookie) }
                }

                override fun flush() = manager.flush()
            }
        )

    fun client(): OkHttpClient =
        MangaDex.client()
            .newBuilder()
            .cookieJar(jar)
            .addInterceptor { chain ->
                val incoming = chain.request()
                val source = requestSource(incoming)
                val explicitContext = incoming.tag(SourceRequestContext::class.java)
                val request =
                    incoming.newBuilder()
                        .tag(SourceRequestContext::class.java, explicitContext ?: source?.let { SourceRequestContext(it) })
                        .header("User-Agent", incoming.header("User-Agent") ?: userAgent)
                        .build()
                SourceCooldowns.check(request, source ?: "source")
                val response = cookieWrites.forCall { chain.proceed(request) }
                if (source != null && response.header("cf-mitigated") == "challenge") {
                    response.close()
                    throw SourceVerificationRequired(source)
                }
                if (source != null && response.code in listOf(401, 403)) {
                    val status = response.code
                    val host = response.request.url.host
                    val image = (explicitContext?.image ?: (response.request.header("Referer") != null)) &&
                        host !in sourceSessionHosts(source)
                    response.close()
                    throw SourceHttpException(
                        status, source, image = image,
                        host = response.request.url.host, location = response.request.url,
                    )
                }
                if (response.code in listOf(429, 503)) {
                    val failure = httpFailure(response, source ?: "source")
                    response.close()
                    throw failure
                }
                response
            }
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                SourceCooldowns.check(request, requestSource(request) ?: "source")
                chain.proceed(request)
            }
            .build()
}

/** OkHttp invokes its cookie jar synchronously while its application interceptor is on-stack. */
internal class SourceCookieEpochs {
    private val lock = Any()
    private val generations = mutableMapOf<String, Long>()
    private val resetting = mutableSetOf<String>()
    private val callEpoch = ThreadLocal<Map<String, Long>>()

    fun snapshot(hosts: Set<String>): Map<String, Long> =
        synchronized(lock) { hosts.associateWith { generations[it] ?: 0L } }

    fun <T> forCall(block: () -> T): T {
        val previous = callEpoch.get()
        callEpoch.set(synchronized(lock) { generations.toMap() })
        return try { block() } finally {
            if (previous == null) callEpoch.remove() else callEpoch.set(previous)
        }
    }

    fun <T> current(url: String, block: () -> T): T? {
        val host = url.toHttpUrlOrNull()?.host ?: return null
        val epoch = callEpoch.get() ?: return null
        return synchronized(lock) {
            if (host !in resetting && (epoch[host] ?: 0L) == (generations[host] ?: 0L)) block() else null
        }
    }

    fun beginReset(hosts: Set<String>) = synchronized(lock) { resetting.addAll(hosts); advance(hosts) }
    fun finishReset(hosts: Set<String>) = synchronized(lock) { advance(hosts); resetting.removeAll(hosts) }
    private fun advance(hosts: Set<String>) = hosts.forEach { generations[it] = (generations[it] ?: 0L) + 1 }
}
