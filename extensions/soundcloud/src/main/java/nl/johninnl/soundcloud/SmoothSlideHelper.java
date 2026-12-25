package nl.johninnl.soundcloud;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.WeakHashMap;

/**
 * Eliminates the 7x per-frame requestLayout() + findViewById() + allocation storm in
 * MiniPlayerLargeScreenSlider during landscape/tablet player expand/collapse animations.
 * Uses GPU setClipBounds() + LAYER_TYPE_HARDWARE during DRAGGING/SETTLING for locked 120 FPS.
 */
@SuppressWarnings("unused")
public final class SmoothSlideHelper {

    private static final int STATE_DRAGGING = 1;
    private static final int STATE_SETTLING = 2;
    private static final int STATE_EXPANDED = 3;
    private static final int STATE_COLLAPSED = 4;
    private static final int STATE_HIDDEN = 5;

    private static WeakReference<Window> lastStatusBarWin = new WeakReference<>(null);
    private static int lastStatusBarColor;
    private static boolean hasStatusBarColor;

    private static int slideFrameDepth;
    private static final WeakHashMap<View, int[]> INSET_CACHE_0 = new WeakHashMap<>();
    private static final WeakHashMap<View, int[]> INSET_CACHE_1 = new WeakHashMap<>();

    // Large-screen slider state
    private static volatile boolean isSliding;
    private static WeakReference<View> cachedPlayerRoot = new WeakReference<>(null);
    private static WeakReference<Activity> cachedRootAct = new WeakReference<>(null);
    private static WeakReference<Activity> cachedActE = new WeakReference<>(null);
    private static WeakReference<LinkedHashSet<?>> cachedSetE = new WeakReference<>(null);
    private static WeakReference<Activity> cachedActF = new WeakReference<>(null);
    private static WeakReference<ArrayList<?>> cachedListF = new WeakReference<>(null);

    private static int lastRequestedMarginStart = -1;
    private static int lastRequestedWidth = -1;
    private static int lastFullScreenWidth = -1;
    private static final Rect CLIP_RECT = new Rect();
    private static int idPlayerRoot;
    private static boolean idPlayerRootResolved;

    private SmoothSlideHelper() {
    }

    // ------------------------------------------------------------ Existing optimizations

