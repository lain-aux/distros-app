package dev.auroxion.distros.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * One place that turns a failure into something a person can act on.
 *
 * "Could not read the release: null" is what happens when a throwable carries no
 * message, and it tells nobody anything. Every network failure in this app goes
 * through here, so the screen can say whether it was the network, GitHub, the
 * rate limit, or us.
 */
object Reasons {

    class HttpError(
        val status: Int,
        val detail: String,
        override val message: String,
    ) : IOException(message)

    fun describe(t: Throwable): String = when (t) {
        is HttpError -> t.message
        is UnknownHostException -> "No network: ${t.message ?: "the host did not resolve"}. Check the connection and retry."
        is SocketTimeoutException -> "The request timed out. Retry, or check the connection."
        is IOException -> "Network error: ${t.message ?: t::class.java.simpleName}. Retry."
        else -> t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
    }

    /**
     * Reads a URL as text, and refuses to guess why it failed: the status code and
     * the first line of the body are carried into the message.
     */
    fun get(url: String, accept: String = "application/json"): String {
        val conn = (java.net.URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            // GitHub rejects a request with no User-Agent outright: 403, "Request
            // forbidden by administrative rules". Android's HttpURLConnection does
            // not always send one.
            setRequestProperty("User-Agent", "Distros/1.0 (Android; +https://github.com/auroxion)")
            setRequestProperty("Accept", accept)
        }
        try {
            val status = conn.responseCode
            if (status !in 200..299) {
                val body = runCatching { conn.errorStream?.bufferedReader()?.readText().orEmpty() }.getOrDefault("")
                throw HttpError(status, body.take(200), explain(status, body, url))
            }
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }

    private fun explain(status: Int, body: String, url: String): String {
        val host = runCatching { java.net.URL(url).host }.getOrDefault(url)
        val rateLimited = body.contains("rate limit", ignoreCase = true) ||
            body.contains("API rate limit exceeded", ignoreCase = true)
        return when {
            status == 403 && rateLimited ->
                "GitHub rate limit reached for this phone's address. Unauthenticated calls get 60 an hour; it clears on its own, or retry later."
            status == 403 && body.contains("User-Agent", ignoreCase = true) ->
                "GitHub refused the request because it carried no User-Agent."
            status == 404 -> "$host has nothing at that address (404)."
            status in 500..599 -> "$host is having trouble (HTTP $status). Retry in a minute."
            else -> "$host answered HTTP $status${if (body.isBlank()) "" else ": " + body.lineSequence().first().take(120)}"
        }
    }
}
