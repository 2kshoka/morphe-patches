package nl.johninnl.soundcloud;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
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
    private static final float CAPSULE_INNER_PAD_DP = 4f;
    private static final float MENU_HEIGHT_DP = 56f;
    private static final float LENS_OVERFLOW_DP = 24f;
    private static final float REFRACTION_DP = 28f;
    private static final float BLUR_DP = 6.0f;
    private static final float DISPERSION = 1.15f;

    private static final long TAB_RESCAN_INTERVAL_MS = 180L;
    private static final long MINI_RESCAN_INTERVAL_MS = 280L;
    private static final long ANCESTOR_RESCAN_INTERVAL_MS = 320L;

    private static final WeakHashMap<View, Boolean> ATTACHED = new WeakHashMap<>();
    private static WeakReference<Controller> ACTIVE_CONTROLLER = new WeakReference<>(null);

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

    /** Centered transparent "+" glyph inside a fixed glass chip. */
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
            glyph.setStrokeWidth(1.75f * density);
            glyph.setColor(Color.argb(230, base, base, base));
            chipFill.setStyle(Paint.Style.FILL);
            chipFill.setColor(Color.argb(dark ? 28 : 20, base, base, base));
            chipRim.setStyle(Paint.Style.STROKE);
            chipRim.setStrokeWidth(0.95f * density);
            chipRim.setColor(Color.argb(dark ? 115 : 85, base, base, base));
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(38f * density);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(28f * density);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float w = Math.min(b.width() - density, 38f * density);
            float h = Math.min(b.height() - density, 28f * density);
            chip.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f);
            float r = Math.min(chip.width(), chip.height()) * 0.5f;
            canvas.drawRoundRect(chip, r, r, chipFill);
            canvas.drawRoundRect(chip, r, r, chipRim);
            float arm = 6.0f * density;
            canvas.drawLine(cx - arm, cy, cx + arm, cy, glyph);
            canvas.drawLine(cx, cy - arm, cx, cy + arm, glyph);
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
        private boolean tabsDirty = true;

        // Cached reflection methods for tab item selection (avoids reflection lookups on every frame).
        private Class<?> cachedTabClass;
        private Method cachedGetItemData;
        private Class<?> cachedItemDataClass;
        private Method cachedGetItemId;
        private Method cachedIsChecked;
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

        private final WeakHashMap<View, Drawable> miniOriginalBg = new WeakHashMap<>();
        private final WeakHashMap<View, MiniPlayerGlassDrawable> miniDrawables = new WeakHashMap<>();
        private ViewGroup miniPager;
        private View miniPageRoot;
        private long lastPageScanMs = 0L;
        private long lastMiniStyleMs = 0L;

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
        private boolean frameScheduled = false;
        private boolean failureLogged = false;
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

        private void logOnce(Throwable t) {
            if (failureLogged) return;
            failureLogged = true;
            Log.e(TAG, "liquid glass failure (logged once)", t);
        }

        void install() {
            bar.setWillNotDraw(false);
            bar.setBackground(bgDrawable);
            bar.getOverlay().add(fgDrawable);
            try {
                Method m = bar.getClass().getMethod("setItemActiveIndicatorEnabled", boolean.class);
                m.invoke(bar, false);
            } catch (Throwable ignored) {
            }
            bar.addOnAttachStateChangeListener(this);
            bar.addOnLayoutChangeListener(this);
            if (bar.isAttachedToWindow()) onViewAttachedToWindow(bar);
        }

        void wakeMiniVisualizer() {
            if (!attached) return;
            bar.post(() -> {
                if (!attached || isPlayerExpanded()) return;
                for (View page : miniDrawables.keySet()) {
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
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            if (attached) return;
            attached = true;
            tabsDirty = true;
            try {
                hookWindowTouch();
                bar.setBackground(bgDrawable);
                registeredObserver = bar.getViewTreeObserver();
                registeredObserver.addOnPreDrawListener(this);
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
                }
            } catch (Throwable ignored) {
            }
            registeredObserver = null;
            if (frameScheduled) {
                Choreographer.getInstance().removeFrameCallback(this);
                frameScheduled = false;
            }
            unhookWindowTouch();
            setLensOverflow(false);
            barValid = false;
        }

        @Override
        public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                   int oldLeft, int oldTop, int oldRight, int oldBottom) {
            try {
                if (bar.getBackground() != bgDrawable) bar.setBackground(bgDrawable);
                fgDrawable.setBounds(0, 0, right - left, bottom - top);
                tabsDirty = true;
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
                    if (idObj instanceof Integer && (Integer) idObj != 0) return (Integer) idObj;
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
            return s.contains("search") || s.contains("поиск") || s.contains("tìm kiếm") || s.contains("tim kiem");
        }

        private boolean containsSearchText(View v) {
            if (v instanceof TextView) {
                CharSequence t = ((TextView) v).getText();
                if (t != null && isSearchToken(t.toString().toLowerCase(Locale.ROOT))) return true;
            } else if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    if (containsSearchText(vg.getChildAt(i))) return true;
                }
            }
            return false;
        }

        private boolean isSearchTabView(View child) {
            if (child == null) return false;
            int itemId = getTabItemId(child);
            if (itemId != View.NO_ID && itemId != 0) {
                try {
                    String entry = child.getResources().getResourceEntryName(itemId).toLowerCase(Locale.ROOT);
                    if (isSearchToken(entry)) return true;
                } catch (Throwable ignored) {
                }
            }
            CharSequence cd = child.getContentDescription();
            if (cd != null && isSearchToken(cd.toString().toLowerCase(Locale.ROOT))) return true;
            return containsSearchText(child);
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
                if (itemId != View.NO_ID && itemId != 0) {
                    try {
                        Method setSelected = bar.getClass().getMethod("setSelectedItemId", int.class);
                        setSelected.invoke(bar, itemId);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (!beforeSelected && tabView != plusTabView && isSearchTabView(tabView)) {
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
            if (tabRects.isEmpty()) return Math.max(1f, bar.getWidth() / 5f);
            float sum = 0f;
            for (RectF r : tabRects) sum += r.width();
            return Math.max(1f, sum / tabRects.size());
        }

        private RectF obtainRect(int index) {
            while (rectPool.size() <= index) rectPool.add(new RectF());
            return rectPool.get(index);
        }

        private static boolean isPlusToken(String s) {
            return s.contains("upload") || s.contains("create") || s.contains("plus")
                    || s.contains("record") || s.contains("compose")
                    || s.contains("tạo") || s.contains("tao moi")
                    || s.contains("создат") || s.contains("создай") || s.contains("загруз")
                    || s.contains("добавить");
        }

        private boolean containsPlusText(View v) {
            if (v instanceof TextView) {
                CharSequence t = ((TextView) v).getText();
                if (t != null && isPlusToken(t.toString().toLowerCase(Locale.ROOT))) return true;
            } else if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    if (containsPlusText(vg.getChildAt(i))) return true;
                }
            }
            return false;
        }

        private boolean isPlusTabView(View child) {
            if (child == null) return false;
            int itemId = getTabItemId(child);
            if (itemId != View.NO_ID && itemId != 0) {
                try {
                    String entry = child.getResources().getResourceEntryName(itemId).toLowerCase(Locale.ROOT);
                    if (isPlusToken(entry)) return true;
                } catch (Throwable ignored) {
                }
            }
            CharSequence cd = child.getContentDescription();
            if (cd != null && isPlusToken(cd.toString().toLowerCase(Locale.ROOT))) return true;
            return containsPlusText(child);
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

        private void centerPlusIconView(ImageView icon, View tab) {
            if (tab.getPaddingTop() != 0 || tab.getPaddingBottom() != 0) {
                tab.setPadding(tab.getPaddingLeft(), 0, tab.getPaddingRight(), 0);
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
                ViewGroup.LayoutParams raw = cur.getLayoutParams();
                if (raw instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
                    if (lp.gravity != Gravity.CENTER || lp.topMargin != 0 || lp.bottomMargin != 0) {
                        lp.gravity = Gravity.CENTER;
                        lp.topMargin = 0;
                        lp.bottomMargin = 0;
                        cur.setLayoutParams(lp);
                        lpChanged = true;
                    }
                } else if (raw instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) raw;
                    if (lp.gravity != Gravity.CENTER || lp.topMargin != 0 || lp.bottomMargin != 0) {
                        lp.gravity = Gravity.CENTER;
                        lp.topMargin = 0;
                        lp.bottomMargin = 0;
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
                centerPlusIconView(icon, tab);
                boolean dark = isDarkTheme();
                Drawable cur = icon.getDrawable();
                if (!(cur instanceof PlusIconDrawable) || ((PlusIconDrawable) cur).dark != dark) {
                    icon.setImageDrawable(new PlusIconDrawable(density, dark));
                }
            }
        }

        private void normalizeTabLabelSize(View v) {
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
            } else if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    normalizeTabLabelSize(vg.getChildAt(i));
                }
            }
        }

        // Pad menu by CAPSULE_INNER_PAD_DP so Home & Library align centered inside the lens bounds.
        private void ensureMenuBounds(ViewGroup menu) {
            int barW = bar.getWidth();
            if (barW <= 0) return;
            int hPad = dp(CAPSULE_INNER_PAD_DP);
            if (menu.getPaddingLeft() != hPad || menu.getPaddingRight() != hPad) {
                menu.setPadding(hPad, menu.getPaddingTop(), hPad, menu.getPaddingBottom());
            }
            int margin = dp(CAPSULE_MARGIN_DP);
            int targetW = Math.max(dp(120f), barW - 2 * margin);
            int targetH = dp(MENU_HEIGHT_DP);
            ViewGroup.LayoutParams raw = menu.getLayoutParams();
            if (raw instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
                int gravity = Gravity.LEFT | Gravity.CENTER_VERTICAL;
                if (lp.width != targetW || lp.height != targetH || lp.leftMargin != margin
                        || lp.rightMargin != 0 || lp.gravity != gravity) {
                    lp.width = targetW;
                    lp.height = targetH;
                    lp.leftMargin = margin;
                    lp.rightMargin = 0;
                    lp.gravity = gravity;
                    menu.setLayoutParams(lp);
                }
            } else if (raw instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
                if (lp.width != targetW || lp.height != targetH || lp.leftMargin != margin
                        || lp.rightMargin != margin) {
                    lp.width = targetW;
                    lp.height = targetH;
                    lp.leftMargin = margin;
                    lp.rightMargin = margin;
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

            int selected = -1;
            float menuLeft = menu.getLeft();
            float menuTop = menu.getTop();
            float minTop = Float.MAX_VALUE;
            float maxBottom = -Float.MAX_VALUE;

            for (int i = 0; i < rawCount; i++) {
                View child = menu.getChildAt(i);
                clearBackground(child);
                boolean isPlus = scanPlus ? isPlusTabView(child) : child == plusTabView;
                if (isPlus) {
                    plusTabView = child;
                    stylePlusTab(child);
                } else {
                    normalizeTabLabelSize(child);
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

            if (currentIndex >= count) currentIndex = count - 1;
            if (selected >= 0 && !trackingTouch && (selected != currentIndex || snap)) {
                currentIndex = Math.max(0, Math.min(count - 1, selected));
                springTarget = currentIndex;
                if (snap) {
                    springValue = springTarget;
                    springVel = 0f;
                } else {
                    triggerTapPulse();
                }
                scheduleFrame();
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

        private boolean isMiniPlayerCollapsedAndVisible() {
            if (isPlayerExpanded()) return false;
            for (View v : miniDrawables.keySet()) {
                if (v != null && v.isAttachedToWindow() && v.isShown() && v.getWidth() > 0) return true;
            }
            return miniPlayerPill != null && miniPlayerPill.isShown() && miniPlayerPill.getWidth() > 0;
        }

        private boolean isPlayerExpanded() {
            if (miniPlayerSheet == null || !miniPlayerSheet.isShown()) return false;
            View root = bar.getRootView();
            int rootH = root != null ? root.getHeight() : 0;
            return rootH > 0 && miniPlayerSheet.getTop() < rootH / 2;
        }

        private void applyMiniStyle(View page) {
            if (page == null) return;
            MiniPlayerGlassDrawable d = miniDrawables.get(page);
            if (d == null) {
                d = new MiniPlayerGlassDrawable();
                miniDrawables.put(page, d);
            }
            Drawable current = page.getBackground();
            if (current != d) {
                miniOriginalBg.put(page, current);
                page.setBackground(d);
            }
            page.setWillNotDraw(false);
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
            ArrayList<View> views = new ArrayList<>(miniDrawables.keySet());
            for (View v : views) restoreMiniStyle(v);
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
            for (View known : miniDrawables.keySet()) {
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
            for (View v : miniDrawables.keySet()) {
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

        private void locateAndStyleMiniPlayer() {
            long now = SystemClock.uptimeMillis();
            if (miniPlayerPill == null || !miniPlayerPill.isAttachedToWindow()) {
                View alt = pickPageFromPager();
                if (alt != null) miniPlayerPill = alt;
            }
            if (miniPlayerPill != null && miniPlayerPill.isAttachedToWindow()) {
                if ((now - lastMiniStyleMs) >= MINI_RESCAN_INTERVAL_MS) {
                    lastMiniStyleMs = now;
                    styleMiniPages();
                }
                return;
            }
            if (now - lastMiniSearchMs < 400L) return;
            lastMiniSearchMs = now;
            View root = bar.getRootView();
            if (root == null) return;
            View content = root.findViewById(android.R.id.content);
            if (content == null) content = root;
            View anchor = findMiniPlayerAnchor(content);
            if (anchor == null) return;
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
            if (pill == null || pill == bar) return;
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
            lastMiniStyleMs = now;
            styleMiniPages();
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
                syncTabState(false);
                locateAndStyleMiniPlayer();

                if (Build.VERSION.SDK_INT < 29) return true;
                long now = SystemClock.uptimeMillis();
                if (ancestorSet.isEmpty() || (now - lastAncestorMs) >= ANCESTOR_RESCAN_INTERVAL_MS) {
                    lastAncestorMs = now;
                    buildAncestorSet();
                }
                if (bar.getWidth() > 0 && bar.getHeight() > 0 && bar.isShown()) {
                    captureBarBackdrop();
                }
                if (isMiniPlayerCollapsedAndVisible()) {
                    captureMiniPages();
                }
            } catch (Throwable t) {
                capturing = false;
                logOnce(t);
            }
            return true;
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
            for (View v : miniDrawables.keySet()) collectAncestors(v);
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
            if (a <= 0 || a >= 255) return false;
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
        }

        private void captureMiniPages() {
            View pill = miniPlayerPill;
            if (pill == null) return;
            View root = pill.getRootView();
            if (root == null) return;
            int rootW = root.getWidth();
            int rootH = root.getHeight();
            if (rootW <= 0 || rootH <= 0) return;
            for (View page : miniDrawables.keySet()) {
                MiniPlayerGlassDrawable d = miniDrawables.get(page);
                if (d == null || page == null || !page.isAttachedToWindow() || !page.isShown()) continue;
                int w = page.getWidth();
                int h = page.getHeight();
                if (w <= 0 || h <= 0) continue;
                if (!page.getGlobalVisibleRect(tmpVisRect)) continue;
                page.getLocationInWindow(tmpLoc);
                if (tmpLoc[0] + w <= 0 || tmpLoc[0] >= rootW || tmpLoc[1] >= rootH) continue;
                if (d.backdropNode == null) d.backdropNode = new RenderNode("sc_mini_backdrop");
                captureBackdrop(d.backdropNode, tmpLoc[0], tmpLoc[1], w, h, root, rootW, rootH);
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

            capturing = true;
            Canvas c = node.beginRecording(w, h);
            try {
                drawBackdropBase(c, content, winLeft, winTop, rootW, rootH);
                c.translate(dx, dy);
                drawViewExcludingTargets(c, content, rl, rt, rr, rb, rootW, rootH);
            } catch (Throwable t) {
                logOnce(t);
            } finally {
                node.endRecording();
                capturing = false;
            }
        }

        private void updateGeometry() {
            float barW = bar.getWidth();
            float barH = bar.getHeight();
            if (barW <= 0f || barH <= 0f) return;
            ViewGroup menu = getMenuView();

            float left = dpf(CAPSULE_MARGIN_DP);
            float right = barW - left;
            if (menu != null && menu.getWidth() > 0) {
                left = menu.getLeft();
                right = menu.getRight();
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

                if (!isPlayerExpanded() && visualizer.draw(canvas, page, rect, radius, density)) {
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

        /** Sliding glass lens over the selected tab. */
        private final class GlassOverlayDrawable extends Drawable {
            private final Paint highlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint pillSurfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint pillRestRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint innerShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint accentMatrixPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

            GlassOverlayDrawable() {
                ColorMatrix cm = new ColorMatrix(new float[]{
                        1.05f, 0f, 0f, 0f, 12f,
                        0f, 0.55f, 0f, 0f, 0f,
                        0f, 0f, 0.26f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                });
                accentMatrixPaint.setColorFilter(new ColorMatrixColorFilter(cm));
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
                    highlightPaint.setColor(Color.argb((int) (255 * 0.06f * pressProgress), 255, 255, 255));
                    canvas.drawRect(outerRect, highlightPaint);

                    highlightShader.setFloatUniform("size", outerRect.width(), outerRect.height());
                    highlightShader.setColorUniform("color", Color.argb((int) (255 * 0.14f * pressProgress), 255, 255, 255));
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
                float baseW = Math.min(tabW, maxBaseW);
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

                int restAlpha = Math.round(32f * (1f - pressProgress));
                pillSurfacePaint.setColor(dark
                        ? Color.argb(restAlpha, 255, 255, 255)
                        : Color.argb(restAlpha, 0, 0, 0));
                canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillSurfacePaint);

                if (pressProgress <= 0.05f) {
                    pillRestRimPaint.setStrokeWidth(dpf(0.85f));
                    pillRestRimPaint.setColor(dark ? 0x26FFFFFF : 0x1E000000);
                    canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillRestRimPaint);
                }

                if (pressProgress > 0.01f) {
                    pillSurfacePaint.setColor(Color.argb(Math.round(8f * pressProgress), 0, 0, 0));
                    canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillSurfacePaint);

                    innerShadowPaint.setStyle(Paint.Style.STROKE);
                    innerShadowPaint.setStrokeWidth(dpf(8f) * pressProgress);
                    innerShadowPaint.setColor(Color.argb(Math.round(42f * pressProgress), 0, 0, 0));
                    canvas.drawRoundRect(pillRect, pillRadius, pillRadius, innerShadowPaint);
                }
                canvas.restore();

                if (pressProgress > 0.01f) {
                    pillBloom.draw(canvas, pillRect, pillRadius, dpf(1.1f), pressProgress, 90f);
                }
            }

            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter colorFilter) {}
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        }
    }
}
```

---

### 3. `extensions/soundcloud/src/main/java/nl/johninnl/soundcloud/RealtimeAudioAnalyzer.java`

Добавлено межкадровое кэширование (4 мс): если в одном кадре рисуются 2–3 страницы мини-плеера (например, при свайпе трека), дорогой 2048-точечный FFT и расчёт огибающих выполняются **1 раз**, а не 2–3 раза подряд.

```java
package nl.johninnl.soundcloud;

import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.SystemClock;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;

/**
 * Real-time Mel-spectrum & bass analyzer driven directly by AudioTrack PCM & interpolated playback head.
 */
@SuppressWarnings("unused")
public final class RealtimeAudioAnalyzer {

    public static final int NUM_BARS = 40;
    private static final float SENSITIVITY = 1.0f;
    private static final float PREEMPHASIS = 0.85f;
    private static final float TILT_MAX = 10.0f;

    private static final int N_FFT = 2048;
    private static final double TARGET_SR = 22050.0;
    private static final float HEADROOM = 1.8f;
    private static final float MIN_DB = -30.0f;
    private static final float RUNNING_MAX_FLOOR = 3.0f;
    private static final double RUNNING_MAX_FALL_DB_PER_SEC = 0.6;

    private static final double ATTACK_TAU_SEC = 0.065;
    private static final double RELEASE_TAU_SEC = 0.135;
    private static final double BASS_TAU_SEC = 0.025;
    private static final long FRAME_COALESCE_NANOS = 4_000_000L;

    private static final int RING_SIZE = 0x40000;
    private static final int RING_MASK = RING_SIZE - 1;

    private static final float[] HANN_WINDOW = new float[N_FFT];
    private static final float[] RING = new float[RING_SIZE];
    private static final Object RING_LOCK = new Object();

    private static short[] shortScratch = new short[4096];
    private static float[] floatScratch = new float[4096];

    private static volatile boolean enabled;
    private static volatile boolean playing;
    private static volatile WeakReference<AudioTrack> activeTrackRef = new WeakReference<>(null);

    private static int sampleRate = 48000;
    private static int channels = 2;
    private static int encoding = AudioFormat.ENCODING_PCM_16BIT;
    private static long written;
    private static long segmentStart;
    private static long trackFramesWritten;
    private static long headBase;
    private static int segmentEpoch;
    private static long lastFeedElapsedMs;

    private static final float[] UI_RE = new float[N_FFT];
    private static final float[] UI_IM = new float[N_FFT];
    private static final float[] UI_RAW_BANDS = new float[NUM_BARS];
    private static final float[] UI_SMOOTHED = new float[NUM_BARS];
    private static float runningMax = RUNNING_MAX_FLOOR;
    private static float bassLevel = 0f;
    private static long lastAnalyzeNanos;
    private static boolean lastAnalyzeValid;
    private static int lastUiEpoch = -1;
    private static long lastObservedHead = -1L;
    private static long lastObservedHeadNanos;

    private static int fbSampleRate;
    private static int step = 1;
    private static float[][] melFb;
    private static int[] fLeft;
    private static int[] fRight;
    private static final float[] TILT = new float[NUM_BARS];

    static {
        for (int i = 0; i < N_FFT; i++) {
            HANN_WINDOW[i] = (float) (0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (N_FFT - 1))));
        }
        for (int b = 0; b < NUM_BARS; b++) {
            float frac = NUM_BARS > 1 ? (float) b / (NUM_BARS - 1) : 1f;
            TILT[b] = (float) Math.pow(10.0, (TILT_MAX / 10.0) * frac);
        }
    }

    private RealtimeAudioAnalyzer() {
    }

    public static void enable() {
        enabled = true;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void onPlayState(AudioTrack track, boolean isNowPlaying) {
        if (track == null) return;
        synchronized (RING_LOCK) {
            if (activeTrackRef.get() != track) {
                switchTrackLocked(track);
            }
        }
        playing = isNowPlaying;
        if (isNowPlaying) {
            LiquidGlassTabBar.wakeMiniPlayerVisualizer();
        }
    }

    public static void onFlush(AudioTrack track) {
        if (track == null) return;
        long head = readPlaybackHeadSafe(track);
        synchronized (RING_LOCK) {
            if (activeTrackRef.get() != track) {
                switchTrackLocked(track);
            } else {
                segmentStart = written;
                trackFramesWritten = 0L;
                headBase = head;
                segmentEpoch++;
            }
        }
    }

    public static void onRelease(AudioTrack track) {
        if (track == null) return;
        synchronized (RING_LOCK) {
            if (activeTrackRef.get() == track) {
                activeTrackRef = new WeakReference<>(null);
                playing = false;
                resetRingLocked();
            }
        }
    }

    public static void feedBuffer(AudioTrack track, ByteBuffer slice) {
        if (track == null || slice == null || !slice.hasRemaining()) return;
        int enc = track.getAudioFormat();
        if (enc != AudioFormat.ENCODING_PCM_16BIT && enc != AudioFormat.ENCODING_PCM_FLOAT) return;

        if (slice.order() == null) slice.order(ByteOrder.nativeOrder());

        synchronized (RING_LOCK) {
            prepareTrackLocked(track, enc);
            int chCount = Math.max(1, channels);
            if (enc == AudioFormat.ENCODING_PCM_16BIT) {
                ShortBuffer sb = slice.asShortBuffer();
                int total = sb.remaining();
                if (total <= 0) return;
                if (shortScratch.length < total) shortScratch = new short[total];
                sb.get(shortScratch, 0, total);
                pushShortsLocked(shortScratch, 0, total, chCount);
            } else {
                FloatBuffer fb = slice.asFloatBuffer();
                int total = fb.remaining();
                if (total <= 0) return;
                if (floatScratch.length < total) floatScratch = new float[total];
                fb.get(floatScratch, 0, total);
                pushFloatsLocked(floatScratch, 0, total, chCount);
            }
        }
    }

    public static void feedBytes(AudioTrack track, byte[] data, int offsetBytes, int bytesWritten) {
        if (track == null || data == null || bytesWritten <= 1) return;
        int enc = track.getAudioFormat();
        if (enc != AudioFormat.ENCODING_PCM_16BIT) return;

        synchronized (RING_LOCK) {
            prepareTrackLocked(track, enc);
            int chCount = Math.max(1, channels);
            int frameBytes = chCount * 2;
            int frames = Math.min(bytesWritten, data.length - offsetBytes) / frameBytes;
            if (frames <= 0) return;
            boolean le = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
            float norm = 32768f * chCount;
            for (int i = 0; i < frames; i++) {
                int base = offsetBytes + i * frameBytes;
                float sum = 0f;
                for (int c = 0; c < chCount; c++) {
                    int p = base + c * 2;
                    int b0 = data[p] & 0xFF;
                    int b1 = data[p + 1] & 0xFF;
                    short s = (short) (le ? (b0 | (b1 << 8)) : ((b0 << 8) | b1));
                    sum += s;
                }
                RING[(int) (written & RING_MASK)] = sum / norm;
                written++;
                trackFramesWritten++;
            }
            lastFeedElapsedMs = SystemClock.elapsedRealtime();
        }
    }

    public static void feedFloats(AudioTrack track, float[] data, int offsetFloats, int floatsWritten) {
        if (track == null || data == null || floatsWritten <= 0) return;
        int enc = track.getAudioFormat();
        if (enc != AudioFormat.ENCODING_PCM_FLOAT) return;

        synchronized (RING_LOCK) {
            prepareTrackLocked(track, enc);
            int chCount = Math.max(1, channels);
            int total = Math.min(floatsWritten, data.length - offsetFloats);
            pushFloatsLocked(data, offsetFloats, total, chCount);
        }
    }

    public static boolean isPlaying() {
        if (!enabled) return false;
        AudioTrack track = activeTrackRef.get();
        if (track == null) return false;
        try {
            if (track.getState() == AudioTrack.STATE_UNINITIALIZED) return false;
            return track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING || playing;
        } catch (Throwable ignored) {
            return playing;
        }
    }

    public static float getBassLevel() {
        return bassLevel;
    }

    public static boolean sampleBands(float[] outBars) {
        if (!enabled || outBars == null || outBars.length < NUM_BARS) return false;

        long nowNanos = System.nanoTime();
        if (lastAnalyzeNanos != 0L && (nowNanos - lastAnalyzeNanos) < FRAME_COALESCE_NANOS) {
            if (lastAnalyzeValid) {
                System.arraycopy(UI_SMOOTHED, 0, outBars, 0, NUM_BARS);
            }
            return lastAnalyzeValid;
        }

        AudioTrack track = activeTrackRef.get();
        if (track == null) {
            lastAnalyzeNanos = nowNanos;
            lastAnalyzeValid = false;
            return false;
        }

        boolean trackPlaying;
        long head;
        try {
            if (track.getState() == AudioTrack.STATE_UNINITIALIZED) {
                lastAnalyzeNanos = nowNanos;
                lastAnalyzeValid = false;
                return false;
            }
            trackPlaying = track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING;
            head = Integer.toUnsignedLong(track.getPlaybackHeadPosition());
        } catch (Throwable ignored) {
            lastAnalyzeNanos = nowNanos;
            lastAnalyzeValid = false;
            return false;
        }

        if ((!trackPlaying && !playing)
                || (SystemClock.elapsedRealtime() - lastFeedElapsedMs > 1500L && !trackPlaying)) {
            lastAnalyzeNanos = nowNanos;
            lastAnalyzeValid = false;
            return false;
        }

        int localSr;
        int localStep;

        synchronized (RING_LOCK) {
            if (written <= segmentStart || sampleRate <= 0) {
                lastAnalyzeNanos = nowNanos;
                lastAnalyzeValid = false;
                return false;
            }
            localSr = sampleRate;
            localStep = Math.max(1, (int) Math.round(localSr / TARGET_SR));

            if (lastUiEpoch != segmentEpoch || head != lastObservedHead) {
                lastUiEpoch = segmentEpoch;
                lastObservedHead = head;
                lastObservedHeadNanos = nowNanos;
            }

            long smoothHead = head;
            if (trackPlaying && lastObservedHeadNanos > 0L) {
                long dtHeadNanos = Math.max(0L, nowNanos - lastObservedHeadNanos);
                long extra = Math.min(localSr / 20L, Math.round((dtHeadNanos / 1e9) * localSr));
                smoothHead = head + extra;
            }

            if (head < headBase) {
                headBase = 0L;
            }
            long playedFrames = Math.max(0L, smoothHead - headBase);
            if (playedFrames > trackFramesWritten) {
                playedFrames = trackFramesWritten;
            }

            long halLatency = localSr / 28L;
            long sampleIdx = Math.max(segmentStart, segmentStart + playedFrames - halLatency);
            if (sampleIdx > written) sampleIdx = written;

            long minValid = Math.max(segmentStart, written - RING_SIZE);
            if (sampleIdx < minValid) sampleIdx = minValid;

            long halfSpan = ((long) localStep * N_FFT) / 2L;
            long startSample = sampleIdx - halfSpan;

            float prev = 0f;
            for (int i = 0; i < N_FFT; i++) {
                long idx = startSample + (long) i * localStep;
                float s = (idx >= minValid && idx < written) ? RING[(int) (idx & RING_MASK)] : 0f;
                float emphasized = s - PREEMPHASIS * prev;
                prev = s;
                UI_RE[i] = emphasized * HANN_WINDOW[i];
                UI_IM[i] = 0f;
            }
        }

        ensureFilterbank(localSr, localStep);
        fft(UI_RE, UI_IM);

        float frameMax = 1e-10f;
        for (int b = 0; b < NUM_BARS; b++) {
            float[] weights = melFb[b];
            int left = fLeft[b];
            int right = fRight[b];
            float sum = 0f;
            for (int k = left; k < right; k++) {
                float w = weights[k];
                if (w > 0f) {
                    float mag2 = UI_RE[k] * UI_RE[k] + UI_IM[k] * UI_IM[k];
                    sum += mag2 * w;
                }
            }
            sum *= TILT[b];
            if (sum > frameMax) frameMax = sum;
            UI_RAW_BANDS[b] = sum;
        }

        double dtSec = lastAnalyzeNanos == 0L
                ? 0.016
                : Math.min(1.0, Math.max(0.0, (nowNanos - lastAnalyzeNanos) / 1e9));
        lastAnalyzeNanos = nowNanos;

        float decay = (float) Math.pow(10.0, (-RUNNING_MAX_FALL_DB_PER_SEC * dtSec) / 10.0);
        runningMax = Math.max(RUNNING_MAX_FLOOR, Math.max(frameMax, runningMax * decay));

        int bassBins = Math.max(1, Math.min(NUM_BARS, Math.max(2, NUM_BARS / 6)));
        float bassSum = 0f;
        float denom = runningMax * HEADROOM;

        for (int b = 0; b < NUM_BARS; b++) {
            float db = (float) (10.0 * Math.log10(Math.max(1e-12, UI_RAW_BANDS[b] / denom)));
            float norm = (db - MIN_DB) / 30.0f;
            if (norm < 0f) norm = 0f;
            else if (norm > 1f) norm = 1f;

            if (b < bassBins) bassSum += norm;

            float scaled = norm * SENSITIVITY;
            if (scaled > 1f) scaled = 1f;
            UI_RAW_BANDS[b] = scaled;
        }

        float rawBass = bassSum / bassBins;
        if (dtSec > 0.25) {
            bassLevel = rawBass;
            System.arraycopy(UI_RAW_BANDS, 0, UI_SMOOTHED, 0, NUM_BARS);
        } else {
            float bassAlpha = (float) (1.0 - Math.exp(-dtSec / BASS_TAU_SEC));
            bassLevel += (rawBass - bassLevel) * bassAlpha;

            float attackAlpha = (float) (1.0 - Math.exp(-dtSec / ATTACK_TAU_SEC));
            float releaseAlpha = (float) (1.0 - Math.exp(-dtSec / RELEASE_TAU_SEC));
            for (int b = 0; b < NUM_BARS; b++) {
                float cur = UI_SMOOTHED[b];
                float target = UI_RAW_BANDS[b];
                float alpha = target >= cur ? attackAlpha : releaseAlpha;
                UI_SMOOTHED[b] = cur + (target - cur) * alpha;
            }
        }

        lastAnalyzeValid = true;
        System.arraycopy(UI_SMOOTHED, 0, outBars, 0, NUM_BARS);
        return true;
    }

    private static void prepareTrackLocked(AudioTrack track, int enc) {
        boolean wake = false;
        if (activeTrackRef.get() != track) {
            switchTrackLocked(track);
            wake = true;
        }
        int sr = track.getSampleRate();
        int ch = track.getChannelCount();
        if (sr > 0) sampleRate = sr;
        if (ch > 0) channels = ch;
        encoding = enc;
        if (wake) {
            LiquidGlassTabBar.wakeMiniPlayerVisualizer();
        }
    }

    private static void switchTrackLocked(AudioTrack track) {
        activeTrackRef = new WeakReference<>(track);
        int sr = track.getSampleRate();
        int ch = track.getChannelCount();
        if (sr > 0) sampleRate = sr;
        if (ch > 0) channels = ch;
        encoding = track.getAudioFormat();
        segmentStart = written;
        trackFramesWritten = 0L;
        headBase = readPlaybackHeadSafe(track);
        segmentEpoch++;
    }

    private static long readPlaybackHeadSafe(AudioTrack track) {
        try {
            if (track.getState() == AudioTrack.STATE_UNINITIALIZED) return 0L;
            return Integer.toUnsignedLong(track.getPlaybackHeadPosition());
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static void pushShortsLocked(short[] src, int offset, int totalShorts, int chCount) {
        int frames = totalShorts / chCount;
        float norm = 32768f * chCount;
        for (int i = 0; i < frames; i++) {
            int base = offset + i * chCount;
            float sum = 0f;
            for (int c = 0; c < chCount; c++) {
                sum += src[base + c];
            }
            RING[(int) (written & RING_MASK)] = sum / norm;
            written++;
            trackFramesWritten++;
        }
        lastFeedElapsedMs = SystemClock.elapsedRealtime();
    }

    private static void pushFloatsLocked(float[] src, int offset, int totalFloats, int chCount) {
        int frames = totalFloats / chCount;
        for (int i = 0; i < frames; i++) {
            int base = offset + i * chCount;
            float sum = 0f;
            for (int c = 0; c < chCount; c++) {
                sum += src[base + c];
            }
            RING[(int) (written & RING_MASK)] = sum / chCount;
            written++;
            trackFramesWritten++;
        }
        lastFeedElapsedMs = SystemClock.elapsedRealtime();
    }

    private static void resetRingLocked() {
        written = 0L;
        segmentStart = 0L;
        trackFramesWritten = 0L;
        headBase = 0L;
        segmentEpoch++;
        lastFeedElapsedMs = 0L;
        lastAnalyzeNanos = 0L;
        lastAnalyzeValid = false;
        runningMax = RUNNING_MAX_FLOOR;
        bassLevel = 0f;
        Arrays.fill(UI_SMOOTHED, 0f);
    }

    private static void ensureFilterbank(int sr, int newStep) {
        if (fbSampleRate == sr && step == newStep && melFb != null) return;
        fbSampleRate = sr;
        step = newStep;
        double effSr = (double) sr / step;
        double fMax = effSr * 0.5;
        double melLow = hzToMel(0.0);
        double melHigh = hzToMel(fMax);

        int nPoints = NUM_BARS + 2;
        double[] hz = new double[nPoints];
        int[] bins = new int[nPoints];
        for (int i = 0; i < nPoints; i++) {
            double m = melLow + i * (melHigh - melLow) / (NUM_BARS + 1);
            hz[i] = melToHz(m);
            bins[i] = (int) Math.floor((N_FFT + 1) * hz[i] / effSr);
        }

        int nBins = N_FFT / 2 + 1;
        melFb = new float[NUM_BARS][nBins];
        fLeft = new int[NUM_BARS];
        fRight = new int[NUM_BARS];

        for (int m = 1; m <= NUM_BARS; m++) {
            int idx = m - 1;
            int left = bins[m - 1];
            int center = bins[m];
            int right = Math.min(bins[m + 1], nBins);
            fLeft[idx] = left;
            fRight[idx] = right;

            double norm = 2.0 / Math.max(1e-9, hz[m + 1] - hz[m - 1]);
            for (int k = left; k < center && k < nBins; k++) {
                if (center != left) {
                    melFb[idx][k] = (float) (((double) (k - left) / (center - left)) * norm);
                }
            }
            for (int k = center; k < right; k++) {
                if (bins[m + 1] != center) {
                    melFb[idx][k] = (float) (((double) (bins[m + 1] - k) / (bins[m + 1] - center)) * norm);
                }
            }
        }
    }

    private static double hzToMel(double f) {
        if (f >= 1000.0) {
            double logStep = Math.log(6.4) / 27.0;
            return 15.0 + Math.log(f / 1000.0) / logStep;
        }
        return f / 66.66666666666667;
    }

    private static double melToHz(double m) {
        if (m >= 15.0) {
            double logStep = Math.log(6.4) / 27.0;
            return 1000.0 * Math.exp((m - 15.0) * logStep);
        }
        return m * 66.66666666666667;
    }

    private static void fft(float[] re, float[] im) {
        int n = re.length;
        int j = 0;
        for (int i = 1; i < n; i++) {
            int bit = n >> 1;
            while (j >= bit) {
                j -= bit;
                bit >>= 1;
            }
            j += bit;
            if (i < j) {
                float tr = re[i];
                float ti = im[i];
                re[i] = re[j];
                im[i] = im[j];
                re[j] = tr;
                im[j] = ti;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            int half = len >> 1;
            double ang = -2.0 * Math.PI / len;
            float wStepR = (float) Math.cos(ang);
            float wStepI = (float) Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                float wR = 1f;
                float wI = 0f;
                for (int k = 0; k < half; k++) {
                    int even = i + k;
                    int odd = even + half;
                    float oR = re[odd] * wR - im[odd] * wI;
                    float oI = re[odd] * wI + im[odd] * wR;
                    re[odd] = re[even] - oR;
                    im[odd] = im[even] - oI;
                    re[even] += oR;
                    im[even] += oI;
                    float nextWR = wR * wStepR - wI * wStepI;
                    wI = wR * wStepI + wI * wStepR;
                    wR = nextWR;
                }
            }
        }
    }
}