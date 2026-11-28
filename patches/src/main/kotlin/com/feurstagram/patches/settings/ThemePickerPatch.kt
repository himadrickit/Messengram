package com.feurstagram.patches.settings

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM

// The screens of the chat theme and font picker ("customise" palette) are closed as soon as
// they open. Themes are not removed from chats: one a thread already has is part of the
// thread's own data, and cutting that out could break the inbox and the chat.
//
// All three are manifest activities, so the class names are stable between versions; the
// method of the two link handlers is obfuscated, so each hook is optional.
private const val FINISH = "invoke-virtual/range { p0 .. p0 }, Landroid/app/Activity;->finish()V"

internal object ThemeSettingsLinkFingerprint : Fingerprint(
    definingClass = "Lcom/instagram/settings/urlhandlers/themesettings/ThemeSettingsUrlHandlerActivity;",
    name = "A2r",
)

internal object ThemePickerLinkFingerprint : Fingerprint(
    definingClass = "Lcom/instagram/urlhandlers/directaccountthemepicker/DirectAccountThemePickerUrlHandlerActivity;",
    name = "A2r",
)

internal object CustomThemeCropFingerprint : Fingerprint(
    definingClass = "Lcom/instagram/direct/fragment/thread/chatsettings/DirectCustomThemeCropActivity;",
    name = "onCreate",
)

@Suppress("unused")
val themePickerPatch = bytecodePatch(
    name = "No theme picker",
    description = "Closes the chat theme and font picker and the custom background cropper as soon as " +
        "they open. Themes already on a chat are left alone.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    execute {
        // The two deep-link handlers: finish, and skip the code that would open the picker.
        runCatching { ThemeSettingsLinkFingerprint.method.addInstructions(0, "$FINISH\nreturn-void") }
        runCatching { ThemePickerLinkFingerprint.method.addInstructions(0, "$FINISH\nreturn-void") }
        // The cropper keeps its own onCreate (the super call must run), so it only finishes.
        runCatching { CustomThemeCropFingerprint.method.addInstructions(0, FINISH) }
    }
}
