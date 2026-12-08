package com.feurstagram.patches.applock

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.settings.AppCreateFingerprint
import com.feurstagram.patches.shared.Constants.EXTENSION
import org.w3c.dom.Element

private const val LOCK_CLASS = "Lcom/feurstagram/extension/AppLock;"
private const val LOCK_ACTIVITY = "com.feurstagram.extension.LockActivity"

// The screen itself (extensions/extension/.../LockActivity.java) is an ordinary Activity
// class, already carried into the APK's dex the same way every other extension class is;
// what it needs that a class alone can't give it is a manifest entry, so this adds one.
// android:theme as a plain string resource name (Android's own, not one this build defines)
// avoids needing a themes.xml of our own, and resolves the same way `@android:string/...`
// does elsewhere in this codebase. singleInstance keeps a lock screen from ever stacking
// behind itself if two activities try to show it in quick succession; excludeFromRecents
// keeps it from appearing as its own card in the app switcher, which would otherwise
// advertise that a lock exists even once it's dismissed.
private val addLockActivityToManifest = resourcePatch {
    execute {
        document("AndroidManifest.xml").use { document ->
            val application = document.documentElement.getElementsByTagName("application").item(0)
                as? Element ?: return@use
            if (application.getElementsByTagName("activity").asIterable()
                    .any { (it as Element).getAttribute("android:name") == LOCK_ACTIVITY }
            ) {
                return@use // already added by an earlier patching pass over the same APK
            }
            val activity = document.createElement("activity")
            activity.setAttribute("android:name", LOCK_ACTIVITY)
            activity.setAttribute("android:exported", "false")
            activity.setAttribute("android:theme", "@android:style/Theme.Black.NoTitleBar.Fullscreen")
            activity.setAttribute("android:launchMode", "singleInstance")
            activity.setAttribute("android:excludeFromRecents", "true")
            activity.setAttribute("android:configChanges", "orientation|screenSize|keyboardHidden")
            application.appendChild(activity)
        }
    }
}

private fun org.w3c.dom.NodeList.asIterable(): List<org.w3c.dom.Node> =
    (0 until length).map { item(it) }

/**
 * A PIN lock shown in front of the app: on a cold start, and again each time the app comes
 * back from having had no activity of its own on screen (the same boundary
 * {@link BackgroundGuard} already tracks). The PIN is never sent anywhere \u2014 it is
 * encrypted using Android Keystore and checked locally ({@code AppLock}); there is no
 * server component and no recovery flow beyond uninstalling, which clears it along with the
 * rest of the app's private data, so a forgotten PIN means a reinstall, not a support ticket.
 *
 * Off until a PIN is actually set: {@code AppLock.start} only registers the lifecycle watch,
 * and {@code LockActivity} only ever shows itself when {@code AppLock.isPinSet()} is true, so
 * installing this patch alone changes nothing until a PIN is chosen. A settings entry point
 * for starting setup is still needed; this patch alone does not expose one.
 */
@Suppress("unused")
val appLockPatch = bytecodePatch(
    name = "App lock",
    description = "Shows a PIN lock screen in front of the app on a cold start and whenever it " +
        "returns from the background once a PIN has been configured.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    dependsOn(addLockActivityToManifest)

    execute {
        // Same anchor as the background guard and the debug bridge: the Application's own
        // onCreate, so the lifecycle watch is registered exactly once, in every process.
        // onCreate has 34 registers, so p0 is v33: out of reach of a plain invoke (v0-v15),
        // hence the /range form (see BackgroundPatch.kt, which hooks this same method).
        AppCreateFingerprint.method.addInstructions(
            0,
            "invoke-static/range { p0 .. p0 }, $LOCK_CLASS->start(Landroid/app/Application;)V",
        )
    }
}
