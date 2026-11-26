package com.feurstagram.patches.permissions

import app.morphe.patcher.patch.resourcePatch
import app.morphe.util.asSequence
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import org.w3c.dom.Element

// Contacts and location. Without the declaration Android denies the request on the
// spot, with no dialog, and Instagram already handles a denied permission.
private val REMOVED = setOf(
    "android.permission.READ_CONTACTS",
    "android.permission.WRITE_CONTACTS",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_BACKGROUND_LOCATION",
)

@Suppress("unused")
val removePermissionsPatch = resourcePatch(
    name = "Remove contacts and location permissions",
    description = "Takes the contacts and location permissions out of the manifest, so Instagram " +
        "can neither ask for them nor use them.",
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
