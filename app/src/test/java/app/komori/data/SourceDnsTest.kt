package app.komori.data

import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class SourceDnsTest {
    @Test fun providerIdsAndHttpsEndpointsAreStable() {
        val endpoints = mapOf(
            "cloudflare" to "cloudflare-dns.com", "google" to "dns.google",
            "opendns" to "dns.opendns.com", "quad9" to "dns.quad9.net",
            "adguard" to "unfiltered.adguard-dns.com",
        )
        assertEquals(SourceDnsProvider.CLOUDFLARE, SourceDnsProvider.fromId(null))
        assertEquals(SourceDnsProvider.CLOUDFLARE, SourceDnsProvider.fromId("unknown"))
        assertEquals(SourceDnsProvider.DEVICE, SourceDnsProvider.fromId("device"))
        for ((id, host) in endpoints) {
            val provider = SourceDnsProvider.fromId(id)
            val url = requireNotNull(provider.endpoint).toHttpUrl()
            assertEquals(id, provider.id)
            assertEquals(host, url.host)
            assertEquals("/dns-query", url.encodedPath)
            assertTrue(url.isHttps)
            assertEquals(2, provider.bootstrap.size)
        }
    }

    @Test fun existingResolverUsesNewSelectionAndFallsBackOnlyOnLookupFailure() {
        val systemAddress = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1))
        val encryptedAddress = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 2))
        val calls = mutableListOf<String>()
        var chosen = SourceDnsProvider.GOOGLE
        val system = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                calls += "device:$hostname"
                return listOf(systemAddress)
            }
        }
        val dns = SourceDns({ chosen }, system) { provider ->
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    calls += "${provider.id}:$hostname"
                    if (provider == SourceDnsProvider.OPENDNS) throw UnknownHostException(hostname)
                    return listOf(encryptedAddress)
                }
            }
        }
        assertEquals(listOf(encryptedAddress), dns.lookup("catalog.example"))
        chosen = SourceDnsProvider.OPENDNS
        assertEquals(listOf(systemAddress), dns.lookup("catalog.example"))
        assertEquals(listOf(systemAddress), dns.lookup("test.LOCAL."))
        chosen = SourceDnsProvider.DEVICE
        assertEquals(listOf(systemAddress), dns.lookup("catalog.example"))
        assertEquals(listOf("google:catalog.example", "opendns:catalog.example", "device:catalog.example",
            "device:test.LOCAL.", "device:catalog.example"), calls)
    }
}
