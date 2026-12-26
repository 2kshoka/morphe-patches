package nl.johninnl.soundcloud;

import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Clean, zero-clipBounds optimizations for landscape/tablet player expand/collapse:
 * - Defers WaveformViewController.a(newWidth) during DRAGGING/SETTLING/COLLAPSED so the waveform
 *   stops rebuilding 9x requestLayout() + RxJava and stops jumping between 0:00 and playhead.
 * - Immediately restores each controller's last ViewPlaybackState after any real width update.
 * - Promotes player_root to LAYER_TYPE_HARDWARE strictly during DRAGGING/SETTLING.
 * - Deduplicates Window.setStatusBarColor(), View.setLayoutParams(width), and TrackPagePresenterInsetsKt.
 */
@SuppressWarnings("unused")
public final class SmoothSlideHelper {

    private static final int STATE_DRAGGING = 1;
    private static final int STATE_SETTLING = 2;
    private static final int STATE_EXPANDED = 3;
    private static final int STATE_COLLAPSED = 4;
    private static final int STATE_HIDDEN = 5;

    private static final class WfCtrlState {
        int lastAppliedWidth = -1;
        int lastAppliedOri = -1;
        int pendingWidth = -1;
        Object lastPlaybackState;
    }

    private static WeakReference<Window> lastStatusBarWin = new WeakReference<>(null);
    private static int lastStatusBarColor;
    private static boolean hasStatusBarColor;

    private static int slideFrameDepth;
    private static final WeakHashMap<View, int[]> INSET_CACHE_0 = new WeakHashMap<>();
    private static final WeakHashMap<View, int[]> INSET_CACHE_1 = new WeakHashMap<>();

    private static volatile int currentSheetState = STATE_COLLAPSED;
    private static boolean flushingWidth;
    private static boolean reapplyingState;
    private static final WeakHashMap<Object, WfCtrlState> WF_STATES = new WeakHashMap<>();

    private SmoothSlideHelper() {
    }

    // ------------------------------------------------------------ Sheet / Slide optimizations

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
        currentSheetState = state;
        if (sheet == null) return;

        if (state == STATE_DRAGGING || state == STATE_SETTLING) {
            if (sheet.isHardwareAccelerated() && sheet.getLayerType() != View.LAYER_TYPE_HARDWARE) {
                sheet.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            }
        } else {
            if (sheet.getLayerType() == View.LAYER_TYPE_HARDWARE) {
                sheet.setLayerType(View.LAYER_TYPE_NONE, null);
            }
            if (state == STATE_EXPANDED) {
                flushPendingWaveformWidths();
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
        return slideFrameDepth > 0 && unchanged;
    }

    // ------------------------------------------------------------ WaveformViewController guards

    public static void recordWaveformState(Object ctrl, Object state) {
        if (ctrl == null || state == null) return;
        WfCtrlState st = getOrCreate(ctrl);
        st.lastPlaybackState = state;
    }

    public static boolean shouldDeferWaveformWidth(Object ctrl, int newWidth) {
        if (ctrl == null || newWidth <= 0 || flushingWidth) return false;

        View wf = getControllerWaveformView(ctrl);
        if (wf == null) return false;

        int ori = wf.getResources().getConfiguration().orientation;
        WfCtrlState st = getOrCreate(ctrl);

        // Already laid out at this exact width and orientation -> skip full rebuild.
        if (st.lastAppliedWidth == newWidth && st.lastAppliedOri == ori) {
            st.pendingWidth = -1;
            return true;
        }

        // Never defer the very first sizing pass on a brand-new controller.
        boolean appliedOnce = st.lastAppliedWidth > 0;
        if (appliedOnce) {
            int sheetState = currentSheetState;
            if (sheetState == STATE_DRAGGING
                    || sheetState == STATE_SETTLING
                    || sheetState == STATE_COLLAPSED
                    || sheetState == STATE_HIDDEN) {
                st.pendingWidth = newWidth;
                return true;
            }
        }

        st.lastAppliedWidth = newWidth;
        st.lastAppliedOri = ori;
        st.pendingWidth = -1;
        return false;
    }

    public static void onWaveformWidthApplied(Object ctrl) {
        if (ctrl == null || reapplyingState) return;
        WfCtrlState st = WF_STATES.get(ctrl);
        if (st == null || st.lastPlaybackState == null) return;

        // Immediately restore playhead position so WaveformViewController.a() never flashes 0:00.
        reapplyingState = true;
        try {
            applyControllerState(ctrl, st.lastPlaybackState);
        } catch (Throwable ignored) {
        } finally {
            reapplyingState = false;
        }
    }

    private static void flushPendingWaveformWidths() {
        ArrayList<Map.Entry<Object, WfCtrlState>> entries = new ArrayList<>(WF_STATES.entrySet());
        for (int i = 0; i < entries.size(); i++) {
            Map.Entry<Object, WfCtrlState> e = entries.get(i);
            Object ctrl = e.getKey();
            WfCtrlState st = e.getValue();
            if (ctrl == null || st == null || st.pendingWidth <= 0) continue;

            View wf = getControllerWaveformView(ctrl);
            if (wf == null || !wf.isAttachedToWindow()) continue;

            int ori = wf.getResources().getConfiguration().orientation;
            int targetW = st.pendingWidth;
            st.pendingWidth = -1;

            if (st.lastAppliedWidth == targetW && st.lastAppliedOri == ori) {
                continue;
            }

            st.lastAppliedWidth = targetW;
            st.lastAppliedOri = ori;
            flushingWidth = true;
            try {
                applyControllerWidth(ctrl, targetW);
            } catch (Throwable ignored) {
            } finally {
                flushingWidth = false;
            }
        }
    }

    private static WfCtrlState getOrCreate(Object ctrl) {
        WfCtrlState st = WF_STATES.get(ctrl);
        if (st == null) {
            st = new WfCtrlState();
            WF_STATES.put(ctrl, st);
        }
        return st;
    }

    // ------------------------------------------------------------ Patch-filled stubs

    public static View getControllerWaveformView(Object ctrl) {
        return (ctrl == null || System.nanoTime() == 0L) ? null : null;
    }

    public static void applyControllerWidth(Object ctrl, int width) {
        if (ctrl != null && width == Integer.MIN_VALUE) System.identityHashCode(ctrl);
    }

    public static void applyControllerState(Object ctrl, Object state) {
        if (ctrl != null && state != null && ctrl == state) System.identityHashCode(ctrl);
    }
}