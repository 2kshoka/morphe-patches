package nl.johninnl.soundcloud;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.animation.PathInterpolator;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dynamically themes SoundCloud in real time across BOTH:
 * - Jetpack Compose (surfaces, backgrounds, dialogs, elevated tokens, dividers, accents, links);
 * - Classic Android Views, BottomSheetDialogs, toolbars, system bars, and resource color lookups.
 *
 * Pure Android SDK (no androidx imports).
 */
@SuppressWarnings("unused")
public final class DynamicCoverThemeManager {

    private static final String TAG = "DynamicCoverTheme";
    private static final String SETTINGS_ROW_TAG = "morphe_patch_settings_root";

    private static final String CLS_NAV_TOOLBAR = "com.soundcloud.android.ui.components.toolbars.NavigationToolbar";
    private static final String CLS_COLLAPSING_APPBAR = "com.soundcloud.android.ui.components.toolbars.CollapsingAppBar";
    private static final String CLS_SEARCH_BAR_VIEW = "com.soundcloud.android.ui.components.toolbars.SearchBarView";

    private static final int ROLE_NONE = 0;
    private static final int ROLE_FULL_GRADIENT = 1;
    private static final int ROLE_TOP_BAR = 2;
    private static final int ROLE_BOTTOM_BAR = 3;
    private static final int ROLE_CARD = 4;
    private static final int ROLE_DIVIDER = 5;

    private static final int RES_NONE = 0;
    private static final int RES_DARK_BG = 1;
    private static final int RES_DARK_SURFACE = 2;
    private static final int RES_DARK_DIALOG = 3;
    private static final int RES_DARK_ELEVATED = 4;
    private static final int RES_DARK_DIVIDER = 5;
    private static final int RES_LIGHT_SURFACE = 6;
    private static final int RES_ACCENT = 7;
    private static final int RES_ACCENT_SOFT = 8;
    private static final int RES_LINK = 9;

    private static final long LAYOUT_SCAN_DEBOUNCE_MS = 220L;
    private static final long COMPOSE_FRAME_INTERVAL_MS = 24L;
    private static final long SLIDER_SNAP_WINDOW_MS = 120L;
    private static final int MAX_TREE_DEPTH = 48;

    private static final String[] BLACKLIST_TOKENS = {
            "artwork", "waveform", "scrim", "overlay", "badge", "avatar",
            "button", "btn", "play_control", "seek", "slider", "progress",
            "icon", "qr", "tooltip", "snackbar", "toast",
            "shimmer", "indicator", "thumb"
    };

    private static final String[] ACCENT_BLACKLIST_TOKENS = {
            "artwork", "avatar", "cover", "qr", "tooltip", "snackbar"
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.CopyOnWriteArrayList<Runnable> PALETTE_LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void addPaletteListener(Runnable listener) {
        if (listener != null) PALETTE_LISTENERS.addIfAbsent(listener);
    }

    public static void removePaletteListener(Runnable listener) {
        if (listener != null) PALETTE_LISTENERS.remove(listener);
    }

    private static void notifyPaletteListeners() {
        for (Runnable r : PALETTE_LISTENERS) {
            try { r.run(); } catch (Throwable ignored) {}
        }
    }

    private static final WeakHashMap<View, Boolean> TOGGLE_BUTTONS = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> WAVEFORM_VIEWS = new WeakHashMap<>();
    private static int drwHeartActive, drwHeartActiveAlt, drwBell, drwInboxBadge, drwFollowerExcl;

    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);
    private static final WeakHashMap<Activity, ActivityThemeHolder> HOLDERS = new WeakHashMap<>();
    private static final WeakHashMap<View, DialogThemeHolder> DIALOG_HOLDERS = new WeakHashMap<>();
    private static final WeakHashMap<Object, MaterialColorsEntry> MATERIAL_COLORS = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> HOOKED_TOOLBARS = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> SEEN_SETTINGS_ROOTS = new WeakHashMap<>();
    private static final SparseArray<String> ENTRY_NAME_CACHE = new SparseArray<>();
    private static final PathInterpolator EASE_OUT_CUBIC = new PathInterpolator(0.22f, 1f, 0.36f, 1f);

    private static final Set<Integer> EXPECTED_DARK_BG_COLORS = new HashSet<>();
    private static final Set<Integer> EXPECTED_LIGHT_SURFACE_COLORS = new HashSet<>();
    private static final Set<Integer> EXPECTED_ACCENT_COLORS = new HashSet<>();

    private static int resDarkModeSurface, resDarkSurface, resDesignDarkBg, resDesignDarkSurface;
    private static int resDialogDark, resLightModeSurface, resLightSurface;
    private static int resDarkGray, resDarkOverlay, resDarkModeOverlay, resDarkModeHighlight, resDarkModeImageBorders;
    private static int resGrey800, resGrey900, resGrey950, resZinc800, resZinc900, resZinc950;
    private static int resSpecialAction, resSoundCloudOrange, resOrange, resProgressBelow;
    private static int resDarkModeLink, resLightModeLink, resDarkLinkBlue;

    private static int primaryDarkBgArgb = 0xFF121212;
    private static int primaryDarkDialogArgb = 0xFF121212;
    private static int primaryLightSurfaceArgb = 0xFFFFFFFF;
    private static int primaryAccentArgb = 0xFFFF5500;
    private static int primaryLinkDarkArgb = 0xFF5CA3FF;
    private static int primaryLinkLightArgb = 0xFF0066CC;

    private static Object composeBgState, composeSurfaceState, composeDialogState, composeLightSurfaceState;
    private static Object composeTintState, composeAccentState, composeAccentSoftState, composeLinkState;
    private static boolean loggedComposeWriteError;

    private static volatile boolean enabledCached;
    private static volatile boolean bgActive;
    private static volatile boolean accentActive;
    private static volatile boolean accentLinksActive;
    private static volatile boolean activeIsDark = true;
    private static volatile int currentAccentArgb = 0xFFFF5500;
    private static volatile int currentLinkArgb = 0xFF5CA3FF;
    private static volatile int currentBgArgb = 0xFF121212;
    private static volatile int currentDialogArgb = 0xFF121212;

    private static int fromComposeBg, toComposeBg, fromComposeSurface, toComposeSurface;
    private static int fromComposeDialog, toComposeDialog, fromComposeLight, toComposeLight;
    private static int fromComposeTintRgb = 0xFF808080, toComposeTintRgb = 0xFF808080;
    private static float fromTintStrength, toTintStrength;
    private static int fromComposeAccent = 0xFFFF5500, toComposeAccent = 0xFFFF5500;
    private static int fromComposeLink = 0xFF5CA3FF, toComposeLink = 0xFF5CA3FF;
    private static float composeProgress = 1f;
    private static long lastComposeWriteMs, lastConfigChangeMs;

    private static long lastWrittenComposeBg = -1L, lastWrittenComposeSurface = -1L;
    private static long lastWrittenComposeDialog = -1L, lastWrittenComposeLight = -1L;
    private static long lastWrittenComposeTint = -1L, lastWrittenComposeAccent = -1L;
    private static long lastWrittenComposeAccentSoft = -1L, lastWrittenComposeLink = -1L;

    private static volatile WeakReference<Activity> resumedActivityRef;
    private static volatile WidgetPaletteExtractor.PaletteColors latestPalette;
    private static ValueAnimator activeAnimator;

    private DynamicCoverThemeManager() {
    }

    // ---- Patch-time configuration stubs (non-constant bodies prevent D8/R8 folding) ----

    public static boolean isEnabled() {
        return "1".equals(System.getProperty("morphe.dct.enabled", "0"));
    }

    public static String getGradientStyle() {
        return System.getProperty("morphe.dct.style", ThemeConfig.STYLE_FULL);
    }

    public static int getTransitionMs() {
        try {
            return Integer.parseInt(System.getProperty("morphe.dct.duration", "650"));
        } catch (Throwable ignored) {
            return 650;
        }
    }

    public static boolean shouldTintLightTheme() {
        return "1".equals(System.getProperty("morphe.dct.light", "1"));
    }

    public static boolean shouldWaitForPlayback() {
        return "1".equals(System.getProperty("morphe.dct.wait", "1"));
    }

    // ---- Patch-time Compose interop stubs (rebuilt in DynamicCoverThemePatch.kt) ----

    public static Object createComposeColorState(long initial) {
        return initial != 0L ? Long.valueOf(initial) : null;
    }

    public static long readComposeColorState(Object state) {
        return state instanceof Long ? (Long) state : -1L;
    }

    public static void writeComposeColorState(Object state, long value) {
        if (state == null && value == Long.MIN_VALUE) Log.d(TAG, "stub writeComposeColorState");
    }

    public static boolean isMutableState(Object obj) {
        return obj != null && obj.getClass().getName().endsWith("MutableState");
    }

    public static Object readMutableState(Object state) {
        return state != null ? state.toString() : null;
    }

    public static void writeMutableState(Object state, Object value) {
        if (state == null && value == null) Log.d(TAG, "stub writeMutableState");
    }

    public static Object boxComposeColor(long value) {
        return value != -1L ? Long.valueOf(value) : null;
    }

    public static long unboxComposeColor(Object obj) {
        return obj instanceof Long ? (Long) obj : -1L;
    }

    // ---- Helpers for MorpheSettingsMenu / ThemeSettingsPage ----

    public static int getLiveSurfaceColor(int fallback) {
        if (!enabledCached || !bgActive) return fallback;
        long liveLong = activeIsDark ? lastWrittenComposeSurface : lastWrittenComposeLight;
        if (isValidSrgbComposeColor(liveLong)) return composeColorToArgb(liveLong);
        return currentBgArgb;
    }

    public static int resolveLiveSurfaceColorNow(Context ctx, boolean dark, int fallback) {
        ThemeConfig.Snapshot cfg = ThemeConfig.get();
        if (!cfg.enabled || cfg.bgMode == ThemeConfig.BG_DEFAULT || (!dark && !cfg.tintLightTheme)) {
            return fallback;
        }
        ThemeColors tc = deriveThemeColors(ctx, resolveEffectivePalette(cfg), dark, cfg, false);
        return tc.bgEnabled ? tc.composeSurface : fallback;
    }

    static final class PreviewPalette {
        final int top, mid, bottom, card, divider, accent, link;

        PreviewPalette(int top, int mid, int bottom, int card, int divider, int accent, int link) {
            this.top = top;
            this.mid = mid;
            this.bottom = bottom;
            this.card = card;
            this.divider = divider;
            this.accent = accent;
            this.link = link;
        }
    }

    static PreviewPalette computePreviewPalette(
            Context ctx,
            WidgetPaletteExtractor.PaletteColors palette,
            boolean isDark,
            ThemeConfig.Snapshot cfg
    ) {
        ThemeColors tc = deriveThemeColors(ctx, palette, isDark, cfg, true);
        int div = tc.bgEnabled && cfg.tintDividers
                ? tintPreservingLuminance(isDark ? 0xFF2E2E36 : 0xFFDCDCE2, tc.tintHueRgb, tc.tintStrength * 0.85f)
                : (isDark ? 0xFF2E2E36 : 0xFFDCDCE2);
        return new PreviewPalette(tc.top, tc.mid, tc.bottom, tc.card, div, tc.accent, tc.link);
    }

    // ---- Compose Color conversion ----

    private static long argbToComposeColor(int argb) {
        return ((long) argb) << 32;
    }

    private static int composeColorToArgb(long composeColor) {
        return (int) (composeColor >>> 32);
    }

    private static boolean isValidSrgbComposeColor(long composeColor) {
        return composeColor != -1L && (composeColor & 0x3FL) == 0L;
    }

    // ---- Lifecycle & resource loading ----

    public static void init(Application app) {
        boolean enabled = isEnabled();
        enabledCached = enabled;
        if (app == null || !enabled) return;
        if (!INITIALIZED.compareAndSet(false, true)) return;

        MorphePrefs.init(app);
        ThemeConfig.applySeedDefaults(
                getGradientStyle(),
                getTransitionMs(),
                shouldTintLightTheme(),
                shouldWaitForPlayback()
        );
        loadColorTokens(app);
        CustomFontManager.reload(); // restore the saved font and scale on app start

        MorphePrefs.addListener(key -> {
            if (key == null || !key.startsWith(ThemeConfig.KEY_PREFIX)) return;
            if (ThemeConfig.K_USER_PRESETS.equals(key) || ThemeConfig.K_HIDDEN_BUILTINS.equals(key)) return;
            ThemeConfig.reload();
            CustomFontManager.reload();
            if (Looper.myLooper() == Looper.getMainLooper()) {
                onConfigChangedOnMain();
            } else {
                MAIN.post(DynamicCoverThemeManager::onConfigChangedOnMain);
            }
        });

        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle savedInstanceState) {}
            @Override public void onActivityStarted(Activity activity) {}

            @Override
            public void onActivityResumed(Activity activity) {
                if (!isEligibleActivity(activity)) return;
                activeIsDark = isDarkTheme(activity);
                resumedActivityRef = new WeakReference<>(activity);
                ActivityThemeHolder holder = getOrCreateHolder(activity);
                holder.attachObserver();
                ThemeConfig.Snapshot cfg = ThemeConfig.get();
                holder.applyImmediately(resolveEffectivePalette(cfg), cfg);
            }

            @Override
            public void onActivityPaused(Activity activity) {
                ActivityThemeHolder holder = HOLDERS.get(activity);
                if (holder != null) holder.cancelPendingScan();
                Activity cur = resumedActivityRef != null ? resumedActivityRef.get() : null;
                if (cur == activity) resumedActivityRef = null;
            }

            @Override public void onActivityStopped(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle outState) {}

