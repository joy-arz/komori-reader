package app.komori.data

import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import okhttp3.HttpUrl.Companion.toHttpUrl

enum class SourceDnsProvider(val id: String, val label: String, internal val endpoint: String? = null,
    internal val bootstrap: List<String> = emptyList()) {
    CLOUDFLARE("cloudflare", "Cloudflare", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1")),
    GOOGLE("google", "Google", "https://dns.google/dns-query", listOf("8.8.8.8", "8.8.4.4")),
    OPENDNS("opendns", "OpenDNS", "https://dns.opendns.com/dns-query", listOf("208.67.222.222", "208.67.220.220")),
    QUAD9("quad9", "Quad9", "https://dns.quad9.net/dns-query", listOf("9.9.9.9", "149.112.112.112")),
    ADGUARD("adguard", "AdGuard DNS (unfiltered)", "https://unfiltered.adguard-dns.com/dns-query", listOf("94.140.14.140", "94.140.14.141")),
    DEVICE("device", "Device DNS");

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: CLOUDFLARE
    }
}

/** The provider is read per lookup, so existing HTTP clients can honor a setting change. */
internal class SourceDns(
    private val provider: () -> SourceDnsProvider,
    private val system: Dns = Dns.SYSTEM,
    resolver: (SourceDnsProvider) -> Dns = ::encryptedDns,
) : Dns {
    private val encrypted = SourceDnsProvider.entries.filter { it.endpoint != null }
        .associateWith { lazy { resolver(it) } }

    override fun lookup(hostname: String): List<InetAddress> {
        val domain = hostname.removeSuffix(".")
        if (domain.endsWith(".local", ignoreCase = true) || !domain.contains('.'))
            return system.lookup(hostname)
        val chosen = encrypted[provider()] ?: return system.lookup(hostname)
        return try { chosen.value.lookup(hostname) }
        catch (_: UnknownHostException) { system.lookup(hostname) }
    }

    companion object {
        val Default: Dns = SourceDns({ SourceDnsProvider.CLOUDFLARE })
    }
}

private fun encryptedDns(provider: SourceDnsProvider): Dns =
    DnsOverHttps.Builder()
        .client(OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build())
        .url(requireNotNull(provider.endpoint).toHttpUrl())
        .bootstrapDnsHosts(provider.bootstrap.map { address ->
            InetAddress.getByAddress(address.split('.').map { it.toInt().toByte() }.toByteArray())
        })
        .includeIPv6(false)
        .build()
