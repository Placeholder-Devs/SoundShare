package com.example.soundshare.ui.shell

import android.content.Context
import android.content.pm.PackageManager
import com.example.soundshare.ui.components.JoinUriPayload
import com.example.soundshare.ui.components.parseJoinUri
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

sealed interface QrScanResult {
    data class Success(val payload: JoinUriPayload) : QrScanResult
    data class InvalidCode(val rawValue: String) : QrScanResult
    data object Cancelled : QrScanResult
    data class Unavailable(val reason: String?) : QrScanResult
}

/**
 * Unbundled Google Code Scanner (play-services-code-scanner) wrapper for reading
 * SoundShare `soundshare://join?...` QR payloads without embedding a camera stack.
 */
object QrCodeScannerHelper {
    fun isBasicEnvironmentSupported(context: Context): Boolean = try {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) &&
            GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    } catch (_: Throwable) {
        false
    }

    fun checkAvailability(
        context: Context,
        onAvailable: (Boolean) -> Unit,
    ) {
        if (!isBasicEnvironmentSupported(context)) {
            onAvailable(false)
            return
        }
        try {
            val scanner = GmsBarcodeScanning.getClient(context)
            ModuleInstall.getClient(context)
                .areModulesAvailable(scanner)
                .addOnSuccessListener { response ->
                    onAvailable(response.areModulesAvailable())
                }
                .addOnFailureListener {
                    onAvailable(false)
                }
                .addOnCanceledListener {
                    onAvailable(false)
                }
        } catch (_: Throwable) {
            onAvailable(false)
        }
    }

    fun launchScan(
        context: Context,
        onResult: (QrScanResult) -> Unit,
    ) {
        try {
            val options = GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .enableAutoZoom()
                .build()
            val scanner = GmsBarcodeScanning.getClient(context, options)
            scanner.startScan()
                .addOnSuccessListener { barcode ->
                    val raw = barcode.rawValue.orEmpty()
                    val parsed = parseJoinUri(raw)
                    if (parsed != null) {
                        onResult(QrScanResult.Success(parsed))
                    } else {
                        onResult(QrScanResult.InvalidCode(raw))
                    }
                }
                .addOnCanceledListener {
                    onResult(QrScanResult.Cancelled)
                }
                .addOnFailureListener { error ->
                    onResult(QrScanResult.Unavailable(error.localizedMessage))
                }
        } catch (t: Throwable) {
            onResult(QrScanResult.Unavailable(t.localizedMessage))
        }
    }
}
