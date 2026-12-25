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
 * - Preserves true collapsed miniW/miniMargin so mid-drag values never corrupt STATE_COLLAPSED.
 * - Keeps footer_controls at miniW with translationX = savedMiniMargin while sliding so
 *   Play/Title/Artist/Heart never get clipped off by clipBounds.
 * - Applies clipBounds synchronously in OnLayoutChangeListener (zero 1-frame flash).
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

    // True collapsed bounds (never overwritten by intermediate mid-drag frames)
    private static int savedMiniMargin = -1;
    private static int savedMiniWidth = -1;
    private static int currentSlideMargin = 0;
    private static int lastFullScreenWidth = -1;

    private static final Rect CLIP_RECT = new Rect();
    private static int idPlayerRoot;
    private static int idFooterControls;
    private static boolean idsResolved;
    private static boolean layoutListenerAttached;

    private static final View.OnLayoutChangeListener CLIP_SYNC_LISTENER =
            (v, l, t, r, b, ol, ot, or, ob) -> {
                if (!isSliding) return;
                int w = r - l;
                int h = b - t;
                if (w > 0 && h > 0 && lastFullScreenWidth > 0 && w >= lastFullScreenWidth - 4) {
                    if (currentSlideMargin > 0) {
                        CLIP_RECT.set(currentSlideMargin, 0, w, h);
                        v.setClipBounds(CLIP_RECT);
                    } else if (v.getClipBounds() != null) {
                        v.setClipBounds(null);
                    }
                }
            };

    private SmoothSlideHelper() {
    }

    private static void ensureIds(View anyView) {
        if (idsResolved || anyView == null) return;
        String pkg = anyView.getContext().getPackageName();
        idPlayerRoot = anyView.getResources().getIdentifier("player_root", "id", pkg);
        idFooterControls = anyView.getResources().getIdentifier("footer_controls", "id", pkg);
        idsResolved = true;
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

    private static void attachClipListener(View sheet) {
        if (sheet != null && !layoutListenerAttached) {
            sheet.addOnLayoutChangeListener(CLIP_SYNC_LISTENER);
            layoutListenerAttached = true;
        }
    }

    private static void detachClipListener(View sheet) {
        if (sheet != null && layoutListenerAttached) {
            sheet.removeOnLayoutChangeListener(CLIP_SYNC_LISTENER);
            layoutListenerAttached = false;
        }
    }

    public static void onSheetStateChanged(int state, View sheet) {
        if (sheet == null) return;
        ensureIds(sheet);

        View prev = cachedPlayerRoot.get();
        if (prev != null && prev != sheet) {
            detachClipListener(prev);
        }
        cachedPlayerRoot = new WeakReference<>(sheet);

        int sw = sheet.getResources().getDisplayMetrics().widthPixels;
        if (sw > 0 && sw != lastFullScreenWidth) {
            // Orientation or window size changed -> reset collapsed dimension caches cleanly.
            lastFullScreenWidth = sw;
            savedMiniMargin = -1;
            savedMiniWidth = -1;
        }

        if (state == STATE_DRAGGING || state == STATE_SETTLING) {
            if (!isSliding) {
                isSliding = true;
                // Snapshot exact collapsed geometry before first layout expansion.
                ViewGroup.LayoutParams lp = sheet.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    int m = ((ViewGroup.MarginLayoutParams) lp).getMarginStart();
                    if (m > lastFullScreenWidth * 0.15f) {
                        savedMiniMargin = m;
                    }
                }
                if (lp != null && lp.width > 0 && lp.width < lastFullScreenWidth * 0.85f) {
                    savedMiniWidth = lp.width;
                }
                currentSlideMargin = savedMiniMargin > 0 ? savedMiniMargin : 0;
            }
            attachClipListener(sheet);
            if (sheet.isHardwareAccelerated() && sheet.getLayerType() != View.LAYER_TYPE_HARDWARE) {
                sheet.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            }
        } else {
            isSliding = false;
            detachClipListener(sheet);
            if (sheet.getClipBounds() != null) {
                sheet.setClipBounds(null);
            }
            if (sheet.getLayerType() == View.LAYER_TYPE_HARDWARE) {
                sheet.setLayerType(View.LAYER_TYPE_NONE, null);
            }
            if (state == STATE_EXPANDED && lastFullScreenWidth > 0) {
                setMarginStartIfChanged(sheet, 0);
                applyWidthsDirect(cachedSetE.get(), lastFullScreenWidth, false);
            } else if (state == STATE_COLLAPSED || state == STATE_HIDDEN) {
                if (savedMiniMargin >= 0) {
                    setMarginStartIfChanged(sheet, savedMiniMargin);
                }
                if (savedMiniWidth > 0) {
                    applyWidthsDirect(cachedSetE.get(), savedMiniWidth, false);
                } else {
                    applyWidthsDirect(cachedSetE.get(), lastFullScreenWidth, false);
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
        if (views != null && !views.isEmpty()) {
            cachedSetE = new WeakReference<>(views);
            if (lastFullScreenWidth <= 0) {
                for (Object o : views) {
                    if (o instanceof View) {
                        View v = (View) o;
                        ensureIds(v);
                        lastFullScreenWidth = v.getResources().getDisplayMetrics().widthPixels;
                        break;
                    }
                }
            }
        }

        if (lastFullScreenWidth > 0 && requestedWidth > 0 && requestedWidth < lastFullScreenWidth * 0.85f) {
            if (!isSliding || savedMiniWidth <= 0) {
                savedMiniWidth = requestedWidth;
            }
        }

        if (isSliding && lastFullScreenWidth > requestedWidth) {
            return lastFullScreenWidth;
        }
        return requestedWidth;
    }

    public static boolean applyWidthsOptimized(LinkedHashSet<?> views, int targetWidth) {
        if (views == null) return false;
        applyWidthsDirect(views, targetWidth, isSliding);
        return true;
    }

    private static void applyWidthsDirect(LinkedHashSet<?> views, int targetWidth, boolean slidingNow) {
        if (views == null || targetWidth <= 0) return;
        for (Object o : views) {
            if (!(o instanceof View)) continue;
            View v = (View) o;
            ensureIds(v);
            if (idFooterControls != 0 && v.getId() == idFooterControls) {
                if (slidingNow && savedMiniWidth > 0 && savedMiniMargin > 0) {
                    // Keep the miniplayer capsule intact at its collapsed width & right-edge position
                    // while it fades out, instead of stretching/clipping Play/Title/Artist.
                    setWidthIfChanged(v, savedMiniWidth);
                    if (Math.abs(v.getTranslationX() - savedMiniMargin) > 0.5f) {
                        v.setTranslationX(savedMiniMargin);
                    }
                } else {
                    if (v.getTranslationX() != 0f) {
                        v.setTranslationX(0f);
                    }
                    setWidthIfChanged(v, targetWidth);
                }
            } else {
                setWidthIfChanged(v, targetWidth);
            }
        }
    }

    public static boolean applyMarginOptimized(Activity act, int marginStart) {
        if (act == null) return false;

        int fullW = act.getResources().getDisplayMetrics().widthPixels;
        if (fullW > 0 && fullW != lastFullScreenWidth) {
            lastFullScreenWidth = fullW;
            savedMiniMargin = -1;
            savedMiniWidth = -1;
        }

        if (fullW > 0 && marginStart > fullW * 0.15f) {
            if (!isSliding || savedMiniMargin <= 0) {
                savedMiniMargin = marginStart;
            }
        }

        View root = resolvePlayerRoot(act);
        if (root == null) return false;

        if (isSliding) {
            currentSlideMargin = Math.max(0, marginStart);
            attachClipListener(root);
            setMarginStartIfChanged(root, 0);
            int sw = root.getWidth();
            if (sw >= fullW - 4 && root.getHeight() > 0) {
                if (currentSlideMargin > 0) {
                    CLIP_RECT.set(currentSlideMargin, 0, sw, root.getHeight());
                    root.setClipBounds(CLIP_RECT);
                } else if (root.getClipBounds() != null) {
                    root.setClipBounds(null);
                }
            }
        } else {
            currentSlideMargin = 0;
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
        if (idPlayerRoot == 0) {
            idPlayerRoot = act.getResources().getIdentifier("player_root", "id", act.getPackageName());
            idFooterControls = act.getResources().getIdentifier("footer_controls", "id", act.getPackageName());
            idsResolved = true;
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