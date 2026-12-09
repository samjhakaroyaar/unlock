package com.nova.unlock.network

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Local HTTPS client that strictly pins the desktop's self-signed TLS certificate
 * SHA-256 fingerprint obtained from the QR code.
 */
class PinnedHttpsClient(private val expectedSha256Hex: String) {

    private val sslSocketFactory by lazy {
        val normalizedExpected = expectedSha256Hex.lowercase().replace(":", "").trim()
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isEmpty()) throw CertificateException("Empty server certificate chain")
                val digest = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
                val actualHex = digest.joinToString("") { "%02x".format(it) }
                if (!actualHex.equals(normalizedExpected, ignoreCase = true)) {
                    throw CertificateException(
                        "TLS fingerprint mismatch! Expected $normalizedExpected, got $actualHex"
                    )
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLSv1.2")
        ctx.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        ctx.socketFactory
    }

    private val hostnameVerifier = HostnameVerifier { _, _ ->
        // Identity is strictly verified via pinned leaf certificate SHA-256 above.
        true
    }

    fun get(baseUrl: String, path: String): Pair<Int, JSONObject> {
        return request("GET", baseUrl, path, null)
    }

    fun post(baseUrl: String, path: String, body: JSONObject): Pair<Int, JSONObject> {
        return request("POST", baseUrl, path, body)
    }

    private fun request(
        method: String,
        baseUrl: String,
        path: String,
        body: JSONObject?
    ): Pair<Int, JSONObject> {
        val cleanBase = baseUrl.trimEnd('/')
        val conn = (URL(cleanBase + path).openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = this@PinnedHttpsClient.sslSocketFactory
            hostnameVerifier = this@PinnedHttpsClient.hostnameVerifier
            requestMethod = method
            connectTimeout = 5000
            readTimeout = 6000
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }

        try {
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                "{}"
            }
            val json = try {
                JSONObject(text)
            } catch (_: Exception) {
                JSONObject().put("raw", text)
            }
            return code to json
        } finally {
            conn.disconnect()
        }
    }
}
