package com.feurstagram.patches.display

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.resourcePatch
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM

// Messengram's launcher icon: Instagram's gradient behind an outlined Messenger bubble and
// bolt, as an adaptive icon (with a themed-icon layer). The icon is the app's "mipmap/icon";
// its adaptive file is found by name in whichever mipmap-anydpi folder the decoder wrote,
// and rewritten to point at the two drawables added here. The app's name is set by the
// Clone patch.
private const val BACKGROUND = """<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">
    <gradient android:type="linear" android:angle="45">
        <item android:offset="0.0" android:color="#FFFEDA77"/>
        <item android:offset="0.25" android:color="#FFF58529"/>
        <item android:offset="0.5" android:color="#FFDD2A7B"/>
        <item android:offset="0.75" android:color="#FF8134AF"/>
        <item android:offset="1.0" android:color="#FF515BD4"/>
    </gradient>
</shape>
"""

private const val ADAPTIVE = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/messengram_background"/>
    <foreground android:drawable="@drawable/messengram_foreground"/>
    <monochrome android:drawable="@drawable/messengram_foreground"/>
</adaptive-icon>
"""

@Suppress("unused")
val brandingPatch = resourcePatch(
    name = "Messengram icon",
    description = "Replaces the launcher icon with Instagram's gradient and an outlined Messenger logo.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    execute {
        val foreground = object {}.javaClass.classLoader
            .getResourceAsStream("feurstagram/messengram_foreground.xml")?.use { String(it.readBytes()) }
            ?: throw PatchException("feurstagram/messengram_foreground.xml is missing from the patch bundle")

        fun write(path: String, text: String) {
            val file = get(path)
            file.parentFile.mkdirs()
            file.writeText(text)
        }
        write("res/drawable/messengram_background.xml", BACKGROUND)
        write("res/drawable/messengram_foreground.xml", foreground)

        val icons = get("res").walkTopDown()
            .filter { it.isFile && it.name == "icon.xml" && it.parentFile.name.startsWith("mipmap-anydpi") }
            .toList()
        if (icons.isEmpty()) throw PatchException("The adaptive launcher icon (mipmap-anydpi*/icon.xml) was not found")
        icons.forEach { it.writeText(ADAPTIVE) }
    }
}
