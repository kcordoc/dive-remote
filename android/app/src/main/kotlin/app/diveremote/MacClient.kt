package app.diveremote

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.TlsVersion

class MacError(val status: Int, override val message: String) : Exception(message) {
    /** The Mac's screen no longer matches the list on the phone. */
    val isStale get() = status == 409
}

@Serializable
data class MacWindow(val id: Int, val app: String, val title: String, val front: Boolean, val minimized: Boolean)

@Serializable
data class MacNode(
    val id: String,
    val role: String,
    val name: String,
    val help: String? = null,
    val state: String? = null,
    val value: String? = null,
    val interactive: Boolean,
    val enabled: Boolean,
    val focused: Boolean,
    val protected: Boolean,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
)

@Serializable
data class MacApp(val name: String, val target: String)

@Serializable
data class RunStep(val n: Int, val kind: String, val title: String) {
    /** The Mac ends each step with how long it took, such as "(15ms)". */
    val label get() = title.replace(duration, "")
}

private val duration = Regex("\\s\\(\\d+ ?ms\\)$")

@Serializable
data class StatusReply(
    /** Missing from an older BUA Dive, which only answers phones on a Mac. */
    val platform: String? = null,
    val front: MacWindow,
    val main_model: String,
    val local_model: String? = null,
    val local_control: Boolean? = null,
    val models: List<ModelChoice>? = null,
    val running: Boolean,
)

@Serializable
data class ModelChoice(val id: String, val name: String)

@Serializable
data class ObserveReply(val snapshot: Int, val window: MacWindow, val sparse: Boolean, val nodes: List<MacNode>)

@Serializable
data class ActReply(
    val ok: Boolean,
    val needs_approval: String? = null,
    /** Goes back with the same action once the user says yes. */
    val approval: Long? = null,
)

@Serializable
data class AppsReply(val windows: List<MacWindow>, val apps: List<MacApp>)

@Serializable
data class RunReply(
    val running: Boolean,
    val pending: Pending? = null,
    val goal: String? = null,
    val brain: String? = null,
    val steps: List<RunStep>,
    val next: Int,
    val success: Boolean? = null,
    val summary: String? = null,
    val run: Int? = null,
    val queue: List<QueuedTask>? = null,
    val done: List<FinishedTask>? = null,
) {
    @Serializable
    data class Pending(val id: Int, val action: String, val target: String)
}

@Serializable
data class QueuedTask(val id: Int, val goal: String, val brain: String)

@Serializable
data class FinishedTask(val id: Int, val goal: String, val success: Boolean, val summary: String)

@Serializable
data class StartReply(val ok: Boolean, val queued: Boolean? = null)

@Serializable
data class PointerReply(val x: Int, val y: Int)

@Serializable
data class BrainReply(val loaded: Boolean, val text: String)

@Serializable
data class OKReply(val ok: Boolean)

@Serializable
private class PairReply(val key: String, val name: String? = null, val platform: String? = null)

/** `rect` is the part of the Mac's screen the picture shows, in the coordinates a click uses. */
class ScreenShot(val jpeg: ByteArray, val rect: Rect)

/** One look at the Mac. `shot` is null when nothing changed since the frame the phone already has. */
class ScreenFrame(val shot: ScreenShot?, val id: String?, val pointer: Offset?)

/** What the networking needs from the phone. */
interface Phone {
    /** The address that worked last, where the next search starts. */
    var lastRoute: String?

    /** Android keeps the app off the local network it's on. */
    val blocksLocalNetwork: Boolean

    /** Calls `moved` when the phone changes networks, until the returned handle closes. */
    fun watchNetwork(moved: () -> Unit): AutoCloseable
}

/** Talks to BUA Dive on the Mac: JSON over HTTPS, reachable only over the user's own networks. */
class MacClient(private val pairing: Pairing, phone: Phone) : AutoCloseable {
    /** Finds a Mac that made the pairing itself. Other pairings have one fixed address. */
    val route = pairing.address?.let { MacRoute(it, pairing.key, phone) }

    override fun close() {
        route?.close()
    }

    /** `look` marks a request that changes nothing on a path that otherwise does. */
    suspend inline fun <reified Reply> call(path: String, body: Map<String, Any?> = emptyMap(), timeout: Duration = 20.seconds, look: Boolean = false): Reply =
        json.decodeFromString(send(path, body, timeout, look).body.decodeToString())

