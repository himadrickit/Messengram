package com.feurstagram.patches.permissions

import app.morphe.patcher.patch.resourcePatch
import app.morphe.util.asSequence
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import org.w3c.dom.Element

// What a Direct-messages-only app does not need. Without the declaration Android denies a
// request on the spot, with no dialog, and a foreground service of a removed type cannot be
// started: calls, screen sharing, location sharing and background media are gone with them.
// Kept: internet, notifications, wake lock, the push receiver, camera and microphone (the
// camera and voice messages), media access, the basic foreground service and its data sync
// type, and the phone-state reads the app's network checks may make.
private val REMOVED = setOf(
    // contacts and location
    "android.permission.READ_CONTACTS",
    "android.permission.WRITE_CONTACTS",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_BACKGROUND_LOCATION",
    "android.permission.FOREGROUND_SERVICE_LOCATION",
    // calls
    "android.permission.CALL_PHONE",
    "android.permission.ANSWER_PHONE_CALLS",
    "android.permission.MANAGE_OWN_CALLS",
    "android.permission.READ_CALL_LOG",
    "android.permission.READ_PHONE_NUMBERS",
    "android.permission.USE_FULL_SCREEN_INTENT",
    "android.permission.FOREGROUND_SERVICE_PHONE_CALL",
    "android.permission.FOREGROUND_SERVICE_MICROPHONE",
    "android.permission.FOREGROUND_SERVICE_CAMERA",
    "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
    "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
    "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
    "android.permission.MEDIA_PROJECTION",
    "android.permission.BLUETOOTH",
    "android.permission.BLUETOOTH_CONNECT",
    "android.permission.NEARBY_WIFI_DEVICES",
    "android.permission.ACCESS_LOCAL_NETWORK",
    "android.permission.CHANGE_NETWORK_STATE",
    // nothing runs at boot; no push channels other than Firebase; no purchases or shortcuts
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "com.amazon.device.messaging.permission.RECEIVE",
    "com.android.vending.BILLING",
    "com.android.launcher.permission.INSTALL_SHORTCUT",
    "com.android.launcher.permission.UNINSTALL_SHORTCUT",
    "com.htc.launcher.permission.READ_SETTINGS",
    "com.htc.launcher.permission.UPDATE_SHORTCUT",
)

@Suppress("unused")
val removePermissionsPatch = resourcePatch(
    name = "Remove unneeded permissions",
    description = "Takes the contacts, location, calls, Bluetooth, screen-sharing and boot permissions " +
        "out of the manifest: a Direct-messages-only app has no use for them.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    execute {
        document("AndroidManifest.xml").use { document ->
            val manifest = document.documentElement
            for (tag in listOf("uses-permission", "uses-permission-sdk-23")) {
                manifest.getElementsByTagName(tag)
                    .asSequence()
                    .map { it as Element }
                    .filter { it.getAttribute("android:name") in REMOVED }
                    .toList() // a snapshot: the list is live and shrinks as nodes go
                    .forEach { it.parentNode.removeChild(it) }
            }
        }
    }
}
