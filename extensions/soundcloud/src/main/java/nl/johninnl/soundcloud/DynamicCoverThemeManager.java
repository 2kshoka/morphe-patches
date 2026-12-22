package nl.johninnl.soundcloud;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.BlendMode;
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
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dynamically themes SoundCloud View hierarchies and Jetpack Compose full-screen Canvas
 * backgrounds with smooth cover-art gradients. Pure Android SDK (no androidx imports).
 */
@SuppressWarnings("unused")
public final class DynamicCoverThemeManager {

    private static final String TAG = "DynamicCoverTheme";

    private static final String STYLE_FULL = "full";
    private static final String STYLE_AMOLED = "amoled";
    private static final String STYLE_SUBTLE = "subtle";

    private static final int ROLE_NONE = 0;
    private static final int ROLE_FULL_GRADIENT = 1;
    private static final int ROLE_TOP_BAR = 2;
    private static final int ROLE_BOTTOM_BAR = 3;
    private static final int ROLE_CARD = 4;

    private static final long LAYOUT_SCAN_DEBOUNCE_MS = 220L;
    private static final int MAX_TREE_DEPTH = 48;

    private static final String[] BLACKLIST_TOKENS = {
            "artwork", "waveform", "scrim", "overlay", "badge", "avatar",
            "button", "btn", "play_control", "seek", "slider", "progress",
            "divider", "icon", "qr", "tooltip", "snackbar", "toast",
            "shimmer", "indicator", "thumb"
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);
    private static final WeakHashMap<Activity, ActivityThemeHolder> HOLDERS = new WeakHashMap<>();
    private static final SparseArray<String> ENTRY_NAME_CACHE = new SparseArray<>();
    private static final PathInterpolator EASE_OUT_CUBIC = new PathInterpolator(0.22f, 1f, 0.36f, 1f);

    // Pre-allocated paints & shader cache for zero-allocation Compose Canvas.drawRect crossfades.
    private static final Paint GRAD_FROM_PAINT = new Paint(Paint.DITHER_FLAG);
    private static final Paint GRAD_TO_PAINT = new Paint(Paint.DITHER_FLAG);
    static {
        GRAD_FROM_PAINT.setStyle(Paint.Style.FILL);
        GRAD_TO_PAINT.setStyle(Paint.Style.FILL);
    }

    private static volatile boolean enabledCached;
    private static volatile boolean hasComposeGradient;
    private static volatile boolean activeIsDark = true;
    private static volatile int activeScreenW;
    private static volatile int activeScreenH;

    private static final int[] gradFromStops = new int[]{0xFF000000, 0xFF000000, 0xFF000000};
    private static final int[] gradToStops = new int[]{0xFF000000, 0xFF000000, 0xFF000000};
    private static float gradProgress = 1f;
    private static int lastSeenComposeBgColor = 0xFF000000;
    private static boolean hasSeenComposeBgColor;
    private static boolean loggedComposeReplaceForCurrentTransition;

    private static LinearGradient gradFromShader;
    private static LinearGradient gradToShader;
    private static float gradShaderTop = Float.NaN;
    private static float gradShaderH = Float.NaN;
    private static int gradBuiltFrom0, gradBuiltFrom1, gradBuiltFrom2;
    private static int gradBuiltTo0, gradBuiltTo1, gradBuiltTo2;

    private static volatile WeakReference<Activity> resumedActivityRef;
    private static volatile WidgetPaletteExtractor.PaletteColors latestPalette;

    private static ValueAnimator activeAnimator;

    private DynamicCoverThemeManager() {
    }

    private static final class Api29PaintHelper {
        private Api29PaintHelper() {
        }

        static boolean isSrcOverOrNull(Paint paint) {
            BlendMode bm = paint.getBlendMode();
            return bm == null || bm == BlendMode.SRC_OVER;
        }
    }

    // ---- Patch-time configuration stubs (non-constant bodies prevent D8/R8 folding) ----

    public static boolean isEnabled() {
        return "1".equals(System.getProperty("morphe.dct.enabled", "0"));
    }

