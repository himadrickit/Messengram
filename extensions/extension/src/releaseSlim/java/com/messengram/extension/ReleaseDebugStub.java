package com.messengram.extension;

/** Release-only replacement. No receiver, tracing, capture, or remote controls. */
final class DebugBridge {
    private DebugBridge() {}

    static void recordResponse(String path, int status, long received, long delivered, int removed) {}
    static boolean shouldCapture(String path) { return false; }
    static void saveCapture(String path, byte[] body) {}
    static void notice(String text) {}
    public static boolean isNetworkTraceEnabled() { return false; }
    public static String pretendInstalledVersion() { return null; }
}
