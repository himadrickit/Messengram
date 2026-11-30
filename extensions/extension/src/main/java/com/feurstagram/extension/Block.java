package com.feurstagram.extension;

import android.util.Log;

import java.io.IOException;
import java.net.URI;

/** Content policy and parse-level filtering. Requests always use Instagram's transport. */
public final class Block {

    private Block() {}

    /**
     * Account/user recommendation surfaces ("Suggested for you", chaining, ...).
     * {@code /discover/surface_with_su/} is deliberately absent: the same response
     * carries a profile's mutual followers, and its "Mutual" tab never loads once
     * the suggestions in it are emptied.
     */
    private static final String[] SUGGESTED = {
            "/discover/ayml/",
            "/discover/sectioned_ayml/",
            "/discover/chaining/",
            "/discover/recommended_accounts_for_category/",
            "/discover/suggested_businesses/",
            "/discover/recs_from_friends_suggestions/",
            "/discover/recs_from_friends_user_info/",
            "/discover/fetch_suggestion_details/",
            "/discover/account_discovery/",
            "/discover/reshare_suggestions/",
            "/fbsearch/accounts_recs/",
            "/friendships/feed_favorites_suggestions/",
            "/friendships/share_to_friends_story_suggested_users/",
            "/direct_v2/search_friending_suggestions/",
            "/business/discovery/suggest_business/",
    };

    /** Ad-delivery surfaces injected into feed, stories, profile, DMs, explore, commerce. */
    private static final String[] ADS = {
            "/api/v1/ads/",
            // Story ads, injected between the stories of the people you follow. No
            // trailing slash: the family has a "_www" sibling.
            "/feed/injected_reels_media",
            "/feed/async_ads_ranking/",
            "/feed/contextual_multi_ads/",
            "/feed/shop_everything_feed_of_ads",
            "/feed/user_interests_contextual_feed_of_ads/",
            "/clips/ads_discover_sync_flow/",
            "/discover/chaining_experience_contextual_ads/",
            "/discover/chaining_experience_notification_ads/",
            "/direct_v2/ads_for_ctd_ads_thread_view/",
            "/direct_v2/should_show_ad_responses_tab/",
            "/profile_ads/get_profile_ads/",
            "/stories/stories_high_intent_discovery_ads/",
            "/stories/stories_intent_aware_ads/",
            "/commerce/product_collections/ads_collection_page/",
    };

    /**
     * Analytics sinks, cancelled while "Block telemetry" is on (the default). Only
     * the batches of client events and the ad-measurement script: login, two-factor,
     * integrity and security checks, configuration and every content request keep
     * going, and read receipts and story views are left to ghost mode.
     * Measured on 456: Pigeon/Falco event batches go to {@code <host>/pigeon_nest}
     * or {@code <host>/logging_client_events} (graph.instagram.com, graph.facebook.com).
     */
    private static final String[] TELEMETRY = {
            "/pigeon_nest",
            "/logging_client_events",
            // Which experiment flags the app read, uploaded as its own log.
            "/launcher/mobileconfiglogging/",
            // Impressions of the activity feed's rows.
            "/news/log/",
            // Meta's ad-measurement pixel, injected into pages of the in-app browser.
            "/fbevents.js",
    };

    /**
     * Chat themes: the catalogue the picker shows and the preview of a customised theme.
     * Cancelled for good, so no theme data is fetched; the theme a thread already has comes
     * with the thread itself and is not touched here.
     */
    private static final String[] CHAT_THEMES = {
            "/direct_v2/selectable_themes/",
            "/direct_v2/threads/customized_theme_preview/",
    };

    /**
     * Hosts that are only analytics, ads or test endpoints. The capture of a closed app showed
     * test-gateway.instagram.com and graph.facebook.com being reached; nothing a Direct-messages
     * app needs lives on them.
     */
    private static final String[] TRACKER_HOSTS = {
            "test-gateway.instagram.com",
            "graph.facebook.com",
            "b-graph.facebook.com",
            "graph-www.facebook.com",
    };

    static boolean isTracker(String host) {
        if (host == null) return false;
        for (String blocked : TRACKER_HOSTS) {
            if (host.equals(blocked)) return true;
        }
        return false;
    }

    /** Meta AI and the generative-AI surfaces: the bot threads, summaries, studio and side chat. */
    private static final String[] META_AI = {
            "/gen_ai", "/genai", "meta_ai", "metaai", "/aistudio", "/ai_studio", "genaisummary",
    };

