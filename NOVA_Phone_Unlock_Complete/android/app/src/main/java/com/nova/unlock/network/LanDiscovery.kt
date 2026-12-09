package com.nova.unlock.network

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Broadcasts NOVA_DISCOVER_V1 over UDP 47832 on the local Wi-Fi subnet to
 * rediscover the paired PC if its LAN IP address changed.
 */
object LanDiscovery {
    private const val DISCOVERY_PORT = 47832

    fun discoverMatchingPc(expectedTlsSha256: String, timeoutMs: Int = 2200): JSONObject? {
        val socket = DatagramSocket()
        return try {
            socket.broadcast = true
            socket.soTimeout = timeoutMs
            val msg = "NOVA_DISCOVER_V1".toByteArray(Charsets.UTF_8)
            val packet = DatagramPacket(
                msg,
                msg.size,
                InetAddress.getByName("255.255.255.255"),
                DISCOVERY_PORT
            )
            socket.send(packet)

            val buf = ByteArray(2048)
            val start = System.currentTimeMillis()
            while (System.currentTimeMillis() - start < timeoutMs) {
                val reply = DatagramPacket(buf, buf.size)
                socket.receive(reply)
                val text = String(reply.data, 0, reply.length, Charsets.UTF_8)
                val json = JSONObject(text)
                if (json.optString("tls_sha256").equals(expectedTlsSha256, ignoreCase = true)) {
                    return json
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            socket.close()
        }
    }
}
