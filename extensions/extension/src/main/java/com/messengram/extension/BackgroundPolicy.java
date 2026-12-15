package com.messengram.extension;

/** Narrow exact-path denylist. Unknown background traffic is never guessed at. */
final class BackgroundPolicy {
    private BackgroundPolicy() { }

    static boolean isNonMessagingFetch(String path) {
        return "/api/v1/feed/timeline/".equals(path)
                || "/api/v1/clips/discover/stream/".equals(path)
                || "/api/v1/discover/explore/".equals(path);
    }
}
