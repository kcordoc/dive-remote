package app.diveremote

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.util.Base64
import kotlinx.serialization.Serializable

/** The computer this phone controls, a Mac or a Windows PC. The code calls either one the Mac. The key is encrypted by the Keystore and stays on this device. */
@Serializable
data class Pairing(
    val url: String,
    val key: String,
    /** Set when the Mac made the pairing itself, missing when it came from `remote.json`. */
    val name: String? = null,
    val address: MacAddress? = null,
    /** "macos" or "windows", missing when the pairing came from an older BUA Dive or `remote.json`. */
    val platform: String? = null,
) {
    constructor(address: MacAddress, key: String, name: String?, platform: String? = null) :
        this(address.url(address.hosts[0]), key, name, address, platform)

    val host: String get() = uri(url)?.host ?: ""
    val macName: String get() = name ?: host.substringBefore('.')

    /** Keeps the key out of logs. */
    override fun toString() = "Pairing($macName)"

    companion object {
        /** `diveremote://pair?url=https://….ts.net:8447&key=…` */
        fun from(link: String): Pairing? {
            val items = pairItems(link) ?: return null
            val address = items["url"] ?: return null
            val key = items["key"] ?: return null
            // The key goes out with every request, so only an encrypted tailnet address will do.
            val uri = uri(address) ?: return null
            if (uri.scheme != "https" || uri.host?.endsWith(".ts.net") != true || uri.userInfo != null || key.length < 32) return null
            return Pairing(address.trimEnd('/'), key)
        }
    }
}

/** Where a Mac may answer, and the certificate it has to show. */
@Serializable
data class MacAddress(
    /** In the order to try them: its name, its Wi-Fi or Ethernet addresses, then Tailscale's. */
    val hosts: List<String>,
    val port: Int,
    /** SHA-256 of the certificate, in lowercase hex. */
    val fingerprint: String,
) {
    val macName: String get() = hosts[0].removeSuffix(".local")
    val hasTailscale: Boolean get() = hosts.any(::isTailscale)

    fun url(host: String) = "https://$host:$port"

    companion object {
        private val name = Regex("[A-Za-z0-9-]{1,63}\\.local")

        fun isTailscale(host: String): Boolean {
            val ip = bytes(host) ?: return false
            return ip[0] == 100 && ip[1] in 64..<128
        }

        /** Only names and addresses that stay on the user's own networks. */
        fun isNearby(host: String): Boolean {
            val ip = bytes(host) ?: return name.matches(host)
            return ip[0] == 10 || (ip[0] == 172 && ip[1] in 16..<32) || (ip[0] == 192 && ip[1] == 168) || isTailscale(host)
        }

        private fun bytes(host: String): List<Int>? {
            val parts = host.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 && "$n" == it } ?: return null }
            return parts.takeIf { it.size == 4 }
        }
    }
}

/** A one-time code from the Mac, which it trades for a key. */
data class PairingOffer(val address: MacAddress, val code: String) {
    companion object {
        /** `diveremote://pair?v=2&h=My-Mac.local,192.168.1.5&p=47847&f=…&c=…` */
        fun from(link: String): PairingOffer? {
            val items = pairItems(link) ?: return null
            if (items["v"] != "2") return null
            val hosts = items["h"]?.split(',')?.takeIf { it.size in 1..6 && it.all(MacAddress::isNearby) } ?: return null
            val port = items["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val fingerprint = items["f"]?.let(::base64Url)?.takeIf { it.size == 32 } ?: return null
            val code = items["c"]?.takeIf { it.isNotEmpty() } ?: return null
            return PairingOffer(MacAddress(hosts, port, fingerprint.hex()), code)
        }
    }
}

fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

private fun uri(text: String): URI? = try { URI(text) } catch (_: URISyntaxException) { null }

private fun base64Url(text: String): ByteArray? =
    try { Base64.getUrlDecoder().decode(text) } catch (_: IllegalArgumentException) { null }

/** What a `diveremote://pair` link carries. The first of a repeated name wins. */
private fun pairItems(link: String): Map<String, String>? {
    val uri = uri(link.trim()) ?: return null
    if (uri.scheme != "diveremote" || uri.host != "pair") return null
    val items = mutableMapOf<String, String>()
    for (item in uri.rawQuery.orEmpty().split('&')) {
        val value = try { URLDecoder.decode(item.substringAfter('=', "").replace("+", "%2B"), "UTF-8") } catch (_: IllegalArgumentException) { return null }
        items.putIfAbsent(item.substringBefore('='), value)
    }
    return items
}
