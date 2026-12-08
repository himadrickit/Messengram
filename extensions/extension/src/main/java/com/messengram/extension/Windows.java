package com.messengram.extension;

import android.view.View;
import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.os.Bundle;
import android.view.Window;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Every window the app opens (activities, dialogs, sheets, popups, the story
 * viewer's modal activity), handed to whoever registered as it is recorded by the
 * window manager. WindowManagerGlobal's list of root views is swapped once for one
 * that reports each newcomer; windows already open are reported on registration.
 */
public final class Windows {

    interface Listener {
        void onWindow(View root);
    }

    private static final List<Listener> LISTENERS = new ArrayList<>();
    private static RootViews roots;
    private static boolean started;
    private static final WeakHashMap<View, Boolean> SEEN = new WeakHashMap<>();
    private static final WeakHashMap<View, WeakReference<Dialog>> DIALOGS = new WeakHashMap<>();

    private Windows() {}

    /** Register before onboarding, not only when the tab bar is constructed. */
    public static synchronized void start(Application app) {
        if (app == null || started) return;
        started = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle state) { watchActivity(a); }
            @Override public void onActivityStarted(Activity a) { watchActivity(a); }
            @Override public void onActivityResumed(Activity a) { watchActivity(a); }
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle state) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
    }

    private static void watchActivity(Activity a) {
        try {
            Window window = a.getWindow();
            if (window != null) report(window.getDecorView());
        } catch (Throwable ignored) { }
    }

    /** Hooked only at calls to the Android Dialog.show() method. */
    public static void showDialog(Dialog dialog) {
        dialog.show(); // keep Instagram's original behavior and exceptions
        try {
            Window window = dialog.getWindow();
            if (window == null) return;
            View root = window.getDecorView();
            synchronized (Windows.class) { DIALOGS.put(root, new WeakReference<>(dialog)); }
            report(root);
        } catch (Throwable ignored) {
            // Dialog.show already succeeded; observation must never alter that result.
        }
    }

    /**
     * Run a potentially expensive visible-tree scan at most once per interval.
     * A pending scan is never cancelled by more layout events, so it still runs
     * during continuous scrolling and after scrolling stops.
     */
    static void observeLayoutsCoalesced(View root, long delayMs, Runnable scan) {
        final class Coalesced implements android.view.ViewTreeObserver.OnGlobalLayoutListener, Runnable {
            boolean pending;
            @Override public void onGlobalLayout() {
                if (pending) return;
                pending = true;
                if (!root.postDelayed(this, delayMs)) pending = false;
            }
            @Override public void run() {
                pending = false;
                if (!root.isAttachedToWindow()) return;
                try { scan.run(); } catch (Throwable ignored) { }
            }
        }
        root.getViewTreeObserver().addOnGlobalLayoutListener(new Coalesced());
    }

    static boolean dismissDialog(View root) {
        WeakReference<Dialog> ref;
        synchronized (Windows.class) { ref = DIALOGS.get(root); }
        Dialog dialog = ref == null ? null : ref.get();
        if (dialog == null || !dialog.isShowing()) return false;
        dialog.dismiss();
        return true;
    }

    static synchronized void add(Listener listener) {
        if (listener == null) return;
        LISTENERS.add(listener);
        // Hidden window-manager internals are best-effort only. Activity lifecycle
        // and the public Dialog.show hook keep working when Android blocks them.
        if (roots == null) {
            try { roots = install(); } catch (Throwable ignored) { }
        }
        for (View view : new ArrayList<>(SEEN.keySet())) {
            if (view != null) {
                try { listener.onWindow(view); } catch (Throwable ignored) { }
            }
        }
        if (roots != null) {
            for (View view : new ArrayList<>(roots)) report(view);
        }
    }

    @SuppressWarnings("unchecked")
    private static RootViews install() throws Exception {
        Class<?> global = Class.forName("android.view.WindowManagerGlobal");
        Object instance = global.getMethod("getInstance").invoke(null);
        Field views = global.getDeclaredField("mViews");
        views.setAccessible(true);
        Field lock = global.getDeclaredField("mLock");
        lock.setAccessible(true);
        synchronized (lock.get(instance)) {
            Object current = views.get(instance);
            if (current instanceof RootViews) return (RootViews) current;
            RootViews replacement = new RootViews((Collection<View>) current);
            views.set(instance, replacement);
            return replacement;
        }
    }

    private static void report(View view) {
        if (view == null) return;
        Listener[] listeners;
        synchronized (Windows.class) {
            if (SEEN.put(view, Boolean.TRUE) != null) return;
            listeners = LISTENERS.toArray(new Listener[0]);
        }
        // Focus can arrive after the first layout (especially for dialogs).
        try {
            view.getViewTreeObserver().addOnWindowFocusChangeListener(hasFocus -> {
                if (hasFocus) view.requestLayout();
            });
        } catch (Throwable ignored) { }
        for (Listener listener : listeners) {
            try {
                listener.onWindow(view);
            } catch (Throwable ignored) {
                // one feature failing must not stop a window from opening
            }
        }
    }

    private static final class RootViews extends ArrayList<View> {
        RootViews(Collection<View> existing) {
            super(existing);
        }

        @Override
        public boolean add(View view) {
            report(view);
            return super.add(view);
        }
    }
}
