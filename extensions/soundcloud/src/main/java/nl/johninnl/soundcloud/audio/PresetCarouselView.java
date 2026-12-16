package nl.johninnl.soundcloud.audio;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Horizontal Snap-Center EQ preset carousel with smooth gradient edge fades
 * and post-layout initial centering on the selected preset.
 */
final class PresetCarouselView extends LinearLayout {

    interface Listener {
        void onPresetCentered(AudioProfileStore.EqPreset preset);

        void onDeletePresetRequested(AudioProfileStore.EqPreset preset);

        void onAddPresetRequested();
    }

    private static final int ACCENT = 0xFFFF5500;
    private final float density;
    private final boolean dark;
    private Listener listener;

    private final TextView deleteBtn;
    private final TextView addBtn;
    private final SnapScrollView scrollView;
    private final LinearLayout trackRow;
    private final View leftSpacer;
    private final View rightSpacer;

    private final List<AudioProfileStore.EqPreset> items = new ArrayList<>();
    private final List<TextView> itemViews = new ArrayList<>();
    private int centeredIndex = -1;
    private boolean pendingInitialJump;
    private boolean suppressSnapCallback;
    private long lastHapticAt;

    PresetCarouselView(Context context, boolean dark, int cardBgColor) {
        super(context);
        this.dark = dark;
        this.density = context.getResources().getDisplayMetrics().density;

        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);

        deleteBtn = makeSideButton("\u2715", dark ? 0xFFFF6E6E : 0xFFD32F2F);
        deleteBtn.setContentDescription("Delete preset");
        deleteBtn.setOnClickListener(v -> {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            AudioProfileStore.EqPreset p = getCenteredPreset();
            if (p != null && listener != null) {
                listener.onDeletePresetRequested(p);
            }
        });
        addView(deleteBtn, new LayoutParams(dp(34), dp(34)));

        FrameLayout scrollContainer = new FrameLayout(context);

        scrollView = new SnapScrollView(context);
        scrollView.setHorizontalScrollBarEnabled(false);
        scrollView.setOverScrollMode(OVER_SCROLL_NEVER);

        trackRow = new LinearLayout(context);
        trackRow.setOrientation(HORIZONTAL);
        trackRow.setGravity(Gravity.CENTER_VERTICAL);

        leftSpacer = new View(context);
        rightSpacer = new View(context);
        trackRow.addView(leftSpacer, new LinearLayout.LayoutParams(dp(100), dp(36)));
        trackRow.addView(rightSpacer, new LinearLayout.LayoutParams(dp(100), dp(36)));

