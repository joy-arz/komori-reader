package app.komori

import android.webkit.CookieManager
import androidx.test.platform.app.InstrumentationRegistry
import app.komori.data.SourceSessions
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SourceSessionTest {
    private fun cookiesForCall(client: OkHttpClient, url: String): List<Cookie> {
        var cookies = emptyList<Cookie>()
        // Sample the jar inside the production call's cookie epoch without sending network traffic.
        val offline = client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            cookies = client.cookieJar.loadForRequest(request.url)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("".toResponseBody())
                .build()
        }.build()
        offline.newCall(Request.Builder().url(url).build()).execute().close()
        return cookies
    }

    @Test fun nhentaiAgeVerificationIsPersistedForBrowserAndNativeRequests() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val origin = "https://nhentai.net/"
        val cleared = CountDownLatch(1)
        instrumentation.runOnMainSync {
            CookieManager.getInstance().setCookie(origin, "age_verified=; Max-Age=0; Path=/; Secure") {
                cleared.countDown()
            }
        }
        assertTrue(cleared.await(5, TimeUnit.SECONDS))
        val sessions = SourceSessions(instrumentation.targetContext)
        sessions.prepareVerification("nhentai")
        val browserCookie = CookieManager.getInstance().getCookie(origin).orEmpty()
        assertTrue(browserCookie.split(';').any { it.trim() == "age_verified=1" })
        assertTrue(cookiesForCall(sessions.client(), "${origin}g/1/").any {
            it.name == "age_verified" && it.value == "1"
        })
    }

    @Test fun webViewCookiesReachNativeClientWithPathAndHostIsolation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val origin = "https://nhentai.net/"
        fun setCookie(value: String) {
            val done = CountDownLatch(1)
            instrumentation.runOnMainSync {
                CookieManager.getInstance().setCookie("${origin}g/", value) { done.countDown() }
            }
            assertTrue(done.await(5, TimeUnit.SECONDS))
            CookieManager.getInstance().flush()
        }
        val sessions = SourceSessions(instrumentation.targetContext)
        setCookie("komori_session_test=verified; Path=/g/; Secure; HttpOnly; Max-Age=60")
        try {
            val client = sessions.client()
            assertTrue(cookiesForCall(client, "${origin}g/1/").any {
                it.name == "komori_session_test" && it.value == "verified"
            })
            assertFalse(cookiesForCall(client, "${origin}search/").any {
                it.name == "komori_session_test"
            })
            assertTrue(cookiesForCall(client, "https://images.example.com/g/1/").isEmpty())
            assertTrue(cookiesForCall(client, "http://nhentai.net/g/1/").isEmpty())
            assertTrue(sessions.userAgent.isNotBlank())
        } finally {
            setCookie("komori_session_test=; Path=/g/; Secure; HttpOnly; Max-Age=0")
        }
    }
}
