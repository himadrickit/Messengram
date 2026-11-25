package com.feurstagram.extension;

/**
 * Animation-duration gate.
 *
 * {@code AnimationsPatch} reroutes every argument Instagram passes to a stable
 * Android framework animation setter — {@code Animator}/{@code ValueAnimator}/
 * {@code ObjectAnimator}/{@code AnimatorSet}/{@code Transition}'s
 * {@code setDuration(long)}, {@code ViewPropertyAnimator}'s {@code setDuration(long)},
 * and {@code Activity}'s {@code overridePendingTransition(int, int)} — through
 * one of these gates, right before the original (untouched) call. The original
 * instruction still runs with the gated value in place, so the receiver, the
 * call's return value and any builder chaining are exactly as Instagram wrote
 * them; only the number changes.
 *
 * Zeroing a duration this way is the same idea as Android's own "Animator
 * duration scale" developer option, scoped to this one app instead of system
 * wide. It only catches a duration Instagram's code sets explicitly in a call
 * like this one — a duration baked into an XML animator resource and never
 * overridden in code, or a third-party rendering library's own internal timing
 * (Lottie compositions, for instance), is outside what this can reach.
 */
public final class Animations {

    private Animations() {}

    /** Gate for {@code Animator}/{@code ValueAnimator}/{@code ObjectAnimator}/
     *  {@code AnimatorSet}/{@code Transition}.setDuration(long) and
     *  {@code ViewPropertyAnimator}.setDuration(long). */
    public static long gateDuration(long requested) {
        return Config.isAnimationsReduced() ? 0L : requested;
    }

    /** Gate for one resource-id argument of {@code Activity.overridePendingTransition(int, int)}. */
    public static int gateTransitionResource(int requested) {
        return Config.isAnimationsReduced() ? 0 : requested;
    }
}
