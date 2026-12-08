package com.messengram.extension;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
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

    /** Open the native search surface directly, leaving the inbox underneath it. */
    static boolean openSearch() {
        Object fragment = inbox.get();
        if (fragment == null) return false;
        try {
            Activity activity = (Activity) fragment.getClass().getMethod("getActivity").invoke(fragment);
            Object session = fragment.getClass().getMethod("getSession").invoke(fragment);
            if (activity == null || activity.isFinishing() || session == null) return false;
            String token = (String) session.getClass().getMethod("getToken").invoke(session);
            if (token == null || token.isEmpty()) return false;
            Bundle args = new Bundle();
            args.putString("IgSessionManager.SESSION_TOKEN_KEY", token);
            args.putString("original_url", "instagram://explore/search");
            Intent intent = new Intent();
            intent.setClassName(activity, "com.instagram.urlhandlers.discovery.DiscoveryUrlHandlerActivity");
            intent.putExtra("com.instagram.url.extra.BUNDLE", args);
            activity.startActivity(intent);
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "Native search unavailable: " + error.getClass().getSimpleName());
            return false;
        }
    }

    /** Replaced by the version-specific bytecode patch. Never navigate elsewhere as a fallback. */
    private static boolean invokeNative(Object fragment) { return false; }
}