            @Override
            public void onActivityDestroyed(Activity activity) {
                ActivityThemeHolder holder = HOLDERS.remove(activity);
                if (holder != null) holder.dispose();
            }
        });
    }

    private static void onConfigChangedOnMain() {
        long now = SystemClock.uptimeMillis();
        boolean instant = (now - lastConfigChangeMs) < SLIDER_SNAP_WINDOW_MS;
        lastConfigChangeMs = now;

        ThemeConfig.Snapshot cfg = ThemeConfig.get();
        Activity activity = resumedActivityRef != null ? resumedActivityRef.get() : null;
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || !isEligibleActivity(activity)) {
            ThemeColors next = deriveThemeColors(null, resolveEffectivePalette(cfg), activeIsDark, cfg, false);
            snapComposeColors(next, cfg);
            return;
        }
        ActivityThemeHolder holder = getOrCreateHolder(activity);
        holder.attachObserver();
        if (instant) {
            holder.applyImmediately(resolveEffectivePalette(cfg), cfg);
        } else {
            holder.animateTo(resolveEffectivePalette(cfg), cfg, Math.min(cfg.transitionMs, 340));
        }
    }

    public static boolean isToggleHeartState(Object s) { return s != null && System.nanoTime() == 0L; }
    public static boolean isToggleActiveState(Object s) { return s != null && System.nanoTime() == 0L; }
    public static void applyWaveformColors(View wv, int above, int below, boolean enabled) {
        if (wv == null && above == below && enabled) Log.d(TAG, "stub wf");
    }

    public static int filterAccentColor(int orig) {
        return (enabledCached && accentActive && ThemeConfig.get().accentViews) ? currentAccentArgb : orig;
    }

    public static void onToggleActionBind(View btn, Object viewState) {
        if (btn == null || viewState == null) return;
        boolean active = isToggleActiveState(viewState);
        if (isToggleHeartState(viewState)) {
            LiquidGlassTabBar.onToggleActionState(btn, active);
        }
        synchronized (TOGGLE_BUTTONS) {
            TOGGLE_BUTTONS.put(btn, active);
        }
    }

    public static void onWaveformViewCreated(View wv) {
        if (wv == null) return;
        synchronized (WAVEFORM_VIEWS) {
            WAVEFORM_VIEWS.put(wv, Boolean.TRUE);
        }
        applyAccentToWaveform(wv, currentAccentArgb, enabledCached && accentActive && ThemeConfig.get().accentViews);
    }

    private static void applyAccentToWaveform(View wv, int accent, boolean enabled) {
        if (enabled) {
            int below = WidgetPaletteExtractor.lerpArgb(accent, Color.WHITE, 0.58f);
            applyWaveformColors(wv, accent, below, true);
        } else {
            applyWaveformColors(wv, 0xFFFF5500, 0xFFFFBF99, false);
        }
    }

    private static void refreshLiveAccentWidgets(int accent, boolean enabled) {
        synchronized (WAVEFORM_VIEWS) {
            for (View wv : WAVEFORM_VIEWS.keySet()) {
                if (wv != null) applyAccentToWaveform(wv, accent, enabled);
            }
        }
        ColorStateList activeCsl = ColorStateList.valueOf(enabled ? accent : primaryAccentArgb);
        synchronized (TOGGLE_BUTTONS) {
            for (Map.Entry<View, Boolean> e : TOGGLE_BUTTONS.entrySet()) {
                View btn = e.getKey();
                if (btn == null || !Boolean.TRUE.equals(e.getValue())) continue;
                if (btn instanceof TextView) ((TextView) btn).setTextColor(enabled ? accent : primaryAccentArgb);
                try {
                    btn.getClass().getMethod("setIconTint", ColorStateList.class).invoke(btn, activeCsl);
                } catch (Throwable ignored) {}
            }
        }
    }

    public static Drawable filterAppCompatDrawable(int resId, Drawable d) {
        if (d == null || !enabledCached || !accentActive || !ThemeConfig.get().accentViews) return d;
        if (resId != 0 && (resId == drwHeartActive || resId == drwHeartActiveAlt
                || resId == drwBell || resId == drwInboxBadge || resId == drwFollowerExcl)) {
            Drawable m = d.mutate();
            m.setTint(currentAccentArgb);
            return m;
        }
        return d;
    }

    public static void onToolbarCreated(View view) {
        if (view == null || !enabledCached) return;
        if (HOOKED_TOOLBARS.containsKey(view)) return;
        HOOKED_TOOLBARS.put(view, Boolean.TRUE);
        applyToolbarImmediate(view);
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { applyToolbarImmediate(v); }
            @Override public void onViewDetachedFromWindow(View v) {}
        });
    }

    private static void applyToolbarImmediate(View view) {
        if (!enabledCached) return;
        CustomFontManager.applyToViewTree(view);
        if (!bgActive) return;
        ThemeConfig.Snapshot cfg = ThemeConfig.get();
        if (!cfg.enabled || (!activeIsDark && !cfg.tintLightTheme)) return;

        long liveLong = activeIsDark ? lastWrittenComposeSurface : lastWrittenComposeLight;
        if (!isValidSrgbComposeColor(liveLong)) return;
        int liveColor = composeColorToArgb(liveLong);

        Activity activity = resumedActivityRef != null ? resumedActivityRef.get() : null;
        ActivityThemeHolder holder = activity != null ? HOLDERS.get(activity) : null;
        if (holder != null) {
            ManagedTarget existing = holder.targets.get(view);
            if (existing != null && view.getBackground() == existing.getOwnerBackground()) return;
            Drawable origBg = view.getBackground();
            ColorDrawable cd = new ColorDrawable(liveColor);
            view.setBackground(cd);
            SolidTarget st = new SolidTarget(cd, cd, origBg, ROLE_TOP_BAR, liveColor);
            st.toColor = liveColor;
            st.progress = 1f;
            holder.targets.put(view, st);
        } else {
            view.setBackground(new ColorDrawable(liveColor));
        }
    }

    public static void onDialogShow(Dialog dialog) {
        if (dialog == null) return;
        dialog.show();
        if (!enabledCached) return;
        ThemeConfig.Snapshot cfg = ThemeConfig.get();
        if (!cfg.enabled || (!cfg.tintDialogs && !accentActive)) return;
        if (!activeIsDark && !cfg.tintLightTheme && !accentActive) return;
        try {
            Context ctx = dialog.getContext();
            if (ctx == null || !"com.soundcloud.android".equals(ctx.getPackageName())) return;
            final Window w = dialog.getWindow();
            if (w == null) return;
            final View decor = w.getDecorView();
            if (decor == null) return;
            decor.post(() -> registerAndBindDialog(decor));
        } catch (Throwable ignored) {
        }
    }

    private static void registerAndBindDialog(View decor) {
        if (!decor.isAttachedToWindow()) return;
        if (containsExtensionView(decor, 0)) return;
        ThemeConfig.Snapshot cfg = ThemeConfig.get();
        if (!cfg.enabled || (!bgActive && !accentActive)) return;
        boolean dark = isDarkTheme(decor.getContext());

        DialogThemeHolder holder = DIALOG_HOLDERS.get(decor);
        if (holder == null) {
            holder = new DialogThemeHolder(decor);
            DIALOG_HOLDERS.put(decor, holder);
            decor.addOnAttachStateChangeListener(holder);
            holder.attachObserver();
        }
        ThemeColors colors = deriveThemeColors(decor.getContext(), resolveEffectivePalette(cfg), dark, cfg, false);
        holder.scanAndSnap(colors, cfg);
    }

    private static boolean containsExtensionView(View v, int depth) {
        if (v == null || depth > 4) return false;
        if (v.getClass().getName().startsWith("nl.johninnl.soundcloud.")) return true;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int n = Math.min(vg.getChildCount(), 12);
            for (int i = 0; i < n; i++) {
                if (containsExtensionView(vg.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static void loadColorTokens(Context ctx) {
        try {
            Resources res = ctx.getResources();
            String pkg = ctx.getPackageName();

            resDarkModeSurface = res.getIdentifier("dark_mode_surface", "color", pkg);
            resDarkSurface = res.getIdentifier("dark_surface", "color", pkg);
            resDesignDarkBg = res.getIdentifier("design_dark_default_color_background", "color", pkg);
            resDesignDarkSurface = res.getIdentifier("design_dark_default_color_surface", "color", pkg);
            resDialogDark = res.getIdentifier("dialog_dark", "color", pkg);
            resLightModeSurface = res.getIdentifier("light_mode_surface", "color", pkg);
            resLightSurface = res.getIdentifier("light_surface", "color", pkg);

            resDarkGray = res.getIdentifier("dark_gray", "color", pkg);
            resDarkOverlay = res.getIdentifier("dark_overlay", "color", pkg);
            resDarkModeOverlay = res.getIdentifier("dark_mode_overlay", "color", pkg);
            resDarkModeHighlight = res.getIdentifier("dark_mode_highlight", "color", pkg);
            resDarkModeImageBorders = res.getIdentifier("dark_mode_image_borders", "color", pkg);
            resGrey800 = res.getIdentifier("extended_palette_grey_800", "color", pkg);
            resGrey900 = res.getIdentifier("extended_palette_grey_900", "color", pkg);
            resGrey950 = res.getIdentifier("extended_palette_grey_950", "color", pkg);
            resZinc800 = res.getIdentifier("extended_palette_zinc_800", "color", pkg);
            resZinc900 = res.getIdentifier("extended_palette_zinc_900", "color", pkg);
            resZinc950 = res.getIdentifier("extended_palette_zinc_950", "color", pkg);

            resSpecialAction = res.getIdentifier("shared_colors_special_action", "color", pkg);
            resSoundCloudOrange = res.getIdentifier("soundcloud_orange", "color", pkg);
            resOrange = res.getIdentifier("orange", "color", pkg);
            resProgressBelow = res.getIdentifier("progressBelow", "color", pkg);
            drwHeartActive = res.getIdentifier("ic_actions_heart_active", "drawable", pkg);
            drwHeartActiveAlt = res.getIdentifier("heart_active", "drawable", pkg);
            drwBell = res.getIdentifier("ic_bell_notification", "drawable", pkg);
            drwInboxBadge = res.getIdentifier("ic_inbox_notification_badge", "drawable", pkg);
            drwFollowerExcl = res.getIdentifier("ic_labels_follower_exclusive", "drawable", pkg);
            resDarkModeLink = res.getIdentifier("dark_mode_link", "color", pkg);
            resLightModeLink = res.getIdentifier("light_mode_link", "color", pkg);
            resDarkLinkBlue = res.getIdentifier("dark_link_blue", "color", pkg);

            int cDarkMode = recordKnownColor(ctx, resDarkModeSurface, EXPECTED_DARK_BG_COLORS);
            int cDarkSurface = recordKnownColor(ctx, resDarkSurface, EXPECTED_DARK_BG_COLORS);
            int cDesignBg = recordKnownColor(ctx, resDesignDarkBg, EXPECTED_DARK_BG_COLORS);
            int cDesignSurf = recordKnownColor(ctx, resDesignDarkSurface, EXPECTED_DARK_BG_COLORS);
            int cDialog = recordKnownColor(ctx, resDialogDark, EXPECTED_DARK_BG_COLORS);
            int cLightMode = recordKnownColor(ctx, resLightModeSurface, EXPECTED_LIGHT_SURFACE_COLORS);
            int cLightSurface = recordKnownColor(ctx, resLightSurface, EXPECTED_LIGHT_SURFACE_COLORS);

            int cSpec = recordKnownColor(ctx, resSpecialAction, EXPECTED_ACCENT_COLORS);
            int cScOrange = recordKnownColor(ctx, resSoundCloudOrange, EXPECTED_ACCENT_COLORS);
            recordKnownColor(ctx, resOrange, EXPECTED_ACCENT_COLORS);
            EXPECTED_ACCENT_COLORS.add(0xFFFF5500);

            int cDarkLink = readColorSafe(ctx, resDarkModeLink);
            int cDarkBlue = readColorSafe(ctx, resDarkLinkBlue);
            int cLightLink = readColorSafe(ctx, resLightModeLink);

            if (cDarkSurface != 0) primaryDarkBgArgb = cDarkSurface;
            else if (cDarkMode != 0) primaryDarkBgArgb = cDarkMode;
            else if (cDesignBg != 0) primaryDarkBgArgb = cDesignBg;
            else if (cDesignSurf != 0) primaryDarkBgArgb = cDesignSurf;

            primaryDarkDialogArgb = cDialog != 0 ? cDialog : primaryDarkBgArgb;
            primaryLightSurfaceArgb = cLightSurface != 0 ? cLightSurface : (cLightMode != 0 ? cLightMode : 0xFFFFFFFF);
            primaryAccentArgb = cSpec != 0 ? cSpec : (cScOrange != 0 ? cScOrange : 0xFFFF5500);
            primaryLinkDarkArgb = cDarkLink != 0 ? cDarkLink : (cDarkBlue != 0 ? cDarkBlue : 0xFF5CA3FF);
            primaryLinkLightArgb = cLightLink != 0 ? cLightLink : 0xFF0066CC;

            currentAccentArgb = primaryAccentArgb;
            currentLinkArgb = primaryLinkDarkArgb;
            currentBgArgb = primaryDarkBgArgb;
            currentDialogArgb = primaryDarkDialogArgb;
        } catch (Throwable t) {
            Log.w(TAG, "loadColorTokens failed", t);
        }
    }

    private static int readColorSafe(Context ctx, int id) {
        if (id == 0) return 0;
        try {
            return ctx.getColor(id);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int recordKnownColor(Context ctx, int id, Set<Integer> out) {
        if (id == 0) return 0;
        int color = readColorSafe(ctx, id);
        if (color != 0 && Color.alpha(color) >= 240) {
            out.add(color);
            return color;
        }
        return 0;
    }

    private static void ensureComposeStates() {
        if (composeBgState != null) return;
        try {
            long seedDark = argbToComposeColor(primaryDarkBgArgb);
            long seedDialog = argbToComposeColor(primaryDarkDialogArgb);
            long seedLight = argbToComposeColor(primaryLightSurfaceArgb);
            long seedTint = argbToComposeColor(0x00808080);
            long seedAccent = argbToComposeColor(primaryAccentArgb);
            long seedAccentSoft = argbToComposeColor((0x66 << 24) | (primaryAccentArgb & 0x00FFFFFF));
            long seedLink = argbToComposeColor(primaryLinkDarkArgb);

            composeBgState = createComposeColorState(seedDark);
            composeSurfaceState = createComposeColorState(seedDark);
            composeDialogState = createComposeColorState(seedDialog);
            composeLightSurfaceState = createComposeColorState(seedLight);
            composeTintState = createComposeColorState(seedTint);
            composeAccentState = createComposeColorState(seedAccent);
            composeAccentSoftState = createComposeColorState(seedAccentSoft);
            composeLinkState = createComposeColorState(seedLink);

            fromComposeBg = toComposeBg = primaryDarkBgArgb;
            fromComposeSurface = toComposeSurface = primaryDarkBgArgb;
            fromComposeDialog = toComposeDialog = primaryDarkDialogArgb;
            fromComposeLight = toComposeLight = primaryLightSurfaceArgb;
            fromComposeAccent = toComposeAccent = primaryAccentArgb;
            fromComposeLink = toComposeLink = primaryLinkDarkArgb;

            lastWrittenComposeBg = seedDark;
            lastWrittenComposeSurface = seedDark;
            lastWrittenComposeDialog = seedDialog;
            lastWrittenComposeLight = seedLight;
            lastWrittenComposeTint = seedTint;
            lastWrittenComposeAccent = seedAccent;
            lastWrittenComposeAccentSoft = seedAccentSoft;
            lastWrittenComposeLink = seedLink;
        } catch (Throwable t) {
            Log.e(TAG, "failed to create compose states", t);
        }
    }

    private static int classifyColorResId(int resId) {
        if (resId == 0) return RES_NONE;
        if (resId == resSpecialAction || resId == resSoundCloudOrange || resId == resOrange) return RES_ACCENT;
        if (resId == resProgressBelow) return RES_ACCENT_SOFT;
        if (resId == resDarkModeLink || resId == resLightModeLink || resId == resDarkLinkBlue) return RES_LINK;
        if (resId == resDesignDarkBg) return RES_DARK_BG;
        if (resId == resDarkSurface || resId == resDarkModeSurface || resId == resDesignDarkSurface) return RES_DARK_SURFACE;
        if (resId == resDialogDark) return RES_DARK_DIALOG;
        if (resId == resDarkGray || resId == resDarkOverlay || resId == resDarkModeOverlay
                || resId == resDarkModeHighlight || resId == resGrey900 || resId == resGrey950
                || resId == resZinc900 || resId == resZinc950) return RES_DARK_ELEVATED;
        if (resId == resDarkModeImageBorders || resId == resGrey800 || resId == resZinc800) return RES_DARK_DIVIDER;
        if (resId == resLightSurface || resId == resLightModeSurface) return RES_LIGHT_SURFACE;
        return RES_NONE;
    }

    // ---- Classic Android SDK color lookup hooks ----

    public static int filterContextColor(Context ctx, int resId) {
        return filterResolvedColor(resId, ctx.getColor(resId));
    }

    public static int filterResourcesColor(Resources res, int resId) {
        @SuppressWarnings("deprecation")
        int orig = res.getColor(resId);
        return filterResolvedColor(resId, orig);
    }

    public static int filterResourcesColorThemed(Resources res, int resId, Resources.Theme theme) {
        return filterResolvedColor(resId, res.getColor(resId, theme));
    }

    public static ColorStateList filterContextColorStateList(Context ctx, int resId) {
        return filterResolvedColorStateList(resId, ctx.getColorStateList(resId));
    }

    @SuppressWarnings("deprecation")
    public static ColorStateList filterResourcesColorStateList(Resources res, int resId) {
        return filterResolvedColorStateList(resId, res.getColorStateList(resId));
    }

    public static ColorStateList filterResourcesColorStateListThemed(Resources res, int resId, Resources.Theme theme) {
        return filterResolvedColorStateList(resId, res.getColorStateList(resId, theme));
    }

    public static int filterTypedArrayColor(TypedArray ta, int index, int defValue) {
        int orig = ta.getColor(index, defValue);
        if (!enabledCached || !accentActive || !ThemeConfig.get().accentViews) return orig;
        return isAccentMatchAnyAlpha(orig) ? ((Color.alpha(orig) << 24) | (currentAccentArgb & 0x00FFFFFF)) : orig;
    }

    public static ColorStateList filterTypedArrayColorStateList(TypedArray ta, int index) {
        ColorStateList orig = ta.getColorStateList(index);
        if (!enabledCached || !accentActive || orig == null || !ThemeConfig.get().accentViews) return orig;
        if (orig.isStateful()) return orig;
        int c = orig.getDefaultColor();
        return isAccentMatchAnyAlpha(c)
                ? ColorStateList.valueOf((Color.alpha(c) << 24) | (currentAccentArgb & 0x00FFFFFF))
                : orig;
    }

    private static ColorStateList filterResolvedColorStateList(int resId, ColorStateList orig) {
        if (!enabledCached || (!bgActive && !accentActive) || orig == null) return orig;
        int kind = classifyColorResId(resId);
        if (kind == RES_NONE) return orig;
        if (orig.isStateful()) return orig;
        int c = filterResolvedColor(resId, orig.getDefaultColor());
        return c != orig.getDefaultColor() ? ColorStateList.valueOf(c) : orig;
    }

    private static boolean isAccentMatchAnyAlpha(int argb) {
        if (Color.alpha(argb) < 20) return false;
        return isAccentMatch(0xFF000000 | (argb & 0x00FFFFFF));
    }

    private static int filterResolvedColor(int resId, int orig) {
        if (!enabledCached || (!bgActive && !accentActive)) return orig;
        int kind = classifyColorResId(resId);
        if (kind == RES_NONE) return orig;

        if (kind == RES_ACCENT) {
            if (!accentActive || !ThemeConfig.get().accentViews) return orig;
            return (Color.alpha(orig) << 24) | (currentAccentArgb & 0x00FFFFFF);
        }
        if (kind == RES_ACCENT_SOFT) {
            if (!accentActive || !ThemeConfig.get().accentViews) return orig;
            int a = Color.alpha(orig);
            return ((a > 0 ? a : 0x66) << 24) | (currentAccentArgb & 0x00FFFFFF);
        }
        if (kind == RES_LINK) {
            if (!accentActive || !accentLinksActive) return orig;
            return (Color.alpha(orig) << 24) | (currentLinkArgb & 0x00FFFFFF);
        }
        if (kind == RES_DARK_BG || kind == RES_DARK_SURFACE) {
            return (bgActive && activeIsDark) ? currentBgArgb : orig;
        }
        if (kind == RES_DARK_DIALOG) {
            return (bgActive && activeIsDark) ? currentDialogArgb : orig;
        }
        return orig;
    }

    // ---- Compose hooks ----

    public static long filterComposeResourceColor(int resId, long origComposeColor) {
        if (!enabledCached) return origComposeColor;
        int kind = classifyColorResId(resId);
        if (kind == RES_NONE) return origComposeColor;

        ensureComposeStates();

        if (isValidSrgbComposeColor(origComposeColor)) {
            int origArgb = composeColorToArgb(origComposeColor);
            if (Color.alpha(origArgb) >= 240) {
                if (kind == RES_DARK_BG || kind == RES_DARK_SURFACE) EXPECTED_DARK_BG_COLORS.add(origArgb);
                else if (kind == RES_LIGHT_SURFACE) EXPECTED_LIGHT_SURFACE_COLORS.add(origArgb);
                else if (kind == RES_ACCENT) EXPECTED_ACCENT_COLORS.add(origArgb);
            }
        }

        if (kind == RES_ACCENT) {
            long reactive = composeAccentState != null ? readComposeColorState(composeAccentState) : -1L;
            return (accentActive && reactive != -1L) ? reactive : origComposeColor;
        }
        if (kind == RES_ACCENT_SOFT) {
            long reactive = composeAccentSoftState != null ? readComposeColorState(composeAccentSoftState) : -1L;
            return (accentActive && reactive != -1L) ? reactive : origComposeColor;
        }
        if (kind == RES_LINK) {
            long reactive = composeLinkState != null ? readComposeColorState(composeLinkState) : -1L;
            return (accentActive && accentLinksActive && reactive != -1L) ? reactive : origComposeColor;
        }

        if (!bgActive) return origComposeColor;
        ThemeConfig.Snapshot cfg = ThemeConfig.get();

        if (kind == RES_LIGHT_SURFACE) {
            long reactive = composeLightSurfaceState != null ? readComposeColorState(composeLightSurfaceState) : -1L;
            return (!activeIsDark && cfg.tintLightTheme && reactive != -1L) ? reactive : origComposeColor;
        }

        if (kind == RES_DARK_ELEVATED || kind == RES_DARK_DIVIDER) {
            if (kind == RES_DARK_DIVIDER && !cfg.tintDividers) return origComposeColor;
            long packed = composeTintState != null ? readComposeColorState(composeTintState) : -1L;
            if (!activeIsDark || packed == -1L || !isValidSrgbComposeColor(origComposeColor)) return origComposeColor;
            int packedArgb = composeColorToArgb(packed);
            float strength = ((packedArgb >>> 24) & 0xFF) / 255f;
            if (kind == RES_DARK_DIVIDER) strength *= 0.85f;
            if (strength <= 0.01f) return origComposeColor;
            return argbToComposeColor(tintPreservingLuminance(composeColorToArgb(origComposeColor), packedArgb | 0xFF000000, strength));
        }

        Object state = (kind == RES_DARK_BG) ? composeBgState
                : (kind == RES_DARK_DIALOG) ? composeDialogState : composeSurfaceState;
        long reactive = state != null ? readComposeColorState(state) : -1L;
        return (activeIsDark && reactive != -1L) ? reactive : origComposeColor;
    }

    public static long resolveComposeSurfaceColor(long origComposeColor) {
        if (!enabledCached || !bgActive) return origComposeColor;
        ensureComposeStates();

        boolean dark = activeIsDark;
        long reactive = dark
                ? (composeSurfaceState != null ? readComposeColorState(composeSurfaceState) : -1L)
                : (composeLightSurfaceState != null ? readComposeColorState(composeLightSurfaceState) : -1L);

        if (reactive == -1L || !isValidSrgbComposeColor(origComposeColor)) return origComposeColor;
        if (!dark && !ThemeConfig.get().tintLightTheme) return origComposeColor;
        if (!isColorMatch(composeColorToArgb(origComposeColor), ROLE_FULL_GRADIENT, dark)) return origComposeColor;
        return reactive;
    }

    public static void onMaterialColors(Object colorsObj) {
        if (!enabledCached || colorsObj == null || MATERIAL_COLORS.containsKey(colorsObj)) return;
        MaterialColorsEntry entry = inspectMaterialColors(colorsObj);
        if (entry == null) return;
        MATERIAL_COLORS.put(colorsObj, entry);
        if (bgActive || accentActive) {
            MAIN.post(() -> syncMaterialEntry(entry, lastWrittenComposeBg, lastWrittenComposeSurface,
                    lastWrittenComposeLight, lastWrittenComposeAccent));
        }
    }

    private static final class ColorStateRef {
        final Object state;
        final long origComposeColor;

        ColorStateRef(Object state, long origComposeColor) {
            this.state = state;
            this.origComposeColor = origComposeColor;
        }
    }

    private static final class MaterialColorsEntry {
        final boolean isDark;
        final ArrayList<ColorStateRef> surfaceStates;
        final ArrayList<ColorStateRef> accentStates;

        MaterialColorsEntry(boolean isDark, ArrayList<ColorStateRef> surfaceStates, ArrayList<ColorStateRef> accentStates) {
            this.isDark = isDark;
            this.surfaceStates = surfaceStates;
            this.accentStates = accentStates;
        }
    }

    private static MaterialColorsEntry inspectMaterialColors(Object colorsObj) {
        try {
            ArrayList<Object> candidateStates = new ArrayList<>();
            boolean isLight = false, foundIsLight = false;

            for (Field f : colorsObj.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object fieldVal = f.get(colorsObj);
                if (!isMutableState(fieldVal)) continue;
                Object innerVal = readMutableState(fieldVal);
                if (innerVal instanceof Boolean) {
                    isLight = (Boolean) innerVal;
                    foundIsLight = true;
                } else if (innerVal != null) {
                    candidateStates.add(fieldVal);
                }
            }
            if (!foundIsLight || candidateStates.isEmpty()) return null;
            boolean isDark = !isLight;

            ArrayList<ColorStateRef> matchedBg = new ArrayList<>();
            ArrayList<ColorStateRef> matchedAcc = new ArrayList<>();
            for (Object state : candidateStates) {
                long composeColor = unboxComposeColor(readMutableState(state));
                if (!isValidSrgbComposeColor(composeColor)) continue;
                int argb = composeColorToArgb(composeColor);
                if (Color.alpha(argb) < 240) continue;

                if (isAccentMatch(argb)) {
                    matchedAcc.add(new ColorStateRef(state, composeColor));
                } else if (isDark) {
                    if (EXPECTED_DARK_BG_COLORS.contains(argb) || isDarkFallbackSurface(argb)) {
                        matchedBg.add(new ColorStateRef(state, composeColor));
                    }
                } else if (EXPECTED_LIGHT_SURFACE_COLORS.contains(argb) || isLightFallbackSurface(argb)) {
                    matchedBg.add(new ColorStateRef(state, composeColor));
                }
            }
            if (matchedBg.isEmpty() && matchedAcc.isEmpty()) return null;
            return new MaterialColorsEntry(isDark, matchedBg, matchedAcc);
        } catch (Throwable t) {
            Log.w(TAG, "inspectMaterialColors failed", t);
            return null;
        }
    }

    private static boolean isDarkFallbackSurface(int argb) {
        double lum = WidgetPaletteExtractor.relativeLuminance(argb);
        if (lum <= 0.004 || lum > 0.11) return false;
        float[] hsl = new float[3];
        ThemeConfig.rgbToHsl((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, hsl);
        return hsl[1] <= 0.16f;
    }

    private static boolean isLightFallbackSurface(int argb) {
        double lum = WidgetPaletteExtractor.relativeLuminance(argb);
        if (lum < 0.90) return false;
        float[] hsl = new float[3];
        ThemeConfig.rgbToHsl((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, hsl);
        return hsl[1] <= 0.08f;
    }

    private static boolean isAccentMatch(int argb) {
        if (Color.alpha(argb) < 240) return false;
        if (EXPECTED_ACCENT_COLORS.contains(argb)) return true;
        float[] hsl = new float[3];
        ThemeConfig.rgbToHsl((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, hsl);
        return hsl[0] >= 10f && hsl[0] <= 28f && hsl[1] >= 0.80f && hsl[2] >= 0.42f && hsl[2] <= 0.60f;
    }

    // ---- Palette transitions ----

    public static void onPaletteChanged(final WidgetPaletteExtractor.PaletteColors next) {
        if (!enabledCached && !isEnabled()) return;
        enabledCached = true;
        if (next == null) return;
        latestPalette = next;
        if (Looper.myLooper() == Looper.getMainLooper()) dispatchPaletteOnMain(next);
        else MAIN.post(() -> dispatchPaletteOnMain(next));
    }

    private static WidgetPaletteExtractor.PaletteColors resolveEffectivePalette(ThemeConfig.Snapshot cfg) {
        boolean needsCover = cfg.bgMode == ThemeConfig.BG_COVER || cfg.accentMode == ThemeConfig.ACCENT_COVER;
        if (!needsCover) return latestPalette != null ? latestPalette : CoverPaletteTracker.getTargetPalette();
        if (cfg.waitForPlayback && !CoverPaletteTracker.hasExtractedPalette()) return null;
        return latestPalette != null ? latestPalette : CoverPaletteTracker.getTargetPalette();
    }

    private static void dispatchPaletteOnMain(WidgetPaletteExtractor.PaletteColors next) {
        ThemeConfig.Snapshot cfg = ThemeConfig.get();
        if (!cfg.enabled) return;
        if (cfg.bgMode != ThemeConfig.BG_COVER && cfg.accentMode != ThemeConfig.ACCENT_COVER) return;

        Activity activity = resumedActivityRef != null ? resumedActivityRef.get() : null;
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || !isEligibleActivity(activity)) {
            snapComposeColors(deriveThemeColors(null, next, activeIsDark, cfg, false), cfg);
            notifyPaletteListeners();
            return;
        }
        ActivityThemeHolder holder = getOrCreateHolder(activity);
        holder.attachObserver();
        holder.animateTo(next, cfg, cfg.transitionMs);
        notifyPaletteListeners();
        // The accent is still animating: notify again once the transition has finished.
        MAIN.postDelayed(DynamicCoverThemeManager::notifyPaletteListeners, cfg.transitionMs + 48L);
    }

    private static void snapComposeColors(ThemeColors colors, ThemeConfig.Snapshot cfg) {
        ensureComposeStates();
        bgActive = colors.bgEnabled;
        accentActive = colors.accentEnabled;
        accentLinksActive = colors.accentEnabled && cfg.accentLinks;
        activeIsDark = colors.isDark;

        if (colors.isDark) {
            fromComposeBg = toComposeBg = colors.composeBg;
            fromComposeSurface = toComposeSurface = colors.composeSurface;
            fromComposeDialog = toComposeDialog = colors.composeDialog;
            fromComposeTintRgb = toComposeTintRgb = colors.tintHueRgb;
            fromTintStrength = toTintStrength = colors.tintStrength;
        } else {
            fromComposeLight = toComposeLight = colors.composeBg;
        }
        fromComposeAccent = toComposeAccent = colors.accent;
        fromComposeLink = toComposeLink = colors.link;
        composeProgress = 1f;
        writeComposeColors(1f, true);
    }

    private static void beginComposeTransition(ThemeColors next, ThemeConfig.Snapshot cfg, boolean firstApply) {
        ensureComposeStates();
        bgActive = next.bgEnabled;
        accentActive = next.accentEnabled;
        accentLinksActive = next.accentEnabled && cfg.accentLinks;
        activeIsDark = next.isDark;

        float p = clamp01(composeProgress);
        if (firstApply) {
            fromComposeBg = fromComposeSurface = primaryDarkBgArgb;
            fromComposeDialog = primaryDarkDialogArgb;
            fromComposeLight = primaryLightSurfaceArgb;
            fromComposeTintRgb = next.tintHueRgb;
            fromTintStrength = 0f;
            fromComposeAccent = primaryAccentArgb;
            fromComposeLink = next.isDark ? primaryLinkDarkArgb : primaryLinkLightArgb;
        } else {
            fromComposeBg = WidgetPaletteExtractor.lerpArgb(fromComposeBg, toComposeBg, p);
            fromComposeSurface = WidgetPaletteExtractor.lerpArgb(fromComposeSurface, toComposeSurface, p);
            fromComposeDialog = WidgetPaletteExtractor.lerpArgb(fromComposeDialog, toComposeDialog, p);
            fromComposeLight = WidgetPaletteExtractor.lerpArgb(fromComposeLight, toComposeLight, p);
            fromComposeTintRgb = WidgetPaletteExtractor.lerpArgb(fromComposeTintRgb, toComposeTintRgb, p);
            fromTintStrength = fromTintStrength + (toTintStrength - fromTintStrength) * p;
            fromComposeAccent = WidgetPaletteExtractor.lerpArgb(fromComposeAccent, toComposeAccent, p);
            fromComposeLink = WidgetPaletteExtractor.lerpArgb(fromComposeLink, toComposeLink, p);
        }

        if (next.isDark) {
            toComposeBg = next.bgEnabled ? next.composeBg : primaryDarkBgArgb;
            toComposeSurface = next.bgEnabled ? next.composeSurface : primaryDarkBgArgb;
            toComposeDialog = next.bgEnabled ? next.composeDialog : primaryDarkDialogArgb;
            toComposeTintRgb = next.tintHueRgb;
            toTintStrength = next.bgEnabled ? next.tintStrength : 0f;
        } else {
            toComposeLight = next.bgEnabled ? next.composeBg : primaryLightSurfaceArgb;
        }
        toComposeAccent = next.accentEnabled ? next.accent : primaryAccentArgb;
        toComposeLink = (next.accentEnabled && cfg.accentLinks)
                ? next.link : (next.isDark ? primaryLinkDarkArgb : primaryLinkLightArgb);

        composeProgress = 0f;
        lastComposeWriteMs = 0L;
    }

    private static void writeComposeColors(float fraction, boolean force) {
        long now = SystemClock.uptimeMillis();
        if (!force && fraction > 0f && fraction < 1f && (now - lastComposeWriteMs) < COMPOSE_FRAME_INTERVAL_MS) return;
        lastComposeWriteMs = now;
        composeProgress = clamp01(fraction);

        try {
            int curAccent = WidgetPaletteExtractor.lerpArgb(fromComposeAccent, toComposeAccent, composeProgress);
            int curLink = WidgetPaletteExtractor.lerpArgb(fromComposeLink, toComposeLink, composeProgress);
            currentAccentArgb = curAccent;
            currentLinkArgb = curLink;

            long accentLong = argbToComposeColor(curAccent);
            long accentSoftLong = argbToComposeColor((0x66 << 24) | (curAccent & 0x00FFFFFF));
            long linkLong = argbToComposeColor(curLink);

            if (composeAccentState != null && accentLong != lastWrittenComposeAccent) {
                writeComposeColorState(composeAccentState, accentLong);
                lastWrittenComposeAccent = accentLong;
            }
            if (composeAccentSoftState != null && accentSoftLong != lastWrittenComposeAccentSoft) {
                writeComposeColorState(composeAccentSoftState, accentSoftLong);
                lastWrittenComposeAccentSoft = accentSoftLong;
            }
            if (composeLinkState != null && linkLong != lastWrittenComposeLink) {
                writeComposeColorState(composeLinkState, linkLong);
                lastWrittenComposeLink = linkLong;
            }

            if (activeIsDark) {
                int curBg = WidgetPaletteExtractor.lerpArgb(fromComposeBg, toComposeBg, composeProgress);
                int curSurf = WidgetPaletteExtractor.lerpArgb(fromComposeSurface, toComposeSurface, composeProgress);
                int curDlg = WidgetPaletteExtractor.lerpArgb(fromComposeDialog, toComposeDialog, composeProgress);
                currentBgArgb = curBg;
                currentDialogArgb = curDlg;

                long bgLong = argbToComposeColor(curBg);
                long surfLong = argbToComposeColor(curSurf);
                long dlgLong = argbToComposeColor(curDlg);
                int curTint = WidgetPaletteExtractor.lerpArgb(fromComposeTintRgb, toComposeTintRgb, composeProgress);
                float curStrength = clamp01(fromTintStrength + (toTintStrength - fromTintStrength) * composeProgress);
                long tintLong = argbToComposeColor((Math.round(curStrength * 255f) << 24) | (curTint & 0x00FFFFFF));

                if (composeBgState != null && bgLong != lastWrittenComposeBg) {
                    writeComposeColorState(composeBgState, bgLong);
                    lastWrittenComposeBg = bgLong;
                }
                if (composeSurfaceState != null && surfLong != lastWrittenComposeSurface) {
                    writeComposeColorState(composeSurfaceState, surfLong);
                    lastWrittenComposeSurface = surfLong;
                }
                if (composeDialogState != null && dlgLong != lastWrittenComposeDialog) {
                    writeComposeColorState(composeDialogState, dlgLong);
                    lastWrittenComposeDialog = dlgLong;
                }
                if (composeTintState != null && tintLong != lastWrittenComposeTint) {
                    writeComposeColorState(composeTintState, tintLong);
                    lastWrittenComposeTint = tintLong;
                }
            } else {
                int curLight = WidgetPaletteExtractor.lerpArgb(fromComposeLight, toComposeLight, composeProgress);
                currentBgArgb = curLight;
                long lightLong = argbToComposeColor(curLight);
                if (composeLightSurfaceState != null && lightLong != lastWrittenComposeLight) {
                    writeComposeColorState(composeLightSurfaceState, lightLong);
                    lastWrittenComposeLight = lightLong;
                }
            }

            for (MaterialColorsEntry entry : MATERIAL_COLORS.values()) {
                syncMaterialEntry(entry, lastWrittenComposeBg, lastWrittenComposeSurface,
                        lastWrittenComposeLight, lastWrittenComposeAccent);
            }
            refreshLiveAccentWidgets(curAccent, accentActive && ThemeConfig.get().accentViews);
        } catch (Throwable t) {
            if (!loggedComposeWriteError) {
                loggedComposeWriteError = true;
                Log.e(TAG, "writeComposeColors failed", t);
            }
        }
    }

    private static void syncMaterialEntry(MaterialColorsEntry entry, long bgLong, long surfLong, long lightLong, long accentLong) {
        if (entry == null) return;
        for (ColorStateRef ref : entry.surfaceStates) {
            long val = bgActive ? (entry.isDark ? (surfLong != -1L ? surfLong : bgLong) : lightLong) : ref.origComposeColor;
            if (val != -1L) {
                Object boxed = boxComposeColor(val);
                if (boxed != null) writeMutableState(ref.state, boxed);
            }
        }
        for (ColorStateRef ref : entry.accentStates) {
            long val = accentActive ? accentLong : ref.origComposeColor;
            if (val != -1L) {
                Object boxed = boxComposeColor(val);
                if (boxed != null) writeMutableState(ref.state, boxed);
            }
        }
    }

    private static ActivityThemeHolder getOrCreateHolder(Activity activity) {
        ActivityThemeHolder holder = HOLDERS.get(activity);
        if (holder == null) {
            holder = new ActivityThemeHolder(activity);
            HOLDERS.put(activity, holder);
        }
        return holder;
    }

    private static boolean isEligibleActivity(Activity activity) {
        return activity != null && activity.getClass().getName().startsWith("com.soundcloud.") && !isFloatingActivity(activity);
    }

    private static boolean isFloatingActivity(Activity activity) {
        TypedArray ta = null;
        try {
            ta = activity.getTheme().obtainStyledAttributes(new int[]{android.R.attr.windowIsFloating});
            return ta.getBoolean(0, false);
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (ta != null) ta.recycle();
        }
    }

    private static boolean isDarkTheme(Context ctx) {
        if (ctx != null) {
            try {
                TypedValue tv = new TypedValue();
                if (ctx.getTheme() != null && ctx.getTheme().resolveAttribute(android.R.attr.colorBackground, tv, true)) {
                    int bg = 0;
                    if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) bg = tv.data;
                    else if (tv.resourceId != 0) bg = ctx.getColor(tv.resourceId);
                    if (bg != 0) return WidgetPaletteExtractor.relativeLuminance(bg) < 0.35;
                }
            } catch (Throwable ignored) {
            }
        }
        if (ctx != null && ctx.getResources() != null && ctx.getResources().getConfiguration() != null) {
            return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        }
        return true;
    }

    // ---- Theme color derivation ----

    private static final class ThemeColors {
        final boolean isDark, bgEnabled, accentEnabled, isAmoledBottom;
        final int top, mid, bottom, bottomBar, card, composeBg, composeSurface, composeDialog;
        final int tintHueRgb, accent, link;
        final float tintStrength;

        ThemeColors(boolean isDark, boolean bgEnabled, boolean accentEnabled, boolean isAmoledBottom,
                    int top, int mid, int bottom, int bottomBar, int card,
                    int composeBg, int composeSurface, int composeDialog,
                    int tintHueRgb, float tintStrength, int accent, int link) {
            this.isDark = isDark;
            this.bgEnabled = bgEnabled;
            this.accentEnabled = accentEnabled;
            this.isAmoledBottom = isAmoledBottom;
            this.top = top;
            this.mid = mid;
            this.bottom = bottom;
            this.bottomBar = bottomBar;
            this.card = card;
            this.composeBg = composeBg;
            this.composeSurface = composeSurface;
            this.composeDialog = composeDialog;
            this.tintHueRgb = tintHueRgb;
            this.tintStrength = tintStrength;
            this.accent = accent;
            this.link = link;
        }
    }

    private static ThemeColors deriveThemeColors(Context ctx, WidgetPaletteExtractor.PaletteColors palette,
                                                 boolean isDark, ThemeConfig.Snapshot cfg, boolean previewFallback) {
        boolean accEnabled = cfg.enabled && cfg.accentMode != ThemeConfig.ACCENT_DEFAULT;
        int accent = primaryAccentArgb;
        int link = isDark ? primaryLinkDarkArgb : primaryLinkLightArgb;

        if (accEnabled) {
            if (cfg.accentMode == ThemeConfig.ACCENT_CUSTOM) {
                accent = ThemeConfig.parseHex(cfg.customAccentHex, primaryAccentArgb);
                link = cfg.accentLinks ? shiftLightnessForLink(accent, isDark) : link;
            } else if (cfg.accentMode == ThemeConfig.ACCENT_MONET) {
                accent = ThemeConfig.resolveMonetAccent(ctx, ThemeConfig.parseHex(cfg.customAccentHex, primaryAccentArgb));
                link = cfg.accentLinks ? ThemeConfig.resolveMonetLink(ctx, isDark, shiftLightnessForLink(accent, isDark)) : link;
            } else if (cfg.accentMode == ThemeConfig.ACCENT_COVER) {
                int rawAcc = palette != null ? palette.primaryAccent : (previewFallback ? 0xFF7B2FF7 : 0);
                if (rawAcc != 0 && (previewFallback || !cfg.waitForPlayback || CoverPaletteTracker.hasExtractedPalette())) {
                    accent = ThemeConfig.shapeCoverAccent(rawAcc, isDark, cfg.accentSaturation, cfg.accentAutoContrast);
                    link = cfg.accentLinks ? shiftLightnessForLink(accent, isDark) : link;
                } else {
                    accEnabled = false;
                }
            }
        }

        boolean bEnabled = cfg.enabled && cfg.bgMode != ThemeConfig.BG_DEFAULT && (isDark || cfg.tintLightTheme);
        int top = isDark ? primaryDarkBgArgb : primaryLightSurfaceArgb;
        int mid = top, bottom = top, bar = top, card = isDark ? 0xFF1A1A1E : Color.WHITE;
        int tintHue = accent;
        float tintStr = 0f;
        boolean amoledBottom = false;

        if (bEnabled) {
            if (cfg.bgMode == ThemeConfig.BG_AMOLED) {
                if (isDark) {
                    top = mid = bottom = bar = 0xFF000000;
                    card = VisualizerConfig.lerpColor(0xFF000000, Color.WHITE, Math.max(0.03f, cfg.surfaceContrast));
                    tintHue = accent;
                    tintStr = accEnabled ? 0.14f : 0f;
                    amoledBottom = true;
                } else bEnabled = false;
            } else if (cfg.bgMode == ThemeConfig.BG_CUSTOM) {
                int base = ThemeConfig.parseHex(cfg.customBgHex, isDark ? 0xFF000000 : 0xFFFFFFFF);
                if (isDark) {
                    top = mid = bottom = bar = base;
                    card = VisualizerConfig.lerpColor(base, Color.WHITE, cfg.surfaceContrast);
                    tintHue = base;
                    tintStr = 0.25f;
                    amoledBottom = (base == 0xFF000000);
                } else {
                    top = mid = bottom = bar = VisualizerConfig.lerpColor(0xFFFFFFFF, base, 0.10f);
                    card = Color.WHITE;
                    tintHue = base;
                    tintStr = 0.12f;
                }
            } else if (cfg.bgMode == ThemeConfig.BG_MONET) {
                int base = ThemeConfig.resolveMonetBg(ctx, isDark, isDark ? 0xFF121212 : 0xFFF5F5F7);
                top = mid = bottom = bar = base;
                card = isDark ? VisualizerConfig.lerpColor(base, Color.WHITE, cfg.surfaceContrast)
                              : VisualizerConfig.lerpColor(base, Color.WHITE, 0.5f);
                tintHue = ThemeConfig.resolveMonetAccent(ctx, accent);
                tintStr = isDark ? 0.22f : 0.10f;
            } else if (cfg.bgMode == ThemeConfig.BG_COVER) {
                if ((palette == null && !previewFallback)
                        || (!previewFallback && cfg.waitForPlayback && !CoverPaletteTracker.hasExtractedPalette())) {
                    bEnabled = false;
                } else {
                    int pAcc = palette != null ? palette.primaryAccent : 0xFF7B2FF7;
                    int sAcc = palette != null ? palette.secondaryAccent : 0xFF00D2FF;
                    int gTint = palette != null ? palette.glassTint : 0xFF1A1432;
                    float st = cfg.bgTintStrength, br = cfg.bgBrightness, maxS = cfg.bgMaxSat;
                    tintHue = pAcc;
                    if (!isDark) {
                        top = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFFF4F5FA, pAcc, clamp01(0.20f * st)), maxS * 0.72f, 0.86f + br * 0.1f, 0.95f);
                        mid = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFFFAFAFC, sAcc, clamp01(0.12f * st)), maxS * 0.55f, 0.91f + br * 0.08f, 0.98f);
                        bottom = 0xFFFFFFFF;
                        bar = WidgetPaletteExtractor.lerpArgb(0xFFFFFFFF, pAcc, clamp01(0.06f * st)) | 0xFF000000;
                        card = WidgetPaletteExtractor.lerpArgb(0xFFFFFFFF, sAcc, clamp01(0.04f * st)) | 0xFF000000;
                        tintStr = clamp01(0.16f * st);
                    } else if (ThemeConfig.STYLE_AMOLED.equals(cfg.gradientStyle)) {
                        top = clampHsl(WidgetPaletteExtractor.lerpArgb(gTint, pAcc, clamp01(0.28f * st)), maxS, clamp01(0.10f + br * 0.14f), clamp01(0.17f + br * 0.18f));
                        mid = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF040406, sAcc, clamp01(0.12f * st)), maxS * 0.75f, clamp01(0.035f + br * 0.08f), clamp01(0.075f + br * 0.12f));
                        bottom = bar = 0xFF000000;
                        card = VisualizerConfig.lerpColor(mid, Color.WHITE, cfg.surfaceContrast);
                        tintStr = clamp01(0.34f * st);
                        amoledBottom = true;
                    } else if (ThemeConfig.STYLE_SUBTLE.equals(cfg.gradientStyle)) {
                        top = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF0B0B0F, pAcc, clamp01(0.14f * st)), maxS * 0.75f, clamp01(0.07f + br * 0.10f), clamp01(0.11f + br * 0.14f));
                        mid = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF08080B, sAcc, clamp01(0.09f * st)), maxS * 0.58f, clamp01(0.04f + br * 0.07f), clamp01(0.07f + br * 0.10f));
                        bottom = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF040406, pAcc, clamp01(0.04f * st)), maxS * 0.5f, clamp01(0.015f + br * 0.05f), clamp01(0.035f + br * 0.08f));
                        bar = 0xFF050507;
                        card = VisualizerConfig.lerpColor(mid, Color.WHITE, cfg.surfaceContrast);
                        tintStr = clamp01(0.24f * st);
                    } else {
                        top = clampHsl(WidgetPaletteExtractor.lerpArgb(gTint, pAcc, clamp01(0.30f * st)), maxS, clamp01(0.12f + br * 0.15f), clamp01(0.19f + br * 0.20f));
                        mid = clampHsl(WidgetPaletteExtractor.lerpArgb(gTint, sAcc, clamp01(0.18f * st)), maxS * 0.85f, clamp01(0.065f + br * 0.10f), clamp01(0.115f + br * 0.15f));
                        bottom = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF060608, sAcc, clamp01(0.10f * st)), maxS * 0.70f, clamp01(0.025f + br * 0.06f), clamp01(0.055f + br * 0.10f));
                        bar = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF050507, pAcc, clamp01(0.09f * st)), maxS * 0.65f, clamp01(0.02f + br * 0.05f), clamp01(0.05f + br * 0.08f));
                        card = VisualizerConfig.lerpColor(mid, Color.WHITE, cfg.surfaceContrast);
                        tintStr = clamp01(0.42f * st);
                    }
                }
            }
        }
        if (!bEnabled) tintStr = 0f;
        return new ThemeColors(isDark, bEnabled, accEnabled, amoledBottom,
                top, mid, bottom, bar, card, mid, mid, card, tintHue, tintStr, accent, link);
    }

    private static int shiftLightnessForLink(int argb, boolean dark) {
        float[] hsl = new float[3];
        ThemeConfig.rgbToHsl((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, hsl);
        hsl[2] = dark ? Math.max(0.64f, Math.min(0.82f, hsl[2] + 0.10f))
                      : Math.min(0.42f, Math.max(0.24f, hsl[2] - 0.08f));
        return ThemeConfig.hslToRgb(hsl);
    }

    private static float clamp01(float v) { return Math.max(0f, Math.min(1f, v)); }

    private static int tintPreservingLuminance(int origArgb, int hueRgb, float blendStrength) {
        int origAlpha = Color.alpha(origArgb);
        if (origAlpha == 0) return origArgb;
        float[] origHsl = new float[3], accHsl = new float[3];
        ThemeConfig.rgbToHsl((origArgb >>> 16) & 0xFF, (origArgb >>> 8) & 0xFF, origArgb & 0xFF, origHsl);
        ThemeConfig.rgbToHsl((hueRgb >>> 16) & 0xFF, (hueRgb >>> 8) & 0xFF, hueRgb & 0xFF, accHsl);
        if (accHsl[1] < 0.08f) origHsl[1] = Math.min(origHsl[1], 0.05f);
        else {
            origHsl[0] = accHsl[0];
            origHsl[1] = Math.min(0.40f, Math.max(origHsl[1], accHsl[1] * blendStrength));
            if (origHsl[2] < 0.03f && origHsl[1] > 0.05f) origHsl[2] = 0.045f * blendStrength;
        }
        return (origAlpha << 24) | (ThemeConfig.hslToRgb(origHsl) & 0x00FFFFFF);
    }

    private static int sampleGradientStop(int top, int mid, int bottom, float t) {
        float c = clamp01(t);
        return c <= 0.5f ? WidgetPaletteExtractor.lerpArgb(top, mid, c * 2f)
                         : WidgetPaletteExtractor.lerpArgb(mid, bottom, (c - 0.5f) * 2f);
    }

    private static int clampHsl(int argb, float maxSat, float minLight, float maxLight) {
        float[] hsl = new float[3];
        ThemeConfig.rgbToHsl((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, hsl);
        if (hsl[1] > maxSat) hsl[1] = maxSat;
        if (hsl[2] < minLight) hsl[2] = minLight;
        if (hsl[2] > maxLight) hsl[2] = maxLight;
        return ThemeConfig.hslToRgb(hsl);
    }

    private static boolean isDividerColor(int color) {
        int a = Color.alpha(color);
        if (a < 12) return false;
        float[] hsl = new float[3];
        ThemeConfig.rgbToHsl((color >>> 16) & 0xFF, (color >>> 8) & 0xFF, color & 0xFF, hsl);
        return a < 240 ? hsl[1] <= 0.18f : (WidgetPaletteExtractor.relativeLuminance(color) <= 0.38 && hsl[1] <= 0.22f);
    }

    private static boolean isColorMatch(int color, int role, boolean isDark) {
        if (role == ROLE_DIVIDER) return isDividerColor(color);
        if (Color.alpha(color) < 240) return false;
        if (isDark && EXPECTED_DARK_BG_COLORS.contains(color)) return true;
        if (!isDark && EXPECTED_LIGHT_SURFACE_COLORS.contains(color)) return true;
        double lum = WidgetPaletteExtractor.relativeLuminance(color);
        if (isDark) {
            if ((role == ROLE_FULL_GRADIENT && lum <= 0.16) || lum <= 0.04) return true;
            float[] hsl = new float[3];
            ThemeConfig.rgbToHsl((color >>> 16) & 0xFF, (color >>> 8) & 0xFF, color & 0xFF, hsl);
            return lum <= 0.10 ? hsl[1] <= 0.58f : (lum <= 0.25 && hsl[1] <= 0.18f);
        }
        if (role == ROLE_FULL_GRADIENT && lum >= 0.78) return true;
        float[] hsl = new float[3];
        ThemeConfig.rgbToHsl((color >>> 16) & 0xFF, (color >>> 8) & 0xFF, color & 0xFF, hsl);
        return lum >= 0.85 && hsl[1] <= 0.12f;
    }

    private static boolean hasRoundedCorners(GradientDrawable gd) {
        try {
            if (gd.getCornerRadius() > 0.5f) return true;
            float[] radii = gd.getCornerRadii();
            if (radii != null) for (float r : radii) if (r > 0.5f) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    private static String getEntryNameCached(Resources res, int id) {
        if (res == null || id <= 0 || (id >>> 24) == 0x01) return "";
        String cached = ENTRY_NAME_CACHE.get(id);
        if (cached != null) return cached;
        String name = "";
        try { name = res.getResourceEntryName(id).toLowerCase(); } catch (Throwable ignored) {}
        ENTRY_NAME_CACHE.put(id, name);
        return name;
    }

    private static boolean isBlacklistedName(String n) {
        if (n == null || n.isEmpty()) return false;
        for (String t : BLACKLIST_TOKENS) if (n.contains(t)) return true;
        return false;
    }

    private static boolean isAccentBlacklisted(String n) {
        if (n == null || n.isEmpty()) return false;
        for (String t : ACCENT_BLACKLIST_TOKENS) if (n.contains(t)) return true;
        return false;
    }

    private static boolean isExactScToolbar(View v) {
        String cls = v.getClass().getName();
        return CLS_NAV_TOOLBAR.equals(cls) || CLS_COLLAPSING_APPBAR.equals(cls);
    }

    private static boolean isExactSheetGap(String name) {
        return "context_view_divider".equals(name) || "fullscreentrackbottommenu".equals(name);
    }

    // ---- Drawable slot unwrapping ----

    private static final class BgSlot {
        final Drawable ownerBg, inner, parent;
        final int layerIndex;
        BgSlot(Drawable o, Drawable i, Drawable p, int l) { ownerBg = o; inner = i; parent = p; layerIndex = l; }
    }

    private static BgSlot resolveBgSlot(Drawable ownerBg) {
        if (ownerBg == null) return null;
        Drawable parent = null, cur = ownerBg;
        int layerIdx = -1;
        for (int depth = 0; depth < 4 && cur != null; depth++) {
            if (cur instanceof ColorDrawable || cur instanceof GradientDrawable) return new BgSlot(ownerBg, cur, parent, layerIdx);
            if (cur instanceof DrawableWrapper) { parent = cur; layerIdx = -1; cur = ((DrawableWrapper) cur).getDrawable(); }
            else if (cur instanceof LayerDrawable) {
                LayerDrawable ld = (LayerDrawable) cur;
                int n = ld.getNumberOfLayers();
                for (int i = n - 1; i >= 0; i--) {
                    Drawable c = ld.getDrawable(i);
                    if (c instanceof ColorDrawable || c instanceof GradientDrawable) return new BgSlot(ownerBg, c, ld, i);
                }
                if (n > 0) { parent = ld; layerIdx = 0; cur = ld.getDrawable(0); } else break;
            } else break;
        }
        return null;
    }

    private static void replaceSlotDrawable(View view, BgSlot slot, Drawable replacement) {
        if (view.getWidth() > 0 && view.getHeight() > 0) {
            Rect b = slot.inner.getBounds();
            if (b != null && !b.isEmpty()) replacement.setBounds(b);
            else replacement.setBounds(0, 0, view.getWidth(), view.getHeight());
        }
        if (slot.parent instanceof DrawableWrapper) { ((DrawableWrapper) slot.parent).setDrawable(replacement); view.invalidate(); }
        else if (slot.parent instanceof LayerDrawable && slot.layerIndex >= 0) { ((LayerDrawable) slot.parent).setDrawable(slot.layerIndex, replacement); view.invalidate(); }
        else view.setBackground(replacement);
    }

    // ---- Window-space gradient drawable ----

    private static final class WindowSpaceGradientDrawable extends Drawable {
        private final WeakReference<View> hostRef;
        private final boolean isWindowRoot;
        private final Paint fromPaint = new Paint(Paint.DITHER_FLAG), toPaint = new Paint(Paint.DITHER_FLAG);
        private final int[] loc = new int[2];
        private int fromTop, fromMid, fromBottom, toTop, toMid, toBottom, masterAlpha = 255;
        private int lastWinTop = Integer.MIN_VALUE, lastWinH = -1;
        private int bf0, bf1, bf2, bt0, bt1, bt2;
        private float progress = 1f;

        WindowSpaceGradientDrawable(View host, boolean isWindowRoot, int top, int mid, int bottom) {
            this.hostRef = host != null ? new WeakReference<>(host) : null;
            this.isWindowRoot = isWindowRoot;
            fromTop = toTop = top; fromMid = toMid = mid; fromBottom = toBottom = bottom;
            fromPaint.setStyle(Paint.Style.FILL); toPaint.setStyle(Paint.Style.FILL);
        }

        void snapTo(int top, int mid, int bottom) { fromTop = toTop = top; fromMid = toMid = mid; fromBottom = toBottom = bottom; progress = 1f; invalidateSelf(); }

        void beginTransition(int nt, int nm, int nb) {
            if (toTop == nt && toMid == nm && toBottom == nb && progress >= 1f) return;
            float p = clamp01(progress);
            fromTop = WidgetPaletteExtractor.lerpArgb(fromTop, toTop, p);
            fromMid = WidgetPaletteExtractor.lerpArgb(fromMid, toMid, p);
            fromBottom = WidgetPaletteExtractor.lerpArgb(fromBottom, toBottom, p);
            toTop = nt; toMid = nm; toBottom = nb; progress = 0f; invalidateSelf();
        }

        void setProgress(float f) { progress = clamp01(f); invalidateSelf(); }

        private void syncShaders(Rect b) {
            int winTop = 0, winH = b.height();
            if (!isWindowRoot) {
                View host = hostRef != null ? hostRef.get() : null;
                if (host != null && host.isAttachedToWindow()) {
                    host.getLocationInWindow(loc);
                    winTop = loc[1];
                    View root = host.getRootView();
                    if (root != null && root.getHeight() > 0) winH = root.getHeight();
                }
            }
            if (winH <= 0) winH = Math.max(1, b.height());
            if (lastWinTop != winTop || lastWinH != winH || bf0 != fromTop || bf1 != fromMid || bf2 != fromBottom || bt0 != toTop || bt1 != toMid || bt2 != toBottom) {
                lastWinTop = winTop; lastWinH = winH;
                bf0 = fromTop; bf1 = fromMid; bf2 = fromBottom; bt0 = toTop; bt1 = toMid; bt2 = toBottom;
                fromPaint.setShader(new LinearGradient(0f, -winTop, 0f, winH - winTop, new int[]{fromTop, fromMid, fromBottom}, null, Shader.TileMode.CLAMP));
                toPaint.setShader(new LinearGradient(0f, -winTop, 0f, winH - winTop, new int[]{toTop, toMid, toBottom}, null, Shader.TileMode.CLAMP));
            }
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            syncShaders(b);
            if (progress >= 1f) { toPaint.setAlpha(masterAlpha); canvas.drawRect(b, toPaint); }
            else if (progress <= 0f) { fromPaint.setAlpha(masterAlpha); canvas.drawRect(b, fromPaint); }
            else {
                fromPaint.setAlpha(masterAlpha); canvas.drawRect(b, fromPaint);
                toPaint.setAlpha(Math.round(progress * masterAlpha)); canvas.drawRect(b, toPaint);
            }
        }

        @Override public void setAlpha(int a) { masterAlpha = Math.max(0, Math.min(255, a)); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter cf) { fromPaint.setColorFilter(cf); toPaint.setColorFilter(cf); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    // ---- Surface & accent targets ----

    private interface ManagedTarget {
        Drawable getOwnerBackground();
        void beginTransition(ThemeColors target);
        void snapTo(ThemeColors target);
        void applyProgress(float fraction);
    }

    private static final class GradientTarget implements ManagedTarget {
        final Drawable ownerBg; final WindowSpaceGradientDrawable drawable; final int origColor;
        GradientTarget(Drawable ownerBg, WindowSpaceGradientDrawable d, int origColor) { this.ownerBg = ownerBg; this.drawable = d; this.origColor = origColor; }
        @Override public Drawable getOwnerBackground() { return ownerBg; }
        @Override public void beginTransition(ThemeColors t) { if (t.bgEnabled) drawable.beginTransition(t.top, t.mid, t.bottom); else drawable.beginTransition(origColor, origColor, origColor); }
        @Override public void snapTo(ThemeColors t) { if (t.bgEnabled) drawable.snapTo(t.top, t.mid, t.bottom); else drawable.snapTo(origColor, origColor, origColor); }
        @Override public void applyProgress(float f) { drawable.setProgress(f); }
    }

    private static final class SolidTarget implements ManagedTarget {
        final Drawable ownerBg, innerDrawable, origBg; final int role, origColor;
        int fromColor, toColor; float progress = 1f;
        SolidTarget(Drawable ownerBg, Drawable inner, Drawable origBg, int role, int origColor) {
            this.ownerBg = ownerBg; this.innerDrawable = inner; this.origBg = origBg; this.role = role; this.origColor = origColor;
            this.fromColor = this.toColor = origColor;
        }
        @Override public Drawable getOwnerBackground() { return ownerBg; }
        private int pick(ThemeColors t) { return !t.bgEnabled ? origColor : (role == ROLE_TOP_BAR ? t.composeSurface : (role == ROLE_BOTTOM_BAR ? t.bottomBar : t.card)); }
        @Override public void beginTransition(ThemeColors t) { fromColor = WidgetPaletteExtractor.lerpArgb(fromColor, toColor, progress); toColor = pick(t); progress = 0f; }
        @Override public void snapTo(ThemeColors t) { fromColor = toColor = pick(t); progress = 1f; write(toColor); }
        @Override public void applyProgress(float f) { progress = clamp01(f); write(WidgetPaletteExtractor.lerpArgb(fromColor, toColor, progress)); }
        private void write(int c) { if (innerDrawable instanceof ColorDrawable) ((ColorDrawable) innerDrawable).setColor(c); else if (innerDrawable instanceof GradientDrawable) ((GradientDrawable) innerDrawable).setColor(c); }
    }

    private static final class DividerTarget implements ManagedTarget {
        final Drawable ownerBg, innerDrawable; final int origColor;
        int fromColor, toColor; float progress = 1f;
        DividerTarget(Drawable ownerBg, Drawable inner, int origColor) { this.ownerBg = ownerBg; this.innerDrawable = inner; this.origColor = origColor; this.fromColor = this.toColor = origColor; }
        @Override public Drawable getOwnerBackground() { return ownerBg; }
        private int compute(ThemeColors t) { return (!t.bgEnabled || !ThemeConfig.get().tintDividers) ? origColor : tintPreservingLuminance(origColor, t.tintHueRgb, t.tintStrength * 0.85f); }
        @Override public void beginTransition(ThemeColors t) { fromColor = WidgetPaletteExtractor.lerpArgb(fromColor, toColor, progress); toColor = compute(t); progress = 0f; }
        @Override public void snapTo(ThemeColors t) { fromColor = toColor = compute(t); progress = 1f; write(toColor); }
        @Override public void applyProgress(float f) { progress = clamp01(f); write(WidgetPaletteExtractor.lerpArgb(fromColor, toColor, progress)); }
        private void write(int c) { if (innerDrawable instanceof ColorDrawable) ((ColorDrawable) innerDrawable).setColor(c); else if (innerDrawable instanceof GradientDrawable) ((GradientDrawable) innerDrawable).setColor(c); }
    }

    private static final class RoundedGradientTarget implements ManagedTarget {
        final Drawable ownerBg; final GradientDrawable drawable; final WeakReference<View> hostRef; final int origColor;
        final int[] loc = new int[2], fromStops = new int[3], toStops = new int[3], curStops = new int[3];
        float progress = 1f;
        RoundedGradientTarget(View host, Drawable ownerBg, GradientDrawable d, int startColor) {
            this.hostRef = new WeakReference<>(host); this.ownerBg = ownerBg; this.drawable = d; this.origColor = startColor;
            d.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            for (int i = 0; i < 3; i++) fromStops[i] = toStops[i] = startColor;
        }
        @Override public Drawable getOwnerBackground() { return ownerBg; }
        private void sample(ThemeColors t, int[] out) {
            if (!t.bgEnabled) { out[0] = out[1] = out[2] = origColor; return; }
            View host = hostRef.get();
            if (host != null && host.isAttachedToWindow() && host.getHeight() > 0) {
                View root = host.getRootView();
                int winH = root != null && root.getHeight() > 0 ? root.getHeight() : host.getHeight();
                host.getLocationInWindow(loc);
                out[0] = sampleGradientStop(t.top, t.mid, t.bottom, loc[1] / (float) winH);
                out[1] = sampleGradientStop(t.top, t.mid, t.bottom, (loc[1] + host.getHeight() * 0.5f) / (float) winH);
                out[2] = sampleGradientStop(t.top, t.mid, t.bottom, (loc[1] + host.getHeight()) / (float) winH);
            } else { out[0] = t.top; out[1] = t.mid; out[2] = t.bottom; }
        }
        @Override public void beginTransition(ThemeColors t) { float p = clamp01(progress); for (int i = 0; i < 3; i++) fromStops[i] = WidgetPaletteExtractor.lerpArgb(fromStops[i], toStops[i], p); sample(t, toStops); progress = 0f; }
        @Override public void snapTo(ThemeColors t) { sample(t, toStops); for (int i = 0; i < 3; i++) fromStops[i] = curStops[i] = toStops[i]; progress = 1f; drawable.setColors(new int[]{toStops[0], toStops[1], toStops[2]}); }
        @Override public void applyProgress(float f) { progress = clamp01(f); for (int i = 0; i < 3; i++) curStops[i] = WidgetPaletteExtractor.lerpArgb(fromStops[i], toStops[i], progress); drawable.setColors(curStops); }
    }

    private interface AccentTarget {
        void apply(int accentArgb, boolean enabled);
    }

    private static final class AccentBgTarget implements AccentTarget {
        final Drawable inner; final int origColor;
        AccentBgTarget(Drawable inner, int origColor) { this.inner = inner; this.origColor = origColor; }
        @Override public void apply(int accentArgb, boolean enabled) {
            int col = enabled ? accentArgb : origColor;
            if (inner instanceof ColorDrawable) ((ColorDrawable) inner).setColor(col);
            else if (inner instanceof GradientDrawable) ((GradientDrawable) inner).setColor(col);
        }
    }

    private static final class AccentTextTarget implements AccentTarget {
        final WeakReference<TextView> ref; final int origColor; int lastApplied;
        AccentTextTarget(TextView tv, int origColor) { this.ref = new WeakReference<>(tv); this.origColor = origColor; this.lastApplied = origColor; }
        @Override public void apply(int accentArgb, boolean enabled) {
            TextView tv = ref.get();
            if (tv == null) return;
            int cur = tv.getCurrentTextColor();
            if (cur != lastApplied && !isAccentMatch(cur)) return;
            lastApplied = enabled ? accentArgb : origColor;
            tv.setTextColor(lastApplied);
        }
    }

    private static final class AccentImageTintTarget implements AccentTarget {
        final WeakReference<ImageView> ref;
        final ColorStateList origTint;
        int lastApplied;

        AccentImageTintTarget(ImageView iv, ColorStateList origTint) {
            this.ref = new WeakReference<>(iv);
            this.origTint = origTint;
            this.lastApplied = origTint.getDefaultColor();
        }

        @Override
        public void apply(int accentArgb, boolean enabled) {
            ImageView iv = ref.get();
            if (iv == null) return;
            ColorStateList cur = iv.getImageTintList();
            if (cur == null || cur.isStateful()) return;
            int curCol = cur.getDefaultColor();
            if (curCol != lastApplied && !isAccentMatch(curCol)) return;
            if (enabled) {
                lastApplied = accentArgb;
                iv.setImageTintList(ColorStateList.valueOf(accentArgb));
            } else {
                lastApplied = origTint.getDefaultColor();
                iv.setImageTintList(origTint);
            }
        }
    }

    private static final class AccentProgressTarget implements AccentTarget {
        final WeakReference<ProgressBar> ref; final ColorStateList origProg, origThumb;
        AccentProgressTarget(ProgressBar pb, ColorStateList origProg, ColorStateList origThumb) {
            this.ref = new WeakReference<>(pb); this.origProg = origProg; this.origThumb = origThumb;
        }
        @Override public void apply(int accentArgb, boolean enabled) {
            ProgressBar pb = ref.get();
            if (pb == null) return;
            ColorStateList csl = enabled ? ColorStateList.valueOf(accentArgb) : null;
            if (origProg != null) pb.setProgressTintList(enabled ? csl : origProg);
            if (origThumb != null && pb instanceof SeekBar) ((SeekBar) pb).setThumbTintList(enabled ? csl : origThumb);
        }
    }

    private static final class AccentCompoundTarget implements AccentTarget {
        final WeakReference<CompoundButton> ref; final ColorStateList origTint;
        AccentCompoundTarget(CompoundButton cb, ColorStateList origTint) { this.ref = new WeakReference<>(cb); this.origTint = origTint; }
        @Override public void apply(int accentArgb, boolean enabled) {
            CompoundButton cb = ref.get();
            if (cb == null) return;
            cb.setButtonTintList(enabled ? ColorStateList.valueOf(accentArgb) : origTint);
        }
    }

    // ---- Shared View-tree binding ----

    private static void scanViewTree(View root, int containerW, int screenH, float density,
                                     ThemeColors target, boolean bindAtInitialColors, boolean isDialog,
                                     ThemeConfig.Snapshot cfg,
                                     WeakHashMap<View, ManagedTarget> targets,
                                     WeakHashMap<View, AccentTarget> accentTargets,
                                     int[] tmpLoc) {
        if (root == null) return;
        scanNode(root, root.getResources(), containerW, screenH, density, target, bindAtInitialColors,
                isDialog, cfg, targets, accentTargets, tmpLoc, 0);
    }

    private static void scanNode(View view, Resources res, int containerW, int screenH, float density,
                                 ThemeColors target, boolean bindAtInitialColors, boolean isDialog,
                                 ThemeConfig.Snapshot cfg,
                                 WeakHashMap<View, ManagedTarget> targets,
                                 WeakHashMap<View, AccentTarget> accentTargets,
                                 int[] tmpLoc, int depth) {
        if (view == null || depth > MAX_TREE_DEPTH) return;
        if (view.getClass().getName().startsWith("nl.johninnl.soundcloud.")) return;

        if (view instanceof TextView) CustomFontManager.applyToViewTree(view);

        String entryName = getEntryNameCached(res, view.getId());
        boolean isSettingsRow = SETTINGS_ROW_TAG.equals(view.getTag());
        boolean forceBind = isSettingsRow || isExactScToolbar(view) || isExactSheetGap(entryName);

        ManagedTarget existing = targets.get(view);
        Drawable bg = view.getBackground();
        if (existing != null && bg == existing.getOwnerBackground()) {
            // Already managed.
        } else if (bg != null || forceBind) {
            tryBindView(view, bg, entryName, isSettingsRow, containerW, screenH, density,
                    target, bindAtInitialColors, isDialog, cfg, targets, accentTargets, tmpLoc);
        }

        if (cfg.accentViews && !accentTargets.containsKey(view) && !isAccentBlacklisted(entryName)) {
            tryBindClassicAccent(view, target, accentTargets);
        }

        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            int count = vg.getChildCount();
            for (int i = 0; i < count; i++) {
                scanNode(vg.getChildAt(i), res, containerW, screenH, density, target,
                        bindAtInitialColors, isDialog, cfg, targets, accentTargets, tmpLoc, depth + 1);
            }
        }
    }

    private static void tryBindClassicAccent(View view, ThemeColors target, WeakHashMap<View, AccentTarget> out) {
        if (view instanceof TextView) {
            TextView tv = (TextView) view;
            int col = tv.getCurrentTextColor();
            if (isAccentMatch(col)) {
                AccentTextTarget t = new AccentTextTarget(tv, col);
                t.apply(target.accent, target.accentEnabled);
                out.put(view, t);
            }
        } else if (view instanceof ImageView) {
            ImageView iv = (ImageView) view;
            ColorStateList tint = iv.getImageTintList();
            // Stateful lists (liked/unliked selectors) must not be flattened.
            if (tint != null && !tint.isStateful() && isAccentMatch(tint.getDefaultColor())) {
                AccentImageTintTarget t = new AccentImageTintTarget(iv, tint);
                t.apply(target.accent, target.accentEnabled);
                out.put(view, t);
            }
        } else if (view instanceof ProgressBar) {
            ProgressBar pb = (ProgressBar) view;
            ColorStateList pTint = pb.getProgressTintList();
            ColorStateList tTint = (pb instanceof SeekBar) ? ((SeekBar) pb).getThumbTintList() : null;
            boolean pMatch = pTint != null && isAccentMatch(pTint.getDefaultColor());
            boolean tMatch = tTint != null && isAccentMatch(tTint.getDefaultColor());
            if (pMatch || tMatch) {
                AccentProgressTarget t = new AccentProgressTarget(pb, pMatch ? pTint : null, tMatch ? tTint : null);
                t.apply(target.accent, target.accentEnabled);
                out.put(view, t);
            }
        } else if (view instanceof CompoundButton) {
            CompoundButton cb = (CompoundButton) view;
            ColorStateList bt = cb.getButtonTintList();
            if (bt != null && isAccentMatch(bt.getDefaultColor())) {
                AccentCompoundTarget t = new AccentCompoundTarget(cb, bt);
                t.apply(target.accent, target.accentEnabled);
                out.put(view, t);
            }
        }
    }

    private static void bindForcedSurface(View view, ThemeColors target, boolean bindAtInitialColors,
                                          WeakHashMap<View, ManagedTarget> targets) {
        ManagedTarget existing = targets.get(view);
        if (existing != null && view.getBackground() == existing.getOwnerBackground()) return;
        Drawable origBg = view.getBackground();
        int seed = target.isDark ? primaryDarkBgArgb : primaryLightSurfaceArgb;
        ColorDrawable cd = new ColorDrawable(bindAtInitialColors ? seed : (target.bgEnabled ? target.composeSurface : seed));
        view.setBackground(cd);
        SolidTarget st = new SolidTarget(cd, cd, origBg, ROLE_TOP_BAR, seed);
        if (!bindAtInitialColors) st.snapTo(target);
        targets.put(view, st);
    }

    private static void tryBindView(View view, Drawable bg, String entryName, boolean isSettingsRow,
                                    int containerW, int screenH, float density, ThemeColors target,
                                    boolean bindAtInitialColors, boolean isDialog, ThemeConfig.Snapshot cfg,
                                    WeakHashMap<View, ManagedTarget> targets,
                                    WeakHashMap<View, AccentTarget> accentTargets,
                                    int[] tmpLoc) {
        if (isSettingsRow) {
            SEEN_SETTINGS_ROOTS.put(view, Boolean.TRUE);
            bindForcedSurface(view, target, bindAtInitialColors, targets);
            return;
        }
        if (bg instanceof WindowSpaceGradientDrawable) {
            WindowSpaceGradientDrawable wgd = (WindowSpaceGradientDrawable) bg;
            if (!bindAtInitialColors && !targets.containsKey(view)) wgd.snapTo(target.top, target.mid, target.bottom);
            targets.put(view, new GradientTarget(bg, wgd, target.isDark ? primaryDarkBgArgb : primaryLightSurfaceArgb));
            return;
        }
        if (isExactScToolbar(view) || "context_view_divider".equals(entryName)) {
            bindForcedSurface(view, target, bindAtInitialColors, targets);
            return;
        }
        if ("fullscreentrackbottommenu".equals(entryName) && resolveBgSlot(bg) == null) {
            bindForcedSurface(view, target, bindAtInitialColors, targets);
            return;
        }
        if (bg == null) return;

        // Solid accent-colored buttons / badges (never touch ImageView artwork!).
        if (cfg.accentViews && !(view instanceof ImageView) && !isAccentBlacklisted(entryName) && !accentTargets.containsKey(view)) {
            BgSlot rawAcc = resolveBgSlot(bg);
            if (rawAcc != null) {
                int c = 0;
                if (rawAcc.inner instanceof ColorDrawable) c = ((ColorDrawable) rawAcc.inner).getColor();
                else if (rawAcc.inner instanceof GradientDrawable) {
                    ColorStateList csl = ((GradientDrawable) rawAcc.inner).getColor();
                    if (csl != null) c = csl.getDefaultColor();
                }
                if (c != 0 && isAccentMatch(c)) {
                    Drawable mut = bg.mutate();
                    if (mut != bg) view.setBackground(mut);
                    BgSlot mSlot = resolveBgSlot(mut);
                    if (mSlot != null) {
                        AccentBgTarget abt = new AccentBgTarget(mSlot.inner, c);
                        abt.apply(target.accent, target.accentEnabled);
                        accentTargets.put(view, abt);
                    }
                    return;
                }
            }
        }

        if (view instanceof ImageView || view instanceof TextView || view instanceof ProgressBar) return;
        if (CLS_SEARCH_BAR_VIEW.equals(view.getClass().getName()) || isBlacklistedName(entryName)) return;

        int role = classifyRole(view, entryName, containerW, screenH, density, isDialog, tmpLoc);
        if (role == ROLE_NONE) return;

        BgSlot rawSlot = resolveBgSlot(bg);
        if (rawSlot == null) return;

        int origColor;
        if (rawSlot.inner instanceof ColorDrawable) {
            origColor = ((ColorDrawable) rawSlot.inner).getColor();
            if (!isColorMatch(origColor, role, target.isDark)) return;
        } else {
            GradientDrawable gd = (GradientDrawable) rawSlot.inner;
            if (gd.getShape() != GradientDrawable.RECTANGLE) return;
            ColorStateList csl = gd.getColor();
            if (csl != null) {
                origColor = csl.getDefaultColor();
                if (!isColorMatch(origColor, role, target.isDark)) return;
            } else {
                int[] cols = gd.getColors();
                if (cols == null || cols.length == 0) return;
                for (int c : cols) if (!isColorMatch(c, role, target.isDark)) return;
                origColor = cols[0];
            }
        }

        Drawable mutatedOwner = bg.mutate();
        if (mutatedOwner != bg) view.setBackground(mutatedOwner);
        BgSlot slot = resolveBgSlot(mutatedOwner);
        if (slot == null) return;

        if (role == ROLE_DIVIDER) {
            DividerTarget dt = new DividerTarget(mutatedOwner, slot.inner, origColor);
            if (!bindAtInitialColors) dt.snapTo(target);
            targets.put(view, dt);
            return;
        }

        boolean useWindowGradient = !isDialog && (role == ROLE_FULL_GRADIENT || (role == ROLE_BOTTOM_BAR && !target.isAmoledBottom));
        if (slot.inner instanceof ColorDrawable) {
            if (useWindowGradient) {
                WindowSpaceGradientDrawable wgd = (bindAtInitialColors || !target.bgEnabled)
                        ? new WindowSpaceGradientDrawable(view, false, origColor, origColor, origColor)
                        : new WindowSpaceGradientDrawable(view, false, target.top, target.mid, target.bottom);
                replaceSlotDrawable(view, slot, wgd);
                targets.put(view, new GradientTarget(slot.parent == null ? wgd : mutatedOwner, wgd, origColor));
            } else {
                SolidTarget st = new SolidTarget(mutatedOwner, slot.inner, mutatedOwner, role, origColor);
                if (!bindAtInitialColors) st.snapTo(target);
                targets.put(view, st);
            }
            return;
        }

        GradientDrawable gd = (GradientDrawable) slot.inner;
        if (useWindowGradient) {
            if (hasRoundedCorners(gd)) {
                RoundedGradientTarget rt = new RoundedGradientTarget(view, mutatedOwner, gd, origColor);
                if (!bindAtInitialColors) rt.snapTo(target);
                targets.put(view, rt);
            } else {
                WindowSpaceGradientDrawable wgd = (bindAtInitialColors || !target.bgEnabled)
                        ? new WindowSpaceGradientDrawable(view, false, origColor, origColor, origColor)
                        : new WindowSpaceGradientDrawable(view, false, target.top, target.mid, target.bottom);
                replaceSlotDrawable(view, slot, wgd);
                targets.put(view, new GradientTarget(slot.parent == null ? wgd : mutatedOwner, wgd, origColor));
            }
        } else {
            SolidTarget st = new SolidTarget(mutatedOwner, gd, mutatedOwner, role, origColor);
            if (!bindAtInitialColors) st.snapTo(target);
            targets.put(view, st);
        }
    }

    private static int classifyRole(View view, String entryName, int containerW, int screenH,
                                    float density, boolean isDialog, int[] tmpLoc) {
        if ("track_page_background".equals(entryName) || "player_track_page".equals(entryName)) return ROLE_FULL_GRADIENT;
        if ("player_bottom_bar".equals(entryName) || "footer_controls".equals(entryName)) return ROLE_BOTTOM_BAR;
        int w = view.getWidth(), h = view.getHeight();
        if (w <= 0 || h <= 0) return ROLE_NONE;
        if (!(view instanceof ViewGroup) && w >= containerW * 0.50f && h >= 1 && h <= Math.max(4, Math.round(2.5f * density))) return ROLE_DIVIDER;

        String viewCls = view.getClass().getName();
        if (!isDialog && (viewCls.endsWith(".RailTabBar") || viewCls.contains("NavigationRail")) && h >= screenH * 0.50f) return ROLE_FULL_GRADIENT;
        if (isDialog) {
            if ("fullscreentrackbottommenu".equals(entryName)) return ROLE_TOP_BAR;
            return (w >= containerW * 0.60f && h >= 28f * density) ? ROLE_CARD : ROLE_NONE;
        }
        if (w >= containerW * 0.80f && h >= screenH * 0.45f) return ROLE_FULL_GRADIENT;

        ViewParent parent = view.getParent();
        String parentCls = parent != null ? parent.getClass().getName() : "";
        boolean inList = parentCls.contains("RecyclerView") || parentCls.contains("ListView") || parentCls.contains("Lazy");
        boolean isHeader = entryName.contains("toolbar") || entryName.contains("app_bar") || entryName.contains("appbar")
                || entryName.contains("header") || entryName.contains("top_bar") || entryName.contains("topbar")
                || entryName.contains("action_bar") || entryName.contains("status_bar")
                || viewCls.contains("Toolbar") || viewCls.contains("AppBar") || viewCls.contains("CollapsingToolbar") || viewCls.contains("ActionBar");
        if (!inList && isHeader && w >= containerW * 0.70f && h >= 1 && h < screenH * 0.48f) return ROLE_TOP_BAR;
        if (!inList && w >= containerW * 0.80f && h >= 1 && h <= Math.round(screenH * 0.42f)) {
            view.getLocationInWindow(tmpLoc);
            if (tmpLoc[1] <= screenH * 0.22f) return ROLE_TOP_BAR;
            if (h >= 40f * density && h <= 145f * density && tmpLoc[1] + h >= screenH * 0.72f) return ROLE_BOTTOM_BAR;
        }
        return (w >= containerW * 0.60f && h >= 48f * density && h < screenH * 0.45f) ? ROLE_CARD : ROLE_NONE;
    }

    // ---- Dialog holder ----

    private static final class DialogThemeHolder implements View.OnAttachStateChangeListener {
        final WeakReference<View> decorRef;
        final WeakHashMap<View, ManagedTarget> targets = new WeakHashMap<>();
        final WeakHashMap<View, AccentTarget> accentTargets = new WeakHashMap<>();
        final int[] tmpLoc = new int[2];
        boolean observerAttached, scanScheduled, scanning;
        long lastScanMs;

        final Runnable scanRunnable = new Runnable() {
            @Override public void run() {
                scanScheduled = false;
                if (scanning) return;
                View decor = decorRef.get();
                if (decor == null || !decor.isAttachedToWindow()) return;
                ThemeConfig.Snapshot cfg = ThemeConfig.get();
                scanning = true;
                lastScanMs = SystemClock.uptimeMillis();
                try {
                    scanAndSnap(deriveThemeColors(decor.getContext(), resolveEffectivePalette(cfg),
                            isDarkTheme(decor.getContext()), cfg, false), cfg);
                } finally { scanning = false; }
            }
        };

        final ViewTreeObserver.OnGlobalLayoutListener layoutListener = () -> {
            if (scanning || scanScheduled) return;
            long elapsed = SystemClock.uptimeMillis() - lastScanMs;
            if (elapsed >= LAYOUT_SCAN_DEBOUNCE_MS) scanRunnable.run();
            else { scanScheduled = true; MAIN.postDelayed(scanRunnable, LAYOUT_SCAN_DEBOUNCE_MS - elapsed); }
        };

        DialogThemeHolder(View decor) { this.decorRef = new WeakReference<>(decor); }

        void attachObserver() {
            if (observerAttached) return;
            View decor = decorRef.get();
            if (decor == null) return;
            ViewTreeObserver vto = decor.getViewTreeObserver();
            if (vto != null && vto.isAlive()) { vto.addOnGlobalLayoutListener(layoutListener); observerAttached = true; }
        }

        void scanAndSnap(ThemeColors colors, ThemeConfig.Snapshot cfg) {
            View decor = decorRef.get();
            if (decor == null || !decor.isAttachedToWindow()) return;
            DisplayMetrics dm = decor.getResources().getDisplayMetrics();
            if (dm == null) return;
            int cw = decor.getWidth() > 0 ? decor.getWidth() : dm.widthPixels;
            if (cfg.tintDialogs || cfg.accentViews) {
                scanViewTree(decor, cw, dm.heightPixels, dm.density, colors, false, true, cfg, targets, accentTargets, tmpLoc);
            }
            for (ManagedTarget t : targets.values()) t.snapTo(colors);
            for (AccentTarget a : accentTargets.values()) a.apply(colors.accent, colors.accentEnabled && cfg.accentViews);
        }

        void beginTransition(ThemeColors next) {
            Iterator<Map.Entry<View, ManagedTarget>> it = targets.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<View, ManagedTarget> e = it.next();
                if (e.getKey() == null || e.getKey().getBackground() != e.getValue().getOwnerBackground()) it.remove();
                else e.getValue().beginTransition(next);
            }
        }

        void applyProgress(float f, int accentArgb, boolean accOn) {
            for (Map.Entry<View, ManagedTarget> e : targets.entrySet()) {
                if (e.getKey() != null && e.getKey().getBackground() == e.getValue().getOwnerBackground()) e.getValue().applyProgress(f);
            }
            for (AccentTarget a : accentTargets.values()) a.apply(accentArgb, accOn);
        }

        @Override public void onViewAttachedToWindow(View v) {}
        @Override public void onViewDetachedFromWindow(View v) {
            MAIN.removeCallbacks(scanRunnable); scanScheduled = false;
            if (observerAttached) {
                ViewTreeObserver vto = v.getViewTreeObserver();
                if (vto != null && vto.isAlive()) vto.removeOnGlobalLayoutListener(layoutListener);
                observerAttached = false;
            }
            v.removeOnAttachStateChangeListener(this);
            targets.clear(); accentTargets.clear(); DIALOG_HOLDERS.remove(v);
        }
    }

    // ---- Activity holder ----

    private static final class ActivityThemeHolder {
        final WeakReference<Activity> activityRef;
        final WeakHashMap<View, ManagedTarget> targets = new WeakHashMap<>();
        final WeakHashMap<View, AccentTarget> accentTargets = new WeakHashMap<>();
        final int[] tmpLoc = new int[2];

        WindowSpaceGradientDrawable windowBg;
        Drawable origWindowBg;
        boolean observerAttached, scanScheduled, scanning, currentIsDark = true;
        boolean ownsStatusBar, ownsNavBar;
        int origStatusColor, origNavColor, fromStatusColor, toStatusColor, fromNavColor, toNavColor;
        float barProgress = 1f;
        long lastScanMs;
        ThemeColors activeColors;

        final Runnable scanRunnable = new Runnable() {
            @Override public void run() {
                scanScheduled = false;
                if (scanning || activeColors == null) return;
                Activity activity = activityRef.get();
                if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
                ThemeConfig.Snapshot cfg = ThemeConfig.get();
                boolean isDark = isDarkTheme(activity);
                activeIsDark = isDark;
                scanning = true;
                lastScanMs = SystemClock.uptimeMillis();
                try {
                    if (isDark != currentIsDark) {
                        applyImmediately(resolveEffectivePalette(cfg), cfg);
                        return;
                    }
                    scanAndBindViews(activity, activeColors, cfg, false);
                } finally { scanning = false; }
            }
        };

        final ViewTreeObserver.OnGlobalLayoutListener layoutListener = new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                if (scanning || activeColors == null) return;
                // Bypass debounce immediately if the Patch settings row just mounted (prevents 1-frame black flash!).
                Activity activity = activityRef.get();
                if (activity != null && activity.getWindow() != null) {
                    View decor = activity.getWindow().getDecorView();
                    View sr = decor != null ? decor.findViewWithTag(SETTINGS_ROW_TAG) : null;
                    if (sr != null && !SEEN_SETTINGS_ROOTS.containsKey(sr)) {
                        MAIN.removeCallbacks(scanRunnable);
                        scanScheduled = false;
                        scanRunnable.run();
                        return;
                    }
                }
                if (scanScheduled) return;
                long elapsed = SystemClock.uptimeMillis() - lastScanMs;
                if (elapsed >= LAYOUT_SCAN_DEBOUNCE_MS) scanRunnable.run();
                else { scanScheduled = true; MAIN.postDelayed(scanRunnable, LAYOUT_SCAN_DEBOUNCE_MS - elapsed); }
            }
        };

        ActivityThemeHolder(Activity activity) {
            this.activityRef = new WeakReference<>(activity);
            this.currentIsDark = isDarkTheme(activity);
        }

        void attachObserver() {
            if (observerAttached) return;
            Activity activity = activityRef.get();
            if (activity == null || activity.getWindow() == null) return;
            View decor = activity.getWindow().getDecorView();
            if (decor == null) return;
            ViewTreeObserver vto = decor.getViewTreeObserver();
            if (vto != null && vto.isAlive()) { vto.addOnGlobalLayoutListener(layoutListener); observerAttached = true; }
        }

        void cancelPendingScan() { MAIN.removeCallbacks(scanRunnable); scanScheduled = false; }

        void dispose() {
            cancelPendingScan();
            Activity activity = activityRef.get();
            if (activity != null && activity.getWindow() != null) {
                View decor = activity.getWindow().getDecorView();
                if (decor != null && observerAttached) {
                    ViewTreeObserver vto = decor.getViewTreeObserver();
                    if (vto != null && vto.isAlive()) vto.removeOnGlobalLayoutListener(layoutListener);
                }
            }
            observerAttached = false; targets.clear(); accentTargets.clear(); windowBg = null;
        }

        void applyImmediately(WidgetPaletteExtractor.PaletteColors palette, ThemeConfig.Snapshot cfg) {
            Activity activity = activityRef.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            boolean isDark = isDarkTheme(activity);
            activeIsDark = isDark;
            if (isDark != currentIsDark) { targets.clear(); accentTargets.clear(); currentIsDark = isDark; }

            ThemeColors colors = deriveThemeColors(activity, palette, isDark, cfg, false);
            activeColors = colors;
            snapComposeColors(colors, cfg);

            syncWindowBackground(activity, colors, false);
            captureSystemBars(activity.getWindow(), colors, cfg, false);
            applySystemBarProgress(activity.getWindow(), cfg, 1f);

            scanAndBindViews(activity, colors, cfg, false);
            for (ManagedTarget t : targets.values()) t.snapTo(colors);
            for (AccentTarget a : accentTargets.values()) a.apply(colors.accent, colors.accentEnabled && cfg.accentViews);
            for (DialogThemeHolder dh : DIALOG_HOLDERS.values()) if (dh != null) dh.scanAndSnap(colors, cfg);
        }

        void animateTo(WidgetPaletteExtractor.PaletteColors palette, ThemeConfig.Snapshot cfg, int durationMs) {
            Activity activity = activityRef.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            boolean isDark = isDarkTheme(activity);
            activeIsDark = isDark;
            if (isDark != currentIsDark) { targets.clear(); accentTargets.clear(); currentIsDark = isDark; }

            ThemeColors next = deriveThemeColors(activity, palette, isDark, cfg, false);
            boolean firstApply = (activeColors == null);
            activeColors = next;

            beginComposeTransition(next, cfg, firstApply);
            syncWindowBackground(activity, next, firstApply);
            captureSystemBars(activity.getWindow(), next, cfg, firstApply);
            scanAndBindViews(activity, next, cfg, firstApply);

            Iterator<Map.Entry<View, ManagedTarget>> it = targets.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<View, ManagedTarget> e = it.next();
                if (e.getKey() == null || e.getKey().getBackground() != e.getValue().getOwnerBackground()) it.remove();
                else e.getValue().beginTransition(next);
            }
            for (DialogThemeHolder dh : DIALOG_HOLDERS.values()) if (dh != null) dh.beginTransition(next);

            startAnimator(this, cfg, Math.max(100, durationMs));
        }

        private void syncWindowBackground(Activity activity, ThemeColors target, boolean bindFromExisting) {
            Window window = activity.getWindow();
            if (window == null) return;
            View decor = window.getDecorView();
            if (!target.bgEnabled) {
                if (origWindowBg != null && windowBg != null && decor != null && decor.getBackground() == windowBg) {
                    window.setBackgroundDrawable(origWindowBg);
                }
                return;
            }
            if (windowBg != null && decor != null && decor.getBackground() == windowBg) {
                if (bindFromExisting) windowBg.beginTransition(target.top, target.mid, target.bottom);
                else windowBg.snapTo(target.top, target.mid, target.bottom);
                return;
            }
            if (origWindowBg == null && decor != null) origWindowBg = decor.getBackground();
            int seed = target.isDark ? primaryDarkBgArgb : primaryLightSurfaceArgb;
            if (bindFromExisting && decor != null && decor.getBackground() != null) {
                BgSlot slot = resolveBgSlot(decor.getBackground());
                if (slot != null && slot.inner instanceof ColorDrawable) seed = ((ColorDrawable) slot.inner).getColor();
            }
            windowBg = bindFromExisting
                    ? new WindowSpaceGradientDrawable(decor, true, seed, seed, seed)
                    : new WindowSpaceGradientDrawable(decor, true, target.top, target.mid, target.bottom);
            if (decor != null && decor.getWidth() > 0 && decor.getHeight() > 0) windowBg.setBounds(0, 0, decor.getWidth(), decor.getHeight());
            window.setBackgroundDrawable(windowBg);
            if (bindFromExisting) windowBg.beginTransition(target.top, target.mid, target.bottom);
        }

        @SuppressWarnings("deprecation")
        private void captureSystemBars(Window window, ThemeColors target, ThemeConfig.Snapshot cfg, boolean bindFromExisting) {
            if (window == null) return;
            if (Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false);
            if (Build.VERSION.SDK_INT >= 35) return;

            int curStatus = window.getStatusBarColor();
            if (!ownsStatusBar && Color.alpha(curStatus) >= 240) { ownsStatusBar = true; origStatusColor = curStatus; }
            if (ownsStatusBar) {
                fromStatusColor = bindFromExisting ? curStatus : WidgetPaletteExtractor.lerpArgb(fromStatusColor, toStatusColor, barProgress);
                toStatusColor = (target.bgEnabled && cfg.tintSystemBars) ? target.composeSurface : origStatusColor;
            }
            int curNav = window.getNavigationBarColor();
            if (!ownsNavBar && Color.alpha(curNav) >= 240) { ownsNavBar = true; origNavColor = curNav; }
            if (ownsNavBar) {
                fromNavColor = bindFromExisting ? curNav : WidgetPaletteExtractor.lerpArgb(fromNavColor, toNavColor, barProgress);
                toNavColor = (target.bgEnabled && cfg.tintSystemBars) ? target.bottomBar : origNavColor;
            }
            barProgress = bindFromExisting ? 0f : 1f;
        }

        @SuppressWarnings("deprecation")
        private void applySystemBarProgress(Window window, ThemeConfig.Snapshot cfg, float fraction) {
            if (window == null || Build.VERSION.SDK_INT >= 35) return;
            barProgress = clamp01(fraction);
            if (ownsStatusBar) window.setStatusBarColor(WidgetPaletteExtractor.lerpArgb(fromStatusColor, toStatusColor, barProgress));
            if (ownsNavBar) window.setNavigationBarColor(WidgetPaletteExtractor.lerpArgb(fromNavColor, toNavColor, barProgress));
        }

        void applyProgress(ThemeConfig.Snapshot cfg, float fraction) {
            Activity activity = activityRef.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            float clamped = clamp01(fraction);
            if (windowBg != null && activeColors != null && activeColors.bgEnabled) windowBg.setProgress(clamped);
            applySystemBarProgress(activity.getWindow(), cfg, clamped);
            for (Map.Entry<View, ManagedTarget> e : targets.entrySet()) {
                if (e.getKey() != null && e.getKey().getBackground() == e.getValue().getOwnerBackground()) e.getValue().applyProgress(clamped);
            }
            int curAcc = WidgetPaletteExtractor.lerpArgb(fromComposeAccent, toComposeAccent, clamped);
            boolean accOn = activeColors != null && activeColors.accentEnabled && cfg.accentViews;
            for (AccentTarget a : accentTargets.values()) a.apply(curAcc, accOn);
            for (DialogThemeHolder dh : DIALOG_HOLDERS.values()) if (dh != null) dh.applyProgress(clamped, curAcc, accOn);
            writeComposeColors(clamped, clamped >= 1f || clamped <= 0f);
        }

        private void scanAndBindViews(Activity activity, ThemeColors target, ThemeConfig.Snapshot cfg, boolean bindAtInitialColors) {
            View content = activity.findViewById(android.R.id.content);
            if (content == null) return;
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            if (dm == null || dm.widthPixels <= 0 || dm.heightPixels <= 0) return;
            scanViewTree(content, dm.widthPixels, dm.heightPixels, dm.density, target, bindAtInitialColors, false, cfg, targets, accentTargets, tmpLoc);
        }
    }

    private static void startAnimator(final ActivityThemeHolder holder, final ThemeConfig.Snapshot cfg, int durationMs) {
        if (activeAnimator != null) { activeAnimator.cancel(); activeAnimator = null; }
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(Math.max(100, durationMs));
        animator.setInterpolator(EASE_OUT_CUBIC);
        animator.addUpdateListener(anim -> {
            Object val = anim.getAnimatedValue();
            holder.applyProgress(cfg, val instanceof Float ? (Float) val : 1f);
        });
        activeAnimator = animator;
        animator.start();
    }
}