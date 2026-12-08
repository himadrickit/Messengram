package com.feurstagram.extension;

import android.util.Log;
import android.view.View;
import android.widget.Toast;

import java.lang.ref.WeakReference;

/** Opens Instagram's own Settings action using the currently attached inbox fragment. */
public final class NativeSettings {
    private static final String TAG = "MessengramSettings";
    private static WeakReference<Object> inbox = new WeakReference<>(null);

    private NativeSettings() {}

    /** Called by the patch from the inbox fragment's onCreateView. */
    public static void rememberInbox(Object fragment) {
        inbox = new WeakReference<>(fragment);
    }

    static void open(View button) {
        Object fragment = inbox.get();
        if (fragment != null) {
            try {
                if (invokeNative(fragment)) return;
            } catch (Throwable error) {
                // Log the exception class, not session or account data.
                Log.w(TAG, "Native settings action failed: " + error.getClass().getSimpleName());
            }
        }
        Toast.makeText(button.getContext(),
                "Instagram settings unavailable; reopen Messages and try again", Toast.LENGTH_LONG).show();
    }

    /** Replaced by the version-specific bytecode patch. Never navigate elsewhere as a fallback. */
    private static boolean invokeNative(Object fragment) { return false; }
}
