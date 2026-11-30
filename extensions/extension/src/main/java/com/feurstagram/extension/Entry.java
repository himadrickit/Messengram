package com.feurstagram.extension;

import android.content.Context;
import android.view.ViewGroup;

/**
 * What the patches call into: the tab bar is built, and the DM-only interface is installed on it.
 * (This is all that is left of the settings screen's entry point; Messengram has no settings UI.)
 */
public final class Entry {

    private Entry() {}

    /** Called by the "DM-only UI hook" patch with the tab bar once Instagram has built it. */
    public static void installHomeTabWatcher(ViewGroup tabBar) {
        if (tabBar == null) return;
        Activities.track(tabBar.getContext());
        Hiders.installAll(tabBar);
    }

    static int dp(Context context, float value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
