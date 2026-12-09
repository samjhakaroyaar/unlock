package com.nova.unlock.storage

import android.content.Context
import java.util.UUID

data class PairedPc(
    val deviceId: String,
    val desktopName: String,
    val url: String,
    val tlsSha256: String,
    val btUuid: String,
    val btAddress: String,
    val transport: String, // "wifi" or "bluetooth"
    val allowWeakFace: Boolean
)

class PairedPcStore(context: Context) {
    private val prefs = context.getSharedPreferences("nova_unlock_store", Context.MODE_PRIVATE)

    fun getOrCreateDeviceId(): String {
        val existing = prefs.getString("device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = "android-" + UUID.randomUUID().toString()
        prefs.edit().putString("device_id", created).apply()
        return created
    }

    fun savePairedPc(pc: PairedPc) {
        prefs.edit()
            .putString("device_id", pc.deviceId)
            .putString("desktop_name", pc.desktopName)
            .putString("url", pc.url)
            .putString("tls_sha256", pc.tlsSha256)
            .putString("bt_uuid", pc.btUuid)
            .putString("bt_address", pc.btAddress)
            .putString("transport", pc.transport)
            .putBoolean("allow_weak_face", pc.allowWeakFace)
            .putBoolean("is_paired", true)
            .apply()
    }

    fun loadPairedPc(): PairedPc? {
        if (!prefs.getBoolean("is_paired", false)) return null
        return PairedPc(
            deviceId = getOrCreateDeviceId(),
            desktopName = prefs.getString("desktop_name", "Windows PC") ?: "Windows PC",
            url = prefs.getString("url", "") ?: "",
            tlsSha256 = prefs.getString("tls_sha256", "") ?: "",
            btUuid = prefs.getString("bt_uuid", "7a6b2f90-4c8d-4e3a-9c52-8e1f0d2b4a10")
                ?: "7a6b2f90-4c8d-4e3a-9c52-8e1f0d2b4a10",
            btAddress = prefs.getString("bt_address", "") ?: "",
            transport = prefs.getString("transport", "wifi") ?: "wifi",
            allowWeakFace = prefs.getBoolean("allow_weak_face", true)
        )
    }

    fun updateUrl(newUrl: String) {
        prefs.edit().putString("url", newUrl).apply()
    }

    fun updateTransport(transport: String) {
        prefs.edit().putString("transport", transport).apply()
    }

    fun updateBtAddress(address: String) {
        prefs.edit().putString("bt_address", address).apply()
    }

    fun updateAllowWeakFace(allow: Boolean) {
        prefs.edit().putBoolean("allow_weak_face", allow).apply()
    }

    fun clearPairing() {
        prefs.edit()
            .putBoolean("is_paired", false)
            .remove("desktop_name")
            .remove("url")
            .remove("tls_sha256")
            .remove("bt_address")
            .apply()
    }
}
