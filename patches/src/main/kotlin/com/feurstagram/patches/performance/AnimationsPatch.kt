package com.feurstagram.patches.performance

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val ANIMATIONS = "Lcom/feurstagram/extension/Animations;"

/** Framework classes whose setDuration(long) a wide-argument gate applies to. */
private val DURATION_CLASSES = setOf(
    "Landroid/animation/Animator;",
    "Landroid/animation/ValueAnimator;",
    "Landroid/animation/ObjectAnimator;",
    "Landroid/animation/AnimatorSet;",
    "Landroid/view/ViewPropertyAnimator;",
    "Landroid/transition/Transition;",
)

private const val ACTIVITY = "Landroid/app/Activity;"

/** Matches an `invoke-*` of one of DURATION_CLASSES' setDuration(long). */
private fun ReferenceInstruction.isSetDuration(): Boolean {
    val ref = reference as? MethodReference ?: return false
    return ref.name == "setDuration" && ref.parameterTypes.map { it.toString() } == listOf("J") &&
        DURATION_CLASSES.contains(ref.definingClass)
}

/** Matches an `invoke-*` of Activity.overridePendingTransition(int, int). */
private fun ReferenceInstruction.isOverridePendingTransition(): Boolean {
    val ref = reference as? MethodReference ?: return false
    return ref.definingClass == ACTIVITY && ref.name == "overridePendingTransition" &&
        ref.parameterTypes.map { it.toString() } == listOf("I", "I")
}

/**
 * Cuts Instagram's own code-set animation durations to zero, for a snappier,
 * more immediate feel: list item add/remove/move (RecyclerView's default item
 * animator is built on ViewPropertyAnimator), like-button and badge pop
 * animations, tab and page transitions, and Activity-to-Activity transitions.
 *
 * Unlike `SetColorModePatch`, which replaces the call itself (its return value
 * is never used for chaining), this patch leaves every matched call untouched
 * and instead rewrites the duration *argument* right before it, through
 * `Animations.gateDuration`/`gateTransitionResource`. That keeps the original
 * instruction's receiver, return value and any builder chaining exactly as
 * Instagram wrote them — only the number passed in changes.
 *
 * Every matched method is a stable Android framework API (`Animator` and its
 * subclasses, `ViewPropertyAnimator`, `Transition`, `Activity`), not an
 * obfuscated Instagram name, so — as with `SetColorModePatch` — this needs no
 * per-version maintenance: a build that stops calling one of them simply gets
 * no rewrite there.
 *
 * What this cannot reach: a duration set only in an XML animator resource and
 * never overridden in code, and a third-party rendering library's own internal
 * timing (Lottie compositions, used for some of Instagram's illustrations, do
 * not go through `Animator.setDuration`).
 */
@Suppress("unused")
val animationsPatch = bytecodePatch(
    name = "Reduce animations",
    description = "Cuts Instagram's own list, transition and button animations to zero duration " +
        "for a snappier feel. Does not reach XML-defined animator resources or Lottie's own " +
        "internal timing.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        classDefForEach classes@{ classDef ->
            if (classDef.type.startsWith("Lcom/feurstagram/extension/")) return@classes

            val touchesTarget = classDef.methods.any { method ->
                method.implementation?.instructions?.any {
                    it is ReferenceInstruction && (it.isSetDuration() || it.isOverridePendingTransition())
                } == true
            }
            if (!touchesTarget) return@classes

            mutableClassDefBy(classDef).methods.forEach methods@{ method ->
                method.implementation ?: return@methods

                // Insertions shift later indices, so collect targets up front and
                // walk them back-to-front: each insertion then only invalidates
                // indices after itself, which are already done.
                val targets = method.instructions.withIndex().filter { (_, insn) ->
                    insn is ReferenceInstruction && (insn.isSetDuration() || insn.isOverridePendingTransition())
                }

                for ((index, insn) in targets.reversed()) {
                    // Every matched call takes at most two 32-bit-register-wide
                    // arguments past the receiver, which always fits the 5-register
                    // invoke form; the rare register-pressure case that forces the
                    // range form is left untouched rather than mishandled.
                    val args = insn as? FiveRegisterInstruction ?: continue
                    val ref = (insn as ReferenceInstruction).reference as MethodReference
                    if (ref.name == "setDuration") {
                        // A wide long argument: registerD/registerE are the
                        // (low, high) pair the compiler already laid out as
                        // consecutive registers for this invoke.
                        val durLo = args.registerD
                        val durHi = args.registerE
                        method.addInstructions(
                            index,
                            """
                                invoke-static { v$durLo, v$durHi }, $ANIMATIONS->gateDuration(J)J
                                move-result-wide v$durLo
                            """.trimIndent(),
                        )
                    } else {
                        val enter = args.registerD
                        val exit = args.registerE
                        method.addInstructions(
                            index,
                            """
                                invoke-static { v$enter }, $ANIMATIONS->gateTransitionResource(I)I
                                move-result v$enter
                                invoke-static { v$exit }, $ANIMATIONS->gateTransitionResource(I)I
                                move-result v$exit
                            """.trimIndent(),
                        )
                    }
                }
            }
        }
    }
}
