package nl.johninnl.soundcloud;

import android.app.Activity;
import android.content.res.Resources;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Zero-requestLayout() GPU clipBounds expand/collapse for landscape/tablet SoundCloud player,
 * plus safe deduplication for phone/tablet slides, WidthView, DrawableRoundCorners, ArtworkView,
 * TrackPagePresenterInsetsKt, and WaveformViewController width deferral.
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
    private static final WeakHashMap<View, int[]> BG_CACHE = new WeakHashMap<>();
    private static final WeakHashMap<View, Integer> ARTWORK_CORNER_CACHE = new WeakHashMap<>();

    private static volatile int currentSheetState = STATE_COLLAPSED;
    private static boolean flushingWidth;
    private static boolean reapplyingState;
    private static final WeakHashMap<Object, WfCtrlState> WF_STATES = new WeakHashMap<>();

    // Large-screen slider state
    private static WeakReference<View> cachedPlayerRoot = new WeakReference<>(null);
    private static WeakReference<Activity> cachedRootAct = new WeakReference<>(null);
    private static final LinkedHashSet<View> ROOT_ONLY_SET = new LinkedHashSet<>(1);
    private static View rootOnlyView;

    private static boolean sheetIsWidthAnimating;
    private static boolean clipSlideActive;
    private static int activeSysW;
    private static int activeMiniW;
    private static int activeMiniMargin;
    private static int activeCollapsedFooterW;
    private static int currentSlideMargin;
    private static int pendingSlideMargin;
    private static boolean hasPendingSlideMargin;

    private static int idPlayerRoot;
    private static int idPlayerTrackPager;
    private static int idFooterControls;
    private static int idMiniPlayerWidth;
    private static int idFooterHorizPad;
    private static boolean idsResolved;

    private static boolean layoutListenerAttached;
    private static final Rect CLIP_RECT = new Rect();

    private static final View.OnLayoutChangeListener CLIP_SYNC_LISTENER =
            (v, l, t, r, b, ol, ot, or, ob) -> {
                if (!clipSlideActive) return;
                int w = r - l;
                int h = b - t;
                if (w >= activeSysW - 4 && h > 0) {
                    if (currentSlideMargin > 0) {
                        CLIP_RECT.set(currentSlideMargin, 0, w, h);
                        v.setClipBounds(CLIP_RECT);
                    } else if (v.getClipBounds() != null) {
                        v.setClipBounds(null);
                    }
                    syncAllPagerFooters(v, true);
                }
            };

    private SmoothSlideHelper() {
    }

    private static void ensureIds(View anyView) {
        if (idsResolved || anyView == null) return;
        Resources res = anyView.getResources();
        String pkg = anyView.getContext().getPackageName();
        idPlayerRoot = res.getIdentifier("player_root", "id", pkg);
        idPlayerTrackPager = res.getIdentifier("player_track_pager", "id", pkg);
        idFooterControls = res.getIdentifier("footer_controls", "id", pkg);
        idMiniPlayerWidth = res.getIdentifier("miniplayer_width", "dimen", pkg);
        idFooterHorizPad = res.getIdentifier("mini_player_horizontal_tablets_padding", "dimen", pkg);
        idsResolved = true;
    }

    private static boolean computeTabletMetrics(View anyView) {
        if (anyView == null) return false;
        ensureIds(anyView);
        int sysW = Resources.getSystem().getDisplayMetrics().widthPixels;
        int actW = anyView.getResources().getDisplayMetrics().widthPixels;
        // Disable clipBounds mode in multi-window / split-screen (safe layout-param fallback).
        if (sysW <= 0 || actW != sysW || idMiniPlayerWidth == 0) {
            return false;
        }
        int rawMiniW = anyView.getResources().getDimensionPixelSize(idMiniPlayerWidth);
        int miniW = Math.min(rawMiniW, sysW / 2);
        if (miniW <= 0 || miniW >= sysW - 4) {
            return false;
        }
        int footerPad = idFooterHorizPad != 0
                ? anyView.getResources().getDimensionPixelSize(idFooterHorizPad)
                : 0;
        activeSysW = sysW;
        activeMiniW = miniW;
        activeMiniMargin = sysW - miniW;
        activeCollapsedFooterW = Math.max(1, miniW - 2 * footerPad);
        return true;
    }

    private static boolean isSlidingState(int state) {
        return state == STATE_DRAGGING || state == STATE_SETTLING;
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

    private static void setMarginStartAndWidthIfChanged(View v, int marginStart, int width) {
        if (v == null) return;
        ViewGroup.LayoutParams raw = v.getLayoutParams();
        if (raw instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) raw;
            boolean changed = false;
            if (mlp.getMarginStart() != marginStart) {
                mlp.setMarginStart(marginStart);
                changed = true;
            }
            if (mlp.width != width) {
                mlp.width = width;
                changed = true;
            }
            if (changed) {
                v.setLayoutParams(mlp);
            }
        } else if (raw != null && raw.width != width) {
            raw.width = width;
            v.setLayoutParams(raw);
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

    public static void setBackgroundResIfChanged(View v, int resId) {
        if (v == null) return;
        int[] entry = BG_CACHE.get(v);
        if (entry != null && entry[0] == 1 && entry[1] == resId) return;
        if (entry == null) {
            BG_CACHE.put(v, new int[]{1, resId});
        } else {
            entry[0] = 1;
            entry[1] = resId;
        }
        v.setBackgroundResource(resId);
    }

    public static void setBackgroundColorIfChanged(View v, int color) {
        if (v == null) return;
        int[] entry = BG_CACHE.get(v);
        if (entry != null && entry[0] == 2 && entry[1] == color) return;
        if (entry == null) {
            BG_CACHE.put(v, new int[]{2, color});
        } else {
            entry[0] = 2;
            entry[1] = color;
        }
        v.setBackgroundColor(color);
    }

    public static boolean shouldApplyArtworkCorner(View v, int radiusPx) {
        if (v == null) return false;
        Integer prev = ARTWORK_CORNER_CACHE.get(v);
        if (prev != null && prev == radiusPx) return false;
        ARTWORK_CORNER_CACHE.put(v, radiusPx);
        return true;
    }

    public static boolean shouldClearArtworkCorner(View v) {
        if (v == null) return false;
        Integer prev = ARTWORK_CORNER_CACHE.get(v);
        if (prev != null && prev == 0) return false;
        ARTWORK_CORNER_CACHE.put(v, 0);
        return true;
    }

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

    private static void syncAllPagerFooters(View root, boolean slidingClip) {
        if (root == null || idPlayerTrackPager == 0 || idFooterControls == 0) return;
        View pagerRaw = root.findViewById(idPlayerTrackPager);
        if (!(pagerRaw instanceof ViewGroup)) return;
        ViewGroup pager = (ViewGroup) pagerRaw;
        boolean rootReadyForTx = root.getWidth() >= activeSysW - 4;

        for (int i = 0; i < pager.getChildCount(); i++) {
            View page = pager.getChildAt(i);
            if (page == null) continue;
            View fc = page.findViewById(idFooterControls);
            if (fc == null) continue;
            if (slidingClip) {
                setWidthIfChanged(fc, activeCollapsedFooterW);
                float targetTx = rootReadyForTx ? activeMiniMargin : 0f;
                if (Math.abs(fc.getTranslationX() - targetTx) > 0.5f) {
                    fc.setTranslationX(targetTx);
                }
            } else {
                if (fc.getTranslationX() != 0f) {
                    fc.setTranslationX(0f);
                }
                setWidthIfChanged(fc, ViewGroup.LayoutParams.MATCH_PARENT);
            }
        }
    }

    public static void onSheetStateChanged(int state, View sheet) {
        currentSheetState = state;
        if (sheet == null) return;
        ensureIds(sheet);

        View prev = cachedPlayerRoot.get();
        if (prev != null && prev != sheet) {
            detachClipListener(prev);
        }
        cachedPlayerRoot = new WeakReference<>(sheet);

        if (isSlidingState(state)) {
            boolean canUseClip = sheetIsWidthAnimating && computeTabletMetrics(sheet);
            if (canUseClip) {
                if (!clipSlideActive) {
                    clipSlideActive = true;
                    currentSlideMargin = activeMiniMargin;
                    attachClipListener(sheet);
                }
                if (sheet.getLayerType() == View.LAYER_TYPE_HARDWARE) {
                    sheet.setLayerType(View.LAYER_TYPE_NONE, null);
                }
            } else {
                boolean isTablet = sheet.getResources().getConfiguration().smallestScreenWidthDp >= 600;
                if (!isTablet && !sheetIsWidthAnimating
                        && sheet.isHardwareAccelerated()
                        && sheet.getLayerType() != View.LAYER_TYPE_HARDWARE) {
                    sheet.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                }
            }
        } else {
            boolean wasClip = clipSlideActive;
            clipSlideActive = false;
            detachClipListener(sheet);
            if (sheet.getClipBounds() != null) {
                sheet.setClipBounds(null);
            }
            if (sheet.getLayerType() == View.LAYER_TYPE_HARDWARE) {
                sheet.setLayerType(View.LAYER_TYPE_NONE, null);
            }

            if (wasClip || sheetIsWidthAnimating) {
                syncAllPagerFooters(sheet, false);
                if (computeTabletMetrics(sheet)) {
                    if (state == STATE_EXPANDED) {
                        hasPendingSlideMargin = false;
                        setMarginStartAndWidthIfChanged(sheet, 0, activeSysW);
                    } else if (state == STATE_COLLAPSED || state == STATE_HIDDEN) {
                        hasPendingSlideMargin = false;
                        setMarginStartAndWidthIfChanged(sheet, activeMiniMargin, activeMiniW);
                    }
                }
            } else if (hasPendingSlideMargin) {
                hasPendingSlideMargin = false;
                setMarginStartIfChanged(sheet, pendingSlideMargin);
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

    // ------------------------------------------------------------ MiniPlayerLargeScreenSlider hooks

    public static boolean handleSliderMargin(Activity act, int marginStart) {
        if (act == null) return false;
        if (marginStart > 0) {
            sheetIsWidthAnimating = true;
        }
        View root = resolvePlayerRoot(act);
        if (root == null) return false;

        if (isSlidingState(currentSheetState) && sheetIsWidthAnimating && computeTabletMetrics(root)) {
            if (!clipSlideActive) {
                clipSlideActive = true;
                attachClipListener(root);
            }
            if (root.getLayerType() == View.LAYER_TYPE_HARDWARE) {
                root.setLayerType(View.LAYER_TYPE_NONE, null);
            }
            currentSlideMargin = Math.max(0, Math.min(activeMiniMargin, marginStart));
            // Single layout pass to full width at start of slide; 0 setLayoutParams() on frames 2..120!
            setMarginStartAndWidthIfChanged(root, 0, activeSysW);
            syncAllPagerFooters(root, true);
            if (root.getWidth() >= activeSysW - 4 && root.getHeight() > 0) {
                if (currentSlideMargin > 0) {
                    CLIP_RECT.set(currentSlideMargin, 0, root.getWidth(), root.getHeight());
                    root.setClipBounds(CLIP_RECT);
                } else if (root.getClipBounds() != null) {
                    root.setClipBounds(null);
                }
            }
            return true;
        }

        if (isSlidingState(currentSheetState)) {
            pendingSlideMargin = marginStart;
            hasPendingSlideMargin = true;
            return true;
        }
        hasPendingSlideMargin = false;
        setMarginStartIfChanged(root, marginStart);
        return true;
    }

    public static LinkedHashSet<?> getSliderRootSetIfSliding(Activity act) {
        if (act == null || !isSlidingState(currentSheetState)) return null;
        View root = resolvePlayerRoot(act);
        if (root == null) return null;
        if (rootOnlyView != root) {
            ROOT_ONLY_SET.clear();
            ROOT_ONLY_SET.add(root);
            rootOnlyView = root;
        }
        return ROOT_ONLY_SET;
    }

    public static int resolveActiveWidth(LinkedHashSet<?> views, int requestedWidth) {
        if (clipSlideActive && activeSysW > requestedWidth) {
            // Keep BottomSheetBehavior.maxWidth at full screen width while clipBounds runs.
            return activeSysW;
        }
        return requestedWidth;
    }

    public static boolean applySliderWidthsMerged(LinkedHashSet<?> views, int width) {
        if (views == null) return false;

        View root = cachedPlayerRoot.get();
        if (root != null) ensureIds(root);
        if (idPlayerRoot == 0) {
            for (Object o : views) {
                if (o instanceof View) {
                    ensureIds((View) o);
                    break;
                }
            }
        }
        if (idPlayerRoot == 0) return false;

        if (clipSlideActive && isSlidingState(currentSheetState)) {
            // Ensure inner structural wrappers are MATCH_PARENT; leave footer_controls to syncAllPagerFooters.
            for (Object o : views) {
                if (!(o instanceof View)) continue;
                View v = (View) o;
                int id = v.getId();
                if (id == idPlayerRoot) {
                    cachedPlayerRoot = new WeakReference<>(v);
                } else if (id != idFooterControls) {
                    setWidthIfChanged(v, ViewGroup.LayoutParams.MATCH_PARENT);
                }
            }
            // ZERO setLayoutParams() during active clipBounds slide!
            return true;
        }

        int fullW = Resources.getSystem().getDisplayMetrics().widthPixels;
        if (fullW > 0 && width < fullW - 4) {
            sheetIsWidthAnimating = true;
        }

        View foundRoot = null;
        for (Object o : views) {
            if (!(o instanceof View)) continue;
            View v = (View) o;
            if (v.getId() == idPlayerRoot) {
                foundRoot = v;
                cachedPlayerRoot = new WeakReference<>(v);
            } else {
                setWidthIfChanged(v, ViewGroup.LayoutParams.MATCH_PARENT);
            }
        }
        if (foundRoot == null) foundRoot = root;

        if (foundRoot != null) {
            if (hasPendingSlideMargin) {
                hasPendingSlideMargin = false;
                setMarginStartAndWidthIfChanged(foundRoot, pendingSlideMargin, width);
            } else {
                setWidthIfChanged(foundRoot, width);
            }
        }
        return true;
    }

    private static View resolvePlayerRoot(Activity act) {
        View cached = cachedPlayerRoot.get();
        if (cached != null && cachedRootAct.get() == act && cached.isAttachedToWindow()) {
            return cached;
        }
        if (!idsResolved) {
            Resources res = act.getResources();
            String pkg = act.getPackageName();
            idPlayerRoot = res.getIdentifier("player_root", "id", pkg);
            idPlayerTrackPager = res.getIdentifier("player_track_pager", "id", pkg);
            idFooterControls = res.getIdentifier("footer_controls", "id", pkg);
            idMiniPlayerWidth = res.getIdentifier("miniplayer_width", "dimen", pkg);
            idFooterHorizPad = res.getIdentifier("mini_player_horizontal_tablets_padding", "dimen", pkg);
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

        if (st.lastAppliedWidth == newWidth && st.lastAppliedOri == ori) {
            st.pendingWidth = -1;
            return true;
        }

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

    public static void setWaveformVisibilityOnSlide(View wf, int origVis, float slideOffset) {
        if (wf == null) return;
        int target = origVis;
        if (wf.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            target = (origVis == View.VISIBLE
                    && (slideOffset >= 0.99f || currentSheetState == STATE_EXPANDED))
                    ? View.VISIBLE : View.GONE;
        }
        if (wf.getVisibility() != target) {
            wf.setVisibility(target);
        }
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