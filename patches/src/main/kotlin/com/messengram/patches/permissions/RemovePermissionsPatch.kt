package com.messengram.patches.permissions

import app.morphe.patcher.patch.resourcePatch
import app.morphe.util.asSequence
import com.messengram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import org.w3c.dom.Element

// Retained as an opt-in legacy patch for users who explicitly want to disable
// contacts and location features. The release leaves the upstream manifest intact.
private val REMOVED = setOf(
    "android.permission.READ_CONTACTS",
    "android.permission.WRITE_CONTACTS",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_BACKGROUND_LOCATION",
    "android.permission.FOREGROUND_SERVICE_LOCATION",
)

@Suppress("unused")
val removePermissionsPatch = resourcePatch(
    name = "Remove unneeded permissions",
    description = "Optional: removes contacts and location permissions; these features will not work.",
    default = false,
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
