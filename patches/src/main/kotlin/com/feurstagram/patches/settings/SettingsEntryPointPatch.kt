package com.feurstagram.patches.settings

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val SETTINGS_CLASS = "Lcom/feurstagram/extension/Entry;"

private fun fieldType(instruction: Any?): String? =
    ((instruction as? ReferenceInstruction)?.reference as? FieldReference)?.type

// Verified in the base APK for Instagram 456.1.0.56.78 (build 386215069).
// Restrict this fingerprint to that resource ID instead of silently matching an
// unrelated ViewGroup/View binder. Resource IDs can change on another APK or
// during split merging; in that case fail the patch rather than hook the wrong UI.
private const val TAB_BAR_ID_456 = 0x7f0b40b8L

// The main tab-bar binder is an obfuscated class whose constructor takes the
// tab-bar root View, pulls the tab_bar ViewGroup child out of it and stashes it
// in a field, alongside a sibling View field. We match that shape rather than
// the obfuscated names, which Instagram reshuffles between releases.
internal object TabBarBinderFingerprint : Fingerprint(
    name = "<init>",
    parameters = listOf("Landroid/view/View;"),
    custom = { method, classDef ->
        classDef.type.startsWith("LX/") &&
            method.implementation?.instructions?.let { instructions ->
                var hasViewGroupField = false
                var hasViewField = false
                for (instruction in instructions) {
                    if (instruction.opcode == Opcode.IPUT_OBJECT) {
                        when (fieldType(instruction)) {
                            "Landroid/view/ViewGroup;" -> hasViewGroupField = true
                            "Landroid/view/View;" -> hasViewField = true
                        }
                    }
                }
                hasViewGroupField && hasViewField && instructions.any { instruction ->
                    (instruction as? WideLiteralInstruction)?.wideLiteral == TAB_BAR_ID_456
                }
            } == true
    },
)

@Suppress("unused")
val settingsEntryPointPatch = bytecodePatch(
    name = "DM-only UI hook",
    description = "Installs the DM-only interface (hidden navigation bar, top bar, Messages as the " +
        "landing page, hidden Notes and Instants) when the tab bar is built.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        TabBarBinderFingerprint.method.apply {
            // The value stored into the ViewGroup field is the tab_bar root; it's
            // a stable handle into the window, from which the watcher attaches the
            // long-press settings listener to the Home tab and installs the hiders.
            val tabBarStore = instructions.first {
                it.opcode == Opcode.IPUT_OBJECT && fieldType(it) == "Landroid/view/ViewGroup;"
            }
            val tabBarRegister = (tabBarStore as TwoRegisterInstruction).registerA

            addInstructions(
                tabBarStore.location.index + 1,
                "invoke-static { v$tabBarRegister }, " +
                    "$SETTINGS_CLASS->installHomeTabWatcher(Landroid/view/ViewGroup;)V",
            )
        }
    }
}
