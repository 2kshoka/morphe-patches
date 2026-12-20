package nl.johninnl.soundcloud;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.CornerPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.text.InputFilter;
import android.text.Spanned;
import android.text.method.SingleLineTransformationMethod;
import android.util.Log;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;

/**
 * Liquid Glass bottom navigation and mini-player for SoundCloud.
 */
@SuppressLint({"NewApi", "ClickableViewAccessibility"})
public final class LiquidGlassTabBar {

    private static final String TAG = "LiquidGlass";

    private static final float TRANSPARENCY_PCT = 54f;
    private static final float CAPSULE_MARGIN_DP = 14f;
    private static final float CAPSULE_INNER_PAD_DP = 6f;
    private static final float MENU_HEIGHT_DP = 56f;
    private static final float TAB_ICON_SIZE_DP = 27f;
    private static final float MAX_LENS_WIDTH_DP = 104f;
    private static final float LENS_OVERFLOW_DP = 24f;
    private static final float REFRACTION_DP = 28f;
    private static final float BLUR_DP = 6.0f;
    private static final float DISPERSION = 1.15f;

    private static final long TAB_RESCAN_INTERVAL_MS = 220L;
    private static final long MINI_DISCOVERY_INTERVAL_MS = 120L;
    private static final long ANCESTOR_RESCAN_INTERVAL_MS = 400L;
    private static final long BACKDROP_IDLE_REFRESH_MS = 200L;
    private static final long RESUME_GAP_THRESHOLD_MS = 350L;
    /** Window must stay unfocused at least this long before regaining focus counts as a real resume. */
    private static final long FOCUS_HARD_RESET_MS = 800L;
    private static final long HARD_RESET_COOLDOWN_MS = 1500L;
    private static final float PLAY_GLYPH_SCALE = 1.3f;
    private static final float HEART_SCALE = 0.9f;
    /** Horizontal squeeze of the mini player heart (height is untouched). */
    private static final float HEART_WIDTH_SCALE = 0.9f;
    /** After (re)install the glass is re-captured on every frame for this long. */
    private static final long INSTALL_BOOST_MS = 900L;

    private static final int KIND_UNKNOWN = 0;
    private static final int KIND_HOME = 1;
    private static final int KIND_FEED = 2;
    private static final int KIND_PLUS = 3;
    private static final int KIND_SEARCH = 4;
    private static final int KIND_LIBRARY = 5;

    private static final WeakHashMap<View, Boolean> ATTACHED = new WeakHashMap<>();
    private static final WeakHashMap<View, MiniPlayState> MINI_PLAY_STATES = new WeakHashMap<>();
    private static final WeakHashMap<View, MiniPlayPauseDrawable> MINI_PLAY_DRAWABLES = new WeakHashMap<>();
    /** One heart per like button for the whole process, so a second controller can never stack another one on top. */
    private static final WeakHashMap<View, MiniHeartDrawable> MINI_HEART_DRAWABLES = new WeakHashMap<>();
    private static WeakReference<Controller> ACTIVE_CONTROLLER = new WeakReference<>(null);

    private static volatile HashMap<Integer, Integer> NAV_KIND_BY_INDEX = new HashMap<>();
    private static volatile HashMap<Integer, Integer> NAV_KIND_BY_NAME_RES = new HashMap<>();
    private static volatile HashMap<Integer, Integer> NAV_KIND_BY_ICON_RES = new HashMap<>();

    private static final String INTERACTIVE_HIGHLIGHT_SHADER =
            "uniform float2 size;\n" +
            "layout(color) uniform half4 color;\n" +
            "uniform float radius;\n" +
            "uniform float2 position;\n" +
            "half4 main(float2 coord) {\n" +
            "    float dist = distance(coord, position);\n" +
            "    float intensity = smoothstep(radius, radius * 0.5, dist);\n" +
            "    return color * intensity;\n" +
            "}\n";

    private LiquidGlassTabBar() {
    }