    suspend fun screen(region: Rect? = null, since: String? = null): ScreenFrame {
        val body = buildMap<String, Any?> {
            if (region != null) {
                put("x", region.left.toInt())
                put("y", region.top.toInt())
                put("w", region.width.toInt())
                put("h", region.height.toInt())
            }
            if (since != null) put("since", since)
        }
        val answer = send("screen", body, 20.seconds)
        val spot = answer.numbers("X-Pointer")
        val pointer = if (spot.size == 2) Offset(spot[0], spot[1]) else null
        val id = answer.headers["X-Frame"]
        if (answer.status == 204) return ScreenFrame(null, id, pointer)
        val parts = answer.numbers("X-Screen-Rect")
        if (parts.size != 4 || parts[2] <= 0 || parts[3] <= 0) throw MacError(0, "The computer sent a picture without its position.")
        return ScreenFrame(ScreenShot(answer.body, Rect(Offset(parts[0], parts[1]), androidx.compose.ui.geometry.Size(parts[2], parts[3]))), id, pointer)
    }

    suspend fun send(path: String, body: Map<String, Any?>, timeout: Duration, look: Boolean = false): Answer = try {
        check(
            if (route != null) {
                route.send(path, body, timeout)
            } else {
                try {
                    plain.exchange(request(pairing.url, path, body, pairing.key), timeout)
                } catch (error: IOException) {
                    throw RouteError.from(error)
                }
            },
        )
    } catch (error: RouteError) {
        throw if (error.why == RouteError.Why.UNSURE && (look || path in looks)) RouteError(RouteError.Why.UNREACHABLE) else error
    }

    companion object {
        /** Requests that change nothing, so a lost reply doesn't matter. */
        private val looks = setOf("status", "observe", "run/status", "screen", "apps")

        val json = Json { ignoreUnknownKeys = true }

        /**
         * Nothing here repeats a request or follows a redirect: the Mac may already have acted on
         * it, and the key must never reach another address.
         */
        internal val plain = OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(Duration.ZERO)
            .readTimeout(Duration.ZERO)
            .writeTimeout(Duration.ZERO)
            .build()

        /**
         * Trades the code for a key. Keeps looking for the Mac for a while, because nothing gets
         * through until the phone and the Mac are on the same network.
         */
        suspend fun pair(offer: PairingOffer, phone: Phone, patience: Duration = 30.seconds): Pairing {
            MacRoute(offer.address, null, phone).use { route ->
                val start = TimeSource.Monotonic.markNow()
                while (true) {
                    try {
                        route.find()
                        break
                    } catch (error: RouteError) {
                        if (error.why == RouteError.Why.MISMATCH || start.elapsedNow() >= patience) throw error
                        delay(1.seconds)
                    }
                }
                val answer = check(route.send("pair", mapOf("code" to offer.code), 20.seconds))
                val reply = json.decodeFromString<PairReply>(answer.body.decodeToString())
                return Pairing(offer.address, reply.key, reply.name, reply.platform)
            }
        }

        internal fun request(base: String, path: String, body: Map<String, Any?>, key: String?): Request =
            Request.Builder()
                .url("$base/v1/$path")
                .post(body.toJson().toString().toRequestBody("application/json".toMediaType()))
                .apply { if (key != null) header("Authorization", "Bearer $key") }
                .build()

        private fun check(answer: Answer): Answer {
            if (answer.status == 200 || answer.status == 204) return answer
            val said = try {
                ((json.parseToJsonElement(answer.body.decodeToString()) as? JsonObject)?.get("error") as? JsonPrimitive)?.contentOrNull
            } catch (_: SerializationException) {
                null
            }
            val fallback = if (answer.status == 502) "BUA Dive isn't running on the computer." else "The computer answered with error ${answer.status}."
            throw MacError(answer.status, said ?: fallback)
        }
    }
}

class Answer(val status: Int, val headers: Headers, val body: ByteArray) {
    fun numbers(header: String) = headers[header].orEmpty().split(',').mapNotNull { it.trim().toFloatOrNull() }
}

class RouteError(val why: Why) : Exception(why.name) {
    enum class Why {
        /** No address answered. */
        UNREACHABLE,

        /** Android kept the app off the local network. */
        BLOCKED,

        /** Something answered, but not with the paired Mac's certificate. */
        MISMATCH,

        /** The request went out and no reply came back. */
        UNSURE,
    }

    companion object {
        /** For a request that failed on the way. */
        fun from(error: IOException) = RouteError(
            when {
                error.isMismatch() -> Why.MISMATCH
                error is ConnectException || error is UnknownHostException || error is NoRouteToHostException -> Why.UNREACHABLE
                else -> Why.UNSURE
            },
        )
    }
}

/** Picks the address a paired Mac answers on, and sends requests only there. */
class MacRoute(private val address: MacAddress, private val key: String?, private val phone: Phone) : AutoCloseable {
    private class Search(val result: Deferred<Result<String>>) {
        /** A recheck replaced this search, so its answer is old. */
        var isOld = false
    }

    private val http = pinned(address.fingerprint)

