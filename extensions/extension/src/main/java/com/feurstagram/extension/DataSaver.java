package com.feurstagram.extension;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.SystemClock;

/**
 * Whether the phone is on mobile data right now. Wi-Fi counts as not mobile, a
 * phone hotspot included (it is Wi-Fi to the phone using it), so what is held back
 * on mobile data is available there. Read from the system's own network state and
 * cached for a few seconds: it is asked once per response and per layout pass.
 */
final class DataSaver {

    private static final long CACHE_MS = 3000L;
    private static boolean sMobile;
    private static long sAt = -CACHE_MS;

    private DataSaver() {}

    private static boolean sBasic;
    private static long sBasicAt = -CACHE_MS;

    /** Basic mode: Android's Data Saver is on. Media is not fetched then. */
    static synchronized boolean isBasicMode() {
        long now = SystemClock.uptimeMillis();
        if (now - sBasicAt < CACHE_MS) return sBasic;
        sBasicAt = now;
        try {
            Context context = Config.getAppContext();
            ConnectivityManager manager = context == null ? null
                    : (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            sBasic = manager != null
                    && manager.getRestrictBackgroundStatus() == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED;
        } catch (Throwable t) {
            sBasic = false;
        }
        return sBasic;
    }

    static synchronized boolean onMobileData() {
        long now = SystemClock.uptimeMillis();
        if (now - sAt < CACHE_MS) return sMobile;
        sAt = now;
        sMobile = read();
        return sMobile;
    }

    private static boolean read() {
        try {
            Context context = Config.getAppContext();
            if (context == null) return false;
            ConnectivityManager manager =
                    (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network network = manager == null ? null : manager.getActiveNetwork();
            NetworkCapabilities caps = network == null ? null : manager.getNetworkCapabilities(network);
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        } catch (Throwable t) {
            return false; // unknown: do not hold anything back
        }
    }
}