    static boolean isMetaAi(String path) {
        return path != null && containsAny(path.toLowerCase(java.util.Locale.ROOT), META_AI);
    }

    /**
     * In basic mode (Data Saver) video is not fetched from the CDN. Photos are: a photo in a
     * chat, and the one just sent, must always load.
     */
    static boolean isMedia(String host, String path) {
        if (host == null || path == null || !host.endsWith(".fbcdn.net") || !DataSaver.isBasicMode()) return false;
        return path.contains(".mp4") || path.contains(".m4s") || path.contains("/o1/v/") || path.contains("/v/t16/");
    }

    /**
     * Sending something: the upload hosts, the upload and finish requests, and the Direct
     * broadcast requests that deliver it. None of Messengram's own cancel rules touch these.
     */
    static boolean isEssential(String host, String path) {
        if (host != null && host.startsWith("rupload.")) return true;
        return path != null && (path.contains("/rupload") || path.contains("/upload_")
                || path.contains("/direct_v2/threads/broadcast/"));
    }

    static boolean isChatTheme(String path) {
        return path != null && containsAny(path, CHAT_THEMES);
    }

    static boolean isTelemetry(String path) {
        return path != null && containsAny(path, TELEMETRY);
    }

    /**
     * Called by Instagram's network layer as each request starts. Content requests
     * are never touched here (they are filtered once their response arrives); a
     * telemetry upload is cancelled with an IOException, which Instagram's uploader
     * treats as a network failure.
     */
    public static void onRequest(URI uri) throws IOException {
        if (uri == null) return;
        String path = uri.getPath();
        boolean telemetry = Config.isTelemetryBlocked() && isTelemetry(path);
        // Story views belong to ghost mode, never to the telemetry switch.
        boolean storySeen = !telemetry && Ghost.isStorySeen(uri) && Ghost.hideStoryViews();
        boolean comments = Comments.isCommentList(path) && Config.isCommentsBlocked();
        boolean essential = isEssential(uri.getHost(), path);
        boolean theme = !essential && isChatTheme(path);
        boolean tracker = !essential && isTracker(uri.getHost());
        boolean metaAi = !essential && isMetaAi(path);
        boolean media = !essential && isMedia(uri.getHost(), path);
        boolean background = BackgroundGuard.blocksRequest(path) && !essential;
        if (theme || tracker || metaAi || media || background) {
            DebugBridge.notice("Messengram blocked: " + uri.getHost() + path);
        }
        if (DebugBridge.isNetworkTraceEnabled()) {
            Log.i("FeurNet", (telemetry || storySeen || comments || theme || tracker || metaAi || media || background ? "cancel " : "request ") + uri.getHost() + " " + path);
        }
        if (theme) throw new IOException("Chat themes blocked by Messengram");
        if (tracker) throw new IOException("Tracker host blocked by Messengram");
        if (metaAi) throw new IOException("Meta AI blocked by Messengram");
        if (media) throw new IOException("Media blocked in basic mode by Messengram");
        if (background) throw new IOException("Background fetch blocked by Messengram");
        if (comments) throw new IOException("Comments blocked by Feurstagram");
        if (telemetry) throw new IOException("Telemetry blocked by Feurstagram");
        if (storySeen) throw new IOException("Story view hidden by Feurstagram");
        if (isOpenedReel(uri)) openedReelStarted(uri);
    }

    // --- A reel opened on its own (a link, a share in a story or a DM) ------------

    /**
     * The reel viewer opened on one reel asks for that reel ({@code /clips/items/}
     * with its id) and, at the same time, for the reels to scroll to after it
     * ({@code /clips/discover/stream/}). With Reels blocked the second one comes back
     * empty, and after a cache wipe it can land first: the viewer then has nothing
     * at all to show and fails ("Something went wrong", issue #184), while a second
     * tap works from the cache. So an emptied stream waits for the opened reel's own
     * request to finish first, never longer than {@link #OPENED_REEL_WAIT_MS}.
     */
    private static final long OPENED_REEL_WAIT_MS = 2500L;
    /** How long a started request counts as in flight if its end is never seen. */
    private static final long OPENED_REEL_STALE_MS = 6000L;
    private static final java.util.Map<URI, Long> OPENED_REELS = new java.util.HashMap<>();

    static boolean isOpenedReel(URI uri) {
        String path = uri.getPath();
        String query = uri.getRawQuery();
        return path != null && path.contains("/clips/items/") && query != null && query.contains("clips_media_ids");
    }

