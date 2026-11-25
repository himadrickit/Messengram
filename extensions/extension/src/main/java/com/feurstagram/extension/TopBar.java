package com.feurstagram.extension;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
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
 *   <li><b>Profile button</b>, first in the header's start buttons: a round copy of
 *       the Profile tab's avatar. A tap opens your profile (it presses that tab); a
 *       long-press opens the Feurstagram settings, the way the Home tab's did.</li>
 *   <li><b>Account switcher</b>: Instagram's own title with its dropdown, which sits
 *       in the middle of the header, is moved to the left, right after the profile
 *       button. It is moved, not rebuilt, so it still opens the account list.</li>
 *   <li><b>Search</b>, first of the header's end buttons: presses the Search tab.</li>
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
 * entries simply do not appear; the bar stays gone and the Profile page keeps the
 * Feurstagram settings button.
 */
public final class TopBar {

    private TopBar() {}

    /** How long a page opened from the header is allowed to stay unconditionally. */
    private static final long REQUEST_GRACE_MS = 1500L;

    private static String sRequested;
    private static long sRequestedAt;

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

                hideBar(window, context);

                View header = byId(window, context, "direct_inbox_action_bar");
                if (header == null) return; // the Messages header is not built yet
                ViewGroup start = group(header, context, "action_bar_start_action_buttons");
                ViewGroup end = group(header, context, "action_bar_end_action_buttons");
                if (start == null || end == null) return;

                AvatarButton avatar = own(start, AvatarButton.class);
                if (avatar == null) avatar = addAvatar(start);
                if (avatar != null) avatar.sync(byId(window, context, "profile_tab"));

                if (own(end, SearchButton.class) == null) addSearch(end);

                if (avatar != null) placeTitle(header, start, end, avatar);
            } catch (Throwable ignored) {
                // A header that stays as Instagram drew it is fine; taking Instagram down is not.
            }
        }
    }

    // --- The bar -------------------------------------------------------------------

    /** The bottom bar and the side rail, and the divider drawn beside them. */
    private static void hideBar(View window, Context context) {
        for (String name : new String[] {"tab_bar", "ls_nav_bar"}) {
            View bar = byId(window, context, name);
            if (bar == null) continue;
            hideDivider(bar, window);
            if (bar.getVisibility() != View.GONE) bar.setVisibility(View.GONE);
        }
    }

    /**
     * A thin, childless, nearly full-width sibling of the bar is the line drawn above
     * it. Judged while the bar still has its place: once it is gone the sizes differ.
     */
    private static void hideDivider(View bar, View window) {
        if (!(bar.getParent() instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) bar.getParent();
        int thin = Settings.dp(bar.getContext(), 2);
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

    // --- The profile button ----------------------------------------------------------

    private static AvatarButton addAvatar(ViewGroup start) {
        Context context = start.getContext();
        int slot = Settings.dp(context, 44);
        AvatarButton button = new AvatarButton(context, Settings.dp(context, 6));
        button.setOnClickListener(v -> openTab(v, "profile_tab"));
        button.setOnLongClickListener(v -> {
            Context activity = Settings.getActivityContext(v);
            if (activity == null) return false;
            Settings.show(activity);
            return true;
        });
        start.addView(button, 0, new ViewGroup.LayoutParams(slot, slot));
        // The title is moved to sit under this, over whatever it covers: keep taps on the button.
        if (start.getTranslationZ() == 0f) start.setTranslationZ(Settings.dp(context, 2));
        return button;
    }

    private static void openTab(View from, String name) {
        View tab = byId(from.getRootView(), from.getContext(), name);
        if (tab == null) return;
        request(name);
        tab.performClick();
    }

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
                ProfileSettingsButton.iconColor(neighbour), ProfileSettingsButton.iconSize(neighbour));
        button.setOnClickListener(v -> openTab(v, "search_tab"));
        end.addView(button, 0, new ViewGroup.LayoutParams(neighbour.getWidth(), neighbour.getHeight()));
        Quoicouview.fitHeaderSides(context, end);
    }

    // --- The account switcher -----------------------------------------------------------

    /**
     * Moves the header's title, with the dropdown that goes with it, to the left,
     * right after the profile button. The whole child of the header that holds the
     * title is shifted, by what separates the title's left edge from where it
     * should start, so the title and its dropdown arrow keep their relative places
     * whatever the header does inside. The shift is re-measured on every pass, so
     * a longer name, or a rebuilt header, is corrected on the next one.
     */
    private static void placeTitle(View header, ViewGroup start, ViewGroup end, View avatar) {
        if (header.getLayoutDirection() != View.LAYOUT_DIRECTION_LTR) return;
        if (avatar.getWidth() == 0) return; // not laid out yet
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
        avatar.getLocationInWindow(a);
        title.getLocationInWindow(t);
        int target = a[0] + avatar.getWidth() + Settings.dp(context, 2);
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

    private static ImageView firstImage(View view) {
        if (view instanceof ImageView && ((ImageView) view).getDrawable() != null) return (ImageView) view;
        if (!(view instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            ImageView found = firstImage(group.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    // --- The views ------------------------------------------------------------------------

    /**
     * A round copy of the Profile tab's avatar. The tab is not touched: its drawable is
     * copied, and copied again whenever Instagram swaps it (an account switch, a new
     * photo). Until there is one, a plain grey disc holds the place.
     */
    static final class AvatarButton extends ImageView {
        private final int inset;
        private WeakReference<Drawable> source = new WeakReference<>(null);

        AvatarButton(Context context, int inset) {
            super(context);
            this.inset = inset;
            setScaleType(ScaleType.CENTER_CROP);
            setPadding(inset, inset, inset, inset);
            setClickable(true);
            setFocusable(true);
            setContentDescription("Profile");
            setBackground(new RippleDrawable(ColorStateList.valueOf(0x33808080), null, null));
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setOval(AvatarButton.this.inset, AvatarButton.this.inset,
                            view.getWidth() - AvatarButton.this.inset,
                            view.getHeight() - AvatarButton.this.inset);
                }
            });
            setClipToOutline(true);
            setImageDrawable(new Disc());
        }

        void sync(View profileTab) {
            if (profileTab == null) return;
            ImageView image = firstImage(profileTab);
            Drawable current = image == null ? null : image.getDrawable();
            if (current == null || current == source.get()) return;
            Drawable copy = copyOf(current);
            if (copy == null) return;
            source = new WeakReference<>(current);
            setImageDrawable(copy);
        }

        private Drawable copyOf(Drawable drawable) {
            try {
                if (drawable instanceof BitmapDrawable && ((BitmapDrawable) drawable).getBitmap() != null) {
                    return new BitmapDrawable(getResources(), ((BitmapDrawable) drawable).getBitmap());
                }
                Drawable.ConstantState state = drawable.getConstantState();
                return state == null ? null : state.newDrawable(getResources()).mutate();
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    /** The placeholder avatar. */
    private static final class Disc extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Disc() {
            paint.setColor(0x66808080);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), Math.min(b.width(), b.height()) / 2f, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** A magnifying glass in the header's own colour, on Instagram's 24-unit grid with a 2-unit stroke. */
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