    /** Everything below is only touched here, one step at a time. */
    private val lane = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + lane)
    private var current: String? = null
    private var search: Search? = null

    private val network = phone.watchNetwork { scope.launch { restart() } }

    override fun close() {
        network.close()
        scope.cancel()
        // Closing a connection says goodbye to the Mac, and Android allows no networking on the main thread.
        http.dispatcher.executorService.run {
            execute(http.connectionPool::evictAll)
            shutdown()
        }
    }

    suspend fun usesTailscale(): Boolean? = withContext(lane) { current?.let(MacAddress::isTailscale) }

    /** Looks for the Mac again before the next request. */
    suspend fun recheck() = withContext(lane) { restart() }

    private fun restart() {
        current = null
        search?.let {
            it.isOld = true
            it.result.cancel()
        }
        search = null
    }

    /**
     * Sends a request once. A request that fails on the way is never repeated, because the Mac may
     * already have acted on it.
     */
    suspend fun send(path: String, body: Map<String, Any?>, timeout: Duration): Answer = withContext(lane) {
        val host = find()
        try {
            http.exchange(MacClient.request(address.url(host), path, body, key), timeout)
        } catch (error: IOException) {
            ensureActive()
            if (current == host) current = null
            throw RouteError.from(error)
        }
    }

    suspend fun find(): String = withContext(lane) {
        while (true) {
            ensureActive()
            current?.let { return@withContext it }
            val mine = search ?: Search(scope.async { probe() }).also { search = it }
            val result = try {
                mine.result.await()
            } catch (error: CancellationException) {
                ensureActive()
                if (!mine.isOld) throw error
                continue
            }
            if (mine.isOld) continue
            if (search === mine) {
                search = null
                current = result.getOrNull()?.also { phone.lastRoute = it }
            }
            return@withContext result.getOrThrow()
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }

    /** Asks each address for the task's status, which changes nothing and doesn't wake the display. */
    private suspend fun probe(): Result<String> {
        val last = phone.lastRoute
        var why = RouteError.Why.UNREACHABLE
        for (host in address.hosts.sortedByDescending { it == last }) {
            try {
                http.exchange(MacClient.request(address.url(host), "run/status", mapOf("after" to 0), key), 3.seconds)
                return Result.success(host)
            } catch (error: IOException) {
                if (error.isMismatch()) {
                    why = RouteError.Why.MISMATCH
                } else if (why != RouteError.Why.MISMATCH && !MacAddress.isTailscale(host) && phone.blocksLocalNetwork) {
                    why = RouteError.Why.BLOCKED
                }
            }
        }
        return Result.failure(RouteError(why))
    }
}

/** Accepts one certificate. Nothing is sent to a server that shows another one. */
private class Pin(private val fingerprint: String) : X509TrustManager {
    class Mismatch : CertificateException("Another certificate answered.")

    fun accepts(certificate: Certificate) =
        MessageDigest.getInstance("SHA-256").digest(certificate.encoded).hex() == fingerprint

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        if (!accepts(chain[0])) throw Mismatch()
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw Mismatch()
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

private fun pinned(fingerprint: String): OkHttpClient {
    val pin = Pin(fingerprint)
    val tls = SSLContext.getInstance("TLSv1.3").apply { init(null, arrayOf(pin), null) }
    return MacClient.plain.newBuilder()
        .connectionPool(okhttp3.ConnectionPool())
        .dispatcher(okhttp3.Dispatcher())
        .sslSocketFactory(tls.socketFactory, pin)
        // The certificate proves which Mac this is. Its addresses change.
        .hostnameVerifier { _, session ->
            try { pin.accepts(session.peerCertificates[0]) } catch (_: SSLPeerUnverifiedException) { false }
        }
        .connectionSpecs(listOf(ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS).tlsVersions(TlsVersion.TLS_1_3).build()))
        .build()
}

private fun Throwable.isMismatch(): Boolean = this is Pin.Mismatch || cause?.isMismatch() == true || suppressed.any { it.isMismatch() }

/** The timeout covers finding the address too, which OkHttp can't interrupt. */
private suspend fun OkHttpClient.exchange(request: Request, timeout: Duration): Answer = withTimeoutOrNull(timeout) {
    suspendCancellableCoroutine { waiting ->
        val call = newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val answer = try {
                    response.use { Answer(it.code, it.headers, it.body.bytes()) }
                } catch (error: IOException) {
                    return waiting.resumeWithException(error)
                }
                waiting.resume(answer)
            }
        })
    }
} ?: throw SocketTimeoutException()

private fun Any?.toJson(): JsonElement = when (this) {
    null -> JsonNull
    is String -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Map<*, *> -> JsonObject(entries.associate { (name, value) -> name as String to value.toJson() })
    is List<*> -> JsonArray(map { it.toJson() })
    else -> error("Can't send ${this::class}")
}
