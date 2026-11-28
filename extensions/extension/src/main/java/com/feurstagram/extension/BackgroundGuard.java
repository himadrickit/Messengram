package com.feurstagram.extension;

import android.app.ActivityManager;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;
import java.util.Locale;

/**
 * Messengram's background policy: the app runs while it is on screen, and for a few
 * minutes after, and in between it is woken only by a push.
 *
 * <ul>
 *   <li><b>Freezing.</b> Every process of the app, the main one and the helpers
 *       (the push and MQTT connections among them), checks every few seconds whether any
 *       process of the app is on screen. After {@link #IDLE_MS} without it, or after
 *       {@link #IDLE_NOTIFICATIONS_OFF_MS} (five seconds) when notifications are switched off
 *       for the app, because then nothing is waiting for a push,
 *       the whole app is killed: its processes, and the jobs scheduled with the system.
 *       A push (Firebase) starts it again for as long as it takes to show the notification.</li>
 *   <li><b>No background fetching.</b> With nothing on screen the HTTP requests of the app are
 *       cancelled ({@link #blocksRequest}), except the push registration, sending a text,
 *       and, for a short while after a push, the Direct requests it asks for.</li>
 *   <li><b>Direct messages only.</b> A notification whose channel is not a Direct one
 *       (likes, follows, posts, stories, reels) is not shown ({@link #notify}).</li>
 * </ul>
 */
public final class BackgroundGuard {

    private BackgroundGuard() {}

    /** After the app has left the screen, how long it keeps running. */
    private static final long IDLE_MS = 3L * 60L * 1000L;
    /** The same when notifications are off for the app: nothing is waiting to be shown. */
    private static final long IDLE_NOTIFICATIONS_OFF_MS = 5L * 1000L;
    private static final long CHECK_MS = 3L * 1000L;
    /** After a push, the Direct requests it needs are let through for this long. */
    private static final long PUSH_WINDOW_MS = 30L * 1000L;
    /** Each upload request keeps the app alive for this long, so a photo or video is never cut off. */
    private static final long UPLOAD_GRACE_MS = 90L * 1000L;
    private static final String TAG = "Messengram";

    private static volatile Application sApp;
    private static volatile long sLastActive = SystemClock.elapsedRealtime();
    private static volatile long sPushAt = -PUSH_WINDOW_MS;
    /** An upload (a photo being sent) is under way: the app is kept alive and its requests let through. */
    private static volatile long sUploadAt = -UPLOAD_GRACE_MS;
    private static boolean sForeground = true;
    private static long sForegroundAt = -5000L;

    // --- Started from Application.onCreate, in every process of the app ---------------------

    public static void start(Application app) {
        if (app == null || sApp != null) return;
        sApp = app;
        sLastActive = SystemClock.elapsedRealtime();
        final Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    if (tick()) return; // frozen
                } catch (Throwable ignored) {
                    // never let the guard take the app down by itself
                }
                handler.postDelayed(this, CHECK_MS);
            }
        }, CHECK_MS);
    }

    /** Called from the push receiver: the app was woken, and gets a full window to do its work. */
    public static void onPush() {
        long now = SystemClock.elapsedRealtime();
        sPushAt = now;
        sLastActive = now;
    }

    private static boolean tick() {
        long now = SystemClock.elapsedRealtime();
        if (isActive() || now - sUploadAt < UPLOAD_GRACE_MS) {
            sLastActive = now;
            return false;
        }
        long limit = notificationsEnabled() ? IDLE_MS : IDLE_NOTIFICATIONS_OFF_MS;
        if (now - sLastActive < limit) return false;
        freeze();
        return true;
    }

    private static void freeze() {
        Application app = sApp;
        try {
            Log.i(TAG, "idle: stopping the app's processes");
            JobScheduler jobs = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (jobs != null) jobs.cancelAll();
            ActivityManager manager = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> list = manager == null ? null : manager.getRunningAppProcesses();
            if (list != null) {
                for (ActivityManager.RunningAppProcessInfo info : list) {
                    if (info.pid != Process.myPid()) Process.killProcess(info.pid);
                }
            }
        } catch (Throwable ignored) {
            // still stop this process
        }
        Process.killProcess(Process.myPid());
    }

    private static boolean notificationsEnabled() {
        try {
            NotificationManager manager = (NotificationManager) sApp.getSystemService(Context.NOTIFICATION_SERVICE);
            return manager == null || manager.areNotificationsEnabled();
        } catch (Throwable t) {
            return true;
        }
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

    // --- No background fetching ------------------------------------------------------------------

    /** Called from the network layer for each request: whether it is cancelled because nothing is on screen. */
    static boolean blocksRequest(String path) {
        if (sApp == null || path == null) return false;
        // Uploads (a photo or video being sent, and the request that sends it) are never held
        // back or cut off: they keep the app alive while they run.
        if (isUpload(path)) {
            sUploadAt = SystemClock.elapsedRealtime();
            return false;
        }
        if (isActive()) return false;
        // No notifications, no reason to reach the internet in the background at all.
        if (!notificationsEnabled()) return true;
        // The registration of the push token, and sending a text, are not fetching.
        if (path.contains("/push/") || path.contains("/direct_v2/threads/broadcast/text/")) return false;
        boolean afterPush = SystemClock.elapsedRealtime() - sPushAt < PUSH_WINDOW_MS;
        return !(afterPush && path.contains("/direct_v2/"));
    }

    private static boolean isUpload(String path) {
        return path.contains("/rupload") || path.contains("/upload_") || path.contains("/direct_v2/threads/broadcast/");
    }

    // --- Direct messages only ----------------------------------------------------------------------

    /** Channels of Direct messages, by what their id says; others are likes, follows, posts, stories, reels. */
    private static boolean isDirectChannel(String channel) {
        if (channel == null) return true; // before channels (or unknown): not guessed at
        String c = channel.toLowerCase(Locale.ROOT);
        return c.contains("direct") || c.contains("message") || c.contains("chat")
                || c.contains("thread") || c.contains("inbox") || c.contains("dm");
    }

    private static boolean allow(Notification notification) {
        if (notification == null || Build.VERSION.SDK_INT < 26) return true;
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
