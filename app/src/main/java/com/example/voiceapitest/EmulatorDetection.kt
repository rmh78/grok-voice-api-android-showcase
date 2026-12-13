package com.example.voiceapitest

import android.os.Build

/**
 * Whether this process runs on an Android emulator, which decides the duplex default. The emulator's
 * TinyALSA backend cannot keep a capture stream open while its sink plays: `pcm_prepare` fails for
 * `isOut=0`, and the surviving `AudioRecord` then delivers exact zeros for the rest of the session.
 * Physical devices have no such limit and keep full duplex.
 */
internal fun isAndroidEmulator(): Boolean = looksLikeEmulator(
    fingerprint = Build.FINGERPRINT,
    model = Build.MODEL,
    product = Build.PRODUCT,
    hardware = Build.HARDWARE,
    brand = Build.BRAND,
    device = Build.DEVICE,
    manufacturer = Build.MANUFACTURER,
)

internal fun looksLikeEmulator(
    fingerprint: String?,
    model: String?,
    product: String?,
    hardware: String?,
    brand: String?,
    device: String?,
    manufacturer: String?,
): Boolean {
    fun matches(value: String?, vararg needles: String): Boolean {
        val text = value?.lowercase() ?: return false
        return needles.any { text.contains(it) }
    }
    return matches(fingerprint, "generic", "emulator", "unknown") ||
        matches(model, "google_sdk", "emulator", "android sdk built for") ||
        matches(product, "sdk", "emulator", "simulator", "vbox86p") ||
        matches(hardware, "goldfish", "ranchu", "vbox86") ||
        matches(brand, "generic") ||
        matches(device, "generic", "emulator") ||
        matches(manufacturer, "genymotion")
}