        scrollView.addView(trackRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        scrollContainer.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        int transparentBg = cardBgColor & 0x00FFFFFF;
        View leftFade = new View(context);
        leftFade.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{cardBgColor, transparentBg}
        ));
        scrollContainer.addView(leftFade, new FrameLayout.LayoutParams(
                dp(26), dp(40), Gravity.START));

        View rightFade = new View(context);
        rightFade.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{transparentBg, cardBgColor}
        ));
        scrollContainer.addView(rightFade, new FrameLayout.LayoutParams(
                dp(26), dp(40), Gravity.END));

        LayoutParams scrollLp = new LayoutParams(0, dp(40), 1f);
        scrollLp.leftMargin = dp(4);
        scrollLp.rightMargin = dp(4);
        addView(scrollContainer, scrollLp);

        addBtn = makeSideButton("+", dark ? 0xFFFFFFFF : 0xFF1A1A1A);
        addBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        addBtn.setContentDescription("Add preset");
        addBtn.setOnClickListener(v -> {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (listener != null) listener.onAddPresetRequested();
        });
        addView(addBtn, new LayoutParams(dp(34), dp(34)));
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setPresets(List<AudioProfileStore.EqPreset> list, String selectedId) {
        items.clear();
        if (list != null) items.addAll(list);
        itemViews.clear();
        trackRow.removeAllViews();

        trackRow.addView(leftSpacer);
        int targetIdx = -1;
        int flatIdx = -1;
        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            AudioProfileStore.EqPreset p = items.get(i);
            if ("flat".equals(p.id)) flatIdx = i;
            if (selectedId != null && !selectedId.isEmpty() && p.id.equals(selectedId)) {
                targetIdx = i;
            }

            TextView tv = new TextView(getContext());
            tv.setText(p.name);
            tv.setSingleLine(true);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setPadding(dp(14), dp(6), dp(14), dp(6));
            tv.setOnClickListener(v -> smoothCenterIndex(idx, true));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
            lp.leftMargin = dp(3);
            lp.rightMargin = dp(3);
            trackRow.addView(tv, lp);
            itemViews.add(tv);
        }
        trackRow.addView(rightSpacer);

        deleteBtn.setEnabled(!items.isEmpty());
        deleteBtn.setAlpha(items.isEmpty() ? 0.3f : 1f);

        if (items.isEmpty()) {
            centeredIndex = -1;
            pendingInitialJump = false;
            return;
        }

        if (targetIdx < 0) {
            targetIdx = flatIdx >= 0 ? flatIdx : 0;
        }
        centeredIndex = targetIdx;
        pendingInitialJump = true;

        final int idxToJump = targetIdx;
        post(() -> {
            updateSideSpacers();
            post(() -> {
                if (pendingInitialJump && scrollView.getWidth() > 0
                        && leftSpacer.getWidth() == scrollView.getWidth() / 2) {
                    pendingInitialJump = false;
                    jumpCenterIndex(idxToJump);
                }
            });
        });
    }

    AudioProfileStore.EqPreset getCenteredPreset() {
        if (centeredIndex < 0 || centeredIndex >= items.size()) return null;
        return items.get(centeredIndex);
    }

    private void updateSideSpacers() {
        int svW = scrollView.getWidth();
        if (svW <= 0) return;
        int half = svW / 2;
        ViewGroup.LayoutParams lpL = leftSpacer.getLayoutParams();
        ViewGroup.LayoutParams lpR = rightSpacer.getLayoutParams();
        if (lpL.width != half || lpR.width != half) {
            lpL.width = half;
            lpR.width = half;
            leftSpacer.setLayoutParams(lpL);
            rightSpacer.setLayoutParams(lpR);
        }
    }

    private void jumpCenterIndex(int idx) {
        if (idx < 0 || idx >= itemViews.size() || scrollView.getWidth() <= 0) return;
        centeredIndex = idx;
        int x = targetScrollXFor(idx);
        suppressSnapCallback = true;
        scrollView.scrollTo(x, 0);
        suppressSnapCallback = false;
        updateVisualEmphasis();
    }

    private void smoothCenterIndex(int idx, boolean notify) {
        if (idx < 0 || idx >= itemViews.size()) return;
        int prev = centeredIndex;
        centeredIndex = idx;
        int x = targetScrollXFor(idx);
        suppressSnapCallback = !notify;
        scrollView.smoothScrollTo(x, 0);
        updateVisualEmphasis();
        if (notify && prev != idx) {
            tick();
            if (listener != null) {
                listener.onPresetCentered(items.get(idx));
            }
        }
        if (!notify) {
            postDelayed(() -> suppressSnapCallback = false, 260L);
        }
    }

    private int targetScrollXFor(int idx) {
        View child = itemViews.get(idx);
        int childCenter = (child.getLeft() + child.getRight()) / 2;
        return Math.max(0, childCenter - scrollView.getWidth() / 2);
    }

    private void snapToNearest() {
        if (itemViews.isEmpty()) return;
        int viewCenter = scrollView.getScrollX() + scrollView.getWidth() / 2;
        int bestIdx = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < itemViews.size(); i++) {
            View v = itemViews.get(i);
            int c = (v.getLeft() + v.getRight()) / 2;
            int d = Math.abs(c - viewCenter);
            if (d < bestDist) {
                bestDist = d;
                bestIdx = i;
            }
        }
        int targetX = targetScrollXFor(bestIdx);
        if (Math.abs(scrollView.getScrollX() - targetX) > 2) {
            scrollView.smoothScrollTo(targetX, 0);
        }
        boolean changed = bestIdx != centeredIndex;
        centeredIndex = bestIdx;
        updateVisualEmphasis();
        if (changed && !suppressSnapCallback) {
            tick();
            if (listener != null) {
                listener.onPresetCentered(items.get(bestIdx));
            }
        }
    }

    private void updateVisualEmphasis() {
        int svW = scrollView.getWidth();
        int viewCenter = scrollView.getScrollX() + svW / 2;
        for (int i = 0; i < itemViews.size(); i++) {
            TextView tv = itemViews.get(i);
            int c = (tv.getLeft() + tv.getRight()) / 2;
            float distNorm = svW > 0
                    ? Math.min(1f, Math.abs(c - viewCenter) / (svW * 0.45f))
                    : (i == centeredIndex ? 0f : 1f);
            boolean selected = (i == centeredIndex);

            tv.setScaleX(1.06f - 0.14f * distNorm);
            tv.setScaleY(1.06f - 0.14f * distNorm);

            if (selected) {
                tv.setTextColor(ACCENT);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0x28FF5500);
                bg.setCornerRadius(dp(16));
                bg.setStroke(dp(1), 0x88FF5500);
                tv.setBackground(bg);
            } else {
                int baseAlpha = Math.round((1f - 0.55f * distNorm) * 200f);
                tv.setTextColor(dark
                        ? Color.argb(baseAlpha, 255, 255, 255)
                        : Color.argb(baseAlpha, 30, 30, 34));
                tv.setTypeface(Typeface.DEFAULT);
                tv.setBackground(null);
            }
        }
    }

    private TextView makeSideButton(String text, int color) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(dark ? 0xFF17171B : 0xFFECECF0);
        bg.setCornerRadius(dp(17));
        bg.setStroke(dp(1), dark ? 0xFF282830 : 0x16000000);
        tv.setBackground(bg);
        return tv;
    }

    private void tick() {
        long now = SystemClock.uptimeMillis();
        if (now - lastHapticAt < 28L) return;
        lastHapticAt = now;
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    private int dp(float v) {
        return (int) (v * density + 0.5f);
    }

    private final class SnapScrollView extends HorizontalScrollView {
        private int lastScrollCheckX;
        private boolean touching;
        private final Runnable scrollerTask = new Runnable() {
            @Override
            public void run() {
                int newX = getScrollX();
                if (Math.abs(lastScrollCheckX - newX) <= 1) {
                    snapToNearest();
                } else {
                    lastScrollCheckX = newX;
                    postDelayed(this, 75L);
                }
            }
        };

        SnapScrollView(Context context) {
            super(context);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w > 0) {
                post(PresetCarouselView.this::updateSideSpacers);
            }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            int w = r - l;
            if (w <= 0) return;
            if (leftSpacer.getWidth() != w / 2) {
                post(PresetCarouselView.this::updateSideSpacers);
                return;
            }
            if (pendingInitialJump && centeredIndex >= 0 && !touching) {
                pendingInitialJump = false;
                final int idx = centeredIndex;
                jumpCenterIndex(idx);
                post(() -> jumpCenterIndex(idx));
            }
        }

        @Override
        protected void onScrollChanged(int l, int t, int oldl, int oldt) {
            super.onScrollChanged(l, t, oldl, oldt);
            updateVisualEmphasis();
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                touching = true;
                pendingInitialJump = false;
                removeCallbacks(scrollerTask);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                touching = false;
                lastScrollCheckX = getScrollX();
                removeCallbacks(scrollerTask);
                postDelayed(scrollerTask, 80L);
            }
            return super.onTouchEvent(ev);
        }

        @Override
        public void fling(int velocityX) {
            super.fling(velocityX);
            if (!touching) {
                lastScrollCheckX = getScrollX();
                removeCallbacks(scrollerTask);
                postDelayed(scrollerTask, 90L);
            }
        }
    }
}