    public static String getGradientStyle() {
        return System.getProperty("morphe.dct.style", STYLE_FULL);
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

    // ---- Lifecycle & palette entry points ----

    public static void init(Application app) {
        boolean enabled = isEnabled();
        enabledCached = enabled;
        Log.i(TAG, "init: app=" + (app != null ? app.getClass().getName() : "null")
                + " enabled=" + enabled
                + " style=" + getGradientStyle()
                + " ms=" + getTransitionMs()
                + " light=" + shouldTintLightTheme()
                + " wait=" + shouldWaitForPlayback());
        if (app == null || !enabled) return;
        if (!INITIALIZED.compareAndSet(false, true)) return;

        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
            }

            @Override
            public void onActivityStarted(Activity activity) {
            }

            @Override
            public void onActivityResumed(Activity activity) {
                if (!isEligibleActivity(activity)) return;
                updateScreenMetrics(activity);
                boolean dark = isDarkTheme(activity);
                Log.i(TAG, "resumed: " + activity.getClass().getName()
                        + " dark=" + dark
                        + " hasPalette=" + CoverPaletteTracker.hasExtractedPalette());
                resumedActivityRef = new WeakReference<>(activity);
                ActivityThemeHolder holder = getOrCreateHolder(activity);
                holder.attachObserver();
                WidgetPaletteExtractor.PaletteColors palette = resolveActivePalette();
                if (palette != null) {
                    holder.applyImmediately(palette);
                }
            }

            @Override
            public void onActivityPaused(Activity activity) {
                ActivityThemeHolder holder = HOLDERS.get(activity);
                if (holder != null) {
                    holder.cancelPendingScan();
                }
                Activity cur = resumedActivityRef != null ? resumedActivityRef.get() : null;
                if (cur == activity) {
                    resumedActivityRef = null;
                }
            }

            @Override
            public void onActivityStopped(Activity activity) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
                ActivityThemeHolder holder = HOLDERS.remove(activity);
                if (holder != null) {
                    holder.dispose();
                }
            }
        });
    }

    public static void onPaletteChanged(final WidgetPaletteExtractor.PaletteColors next) {
        if (!enabledCached && !isEnabled()) return;
        enabledCached = true;
        if (next == null) return;
        Log.i(TAG, "onPaletteChanged: primary=#" + Integer.toHexString(next.primaryAccent)
                + " secondary=#" + Integer.toHexString(next.secondaryAccent)
                + " resumed=" + (resumedActivityRef != null && resumedActivityRef.get() != null));
        latestPalette = next;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatchPaletteOnMain(next);
        } else {
            MAIN.post(() -> dispatchPaletteOnMain(next));
        }
    }

    /**
     * Globally hooked on android.graphics.Canvas.drawRect(float, float, float, float, Paint).
     * Replaces only full-screen opaque theme background fills (e.g. Jetpack Compose root Surface)
     * with the active smooth cover-art gradient.
     */
    public static void onDrawRect(Canvas canvas, float left, float top, float right, float bottom, Paint paint) {
        if (canvas == null) return;
        if (!enabledCached
                || paint == null
                || !canvas.isHardwareAccelerated()
                || Looper.myLooper() != Looper.getMainLooper()
                || paint.getStyle() != Paint.Style.FILL
                || paint.getShader() != null
                || paint.getColorFilter() != null
                || paint.getXfermode() != null) {
            canvas.drawRect(left, top, right, bottom, paint);
            return;
        }
        if (Build.VERSION.SDK_INT >= 29 && !Api29PaintHelper.isSrcOverOrNull(paint)) {
            canvas.drawRect(left, top, right, bottom, paint);
            return;
        }

        int color = paint.getColor();
        if (Color.alpha(color) < 240) {
            canvas.drawRect(left, top, right, bottom, paint);
            return;
        }

        int cw = canvas.getWidth();
        int ch = canvas.getHeight();
        float w = right - left;
        float h = bottom - top;
        if (cw <= 0 || ch <= 0 || w < cw * 0.85f || h < ch * 0.50f) {
            canvas.drawRect(left, top, right, bottom, paint);
            return;
        }

        int sw = activeScreenW > 0 ? activeScreenW : cw;
        int sh = activeScreenH > 0 ? activeScreenH : ch;
        if (w * h < (float) sw * (float) sh * 0.42f) {
            canvas.drawRect(left, top, right, bottom, paint);
            return;
        }

        if (!isColorMatch(color, ROLE_FULL_GRADIENT, activeIsDark)) {
            canvas.drawRect(left, top, right, bottom, paint);
            return;
        }

        if (!hasComposeGradient) {
            // Remember the actual initial background color (e.g. custom AMOLED color) for the first crossfade.
            lastSeenComposeBgColor = color;
            hasSeenComposeBgColor = true;
            canvas.drawRect(left, top, right, bottom, paint);
            return;
        }

        if (!loggedComposeReplaceForCurrentTransition) {
            loggedComposeReplaceForCurrentTransition = true;
            Log.i(TAG, "compose drawRect replaced: rect=" + Math.round(w) + "x" + Math.round(h)
                    + " canvas=" + cw + "x" + ch
                    + " orig=#" + Integer.toHexString(color)
                    + " toTop=#" + Integer.toHexString(gradToStops[0]));
        }

        float gradH = Math.max(h, ch);
        if (gradFromShader == null || gradToShader == null
                || gradShaderH != gradH || gradShaderTop != top
                || gradBuiltFrom0 != gradFromStops[0]
                || gradBuiltFrom1 != gradFromStops[1]
                || gradBuiltFrom2 != gradFromStops[2]
                || gradBuiltTo0 != gradToStops[0]
                || gradBuiltTo1 != gradToStops[1]
                || gradBuiltTo2 != gradToStops[2]) {
            gradShaderH = gradH;
            gradShaderTop = top;
            gradBuiltFrom0 = gradFromStops[0];
            gradBuiltFrom1 = gradFromStops[1];
            gradBuiltFrom2 = gradFromStops[2];
            gradBuiltTo0 = gradToStops[0];
            gradBuiltTo1 = gradToStops[1];
            gradBuiltTo2 = gradToStops[2];
            gradFromShader = new LinearGradient(
                    0f, top, 0f, top + gradH,
                    new int[]{gradBuiltFrom0, gradBuiltFrom1, gradBuiltFrom2},
                    null,
                    Shader.TileMode.CLAMP);
            gradToShader = new LinearGradient(
                    0f, top, 0f, top + gradH,
                    new int[]{gradBuiltTo0, gradBuiltTo1, gradBuiltTo2},
                    null,
                    Shader.TileMode.CLAMP);
            GRAD_FROM_PAINT.setShader(gradFromShader);
            GRAD_TO_PAINT.setShader(gradToShader);
        }

        float p = gradProgress;
        if (p >= 1f) {
            GRAD_TO_PAINT.setAlpha(255);
            canvas.drawRect(left, top, right, bottom, GRAD_TO_PAINT);
        } else if (p <= 0f) {
            GRAD_FROM_PAINT.setAlpha(255);
            canvas.drawRect(left, top, right, bottom, GRAD_FROM_PAINT);
        } else {
            GRAD_FROM_PAINT.setAlpha(255);
            canvas.drawRect(left, top, right, bottom, GRAD_FROM_PAINT);
            GRAD_TO_PAINT.setAlpha(Math.round(p * 255f));
            canvas.drawRect(left, top, right, bottom, GRAD_TO_PAINT);
        }
    }

    private static void updateScreenMetrics(Activity activity) {
        if (activity == null) return;
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
            activeScreenW = dm.widthPixels;
            activeScreenH = dm.heightPixels;
        }
    }

    private static void snapComposeGradient(ThemeColors colors) {
        activeIsDark = colors.isDark;
        gradFromStops[0] = colors.top;
        gradFromStops[1] = colors.mid;
        gradFromStops[2] = colors.bottom;
        gradToStops[0] = colors.top;
        gradToStops[1] = colors.mid;
        gradToStops[2] = colors.bottom;
        gradProgress = 1f;
        hasComposeGradient = true;
        loggedComposeReplaceForCurrentTransition = false;
    }

    private static void beginComposeGradientTransition(ThemeColors next, boolean firstApply) {
        activeIsDark = next.isDark;
        if (firstApply || !hasComposeGradient) {
            int seed = hasSeenComposeBgColor
                    ? lastSeenComposeBgColor
                    : (next.isDark ? 0xFF000000 : 0xFFFFFFFF);
            gradFromStops[0] = seed;
            gradFromStops[1] = seed;
            gradFromStops[2] = seed;
        } else {
            float p = Math.max(0f, Math.min(1f, gradProgress));
            gradFromStops[0] = WidgetPaletteExtractor.lerpArgb(gradFromStops[0], gradToStops[0], p);
            gradFromStops[1] = WidgetPaletteExtractor.lerpArgb(gradFromStops[1], gradToStops[1], p);
            gradFromStops[2] = WidgetPaletteExtractor.lerpArgb(gradFromStops[2], gradToStops[2], p);
        }
        gradToStops[0] = next.top;
        gradToStops[1] = next.mid;
        gradToStops[2] = next.bottom;
        gradProgress = 0f;
        hasComposeGradient = true;
        loggedComposeReplaceForCurrentTransition = false;
    }

    private static WidgetPaletteExtractor.PaletteColors resolveActivePalette() {
        if (shouldWaitForPlayback() && !CoverPaletteTracker.hasExtractedPalette()) {
            return null;
        }
        if (latestPalette != null) return latestPalette;
        return CoverPaletteTracker.getTargetPalette();
    }

    private static void dispatchPaletteOnMain(WidgetPaletteExtractor.PaletteColors next) {
        Activity activity = resumedActivityRef != null ? resumedActivityRef.get() : null;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (!isEligibleActivity(activity)) return;

        updateScreenMetrics(activity);
        ActivityThemeHolder holder = getOrCreateHolder(activity);
        holder.attachObserver();
        holder.animateTo(next);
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
        if (activity == null) return false;
        String cls = activity.getClass().getName();
        if (!cls.startsWith("com.soundcloud.")) return false;
        return !isFloatingActivity(activity);
    }

    private static boolean isFloatingActivity(Activity activity) {
        TypedArray ta = null;
        try {
            ta = activity.getTheme().obtainStyledAttributes(new int[]{
                    android.R.attr.windowIsTranslucent,
                    android.R.attr.windowIsFloating
            });
            boolean translucent = ta.getBoolean(0, false);
            boolean floating = ta.getBoolean(1, false);
            if (translucent || floating) {
                Log.i(TAG, "activity attrs: " + activity.getClass().getName()
                        + " translucent=" + translucent + " floating=" + floating);
            }
            return floating;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (ta != null) ta.recycle();
        }
    }

    /** App theme polarity first (android.R.attr.colorBackground), then Configuration.uiMode. */
    private static boolean isDarkTheme(Context ctx) {
        if (ctx != null) {
            try {
                TypedValue tv = new TypedValue();
                if (ctx.getTheme() != null
                        && ctx.getTheme().resolveAttribute(android.R.attr.colorBackground, tv, true)) {
                    int bg = 0;
                    if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                        bg = tv.data;
                    } else if (tv.resourceId != 0) {
                        bg = ctx.getColor(tv.resourceId);
                    }
                    if (bg != 0) {
                        return WidgetPaletteExtractor.relativeLuminance(bg) < 0.35;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (ctx != null && ctx.getResources() != null && ctx.getResources().getConfiguration() != null) {
            int night = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            return night == Configuration.UI_MODE_NIGHT_YES;
        }
        return true;
    }

    // ---- Theme color derivation ----

    private static final class ThemeColors {
        final boolean isDark;
        final int top;
        final int mid;
        final int bottom;
        final int topBar;
        final int bottomBar;
        final int card;

        ThemeColors(boolean isDark, int top, int mid, int bottom, int topBar, int bottomBar, int card) {
            this.isDark = isDark;
            this.top = top;
            this.mid = mid;
            this.bottom = bottom;
            this.topBar = topBar;
            this.bottomBar = bottomBar;
            this.card = card;
        }
    }

    private static ThemeColors deriveThemeColors(WidgetPaletteExtractor.PaletteColors palette, boolean isDark) {
        if (!isDark) {
            int top = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFFF4F5FA, palette.primaryAccent, 0.22f), 0.38f, 0.87f, 0.94f);
            int mid = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFFFAFAFC, palette.secondaryAccent, 0.14f), 0.30f, 0.92f, 0.97f);
            int bottom = 0xFFFFFFFF;
            int topBar = top;
            int bottomBar = WidgetPaletteExtractor.lerpArgb(0xFFFFFFFF, palette.primaryAccent, 0.08f) | 0xFF000000;
            int card = WidgetPaletteExtractor.lerpArgb(0xFFFFFFFF, palette.secondaryAccent, 0.05f) | 0xFF000000;
            return new ThemeColors(false, top, mid, bottom, topBar, bottomBar, card);
        }

        String style = getGradientStyle();
        if (STYLE_AMOLED.equals(style)) {
            int top = clampHsl(WidgetPaletteExtractor.lerpArgb(palette.glassTint, palette.primaryAccent, 0.34f), 0.65f, 0.15f, 0.25f);
            int mid = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF050507, palette.secondaryAccent, 0.16f), 0.50f, 0.05f, 0.11f);
            int bottom = 0xFF000000;
            int topBar = top;
            int bottomBar = 0xFF000000;
            int card = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF0E0E11, palette.primaryAccent, 0.12f), 0.38f, 0.08f, 0.13f);
            return new ThemeColors(true, top, mid, bottom, topBar, bottomBar, card);
        }

        if (STYLE_SUBTLE.equals(style)) {
            int top = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF0E0E12, palette.primaryAccent, 0.18f), 0.45f, 0.09f, 0.15f);
            int mid = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF0A0A0D, palette.secondaryAccent, 0.11f), 0.36f, 0.055f, 0.09f);
            int bottom = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF050507, palette.primaryAccent, 0.05f), 0.30f, 0.025f, 0.05f);
            int topBar = top;
            int bottomBar = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF070709, palette.primaryAccent, 0.07f), 0.30f, 0.03f, 0.065f);
            int card = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF141418, palette.primaryAccent, 0.08f), 0.30f, 0.09f, 0.13f);
            return new ThemeColors(true, top, mid, bottom, topBar, bottomBar, card);
        }

        // Default: STYLE_FULL
        int top = clampHsl(WidgetPaletteExtractor.lerpArgb(palette.glassTint, palette.primaryAccent, 0.36f), 0.68f, 0.17f, 0.28f);
        int mid = clampHsl(WidgetPaletteExtractor.lerpArgb(palette.glassTint, palette.secondaryAccent, 0.24f), 0.56f, 0.10f, 0.18f);
        int bottom = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF070709, palette.secondaryAccent, 0.14f), 0.42f, 0.045f, 0.095f);
        int topBar = top;
        int bottomBar = clampHsl(WidgetPaletteExtractor.lerpArgb(0xFF060608, palette.primaryAccent, 0.14f), 0.40f, 0.04f, 0.08f);
        int card = clampHsl(WidgetPaletteExtractor.lerpArgb(mid, 0xFFFFFFFF, 0.07f), 0.38f, 0.13f, 0.20f);
        return new ThemeColors(true, top, mid, bottom, topBar, bottomBar, card);
    }

    private static int clampHsl(int argb, float maxSat, float minLight, float maxLight) {
        float[] hsl = new float[3];
        rgbToHsl((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, hsl);
        if (hsl[1] > maxSat) hsl[1] = maxSat;
        if (hsl[2] < minLight) hsl[2] = minLight;
        if (hsl[2] > maxLight) hsl[2] = maxLight;
        return hslToRgb(hsl);
    }

    private static void rgbToHsl(int r, int g, int b, float[] out) {
        float rf = r / 255f;
        float gf = g / 255f;
        float bf = b / 255f;
        float max = Math.max(rf, Math.max(gf, bf));
        float min = Math.min(rf, Math.min(gf, bf));
        float d = max - min;
        float l = (max + min) * 0.5f;
        float s;
        float h;
        if (d == 0f) {
            h = 0f;
            s = 0f;
        } else {
            s = l > 0.5f ? d / (2f - max - min) : d / (max + min);
            if (max == rf) h = ((gf - bf) / d + (gf < bf ? 6f : 0f)) * 60f;
            else if (max == gf) h = ((bf - rf) / d + 2f) * 60f;
            else h = ((rf - gf) / d + 4f) * 60f;
        }
        out[0] = h;
        out[1] = s;
        out[2] = l;
    }

    private static int hslToRgb(float[] hsl) {
        float h = ((hsl[0] % 360f) + 360f) % 360f;
        float s = Math.max(0f, Math.min(1f, hsl[1]));
        float l = Math.max(0f, Math.min(1f, hsl[2]));
        float c = (1f - Math.abs(2f * l - 1f)) * s;
        float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
        float m = l - c * 0.5f;
        float rf, gf, bf;
        if (h < 60f) { rf = c; gf = x; bf = 0f; }
        else if (h < 120f) { rf = x; gf = c; bf = 0f; }
        else if (h < 180f) { rf = 0f; gf = c; bf = x; }
        else if (h < 240f) { rf = 0f; gf = x; bf = c; }
        else if (h < 300f) { rf = x; gf = 0f; bf = c; }
        else { rf = c; gf = 0f; bf = x; }
        int ri = Math.max(0, Math.min(255, Math.round((rf + m) * 255f)));
        int gi = Math.max(0, Math.min(255, Math.round((gf + m) * 255f)));
        int bi = Math.max(0, Math.min(255, Math.round((bf + m) * 255f)));
        return 0xFF000000 | (ri << 16) | (gi << 8) | bi;
    }

    private static boolean isColorMatch(int color, int role, boolean isDark) {
        if (Color.alpha(color) < 240) return false;
        double lum = WidgetPaletteExtractor.relativeLuminance(color);
        if (isDark) {
            if (role == ROLE_FULL_GRADIENT && lum <= 0.16) return true;
            if (lum <= 0.04) return true;
            float[] hsl = new float[3];
            rgbToHsl((color >>> 16) & 0xFF, (color >>> 8) & 0xFF, color & 0xFF, hsl);
            if (lum <= 0.10) return hsl[1] <= 0.58f;
            return lum <= 0.25 && hsl[1] <= 0.18f;
        } else {
            if (role == ROLE_FULL_GRADIENT && lum >= 0.78) return true;
            float[] hsl = new float[3];
            rgbToHsl((color >>> 16) & 0xFF, (color >>> 8) & 0xFF, color & 0xFF, hsl);
            return lum >= 0.85 && hsl[1] <= 0.12f;
        }
    }

    private static boolean hasRoundedCorners(GradientDrawable gd) {
        try {
            if (gd.getCornerRadius() > 0.5f) return true;
            float[] radii = gd.getCornerRadii();
            if (radii != null) {
                for (float r : radii) {
                    if (r > 0.5f) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String getEntryNameCached(Resources res, int id) {
        if (res == null || id <= 0 || (id >>> 24) == 0x01) return "";
        String cached = ENTRY_NAME_CACHE.get(id);
        if (cached != null) return cached;
        String name = "";
        try {
            name = res.getResourceEntryName(id).toLowerCase();
        } catch (Throwable ignored) {
        }
        ENTRY_NAME_CACHE.put(id, name);
        return name;
    }

    private static boolean isBlacklistedName(String lowerName) {
        if (lowerName == null || lowerName.isEmpty()) return false;
        for (String token : BLACKLIST_TOKENS) {
            if (lowerName.contains(token)) return true;
        }
        return false;
    }

    // ---- Wrapper unwrapping ----

    private static final class BgSlot {
        final Drawable ownerBg;
        final Drawable inner;
        final Drawable parent;
        final int layerIndex;

        BgSlot(Drawable ownerBg, Drawable inner, Drawable parent, int layerIndex) {
            this.ownerBg = ownerBg;
            this.inner = inner;
            this.parent = parent;
            this.layerIndex = layerIndex;
        }
    }

    private static BgSlot resolveBgSlot(Drawable ownerBg) {
        Drawable parent = null;
        int layerIdx = -1;
        Drawable cur = ownerBg;
        for (int depth = 0; depth < 4 && cur != null; depth++) {
            if (cur instanceof ColorDrawable || cur instanceof GradientDrawable) {
                return new BgSlot(ownerBg, cur, parent, layerIdx);
            }
            if (cur instanceof DrawableWrapper) {
                parent = cur;
                layerIdx = -1;
                cur = ((DrawableWrapper) cur).getDrawable();
            } else if (cur instanceof LayerDrawable) {
                LayerDrawable ld = (LayerDrawable) cur;
                int n = ld.getNumberOfLayers();
                Drawable found = null;
                int foundIdx = -1;
                for (int i = n - 1; i >= 0; i--) {
                    Drawable child = ld.getDrawable(i);
                    if (child instanceof ColorDrawable || child instanceof GradientDrawable) {
                        found = child;
                        foundIdx = i;
                        break;
                    }
                }
                if (found != null) {
                    return new BgSlot(ownerBg, found, ld, foundIdx);
                }
                if (n > 0) {
                    parent = ld;
                    layerIdx = 0;
                    cur = ld.getDrawable(0);
                } else {
                    break;
                }
            } else {
                break;
            }
        }
        return null;
    }

    private static void replaceSlotDrawable(View view, BgSlot slot, Drawable replacement) {
        if (view.getWidth() > 0 && view.getHeight() > 0) {
            Rect oldBounds = slot.inner.getBounds();
            if (oldBounds != null && !oldBounds.isEmpty()) {
                replacement.setBounds(oldBounds);
            } else {
                replacement.setBounds(0, 0, view.getWidth(), view.getHeight());
            }
        }
        if (slot.parent instanceof DrawableWrapper) {
            ((DrawableWrapper) slot.parent).setDrawable(replacement);
            view.invalidate();
        } else if (slot.parent instanceof LayerDrawable && slot.layerIndex >= 0) {
            ((LayerDrawable) slot.parent).setDrawable(slot.layerIndex, replacement);
            view.invalidate();
        } else {
            view.setBackground(replacement);
        }
    }

    // ---- Allocation-free crossfade drawable ----

    private static final class CrossfadeGradientDrawable extends Drawable {
        private final GradientDrawable fromDrawable;
        private final GradientDrawable toDrawable;
        private final int[] fromColors = new int[3];
        private final int[] toColors = new int[3];
        private int masterAlpha = 255;
        private float progress = 1f;

        CrossfadeGradientDrawable(int top, int mid, int bottom) {
            fromColors[0] = top;
            fromColors[1] = mid;
            fromColors[2] = bottom;
            toColors[0] = top;
            toColors[1] = mid;
            toColors[2] = bottom;

            fromDrawable = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, mid, bottom});
            fromDrawable.mutate();
            fromDrawable.setDither(true);

            toDrawable = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, mid, bottom});
            toDrawable.mutate();
            toDrawable.setDither(true);
        }

        void snapTo(int top, int mid, int bottom) {
            fromColors[0] = top;
            fromColors[1] = mid;
            fromColors[2] = bottom;
            toColors[0] = top;
            toColors[1] = mid;
            toColors[2] = bottom;
            fromDrawable.setColors(new int[]{top, mid, bottom});
            toDrawable.setColors(new int[]{top, mid, bottom});
            progress = 1f;
            invalidateSelf();
        }

        void beginTransition(int newTop, int newMid, int newBottom) {
            if (toColors[0] == newTop && toColors[1] == newMid && toColors[2] == newBottom && progress >= 1f) {
                return;
            }
            float p = Math.max(0f, Math.min(1f, progress));
            fromColors[0] = WidgetPaletteExtractor.lerpArgb(fromColors[0], toColors[0], p);
            fromColors[1] = WidgetPaletteExtractor.lerpArgb(fromColors[1], toColors[1], p);
            fromColors[2] = WidgetPaletteExtractor.lerpArgb(fromColors[2], toColors[2], p);
            fromDrawable.setColors(new int[]{fromColors[0], fromColors[1], fromColors[2]});

            toColors[0] = newTop;
            toColors[1] = newMid;
            toColors[2] = newBottom;
            toDrawable.setColors(new int[]{newTop, newMid, newBottom});

            progress = 0f;
            invalidateSelf();
        }

        void setProgress(float fraction) {
            progress = Math.max(0f, Math.min(1f, fraction));
            invalidateSelf();
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            fromDrawable.setBounds(bounds);
            toDrawable.setBounds(bounds);
        }

        @Override
        public void draw(Canvas canvas) {
            if (getBounds().isEmpty()) return;
            if (progress >= 1f) {
                toDrawable.setAlpha(masterAlpha);
                toDrawable.draw(canvas);
            } else if (progress <= 0f) {
                fromDrawable.setAlpha(masterAlpha);
                fromDrawable.draw(canvas);
            } else {
                fromDrawable.setAlpha(masterAlpha);
                fromDrawable.draw(canvas);
                toDrawable.setAlpha(Math.round(progress * masterAlpha));
                toDrawable.draw(canvas);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            masterAlpha = Math.max(0, Math.min(255, alpha));
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            fromDrawable.setColorFilter(colorFilter);
            toDrawable.setColorFilter(colorFilter);
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }

    private interface ManagedTarget {
        Drawable getOwnerBackground();
        void beginTransition(ThemeColors target);
        void snapTo(ThemeColors target);
        void applyProgress(float fraction);
    }

    private static final class GradientTarget implements ManagedTarget {
        final Drawable ownerBg;
        final CrossfadeGradientDrawable drawable;

        GradientTarget(Drawable ownerBg, CrossfadeGradientDrawable drawable) {
            this.ownerBg = ownerBg;
            this.drawable = drawable;
        }

        @Override
        public Drawable getOwnerBackground() {
            return ownerBg;
        }

        @Override
        public void beginTransition(ThemeColors target) {
            drawable.beginTransition(target.top, target.mid, target.bottom);
        }

        @Override
        public void snapTo(ThemeColors target) {
            drawable.snapTo(target.top, target.mid, target.bottom);
        }

        @Override
        public void applyProgress(float fraction) {
            drawable.setProgress(fraction);
        }
    }

    private static final class SolidTarget implements ManagedTarget {
        final Drawable ownerBg;
        final Drawable innerDrawable;
        final int role;
        int fromColor;
        int toColor;
        float progress = 1f;

        SolidTarget(Drawable ownerBg, Drawable innerDrawable, int role, int initialColor) {
            this.ownerBg = ownerBg;
            this.innerDrawable = innerDrawable;
            this.role = role;
            this.fromColor = initialColor;
            this.toColor = initialColor;
        }

        @Override
        public Drawable getOwnerBackground() {
            return ownerBg;
        }

        private int pickColor(ThemeColors t) {
            if (role == ROLE_TOP_BAR) return t.topBar;
            if (role == ROLE_BOTTOM_BAR) return t.bottomBar;
            return t.card;
        }

        @Override
        public void beginTransition(ThemeColors target) {
            int next = pickColor(target);
            fromColor = WidgetPaletteExtractor.lerpArgb(fromColor, toColor, progress);
            toColor = next;
            progress = 0f;
        }

        @Override
        public void snapTo(ThemeColors target) {
            int next = pickColor(target);
            fromColor = next;
            toColor = next;
            progress = 1f;
            writeColor(next);
        }

        @Override
        public void applyProgress(float fraction) {
            progress = Math.max(0f, Math.min(1f, fraction));
            writeColor(WidgetPaletteExtractor.lerpArgb(fromColor, toColor, progress));
        }

        private void writeColor(int color) {
            if (innerDrawable instanceof ColorDrawable) {
                ((ColorDrawable) innerDrawable).setColor(color);
            } else if (innerDrawable instanceof GradientDrawable) {
                ((GradientDrawable) innerDrawable).setColor(color);
            }
        }
    }

    private static final class RoundedGradientTarget implements ManagedTarget {
        final Drawable ownerBg;
        final GradientDrawable drawable;
        final int[] fromStops = new int[3];
        final int[] toStops = new int[3];
        final int[] curStops = new int[3];
        float progress = 1f;

        RoundedGradientTarget(Drawable ownerBg, GradientDrawable drawable, int startColor) {
            this.ownerBg = ownerBg;
            this.drawable = drawable;
            this.drawable.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            fromStops[0] = startColor;
            fromStops[1] = startColor;
            fromStops[2] = startColor;
            toStops[0] = startColor;
            toStops[1] = startColor;
            toStops[2] = startColor;
        }

        @Override
        public Drawable getOwnerBackground() {
            return ownerBg;
        }

        @Override
        public void beginTransition(ThemeColors target) {
            float p = Math.max(0f, Math.min(1f, progress));
            for (int i = 0; i < 3; i++) {
                fromStops[i] = WidgetPaletteExtractor.lerpArgb(fromStops[i], toStops[i], p);
            }
            toStops[0] = target.top;
            toStops[1] = target.mid;
            toStops[2] = target.bottom;
            progress = 0f;
        }

        @Override
        public void snapTo(ThemeColors target) {
            fromStops[0] = target.top;
            fromStops[1] = target.mid;
            fromStops[2] = target.bottom;
            toStops[0] = target.top;
            toStops[1] = target.mid;
            toStops[2] = target.bottom;
            curStops[0] = target.top;
            curStops[1] = target.mid;
            curStops[2] = target.bottom;
            progress = 1f;
            drawable.setColors(new int[]{target.top, target.mid, target.bottom});
        }

        @Override
        public void applyProgress(float fraction) {
            progress = Math.max(0f, Math.min(1f, fraction));
            for (int i = 0; i < 3; i++) {
                curStops[i] = WidgetPaletteExtractor.lerpArgb(fromStops[i], toStops[i], progress);
            }
            drawable.setColors(curStops);
        }
    }

    // ---- Per-Activity controller ----

    private static final class ActivityThemeHolder {
        final WeakReference<Activity> activityRef;
        final WeakHashMap<View, ManagedTarget> targets = new WeakHashMap<>();
        final WeakHashMap<View, Boolean> composeViews = new WeakHashMap<>();
        final int[] tmpLoc = new int[2];
        final Set<String> otherBigDrawables = new HashSet<>();

        CrossfadeGradientDrawable windowBg;
        boolean observerAttached;
        boolean scanScheduled;
        boolean currentIsDark = true;
        boolean ownsStatusBar;
        boolean ownsNavBar;
        int fromStatusColor;
        int toStatusColor;
        int fromNavColor;
        int toNavColor;
        float barProgress = 1f;

        ThemeColors activeColors;

        final Runnable scanRunnable = new Runnable() {
            @Override
            public void run() {
                scanScheduled = false;
                if (activeColors == null) return;
                Activity activity = activityRef.get();
                if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
                updateScreenMetrics(activity);
                boolean isDark = isDarkTheme(activity);
                if (!isDark && !shouldTintLightTheme()) return;
                if (isDark != currentIsDark) {
                    WidgetPaletteExtractor.PaletteColors p = resolveActivePalette();
                    if (p != null) applyImmediately(p);
                    return;
                }
                scanAndBindViews(activity, activeColors, false);
            }
        };

        final ViewTreeObserver.OnGlobalLayoutListener layoutListener = () -> {
            if (activeColors == null || scanScheduled) return;
            scanScheduled = true;
            MAIN.postDelayed(scanRunnable, LAYOUT_SCAN_DEBOUNCE_MS);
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
            if (vto != null && vto.isAlive()) {
                vto.addOnGlobalLayoutListener(layoutListener);
                observerAttached = true;
            }
        }

        void cancelPendingScan() {
            MAIN.removeCallbacks(scanRunnable);
            scanScheduled = false;
        }

        void dispose() {
            cancelPendingScan();
            Activity activity = activityRef.get();
            if (activity != null && activity.getWindow() != null) {
                View decor = activity.getWindow().getDecorView();
                if (decor != null && observerAttached) {
                    ViewTreeObserver vto = decor.getViewTreeObserver();
                    if (vto != null && vto.isAlive()) {
                        vto.removeOnGlobalLayoutListener(layoutListener);
                    }
                }
            }
            observerAttached = false;
            targets.clear();
            composeViews.clear();
            otherBigDrawables.clear();
            windowBg = null;
        }

        void applyImmediately(WidgetPaletteExtractor.PaletteColors palette) {
            Activity activity = activityRef.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            boolean isDark = isDarkTheme(activity);
            if (!isDark && !shouldTintLightTheme()) return;

            if (isDark != currentIsDark) {
                targets.clear();
                currentIsDark = isDark;
            }

            ThemeColors colors = deriveThemeColors(palette, isDark);
            activeColors = colors;
            snapComposeGradient(colors);

            ensureWindowBackground(activity, colors, false);
            windowBg.snapTo(colors.top, colors.mid, colors.bottom);
            captureSystemBars(activity.getWindow(), colors, false);
            applySystemBarProgress(activity.getWindow(), 1f);

            scanAndBindViews(activity, colors, false);
            for (ManagedTarget t : targets.values()) {
                t.snapTo(colors);
            }
            invalidateComposeViews();
        }

        void animateTo(WidgetPaletteExtractor.PaletteColors palette) {
            Activity activity = activityRef.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            boolean isDark = isDarkTheme(activity);
            if (!isDark && !shouldTintLightTheme()) return;

            if (isDark != currentIsDark) {
                targets.clear();
                currentIsDark = isDark;
            }

            ThemeColors next = deriveThemeColors(palette, isDark);
            boolean firstApply = (activeColors == null);
            activeColors = next;

            beginComposeGradientTransition(next, firstApply);
            ensureWindowBackground(activity, next, firstApply);
            windowBg.beginTransition(next.top, next.mid, next.bottom);

            captureSystemBars(activity.getWindow(), next, firstApply);
            scanAndBindViews(activity, next, firstApply);

            Iterator<Map.Entry<View, ManagedTarget>> it = targets.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<View, ManagedTarget> entry = it.next();
                View v = entry.getKey();
                ManagedTarget t = entry.getValue();
                if (v == null || v.getBackground() != t.getOwnerBackground()) {
                    it.remove();
                    continue;
                }
                t.beginTransition(next);
            }

            startAnimator(this, getTransitionMs());
        }

        private void invalidateComposeViews() {
            for (View cv : composeViews.keySet()) {
                if (cv != null) cv.invalidate();
            }
        }

        private void ensureWindowBackground(Activity activity, ThemeColors target, boolean bindFromExisting) {
            Window window = activity.getWindow();
            if (window == null) return;
            View decor = window.getDecorView();
            if (windowBg != null && decor != null && decor.getBackground() == windowBg) {
                return;
            }
            int seed = target.isDark ? 0xFF000000 : 0xFFFFFFFF;
            if (bindFromExisting && decor != null && decor.getBackground() != null) {
                BgSlot slot = resolveBgSlot(decor.getBackground());
                if (slot != null && slot.inner instanceof ColorDrawable) {
                    seed = ((ColorDrawable) slot.inner).getColor();
                }
            }
            windowBg = bindFromExisting
                    ? new CrossfadeGradientDrawable(seed, seed, seed)
                    : new CrossfadeGradientDrawable(target.top, target.mid, target.bottom);
            if (decor != null && decor.getWidth() > 0 && decor.getHeight() > 0) {
                windowBg.setBounds(0, 0, decor.getWidth(), decor.getHeight());
            }
            window.setBackgroundDrawable(windowBg);
        }

        @SuppressWarnings("deprecation")
        private void captureSystemBars(Window window, ThemeColors target, boolean bindFromExisting) {
            if (window == null) return;
            if (Build.VERSION.SDK_INT >= 29) {
                window.setNavigationBarContrastEnforced(false);
            }
            if (Build.VERSION.SDK_INT >= 35) return;

            int curStatus = window.getStatusBarColor();
            if (!ownsStatusBar && Color.alpha(curStatus) >= 240) {
                ownsStatusBar = true;
            }
            if (ownsStatusBar) {
                fromStatusColor = bindFromExisting
                        ? curStatus
                        : WidgetPaletteExtractor.lerpArgb(fromStatusColor, toStatusColor, barProgress);
                toStatusColor = target.topBar;
            }

            int curNav = window.getNavigationBarColor();
            if (!ownsNavBar && Color.alpha(curNav) >= 240) {
                ownsNavBar = true;
            }
            if (ownsNavBar) {
                fromNavColor = bindFromExisting
                        ? curNav
                        : WidgetPaletteExtractor.lerpArgb(fromNavColor, toNavColor, barProgress);
                toNavColor = target.bottomBar;
            }
            barProgress = bindFromExisting ? 0f : 1f;
        }

        @SuppressWarnings("deprecation")
        private void applySystemBarProgress(Window window, float fraction) {
            if (window == null || Build.VERSION.SDK_INT >= 35) return;
            barProgress = Math.max(0f, Math.min(1f, fraction));
            if (ownsStatusBar) {
                window.setStatusBarColor(WidgetPaletteExtractor.lerpArgb(fromStatusColor, toStatusColor, barProgress));
            }
            if (ownsNavBar) {
                window.setNavigationBarColor(WidgetPaletteExtractor.lerpArgb(fromNavColor, toNavColor, barProgress));
            }
        }

        void applyProgress(float fraction) {
            Activity activity = activityRef.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            gradProgress = Math.max(0f, Math.min(1f, fraction));
            if (windowBg != null) {
                windowBg.setProgress(gradProgress);
            }
            applySystemBarProgress(activity.getWindow(), gradProgress);
            for (Map.Entry<View, ManagedTarget> entry : targets.entrySet()) {
                View v = entry.getKey();
                ManagedTarget t = entry.getValue();
                if (v != null && v.getBackground() == t.getOwnerBackground()) {
                    t.applyProgress(gradProgress);
                }
            }
            invalidateComposeViews();
        }

        private void scanAndBindViews(Activity activity, ThemeColors target, boolean bindAtInitialColors) {
            View content = activity.findViewById(android.R.id.content);
            if (content == null) return;
            Resources res = activity.getResources();
            DisplayMetrics dm = res.getDisplayMetrics();
            if (dm == null || dm.widthPixels <= 0 || dm.heightPixels <= 0) return;
            activeScreenW = dm.widthPixels;
            activeScreenH = dm.heightPixels;

            int before = targets.size();
            otherBigDrawables.clear();
            scanNode(content, res, dm.widthPixels, dm.heightPixels, dm.density, target, bindAtInitialColors, 0);
            int after = targets.size();
            Log.i(TAG, "scan: " + activity.getClass().getSimpleName()
                    + " bound=" + after + " (+" + (after - before) + ")"
                    + " composeViews=" + composeViews.size()
                    + " top=#" + Integer.toHexString(target.top)
                    + " bottom=#" + Integer.toHexString(target.bottom)
                    + (otherBigDrawables.isEmpty() ? "" : " otherBig=" + otherBigDrawables));
        }

        private void scanNode(
                View view,
                Resources res,
                int screenW,
                int screenH,
                float density,
                ThemeColors target,
                boolean bindAtInitialColors,
                int depth
        ) {
            if (view == null || depth > MAX_TREE_DEPTH) return;
            String viewCls = view.getClass().getName();
            if (viewCls.startsWith("nl.johninnl.soundcloud.")) return;

            if (viewCls.contains("ComposeView")) {
                composeViews.put(view, Boolean.TRUE);
            }

            ManagedTarget existing = targets.get(view);
            Drawable bg = view.getBackground();
            if (existing != null && bg == existing.getOwnerBackground()) {
                // Already managed; still descend into children.
            } else if (bg != null) {
                tryBindView(view, bg, res, screenW, screenH, density, target, bindAtInitialColors);
            }

            if (view instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) view;
                int count = vg.getChildCount();
                for (int i = 0; i < count; i++) {
                    scanNode(vg.getChildAt(i), res, screenW, screenH, density, target, bindAtInitialColors, depth + 1);
                }
            }
        }

        private void tryBindView(
                View view,
                Drawable bg,
                Resources res,
                int screenW,
                int screenH,
                float density,
                ThemeColors target,
                boolean bindAtInitialColors
        ) {
            if (view instanceof ImageView || view instanceof TextView || view instanceof ProgressBar) {
                return;
            }
            if (bg instanceof CrossfadeGradientDrawable) {
                targets.put(view, new GradientTarget(bg, (CrossfadeGradientDrawable) bg));
                return;
            }

            String entryName = getEntryNameCached(res, view.getId());
            if (isBlacklistedName(entryName)) return;

            int role = classifyRole(view, entryName, screenW, screenH, density);
            if (role == ROLE_NONE) return;

            BgSlot rawSlot = resolveBgSlot(bg);
            if (rawSlot == null) {
                if (role == ROLE_FULL_GRADIENT && otherBigDrawables.size() < 6) {
                    otherBigDrawables.add(bg.getClass().getSimpleName()
                            + (entryName.isEmpty() ? "" : "(" + entryName + ")"));
                }
                return;
            }

            int origColor;
            boolean isColorDrawable = rawSlot.inner instanceof ColorDrawable;
            if (isColorDrawable) {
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
                    for (int c : cols) {
                        if (!isColorMatch(c, role, target.isDark)) return;
                    }
                    origColor = cols[0];
                }
            }

            Drawable mutatedOwner = bg.mutate();
            if (mutatedOwner != bg) {
                view.setBackground(mutatedOwner);
            }
            BgSlot slot = resolveBgSlot(mutatedOwner);
            if (slot == null) return;

            if (slot.inner instanceof ColorDrawable) {
                if (role == ROLE_FULL_GRADIENT) {
                    CrossfadeGradientDrawable cgd = bindAtInitialColors
                            ? new CrossfadeGradientDrawable(origColor, origColor, origColor)
                            : new CrossfadeGradientDrawable(target.top, target.mid, target.bottom);
                    replaceSlotDrawable(view, slot, cgd);
                    targets.put(view, new GradientTarget(mutatedOwner, cgd));
                } else {
                    SolidTarget st = new SolidTarget(mutatedOwner, slot.inner, role, origColor);
                    if (!bindAtInitialColors) st.snapTo(target);
                    targets.put(view, st);
                }
                return;
            }

            GradientDrawable gd = (GradientDrawable) slot.inner;
            if (role == ROLE_FULL_GRADIENT) {
                if (hasRoundedCorners(gd)) {
                    RoundedGradientTarget rt = new RoundedGradientTarget(mutatedOwner, gd, origColor);
                    if (!bindAtInitialColors) rt.snapTo(target);
                    targets.put(view, rt);
                } else {
                    CrossfadeGradientDrawable cgd = bindAtInitialColors
                            ? new CrossfadeGradientDrawable(origColor, origColor, origColor)
                            : new CrossfadeGradientDrawable(target.top, target.mid, target.bottom);
                    replaceSlotDrawable(view, slot, cgd);
                    targets.put(view, new GradientTarget(mutatedOwner, cgd));
                }
            } else {
                SolidTarget st = new SolidTarget(mutatedOwner, gd, role, origColor);
                if (!bindAtInitialColors) st.snapTo(target);
                targets.put(view, st);
            }
        }

        private int classifyRole(View view, String entryName, int screenW, int screenH, float density) {
            if ("track_page_background".equals(entryName) || "player_track_page".equals(entryName)) {
                return ROLE_FULL_GRADIENT;
            }
            if ("player_bottom_bar".equals(entryName) || "footer_controls".equals(entryName)) {
                return ROLE_BOTTOM_BAR;
            }

            int w = view.getWidth();
            int h = view.getHeight();
            if (w <= 0 || h <= 0) return ROLE_NONE;

            if (w >= screenW * 0.80f && h >= screenH * 0.45f) {
                return ROLE_FULL_GRADIENT;
            }

            if (w >= screenW * 0.82f && h >= 40f * density && h <= 145f * density) {
                view.getLocationInWindow(tmpLoc);
                int topY = tmpLoc[1];
                if (topY <= screenH * 0.22f) return ROLE_TOP_BAR;
                if (topY + h >= screenH * 0.72f) return ROLE_BOTTOM_BAR;
                return ROLE_CARD;
            }

            if (w >= screenW * 0.60f && h >= 48f * density && h < screenH * 0.45f) {
                return ROLE_CARD;
            }

            return ROLE_NONE;
        }
    }

    private static void startAnimator(final ActivityThemeHolder holder, int durationMs) {
        if (activeAnimator != null) {
            activeAnimator.cancel();
            activeAnimator = null;
        }
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(Math.max(100, durationMs));
        animator.setInterpolator(EASE_OUT_CUBIC);
        animator.addUpdateListener(anim -> {
            Object val = anim.getAnimatedValue();
            float f = val instanceof Float ? (Float) val : 1f;
            holder.applyProgress(f);
        });
        activeAnimator = animator;
        animator.start();
    }
}