package com.messengram.patches.settings

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.messengram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.messengram.patches.shared.Constants.EXTENSION

private const val GUARD = "Lcom/messengram/extension/BackgroundGuard;"
private const val WINDOWS = "Lcom/messengram/extension/Windows;"
private const val HIDERS = "Lcom/messengram/extension/Hiders;"

private fun isAndroidDialogShow(instruction: Any?): Boolean {
    val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference ?: return false
    return reference.definingClass == "Landroid/app/Dialog;" && reference.name == "show" &&
        reference.parameterTypes.isEmpty() && reference.returnType == "V"
}

// Both classes are manifest components, so their names are not obfuscated.
internal object AppCreateFingerprint : Fingerprint(
    definingClass = "Lcom/instagram/app/InstagramAppShell;",
    name = "onCreate",
)

internal object PushReceivedFingerprint : Fingerprint(
    definingClass = "Lcom/instagram/notifications/push/fcm/FcmListenerService;",
    returnType = "V",
    parameters = listOf("Lcom/google/firebase/messaging/RemoteMessage;"),
)

private fun notifyCall(instruction: Any?): MethodReference? {
    val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference ?: return null
    return reference.takeIf {
        it.definingClass == "Landroid/app/NotificationManager;" && it.name == "notify"
    }
}

@Suppress("unused")
val backgroundPatch = bytecodePatch(
    name = "DM-only background",
    description = "Restricts known background feed fetches and filters non-message notifications while preserving calls and messages.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        // The guard classifies a small set of background feed fetches only;
        // it never kills app processes or cancels scheduled jobs.
        AppCreateFingerprint.method.addInstructions(
            0,
            "invoke-static/range { p0 .. p0 }, $GUARD->start(Landroid/app/Application;)V",
        )

        // Watch activities before the main tab bar exists, including onboarding.
        AppCreateFingerprint.method.addInstructions(
            0,
            "invoke-static/range { p0 .. p0 }, $HIDERS->startWindowHiders(Landroid/app/Application;)V",
        )

        // Every notification the app posts goes through the Direct-only check.
        classDefForEach classes@{ cls ->
            if (cls.type.startsWith("Lcom/messengram/")) return@classes
            if (cls.methods.none { method ->
                    method.implementation?.instructions?.any { notifyCall(it) != null || isAndroidDialogShow(it) } == true
                }
            ) return@classes
            mutableClassDefBy(cls.type).methods.forEach methods@{ method ->
                if (method.implementation == null) return@methods
                // Explicit calls to Android Dialog.show keep their behavior, while
                // allowing the extension to observe their public dialog windows.
                method.instructions.filter { isAndroidDialogShow(it) }.forEach { call ->
                    val smali = when {
                        call.opcode == Opcode.INVOKE_VIRTUAL && call is FiveRegisterInstruction && call.registerCount == 1 ->
                            "invoke-static { v${call.registerC} }, $WINDOWS->showDialog(Landroid/app/Dialog;)V"
                        call.opcode == Opcode.INVOKE_VIRTUAL_RANGE && call is RegisterRangeInstruction && call.registerCount == 1 ->
                            "invoke-static/range { v${call.startRegister} .. v${call.startRegister} }, $WINDOWS->showDialog(Landroid/app/Dialog;)V"
                        else -> null
                    }
                    if (smali != null) method.replaceInstruction(call.location.index, smali)
                }
                method.instructions.filter { notifyCall(it) != null }.forEach { call ->
                    if (call.opcode != Opcode.INVOKE_VIRTUAL || call !is FiveRegisterInstruction) return@forEach
                    val registers = listOf(call.registerC, call.registerD, call.registerE, call.registerF, call.registerG)
                        .take(call.registerCount)
                        .joinToString(", ") { "v$it" }
                    val signature = if (notifyCall(call)!!.parameterTypes.size == 3) {
                        "(Landroid/app/NotificationManager;Ljava/lang/String;ILandroid/app/Notification;)V"
                    } else {
                        "(Landroid/app/NotificationManager;ILandroid/app/Notification;)V"
                    }
                    method.replaceInstruction(
                        call.location.index,
                        "invoke-static { $registers }, $GUARD->notify$signature",
                    )
                }
            }
        }
    }
}