    public static void attach(View view) {
        try {
            if (!(view instanceof ViewGroup)) return;
            synchronized (ATTACHED) {
                if (ATTACHED.containsKey(view)) return;
                ATTACHED.put(view, Boolean.TRUE);
            }
            if (view.isAttachedToWindow()) {
                installNow((ViewGroup) view);
                return;
            }
            view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    v.removeOnAttachStateChangeListener(this);
                    installNow((ViewGroup) v);
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "attach failed", t);
        }
    }

    public static void wakeMiniPlayerVisualizer() {
        Controller ctrl = ACTIVE_CONTROLLER.get();
        if (ctrl != null) {
            ctrl.wakeMiniVisualizer();
        }
    }

    public static void onNavigationItems(List<?> items) {
        if (items == null) return;
        try {
            HashMap<Integer, Integer> byIndex = new HashMap<>();
            HashMap<Integer, Integer> byName = new HashMap<>();
            HashMap<Integer, Integer> byIcon = new HashMap<>();
            for (int i = 0; i < items.size(); i++) {
                Object target = items.get(i);
                if (target == null) continue;
                int kind = classifyTargetObject(target);
                if (kind == KIND_UNKNOWN) continue;
                byIndex.put(i, kind);
                try {
                    Object nameObj = target.getClass().getMethod("getName").invoke(target);
                    if (nameObj instanceof Integer && (Integer) nameObj != 0) {
                        byName.put((Integer) nameObj, kind);
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Object iconObj = target.getClass().getMethod("getIcon").invoke(target);
                    if (iconObj instanceof Integer && (Integer) iconObj != 0) {
                        byIcon.put((Integer) iconObj, kind);
                    }
                } catch (Throwable ignored) {
                }
            }
            NAV_KIND_BY_INDEX = byIndex;
            NAV_KIND_BY_NAME_RES = byName;
            NAV_KIND_BY_ICON_RES = byIcon;
            Controller ctrl = ACTIVE_CONTROLLER.get();
            if (ctrl != null) {
                ctrl.onNavModelUpdated();
            }
        } catch (Throwable t) {
            Log.e(TAG, "onNavigationItems failed", t);
        }
    }

    private static int classifyTargetObject(Object target) {
        String cls = target.getClass().getSimpleName();
        if (cls.contains("HomeNavigationTarget") || cls.contains("DiscoveryNavigationTarget")) return KIND_HOME;
        if (cls.contains("FeedNavigationTarget") || cls.contains("StreamNavigationTarget")) return KIND_FEED;
        if (cls.contains("PlusButtonNavigationTarget")) return KIND_PLUS;
        if (cls.contains("SearchNavigationTarget")) return KIND_SEARCH;
        if (cls.contains("LibraryNavigationTarget") || cls.contains("CollectionNavigationTarget")) return KIND_LIBRARY;
        try {
            Object screen = target.getClass().getMethod("getScreen").invoke(target);
            if (screen != null) {
                String s = screen.toString().toUpperCase(Locale.ROOT);
                if (s.contains("CREATE_BUTTON") || s.contains("UPLOAD")) return KIND_PLUS;
                if (s.contains("HOME") || s.contains("DISCOVER")) return KIND_HOME;
                if (s.contains("STREAM") || s.contains("FEED")) return KIND_FEED;
                if (s.contains("SEARCH")) return KIND_SEARCH;
                if (s.contains("COLLECTION") || s.contains("LIBRARY")) return KIND_LIBRARY;
            }
        } catch (Throwable ignored) {
        }
        return KIND_UNKNOWN;
    }

    public static void onMiniPlayPauseState(View btn, boolean isPlaying) {
        if (btn == null) return;
        MiniPlayState state;
        MiniPlayPauseDrawable drawable;
        synchronized (MINI_PLAY_STATES) {
            state = MINI_PLAY_STATES.get(btn);
            if (state == null) {
                state = new MiniPlayState();
                MINI_PLAY_STATES.put(btn, state);
            }
            state.isPlaying = isPlaying;
            state.hasPlayState = true;
            drawable = MINI_PLAY_DRAWABLES.get(btn);
        }
        if (drawable != null) {
            drawable.setPlaying(isPlaying, true);
        }
    }

    public static void onMiniPlayPauseEnabled(View btn, boolean enabled) {
        if (btn == null) return;
        MiniPlayState state;
        MiniPlayPauseDrawable drawable;
        synchronized (MINI_PLAY_STATES) {
            state = MINI_PLAY_STATES.get(btn);
            if (state == null) {
                state = new MiniPlayState();
                MINI_PLAY_STATES.put(btn, state);
            }
            state.isEnabled = enabled;
            drawable = MINI_PLAY_DRAWABLES.get(btn);
        }
        if (drawable != null) {
            drawable.setEnabledState(enabled);
        }
    }

    public static void onMiniPlayPauseProgress(View btn, float progress) {
        if (btn == null) return;
        float clamped = Math.max(0f, Math.min(1f, progress));
        MiniPlayState state;
        MiniPlayPauseDrawable drawable;
        synchronized (MINI_PLAY_STATES) {
            state = MINI_PLAY_STATES.get(btn);
            if (state == null) {
                state = new MiniPlayState();
                MINI_PLAY_STATES.put(btn, state);
            }
            state.progress = clamped;
            drawable = MINI_PLAY_DRAWABLES.get(btn);
        }
        if (drawable != null) {
            drawable.setProgress(clamped);
        }
    }

    private static void installNow(ViewGroup view) {
        Controller controller = null;
        try {
            controller = new Controller(view);
            controller.install();
            ACTIVE_CONTROLLER = new WeakReference<>(controller);
        } catch (Throwable t) {
            Log.e(TAG, "install failed, falling back to the stock tab bar", t);
            if (controller != null) controller.teardown();
            synchronized (ATTACHED) {
                ATTACHED.remove(view);
            }
        }
    }

    private static final class MiniPlayState {
        boolean isPlaying = false;
        boolean hasPlayState = false;
        boolean isEnabled = true;
        float progress = 0f;
    }

    /** Strips stacked Zalgo combining diacritics while preserving normal NFC multilingual titles. */
    private static final InputFilter ZALGO_FILTER = new InputFilter() {
        @Override
        public CharSequence filter(CharSequence source, int start, int end, Spanned dest, int dstart, int dend) {
            if (source == null || start >= end) return null;
            if (dstart == 0 && dend == (dest != null ? dest.length() : 0)) {
                return sanitizeZalgo(source.subSequence(start, end));
            }
            return null;
        }
    };

    private static boolean isGlitchOrCombiningMark(int cp) {
        if (cp == 0x0488 || cp == 0x0489 || (cp >= 0xA670 && cp <= 0xA672)) return true;
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK;
    }

    private static boolean isZalgoBlock(int cp) {
        return (cp >= 0x0300 && cp <= 0x036F)
                || (cp >= 0x0483 && cp <= 0x0489)
                || (cp >= 0x1AB0 && cp <= 0x1AFF)
                || (cp >= 0x1DC0 && cp <= 0x1DFF)
                || (cp >= 0x20D0 && cp <= 0x20FF)
                || (cp >= 0xFE20 && cp <= 0xFE2F)
                || (cp >= 0xA670 && cp <= 0xA672);
    }

    private static CharSequence sanitizeZalgo(CharSequence input) {
        if (input == null || input.length() == 0) return null;
        boolean suspicious = false;
        int run = 0;
        int totalMarks = 0;
        for (int i = 0; i < input.length(); ) {
            int cp = Character.codePointAt(input, i);
            i += Character.charCount(cp);
            if (cp == 0x0488 || cp == 0x0489 || (cp >= 0xA670 && cp <= 0xA672)) {
                suspicious = true;
                break;
            }
            if (isGlitchOrCombiningMark(cp)) {
                run++;
                totalMarks++;
                if (run >= 2 || totalMarks >= 4) {
                    suspicious = true;
                    break;
                }
            } else {
                run = 0;
            }
        }
        if (!suspicious) return null;

        String normalized = Normalizer.normalize(input, Normalizer.Form.NFC);
        boolean hasZalgoCluster = false;
        int clusterCount = 0;
        int normMarks = 0;
        int baseChars = 0;
        for (int i = 0; i < normalized.length(); ) {
            int cp = Character.codePointAt(normalized, i);
            i += Character.charCount(cp);
            if (cp == 0x0488 || cp == 0x0489 || (cp >= 0xA670 && cp <= 0xA672)) {
                hasZalgoCluster = true;
                break;
            }
            if (isGlitchOrCombiningMark(cp)) {
                clusterCount++;
                normMarks++;
                if ((clusterCount >= 2 && isZalgoBlock(cp)) || clusterCount >= 3) {
                    hasZalgoCluster = true;
                    break;
                }
            } else {
                clusterCount = 0;
                baseChars++;
            }
        }
        if (!hasZalgoCluster && (normMarks <= 4 || normMarks * 3 <= Math.max(1, baseChars))) {
            return null;
        }

        StringBuilder sb = new StringBuilder(normalized.length());
        int keptMarks = 0;
        for (int i = 0; i < normalized.length(); ) {
            int cp = Character.codePointAt(normalized, i);
            i += Character.charCount(cp);
            if (cp == 0x0488 || cp == 0x0489 || (cp >= 0xA670 && cp <= 0xA672)) continue;
            if (isGlitchOrCombiningMark(cp)) {
                if (isZalgoBlock(cp)) continue;
                if (keptMarks < 1) {
                    sb.appendCodePoint(cp);
                    keptMarks++;
                }
            } else {
                keptMarks = 0;
                sb.appendCodePoint(cp);
            }
        }
        return sb.toString();
    }

    /** Bold centered "+" glyph inside a clean 54x38dp frosted glass pill. */
    private static final class PlusIconDrawable extends Drawable {
        final boolean dark;
        private final float density;
        private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint chipFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint chipRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF chip = new RectF();

        PlusIconDrawable(float density, boolean dark) {
            this.density = density;
            this.dark = dark;
            int base = dark ? 255 : 0;
            glyph.setStyle(Paint.Style.STROKE);
            glyph.setStrokeCap(Paint.Cap.ROUND);
            glyph.setStrokeWidth(2.0f * density);
            glyph.setColor(Color.argb(235, base, base, base));
            chipFill.setStyle(Paint.Style.FILL);
            chipFill.setColor(Color.argb(dark ? 32 : 20, base, base, base));
            chipRim.setStyle(Paint.Style.STROKE);
            chipRim.setStrokeWidth(0.85f * density);
            chipRim.setColor(Color.argb(dark ? 92 : 64, base, base, base));
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(54f * density);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(38f * density);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float pad = 0.5f * density;
            chip.set(b.left + pad, b.top + pad, b.right - pad, b.bottom - pad);
            float r = Math.min(chip.width(), chip.height()) * 0.5f;
            canvas.drawRoundRect(chip, r, r, chipFill);
            canvas.drawRoundRect(chip, r, r, chipRim);
            float arm = 8.4f * density;
            canvas.drawLine(cx - arm, cy, cx + arm, cy, glyph);
            canvas.drawLine(cx, cy - arm, cx, cy + arm, glyph);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Minimalist, enlarged liquid-glass tab icons (straight house walls, clean Search handle gap). */
    private static final class GlassTabIconDrawable extends Drawable {
        final int kind;
        boolean active;
        boolean dark;
        private final float density;

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hairlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shapePath = new Path();
        private final Path auxPath = new Path();
        private final RectF tmpR = new RectF();
        private final Matrix tmpMat = new Matrix();

        private int cachedW = -1, cachedH = -1;
        private boolean cachedActive = false, cachedDark = true;
        private boolean shaderDirty = true;

        GlassTabIconDrawable(int kind, float density, boolean active, boolean dark) {
            this.kind = kind;
            this.density = density;
            this.active = active;
            this.dark = dark;
            fillPaint.setStyle(Paint.Style.FILL);
            hairlinePaint.setStyle(Paint.Style.STROKE);
            hairlinePaint.setStrokeCap(Paint.Cap.ROUND);
            hairlinePaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setState(boolean active, boolean dark) {
            if (this.active != active || this.dark != dark) {
                this.active = active;
                this.dark = dark;
                this.shaderDirty = true;
                invalidateSelf();
            }
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(TAB_ICON_SIZE_DP * density);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(TAB_ICON_SIZE_DP * density);
        }

        private void rebuildGeometry(int w, int h) {
            cachedW = w;
            cachedH = h;
            shaderDirty = true;

            float s = Math.min(w, h) / 24f;
            float ox = (w - 24f * s) * 0.5f;
            float oy = (h - 24f * s) * 0.5f;
            shapePath.reset();
            auxPath.reset();

            if (kind == KIND_HOME) {
                // House with strictly vertical straight walls (x = 3.6 and x = 20.4).
                shapePath.moveTo(ox + 11.2f * s, oy + 2.8f * s);
                shapePath.quadTo(ox + 12.0f * s, oy + 2.1f * s, ox + 12.8f * s, oy + 2.8f * s);
                shapePath.lineTo(ox + 19.7f * s, oy + 8.6f * s);
                shapePath.quadTo(ox + 20.4f * s, oy + 9.2f * s, ox + 20.4f * s, oy + 10.2f * s);
                shapePath.lineTo(ox + 20.4f * s, oy + 19.6f * s);
                shapePath.quadTo(ox + 20.4f * s, oy + 21.2f * s, ox + 18.8f * s, oy + 21.2f * s);
                shapePath.lineTo(ox + 5.2f * s, oy + 21.2f * s);
                shapePath.quadTo(ox + 3.6f * s, oy + 21.2f * s, ox + 3.6f * s, oy + 19.6f * s);
                shapePath.lineTo(ox + 3.6f * s, oy + 10.2f * s);
                shapePath.quadTo(ox + 3.6f * s, oy + 9.2f * s, ox + 4.3f * s, oy + 8.6f * s);
                shapePath.close();

                auxPath.moveTo(ox + 10.3f * s, oy + 21.4f * s);
                auxPath.lineTo(ox + 10.3f * s, oy + 16.8f * s);
                auxPath.quadTo(ox + 10.3f * s, oy + 14.8f * s, ox + 12.0f * s, oy + 14.8f * s);
                auxPath.quadTo(ox + 13.7f * s, oy + 14.8f * s, ox + 13.7f * s, oy + 16.8f * s);
                auxPath.lineTo(ox + 13.7f * s, oy + 21.4f * s);
                auxPath.close();
                shapePath.op(auxPath, Path.Op.DIFFERENCE);
            } else if (kind == KIND_FEED) {
                tmpR.set(ox + 4.2f * s, oy + 9.2f * s, ox + 19.8f * s, oy + 21.2f * s);
                shapePath.addRoundRect(tmpR, 2.5f * s, 2.5f * s, Path.Direction.CW);
                tmpR.set(ox + 6.2f * s, oy + 5.8f * s, ox + 17.8f * s, oy + 7.6f * s);
                shapePath.addRoundRect(tmpR, 0.9f * s, 0.9f * s, Path.Direction.CW);
                tmpR.set(ox + 8.4f * s, oy + 2.8f * s, ox + 15.6f * s, oy + 4.5f * s);
                shapePath.addRoundRect(tmpR, 0.85f * s, 0.85f * s, Path.Direction.CW);
            } else if (kind == KIND_SEARCH) {
                float cx = ox + 10.0f * s;
                float cy = oy + 10.0f * s;
                shapePath.addCircle(cx, cy, 7.2f * s, Path.Direction.CW);
                auxPath.addCircle(cx, cy, 5.0f * s, Path.Direction.CW);
                shapePath.op(auxPath, Path.Op.DIFFERENCE);

                // Start at cx + 5.9 (> inner radius 5.0) so handle welds cleanly to outer ring without entering circle.
                auxPath.reset();
                tmpR.set(ox + 15.9f * s, oy + 8.9f * s, ox + 23.6f * s, oy + 11.1f * s);
                auxPath.addRoundRect(tmpR, 1.1f * s, 1.1f * s, Path.Direction.CW);
                tmpMat.reset();
                tmpMat.setRotate(45f, cx, cy);
                auxPath.transform(tmpMat);
                shapePath.op(auxPath, Path.Op.UNION);
            } else if (kind == KIND_LIBRARY) {
                tmpR.set(ox + 3.8f * s, oy + 3.8f * s, ox + 6.8f * s, oy + 20.2f * s);
                shapePath.addRoundRect(tmpR, 1.0f * s, 1.0f * s, Path.Direction.CW);
                tmpR.set(ox + 8.8f * s, oy + 3.8f * s, ox + 11.8f * s, oy + 20.2f * s);
                shapePath.addRoundRect(tmpR, 1.0f * s, 1.0f * s, Path.Direction.CW);

                tmpR.set(ox + 14.6f * s, oy + 3.8f * s, ox + 17.6f * s, oy + 20.2f * s);
                auxPath.addRoundRect(tmpR, 1.0f * s, 1.0f * s, Path.Direction.CW);
                tmpMat.reset();
                tmpMat.setRotate(-14f, ox + 16.1f * s, oy + 12.0f * s);
                auxPath.transform(tmpMat);
                shapePath.op(auxPath, Path.Op.UNION);
            }
        }

        private void rebuildShaders(int w, int h) {
            cachedActive = active;
            cachedDark = dark;
            shaderDirty = false;
            float hf = Math.max(1f, h);

            if (active) {
                if (dark) {
                    fillPaint.setShader(new LinearGradient(
                            0f, 0f, 0f, hf,
                            new int[]{0xFFFFFFFF, 0xFFECEFF4},
                            null,
                            Shader.TileMode.CLAMP));
                    hairlinePaint.setStrokeWidth(0.45f * density);
                    hairlinePaint.setShader(new LinearGradient(
                            0f, 0f, 0f, hf,
                            new int[]{0x66FFFFFF, 0x00FFFFFF},
                            null,
                            Shader.TileMode.CLAMP));
                } else {
                    fillPaint.setShader(new LinearGradient(
                            0f, 0f, 0f, hf,
                            new int[]{0xFF1A1C22, 0xFF282B34},
                            null,
                            Shader.TileMode.CLAMP));
                    hairlinePaint.setStrokeWidth(0f);
                    hairlinePaint.setShader(null);
                }
            } else {
                if (dark) {
                    fillPaint.setShader(new LinearGradient(
                            0f, 0f, 0f, hf,
                            new int[]{0xADFFFFFF, 0x6BFFFFFF},
                            null,
                            Shader.TileMode.CLAMP));
                    hairlinePaint.setStrokeWidth(0.45f * density);
                    hairlinePaint.setShader(new LinearGradient(
                            0f, 0f, 0f, hf,
                            new int[]{0x48FFFFFF, 0x00FFFFFF},
                            null,
                            Shader.TileMode.CLAMP));
                } else {
                    fillPaint.setShader(new LinearGradient(
                            0f, 0f, 0f, hf,
                            new int[]{0x94000000, 0x5C000000},
                            null,
                            Shader.TileMode.CLAMP));
                    hairlinePaint.setStrokeWidth(0f);
                    hairlinePaint.setShader(null);
                }
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;

            if (w != cachedW || h != cachedH) rebuildGeometry(w, h);
            if (shaderDirty || cachedActive != active || cachedDark != dark) rebuildShaders(w, h);

            int save = canvas.save();
            canvas.translate(b.left, b.top);
            canvas.drawPath(shapePath, fillPaint);
            if (dark && hairlinePaint.getStrokeWidth() > 0f) {
                canvas.drawPath(shapePath, hairlinePaint);
            }
            canvas.restoreToCount(save);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Minimalist Liquid Glass Play/Pause button with progress ring and smooth Play <-> Pause morphing. */
    private static final class MiniPlayPauseDrawable extends Drawable {
        private static final long MORPH_DURATION_MS = 240L;

        private final View host;
        private final float density;
        private boolean isPlaying;
        private boolean isEnabled = true;
        private boolean dark = true;
        private float progress = 0f;

        private float morphFrom = 0f;
        private float morphTo = 0f;
        private float morphT = 0f;
        private long morphStartMs = 0L;
        private boolean morphActive = false;

        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint discFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint discRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF ringRect = new RectF();
        private final RectF barRectA = new RectF();
        private final RectF barRectB = new RectF();
        private final Path pathA = new Path();
        private final Path pathB = new Path();
        private final Path playPath = new Path();

        private float lastCx = -1f, lastCy = -1f, lastRingR = -1f, lastDiscR = -1f;
        private float lastGlyphD = -1f;
        private boolean lastDark = true;

        MiniPlayPauseDrawable(View host, float density, MiniPlayState initial, boolean dark) {
            this.host = host;
            this.density = density;
            this.dark = dark;
            if (initial != null) {
                this.isPlaying = initial.hasPlayState && initial.isPlaying;
                this.isEnabled = initial.isEnabled;
                this.progress = initial.progress;
            }
            this.morphT = this.isPlaying ? 1f : 0f;
            this.morphFrom = this.morphT;
            this.morphTo = this.morphT;

            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeWidth(2.3f * density);

            arcGlowPaint.setStyle(Paint.Style.STROKE);
            arcGlowPaint.setStrokeCap(Paint.Cap.ROUND);
            arcGlowPaint.setStrokeWidth(4.2f * density);
            arcGlowPaint.setColor(0x26FF5500);

            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);
            arcPaint.setStrokeWidth(2.3f * density);

            discFillPaint.setStyle(Paint.Style.FILL);
            discRimPaint.setStyle(Paint.Style.STROKE);
            discRimPaint.setStrokeWidth(0.65f * density);

            CornerPathEffect cpe = new CornerPathEffect(1.6f * density);
            glyphFillPaint.setStyle(Paint.Style.FILL);
            glyphFillPaint.setPathEffect(cpe);
        }

        void setPlaying(boolean playing, boolean animate) {
            if (this.isPlaying == playing && animate) return;
            this.isPlaying = playing;
            float target = playing ? 1f : 0f;
            if (!animate) {
                morphActive = false;
                morphFrom = target;
                morphTo = target;
                morphT = target;
                host.postInvalidateOnAnimation();
                return;
            }
            morphFrom = morphT;
            morphTo = target;
            morphStartMs = SystemClock.uptimeMillis();
            morphActive = true;
            host.postInvalidateOnAnimation();
        }

        void setEnabledState(boolean enabled) {
            if (this.isEnabled != enabled) {
                this.isEnabled = enabled;
                host.postInvalidateOnAnimation();
            }
        }

        void setProgress(float progress) {
            if (Math.abs(this.progress - progress) > 0.001f) {
                this.progress = progress;
                host.postInvalidateOnAnimation();
            }
        }

        void setDark(boolean dark) {
            if (this.dark != dark) {
                this.dark = dark;
                lastDark = !dark;
                host.postInvalidateOnAnimation();
            }
        }

        private void ensureShaders(float cx, float cy, float ringR, float discR, float glyphD) {
            if (Math.abs(cx - lastCx) < 0.25f && Math.abs(cy - lastCy) < 0.25f
                    && Math.abs(ringR - lastRingR) < 0.25f && Math.abs(discR - lastDiscR) < 0.25f
                    && Math.abs(glyphD - lastGlyphD) < 0.01f
                    && lastDark == dark) {
                return;
            }
            lastGlyphD = glyphD;
            lastCx = cx;
            lastCy = cy;
            lastRingR = ringR;
            lastDiscR = discR;
            lastDark = dark;

            trackPaint.setColor(dark ? 0x2EFFFFFF : 0x1C000000);

            SweepGradient sg = new SweepGradient(
                    cx, cy,
                    new int[]{0xFFFF6D24, 0xFFFF5500, 0xFFE64300, 0xFFFF6D24},
                    new float[]{0f, 0.35f, 0.72f, 1f});
            Matrix m = new Matrix();
            m.setRotate(-90f, cx, cy);
            sg.setLocalMatrix(m);
            arcPaint.setShader(sg);

            discFillPaint.setShader(new LinearGradient(
                    cx, cy - discR, cx, cy + discR,
                    dark ? new int[]{0x26FFFFFF, 0x12FFFFFF}
                         : new int[]{0x88FFFFFF, 0x44FFFFFF},
                    null,
                    Shader.TileMode.CLAMP));

            discRimPaint.setShader(new LinearGradient(
                    cx - discR * 0.75f, cy - discR * 0.75f, cx + discR * 0.75f, cy + discR * 0.75f,
                    dark ? new int[]{0x74FFFFFF, 0x1CFFFFFF, 0x40FFFFFF}
                         : new int[]{0xB8FFFFFF, 0x24000000, 0x48FFFFFF},
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP));

            float gh = 7.2f * glyphD;
            glyphFillPaint.setShader(new LinearGradient(
                    0f, -gh, 0f, gh,
                    dark ? new int[]{0xFFFFFFFF, 0xFFE6EBF2}
                         : new int[]{0xFF1E2128, 0xFF12141A},
                    null,
                    Shader.TileMode.CLAMP));
        }

        private static float lerp(float a, float b, float t) {
            return a + (b - a) * t;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;

            if (morphActive) {
                long elapsed = SystemClock.uptimeMillis() - morphStartMs;
                float u = Math.max(0f, Math.min(1f, elapsed / (float) MORPH_DURATION_MS));
                float eased = u < 0.5f ? 4f * u * u * u : 1f - (float) Math.pow(-2f * u + 2f, 3) * 0.5f;
                morphT = lerp(morphFrom, morphTo, eased);
                if (u >= 1f) {
                    morphT = morphTo;
                    morphActive = false;
                } else {
                    host.postInvalidateOnAnimation();
                }
            }

            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float maxR = Math.min(b.width(), b.height()) * 0.5f;
            float ringR = Math.min(maxR - 1.0f * density, 20.0f * density);
            float discR = Math.max(6f * density, ringR - 3.0f * density);

            // Glyph is drawn larger than the stock size but never wider than the disc allows.
            float d = Math.max(density, Math.min(density * PLAY_GLYPH_SCALE, discR / 12.5f));
            ensureShaders(cx, cy, ringR, discR, d);

            int save = canvas.save();
            if (!isEnabled) {
                canvas.saveLayerAlpha(b.left, b.top, b.right, b.bottom, 108);
            }

            ringRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
            canvas.drawCircle(cx, cy, ringR, trackPaint);
            float sweep = 360f * Math.max(0f, Math.min(1f, progress));
            if (sweep > 0.5f) {
                canvas.drawArc(ringRect, -90f, sweep, false, arcGlowPaint);
                canvas.drawArc(ringRect, -90f, sweep, false, arcPaint);
            }

            canvas.drawCircle(cx, cy, discR, discFillPaint);
            canvas.drawCircle(cx, cy, discR, discRimPaint);

            float t = morphT;
            canvas.save();
            canvas.translate(cx, cy);

            if (t >= 0.99f) {
                float outerX = 5.2f * d;
                float innerX = 1.5f * d;
                float halfH = 6.6f * d;
                float corner = 1.7f * d;
                barRectA.set(-outerX, -halfH, -innerX, halfH);
                barRectB.set(innerX, -halfH, outerX, halfH);
                canvas.drawRoundRect(barRectA, corner, corner, glyphFillPaint);
                canvas.drawRoundRect(barRectB, corner, corner, glyphFillPaint);
            } else {
                // The triangle is cut by a vertical line into a left trapezoid and a right "arrow head".
                // The trapezoid stretches into the left bar, the arrow head widens into the right bar.
                // No rotation and no seam along the axis, so there is never a pinched sharp corner.
                // Both halves overlap slightly around the cut so nothing shows through while morphing.
                float triBack = -4.3f * d;
                float triTip = 6.9f * d;
                float triHalfH = 6.8f * d;
                float slope = triHalfH / (triTip - triBack);
                float midX = (triBack + triTip) * 0.5f;
                float ov = 1.1f * d;
                float edgeR = triHalfH - (midX + ov - triBack) * slope;
                float edgeL = triHalfH - (midX - ov - triBack) * slope;
                // Blunt tip: a flat 1.8dp end instead of a single point, so the play glyph (t = 0)
                // and the morph share exactly the same soft tip.
                float tipHalf = 0.9f * d;
                float tipX = triBack + (triTip - triBack) * (1f - tipHalf / triHalfH);

                float outerX = 5.2f * d;
                float innerX = 1.5f * d;
                float halfH = 6.6f * d;

                pathA.reset();
                pathA.moveTo(lerp(triBack, -outerX, t), lerp(-triHalfH, -halfH, t));
                pathA.lineTo(lerp(midX + ov, -innerX, t), lerp(-edgeR, -halfH, t));
                pathA.lineTo(lerp(midX + ov, -innerX, t), lerp(edgeR, halfH, t));
                pathA.lineTo(lerp(triBack, -outerX, t), lerp(triHalfH, halfH, t));
                pathA.close();

                pathB.reset();
                pathB.moveTo(lerp(midX - ov, innerX, t), lerp(-edgeL, -halfH, t));
                pathB.lineTo(lerp(tipX, outerX, t), lerp(-tipHalf, -halfH, t));
                pathB.lineTo(lerp(tipX, outerX, t), lerp(tipHalf, halfH, t));
                pathB.lineTo(lerp(midX - ov, innerX, t), lerp(edgeL, halfH, t));
                pathB.close();

                canvas.drawPath(pathA, glyphFillPaint);
                canvas.drawPath(pathB, glyphFillPaint);
            }
            canvas.restore();
            canvas.restoreToCount(save);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Enlarged minimalist SoundCloud-themed heart (sleek #FF5500 fill when liked, clean glass outline when unliked). */
    private static final class MiniHeartDrawable extends Drawable {
        private final View host;
        private final float density;
        private boolean liked;
        private boolean enabled;
        private boolean dark;

        private float popScale = 1f;
        private long popStartMs = 0L;
        private boolean popActive = false;

        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path heartPath = new Path();
        private final Matrix heartMat = new Matrix();

        private int cachedW = -1, cachedH = -1;
        private boolean cachedLiked = false, cachedDark = true;
        private boolean shaderDirty = true;

        MiniHeartDrawable(View host, float density, boolean liked, boolean enabled, boolean dark) {
            this.host = host;
            this.density = density;
            this.liked = liked;
            this.enabled = enabled;
            this.dark = dark;

            glowPaint.setStyle(Paint.Style.STROKE);
            glowPaint.setStrokeWidth(3.4f * density);
            glowPaint.setStrokeJoin(Paint.Join.ROUND);
            glowPaint.setColor(0x22FF5500);

            fillPaint.setStyle(Paint.Style.FILL);
            outlinePaint.setStyle(Paint.Style.STROKE);
            outlinePaint.setStrokeJoin(Paint.Join.ROUND);
            outlinePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        void syncState(boolean liked, boolean enabled, boolean dark) {
            // A disabled button reports its greyed-out text colour, so the colour based
            // "liked" reading is unreliable until it is enabled again: keep the last known state.
            if (enabled && this.liked != liked) {
                this.liked = liked;
                this.shaderDirty = true;
                this.popStartMs = SystemClock.uptimeMillis();
                this.popActive = true;
                host.postInvalidateOnAnimation();
            }
            if (this.enabled != enabled) {
                this.enabled = enabled;
                host.postInvalidateOnAnimation();
            }
            if (this.dark != dark) {
                this.dark = dark;
                this.shaderDirty = true;
                host.postInvalidateOnAnimation();
            }
        }

        private void rebuildPath(int w, int h) {
            cachedW = w;
            cachedH = h;
            shaderDirty = true;
            float cx = w * 0.5f;
            float cy = h * 0.5f + 0.5f * density;
            float k = Math.min(Math.min(w, h) / 21f, density * 1.18f) * HEART_SCALE;

            heartPath.reset();
            heartPath.moveTo(cx, cy + 7.4f * k);
            heartPath.cubicTo(cx - 4.2f * k, cy + 4.7f * k, cx - 9.8f * k, cy + 0.8f * k, cx - 9.8f * k, cy - 3.2f * k);
            heartPath.cubicTo(cx - 9.8f * k, cy - 6.4f * k, cx - 7.3f * k, cy - 8.5f * k, cx - 4.5f * k, cy - 8.5f * k);
            heartPath.cubicTo(cx - 2.1f * k, cy - 8.5f * k, cx - 0.7f * k, cy - 7.1f * k, cx, cy - 5.6f * k);
            heartPath.cubicTo(cx + 0.7f * k, cy - 7.1f * k, cx + 2.1f * k, cy - 8.5f * k, cx + 4.5f * k, cy - 8.5f * k);
            heartPath.cubicTo(cx + 7.3f * k, cy - 8.5f * k, cx + 9.8f * k, cy - 6.4f * k, cx + 9.8f * k, cy - 3.2f * k);
            heartPath.cubicTo(cx + 9.8f * k, cy + 0.8f * k, cx + 4.2f * k, cy + 4.7f * k, cx, cy + 7.4f * k);
            heartPath.close();
            heartMat.setScale(HEART_WIDTH_SCALE, 1f, cx, cy);
            heartPath.transform(heartMat);
        }

        private void rebuildShaders(int w, int h) {
            cachedLiked = liked;
            cachedDark = dark;
            shaderDirty = false;
            float cy = h * 0.5f;
            float r = 11f * density;

            if (liked) {
                fillPaint.setShader(new LinearGradient(
                        0f, cy - r, 0f, cy + r,
                        new int[]{0xFFFF6D26, 0xFFFF5500, 0xFFE84200},
                        new float[]{0f, 0.52f, 1f},
                        Shader.TileMode.CLAMP));
                outlinePaint.setStrokeWidth(0.55f * density);
                outlinePaint.setShader(new LinearGradient(
                        0f, cy - r, 0f, cy + r,
                        new int[]{0x48FFFFFF, 0x00FFFFFF},
                        null,
                        Shader.TileMode.CLAMP));
            } else {
                fillPaint.setShader(null);
                fillPaint.setColor(dark ? 0x16FFFFFF : 0x0D000000);
                outlinePaint.setShader(null);
                outlinePaint.setStrokeWidth(1.75f * density);
                outlinePaint.setColor(dark ? 0xCCFFFFFF : 0x99000000);
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int w = b.width();
            int h = b.height();
            if (w <= 0 || h <= 0) return;

            if (w != cachedW || h != cachedH) rebuildPath(w, h);
            if (shaderDirty || cachedLiked != liked || cachedDark != dark) rebuildShaders(w, h);

            if (popActive) {
                long elapsed = SystemClock.uptimeMillis() - popStartMs;
                float u = Math.max(0f, Math.min(1f, elapsed / 200f));
                popScale = 1f + 0.14f * (float) Math.sin(u * Math.PI);
                if (u >= 1f) {
                    popScale = 1f;
                    popActive = false;
                } else {
                    host.postInvalidateOnAnimation();
                }
            }

            // The heart is never dimmed: the button reports itself disabled for short moments
            // (request in flight, page swap) and that made a liked heart look washed out.
            int save = canvas.save();
            canvas.translate(b.left, b.top);
            if (Math.abs(popScale - 1f) > 0.002f) {
                canvas.scale(popScale, popScale, w * 0.5f, h * 0.5f);
            }
            if (liked) {
                canvas.drawPath(heartPath, glowPaint);
                canvas.drawPath(heartPath, fillPaint);
                canvas.drawPath(heartPath, outlinePaint);
            } else {
                canvas.drawPath(heartPath, fillPaint);
                canvas.drawPath(heartPath, outlinePaint);
            }
            canvas.restoreToCount(save);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Zero-allocation cached specular rim gradient. */
    private static final class BloomRimCache {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] colors = new int[3];
        private final float[] stops = new float[]{0f, 0.55f, 1f};
        private LinearGradient shader;
        private float lastL, lastT, lastR, lastB, lastAlpha, lastDeg;

        BloomRimCache() {
            paint.setStyle(Paint.Style.STROKE);
        }

        void draw(Canvas canvas, RectF rect, float radius, float strokePx, float alphaScale, float extraDegrees) {
            if (alphaScale <= 0.01f) return;
            if (shader == null
                    || Math.abs(rect.left - lastL) > 0.25f || Math.abs(rect.top - lastT) > 0.25f
                    || Math.abs(rect.right - lastR) > 0.25f || Math.abs(rect.bottom - lastB) > 0.25f
                    || Math.abs(alphaScale - lastAlpha) > 0.015f || Math.abs(extraDegrees - lastDeg) > 0.2f) {
                lastL = rect.left;
                lastT = rect.top;
                lastR = rect.right;
                lastB = rect.bottom;
                lastAlpha = alphaScale;
                lastDeg = extraDegrees;

                double rad = extraDegrees * Math.PI / 180.0;
                float c = (float) Math.cos(rad);
                float s = (float) Math.sin(rad);
                float cx = rect.centerX();
                float cy = rect.centerY();
                float halfW = rect.width() * 0.5f;
                float halfH = rect.height() * 0.5f;

                int aHigh = Math.min(255, Math.round(220 * alphaScale));
                int aLow = Math.min(255, Math.round(32 * alphaScale));
                int aMid = Math.min(255, Math.round(98 * alphaScale));
                colors[0] = Color.argb(aHigh, 255, 255, 255);
                colors[1] = Color.argb(aLow, 255, 255, 255);
                colors[2] = Color.argb(aMid, 255, 255, 255);

                shader = new LinearGradient(
                        cx + s * halfW, cy - c * halfH,
                        cx - s * halfW, cy + c * halfH,
                        colors, stops, Shader.TileMode.CLAMP);
            }
            paint.setStrokeWidth(strokePx);
            paint.setShader(shader);
            canvas.drawRoundRect(rect, radius, radius, paint);
        }
    }

    /** Zero-allocation top specular sheen for depth inside glass capsules. */
    private static final class GlassSheenCache {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] colors = new int[3];
        private final float[] stops = new float[]{0f, 0.42f, 1f};
        private LinearGradient shader;
        private float lastTop, lastBottom;
        private boolean lastDark;

        GlassSheenCache() {
            paint.setStyle(Paint.Style.FILL);
        }

        void draw(Canvas canvas, RectF rect, float radius, boolean dark) {
            if (shader == null || Math.abs(rect.top - lastTop) > 0.25f
                    || Math.abs(rect.bottom - lastBottom) > 0.25f || lastDark != dark) {
                lastTop = rect.top;
                lastBottom = rect.bottom;
                lastDark = dark;
                colors[0] = dark ? 0x20FFFFFF : 0x36FFFFFF;
                colors[1] = 0x05FFFFFF;
                colors[2] = dark ? 0x18000000 : 0x08000000;
                shader = new LinearGradient(
                        rect.centerX(), rect.top, rect.centerX(), rect.bottom,
                        colors, stops, Shader.TileMode.CLAMP);
            }
            paint.setShader(shader);
            canvas.drawRoundRect(rect, radius, radius, paint);
        }
    }

    private static final class Controller implements
            View.OnAttachStateChangeListener,
            View.OnLayoutChangeListener,
            ViewTreeObserver.OnPreDrawListener,
            ViewTreeObserver.OnScrollChangedListener,
            ViewTreeObserver.OnGlobalLayoutListener,
            ViewTreeObserver.OnWindowFocusChangeListener,
            Choreographer.FrameCallback {

        private final ViewGroup bar;
        private final float density;
        private final float touchSlopSq;

        private final GlassBackgroundDrawable bgDrawable;
        private final GlassOverlayDrawable fgDrawable;

        private RuntimeShader barShader;
        private RuntimeShader pillDispersionShader;
        private RuntimeShader highlightShader;
        private RuntimeShader miniLensShader;

        private RenderNode backdropNode;
        private RenderNode barGlassNode;
        private RenderNode pillCombinedNode;
        private RenderNode pillGlassNode;

        private RenderEffect baseEffect;
        private float baseEffectBlurPx = -1f;
        private final float[] barKey = new float[8];
        private final float[] barKeyLast = new float[8];
        private final float[] capsuleRadii = new float[4];
        private final float[] pillRadii = new float[4];
        private final float[] miniRadii = new float[4];
        private boolean barValid = false;

        private final ArrayList<View> visibleTabs = new ArrayList<>();
        private final ArrayList<RectF> tabRects = new ArrayList<>();
        private final ArrayList<RectF> rectPool = new ArrayList<>();
        private float tabsTop = 0f;
        private float tabsBottom = 0f;
        private View plusTabView;
        private long lastPlusScanMs = 0L;
        private long lastTabScanMs = 0L;
        private int lastTabCount = -1;
        private boolean tabsDirty = true;

        private Class<?> cachedTabClass;
        private Method cachedGetItemData;
        private Class<?> cachedItemDataClass;
        private Method cachedGetItemId;
        private Method cachedIsChecked;
        private Method cachedMatGetIcon;
        private boolean cachedMatGetIconTried = false;
        private boolean cachedThemeDark;
        private long lastThemeCheckMs;

        private final RectF outerRect = new RectF();
        private final RectF pillRect = new RectF();
        private final Path clipPath = new Path();
        private final Path capsulePath = new Path();
        private float capsuleRadius = 0f;
        private float capFrozenH = -1f;
        private float capFrozenBarW = -1f;
        private float capFrozenBarH = -1f;
        private float tabsCenterY = 0f;
        private final BloomRimCache barBloom = new BloomRimCache();
        private final GlassSheenCache barSheen = new GlassSheenCache();
        private final BloomRimCache pillBloom = new BloomRimCache();
        private final float[] tmpCX = new float[1];
        private final float[] tmpW = new float[1];

        private final HashSet<View> ancestorSet = new HashSet<>();
        private final ArrayList<View> baseChain = new ArrayList<>();
        private final int[] tmpLoc3 = new int[2];
        private Drawable themeWindowBg;
        private long lastAncestorMs = 0L;
        private int lastAncestorMiniCount = -1;

        private boolean barBackdropDirty = true;
        private boolean miniBackdropDirty = true;
        private long lastBarCaptureMs = 0L;
        private long lastMiniCaptureMs = 0L;
        private long lastPreDrawMs = 0L;
        private boolean wasBarShown = false;
        private int lastBarWinX = Integer.MIN_VALUE, lastBarWinY = Integer.MIN_VALUE;
        private int lastSheetTop = Integer.MIN_VALUE;

        private final WeakHashMap<View, Drawable> miniOriginalBg = new WeakHashMap<>();
        private final WeakHashMap<View, MiniPlayerGlassDrawable> miniDrawables = new WeakHashMap<>();
        private final WeakHashMap<View, MiniPageViews> miniPageViews = new WeakHashMap<>();
        private final ArrayList<View> miniPagesList = new ArrayList<>(4);
        private ViewGroup miniPager;
        private View miniPageRoot;
        private long lastPageScanMs = 0L;
        private long lastMiniDiscoveryMs = 0L;

        private int idFollowBtn = -1;
        private int idLikeBtn = -1;
        private int idPlayPauseBtn = -1;
        private int idFooterTitle = -1;
        private int idFooterUser = -1;
        private boolean miniIdsResolved = false;

        private final ArrayList<ViewGroup> clipTouched = new ArrayList<>();
        private final ArrayList<Boolean> clipPrev = new ArrayList<>();
        private boolean overflowOn = false;
        private final int[] tmpLoc = new int[2];
        private final int[] tmpLoc2 = new int[2];
        private final int[] tmpRowA = new int[2];
        private final int[] tmpRowB = new int[2];
        private final Rect tmpVisRect = new Rect();

        private boolean attached = false;
        private boolean capturing = false;
        private long lastHardResetMs = 0L;
        private boolean barCaptured = false;
        private long boostUntilMs = 0L;
        private long lastMiniSlowSearchMs = 0L;
        private long focusLostAtMs = 0L;
        private boolean activityWasStopped = false;
        private Application lifecycleApp;
        private Activity lifecycleActivity;
        private final int[] miniPosX = new int[8];
        private final int[] miniPosY = new int[8];
        private final int[] miniPosA = new int[8];
        private final int[] tmpLocMini = new int[2];
        private boolean frameScheduled = false;
        private boolean failureLogged = false;
        private boolean followSkipArmed = false;
        private long lastFrameNs = 0L;
        private long lastMiniSearchMs = 0L;

        private View miniPlayerPill;
        private View miniPlayerSheet;

        private Window hookedWindow;
        private Window.Callback origWindowCallback;
        private Window.Callback proxyWindowCallback;
        private volatile boolean hookActive = false;
        private boolean windowHooked = false;
        private ViewTreeObserver registeredObserver;

        private int currentIndex = 0;
        private float springValue = 0f, springVel = 0f, springTarget = 0f;
        private float pressProgress = 0f, pressVel = 0f, pressTarget = 0f;
        private float scaleX = 1f, scaleXVel = 0f, scaleXTarget = 1f;
        private float scaleY = 1f, scaleYVel = 0f, scaleYTarget = 1f;
        private float dragVelocity = 0f;
        private float spX = 0f, spV = 0f;

        private boolean directBarCapture = false;
        private boolean trackingTouch = false;
        private boolean isDragging = false;
        private float downX, downY, lastTouchX;
        private int touchStartIndex = 0;
        private int touchDownTargetIndex = 0;

        private static final class MiniPageViews {
            boolean scanned;
            int lastChildCount = -1;
            View followBtn;
            View likeBtn;
            View playPauseBtn;
            TextView titleTv;
            TextView userTv;
        }

        Controller(ViewGroup bar) {
            this.bar = bar;
            this.density = bar.getResources().getDisplayMetrics().density;
            float slop = ViewConfiguration.get(bar.getContext()).getScaledTouchSlop();
            this.touchSlopSq = slop * slop;
            this.bgDrawable = new GlassBackgroundDrawable();
            this.fgDrawable = new GlassOverlayDrawable();
            if (Build.VERSION.SDK_INT >= 33) {
                barShader = safeShader(LiquidGlassControls.PILL_REFRACTION_DISPERSION_SHADER);
                pillDispersionShader = safeShader(LiquidGlassControls.PILL_REFRACTION_DISPERSION_SHADER);
                miniLensShader = safeShader(LiquidGlassControls.PILL_REFRACTION_DISPERSION_SHADER);
                highlightShader = safeShader(INTERACTIVE_HIGHLIGHT_SHADER);
            }
        }

        private RuntimeShader safeShader(String src) {
            try {
                return new RuntimeShader(src);
            } catch (Throwable t) {
                logOnce(t);
                return null;
            }
        }

        private int failureCount = 0;

        private void logOnce(Throwable t) {
            if (failureCount >= 5) return;
            failureCount++;
            failureLogged = true;
            Log.e(TAG, "liquid glass failure (logged once)", t);
        }

        private void applyBarMaterialOverrides() {
            try {
                bar.getClass().getMethod("setItemActiveIndicatorEnabled", boolean.class).invoke(bar, false);
            } catch (Throwable ignored) {
            }
            try {
                bar.getClass().getMethod("setItemHorizontalTranslationEnabled", boolean.class).invoke(bar, false);
            } catch (Throwable ignored) {
            }
            try {
                bar.getClass().getMethod("setItemIconTintList", ColorStateList.class).invoke(bar, (Object) null);
            } catch (Throwable ignored) {
            }
            try {
                bar.getClass().getMethod("setItemIconSize", int.class).invoke(bar, dp(TAB_ICON_SIZE_DP));
            } catch (Throwable ignored) {
            }
            try {
                bar.getClass().getMethod("setItemPaddingTop", int.class).invoke(bar, dp(6f));
                bar.getClass().getMethod("setItemPaddingBottom", int.class).invoke(bar, dp(6f));
            } catch (Throwable ignored) {
            }
        }

        private void ensureBarDecorationsAttached(boolean forceReattach) {
            boolean bgReplaced = bar.getBackground() != bgDrawable;
            if (bgReplaced) {
                bar.setBackground(bgDrawable);
                barValid = false;
                barBackdropDirty = true;
            }
            if (bar.willNotDraw()) {
                bar.setWillNotDraw(false);
            }
            int bw = bar.getWidth();
            int bh = bar.getHeight();
            if (bw > 0 && bh > 0) {
                Rect fb = fgDrawable.getBounds();
                if (fb.width() != bw || fb.height() != bh) {
                    fgDrawable.setBounds(0, 0, bw, bh);
                }
            }
            if (forceReattach || bgReplaced) {
                try {
                    bar.getOverlay().remove(fgDrawable);
                    bar.getOverlay().add(fgDrawable);
                } catch (Throwable ignored) {
                }
                applyBarMaterialOverrides();
            }
        }

        /**
         * Cheap, non-destructive refresh: keeps every RenderNode alive and only forces the glass to be
         * captured and re-recorded again. Safe to run at any time (idle gaps, focus blips).
         */
        private void softRefresh() {
            if (!attached) return;
            barCaptured = false;
            barValid = false;
            barBackdropDirty = true;
            miniBackdropDirty = true;
            tabsDirty = true;
            for (int i = 0; i < miniPagesList.size(); i++) {
                MiniPlayerGlassDrawable md = miniDrawables.get(miniPagesList.get(i));
                if (md != null) {
                    md.valid = false;
                    md.captured = false;
                }
            }
        }

        /**
         * Real return to the app (activity restarted, window refocused after a while). The hardware renderer
         * may have dropped every display list and effect layer, so all nodes are rebuilt from scratch and the
         * backdrop is captured again on the next frames.
         */
        private void recoverAfterResume() {
            if (!attached) return;
            long now = SystemClock.uptimeMillis();
            lastHardResetMs = now;
            boostUntilMs = now + INSTALL_BOOST_MS;
            lastMiniDiscoveryMs = 0L;
            barCaptured = false;
            barValid = false;
            barBackdropDirty = true;
            miniBackdropDirty = true;
            tabsDirty = true;
            baseEffect = null;
            backdropNode = null;
            barGlassNode = null;
            pillCombinedNode = null;
            pillGlassNode = null;
            for (int i = 0; i < miniPagesList.size(); i++) {
                MiniPlayerGlassDrawable md = miniDrawables.get(miniPagesList.get(i));
                if (md != null) {
                    md.valid = false;
                    md.captured = false;
                    md.glassNode = null;
                    md.backdropNode = null;
                }
            }
            if (hookedWindow == null || hookedWindow.getCallback() != proxyWindowCallback) {
                windowHooked = false;
                hookWindowTouch();
            }
            ensureBarDecorationsAttached(true);
            syncTabState(true);
            bar.invalidate();
        }

        private final Application.ActivityLifecycleCallbacks lifecycleCallbacks =
                new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityCreated(Activity a, android.os.Bundle b) {
                    }

                    @Override
                    public void onActivityStarted(Activity a) {
                    }

                    @Override
                    public void onActivityResumed(Activity a) {
                        if (a != lifecycleActivity || !activityWasStopped) return;
                        activityWasStopped = false;
                        bar.post(() -> {
                            if (attached) recoverAfterResume();
                        });
                    }

                    @Override
                    public void onActivityPaused(Activity a) {
                    }

                    @Override
                    public void onActivityStopped(Activity a) {
                        if (a == lifecycleActivity) activityWasStopped = true;
                    }

                    @Override
                    public void onActivitySaveInstanceState(Activity a, android.os.Bundle b) {
                    }

                    @Override
                    public void onActivityDestroyed(Activity a) {
                    }
                };

        private void registerLifecycle() {
            if (lifecycleApp != null) return;
            try {
                Activity act = findActivity(bar.getContext());
                if (act == null) return;
                Application app = act.getApplication();
                if (app == null) return;
                lifecycleActivity = act;
                activityWasStopped = false;
                app.registerActivityLifecycleCallbacks(lifecycleCallbacks);
                lifecycleApp = app;
            } catch (Throwable t) {
                logOnce(t);
            }
        }

        private void unregisterLifecycle() {
            Application app = lifecycleApp;
            lifecycleApp = null;
            lifecycleActivity = null;
            activityWasStopped = false;
            if (app == null) return;
            try {
                app.unregisterActivityLifecycleCallbacks(lifecycleCallbacks);
            } catch (Throwable ignored) {
            }
        }

        void install() {
            bar.setWillNotDraw(false);
            bar.setBackground(bgDrawable);
            bar.getOverlay().add(fgDrawable);
            applyBarMaterialOverrides();
            bar.addOnAttachStateChangeListener(this);
            bar.addOnLayoutChangeListener(this);
            if (bar.isAttachedToWindow()) onViewAttachedToWindow(bar);
        }

        void onNavModelUpdated() {
            tabsDirty = true;
            barBackdropDirty = true;
            bar.post(() -> {
                if (!attached) return;
                tabsDirty = true;
                barBackdropDirty = true;
                ensureBarDecorationsAttached(false);
                syncTabState(false);
                bar.invalidate();
            });
        }

        void wakeMiniVisualizer() {
            if (!attached) return;
            bar.post(() -> {
                if (!attached || isMiniVisualizerBlocked()) return;
                for (int i = 0; i < miniPagesList.size(); i++) {
                    View page = miniPagesList.get(i);
                    if (page != null && page.isAttachedToWindow() && page.isShown()) {
                        page.postInvalidateOnAnimation();
                    }
                }
            });
        }

        private int lensPad() {
            return Math.round(dpf(LENS_OVERFLOW_DP));
        }

        private void setLensOverflow(boolean on) {
            if (on == overflowOn) return;
            overflowOn = on;
            if (on) {
                clipTouched.clear();
                clipPrev.clear();
                ViewParent p = bar.getParent();
                for (int i = 0; i < 4 && p instanceof ViewGroup; i++) {
                    ViewGroup vg = (ViewGroup) p;
                    clipTouched.add(vg);
                    clipPrev.add(vg.getClipChildren());
                    vg.setClipChildren(false);
                    p = vg.getParent();
                }
            } else {
                for (int i = 0; i < clipTouched.size(); i++) {
                    clipTouched.get(i).setClipChildren(clipPrev.get(i));
                }
                clipTouched.clear();
                clipPrev.clear();
            }
        }

        void teardown() {
            attached = false;
            setLensOverflow(false);
            try {
                bar.removeOnAttachStateChangeListener(this);
                bar.removeOnLayoutChangeListener(this);
                if (registeredObserver != null && registeredObserver.isAlive()) {
                    registeredObserver.removeOnPreDrawListener(this);
                    registeredObserver.removeOnScrollChangedListener(this);
                    registeredObserver.removeOnGlobalLayoutListener(this);
                    registeredObserver.removeOnWindowFocusChangeListener(this);
                }
                registeredObserver = null;
                bar.getOverlay().remove(fgDrawable);
                if (bar.getBackground() == bgDrawable) bar.setBackground(null);
            } catch (Throwable ignored) {
            }
            if (frameScheduled) {
                Choreographer.getInstance().removeFrameCallback(this);
                frameScheduled = false;
            }
            restoreAllMiniStyles();
            unhookWindowTouch();
            unregisterLifecycle();
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            if (attached) return;
            attached = true;
            barCaptured = false;
            boostUntilMs = SystemClock.uptimeMillis() + INSTALL_BOOST_MS;
            tabsDirty = true;
            barValid = false;
            barBackdropDirty = true;
            miniBackdropDirty = true;
            lastPreDrawMs = SystemClock.uptimeMillis();
            wasBarShown = bar.isShown();
            try {
                hookWindowTouch();
                registerLifecycle();
                ensureBarDecorationsAttached(true);
                registeredObserver = bar.getViewTreeObserver();
                registeredObserver.addOnPreDrawListener(this);
                registeredObserver.addOnScrollChangedListener(this);
                registeredObserver.addOnGlobalLayoutListener(this);
                registeredObserver.addOnWindowFocusChangeListener(this);
                syncTabState(true);
                locateAndStyleMiniPlayer();
                scheduleFrame();
            } catch (Throwable t) {
                logOnce(t);
            }
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            attached = false;
            try {
                if (registeredObserver != null && registeredObserver.isAlive()) {
                    registeredObserver.removeOnPreDrawListener(this);
                    registeredObserver.removeOnScrollChangedListener(this);
                    registeredObserver.removeOnGlobalLayoutListener(this);
                    registeredObserver.removeOnWindowFocusChangeListener(this);
                }
            } catch (Throwable ignored) {
            }
            registeredObserver = null;
            if (frameScheduled) {
                Choreographer.getInstance().removeFrameCallback(this);
                frameScheduled = false;
            }
            unhookWindowTouch();
            unregisterLifecycle();
            setLensOverflow(false);
            barValid = false;
        }

        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            long now = SystemClock.uptimeMillis();
            if (!hasFocus) {
                focusLostAtMs = now;
                return;
            }
            if (!attached) return;
            long lostFor = focusLostAtMs == 0L ? 0L : now - focusLostAtMs;
            focusLostAtMs = 0L;
            if (lostFor >= FOCUS_HARD_RESET_MS && now - lastHardResetMs > HARD_RESET_COOLDOWN_MS) {
                recoverAfterResume();
            } else {
                softRefresh();
            }
        }

        @Override
        public void onScrollChanged() {
            barBackdropDirty = true;
            miniBackdropDirty = true;
        }

        @Override
        public void onGlobalLayout() {
            barBackdropDirty = true;
            miniBackdropDirty = true;
            tabsDirty = true;
            lastMiniDiscoveryMs = 0L;
            // A layout pass is what creates the mini player: look for it on the very next frame.
            if (miniPlayerPill == null || !miniPlayerPill.isAttachedToWindow()) lastMiniSearchMs = 0L;
        }

        @Override
        public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                   int oldLeft, int oldTop, int oldRight, int oldBottom) {
            try {
                ensureBarDecorationsAttached(false);
                fgDrawable.setBounds(0, 0, right - left, bottom - top);
                tabsDirty = true;
                barBackdropDirty = true;
                syncTabState(false);
            } catch (Throwable t) {
                logOnce(t);
            }
        }

        private Activity findActivity(Context ctx) {
            Context cur = ctx;
            int guard = 0;
            while (cur instanceof ContextWrapper && guard < 12) {
                if (cur instanceof Activity) return (Activity) cur;
                cur = ((ContextWrapper) cur).getBaseContext();
                guard++;
            }
            return null;
        }

        private void hookWindowTouch() {
            if (windowHooked) return;
            Activity act = findActivity(bar.getContext());
            if (act == null) return;
            final Window win = act.getWindow();
            if (win == null) return;
            final Window.Callback orig = win.getCallback();
            if (orig == null) return;
            try {
                ClassLoader loader = orig.getClass().getClassLoader();
                if (loader == null) loader = Window.Callback.class.getClassLoader();
                Window.Callback proxy = (Window.Callback) Proxy.newProxyInstance(
                        loader,
                        new Class<?>[]{Window.Callback.class},
                        new InvocationHandler() {
                            @Override
                            public Object invoke(Object p, Method method, Object[] args) throws Throwable {
                                if (hookActive && args != null && args.length == 1
                                        && "dispatchTouchEvent".equals(method.getName())
                                        && args[0] instanceof MotionEvent) {
                                    try {
                                        if (interceptWindowTouch((MotionEvent) args[0])) {
                                            return Boolean.TRUE;
                                        }
                                    } catch (Throwable t) {
                                        logOnce(t);
                                    }
                                }
                                try {
                                    return method.invoke(orig, args);
                                } catch (InvocationTargetException e) {
                                    throw e.getCause() != null ? e.getCause() : e;
                                }
                            }
                        }
                );
                win.setCallback(proxy);
                hookedWindow = win;
                origWindowCallback = orig;
                proxyWindowCallback = proxy;
                hookActive = true;
                windowHooked = true;
            } catch (Throwable ignored) {
            }
        }

        private void unhookWindowTouch() {
            hookActive = false;
            Window w = hookedWindow;
            try {
                if (w != null && proxyWindowCallback != null && w.getCallback() == proxyWindowCallback) {
                    w.setCallback(origWindowCallback);
                }
            } catch (Throwable ignored) {
            }
            hookedWindow = null;
            proxyWindowCallback = null;
            origWindowCallback = null;
            windowHooked = false;
            directBarCapture = false;
        }

        private boolean isTouchInsideView(View v, float rawX, float rawY) {
            if (v == null || !v.isAttachedToWindow() || !v.isShown() || v.getWidth() <= 0) return false;
            v.getLocationOnScreen(tmpLoc2);
            return rawX >= tmpLoc2[0] && rawX <= tmpLoc2[0] + v.getWidth()
                    && rawY >= tmpLoc2[1] && rawY <= tmpLoc2[1] + v.getHeight();
        }

        private boolean interceptWindowTouch(MotionEvent ev) {
            if (!attached || !bar.isShown() || bar.getWidth() <= 0) return false;
            float rawX = ev.getRawX();
            float rawY = ev.getRawY();
            int action = ev.getActionMasked();
            bar.getLocationOnScreen(tmpLoc);
            float localX = rawX - tmpLoc[0];
            float localY = rawY - tmpLoc[1];
            updateGeometry();
            if (directBarCapture) {
                handleDirectBarTouch(action, localX, localY);
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    directBarCapture = false;
                }
                return true;
            }
            if (action == MotionEvent.ACTION_DOWN && !isPlayerExpanded()
                    && outerRect.width() > 0f
                    && localX >= outerRect.left - dpf(6f) && localX <= outerRect.right + dpf(6f)
                    && localY >= outerRect.top - dpf(8f) && localY <= outerRect.bottom + dpf(8f)
                    && isTouchInsideView(bar, rawX, rawY)) {
                directBarCapture = true;
                handleDirectBarTouch(action, localX, localY);
                return true;
            }
            return false;
        }

        private void handleDirectBarTouch(int action, float x, float y) {
            tabsDirty = true;
            syncTabState(false);
            int count = visibleTabs.size();
            if (count <= 0) return;
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    setLensOverflow(true);
                    trackingTouch = true;
                    isDragging = false;
                    downX = x;
                    downY = y;
                    lastTouchX = x;
                    touchStartIndex = currentIndex;
                    touchDownTargetIndex = indexAt(x);
                    springTarget = touchDownTargetIndex;
                    pressTarget = 1f;
                    scaleXTarget = 78f / 56f;
                    scaleYTarget = 78f / 56f;
                    scheduleFrame();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!trackingTouch) return;
                    float dx = x - downX;
                    float dy = y - downY;
                    if (!isDragging && (dx * dx + dy * dy) > touchSlopSq) {
                        isDragging = true;
                    }
                    if (isDragging) {
                        float stepDx = x - lastTouchX;
                        float tabW = avgTabWidth();
                        boolean isLtr = bar.getLayoutDirection() == View.LAYOUT_DIRECTION_LTR;
                        float deltaIdx = (stepDx / tabW) * (isLtr ? 1f : -1f);
                        springTarget = Math.max(0f, Math.min(count - 1f, springTarget + deltaIdx));
                        dragVelocity = deltaIdx * 12f;
                        scheduleFrame();
                    }
                    lastTouchX = x;
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!trackingTouch) return;
                    trackingTouch = false;
                    int target = action == MotionEvent.ACTION_CANCEL
                            ? touchStartIndex
                            : Math.max(0, Math.min(count - 1, Math.round(springTarget)));
                    pressTarget = 0f;
                    scaleXTarget = 1f;
                    scaleYTarget = 1f;
                    dragVelocity = 0f;
                    if (action == MotionEvent.ACTION_UP) {
                        int clickIdx = isDragging ? target : touchDownTargetIndex;
                        currentIndex = clickIdx;
                        springTarget = clickIdx;
                        dispatchTabClick(clickIdx);
                    } else {
                        springTarget = touchStartIndex;
                    }
                    isDragging = false;
                    scheduleFrame();
                    break;
                default:
                    break;
            }
        }

        private ViewGroup getMenuView() {
            if (bar.getChildCount() > 0 && bar.getChildAt(0) instanceof ViewGroup) {
                return (ViewGroup) bar.getChildAt(0);
            }
            return null;
        }

        private Object invokeItemData(View child) {
            try {
                Class<?> cls = child.getClass();
                if (cachedTabClass != cls) {
                    cachedTabClass = cls;
                    cachedGetItemData = cls.getMethod("getItemData");
                }
                return cachedGetItemData != null ? cachedGetItemData.invoke(child) : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private int getTabItemId(View child) {
            if (child == null) return View.NO_ID;
            try {
                Object itemData = invokeItemData(child);
                if (itemData != null) {
                    Class<?> cls = itemData.getClass();
                    if (cachedItemDataClass != cls) {
                        cachedItemDataClass = cls;
                        cachedGetItemId = cls.getMethod("getItemId");
                        cachedIsChecked = cls.getMethod("isChecked");
                    }
                    Object idObj = cachedGetItemId != null ? cachedGetItemId.invoke(itemData) : null;
                    if (idObj instanceof Integer) return (Integer) idObj;
                }
            } catch (Throwable ignored) {
            }
            return child.getId();
        }

        private boolean isTabViewSelected(View child) {
            if (child == null) return false;
            if (child.isSelected() || child.isActivated()) return true;
            try {
                Object itemData = invokeItemData(child);
                if (itemData != null) {
                    Class<?> cls = itemData.getClass();
                    if (cachedItemDataClass != cls) {
                        cachedItemDataClass = cls;
                        cachedGetItemId = cls.getMethod("getItemId");
                        cachedIsChecked = cls.getMethod("isChecked");
                    }
                    Object checked = cachedIsChecked != null ? cachedIsChecked.invoke(itemData) : null;
                    if (checked instanceof Boolean && (Boolean) checked) return true;
                }
            } catch (Throwable ignored) {
            }
            return false;
        }

        private static boolean isSearchToken(String s) {
            return s.contains("search") || s.contains("поиск")
                    || s.contains("tìm kiếm") || s.contains("tim kiem")
                    || s.contains("検索");
        }

        private static boolean isPlusToken(String s) {
            return s.contains("upload") || s.contains("create") || s.contains("plus")
                    || s.contains("record") || s.contains("compose")
                    || s.contains("tạo") || s.contains("tao moi")
                    || s.contains("создат") || s.contains("создай") || s.contains("загруз")
                    || s.contains("добавить")
                    || s.contains("作成") || s.contains("アップロード") || s.contains("レコード")
                    || s.contains("追加");
        }

        private static boolean isHomeToken(String s) {
            return s.contains("home") || s.contains("discover")
                    || s.contains("главная") || s.contains("trang chủ") || s.contains("ホーム");
        }

        private static boolean isFeedToken(String s) {
            return s.contains("feed") || s.contains("stream")
                    || s.contains("лента") || s.contains("bảng tin") || s.contains("フィード");
        }

        private static boolean isLibraryToken(String s) {
            return s.contains("library") || s.contains("collection")
                    || s.contains("архив") || s.contains("библиот") || s.contains("thư viện") || s.contains("ライブラリ");
        }

        private int classifyTextDeep(View v) {
            if (v instanceof TextView) {
                CharSequence t = ((TextView) v).getText();
                if (t != null && t.length() > 0) {
                    String s = t.toString().toLowerCase(Locale.ROOT);
                    if (isPlusToken(s)) return KIND_PLUS;
                    if (isHomeToken(s)) return KIND_HOME;
                    if (isFeedToken(s)) return KIND_FEED;
                    if (isSearchToken(s)) return KIND_SEARCH;
                    if (isLibraryToken(s)) return KIND_LIBRARY;
                }
            } else if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    int r = classifyTextDeep(vg.getChildAt(i));
                    if (r != KIND_UNKNOWN) return r;
                }
            }
            return KIND_UNKNOWN;
        }

        private int classifyTabView(View child, int childIndex) {
            if (child == null) return KIND_UNKNOWN;
            int itemId = getTabItemId(child);
            HashMap<Integer, Integer> byIdx = NAV_KIND_BY_INDEX;
            if (!byIdx.isEmpty()) {
                Integer k = byIdx.get(itemId);
                if (k != null) return k;
            }
            if (itemId != View.NO_ID && itemId != 0) {
                Integer k = NAV_KIND_BY_NAME_RES.get(itemId);
                if (k != null) return k;
                k = NAV_KIND_BY_ICON_RES.get(itemId);
                if (k != null) return k;
                try {
                    String entry = child.getResources().getResourceEntryName(itemId).toLowerCase(Locale.ROOT);
                    if (isPlusToken(entry)) return KIND_PLUS;
                    if (isHomeToken(entry)) return KIND_HOME;
                    if (isFeedToken(entry)) return KIND_FEED;
                    if (isSearchToken(entry)) return KIND_SEARCH;
                    if (isLibraryToken(entry)) return KIND_LIBRARY;
                } catch (Throwable ignored) {
                }
            }
            CharSequence cd = child.getContentDescription();
            if (cd != null && cd.length() > 0) {
                String s = cd.toString().toLowerCase(Locale.ROOT);
                if (isPlusToken(s)) return KIND_PLUS;
                if (isHomeToken(s)) return KIND_HOME;
                if (isFeedToken(s)) return KIND_FEED;
                if (isSearchToken(s)) return KIND_SEARCH;
                if (isLibraryToken(s)) return KIND_LIBRARY;
            }
            int fromText = classifyTextDeep(child);
            if (fromText != KIND_UNKNOWN) return fromText;
            if (!byIdx.isEmpty()) {
                Integer k = byIdx.get(childIndex);
                if (k != null) return k;
            }
            return KIND_UNKNOWN;
        }

        private boolean isSearchTabView(View child, int childIndex) {
            return classifyTabView(child, childIndex) == KIND_SEARCH;
        }

        private void dispatchTabClick(int visibleIndex) {
            if (visibleIndex < 0 || visibleIndex >= visibleTabs.size()) return;
            final View tabView = visibleTabs.get(visibleIndex);
            boolean beforeSelected = isTabViewSelected(tabView);
            boolean handled = false;
            try {
                handled = tabView.performClick();
            } catch (Throwable ignored) {
            }
            if (!handled && tabView != plusTabView && !beforeSelected && !isTabViewSelected(tabView)) {
                int itemId = getTabItemId(tabView);
                if (itemId != View.NO_ID) {
                    try {
                        bar.getClass().getMethod("setSelectedItemId", int.class).invoke(bar, itemId);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (!beforeSelected && tabView != plusTabView && isSearchTabView(tabView, visibleIndex)) {
                final long startMs = SystemClock.uptimeMillis();
                final long[] lastLayout = {startMs};
                final View root = bar.getRootView();
                final ViewTreeObserver.OnGlobalLayoutListener layoutListener =
                        () -> lastLayout[0] = SystemClock.uptimeMillis();
                root.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
                bar.postOnAnimation(new Runnable() {
                    @Override
                    public void run() {
                        long now = SystemClock.uptimeMillis();
                        boolean timeout = now - startMs > 600L;
                        boolean settled = now - startMs >= 120L && now - lastLayout[0] >= 60L;
                        boolean alive = attached && tabView.isAttachedToWindow();
                        if (!alive || timeout || settled) {
                            ViewTreeObserver vto = root.getViewTreeObserver();
                            if (vto.isAlive()) vto.removeOnGlobalLayoutListener(layoutListener);
                            if (alive) {
                                try {
                                    tabView.performClick();
                                } catch (Throwable ignored) {
                                }
                            }
                            return;
                        }
                        bar.postOnAnimation(this);
                    }
                });
            }
        }

        private int indexAt(float x) {
            int count = tabRects.size();
            if (count <= 0) return 0;
            int bestIdx = 0;
            float bestDist = Float.MAX_VALUE;
            for (int i = 0; i < count; i++) {
                RectF r = tabRects.get(i);
                if (x >= r.left && x <= r.right) return i;
                float dist = Math.abs(x - r.centerX());
                if (dist < bestDist) {
                    bestDist = dist;
                    bestIdx = i;
                }
            }
            return bestIdx;
        }

        private float avgTabWidth() {
            int fallbackDiv = Math.max(1, visibleTabs.size());
            if (tabRects.isEmpty()) return Math.max(1f, bar.getWidth() / (float) (fallbackDiv > 0 ? fallbackDiv : 4));
            float sum = 0f;
            for (RectF r : tabRects) sum += r.width();
            return Math.max(1f, sum / tabRects.size());
        }

        private RectF obtainRect(int index) {
            while (rectPool.size() <= index) rectPool.add(new RectF());
            return rectPool.get(index);
        }

        private void clearBackground(View v) {
            Drawable bg = v.getBackground();
            if (bg == null) return;
            if (bg instanceof ColorDrawable && ((ColorDrawable) bg).getColor() == Color.TRANSPARENT) return;
            v.setBackgroundColor(Color.TRANSPARENT);
        }

        private void clearCardLook(View v) {
            if (!v.getClass().getName().contains("CardView")) return;
            try {
                v.getClass().getMethod("setCardBackgroundColor", int.class).invoke(v, Color.TRANSPARENT);
                v.getClass().getMethod("setCardElevation", float.class).invoke(v, 0f);
            } catch (Throwable ignored) {
            }
        }

        private void clearBackgroundsDeep(View v) {
            clearBackground(v);
            clearCardLook(v);
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    clearBackgroundsDeep(vg.getChildAt(i));
                }
            }
        }

        private void hideLabelsDeep(View v) {
            if (v instanceof TextView) {
                if (v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
            } else if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    hideLabelsDeep(vg.getChildAt(i));
                }
            }
        }

        private ImageView findIcon(View v) {
            if (v instanceof ImageView) return (ImageView) v;
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    ImageView r = findIcon(vg.getChildAt(i));
                    if (r != null) return r;
                }
            }
            return null;
        }

        private void ensureIconBoxSize(ImageView icon, View tab, int targetPx) {
            ViewGroup.LayoutParams raw = icon.getLayoutParams();
            if (raw != null && (raw.width != targetPx || raw.height != targetPx)) {
                raw.width = targetPx;
                raw.height = targetPx;
                icon.setLayoutParams(raw);
            }
            ViewParent p = icon.getParent();
            while (p instanceof ViewGroup && p != tab) {
                ViewGroup vg = (ViewGroup) p;
                if (vg.getClipChildren()) vg.setClipChildren(false);
                if (vg.getClipToPadding()) vg.setClipToPadding(false);
                p = vg.getParent();
            }
        }

        private void centerPlusIconView(ImageView icon, View tab) {
            if (tab.getPaddingTop() != 0 || tab.getPaddingBottom() != 0) {
                tab.setPadding(tab.getPaddingLeft(), 0, tab.getPaddingRight(), 0);
            }
            if (tab instanceof ViewGroup && ((ViewGroup) tab).getClipChildren()) {
                ((ViewGroup) tab).setClipChildren(false);
            }
            if (icon.getScaleType() != ImageView.ScaleType.CENTER) {
                icon.setScaleType(ImageView.ScaleType.CENTER);
            }
            if (icon.getPaddingTop() != 0 || icon.getPaddingBottom() != 0
                    || icon.getPaddingLeft() != 0 || icon.getPaddingRight() != 0) {
                icon.setPadding(0, 0, 0, 0);
            }
            boolean lpChanged = false;
            View cur = icon;
            while (cur != null && cur != tab) {
                ViewParent p = cur.getParent();
                if (p instanceof LinearLayout) {
                    LinearLayout ll = (LinearLayout) p;
                    if (ll.getGravity() != Gravity.CENTER) ll.setGravity(Gravity.CENTER);
                }
                if (p instanceof ViewGroup && ((ViewGroup) p).getClipChildren()) {
                    ((ViewGroup) p).setClipChildren(false);
                }
                ViewGroup.LayoutParams raw = cur.getLayoutParams();
                if (raw instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
                    boolean needSize = cur == icon && (lp.width != ViewGroup.LayoutParams.WRAP_CONTENT
                            || lp.height != ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (lp.gravity != Gravity.CENTER || lp.topMargin != 0 || lp.bottomMargin != 0 || needSize) {
                        lp.gravity = Gravity.CENTER;
                        lp.topMargin = 0;
                        lp.bottomMargin = 0;
                        if (needSize) {
                            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                        }
                        cur.setLayoutParams(lp);
                        lpChanged = true;
                    }
                } else if (raw instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) raw;
                    boolean needSize = cur == icon && (lp.width != ViewGroup.LayoutParams.WRAP_CONTENT
                            || lp.height != ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (lp.gravity != Gravity.CENTER || lp.topMargin != 0 || lp.bottomMargin != 0 || needSize) {
                        lp.gravity = Gravity.CENTER;
                        lp.topMargin = 0;
                        lp.bottomMargin = 0;
                        if (needSize) {
                            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                        }
                        cur.setLayoutParams(lp);
                        lpChanged = true;
                    }
                } else if (raw instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
                    if (lp.topMargin != 0 || lp.bottomMargin != 0) {
                        lp.topMargin = 0;
                        lp.bottomMargin = 0;
                        cur.setLayoutParams(lp);
                        lpChanged = true;
                    }
                }
                if (p instanceof View && p != tab) {
                    View pv = (View) p;
                    if (pv.getPaddingTop() != 0 || pv.getPaddingBottom() != 0) {
                        pv.setPadding(pv.getPaddingLeft(), 0, pv.getPaddingRight(), 0);
                    }
                    cur = pv;
                } else {
                    break;
                }
            }
            if (!lpChanged && tab.getHeight() > 0 && icon.getHeight() > 0) {
                float iconYInTab = 0f;
                View w = icon;
                while (w != null && w != tab) {
                    iconYInTab += w.getTop();
                    ViewParent parent = w.getParent();
                    if (parent instanceof View && parent != tab) {
                        iconYInTab += ((View) parent).getTranslationY();
                        w = (View) parent;
                    } else {
                        break;
                    }
                }
                float desiredCenterY = tab.getHeight() * 0.5f;
                float currentCenterY = iconYInTab + icon.getHeight() * 0.5f;
                float targetTy = desiredCenterY - currentCenterY;
                if (Math.abs(targetTy - icon.getTranslationY()) > 0.5f) {
                    icon.setTranslationY(targetTy);
                }
            }
        }

        private void stylePlusTab(View tab) {
            clearBackgroundsDeep(tab);
            hideLabelsDeep(tab);
            ImageView icon = findIcon(tab);
            if (icon != null) {
                if (icon.getImageTintList() != null) icon.setImageTintList(null);
                centerPlusIconView(icon, tab);
                boolean dark = isDarkTheme();
                Drawable cur = icon.getDrawable();
                if (!(cur instanceof PlusIconDrawable) || ((PlusIconDrawable) cur).dark != dark) {
                    icon.setImageDrawable(new PlusIconDrawable(density, dark));
                }
            }
        }

        private void styleRegularTab(View tab, int kind, boolean selected, boolean dark) {
            ImageView icon = findIcon(tab);
            if (icon != null) {
                int targetPx = dp(TAB_ICON_SIZE_DP);
                ensureIconBoxSize(icon, tab, targetPx);
                if (kind == KIND_HOME || kind == KIND_FEED || kind == KIND_SEARCH || kind == KIND_LIBRARY) {
                    if (icon.getImageTintList() != null) icon.setImageTintList(null);
                    Drawable cur = icon.getDrawable();
                    if (cur instanceof GlassTabIconDrawable && ((GlassTabIconDrawable) cur).kind == kind) {
                        ((GlassTabIconDrawable) cur).setState(selected, dark);
                    } else {
                        icon.setImageDrawable(new GlassTabIconDrawable(kind, density, selected, dark));
                    }
                } else {
                    int tintColor = selected
                            ? (dark ? 0xFFFFFFFF : 0xFF141418)
                            : (dark ? 0x99FFFFFF : 0x80000000);
                    ColorStateList curTint = icon.getImageTintList();
                    if (curTint == null || curTint.getDefaultColor() != tintColor) {
                        icon.setImageTintList(ColorStateList.valueOf(tintColor));
                    }
                }
            }
            int labelColor = selected
                    ? (dark ? 0xFFFFFFFF : 0xFF141418)
                    : (dark ? 0xFFAAB0BA : 0xFF5A5E66);
            styleTabLabels(tab, labelColor);
        }

        private void styleTabLabels(View v, int textColor) {
            if (v instanceof TextView) {
                TextView tv = (TextView) v;
                float wantPx = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_SP, 9.5f, tv.getResources().getDisplayMetrics());
                if (Math.abs(tv.getTextSize() - wantPx) > 0.05f) {
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                }
                if (tv.getMaxLines() != 1
                        || !(tv.getTransformationMethod() instanceof SingleLineTransformationMethod)) {
                    tv.setSingleLine(true);
                }
                if (tv.getCurrentTextColor() != textColor) {
                    tv.setTextColor(textColor);
                }
            } else if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    styleTabLabels(vg.getChildAt(i), textColor);
                }
            }
        }

        private void ensureMenuBounds(ViewGroup menu) {
            int barW = bar.getWidth();
            if (barW <= 0) return;
            if (menu.getPaddingLeft() != 0 || menu.getPaddingRight() != 0) {
                menu.setPadding(0, menu.getPaddingTop(), 0, menu.getPaddingBottom());
            }
            int availW = Math.max(dp(120f), barW - bar.getPaddingLeft() - bar.getPaddingRight());
            int outerMargin = dp(CAPSULE_MARGIN_DP);
            int innerPad = dp(CAPSULE_INNER_PAD_DP);
            int menuMargin = outerMargin + innerPad;
            int targetW = Math.max(dp(120f), availW - 2 * menuMargin);
            int targetH = dp(MENU_HEIGHT_DP);
            ViewGroup.LayoutParams raw = menu.getLayoutParams();
            if (raw instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
                int gravity = Gravity.LEFT | Gravity.CENTER_VERTICAL;
                if (lp.width != targetW || lp.height != targetH || lp.leftMargin != menuMargin
                        || lp.rightMargin != 0 || lp.gravity != gravity) {
                    lp.width = targetW;
                    lp.height = targetH;
                    lp.leftMargin = menuMargin;
                    lp.rightMargin = 0;
                    lp.gravity = gravity;
                    menu.setLayoutParams(lp);
                }
            } else if (raw instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
                if (lp.width != targetW || lp.height != targetH || lp.leftMargin != menuMargin
                        || lp.rightMargin != menuMargin) {
                    lp.width = targetW;
                    lp.height = targetH;
                    lp.leftMargin = menuMargin;
                    lp.rightMargin = menuMargin;
                    menu.setLayoutParams(lp);
                }
            }
        }

        private void syncTabState(boolean snap) {
            long nowMs = SystemClock.uptimeMillis();
            if (!snap && !tabsDirty && !trackingTouch && (nowMs - lastTabScanMs) < TAB_RESCAN_INTERVAL_MS) {
                return;
            }
            tabsDirty = false;
            lastTabScanMs = nowMs;

            ViewGroup menu = getMenuView();
            if (menu == null) return;
            clearBackground(menu);
            ensureMenuBounds(menu);

            int rawCount = menu.getChildCount();
            if (rawCount <= 0) return;

            visibleTabs.clear();
            tabRects.clear();

            boolean scanPlus = snap || nowMs - lastPlusScanMs > 500L;
            if (scanPlus) {
                lastPlusScanMs = nowMs;
                plusTabView = null;
            }

            boolean dark = isDarkTheme();
            int selected = -1;
            float menuLeft = menu.getLeft();
            float menuTop = menu.getTop();
            float minTop = Float.MAX_VALUE;
            float maxBottom = -Float.MAX_VALUE;

            for (int i = 0; i < rawCount; i++) {
                View child = menu.getChildAt(i);
                clearBackground(child);
                int kind = classifyTabView(child, i);
                boolean isPlus = kind == KIND_PLUS || (!scanPlus && child == plusTabView);
                if (isPlus) {
                    plusTabView = child;
                    stylePlusTab(child);
                } else {
                    styleRegularTab(child, kind, isTabViewSelected(child), dark);
                }
                if (child.getVisibility() == View.VISIBLE && child.getWidth() > 0 && child.getHeight() > 0) {
                    int visIdx = visibleTabs.size();
                    visibleTabs.add(child);
                    RectF r = obtainRect(visIdx);
                    r.set(
                            menuLeft + child.getLeft(),
                            menuTop + child.getTop(),
                            menuLeft + child.getRight(),
                            menuTop + child.getBottom()
                    );
                    tabRects.add(r);
                    if (r.top < minTop) minTop = r.top;
                    if (r.bottom > maxBottom) maxBottom = r.bottom;
                    if (isTabViewSelected(child)) selected = visIdx;
                }
            }

            int count = visibleTabs.size();
            if (count <= 0) return;
            tabsTop = minTop;
            tabsBottom = maxBottom;
            float centerSum = 0f;
            for (int i = 0; i < tabRects.size(); i++) centerSum += tabRects.get(i).centerY();
            tabsCenterY = centerSum / tabRects.size();

            boolean countChanged = count != lastTabCount;
            lastTabCount = count;

            if (currentIndex >= count) currentIndex = count - 1;
            if (selected >= 0 && !trackingTouch && (selected != currentIndex || snap || countChanged)) {
                currentIndex = Math.max(0, Math.min(count - 1, selected));
                springTarget = currentIndex;
                if (snap || countChanged) {
                    springValue = springTarget;
                    springVel = 0f;
                    bar.invalidate();
                } else {
                    triggerTapPulse();
                }
                scheduleFrame();
            } else if (countChanged) {
                springTarget = currentIndex;
                springValue = springTarget;
                bar.invalidate();
            }
        }

        private void triggerTapPulse() {
            pressTarget = 1f;
            scaleXTarget = 78f / 56f;
            scaleYTarget = 78f / 56f;
            bar.postDelayed(() -> {
                if (!trackingTouch) {
                    pressTarget = 0f;
                    scaleXTarget = 1f;
                    scaleYTarget = 1f;
                    scheduleFrame();
                }
            }, 140L);
        }

        private void scheduleFrame() {
            if (!frameScheduled && attached) {
                frameScheduled = true;
                lastFrameNs = SystemClock.elapsedRealtimeNanos();
                Choreographer.getInstance().postFrameCallback(this);
            }
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            frameScheduled = false;
            if (!attached) return;
            try {
                stepAnimations(frameTimeNanos);
            } catch (Throwable t) {
                logOnce(t);
            }
        }

        private void stepAnimations(long frameTimeNanos) {
            float dt = (frameTimeNanos - lastFrameNs) / 1_000_000_000f;
            lastFrameNs = frameTimeNanos;
            if (dt <= 0f || dt > 0.05f) dt = 0.016f;

            boolean moving = false;

            spring(springValue, springVel, springTarget, 650f, 1.0f, dt);
            springValue = spX;
            springVel = spV;
            if (Math.abs(springValue - springTarget) > 0.001f || Math.abs(springVel) > 0.005f) moving = true;

            spring(pressProgress, pressVel, pressTarget, 850f, 1.0f, dt);
            pressProgress = Math.max(0f, Math.min(1f, spX));
            pressVel = spV;
            if (Math.abs(pressProgress - pressTarget) > 0.002f || Math.abs(pressVel) > 0.005f) moving = true;

            spring(scaleX, scaleXVel, scaleXTarget, 250f, 0.6f, dt);
            scaleX = spX;
            scaleXVel = spV;
            if (Math.abs(scaleX - scaleXTarget) > 0.002f || Math.abs(scaleXVel) > 0.005f) moving = true;

            spring(scaleY, scaleYVel, scaleYTarget, 250f, 0.7f, dt);
            scaleY = spX;
            scaleYVel = spV;
            if (Math.abs(scaleY - scaleYTarget) > 0.002f || Math.abs(scaleYVel) > 0.005f) moving = true;

            setLensOverflow(trackingTouch || pressTarget > 0f || pressProgress > 0.005f);
            bar.invalidate();
            if (moving || trackingTouch) {
                scheduleFrame();
            }
        }

        private void spring(float x, float v, float target, float stiffness, float dampingRatio, float dt) {
            float c = 2f * dampingRatio * (float) Math.sqrt(stiffness);
            float a = -stiffness * (x - target) - c * v;
            spV = v + a * dt;
            spX = x + spV * dt;
        }

        private boolean isPlayerExpanded() {
            if (miniPlayerSheet == null || !miniPlayerSheet.isShown()) return false;
            View root = bar.getRootView();
            int rootH = root != null ? root.getHeight() : 0;
            return rootH > 0 && miniPlayerSheet.getTop() < rootH * 0.52f;
        }

        private boolean isMiniVisualizerBlocked() {
            if (miniPlayerSheet == null || !miniPlayerSheet.isShown()) return true;
            View root = bar.getRootView();
            int rootH = root != null ? root.getHeight() : 0;
            return rootH > 0 && miniPlayerSheet.getTop() < rootH * 0.45f;
        }

        private boolean isMiniPlayerCollapsedAndVisible() {
            if (isPlayerExpanded()) return false;
            for (int i = 0; i < miniPagesList.size(); i++) {
                View v = miniPagesList.get(i);
                if (v != null && v.isAttachedToWindow() && v.isShown()
                        && v.getAlpha() > 0.05f && v.getWidth() > 0) {
                    return true;
                }
            }
            return miniPlayerPill != null && miniPlayerPill.isShown()
                    && miniPlayerPill.getAlpha() > 0.05f && miniPlayerPill.getWidth() > 0;
        }

        private void resolveMiniIds(Context ctx) {
            if (miniIdsResolved || ctx == null) return;
            miniIdsResolved = true;
            try {
                String pkg = ctx.getPackageName();
                idFollowBtn = ctx.getResources().getIdentifier("footer_follow_button", "id", pkg);
                idLikeBtn = ctx.getResources().getIdentifier("footer_like_button", "id", pkg);
                idPlayPauseBtn = ctx.getResources().getIdentifier("footer_play_pause", "id", pkg);
                idFooterTitle = ctx.getResources().getIdentifier("footer_title", "id", pkg);
                idFooterUser = ctx.getResources().getIdentifier("footer_user", "id", pkg);
            } catch (Throwable ignored) {
            }
        }

        private Drawable getMaterialButtonIcon(View btn) {
            if (btn instanceof TextView) {
                Drawable[] rel = ((TextView) btn).getCompoundDrawablesRelative();
                for (Drawable d : rel) {
                    if (d != null) return d;
                }
                Drawable[] comp = ((TextView) btn).getCompoundDrawables();
                for (Drawable d : comp) {
                    if (d != null) return d;
                }
            }
            if (!cachedMatGetIconTried) {
                cachedMatGetIconTried = true;
                try {
                    cachedMatGetIcon = btn.getClass().getMethod("getIcon");
                } catch (Throwable ignored) {
                }
            }
            if (cachedMatGetIcon != null) {
                try {
                    Object res = cachedMatGetIcon.invoke(btn);
                    if (res instanceof Drawable) return (Drawable) res;
                } catch (Throwable ignored) {
                }
            }
            return null;
        }

        private void applyZalgoProtection(TextView tv) {
            if (tv == null) return;
            tv.setIncludeFontPadding(false);
            if (Build.VERSION.SDK_INT >= 28 && tv.isFallbackLineSpacing()) {
                tv.setFallbackLineSpacing(false);
            }
            InputFilter[] cur = tv.getFilters();
            boolean hasFilter = false;
            if (cur != null) {
                for (InputFilter f : cur) {
                    if (f == ZALGO_FILTER) {
                        hasFilter = true;
                        break;
                    }
                }
            }
            if (!hasFilter) {
                int len = cur != null ? cur.length : 0;
                InputFilter[] next = new InputFilter[len + 1];
                if (len > 0) System.arraycopy(cur, 0, next, 0, len);
                next[len] = ZALGO_FILTER;
                tv.setFilters(next);
                CharSequence existing = tv.getText();
                CharSequence cleaned = sanitizeZalgo(existing);
                if (cleaned != null) {
                    tv.setText(cleaned);
                }
            }
        }

        private void findMiniPageWidgets(View page, MiniPageViews out) {
            resolveMiniIds(page.getContext());
            if (idFollowBtn > 0) out.followBtn = page.findViewById(idFollowBtn);
            if (idLikeBtn > 0) out.likeBtn = page.findViewById(idLikeBtn);
            if (idPlayPauseBtn > 0) out.playPauseBtn = page.findViewById(idPlayPauseBtn);
            if (idFooterTitle > 0) {
                View v = page.findViewById(idFooterTitle);
                if (v instanceof TextView) out.titleTv = (TextView) v;
            }
            if (idFooterUser > 0) {
                View v = page.findViewById(idFooterUser);
                if (v instanceof TextView) out.userTv = (TextView) v;
            }
            if (out.playPauseBtn == null || out.titleTv == null || out.userTv == null) {
                scanMiniSubtree(page, out);
            }
            out.scanned = true;
            out.lastChildCount = page instanceof ViewGroup ? ((ViewGroup) page).getChildCount() : 0;
        }

        private void scanMiniSubtree(View v, MiniPageViews out) {
            if (out.playPauseBtn == null && v.getClass().getName().endsWith("PlayPauseButton")) {
                out.playPauseBtn = v;
            } else if (v instanceof TextView && !(v.getClass().getName().contains("Button"))) {
                TextView tv = (TextView) v;
                if (out.titleTv == null) out.titleTv = tv;
                else if (out.userTv == null && tv != out.titleTv) out.userTv = tv;
            }
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    scanMiniSubtree(vg.getChildAt(i), out);
                }
            }
        }

        private boolean enforceMiniPageControls(View page, boolean dark) {
            boolean needRelayout = false;
            MiniPageViews views = miniPageViews.get(page);
            int childCount = page instanceof ViewGroup ? ((ViewGroup) page).getChildCount() : 0;
            if (views == null) {
                views = new MiniPageViews();
                findMiniPageWidgets(page, views);
                miniPageViews.put(page, views);
            } else if (!views.scanned || views.lastChildCount != childCount) {
                findMiniPageWidgets(page, views);
            }

            if (views.followBtn != null && views.followBtn.getVisibility() != View.GONE) {
                views.followBtn.setVisibility(View.GONE);
                needRelayout = true;
            }

            if (views.titleTv != null) applyZalgoProtection(views.titleTv);
            if (views.userTv != null) applyZalgoProtection(views.userTv);

            View playBtn = views.playPauseBtn;
            if (playBtn != null && playBtn.isAttachedToWindow()) {
                if (playBtn instanceof ViewGroup) {
                    ViewGroup vg = (ViewGroup) playBtn;
                    for (int i = 0; i < vg.getChildCount(); i++) {
                        View c = vg.getChildAt(i);
                        if (c.getAlpha() != 0f) c.setAlpha(0f);
                    }
                }
                MiniPlayPauseDrawable pd;
                synchronized (MINI_PLAY_STATES) {
                    pd = MINI_PLAY_DRAWABLES.get(playBtn);
                    if (pd == null) {
                        MiniPlayState st = MINI_PLAY_STATES.get(playBtn);
                        if (st == null) {
                            st = new MiniPlayState();
                            CharSequence cd = playBtn.getContentDescription();
                            if (cd != null) {
                                String s = cd.toString().toLowerCase(Locale.ROOT);
                                if (s.contains("pause") || s.contains("пауз") || s.contains("tạm dừng") || s.contains("一時停止")) {
                                    st.isPlaying = true;
                                    st.hasPlayState = true;
                                }
                            }
                            MINI_PLAY_STATES.put(playBtn, st);
                        }
                        pd = new MiniPlayPauseDrawable(playBtn, density, st, dark);
                        MINI_PLAY_DRAWABLES.put(playBtn, pd);
                        playBtn.getOverlay().add(pd);
                    } else {
                        pd.setDark(dark);
                    }
                }
                int pw = playBtn.getWidth();
                int ph = playBtn.getHeight();
                if (pw > 0 && ph > 0) {
                    Rect pb = pd.getBounds();
                    if (pb.width() != pw || pb.height() != ph) {
                        pd.setBounds(0, 0, pw, ph);
                    }
                }
            }

            View likeBtn = views.likeBtn;
            if (likeBtn != null && likeBtn.isAttachedToWindow()) {
                Drawable nativeIcon = getMaterialButtonIcon(likeBtn);
                if (nativeIcon != null && nativeIcon.getAlpha() != 0) {
                    nativeIcon.setAlpha(0);
                }
                boolean liked = false;
                if (likeBtn instanceof TextView) {
                    int tc = ((TextView) likeBtn).getCurrentTextColor();
                    liked = Color.red(tc) > Color.blue(tc) + 50;
                }
                // The heart lives in the button's overlay, so it is multiplied by the button's own alpha.
                // The app dims the like button while it is busy, which made a liked heart look washed out.
                float likeAlpha = likeBtn.getAlpha();
                if (liked && likeAlpha < 0.99f && likeAlpha > 0.15f) {
                    likeBtn.setAlpha(1f);
                }
                MiniHeartDrawable hd;
                synchronized (MINI_HEART_DRAWABLES) {
                    hd = MINI_HEART_DRAWABLES.get(likeBtn);
                    if (hd == null) {
                        hd = new MiniHeartDrawable(likeBtn, density, liked, likeBtn.isEnabled(), dark);
                        MINI_HEART_DRAWABLES.put(likeBtn, hd);
                        likeBtn.getOverlay().add(hd);
                    } else {
                        hd.syncState(liked, likeBtn.isEnabled(), dark);
                    }
                }
                int lw = likeBtn.getWidth();
                int lh = likeBtn.getHeight();
                if (lw > 0 && lh > 0) {
                    Rect lb = hd.getBounds();
                    if (lb.width() != lw || lb.height() != lh) {
                        hd.setBounds(0, 0, lw, lh);
                    }
                }
            }
            return needRelayout;
        }

        private void applyMiniStyle(View page) {
            if (page == null) return;
            MiniPlayerGlassDrawable d = miniDrawables.get(page);
            if (d == null) {
                d = new MiniPlayerGlassDrawable();
                miniDrawables.put(page, d);
                if (!miniPagesList.contains(page)) {
                    miniPagesList.add(page);
                    miniBackdropDirty = true;
                }
            }
            Drawable current = page.getBackground();
            if (current != d) {
                miniOriginalBg.put(page, current);
                page.setBackground(d);
            }
            page.setWillNotDraw(false);
        }

        private boolean refreshTrackedMiniPages() {
            boolean needRelayout = false;
            boolean dark = isDarkTheme();
            for (int i = miniPagesList.size() - 1; i >= 0; i--) {
                View page = miniPagesList.get(i);
                if (page == null) {
                    miniPagesList.remove(i);
                    continue;
                }
                if (!page.isAttachedToWindow()) continue;
                MiniPlayerGlassDrawable d = miniDrawables.get(page);
                if (d != null && page.getBackground() != d) {
                    miniOriginalBg.put(page, page.getBackground());
                    page.setBackground(d);
                    page.invalidate();
                }
                if (enforceMiniPageControls(page, dark)) {
                    needRelayout = true;
                }
            }
            return needRelayout;
        }

        private void restoreMiniStyle(View page) {
            if (page == null) return;
            MiniPlayerGlassDrawable d = miniDrawables.get(page);
            if (d != null && page.getBackground() == d) {
                Drawable original = miniOriginalBg.remove(page);
                page.setBackground(original);
            }
        }

        private void restoreAllMiniStyles() {
            for (int i = 0; i < miniPagesList.size(); i++) {
                restoreMiniStyle(miniPagesList.get(i));
            }
            miniPagesList.clear();
        }

        private boolean isPageLike(View c, View ref) {
            return c.getClass() == ref.getClass() && c.getWidth() > 0
                    && Math.abs(c.getHeight() - ref.getHeight()) <= dp(8f)
                    && Math.abs(c.getWidth() - ref.getWidth()) <= dp(24f);
        }

        private View findCapsule(View container, View pill, int depth) {
            if (isPageLike(container, pill)) return container;
            if (depth <= 0 || !(container instanceof ViewGroup)) return null;
            ViewGroup vg = (ViewGroup) container;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View r = findCapsule(vg.getChildAt(i), pill, depth - 1);
                if (r != null) return r;
            }
            return null;
        }

        private void discoverPager(View pill) {
            miniPager = null;
            miniPageRoot = null;
            View cur = pill;
            for (int level = 0; level < 6; level++) {
                ViewParent pp = cur.getParent();
                if (!(pp instanceof ViewGroup)) return;
                ViewGroup par = (ViewGroup) pp;
                if (par.getHeight() > dp(200f)) return;
                for (int i = 0; i < par.getChildCount(); i++) {
                    View c = par.getChildAt(i);
                    if (c != cur && isPageLike(c, cur)) {
                        miniPager = par;
                        miniPageRoot = cur;
                        return;
                    }
                }
                cur = par;
            }
        }

        private boolean sameRow(View a, View b) {
            a.getLocationInWindow(tmpRowA);
            b.getLocationInWindow(tmpRowB);
            return Math.abs(tmpRowA[1] - tmpRowB[1]) <= dp(10f);
        }

        private void scanForPages(View v, View pill, int[] budget) {
            if (budget[0]-- <= 0 || v.getVisibility() == View.GONE) return;
            if (v != pill && isPageLike(v, pill) && sameRow(v, pill)) {
                applyMiniStyle(v);
                return;
            }
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    scanForPages(vg.getChildAt(i), pill, budget);
                }
            }
        }

        private void styleMiniPages() {
            View pill = miniPlayerPill;
            if (pill == null) return;
            for (int i = 0; i < miniPagesList.size(); i++) {
                View known = miniPagesList.get(i);
                if (known != null && known != pill && known.isAttachedToWindow()) applyMiniStyle(known);
            }
            boolean valid = miniPager != null && miniPageRoot != null && miniPager.isAttachedToWindow()
                    && miniPageRoot.getParent() == miniPager;
            if (!valid) discoverPager(pill);

            if (miniPager != null && miniPageRoot != null) {
                ViewGroup pager = miniPager;
                for (int i = 0; i < pager.getChildCount(); i++) {
                    View c = pager.getChildAt(i);
                    if (c != miniPageRoot && !isPageLike(c, miniPageRoot)) continue;
                    View cap = findCapsule(c, pill, 4);
                    if (cap != null) applyMiniStyle(cap);
                }
            } else {
                long now = SystemClock.uptimeMillis();
                if (now - lastPageScanMs > 300L) {
                    lastPageScanMs = now;
                    View scope = miniPlayerSheet;
                    if (scope == null && pill.getParent() instanceof View) scope = (View) pill.getParent();
                    if (scope != null) scanForPages(scope, pill, new int[]{500});
                }
            }
            applyMiniStyle(pill);
        }

        private View pickPageFromPager() {
            View root = bar.getRootView();
            float center = root != null ? root.getWidth() * 0.5f : 0f;
            View best = null;
            float bestDist = Float.MAX_VALUE;
            for (int i = 0; i < miniPagesList.size(); i++) {
                View v = miniPagesList.get(i);
                if (v == null || !v.isAttachedToWindow() || !v.isShown() || v.getWidth() <= 0) continue;
                v.getLocationInWindow(tmpLoc2);
                float d = Math.abs(tmpLoc2[0] + v.getWidth() * 0.5f - center);
                if (d < bestDist) {
                    bestDist = d;
                    best = v;
                }
            }
            return best;
        }

        private boolean locateAndStyleMiniPlayer() {
            long now = SystemClock.uptimeMillis();
            if (miniPlayerPill == null || !miniPlayerPill.isAttachedToWindow()) {
                View alt = pickPageFromPager();
                if (alt != null) miniPlayerPill = alt;
            }
            if (miniPlayerPill != null && miniPlayerPill.isAttachedToWindow()) {
                if ((now - lastMiniDiscoveryMs) >= MINI_DISCOVERY_INTERVAL_MS) {
                    lastMiniDiscoveryMs = now;
                    styleMiniPages();
                }
                return refreshTrackedMiniPages();
            }
            if (now - lastMiniSearchMs < 100L) return false;
            lastMiniSearchMs = now;
            View root = bar.getRootView();
            if (root == null) return false;
            View content = root.findViewById(android.R.id.content);
            if (content == null) content = root;
            // Cheap lookup by id first, the full tree walk only as a slower fallback.
            View anchor = findMiniAnchorFast(content);
            if (anchor == null) {
                if (now - lastMiniSlowSearchMs < 400L) return false;
                lastMiniSlowSearchMs = now;
                anchor = findMiniPlayerAnchor(content);
            }
            if (anchor == null) return false;
            View pill = null;
            ViewParent p = anchor.getParent();
            while (p instanceof View) {
                View pv = (View) p;
                int h = pv.getHeight();
                if (h >= dp(40f) && h <= dp(96f) && pv.getWidth() > dp(200f)) {
                    pill = pv;
                    if (pv.getBackground() != null) break;
                }
                if (h > dp(120f)) break;
                p = pv.getParent();
            }
            if (pill == null || pill == bar) return false;
            View sheet = pill;
            ViewParent barParent = bar.getParent();
            ViewParent sp = pill.getParent();
            int depth = 0;
            while (sp instanceof View && depth < 12) {
                View sv = (View) sp;
                if (sv.getParent() == barParent) {
                    sheet = sv;
                    break;
                }
                if (sv.getClass().getName().contains("CoordinatorLayout")) break;
                sheet = sv;
                sp = sv.getParent();
                depth++;
            }
            miniPlayerPill = pill;
            miniPlayerSheet = sheet;
            miniBackdropDirty = true;
            lastMiniDiscoveryMs = now;
            styleMiniPages();
            return refreshTrackedMiniPages();
        }

        private View findMiniAnchorFast(View content) {
            resolveMiniIds(content.getContext());
            View v = idPlayPauseBtn > 0 ? content.findViewById(idPlayPauseBtn) : null;
            if (v != null && v.isShown()) return v;
            v = idLikeBtn > 0 ? content.findViewById(idLikeBtn) : null;
            if (v != null && v.isShown()) return v;
            v = idFollowBtn > 0 ? content.findViewById(idFollowBtn) : null;
            if (v != null && v.isShown()) return v;
            return null;
        }

        private View findMiniPlayerAnchor(View v) {
            if (v == null || v == bar) return null;
            String cls = v.getClass().getName();
            if (cls.endsWith("PlayPauseButton") && v.isShown()) {
                v.getLocationOnScreen(tmpLoc);
                View root = bar.getRootView();
                int rootH = root != null ? root.getHeight() : 0;
                if (rootH > 0 && tmpLoc[1] > rootH * 0.65f) return v;
            }
            int id = v.getId();
            if (id != View.NO_ID) {
                try {
                    String name = v.getResources().getResourceEntryName(id);
                    if ("footer_follow_button".equals(name) || "footer_like_button".equals(name)) return v;
                } catch (Throwable ignored) {
                }
            }
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View res = findMiniPlayerAnchor(vg.getChildAt(i));
                    if (res != null) return res;
                }
            }
            return null;
        }

        @Override
        public boolean onPreDraw() {
            if (capturing || !attached) return true;
            try {
                long now = SystemClock.uptimeMillis();
                boolean shown = bar.isShown();
                // An idle screen produces no frames at all, so a long gap says nothing about the app having
                // been in the background. Only refresh the glass softly here; real resumes are handled by
                // the activity lifecycle and window focus callbacks.
                if ((shown && !wasBarShown) || (lastPreDrawMs != 0L && (now - lastPreDrawMs) > RESUME_GAP_THRESHOLD_MS)) {
                    softRefresh();
                }
                ensureBarDecorationsAttached(false);
                wasBarShown = shown;
                lastPreDrawMs = now;
                if (now < boostUntilMs) {
                    // Right after (re)install keep capturing every frame so the glass never stays on a stale or empty backdrop.
                    barBackdropDirty = true;
                    miniBackdropDirty = true;
                    bar.postInvalidateOnAnimation();
                } else if (boostUntilMs != 0L) {
                    boostUntilMs = 0L;
                    Log.i(TAG, "glass state: barShown=" + shown + " barCaptured=" + barCaptured
                            + " backdropList=" + (backdropNode != null && backdropNode.hasDisplayList())
                            + " glassList=" + (barGlassNode != null && barGlassNode.hasDisplayList())
                            + " playerExpanded=" + isPlayerExpanded() + " miniPages=" + miniPagesList.size());
                }

                syncTabState(false);
                boolean followJustHidden = locateAndStyleMiniPlayer();
                if (followJustHidden && !followSkipArmed) {
                    followSkipArmed = true;
                    return false;
                }
                followSkipArmed = false;

                if (Build.VERSION.SDK_INT < 29) return true;
                if (ancestorSet.isEmpty()
                        || lastAncestorMiniCount != miniPagesList.size()
                        || (now - lastAncestorMs) >= ANCESTOR_RESCAN_INTERVAL_MS) {
                    lastAncestorMs = now;
                    lastAncestorMiniCount = miniPagesList.size();
                    buildAncestorSet();
                }

                if (miniPlayerSheet != null && miniPlayerSheet.isShown()) {
                    int st = miniPlayerSheet.getTop();
                    if (st != lastSheetTop) {
                        lastSheetTop = st;
                        barBackdropDirty = true;
                        miniBackdropDirty = true;
                    }
                }

                if (bar.getWidth() > 0 && bar.getHeight() > 0 && shown) {
                    bar.getLocationInWindow(tmpLoc);
                    if (tmpLoc[0] != lastBarWinX || tmpLoc[1] != lastBarWinY) {
                        lastBarWinX = tmpLoc[0];
                        lastBarWinY = tmpLoc[1];
                        barBackdropDirty = true;
                    }
                    // The old check (sheet top <= bar top) is also true for a collapsed mini player, because
                    // the collapsed sheet sits just above the bar. That switched the backdrop capture off for
                    // as long as a mini player existed: the glass stopped following the content and, once the
                    // system dropped the display lists on minimize, stayed empty for good.
                    boolean sheetCoversBar = isPlayerExpanded();
                    if (!sheetCoversBar && (barBackdropDirty || trackingTouch || !barCaptured
                            || backdropNode == null || !backdropNode.hasDisplayList()
                            || (now - lastBarCaptureMs) >= BACKDROP_IDLE_REFRESH_MS)) {
                        captureBarBackdrop();
                        barBackdropDirty = false;
                        lastBarCaptureMs = now;
                    }
                }

                if (isMiniPlayerCollapsedAndVisible()) {
                    boolean miniMoved = miniPagesMoved();
                    if (miniBackdropDirty || miniMoved || miniBackdropMissing()
                            || (now - lastMiniCaptureMs) >= BACKDROP_IDLE_REFRESH_MS) {
                        captureMiniPages();
                        miniBackdropDirty = false;
                        lastMiniCaptureMs = now;
                    }
                }
            } catch (Throwable t) {
                capturing = false;
                logOnce(t);
            }
            return true;
        }

        /** True when any mini page changed position or alpha since the last call (pager swipe, fade). */
        private boolean miniPagesMoved() {
            int n = miniPagesList.size();
            if (n > miniPosX.length) return true;
            boolean moved = false;
            for (int i = 0; i < n; i++) {
                View p = miniPagesList.get(i);
                int x = Integer.MIN_VALUE;
                int y = Integer.MIN_VALUE;
                int a = -1;
                if (p != null && p.isAttachedToWindow()) {
                    p.getLocationInWindow(tmpLocMini);
                    x = tmpLocMini[0];
                    y = tmpLocMini[1];
                    a = Math.round(p.getAlpha() * 100f);
                }
                if (x != miniPosX[i] || y != miniPosY[i] || a != miniPosA[i]) {
                    miniPosX[i] = x;
                    miniPosY[i] = y;
                    miniPosA[i] = a;
                    moved = true;
                }
            }
            return moved;
        }

        /** True when a visible mini page has glass but never got a backdrop capture yet. */
        private boolean miniBackdropMissing() {
            View root = bar.getRootView();
            int rootW = root != null ? root.getWidth() : 0;
            int rootH = root != null ? root.getHeight() : 0;
            for (int i = 0; i < miniPagesList.size(); i++) {
                View p = miniPagesList.get(i);
                MiniPlayerGlassDrawable d = miniDrawables.get(p);
                if (d == null || d.captured || p == null) continue;
                if (!p.isAttachedToWindow() || !p.isShown() || p.getAlpha() <= 0.05f || p.getWidth() <= 0) continue;
                // Same visibility rules as captureMiniPages, otherwise off-screen pager neighbours
                // would never count as captured and force a capture on every frame.
                if (!p.getGlobalVisibleRect(tmpVisRect)) continue;
                p.getLocationInWindow(tmpLocMini);
                if (rootW > 0 && (tmpLocMini[0] + p.getWidth() <= 0 || tmpLocMini[0] >= rootW)) continue;
                if (rootH > 0 && tmpLocMini[1] >= rootH) continue;
                return true;
            }
            return false;
        }

        private void ensureRecorded(RenderNode node, int w, int h) {
            if (node.hasDisplayList()) return;
            node.setPosition(0, 0, w, h);
            node.beginRecording(w, h);
            node.endRecording();
        }

        private void buildAncestorSet() {
            ancestorSet.clear();
            collectAncestors(bar);
            collectAncestors(miniPlayerSheet);
            collectAncestors(miniPlayerPill);
            for (int i = 0; i < miniPagesList.size(); i++) collectAncestors(miniPagesList.get(i));
        }

        private void collectAncestors(View target) {
            if (target == null) return;
            ViewParent p = target.getParent();
            while (p instanceof View) {
                ancestorSet.add((View) p);
                p = p.getParent();
            }
        }

        private boolean isScrim(View v, int rootW, int rootH) {
            if (v instanceof ViewGroup) return false;
            if (v.getWidth() < rootW * 0.9f || v.getHeight() < rootH * 0.9f) return false;
            Drawable bg = v.getBackground();
            if (!(bg instanceof ColorDrawable)) return false;
            int c = ((ColorDrawable) bg).getColor();
            int a = Color.alpha(c);
            if (a <= 0) return false;
            if (a >= 255 && v.getAlpha() >= 0.99f) return false;
            return Math.max(Color.red(c), Math.max(Color.green(c), Color.blue(c))) < 80;
        }

        private void drawViewExcludingTargets(Canvas c, View view, float rl, float rt, float rr, float rb,
                                              int rootW, int rootH) {
            if (!ancestorSet.contains(view)) {
                view.draw(c);
                return;
            }
            if (!(view instanceof ViewGroup)) return;
            ViewGroup vg = (ViewGroup) view;
            Drawable bg = vg.getBackground();
            if (bg != null) bg.draw(c);
            float margin = dpf(18f);
            for (int i = 0; i < vg.getChildCount(); i++) {
                View child = vg.getChildAt(i);
                if (child == bar || child == miniPlayerSheet || child == miniPlayerPill
                        || child.getVisibility() != View.VISIBLE || miniDrawables.containsKey(child)) continue;
                // Pages of the mini player pager are foreground: drawing a neighbouring page that has no glass
                // yet would bake its opaque background into the backdrop.
                if (vg == miniPager && miniPageRoot != null && isPageLike(child, miniPageRoot)) continue;
                float alpha = child.getAlpha();
                if (alpha <= 0f) continue;
                if (isScrim(child, rootW, rootH)) continue;
                float ox = child.getLeft() + child.getTranslationX() - vg.getScrollX();
                float oy = child.getTop() + child.getTranslationY() - vg.getScrollY();
                float cl = rl - ox;
                float ct = rt - oy;
                float cr = rr - ox;
                float cb = rb - oy;
                if (cr < -margin || cl > child.getWidth() + margin
                        || cb < -margin || ct > child.getHeight() + margin) continue;
                int save = c.save();
                try {
                    c.translate(ox, oy);
                    float sx = child.getScaleX();
                    float sy = child.getScaleY();
                    float rot = child.getRotation();
                    if (sx != 1f || sy != 1f || rot != 0f) {
                        float px = child.getPivotX();
                        float py = child.getPivotY();
                        c.translate(px, py);
                        if (rot != 0f) c.rotate(rot);
                        c.scale(sx, sy);
                        c.translate(-px, -py);
                    }
                    if (alpha < 0.999f) {
                        c.saveLayerAlpha(-margin, -margin, child.getWidth() + margin, child.getHeight() + margin,
                                Math.round(alpha * 255f));
                    }
                    drawViewExcludingTargets(c, child, cl, ct, cr, cb, rootW, rootH);
                } catch (Throwable t) {
                    if (!failureLogged) {
                        failureLogged = true;
                        Log.e(TAG, "backdrop: failed to draw " + child.getClass().getName(), t);
                    }
                } finally {
                    c.restoreToCount(save);
                }
            }
        }

        private RenderEffect getBaseEffect() {
            float blurPx = BLUR_DP > 0.2f ? dpf(BLUR_DP) : 0f;
            if (baseEffect == null || baseEffectBlurPx != blurPx) {
                ColorMatrix cm = new ColorMatrix();
                cm.setSaturation(1.45f);
                RenderEffect chain = RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(cm));
                if (blurPx > 0f) {
                    chain = RenderEffect.createChainEffect(
                            RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP), chain);
                }
                baseEffect = chain;
                baseEffectBlurPx = blurPx;
            }
            return baseEffect;
        }

        private void captureBarBackdrop() {
            View root = bar.getRootView();
            if (root == null) return;
            int rootW = root.getWidth();
            int rootH = root.getHeight();
            bar.getLocationInWindow(tmpLoc);
            if (rootH > 0 && tmpLoc[1] >= rootH) return;
            if (backdropNode == null) backdropNode = new RenderNode("sc_liquid_backdrop");
            int pad = lensPad();
            captureBackdrop(backdropNode, tmpLoc[0], tmpLoc[1] - pad, bar.getWidth(), bar.getHeight() + pad,
                    root, rootW, rootH);
            barCaptured = true;
        }

        private void captureMiniPages() {
            View pill = miniPlayerPill;
            if (pill == null) return;
            View root = pill.getRootView();
            if (root == null) return;
            int rootW = root.getWidth();
            int rootH = root.getHeight();
            if (rootW <= 0 || rootH <= 0) return;
            for (int i = 0; i < miniPagesList.size(); i++) {
                View page = miniPagesList.get(i);
                MiniPlayerGlassDrawable d = miniDrawables.get(page);
                if (d == null || page == null || !page.isAttachedToWindow() || !page.isShown()) continue;
                if (page.getAlpha() <= 0.05f) continue;
                int w = page.getWidth();
                int h = page.getHeight();
                if (w <= 0 || h <= 0) continue;
                if (!page.getGlobalVisibleRect(tmpVisRect)) continue;
                page.getLocationInWindow(tmpLoc);
                if (tmpLoc[0] + w <= 0 || tmpLoc[0] >= rootW || tmpLoc[1] >= rootH) continue;
                if (d.backdropNode == null) d.backdropNode = new RenderNode("sc_mini_backdrop");
                captureBackdrop(d.backdropNode, tmpLoc[0], tmpLoc[1], w, h, root, rootW, rootH);
                d.captured = true;
            }
        }

        private void drawBackdropBase(Canvas c, View content, int winLeft, int winTop, int rootW, int rootH) {
            baseChain.clear();
            ViewParent p = content.getParent();
            while (p instanceof View) {
                baseChain.add((View) p);
                p = p.getParent();
            }
            boolean any = false;
            for (int i = baseChain.size() - 1; i >= 0; i--) {
                View a = baseChain.get(i);
                Drawable d = a.getBackground();
                if (d == null || d.getBounds().isEmpty()) continue;
                a.getLocationInWindow(tmpLoc3);
                int save = c.save();
                c.translate(tmpLoc3[0] - winLeft, tmpLoc3[1] - winTop);
                d.draw(c);
                c.restoreToCount(save);
                any = true;
            }
            if (!any) {
                if (themeWindowBg == null) {
                    try {
                        TypedValue tv = new TypedValue();
                        Context ctx = content.getContext();
                        if (ctx.getTheme().resolveAttribute(android.R.attr.windowBackground, tv, true)) {
                            if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT
                                    && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                                themeWindowBg = new ColorDrawable(tv.data);
                            } else if (tv.resourceId != 0) {
                                themeWindowBg = ctx.getDrawable(tv.resourceId);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (themeWindowBg != null) {
                    themeWindowBg.setBounds(0, 0, rootW, rootH);
                    int save = c.save();
                    c.translate(-winLeft, -winTop);
                    themeWindowBg.draw(c);
                    c.restoreToCount(save);
                }
            }
        }

        private void captureBackdrop(RenderNode node, int winLeft, int winTop, int w, int h,
                                     View root, int rootW, int rootH) {
            if (w <= 0 || h <= 0) return;
            View content = root.findViewById(android.R.id.content);
            if (content == null) content = root;
            content.getLocationInWindow(tmpLoc2);
            float dx = tmpLoc2[0] - winLeft;
            float dy = tmpLoc2[1] - winTop;

            node.setPosition(0, 0, w, h);

            float rl = -dx;
            float rt = -dy;
            float rr = rl + w;
            float rb = rt + h;

            // beginRecording sits inside the try on purpose: if it throws, `capturing` must still be
            // reset, otherwise every glass drawable stays disabled for good.
            capturing = true;
            Canvas c = null;
            try {
                c = node.beginRecording(w, h);
                drawBackdropBase(c, content, winLeft, winTop, rootW, rootH);
                c.translate(dx, dy);
                drawViewExcludingTargets(c, content, rl, rt, rr, rb, rootW, rootH);
            } catch (Throwable t) {
                logOnce(t);
            } finally {
                if (c != null) {
                    try {
                        node.endRecording();
                    } catch (Throwable t2) {
                        logOnce(t2);
                    }
                }
                capturing = false;
            }
        }

        private void updateGeometry() {
            float barW = bar.getWidth();
            float barH = bar.getHeight();
            if (barW <= 0f || barH <= 0f) return;
            ViewGroup menu = getMenuView();

            float margin = dpf(CAPSULE_MARGIN_DP);
            float innerPad = dpf(CAPSULE_INNER_PAD_DP);
            float left = bar.getPaddingLeft() + margin;
            float right = barW - bar.getPaddingRight() - margin;
            if (menu != null && menu.getWidth() > 0) {
                left = Math.max(bar.getPaddingLeft() + margin, menu.getLeft() - innerPad);
                right = Math.min(barW - bar.getPaddingRight() - margin, menu.getRight() + innerPad);
            }
            if (right <= left) {
                left = margin;
                right = Math.max(left + 1f, barW - margin);
            }

            boolean haveTabs = !tabRects.isEmpty();
            if (haveTabs && (capFrozenH < 0f || barW != capFrozenBarW || barH != capFrozenBarH)) {
                float tabsH = tabsBottom - tabsTop;
                capFrozenH = Math.min(Math.min(dpf(64f), barH), Math.max(tabsH, dpf(44f)));
                capFrozenBarW = barW;
                capFrozenBarH = barH;
            }
            float capH = capFrozenH > 0f ? capFrozenH : Math.min(dpf(64f), barH);
            float cy = haveTabs ? tabsCenterY : barH * 0.5f;
            float top = cy - capH * 0.5f;
            float bottom = top + capH;
            if (top < 0f) {
                bottom -= top;
                top = 0f;
            }
            if (bottom > barH) {
                top = Math.max(0f, top - (bottom - barH));
                bottom = barH;
            }
            if (outerRect.left != left || outerRect.top != top
                    || outerRect.right != right || outerRect.bottom != bottom) {
                outerRect.set(left, top, right, bottom);
                capsuleRadius = outerRect.height() * 0.5f;
                capsuleRadii[0] = capsuleRadius;
                capsuleRadii[1] = capsuleRadius;
                capsuleRadii[2] = capsuleRadius;
                capsuleRadii[3] = capsuleRadius;
                capsulePath.reset();
                capsulePath.addRoundRect(outerRect, capsuleRadius, capsuleRadius, Path.Direction.CW);
            }
        }

        private void computeInterpolatedPillBounds(float indexFloat, float[] outCenterX, float[] outWidth) {
            int count = tabRects.size();
            if (count <= 0) {
                outCenterX[0] = outerRect.centerX();
                outWidth[0] = outerRect.width();
                return;
            }
            float clamped = Math.max(0f, Math.min(count - 1f, indexFloat));
            int i0 = (int) Math.floor(clamped);
            int i1 = Math.min(count - 1, i0 + 1);
            float t = clamped - i0;
            RectF r0 = tabRects.get(i0);
            RectF r1 = tabRects.get(i1);
            outCenterX[0] = r0.centerX() + (r1.centerX() - r0.centerX()) * t;
            outWidth[0] = r0.width() + (r1.width() - r0.width()) * t;
        }

        private int computeSurfaceTintAlpha(boolean dark) {
            float op = Math.max(0f, Math.min(1f, 1f - TRANSPARENCY_PCT / 100f));
            return Math.round(28f + op * (dark ? 190f : 196f));
        }

        private boolean isDarkTheme() {
            long now = SystemClock.uptimeMillis();
            if (lastThemeCheckMs != 0L && (now - lastThemeCheckMs) < 1000L) {
                return cachedThemeDark;
            }
            lastThemeCheckMs = now;
            TypedValue tv = new TypedValue();
            if (bar.getContext().getTheme().resolveAttribute(android.R.attr.colorBackground, tv, true)
                    && tv.type >= TypedValue.TYPE_FIRST_COLOR_INT
                    && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                int c = tv.data;
                double lum = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c);
                cachedThemeDark = lum < 128.0;
                return cachedThemeDark;
            }
            int mode = bar.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            cachedThemeDark = mode == Configuration.UI_MODE_NIGHT_YES;
            return cachedThemeDark;
        }

        private int dp(float v) {
            return Math.round(v * density);
        }

        private float dpf(float v) {
            return v * density;
        }

        /** Glass behind one mini-player capsule page. */
        private final class MiniPlayerGlassDrawable extends Drawable {
            private final Paint surfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final MiniPlayerVisualizer visualizer = new MiniPlayerVisualizer();
            private final BloomRimCache miniBloom = new BloomRimCache();
            private final GlassSheenCache miniSheen = new GlassSheenCache();
            private final RectF rect = new RectF();
            private final Path path = new Path();
            private final float[] key = new float[16];
            private final float[] keyLast = new float[16];
            private boolean valid = false;
            private boolean captured = false;
            private RenderNode glassNode;
            private RenderNode backdropNode;

            @Override
            public void draw(Canvas canvas) {
                int saved = canvas.save();
                try {
                    drawImpl(canvas);
                } catch (Throwable t) {
                    logOnce(t);
                } finally {
                    canvas.restoreToCount(saved);
                }
            }

            private void drawImpl(Canvas canvas) {
                Callback cb = getCallback();
                if (capturing || !(cb instanceof View)) return;
                View page = (View) cb;
                int w = page.getWidth();
                int h = page.getHeight();
                if (w <= 0 || h <= 0) return;

                boolean dark = isDarkTheme();
                rect.set(dpf(2f), dpf(2f), w - dpf(2f), h - dpf(2f));
                float radius = rect.height() * 0.5f;

                path.reset();
                path.addRoundRect(rect, radius, radius, Path.Direction.CW);
                canvas.clipPath(path);

                if (Build.VERSION.SDK_INT >= 33 && miniLensShader != null
                        && canvas.isHardwareAccelerated()) {
                    if (backdropNode == null) backdropNode = new RenderNode("sc_mini_backdrop");
                    ensureRecorded(backdropNode, w, h);
                    float refPx = dpf(REFRACTION_DP * 0.72f);

                    float[] k = key;
                    k[0] = w;
                    k[1] = h;
                    k[2] = rect.left;
                    k[3] = rect.top;
                    k[4] = rect.width();
                    k[5] = rect.height();
                    k[6] = radius;
                    k[7] = refPx;
                    k[8] = density;
                    if (glassNode == null) glassNode = new RenderNode("sc_mini_glass");
                    if (!valid || !Arrays.equals(k, keyLast) || !glassNode.hasDisplayList()) {
                        glassNode.setPosition(0, 0, w, h);

                        miniRadii[0] = radius;
                        miniRadii[1] = radius;
                        miniRadii[2] = radius;
                        miniRadii[3] = radius;
                        RenderEffect chain = getBaseEffect();
                        miniLensShader.setFloatUniform("size", rect.width(), rect.height());
                        miniLensShader.setFloatUniform("offset", -rect.left, -rect.top);
                        miniLensShader.setFloatUniform("cornerRadii", miniRadii);
                        miniLensShader.setFloatUniform("refractionHeight", refPx);
                        miniLensShader.setFloatUniform("refractionAmount", -refPx);
                        miniLensShader.setFloatUniform("depthEffect", 0f);
                        miniLensShader.setFloatUniform("chromaticAberration", DISPERSION * 0.45f);
                        chain = RenderEffect.createChainEffect(
                                RenderEffect.createRuntimeShaderEffect(miniLensShader, "content"), chain);
                        glassNode.setRenderEffect(chain);

                        Canvas gc = glassNode.beginRecording(w, h);
                        try {
                            gc.drawRenderNode(backdropNode);
                        } finally {
                            glassNode.endRecording();
                        }
                        System.arraycopy(k, 0, keyLast, 0, k.length);
                        valid = true;
                    }
                    canvas.drawRenderNode(glassNode);
                }

                int surfAlpha = computeSurfaceTintAlpha(dark);
                surfacePaint.setColor(dark ? Color.argb(surfAlpha, 18, 18, 22) : Color.argb(surfAlpha, 244, 246, 252));
                canvas.drawRoundRect(rect, radius, radius, surfacePaint);

                miniSheen.draw(canvas, rect, radius, dark);

                if (!isMiniVisualizerBlocked() && visualizer.draw(canvas, page, rect, radius, density)) {
                    page.postInvalidateOnAnimation();
                }

                miniBloom.draw(canvas, rect, radius, dpf(1f), 0.78f, -45f);
            }

            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter colorFilter) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        }

        /** Floating glass capsule behind the tabs. */
        private final class GlassBackgroundDrawable extends Drawable {
            private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                int saved = canvas.save();
                try {
                    drawImpl(canvas);
                } catch (Throwable t) {
                    logOnce(t);
                } finally {
                    canvas.restoreToCount(saved);
                }
            }

            private void drawImpl(Canvas canvas) {
                if (capturing) return;
                int w = bar.getWidth();
                int h = bar.getHeight();
                if (w <= 0 || h <= 0) return;
                updateGeometry();
                if (outerRect.width() <= 0f || outerRect.height() <= 0f) return;
                boolean dark = isDarkTheme();
                canvas.clipPath(capsulePath);

                if (Build.VERSION.SDK_INT >= 33 && barShader != null && canvas.isHardwareAccelerated()) {
                    if (backdropNode == null) backdropNode = new RenderNode("sc_liquid_backdrop");
                    final int pad = lensPad();
                    ensureRecorded(backdropNode, w, h + pad);
                    float refPx = dpf(REFRACTION_DP);
                    float[] k = barKey;
                    k[0] = w;
                    k[1] = h;
                    k[2] = refPx;
                    k[3] = density;
                    k[4] = outerRect.left;
                    k[5] = outerRect.top;
                    k[6] = outerRect.width();
                    k[7] = outerRect.height();
                    if (!barValid || !Arrays.equals(k, barKeyLast)
                            || barGlassNode == null || !barGlassNode.hasDisplayList()) {
                        if (barGlassNode == null) barGlassNode = new RenderNode("sc_bar_glass");
                        barGlassNode.setPosition(0, -pad, w, h);

                        barShader.setFloatUniform("size", outerRect.width(), outerRect.height());
                        barShader.setFloatUniform("offset", -outerRect.left, -(outerRect.top + pad));
                        barShader.setFloatUniform("cornerRadii", capsuleRadii);
                        barShader.setFloatUniform("refractionHeight", refPx);
                        barShader.setFloatUniform("refractionAmount", -refPx);
                        barShader.setFloatUniform("depthEffect", 0f);
                        barShader.setFloatUniform("chromaticAberration", DISPERSION * 0.45f);
                        RenderEffect chain = RenderEffect.createChainEffect(
                                RenderEffect.createRuntimeShaderEffect(barShader, "content"), getBaseEffect());
                        barGlassNode.setRenderEffect(chain);

                        Canvas gc = barGlassNode.beginRecording(w, h + pad);
                        try {
                            gc.drawRenderNode(backdropNode);
                        } finally {
                            barGlassNode.endRecording();
                        }
                        System.arraycopy(k, 0, barKeyLast, 0, k.length);
                        barValid = true;
                    }
                    canvas.drawRenderNode(barGlassNode);
                }

                int surfAlpha = computeSurfaceTintAlpha(dark);
                tintPaint.setColor(dark ? Color.argb(surfAlpha, 18, 18, 22) : Color.argb(surfAlpha, 244, 246, 252));
                canvas.drawRoundRect(outerRect, capsuleRadius, capsuleRadius, tintPaint);

                barSheen.draw(canvas, outerRect, capsuleRadius, dark);
                barBloom.draw(canvas, outerRect, capsuleRadius, dpf(1f), 0.78f, -45f);
            }

            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter colorFilter) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        }

        /** Sliding white-glass lens over the selected tab (neutral white highlight, zero orange cast). */
        private final class GlassOverlayDrawable extends Drawable {
            private final Paint highlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint pillSurfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint pillRestRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint innerShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint accentMatrixPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final ColorFilter whiteFilterDark;
            private final ColorFilter whiteFilterLight;
            private boolean lastFilterDark = true;

            GlassOverlayDrawable() {
                whiteFilterDark = new ColorMatrixColorFilter(new ColorMatrix(new float[]{
                        0.18f, 0.34f, 0.06f, 0f, 150f,
                        0.18f, 0.34f, 0.06f, 0f, 150f,
                        0.18f, 0.34f, 0.06f, 0f, 150f,
                        0f,    0f,    0f,    1f, 0f
                }));
                whiteFilterLight = new ColorMatrixColorFilter(new ColorMatrix(new float[]{
                        0.22f, 0.42f, 0.08f, 0f, 10f,
                        0.22f, 0.42f, 0.08f, 0f, 10f,
                        0.22f, 0.42f, 0.08f, 0f, 10f,
                        0f,    0f,    0f,    1f, 0f
                }));
                accentMatrixPaint.setColorFilter(whiteFilterDark);
                pillRestRimPaint.setStyle(Paint.Style.STROKE);
            }

            @Override
            public void draw(Canvas canvas) {
                int saved = canvas.save();
                try {
                    drawImpl(canvas);
                } catch (Throwable t) {
                    logOnce(t);
                } finally {
                    canvas.restoreToCount(saved);
                }
            }

            private void drawImpl(Canvas canvas) {
                if (capturing || tabRects.isEmpty()) return;
                int w = bar.getWidth();
                int h = bar.getHeight();
                if (w <= 0 || h <= 0) return;
                updateGeometry();
                boolean dark = isDarkTheme();
                if (lastFilterDark != dark) {
                    lastFilterDark = dark;
                    accentMatrixPaint.setColorFilter(dark ? whiteFilterDark : whiteFilterLight);
                }

                final int pad = lensPad();
                canvas.clipRect(0f, -pad, w, h);

                computeInterpolatedPillBounds(springValue, tmpCX, tmpW);
                float centerX = tmpCX[0];
                float centerY = outerRect.centerY();
                float tabW = tmpW[0];

                if (Build.VERSION.SDK_INT >= 33 && pressProgress > 0.005f && highlightShader != null) {
                    canvas.save();
                    canvas.clipPath(capsulePath);
                    highlightPaint.setBlendMode(BlendMode.PLUS);
                    highlightPaint.setShader(null);
                    highlightPaint.setColor(Color.argb((int) (255 * 0.08f * pressProgress), 255, 255, 255));
                    canvas.drawRect(outerRect, highlightPaint);

                    highlightShader.setFloatUniform("size", outerRect.width(), outerRect.height());
                    highlightShader.setColorUniform("color", Color.argb((int) (255 * 0.18f * pressProgress), 255, 255, 255));
                    highlightShader.setFloatUniform("radius", outerRect.height() * 1.2f);
                    highlightShader.setFloatUniform("position", centerX, centerY);
                    highlightPaint.setShader(highlightShader);
                    canvas.drawRect(outerRect, highlightPaint);
                    highlightPaint.setShader(null);
                    highlightPaint.setBlendMode(null);
                    canvas.restore();
                }

                float innerLeft = outerRect.left + dpf(CAPSULE_INNER_PAD_DP);
                float innerRight = outerRect.right - dpf(CAPSULE_INNER_PAD_DP);
                float maxBaseW = (innerRight - innerLeft) / Math.max(1, tabRects.size());
                float baseW = Math.min(tabW, Math.min(maxBaseW, dpf(MAX_LENS_WIDTH_DP)));
                float pillH = Math.min(dpf(52f), Math.max(dpf(36f), outerRect.height() - dpf(8f)));

                float velNorm = dragVelocity / 10f;
                float dynScaleX = scaleX / (1f - Math.max(-0.2f, Math.min(0.2f, velNorm * 0.75f)));
                float dynScaleY = scaleY * (1f - Math.max(-0.2f, Math.min(0.2f, velNorm * 0.25f)));

                float pw = baseW * dynScaleX;
                float ph = pillH * dynScaleY;

                if (pressProgress <= 0.01f) {
                    float halfPw = pw * 0.5f;
                    centerX = Math.max(innerLeft + halfPw, Math.min(innerRight - halfPw, centerX));
                }

                pillRect.set(centerX - pw * 0.5f, centerY - ph * 0.5f, centerX + pw * 0.5f, centerY + ph * 0.5f);
                float pillRadius = ph * 0.5f;

                canvas.save();
                clipPath.reset();
                clipPath.addRoundRect(pillRect, pillRadius, pillRadius, Path.Direction.CW);
                canvas.clipPath(clipPath);

                ViewGroup menu = getMenuView();
                if (Build.VERSION.SDK_INT >= 33 && barGlassNode != null && barGlassNode.hasDisplayList()
                        && canvas.isHardwareAccelerated()) {
                    if (pillCombinedNode == null) pillCombinedNode = new RenderNode("sc_pill_combined");
                    if (pillGlassNode == null) pillGlassNode = new RenderNode("sc_pill_glass");

                    pillCombinedNode.setPosition(0, -pad, w, h);
                    pillGlassNode.setPosition(0, -pad, w, h);

                    Canvas cc = pillCombinedNode.beginRecording(w, h + pad);
                    try {
                        cc.translate(0f, pad);
                        cc.drawRenderNode(barGlassNode);
                        if (menu != null) {
                            float tabScale = 1f + 0.14f * pressProgress;
                            cc.save();
                            cc.scale(tabScale, tabScale, centerX, centerY);
                            cc.translate(menu.getLeft() + menu.getTranslationX(), menu.getTop() + menu.getTranslationY());
                            int layer = cc.saveLayer(0f, 0f, menu.getWidth(), menu.getHeight(), accentMatrixPaint);
                            menu.draw(cc);
                            cc.restoreToCount(layer);
                            cc.restore();
                        }
                    } finally {
                        pillCombinedNode.endRecording();
                    }

                    if (pressProgress > 0.01f && pillDispersionShader != null) {
                        float pRefH = dpf(REFRACTION_DP * 0.45f) * pressProgress;
                        float pRefA = dpf(REFRACTION_DP * 0.62f) * pressProgress;
                        pillRadii[0] = pillRadius;
                        pillRadii[1] = pillRadius;
                        pillRadii[2] = pillRadius;
                        pillRadii[3] = pillRadius;
                        pillDispersionShader.setFloatUniform("size", pillRect.width(), pillRect.height());
                        pillDispersionShader.setFloatUniform("offset", -pillRect.left, -(pillRect.top + pad));
                        pillDispersionShader.setFloatUniform("cornerRadii", pillRadii);
                        pillDispersionShader.setFloatUniform("refractionHeight", Math.max(1f, pRefH));
                        pillDispersionShader.setFloatUniform("refractionAmount", -Math.max(1f, pRefA));
                        pillDispersionShader.setFloatUniform("depthEffect", 1f);
                        pillDispersionShader.setFloatUniform("chromaticAberration", DISPERSION);
                        pillGlassNode.setRenderEffect(RenderEffect.createRuntimeShaderEffect(pillDispersionShader, "content"));
                    } else {
                        pillGlassNode.setRenderEffect(null);
                    }

                    Canvas pg = pillGlassNode.beginRecording(w, h + pad);
                    try {
                        pg.translate(0f, pad);
                        pg.drawRenderNode(pillCombinedNode);
                    } finally {
                        pillGlassNode.endRecording();
                    }
                    canvas.drawRenderNode(pillGlassNode);
                }

                int restAlpha = Math.round(38f * (1f - pressProgress));
                pillSurfacePaint.setColor(dark
                        ? Color.argb(restAlpha, 255, 255, 255)
                        : Color.argb(Math.round(28f * (1f - pressProgress)), 0, 0, 0));
                canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillSurfacePaint);

                if (pressProgress <= 0.05f) {
                    pillRestRimPaint.setStrokeWidth(dpf(0.95f));
                    pillRestRimPaint.setColor(dark ? 0x36FFFFFF : 0x22000000);
                    canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillRestRimPaint);
                }

                if (pressProgress > 0.01f) {
                    pillSurfacePaint.setColor(Color.argb(Math.round(26f * pressProgress), 255, 255, 255));
                    canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillSurfacePaint);

                    innerShadowPaint.setStyle(Paint.Style.STROKE);
                    innerShadowPaint.setStrokeWidth(dpf(6f) * pressProgress);
                    innerShadowPaint.setColor(Color.argb(Math.round(28f * pressProgress), 255, 255, 255));
                    canvas.drawRoundRect(pillRect, pillRadius, pillRadius, innerShadowPaint);
                }
                canvas.restore();

                if (pressProgress > 0.01f) {
                    pillBloom.draw(canvas, pillRect, pillRadius, dpf(1.15f), pressProgress, 90f);
                }
            }

            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter colorFilter) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        }
    }
}