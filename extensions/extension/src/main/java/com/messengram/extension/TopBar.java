package com.messengram.extension;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * What takes the place of the bottom bar when it is removed ({@link Config#isNavbarHidden}).
 *
 * <h2>The bar</h2>
 * The bar (or the side rail on large screens) is taken off the screen, tab views
 * and all, but it stays in Instagram's view tree: the tabs are how the app changes
 * page, and landing on Messages, the entries below and the swipe skipper all
 * "press" or read them. A thin divider drawn next to the bar goes with it.
 *
 * <h2>The Messages header</h2>
 * <ul>
 *   <li><b>Account switcher</b>: Instagram's own title with its dropdown, which sits
 *       in the middle of the header, is moved to the left. It is moved, not rebuilt,
 *       so it still opens the account list.</li>
 *   <li><b>Search</b>, first of the header's end buttons: presses the Search tab.</li>
 *   <li><b>Settings</b>, last of the header's end buttons: invokes Instagram's
 *       native settings action with the active Messages session, without switching tabs.</li>
 * </ul>
 *
 * <h2>Why the pages are "requested"</h2>
 * {@link HiddenTabSwipeSkipper} sends a swipe away from any page whose tab is not
 * shown, and with no bar every tab but Messages counts as hidden. A page opened
 * from this header is registered with {@link #request} so that it is allowed to
 * stay, until the user is back on a shown tab for good.
 *
 * <h2>Robustness</h2>
 * One layout listener re-checks everything on each pass and puts back what
 * Instagram rebuilt. Views are found by resource name and nothing is stored in
 * Instagram's view tags. When the header changes shape in a later release, the
 * entries simply do not appear; the bar stays gone either way.
 */
public final class TopBar {

    private TopBar() {}

    /** How long a page opened from the header is allowed to stay unconditionally. */
    private static final long REQUEST_GRACE_MS = 1500L;

    private static String sRequested;
    private static long sRequestedAt;

    /** The window the Keeper last saw, for the Back hook, which has no view of its own. */
    private static WeakReference<View> sWindow = new WeakReference<>(null);

    /** Install on the tab-bar root; inert unless the navigation bar is hidden. */
    static void install(ViewGroup root) {
        if (root == null || !Config.isNavbarHidden()) return;
        root.getViewTreeObserver().addOnGlobalLayoutListener(new Keeper(root));
    }

    // --- Pages opened from the header ------------------------------------------

    /** The tab {@code name} ("profile_tab", "search_tab") is about to be opened from the header. */
    static void request(String name) {
        sRequested = name;
        sRequestedAt = SystemClock.uptimeMillis();
    }

    /** Whether the page behind this tab was opened from the header and may stay. */
    static boolean isRequested(String name) {
        return name != null && name.equals(sRequested);
    }

    /**
     * Called by the swipe skipper whenever it sees a tab that is really shown (Messages)
     * selected. The page opened from the header is let go of only once that has held
     * past the grace period, or the page would be sent back before it had even arrived.
     */
    static void onShownTabSelected() {
        if (sRequested != null && SystemClock.uptimeMillis() - sRequestedAt > REQUEST_GRACE_MS) {
            sRequested = null;
        }
    }

    // --- The layout pass ---------------------------------------------------------

    private static final class Keeper implements ViewTreeObserver.OnGlobalLayoutListener {
        private final WeakReference<ViewGroup> root;

        Keeper(ViewGroup root) {
            this.root = new WeakReference<>(root);
        }

        @Override
        public void onGlobalLayout() {
            try {
                ViewGroup scope = root.get();
                if (scope == null || !scope.isAttachedToWindow()) return;
                Context context = scope.getContext();
                View window = scope.getRootView();
                if (window == null) return;

                sWindow = new WeakReference<>(window);
                hideBar(window, context);
                lockPager(window, context);
                keepHomeAway(window, context);

                View header = byId(window, context, "direct_inbox_action_bar");
                if (header == null) return; // the Messages header is not built yet
                ViewGroup start = group(header, context, "action_bar_start_action_buttons");
                ViewGroup end = group(header, context, "action_bar_end_action_buttons");
                if (end == null) return;

                if (own(end, SearchButton.class) == null) addSearch(end);
                if (own(end, SettingsButton.class) == null) addSettings(end);
                placeTitle(header, start, end);
                armDirectSearchBar(window, context);

            } catch (Throwable ignored) {
                // A header that stays as Instagram drew it is fine; taking Instagram down is not.
            }
        }
    }

    // --- Swiping ---------------------------------------------------------------------------

    /**
     * No sideways swipe between pages: the pager stops taking touch input. Pages are still
     * changed by pressing their tab ({@code setCurrentItem}), which is all the header's
     * Search button and the landing on Messages do. A pager whose method is not found
     * (obfuscated differently) is left alone: the swipe skipper still sends it back.
     */
    private static WeakReference<View> sLocked = new WeakReference<>(null);

    private static void lockPager(View window, Context context) {
        View pager = byId(window, context, "swipeable_tab_view_pager");
        if (pager == null || sLocked.get() == pager) return;
        try {
            // The patch makes every later call say "off" for this pager too; this is the first one.
            pager.getClass().getMethod("setUserInputEnabled", boolean.class).invoke(pager, false);
            sLocked = new WeakReference<>(pager);
        } catch (Throwable ignored) {
            // not a ViewPager2 with its public method: nothing to lock
        }
    }

    /** Called from ViewPager2.setUserInputEnabled: the page pager never takes touch input. */
    public static boolean userInput(View pager, boolean enabled) {
        return enabled && !isPagePager(pager);
    }

    /** Called from ViewPager2.setCurrentItem(item, smooth): the page pager never slides. */
    public static boolean smoothScroll(View pager, boolean smooth) {
        return smooth && !isPagePager(pager);
    }

    private static boolean isPagePager(View pager) {
        try {
            if (pager == null || !Config.isNavbarHidden()) return false;
            int id = Hiders.resolveId(pager.getContext(), "swipeable_tab_view_pager");
            return id != 0 && pager.getId() == id;
        } catch (Throwable t) {
            return false;
        }
    }

    // --- Staying off Home --------------------------------------------------------------------

    /**
     * Home is never to be on screen. Whenever it is the selected page (the app opens on it, or
     * Back walked onto it) Messages is pressed, and the pager is kept out of sight for the
     * moment that takes. Home still exists inside the app, with its feed and tray blocked.
     */
    private static void keepHomeAway(View window, Context context) {
        View home = byId(window, context, "feed_tab");
        View direct = byId(window, context, "direct_tab");
        View pager = byId(window, context, "swipeable_tab_view_pager");
        if (home == null || direct == null) return;
        boolean onHome = home.isSelected() && !direct.isSelected();
        if (pager != null) {
            int wanted = onHome ? View.INVISIBLE : View.VISIBLE;
            if (pager.getVisibility() != wanted) pager.setVisibility(wanted);
        }
        if (onHome) direct.performClick();
    }

    // --- Back ---------------------------------------------------------------------------------

    /**
     * Called by the Back handler once the tab has nothing left to pop of its own (so a
     * profile or a post opened in it has already gone). With no navigation bar a tab other
     * than Messages is only ever entered from Messages, so Back leaves it for Messages
     * instead of walking the history. On Messages it does nothing.
     */
    public static boolean redirectBack() {
        try {
            if (!Config.isNavbarHidden()) return false;
            View window = sWindow.get();
            if (window == null || !window.isAttachedToWindow()) return false;
            return goToMessages(window, window.getContext());
        } catch (Throwable t) {
            return false;
        }
    }

    /** Presses Messages when another tab is the selected one. */
    private static boolean goToMessages(View window, Context context) {
        View direct = byId(window, context, "direct_tab");
        if (direct == null || direct.isSelected()) return false;
        boolean elsewhere = false;
        for (String name : new String[] {"search_tab", "profile_tab", "feed_tab", "clips_tab"}) {
            View tab = byId(window, context, name);
            if (tab != null && tab.isSelected()) elsewhere = true;
        }
        if (!elsewhere) return false;
        direct.performClick();
        return true;
    }

    // --- The bar -------------------------------------------------------------------

    /** The bottom bar and the side rail, and the divider drawn beside them. */
    private static void hideBar(View window, Context context) {
        // This build reserves tabBarHeight on the main content container even
        // after tab_bar is GONE. Clear only that named container's bottom margin;
        // Android's system-navigation inset and other views' padding are untouched.
        View content = byId(window, context, "layout_container_main");
        if (content != null && content.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) content.getLayoutParams();
            if (params.bottomMargin != 0) {
                params.bottomMargin = 0;
                content.setLayoutParams(params);
            }
        }
        View shadow = byId(window, context, "tab_bar_shadow");
        if (shadow != null && shadow.getVisibility() != View.GONE) shadow.setVisibility(View.GONE);
        for (String name : new String[] {"tab_bar", "ls_nav_bar"}) {
            View bar = byId(window, context, name);
            if (bar == null) continue;
            hideDivider(bar, window);
            if (bar.getVisibility() != View.GONE) bar.setVisibility(View.GONE);
            ViewGroup.LayoutParams params = bar.getLayoutParams();
            if (params != null && params.height != 0) {
                params.height = 0; // no height either, whatever the visibility does
                bar.setLayoutParams(params);
            }
            collapseHolder(bar, window);
        }
    }

    /** The bar's own container, when nothing else in it is left to show: no empty strip. */
    private static void collapseHolder(View bar, View window) {
        if (!(bar.getParent() instanceof ViewGroup)) return;
        ViewGroup holder = (ViewGroup) bar.getParent();
        if (holder == window || holder.getParent() == null || holder.getVisibility() == View.GONE) return;
        if (holder.getId() == android.R.id.content) return;
        for (int i = 0; i < holder.getChildCount(); i++) {
            if (holder.getChildAt(i).getVisibility() != View.GONE) return;
        }
        holder.setVisibility(View.GONE);
    }

    /**
     * A thin, childless, nearly full-width sibling of the bar is the line drawn above
     * it. Judged while the bar still has its place: once it is gone the sizes differ.
     */
    private static void hideDivider(View bar, View window) {
        if (!(bar.getParent() instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) bar.getParent();
        int thin = Entry.dp(bar.getContext(), 2);
        for (int i = 0; i < parent.getChildCount(); i++) {
            View sibling = parent.getChildAt(i);
            if (sibling == bar || sibling instanceof ViewGroup) continue;
            if (sibling.getVisibility() != View.VISIBLE) continue;
            if (sibling.getHeight() > 0 && sibling.getHeight() <= thin
                    && sibling.getWidth() >= window.getWidth() * 0.8f) {
                sibling.setVisibility(View.GONE);
            }
        }
    }

    // --- Opening the Search page ------------------------------------------------------

    private static void openTab(View from, String name) {
        if ("search_tab".equals(name) && NativeSettings.openSearch()) return;
        View tab = byId(from.getRootView(), from.getContext(), name);
        if (tab == null) return;
        request(name);
        tab.performClick();
        if ("search_tab".equals(name)) openSearchBox(from);
    }

    /**
     * The Search tab opens on the Explore page; what is wanted is the search itself.
     * Once the page is up, its search box is pressed, which opens the full search
     * screen (people, recent searches) over the explore grid.
     */
    private static void openSearchBox(View from) {
        final View window = from.getRootView();
        final Context context = from.getContext();
        final long deadline = SystemClock.uptimeMillis() + 2500L;
        window.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    for (String name : new String[] {"action_bar_search_edit_text", "bottom_bar_search_edit_text"}) {
                        View box = byId(window, context, name);
                        if (box != null && box.isShown() && box.getWidth() > 0) {
                            box.performClick();
                            box.requestFocus();
                            return;
                        }
                    }
                    if (SystemClock.uptimeMillis() < deadline) window.postDelayed(this, 120L);
                } catch (Throwable ignored) {
                    // the Explore page stays as it is
                }
            }
        }, 200L);
    }

    /** A long press on the Messages search bar opens the Search page, the one the header's button opens. */
    private static void armDirectSearchBar(View window, Context context) {
        View bar = byId(window, context, "direct_search_bar_container");
        if (bar == null || sArmedBar.get() == bar) return;
        sArmedBar = new WeakReference<>(bar);
        bar.setOnLongClickListener(v -> {
            openTab(v, "search_tab");
            return true;
        });
    }

    private static WeakReference<View> sArmedBar = new WeakReference<>(null);

    // --- The search button -----------------------------------------------------------

    /** Search goes first among the end buttons, at the size and colour of its neighbour. */
    private static void addSearch(ViewGroup end) {
        View neighbour = null;
        for (int i = 0; i < end.getChildCount(); i++) {
            View child = end.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE && child.getWidth() > 0 && child.getHeight() > 0) {
                neighbour = child;
                break;
            }
        }
        if (neighbour == null) return; // not laid out yet: the next pass
        Context context = end.getContext();
        SearchButton button = new SearchButton(context,
                iconColor(neighbour), iconSize(neighbour));
        button.setOnClickListener(v -> openTab(v, "search_tab"));
        end.addView(button, 0, new ViewGroup.LayoutParams(neighbour.getWidth(), neighbour.getHeight()));
        fitHeaderSides(context, end);
    }

    // --- The account switcher -----------------------------------------------------------

    /**
     * Moves the header's title, with the dropdown that goes with it, to the left. The
     * whole child of the header that holds the title is shifted, by what separates the
     * title's left edge from where it should start, so the title and its dropdown arrow
     * keep their relative places whatever the header does inside. The shift is
     * re-measured on every pass, so a longer name, or a rebuilt header, is corrected on
     * the next one.
     */
    private static void placeTitle(View header, ViewGroup start, ViewGroup end) {
        if (header.getLayoutDirection() != View.LAYOUT_DIRECTION_LTR) return;
        if (header.getWidth() == 0) return; // not laid out yet
        Context context = header.getContext();

        View title = titleOf(header, context, start, end);
        if (title == null) return;
        View block = title;
        while (block.getParent() != header) {
            ViewParent parent = block.getParent();
            if (!(parent instanceof View)) return;
            block = (View) parent;
        }
        if (block == start || block == end) return;

        int[] a = new int[2];
        int[] t = new int[2];
        header.getLocationInWindow(a);
        int target = a[0] + Entry.dp(context, 16);

        // Reserve the left half for the account switcher, independently of the
        // number of buttons on the right. If those buttons themselves extend into
        // that half, leave a small gap instead of overlapping their touch targets.
        int rightEdge = a[0] + header.getWidth() / 2;
        if (end != null && end.isShown() && end.getWidth() > 0) {
            int[] endLocation = new int[2];
            end.getLocationInWindow(endLocation);
            rightEdge = Math.min(rightEdge, endLocation[0] - Entry.dp(context, 8));
        }
        int targetWidth = Math.max(0, rightEdge - target);
        if (targetWidth > 0) {
            ViewGroup.LayoutParams blockParams = block.getLayoutParams();
            if (blockParams != null && blockParams.width != targetWidth) {
                blockParams.width = targetWidth;
                block.setLayoutParams(blockParams);
            }
            if (title instanceof TextView && title != block) {
                // Leave room for the native dropdown indicator beside the name.
                int nameWidth = Math.max(0, targetWidth - Entry.dp(context, 24));
                TextView name = (TextView) title;
                if (name.getMaxWidth() != nameWidth) name.setMaxWidth(nameWidth);
            }
        }
        title.getLocationInWindow(t);
        int shift = target - t[0];
        if (Math.abs(shift) > 1) block.setTranslationX(block.getTranslationX() + shift);
    }

    /** The text of the header's title: by Instagram's ids, else the first text outside the button groups. */
    private static View titleOf(View header, Context context, ViewGroup start, ViewGroup end) {
        for (String name : new String[] {"action_bar_textview_title", "action_bar_title", "action_bar_large_title"}) {
            View view = byId(header, context, name);
            View text = view == null ? null : firstText(view);
            if (text != null && text.getWidth() > 0 && text.isShown()) return text;
        }
        return header instanceof ViewGroup ? firstText((ViewGroup) header, start, end) : null;
    }

    private static View firstText(View view) {
        if (view instanceof TextView) return nonEmpty((TextView) view) ? view : null;
        if (!(view instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = firstText(group.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    private static View firstText(ViewGroup group, View skipA, View skipB) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == skipA || child == skipB || child.getVisibility() != View.VISIBLE) continue;
            View found = firstText(child);
            if (found != null && found.getWidth() > 0) return found;
        }
        return null;
    }

    private static boolean nonEmpty(TextView view) {
        CharSequence text = view.getText();
        return text != null && text.toString().trim().length() > 0;
    }

    // --- Sizing the header's button groups -----------------------------------------------------

    private static int iconColor(View menu) {
        if (menu instanceof android.widget.ImageView) {
            ColorStateList tint = ((android.widget.ImageView) menu).getImageTintList();
            if (tint != null) return tint.getDefaultColor();
        }
        int night = menu.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return night == android.content.res.Configuration.UI_MODE_NIGHT_NO ? 0xFF000000 : 0xFFFFFFFF;
    }

    private static int iconSize(View menu) {
        int fallback = Entry.dp(menu.getContext(), 24);
        android.graphics.drawable.Drawable glyph =
                menu instanceof android.widget.ImageView ? ((android.widget.ImageView) menu).getDrawable() : null;
        if (glyph == null || glyph.getIntrinsicHeight() <= 0) return fallback;
        int inner = menu.getHeight() - menu.getPaddingTop() - menu.getPaddingBottom();
        return inner > 0 ? Math.min(glyph.getIntrinsicHeight(), inner) : glyph.getIntrinsicHeight();
    }

    /** Widen only the right-side group; mirroring it on the left shrinks the title. */
    private static void fitHeaderSides(Context context, ViewGroup buttons) {
        ViewGroup.LayoutParams endParams = buttons.getLayoutParams();
        if (endParams == null || endParams.width < 0) return;
        buttons.measure(0, 0);
        int width = buttons.getMeasuredWidth();
        if (width > 0 && endParams.width != width) {
            endParams.width = width;
            buttons.setLayoutParams(endParams);
        }
    }

    // --- Finding views -------------------------------------------------------------------

    private static View byId(View scope, Context context, String name) {
        int id = Hiders.resolveId(context, name);
        return id == 0 || scope == null ? null : scope.findViewById(id);
    }

    private static ViewGroup group(View scope, Context context, String name) {
        View view = byId(scope, context, name);
        return view instanceof ViewGroup ? (ViewGroup) view : null;
    }

    private static <T extends View> T own(ViewGroup parent, Class<T> type) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (type.isInstance(child)) return type.cast(child);
        }
        return null;
    }

    // --- The settings button ----------------------------------------------------------

    /** Settings, last among the end buttons, at the size and colour of its neighbour. */
    private static void addSettings(ViewGroup end) {
        View neighbour = null;
        for (int i = end.getChildCount() - 1; i >= 0; i--) {
            View child = end.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE && child.getWidth() > 0 && child.getHeight() > 0) {
                neighbour = child;
                break;
            }
        }
        if (neighbour == null) return; // not laid out yet: the next pass
        Context context = end.getContext();
        SettingsButton button = new SettingsButton(context, iconColor(neighbour), iconSize(neighbour));
        button.setOnClickListener(NativeSettings::open);
        button.setOnLongClickListener(v -> {
            AppLockSettings.show(v);
            return true;
        });
        // The 3-arg addView(view, index, params) overload, matching addSearch: proven to work
        // through this same patch pipeline already, rather than reaching for a different one.
        end.addView(button, end.getChildCount(), new ViewGroup.LayoutParams(neighbour.getWidth(), neighbour.getHeight()));
        fitHeaderSides(context, end);
    }

    // --- The views ------------------------------------------------------------------------

    /** Three bars (a “hamburger”), on the same 24-unit grid and stroke weight as the search icon. */
    static final class SettingsButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int iconSize;

        SettingsButton(Context context, int color, int iconSize) {
            super(context);
            this.iconSize = iconSize;
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            setClickable(true);
            setFocusable(true);
            setContentDescription("Settings");
            setBackground(new RippleDrawable(ColorStateList.valueOf(0x33808080), null, null));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float unit = iconSize / 24f;
            float left = (getWidth() - iconSize) / 2f;
            float top = (getHeight() - iconSize) / 2f;
            paint.setStrokeWidth(2f * unit);
            // The profile hamburger uses three wide, evenly spaced strokes.
            for (float y : new float[] {5f, 12f, 19f}) {
                canvas.drawLine(left + 2f * unit, top + y * unit, left + 22f * unit, top + y * unit, paint);
            }
        }
    }

    /** A magnifying glass    /** A magnifying glass in the header's own colour, on Instagram's 24-unit grid with a 2-unit stroke. */
    static final class SearchButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int iconSize;

        SearchButton(Context context, int color, int iconSize) {
            super(context);
            this.iconSize = iconSize;
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            setClickable(true);
            setFocusable(true);
            setContentDescription("Search");
            setBackground(new RippleDrawable(ColorStateList.valueOf(0x33808080), null, null));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float unit = iconSize / 24f;
            float left = (getWidth() - iconSize) / 2f;
            float top = (getHeight() - iconSize) / 2f;
            paint.setStrokeWidth(2f * unit);
            canvas.drawCircle(left + 10.5f * unit, top + 10.5f * unit, 7.5f * unit, paint);
            canvas.drawLine(left + 16.2f * unit, top + 16.2f * unit,
                    left + 21.5f * unit, top + 21.5f * unit, paint);
        }
    }
}
