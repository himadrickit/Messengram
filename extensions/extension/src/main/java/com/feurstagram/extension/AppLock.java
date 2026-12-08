package com.feurstagram.extension;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * A PIN lock in front of the whole app: {@link LockActivity} is shown on a cold start and
 * on every return from the background, until the right PIN is entered. This class is the
 * part with no UI \u2014 whether a PIN is set, checking one against it, and watching the
 * app's own activity lifecycle to decide when a lock is due.
 *
 * <h2>Storage</h2>
 * The PIN itself is never stored. What is stored, in the app's own private preferences
 * is a value encrypted with a key that lives in the Android
 * Keystore (hardware-backed where the device has it) and never leaves it: checking a PIN
 * decrypts the stored authenticated ciphertext and compares its plaintext in constant time.
 * This is an app-level lock, not a guarantee against a modified app or a rooted device. There is no
 * recovery flow: a forgotten PIN means uninstalling (which clears the app's private data,
 * this included, same as any other app) and setting a new one after reinstalling.
 *
 * <h2>When the lock is due</h2>
 * An {@link Application.ActivityLifecycleCallbacks} tracks the same boundary
 * {@link BackgroundGuard} already does \u2014 whether any activity of the app is started \u2014
 * and marks the lock due the moment that count goes from zero to one: a cold start, or a
 * real return from the background, not a configuration change or a dialog passing in
 * front of the same activity.
 */
public final class AppLock {

    private AppLock() {}

    private static final String KEYSTORE_ALIAS = "feurstagram_applock";
    private static final String KEY_CIPHERTEXT = "applock_pin_ct";
    private static final String KEY_IV = "applock_pin_iv";
    // The marker and PIN are encrypted together. The marker is public and is not a salt.
    // The keystore-generated random IV and GCM tag are saved along with the ciphertext.
    private static final byte[] MARKER = "feurstagram-applock-v1".getBytes();

    private static volatile int sStartedActivities;
    private static volatile boolean sLockDue;
    private static volatile Class<?> sLockActivity;
    private static volatile boolean sRegistered;

    // --- Wiring --------------------------------------------------------------------------------

    /** Called from Application.onCreate, in every process, same as {@link BackgroundGuard#start}. */
    public static void start(Application app) {
        if (app == null || sRegistered) return;
        try {
            sLockActivity = Class.forName("com.feurstagram.extension.LockActivity");
        } catch (Throwable t) {
            return; // the manifest entry didn't make it into this build; nothing to show
        }
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle savedInstanceState) {}

            @Override
            public void onActivityStarted(Activity activity) {
                boolean wasInBackground = sStartedActivities == 0;
                sStartedActivities++;
                if (wasInBackground && isPinSet(activity) && activity.getClass() != sLockActivity) {
                    sLockDue = true;
                }
                if (sLockDue && activity.getClass() != sLockActivity) {
                    activity.startActivity(new Intent(activity, sLockActivity)
                            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
                }
            }

            @Override
            public void onActivityResumed(Activity activity) {}

            @Override
            public void onActivityPaused(Activity activity) {}

            @Override
            public void onActivityStopped(Activity activity) {
                if (sStartedActivities > 0) sStartedActivities--;
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle outState) {}

            @Override
            public void onActivityDestroyed(Activity activity) {}
        });
        sRegistered = true;
    }

    /** The lifecycle hook must be installed before offering PIN setup. */
    static boolean isStarted() { return sRegistered && sLockActivity != null; }

    /** Called by {@link LockActivity} once the right PIN has been entered. */
    static void unlock() {
        sLockDue = false;
    }

    // --- The PIN itself --------------------------------------------------------------------

    static boolean isPinSet(Context context) {
        SharedPreferences prefs = prefs(context);
        return prefs != null && prefs.contains(KEY_CIPHERTEXT);
    }

    static boolean verify(Context context, String pin) {
        try {
            byte[] stored = decode(prefs(context).getString(KEY_CIPHERTEXT, null));
            byte[] iv = decode(prefs(context).getString(KEY_IV, null));
            if (stored == null || iv == null) return false;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            // Android Keystore normally rejects caller-provided IVs for encryption.
            // Decrypt the existing value instead; GCM also authenticates it before use.
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), new GCMParameterSpec(128, iv));
            byte[] plaintext = cipher.doFinal(stored);
            return java.security.MessageDigest.isEqual(plaintext, saltedMarker(pin));
        } catch (Throwable t) {
            return false; // a keystore or crypto failure locks the app out, never in
        }
    }

    /** Saves {@code pin} as the new (and only) PIN, replacing any previous one. */
    static boolean setPin(Context context, String pin) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey());
            byte[] ciphertext = cipher.doFinal(saltedMarker(pin));
            SharedPreferences.Editor editor = prefs(context).edit();
            editor.putString(KEY_CIPHERTEXT, encode(ciphertext));
            editor.putString(KEY_IV, encode(cipher.getIV()));
            return editor.commit();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Debug builds only: {@link DebugBridge}'s escape hatch for a forgotten PIN while testing. */
    static void clearPin(Context context) {
        SharedPreferences prefs = prefs(context);
        if (prefs != null && prefs.edit().remove(KEY_CIPHERTEXT).remove(KEY_IV).commit()) {
            sLockDue = false;
        }
    }

    // --- Key and marker --------------------------------------------------------------------

    private static byte[] saltedMarker(String pin) {
        byte[] pinBytes = pin.getBytes();
        byte[] out = new byte[MARKER.length + pinBytes.length];
        System.arraycopy(MARKER, 0, out, 0, MARKER.length);
        System.arraycopy(pinBytes, 0, out, MARKER.length, pinBytes.length);
        return out;
    }

    private static SecretKey secretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        SecretKey existing = (SecretKey) keyStore.getKey(KEYSTORE_ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                // Keep randomized encryption enabled; ENCRYPT_MODE generates a fresh IV.
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }

    private static String encode(byte[] data) {
        return Base64.encodeToString(data, Base64.NO_WRAP);
    }

    private static byte[] decode(String data) {
        return data == null ? null : Base64.decode(data, Base64.NO_WRAP);
    }

    private static final String PREFS = "feurstagram_applock_prefs";

    private static SharedPreferences prefs(Context context) {
        Context app = context == null ? null : context.getApplicationContext();
        return app == null ? null : app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

}