    static boolean isReelChaining(URI uri) {
        return uri != null && uri.getPath() != null && uri.getPath().contains("/clips/discover/stream/");
    }

    private static void openedReelStarted(URI uri) {
        synchronized (OPENED_REELS) {
            OPENED_REELS.put(uri, System.currentTimeMillis());
        }
    }

    static void openedReelDone(URI uri) {
        synchronized (OPENED_REELS) {
            if (OPENED_REELS.remove(uri) != null) OPENED_REELS.notifyAll();
        }
    }

    /** Wait (bounded) until no opened-reel request is in flight. */
    static void awaitOpenedReels() {
        long deadline = System.currentTimeMillis() + OPENED_REEL_WAIT_MS;
        synchronized (OPENED_REELS) {
            while (true) {
                long now = System.currentTimeMillis();
                java.util.Iterator<Long> started = OPENED_REELS.values().iterator();
                while (started.hasNext()) {
                    if (now - started.next() > OPENED_REEL_STALE_MS) started.remove();
                }
                if (OPENED_REELS.isEmpty() || now >= deadline) return;
                try {
                    OPENED_REELS.wait(deadline - now);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** A profile's posts ({@code /feed/user/<id>/}) and reels ({@code /clips/user/}); its stories are not. */
    static boolean isProfileGrid(String path) {
        if (path.matches(".*/feed/user/[^/]+/")) return true;
        return path.endsWith("/clips/user/");
    }

    /** Only content delivery is filtered; logging, seen, uploads and security are untouched. */
    static boolean hidesResponse(URI uri) {
        if (uri == null || uri.getHost() == null || uri.getPath() == null) return false;
        String host = uri.getHost().toLowerCase(java.util.Locale.ROOT);
        if (!host.equals("instagram.com") && !host.endsWith(".instagram.com")) return false;
        String path = uri.getPath();
        return (Config.isFeedBlocked() && path.contains("/feed/timeline/"))
                || (Config.isStoriesBlocked() && path.contains("/feed/reels_tray"))
                || (Config.isExploreBlocked() && path.contains("/discover/topical_explore"))
                // The reels stream is what preloads the next reels: held back on mobile data, so
                // only the reel you opened (and Blend) loads. Blend is blocked with Reels only.
                || ((Config.isReelsBlocked() || DataSaver.onMobileData())
                    && (path.contains("/clips/home/") || path.contains("/clips/discover")))
                || path.contains("/clips/get_blend_medias/") // Blend: never
                || (Config.isProfileGridBlocked() && isProfileGrid(path))
                || (Config.isSuggestedBlocked() && containsAny(path, SUGGESTED))
                || (Config.isAdsBlocked() && containsAny(path, ADS));
    }

    /**
     * Name of the story-tray model's getter for {@code reel_type}. Obfuscated and
     * renamed every release, so the patch rewrites this body with the name it
     * finds in the model's serializer.
     */
    static String trayEntryTypeGetter() {
        return "";
    }

    /**
     * Story-tray hook: called with every entry Instagram's tray parser builds.
     * Returns null for a suggested account ({@code reel_type} "suggested_user")
     * when suggestions are blocked; the tray loop already skips entries that
     * parse to null, so the suggestion never reaches the tray. These come inside
     * the tray response itself, so the network block cannot catch them.
     */
    public static Object filterTrayEntry(Object entry) {
        // Not gated on the Stories block: this parser builds every story model
        // (a profile's ring, search, highlights, links), not only the home tray's
        // entries. The tray itself is emptied at the response level, so dropping
        // here made every story "unavailable" once the tray was hidden (#180).
        if (entry == null || !Config.isSuggestedBlocked()) return entry;
        try {
            String getter = trayEntryTypeGetter();
            if (getter.isEmpty()) return entry;
            Object type = entry.getClass().getMethod(getter).invoke(entry);
            boolean drop = "suggested_user".equals(String.valueOf(type));
            if (DebugBridge.isNetworkTraceEnabled()) {
                Log.i("FeurTray", (drop ? "drop " : "keep ") + type);
            }
            return drop ? null : entry;
        } catch (Throwable t) {
            return entry; // never break the tray over a shape we did not expect
        }
    }

    private static boolean containsAny(String path, String[] needles) {
        for (String needle : needles) {
            if (path.contains(needle)) return true;
        }
        return false;
    }

}
