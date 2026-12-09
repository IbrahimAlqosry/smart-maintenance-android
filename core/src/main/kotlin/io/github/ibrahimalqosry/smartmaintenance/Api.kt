// The HTTP side: one POST per action, JSON in and out, typed errors (CLIENT-API.md §5).
package io.github.ibrahimalqosry.smartmaintenance

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/** An answer from the server that wasn't ok, or no answer at all (status 0). */
class SmApiException(
    val status: Int,
    val code: String,
    message: String,
    val retryable: Boolean = false,
    /** Seconds, from `Retry-After` on 429 / 503. */
    val retryAfterSeconds: Long? = null,
) : Exception(message) {
    /** The token expired or was revoked: renew it, or enrol again. */
    val unauthorized: Boolean get() = status == 401

    /** The app was switched off, or the action isn't allowed: stop. */
    val forbidden: Boolean get() = status == 403

    override fun toString() = "SmApiException($status $code: $message)"
}

/** What the API needs from HTTP; replaceable in tests. */
fun interface SmHttp {
    /** Returns status, body and the Retry-After header. Throws IOException when there is no answer. */
    fun send(method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Int): Triple<Int, String, String?>
}

object UrlConnectionHttp : SmHttp {
    override fun send(method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Int): Triple<Int, String, String?> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.useCaches = false
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            return Triple(status, text, c.getHeaderField("Retry-After"))
        } finally {
            c.disconnect()
        }
    }
}

class SmApi(baseUrl: String, private val http: SmHttp = UrlConnectionHttp, private val timeoutMs: Int = 20_000) {
    val base: String = baseUrl.trimEnd('/')

    fun post(action: String, body: Map<String, Any?>, token: String? = null, headers: Map<String, String> = emptyMap()): Map<String, Any?> {
        val h = HashMap(headers)
        h["Content-Type"] = "application/json"
        if (token != null) h["Authorization"] = "Bearer $token"
        return send("POST", action, h, Json.stringify(body))
    }

    fun get(action: String): Map<String, Any?> = send("GET", action, emptyMap(), null)

    private fun send(method: String, action: String, headers: Map<String, String>, body: String?): Map<String, Any?> {
        val (status, text, retryAfter) = try {
            http.send(method, "$base/$action", headers, body, timeoutMs)
        } catch (e: SocketTimeoutException) {
            throw SmApiException(0, "TIMEOUT", "No answer within ${timeoutMs / 1000} s.", retryable = true)
        } catch (e: IOException) {
            throw SmApiException(0, "OFFLINE", "Could not reach the server: ${e.message}", retryable = true)
        }
        val j = try { Json.parse(text).asMap() ?: emptyMap() } catch (_: Exception) { emptyMap() }
        if (status in 200..299) return j
        throw SmApiException(
            status,
            j["code"].asStr() ?: "HTTP_$status",
            j["error"].asStr() ?: "The server answered $status.",
            retryable = (j["retryable"] as? Boolean) ?: (status == 429 || status >= 500),
            retryAfterSeconds = retryAfter?.trim()?.toLongOrNull(),
        )
    }
}