    public static void setWidthIfChanged(View v, int targetWidth) {
        if (v == null) return;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null && lp.width != targetWidth) {
            lp.width = targetWidth;
            v.setLayoutParams(lp);
        }
    }

    private static void setMarginStartIfChanged(View v, int marginStart) {
        if (v == null) return;
        ViewGroup.LayoutParams raw = v.getLayoutParams();
        if (raw instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) raw;
            if (mlp.getMarginStart() != marginStart) {
                mlp.setMarginStart(marginStart);
                v.setLayoutParams(mlp);
            }
        }
    }

    public static void setStatusBarColorIfChanged(Window win, int color) {
        if (win == null) return;
        if (hasStatusBarColor && lastStatusBarWin.get() == win && lastStatusBarColor == color) {
            return;
        }
        hasStatusBarColor = true;
        lastStatusBarWin = new WeakReference<>(win);
        lastStatusBarColor = color;
        win.setStatusBarColor(color);
    }

    public static void beginSlideFrame() {
        slideFrameDepth++;
    }

    public static void endSlideFrame() {
        if (slideFrameDepth > 0) slideFrameDepth--;
    }

    public static boolean shouldSkipInset0(View v, int px) {
        return checkAndRecordInset(INSET_CACHE_0, v, px);
    }

    public static boolean shouldSkipInset1(View v, int px) {
        return checkAndRecordInset(INSET_CACHE_1, v, px);
    }

    private static boolean checkAndRecordInset(WeakHashMap<View, int[]> cache, View v, int px) {
        if (v == null) return false;
        int ori = v.getResources().getConfiguration().orientation;
        int[] entry = cache.get(v);
        if (entry == null) {
            cache.put(v, new int[]{ori, px});
            return false;
        }
        boolean unchanged = (entry[0] == ori && entry[1] == px);
        entry[0] = ori;
        entry[1] = px;
        return slideFrameDepth > 0 && unchanged;
    }

    // ------------------------------------------------------------ Sheet state & GPU layer

    public static void onSheetStateChanged(int state, View sheet) {
        if (sheet == null) return;
        cachedPlayerRoot = new WeakReference<>(sheet);
        int sw = sheet.getResources().getDisplayMetrics().widthPixels;
        if (sw > 0) lastFullScreenWidth = sw;

        if (state == STATE_DRAGGING || state == STATE_SETTLING) {
            isSliding = true;
            if (sheet.isHardwareAccelerated() && sheet.getLayerType() != View.LAYER_TYPE_HARDWARE) {
                sheet.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            }
        } else {
            isSliding = false;
            if (sheet.getClipBounds() != null) {
                sheet.setClipBounds(null);
            }
            if (sheet.getLayerType() == View.LAYER_TYPE_HARDWARE) {
                sheet.setLayerType(View.LAYER_TYPE_NONE, null);
            }
            if (state == STATE_EXPANDED && lastFullScreenWidth > 0) {
                setMarginStartIfChanged(sheet, 0);
                applyWidthsDirect(cachedSetE.get(), lastFullScreenWidth);
            } else if (state == STATE_COLLAPSED || state == STATE_HIDDEN) {
                if (lastRequestedMarginStart >= 0) {
                    setMarginStartIfChanged(sheet, lastRequestedMarginStart);
                }
                if (lastRequestedWidth > 0) {
                    applyWidthsDirect(cachedSetE.get(), lastRequestedWidth);
                }
            }
        }
    }

    // ------------------------------------------------------------ MiniPlayerLargeScreenSlider hooks

    public static LinkedHashSet<?> getCachedSetE(Activity act) {
        if (act == null) return null;
        if (cachedActE.get() == act) {
            LinkedHashSet<?> set = cachedSetE.get();
            if (set != null && isSetValid(set)) return set;
        }
        cachedActE = new WeakReference<>(act);
        return null;
    }

    public static void putCachedSetE(LinkedHashSet<?> set) {
        if (set != null && !set.isEmpty()) {
            cachedSetE = new WeakReference<>(set);
        }
    }

    public static ArrayList<?> getCachedListF(Activity act) {
        if (act == null) return null;
        if (cachedActF.get() == act) {
            ArrayList<?> list = cachedListF.get();
            if (list != null && isListValid(list)) return list;
        }
        cachedActF = new WeakReference<>(act);
        return null;
    }

    public static void putCachedListF(ArrayList<?> list) {
        if (list != null && !list.isEmpty()) {
            cachedListF = new WeakReference<>(list);
        }
    }

    public static int resolveActiveWidth(LinkedHashSet<?> views, int requestedWidth) {
        lastRequestedWidth = requestedWidth;
        if (views != null && !views.isEmpty()) {
            cachedSetE = new WeakReference<>(views);
            if (lastFullScreenWidth <= 0) {
                for (Object o : views) {
                    if (o instanceof View) {
                        lastFullScreenWidth = ((View) o).getResources().getDisplayMetrics().widthPixels;
                        break;
                    }
                }
            }
        }
        if (isSliding && lastFullScreenWidth > requestedWidth) {
            // Keep BottomSheetBehavior.maxWidth & all 6 containers at full screen width during slide.
            return lastFullScreenWidth;
        }
        return requestedWidth;
    }

    public static boolean applyWidthsOptimized(LinkedHashSet<?> views, int targetWidth) {
        if (views == null) return false;
        applyWidthsDirect(views, targetWidth);
        return true;
    }

    private static void applyWidthsDirect(LinkedHashSet<?> views, int targetWidth) {
        if (views == null || targetWidth <= 0) return;
        for (Object o : views) {
            if (o instanceof View) {
                setWidthIfChanged((View) o, targetWidth);
            }
        }
    }

    public static boolean applyMarginOptimized(Activity act, int marginStart) {
        if (act == null) return false;
        lastRequestedMarginStart = marginStart;

        int fullW = act.getResources().getDisplayMetrics().widthPixels;
        if (fullW > 0) lastFullScreenWidth = fullW;

        View root = resolvePlayerRoot(act);
        if (root == null) return false;

        if (isSliding) {
            // Layout player_root ONCE at marginStart = 0 and reveal smoothly on the GPU via clipBounds.
            setMarginStartIfChanged(root, 0);
            int sw = root.getWidth();
            if (marginStart > 0 && sw >= fullW - 4 && root.getHeight() > 0) {
                CLIP_RECT.set(marginStart, 0, sw, root.getHeight());
                root.setClipBounds(CLIP_RECT);
            } else if (marginStart <= 0 && root.getClipBounds() != null) {
                root.setClipBounds(null);
            }
        } else {
            if (root.getClipBounds() != null) {
                root.setClipBounds(null);
            }
            setMarginStartIfChanged(root, marginStart);
        }
        return true;
    }

    private static View resolvePlayerRoot(Activity act) {
        View cached = cachedPlayerRoot.get();
        if (cached != null && cachedRootAct.get() == act && cached.isAttachedToWindow()) {
            return cached;
        }
        if (!idPlayerRootResolved) {
            idPlayerRoot = act.getResources().getIdentifier("player_root", "id", act.getPackageName());
            idPlayerRootResolved = true;
        }
        if (idPlayerRoot == 0) return null;
        View found = act.findViewById(idPlayerRoot);
        if (found != null) {
            cachedPlayerRoot = new WeakReference<>(found);
            cachedRootAct = new WeakReference<>(act);
        }
        return found;
    }

    private static boolean isSetValid(LinkedHashSet<?> set) {
        if (set.isEmpty()) return false;
        for (Object o : set) {
            if (o instanceof View) return ((View) o).isAttachedToWindow();
        }
        return false;
    }

    private static boolean isListValid(ArrayList<?> list) {
        if (list.isEmpty()) return false;
        for (Object o : list) {
            if (o instanceof View) return ((View) o).isAttachedToWindow();
        }
        return false;
    }
}