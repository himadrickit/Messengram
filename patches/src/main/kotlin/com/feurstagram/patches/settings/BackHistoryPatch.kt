package com.feurstagram.patches.settings

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val HIDERS = "Lcom/feurstagram/extension/Hiders;"
private const val TOP_BAR = "Lcom/feurstagram/extension/TopBar;"
private const val VIEW_PAGER = "Landroidx/viewpager2/widget/ViewPager2;"

// ViewPager2 is not obfuscated: its public input switch keeps its name, and
// setCurrentItem(item, smoothScroll) is the one method with this message.
internal object PagerUserInputFingerprint : Fingerprint(
    definingClass = VIEW_PAGER,
    name = "setUserInputEnabled",
)

internal object PagerSetItemFingerprint : Fingerprint(
    definingClass = VIEW_PAGER,
    strings = listOf("Cannot change current item when ViewPager2 is fake dragging"),
)

// Instagram's Back handling for the main tabs ("NavigationController.onBackPress",
// the name survives in a tracing section). Once the current tab has nothing to
// pop itself, it walks back through the tab history, a java.util.Stack: with
// more than one entry it goes to the previous tab, with one it leaves the app.
internal object TabBackPressFingerprint : Fingerprint(
    returnType = "Z",
    parameters = emptyList(),
    strings = listOf("NavigationController.onBackPress"),
)

@Suppress("unused")
val backHistoryPatch = bytecodePatch(
    name = "DM-only navigation",
    description = "Leaves the app on Back from the first tab shown when the Home icon is hidden, " +
        "sends Back from any other page to Messages when the navigation bar is hidden, and " +
        "turns off the swiping and the sliding animation between pages.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        TabBackPressFingerprint.method.apply {
            // The history is read from its Stack field, then sized (the call is
            // compiled against whichever superclass declares size()).
            val depth = instructions.withIndex().filter { (index, instruction) ->
                val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
                val load = instructions.getOrNull(index - 1)
                instruction.opcode == Opcode.INVOKE_VIRTUAL && reference?.name == "size" &&
                    reference.parameterTypes.isEmpty() && load?.opcode == Opcode.IGET_OBJECT &&
                    ((load as ReferenceInstruction).reference as FieldReference).type == "Ljava/util/Stack;"
            }.singleOrNull()?.value ?: throw PatchException("Tab Back handling no longer reads its history depth")
            val history = (depth as FiveRegisterInstruction).registerC
            val result = instructions[depth.location.index + 1]
            if (result.opcode != Opcode.MOVE_RESULT) throw PatchException("Tab history depth not kept")
            val register = (result as OneRegisterInstruction).registerA
            addInstructions(
                result.location.index + 1,
                """
                    invoke-static { v$history, v$register }, $HIDERS->backHistoryDepth(Ljava/util/List;I)I
                    move-result v$register
                """,
            )
            // Without a navigation bar Back from Search or a profile goes to Messages,
            // before the tab pops anything or walks the history (v0 is a local: the
            // method has 12 registers and one parameter).
            addInstructionsWithLabels(
                0,
                """
                    invoke-static { }, $TOP_BAR->interceptBack()Z
                    move-result v0
                    if-eqz v0, :keep
                    return v0
                    :keep
                    nop
                """,
            )
        }

        // The pager is tolerated missing (another Instagram build): Back keeps working.
        runCatching {
            PagerUserInputFingerprint.method.addInstructions(
                0,
                """
                    invoke-static { p0, p1 }, $TOP_BAR->userInput(Landroid/view/View;Z)Z
                    move-result p1
                """,
            )
        }
        runCatching {
            PagerSetItemFingerprint.method.addInstructions(
                0,
                """
                    invoke-static { p0, p2 }, $TOP_BAR->smoothScroll(Landroid/view/View;Z)Z
                    move-result p2
                """,
            )
        }
    }
}
