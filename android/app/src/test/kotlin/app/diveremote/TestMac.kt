package app.diveremote

import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/** A small HTTPS server on this machine that stands in for the Mac. */
class TestMac(
    host: String,
    port: Int = 0,
    certificate: Certificate = Certificate.RIGHT,
    /** Returns the whole response, or null to hang up without one. */
    private val reply: (Request) -> String? = { ok("{}") },
) {
    /** Made afresh for each test run, so the repo holds no private key. */
    enum class Certificate {
        RIGHT, WRONG;

        val held = HeldCertificate.Builder().build()
        val fingerprint: String get() = MessageDigest.getInstance("SHA-256").digest(held.certificate.encoded).hex()
    }

    data class Request(val path: String, val key: String?, val body: String)

    val requests = CopyOnWriteArrayList<Request>()
    val port: Int get() = listener.localPort

    private val open = CopyOnWriteArrayList<SSLSocket>()
    private val listener: SSLServerSocket

    init {
        val keys = HandshakeCertificates.Builder().heldCertificate(certificate.held).build().keyManager
        val tls = SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(keys), null, null) }
        listener = tls.serverSocketFactory.createServerSocket(if (port == 0) freePort() else port, 50, InetAddress.getByName(host)) as SSLServerSocket
        listener.enabledProtocols = arrayOf("TLSv1.3")
        thread(isDaemon = true) {
            while (true) {
                val socket = try { listener.accept() as SSLSocket } catch (_: java.io.IOException) { break }
                open += socket
                thread(isDaemon = true) { try { serve(socket) } catch (_: java.io.IOException) { } }
            }
        }
    }

    /** Free on both of this machine's addresses, so a test can put a second Mac on the other one. */
    private fun freePort(): Int {
        while (true) {
            val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            try { ServerSocket(port, 1, InetAddress.getByName("::1")).use { return port } } catch (_: java.net.BindException) { }
        }
    }

    fun stop() {
        listener.close()
        open.forEach { it.close() }
    }

    private fun serve(socket: SSLSocket) = socket.use {
        val input = socket.inputStream.buffered()
        fun line(): String? {
            val text = StringBuilder()
            while (true) {
                val next = input.read()
                if (next < 0) return null
                if (next == 10) return text.toString().trimEnd()
                text.append(next.toChar())
            }
        }
        val path = (line() ?: return@use).split(' ')[1]
        val headers = generateSequence { line()?.takeIf { it.isNotEmpty() } }.associate { it.substringBefore(": ").lowercase() to it.substringAfter(": ") }
        val body = input.readNBytes(headers["content-length"]?.toInt() ?: 0).decodeToString()
        val request = Request(path, headers["authorization"], body)
        requests += request
        val text = reply(request) ?: return@use
        socket.outputStream.write(text.toByteArray())
        socket.outputStream.flush()
    }

    companion object {
        fun ok(body: String) = response("200 OK", body)

        fun response(status: String, body: String, headers: String = "") =
            "HTTP/1.1 $status\r\n${headers}Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
    }
}

/** A phone with no network to watch. */
class TestPhone(override var lastRoute: String? = null, override val blocksLocalNetwork: Boolean = false) : Phone {
    override fun watchNetwork(moved: () -> Unit) = AutoCloseable { }
}
