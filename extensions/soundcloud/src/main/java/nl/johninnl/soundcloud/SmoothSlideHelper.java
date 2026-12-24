package nl.johninnl.soundcloud;

import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/**
 * Runtime optimizations for SoundCloud's player expand/collapse animation (especially in landscape/tablet):
 * - Eliminates redundant View.setLayoutParams() storms in SlidingPlayerController$1.onSlide().
 * - Deduplicates Window.setStatusBarColor() calls while sliding.
 * - Promotes the sliding sheet to a GPU hardware layer only during DRAGGING/SETTLING (released on settle).
 * - Skips redundant TrackPagePresenterInsetsKt calls during per-frame slide updates.
 */
@SuppressWarnings("unused")
public final class SmoothSlideHelper {

    private static final int STATE_DRAGGING = 1;
    private static final int STATE_SETTLING = 2;

    private static WeakReference<Window> lastStatusBarWin = new WeakReference<>(null);
    private static int lastStatusBarColor;
    private static boolean hasStatusBarColor;

    private static int slideFrameDepth;
    private static final WeakHashMap<View, int[]> INSET_CACHE_0 = new WeakHashMap<>();
    private static final WeakHashMap<View, int[]> INSET_CACHE_1 = new WeakHashMap<>();

    private SmoothSlideHelper() {
    }

    public static void setWidthIfChanged(View v, int targetWidth) {
        if (v == null) return;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null && lp.width != targetWidth) {
            lp.width = targetWidth;
            v.setLayoutParams(lp);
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

    public static void onSheetStateChanged(int state, View sheet) {
        if (sheet == null) return;
        if (state == STATE_DRAGGING || state == STATE_SETTLING) {
            if (sheet.isHardwareAccelerated() && sheet.getLayerType() != View.LAYER_TYPE_HARDWARE) {
                sheet.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            }
        } else {
            if (sheet.getLayerType() == View.LAYER_TYPE_HARDWARE) {
                sheet.setLayerType(View.LAYER_TYPE_NONE, null);
            }
        }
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
        // Outside slide frames (bind / select), always apply fresh insets.
        return slideFrameDepth > 0 && unchanged;
    }
}