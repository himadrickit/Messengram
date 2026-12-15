package com.messengram.extension;

import android.app.ActivityManager;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;
import java.util.Locale;

/**
 * Notification helpers and the legacy background guard.
 *
 * Restricts only known feed/discovery fetches while backgrounded. It never kills
 * processes or cancels scheduled jobs; unknown requests pass through. Notification
 * filtering remains active and allows call/foreground notifications.
 */
public final class BackgroundGuard {

    private BackgroundGuard() {}

    private static final String TAG = "Messengram";
    private static volatile Application sApp;
    private static boolean sForeground = true;
    private static long sForegroundAt = -5000L;

    // Network classification only: never kill processes, cancel jobs or
    // interrupt calls just because the activity is in the background.
    public static void start(Application app) {
        if (app != null) sApp = app;
    }

    /**
     * The app is in use: it is on screen, or another app's screen sits on top of it inside its own
     * task, which is what the photo picker, the camera, the share sheet and a browser tab do when
     * the app opens them. Leaving for the home screen or another task is not that: the top
     * activity of the task is the app's own then.
     */
    private static boolean isActive() {
        return isForeground() || foreignOnTop();
    }

    private static boolean foreignOnTop() {
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            ActivityManager manager = (ActivityManager) sApp.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.AppTask> tasks = manager == null ? null : manager.getAppTasks();
            if (tasks == null) return false;
            for (ActivityManager.AppTask task : tasks) {
                ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                ComponentName top = info == null ? null : info.topActivity;
                if (top != null && !sApp.getPackageName().equals(top.getPackageName())) return true;
            }
        } catch (Throwable ignored) {
            // unknown: not treated as in use
        }
        return false;
    }

    /** Whether any process of the app has the screen: its top activity or one visible behind another. */
    private static synchronized boolean isForeground() {
        long now = SystemClock.elapsedRealtime();
        if (now - sForegroundAt < 1500L) return sForeground;
        boolean foreground = true; // unknown means on screen: nothing is held back
        try {
            ActivityManager manager = (ActivityManager) sApp.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> list = manager == null ? null : manager.getRunningAppProcesses();
            if (list != null && !list.isEmpty()) {
                foreground = false;
                for (ActivityManager.RunningAppProcessInfo info : list) {
                    if (info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                            || info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) {
                        foreground = true;
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            foreground = true;
        }
        sForeground = foreground;
        sForegroundAt = now;
        return foreground;
    }

    // Only positively identified feed discovery requests are unnecessary in the
    // background. Unknown paths, messaging, uploads, media, calls and pushes
    // pass through; matching a whole host or a generic /media path is unsafe.
    static boolean blocksRequest(String path) {
        if (sApp == null || path == null || isActive()) return false;
        return BackgroundPolicy.isNonMessagingFetch(path);
    }

    // --- Direct messages only ----------------------------------------------------------------------

    /** Channels of Direct messages, by what their id says; others are likes, follows, posts, stories, reels. */
    private static boolean isDirectChannel(String channel) {
        if (channel == null) return true; // before channels (or unknown): not guessed at
        String c = channel.toLowerCase(Locale.ROOT);
        return c.contains("direct") || c.contains("message") || c.contains("chat")
                || c.contains("thread") || c.contains("inbox") || c.contains("dm")
                || c.contains("call") || c.contains("voip") || c.contains("rtc");
    }

    private static boolean allow(Notification notification) {
        if (notification == null || Build.VERSION.SDK_INT < 26) return true;
        if (Notification.CATEGORY_CALL.equals(notification.category)
                || (notification.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) return true;
        String channel = notification.getChannelId();
        boolean allowed = isDirectChannel(channel);
        if (!allowed) Log.i(TAG, "dropped notification, channel=" + channel);
        return allowed;
    }

    /** Replaces NotificationManager.notify(tag, id, notification) in the app's code. */
    public static void notify(NotificationManager manager, String tag, int id, Notification notification) {
        if (allow(notification)) manager.notify(tag, id, notification);
    }

    /** Replaces NotificationManager.notify(id, notification) in the app's code. */
    public static void notify(NotificationManager manager, int id, Notification notification) {
        if (allow(notification)) manager.notify(id, notification);
    }
}
