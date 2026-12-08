package com.feurstagram.patches.settings

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.PatchException
import com.feurstagram.patches.shared.addBridge
import com.feurstagram.patches.shared.params
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.AccessFlags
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

// In build 386215069 the inbox is LX/018M; the string also anchors NotesTrayPatch.
private object NativeSettingsInboxFingerprint : Fingerprint(
    name = "onCreateView",
    returnType = "Landroid/view/View;",
    strings = listOf("list_setup_start"),
)

private const val NATIVE_SETTINGS = "Lcom/feurstagram/extension/NativeSettings;"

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
        // The bridge below deliberately uses the exact action and controller found
        // in 456.1.0.56.78 arm64 build 386215069. Refuse other layouts rather than
        // silently opening the wrong feature in an obfuscated future build.
        val inbox = NativeSettingsInboxFingerprint.method
        if (NativeSettingsInboxFingerprint.classDef.type != "LX/018M;") {
            throw PatchException("Unsupported inbox class for native Settings action")
        }
        val controller = classDefBy("LX/0Itx;")
        if (controller.methods.none {
                it.name == "<init>" && it.params == listOf(
                    "Landroidx/fragment/app/FragmentActivity;", "LX/06xD;",
                    "Lcom/instagram/common/session/UserSession;", "LX/0Hcm;"
                )
            }) throw PatchException("Native Settings controller changed")
        val action = classDefBy("LX/0Jl4;")
        if (action.methods.none { it.name == "A02" && it.params.isEmpty() && it.returnType == "V" } ||
            action.methods.none { it.name == "<init>" && it.params == listOf(
                "LX/0Itx;", "Ljava/lang/String;", "I", "I"
            ) }) throw PatchException("Native Settings action changed")
        classDefBy("LX/0Hdj;") // The native tap_settings action must exist.

        inbox.addInstructions(
            0,
            "invoke-static/range { p0 .. p0 }, $NATIVE_SETTINGS->rememberInbox(Ljava/lang/Object;)V",
        )

        mutableClassDefBy(NATIVE_SETTINGS).apply {
            val stub = methods.singleOrNull {
                it.name == "invokeNative" && it.params == listOf("Ljava/lang/Object;") && it.returnType == "Z"
            } ?: throw PatchException("Native Settings bridge stub missing")
            methods.remove(stub)
            addBridge(
                "invokeNative", listOf("Ljava/lang/Object;"), "Z", registers = 8,
                """
                    check-cast p0, LX/018M;
                    invoke-virtual { p0 }, Landroidx/fragment/app/Fragment;->getActivity()Landroidx/fragment/app/FragmentActivity;
                    move-result-object v1
                    if-eqz v1, :unavailable
                    invoke-virtual { p0 }, LX/018M;->getSession()LX/01xj;
                    move-result-object v2
                    instance-of v3, v2, Lcom/instagram/common/session/UserSession;
                    if-eqz v3, :unavailable
                    check-cast v2, Lcom/instagram/common/session/UserSession;
                    new-instance v0, LX/0Itx;
                    const/4 v4, 0x0
                    invoke-direct { v0, v1, p0, v2, v4 }, LX/0Itx;-><init>(Landroidx/fragment/app/FragmentActivity;LX/06xD;Lcom/instagram/common/session/UserSession;LX/0Hcm;)V
                    new-instance v1, LX/0Hdj;
                    const-string v2, "tap_settings"
                    const/4 v3, 0x0
                    const/4 v4, 0x0
                    invoke-direct { v1, v0, v2, v3, v4 }, LX/0Jl4;-><init>(LX/0Itx;Ljava/lang/String;II)V
                    invoke-virtual { v1 }, LX/0Jl4;->A02()V
                    const/4 v0, 0x1
                    return v0
                    :unavailable
                    const/4 v0, 0x0
                    return v0
                """,
                stub.accessFlags,
            )
        }

        // Instagram 456 also computes a themed tabBarHeight independently of the
        // view's visibility. Rewrite only its verified (Activity)->int helper; the
        // extension returns zero only for the main activity with navbar hidden.
        val heightClass = mutableClassDefBy("LX/01sC;")
        val heightMethod = heightClass.methods.singleOrNull { method ->
            method.name == "A03" && method.params == listOf("Landroid/app/Activity;") &&
                method.returnType == "I" && (method.accessFlags and AccessFlags.STATIC.value) != 0 &&
                method.implementation?.instructions?.any {
                    (it as? WideLiteralInstruction)?.wideLiteral == 0x7f040e6aL
                } == true
        } ?: throw PatchException("Unsupported main tab-bar height helper")
        val resultReturn = heightMethod.instructions.singleOrNull { it.opcode == Opcode.RETURN }
            ?: throw PatchException("Unexpected tab-bar height return")
        val resultRegister = (resultReturn as OneRegisterInstruction).registerA
        // invoke-static (35c) can address only v0-v15; p0 is the final register
        // of this static, single-parameter method. Fail instead of emitting invalid dex.
        if (heightMethod.implementation!!.registerCount > 16 || resultRegister > 15) {
            throw PatchException("Tab-bar height helper registers changed")
        }
        heightMethod.addInstructions(
            resultReturn.location.index,
            """
                invoke-static { p0, v$resultRegister }, Lcom/feurstagram/extension/Hiders;->mainTabBarHeight(Landroid/app/Activity;I)I
                move-result v$resultRegister
            """,
        )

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
