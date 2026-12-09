package com.nova.unlock.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.nova.unlock.R
import com.nova.unlock.crypto.KeystoreManager
import com.nova.unlock.network.BluetoothTransport
import com.nova.unlock.network.LanDiscovery
import com.nova.unlock.network.PinnedHttpsClient
import com.nova.unlock.storage.PairedPc
import com.nova.unlock.storage.PairedPcStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: PairedPcStore
    private lateinit var btTransport: BluetoothTransport

    private lateinit var pcNameTxt: TextView
    private lateinit var statusTxt: TextView
    private lateinit var detailsTxt: TextView
    private lateinit var transportGroup: RadioGroup
    private lateinit var radioWifi: RadioButton
    private lateinit var radioBt: RadioButton
    private lateinit var faceSwitch: Switch
    private lateinit var unlockBtn: Button
    private lateinit var lockBtn: Button
    private lateinit var pairBtn: Button
    private lateinit var btPickBtn: Button
    private lateinit var discoverBtn: Button
    private lateinit var unpairBtn: Button

    private val qrLauncher = registerForActivityResult(ScanContract()) { result ->
        if (result.contents != null) {
            handleScannedQr(result.contents)
        }
    }

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) {
            showBluetoothPicker()
        } else {
            toast("Bluetooth permission is required to select your PC.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = PairedPcStore(this)
        btTransport = BluetoothTransport(this)

        pcNameTxt = findViewById(R.id.pcNameTxt)
        statusTxt = findViewById(R.id.statusTxt)
        detailsTxt = findViewById(R.id.detailsTxt)
        transportGroup = findViewById(R.id.transportGroup)
        radioWifi = findViewById(R.id.radioWifi)
        radioBt = findViewById(R.id.radioBt)
        faceSwitch = findViewById(R.id.faceSwitch)
        unlockBtn = findViewById(R.id.unlockBtn)
        lockBtn = findViewById(R.id.lockBtn)
        pairBtn = findViewById(R.id.pairBtn)
        btPickBtn = findViewById(R.id.btPickBtn)
        discoverBtn = findViewById(R.id.discoverBtn)
        unpairBtn = findViewById(R.id.unpairBtn)

        pairBtn.setOnClickListener { startQrScan() }
        unlockBtn.setOnClickListener { startBiometricAction("desktop_unlock") }
        lockBtn.setOnClickListener { startBiometricAction("desktop_lock") }
        discoverBtn.setOnClickListener { rediscoverPcOnWifi() }
        btPickBtn.setOnClickListener { ensureBluetoothPermissionsAndPick() }
        unpairBtn.setOnClickListener { confirmUnpair() }

        transportGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = if (checkedId == R.id.radioBt) "bluetooth" else "wifi"
            store.updateTransport(mode)
            refreshUi()
        }

        faceSwitch.setOnCheckedChangeListener { _, isChecked ->
            store.updateAllowWeakFace(isChecked)
        }

        refreshUi()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun refreshUi() {
        val pc = store.loadPairedPc()
        if (pc == null) {
            pcNameTxt.text = "No PC Paired Yet"
            statusTxt.text = "Tap 'Pair New PC (Scan QR)' and scan the QR code shown in NOVA Unlock on your Windows PC."
            detailsTxt.text = "Supports nearby Wi-Fi (TLS pinned) & Bluetooth RFCOMM"
            unlockBtn.isEnabled = false
            lockBtn.isEnabled = false
            discoverBtn.isEnabled = false
            btPickBtn.isEnabled = false
            unpairBtn.isEnabled = false
            return
        }

        pcNameTxt.text = pc.desktopName
        faceSwitch.isChecked = pc.allowWeakFace
        if (pc.transport == "bluetooth") {
            radioBt.isChecked = true
        } else {
            radioWifi.isChecked = true
        }
        detailsTxt.text = buildString {
            append("Wi-Fi: ${pc.url}
")
            append("Bluetooth: ${pc.btAddress.ifBlank { "Not selected (tap Pick Bluetooth PC)" }}
")
            append("TLS Pin: ${pc.tlsSha256.take(20)}…")
        }
        unlockBtn.isEnabled = true
        lockBtn.isEnabled = true
        discoverBtn.isEnabled = true
        btPickBtn.isEnabled = true
        unpairBtn.isEnabled = true
        checkPcHealth(pc)
    }

    private fun startQrScan() {
        val options = ScanOptions().apply {
            setPrompt("Scan the QR code in NOVA Phone Unlock on your PC")
            setBeepEnabled(true)
            setOrientationLocked(true)
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
        }
        qrLauncher.launch(options)
    }

    private fun handleScannedQr(raw: String) {
        statusTxt.text = "Pairing with PC…"
        scope.launch {
            try {
                val qr = JSONObject(raw)
                if (qr.optString("protocol") != "nova-phone-unlock-v1") {
                    statusTxt.text = "Not a valid NOVA Phone Unlock QR code."
                    return@launch
                }
                val url = qr.getString("url")
                val pairToken = qr.getString("pair_token")
                val tlsSha256 = qr.getString("tls_sha256")
                val desktopName = qr.optString("desktop_name", "Windows PC")
                val btUuid = qr.optString("bt_uuid", "7a6b2f90-4c8d-4e3a-9c52-8e1f0d2b4a10")
                val btAddr = qr.optString("bt_address", "")

                val deviceId = store.getOrCreateDeviceId()
                val phoneName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

                val pairResp = withContext(Dispatchers.IO) {
                    KeystoreManager.ensureKeyPair()
                    val pubKey = KeystoreManager.publicKeyBase64Url()
                    val proofMsg = "NOVA-PAIR:$deviceId:$pairToken".toByteArray(Charsets.UTF_8)
                    val proofSig = KeystoreManager.signBytes(proofMsg)

                    val body = JSONObject()
                        .put("pair_token", pairToken)
                        .put("device_id", deviceId)
                        .put("name", phoneName)
                        .put("platform", "android")
                        .put("public_key", pubKey)
                        .put("proof", proofSig)

                    PinnedHttpsClient(tlsSha256).post(url, "/v1/pair", body)
                }

                if (pairResp.first == 200 && pairResp.second.optBoolean("paired", false)) {
                    store.savePairedPc(
                        PairedPc(
                            deviceId = deviceId,
                            desktopName = desktopName,
                            url = url,
                            tlsSha256 = tlsSha256,
                            btUuid = btUuid,
                            btAddress = btAddr,
                            transport = "wifi",
                            allowWeakFace = faceSwitch.isChecked
                        )
                    )
                    statusTxt.text = "Paired successfully with $desktopName!"
                    toast("Paired with $desktopName")
                    refreshUi()
                } else {
                    statusTxt.text = "Pairing rejected: ${pairResp.second.optString("error", "unknown")}"
                }
            } catch (e: Exception) {
                statusTxt.text = "Pairing failed: ${e.message}"
            }
        }
    }

    private fun checkPcHealth(pc: PairedPc) {
        scope.launch {
            statusTxt.text = "Checking PC connection (${pc.transport.uppercase()})…"
            val ok = withContext(Dispatchers.IO) {
                try {
                    if (pc.transport == "bluetooth") {
                        if (pc.btAddress.isBlank()) return@withContext false
                        val (code, _) = btTransport.sendAction(
                            pc.btAddress, pc.btUuid, "health", JSONObject()
                        )
                        code == 200
                    } else {
                        val (code, _) = PinnedHttpsClient(pc.tlsSha256).get(pc.url, "/v1/health")
                        code == 200
                    }
                } catch (_: Exception) {
                    false
                }
            }
            statusTxt.text = if (ok) {
                "Connected to ${pc.desktopName} via ${pc.transport.uppercase()}"
            } else {
                "PC unreachable over ${pc.transport.uppercase()}. Tap 'Find PC on Wi-Fi' or switch to Bluetooth."
            }
        }
    }

    private fun rediscoverPcOnWifi() {
        val pc = store.loadPairedPc() ?: return
        statusTxt.text = "Searching local Wi-Fi for ${pc.desktopName}…"
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                LanDiscovery.discoverMatchingPc(pc.tlsSha256)
            }
            if (found != null) {
                val newUrl = found.getString("url")
                store.updateUrl(newUrl)
                statusTxt.text = "Found PC at $newUrl"
                toast("Updated PC Wi-Fi address!")
                refreshUi()
            } else {
                statusTxt.text = "Could not auto-discover PC. Make sure both devices are on the same Wi-Fi."
            }
        }
    }

    private fun startBiometricAction(purpose: String) {
        val pc = store.loadPairedPc() ?: return
        if (pc.transport == "bluetooth" && pc.btAddress.isBlank()) {
            toast("Select your Bluetooth PC first.")
            ensureBluetoothPermissionsAndPick()
            return
        }

        val authenticators = if (pc.allowWeakFace) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK
        } else {
            BiometricManager.Authenticators.BIOMETRIC_STRONG
        }

        val canAuth = BiometricManager.from(this).canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            statusTxt.text = "Set up Fingerprint or Face Unlock in Android Settings first."
            return
        }

        val title = if (purpose == "desktop_unlock") {
            "Unlock ${pc.desktopName}"
        } else {
            "Lock ${pc.desktopName}"
        }

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle("Verify with Fingerprint or Face to sign request")
            .setNegativeButtonText("Cancel")
            .setAllowedAuthenticators(authenticators)
            .build()

        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    executeSignedAction(pc, purpose, result.cryptoObject?.signature)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    statusTxt.text = "Biometric cancelled: $errString"
                }

                override fun onAuthenticationFailed() {
                    statusTxt.text = "Biometric not recognized — try again."
                }
            }
        )

        if (pc.allowWeakFace) {
            // Class 2 Face Unlock does not support CryptoObject binding; authenticate then sign in Keystore.
            prompt.authenticate(promptInfo)
        } else {
            val sig = KeystoreManager.createInitializedSignature()
            prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(sig))
        }
    }

    private fun executeSignedAction(
        pc: PairedPc,
        purpose: String,
        unlockedSignature: java.security.Signature?
    ) {
        statusTxt.text = "Sending signed $purpose via ${pc.transport.uppercase()}…"
        scope.launch {
            try {
                val (approved, detail) = withContext(Dispatchers.IO) {
                    val challengeReq = JSONObject()
                        .put("device_id", pc.deviceId)
                        .put("purpose", purpose)

                    val (chCode, chBody) = sendProtocol(pc, "challenge", "/v1/challenge", challengeReq)
                    if (chCode != 200) {
                        return@withContext false to chBody.optString("error", "challenge_failed")
                    }

                    val cid = chBody.getString("challenge_id")
                    val nonce = chBody.getString("nonce")
                    val confirmedPurpose = chBody.getString("purpose")

                    val toSign = "NOVA-AUTH-V1|$cid|${pc.deviceId}|$nonce|$confirmedPurpose"
                        .toByteArray(Charsets.UTF_8)

                    val signatureB64 = if (unlockedSignature != null) {
                        KeystoreManager.signWithSignatureObject(unlockedSignature, toSign)
                    } else {
                        KeystoreManager.signBytes(toSign)
                    }

                    val approveReq = JSONObject()
                        .put("challenge_id", cid)
                        .put("device_id", pc.deviceId)
                        .put("signature", signatureB64)

                    val (apCode, apBody) = sendProtocol(pc, "approve", "/v1/approve", approveReq)
                    val ok = apCode == 200 && apBody.optBoolean("approved", false)
                    ok to apBody.optString("error", if (ok) "Verified!" else "Rejected")
                }

                if (approved) {
                    val verb = if (purpose == "desktop_unlock") "Unlocked" else "Locked"
                    statusTxt.text = "$verb ${pc.desktopName} successfully via ${pc.transport.uppercase()}!"
                    toast("$verb ${pc.desktopName}!")
                } else {
                    statusTxt.text = "PC rejected request: $detail"
                }
            } catch (e: Exception) {
                statusTxt.text = "Connection error (${pc.transport}): ${e.message}"
            }
        }
    }

    private fun sendProtocol(
        pc: PairedPc,
        action: String,
        httpPath: String,
        payload: JSONObject
    ): Pair<Int, JSONObject> {
        return if (pc.transport == "bluetooth") {
            btTransport.sendAction(pc.btAddress, pc.btUuid, action, payload)
        } else {
            PinnedHttpsClient(pc.tlsSha256).post(pc.url, httpPath, payload)
        }
    }

    private fun ensureBluetoothPermissionsAndPick() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed = arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
            val missing = needed.filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isNotEmpty()) {
                btPermissionLauncher.launch(missing.toTypedArray())
                return
            }
        }
        showBluetoothPicker()
    }

    @SuppressLint("MissingPermission")
    private fun showBluetoothPicker() {
        val devices = btTransport.bondedDevices()
        if (devices.isEmpty()) {
            toast("No paired Bluetooth devices found. Pair your phone and PC in Android Bluetooth Settings first.")
            return
        }
        val names = devices.map { "${it.name ?: "Unknown"} (${it.address})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select Paired Windows PC")
            .setItems(names) { _, which ->
                val chosen = devices[which]
                store.updateBtAddress(chosen.address)
                store.updateTransport("bluetooth")
                toast("Selected Bluetooth PC: ${chosen.name}")
                refreshUi()
            }
            .show()
    }

    private fun confirmUnpair() {
        AlertDialog.Builder(this)
            .setTitle("Unpair PC?")
            .setMessage("This removes the saved PC from this phone. You can also revoke this phone from NOVA on your PC.")
            .setPositiveButton("Unpair") { _, _ ->
                store.clearPairing()
                KeystoreManager.deleteKeyPair()
                refreshUi()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
