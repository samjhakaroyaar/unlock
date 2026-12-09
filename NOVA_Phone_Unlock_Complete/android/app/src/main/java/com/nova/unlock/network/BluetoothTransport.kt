package com.nova.unlock.network

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID

/**
 * Bluetooth Classic RFCOMM client talking newline-delimited JSON to the PC's
 * bluetooth_transport.py server using the NOVA custom SPP UUID.
 */
class BluetoothTransport(private val context: Context) {

    @SuppressLint("MissingPermission")
    fun bondedDevices(): List<BluetoothDevice> {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = mgr?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        return adapter.bondedDevices?.toList() ?: emptyList()
    }

    @SuppressLint("MissingPermission")
    fun sendAction(
        btAddress: String,
        serviceUuid: String,
        action: String,
        payload: JSONObject
    ): Pair<Int, JSONObject> {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: throw IllegalStateException("Bluetooth service unavailable")
        val adapter = mgr.adapter ?: throw IllegalStateException("Bluetooth adapter not found")
        if (!adapter.isEnabled) throw IllegalStateException("Turn on Bluetooth first")

        val device = adapter.getRemoteDevice(btAddress)
        val socket = device.createRfcommSocketToServiceRecord(UUID.fromString(serviceUuid))
        adapter.cancelDiscovery()

        socket.connect()
        return try {
            val req = JSONObject()
                .put("action", action)
                .put("payload", payload)
                .toString() + "
"
            socket.outputStream.write(req.toByteArray(Charsets.UTF_8))
            socket.outputStream.flush()

            val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
            val line = reader.readLine()
                ?: throw IllegalStateException("PC closed Bluetooth connection")
            val resp = JSONObject(line)
            val status = resp.optInt("status", 500)
            val body = resp.optJSONObject("body") ?: JSONObject()
            status to body
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }
}
