package nl.johninnl.soundcloud.audio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * Custom horizontal slider with unipolar or center-zero bipolar fill,
 * double-tap reset to default, and rate-limited haptic feedback.
 */
final class SleekSliderView extends View {

    interface ValueFormatter {
        String format(float value);
    }

    interface Listener {
        void onValueChanged(float value);
    }

    private static final int ACCENT = 0xFFFF5500;
    private final float density;
    private final int touchSlop;
    private final boolean dark;

    private final String title;
    private final float min;
    private final float max;
    private final float step;
    private final float defaultValue;
    private final boolean bipolar;
    private final ValueFormatter formatter;

    private float value;
    private Listener listener;

    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float barLeft, barRight, barY, thumbR;
    private boolean dragging;
    private boolean moved;
    private float downX;
    private long lastTapUpAt;
    private long lastHapticAt;
    private float lastTickVal;

    SleekSliderView(
            Context context,
            boolean dark,
            String title,
            float min,
            float max,
            float step,
            float defaultValue,
            boolean bipolar,
            ValueFormatter formatter
    ) {
        super(context);
        this.dark = dark;
        this.density = context.getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        this.title = title;
        this.min = min;
        this.max = max;
        this.step = step;
        this.defaultValue = defaultValue;
        this.bipolar = bipolar;
        this.formatter = formatter;
        this.value = defaultValue;

        titlePaint.setTextSize(12.5f * density);
        titlePaint.setColor(dark ? 0xDDFFFFFF : 0xDD1A1A1A);
        titlePaint.setTypeface(Typeface.DEFAULT_BOLD);

        valPaint.setTextSize(12f * density);
        valPaint.setColor(ACCENT);
        valPaint.setTypeface(Typeface.DEFAULT_BOLD);
        valPaint.setTextAlign(Paint.Align.RIGHT);

        trackPaint.setStrokeWidth(3.5f * density);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setColor(dark ? 0x2FFFFFFF : 0x22000000);

        activePaint.setStrokeWidth(3.8f * density);
        activePaint.setStrokeCap(Paint.Cap.ROUND);
        activePaint.setColor(ACCENT);

        thumbPaint.setStyle(Paint.Style.FILL);
        thumbPaint.setColor(ACCENT);

        thumbCorePaint.setStyle(Paint.Style.FILL);
        thumbCorePaint.setColor(0xFFFFFFFF);

        setHapticFeedbackEnabled(true);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setValue(float v) {
        float next = snap(clamp(v));
        if (Math.abs(next - value) > 1e-5f) {
            value = next;
            invalidate();
        }
    }

    float getValue() {
        return value;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = (int) (46f * density);
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        thumbR = 7.5f * density;
        barLeft = 8f * density;
        barRight = Math.max(barLeft + 10f, w - 8f * density);
        barY = h - 12f * density;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float alpha = isEnabled() ? 1.0f : 0.42f;
        titlePaint.setAlpha((int) (0xDD * alpha));
        valPaint.setAlpha((int) (255 * alpha));
        trackPaint.setAlpha((int) ((dark ? 0x2F : 0x22) * alpha));
        activePaint.setAlpha((int) (255 * alpha));
        thumbPaint.setAlpha((int) (255 * alpha));

        canvas.drawText(title, 2f * density, 16f * density, titlePaint);
        String readout = formatter != null ? formatter.format(value) : String.valueOf(value);
        canvas.drawText(readout, getWidth() - 2f * density, 16f * density, valPaint);

        canvas.drawLine(barLeft, barY, barRight, barY, trackPaint);
        float thumbX = valToX(value);
        float originX = bipolar ? valToX(0f) : barLeft;
        if (Math.abs(thumbX - originX) > 1f) {
            canvas.drawLine(originX, barY, thumbX, barY, activePaint);
        }

        float r = dragging ? thumbR * 1.2f : thumbR;
        canvas.drawCircle(thumbX, barY, r, thumbPaint);
        canvas.drawCircle(thumbX, barY, r * 0.42f, thumbCorePaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                dragging = true;
                moved = false;
                downX = event.getX();
                lastTickVal = value;
                applyX(downX);
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                if (!dragging) return false;
                if (!moved && Math.abs(event.getX() - downX) > touchSlop) {
                    moved = true;
                }
                applyX(event.getX());
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                boolean wasMoved = moved;
                dragging = false;
                moved = false;
                if (!wasMoved && event.getActionMasked() == MotionEvent.ACTION_UP) {
                    long now = SystemClock.uptimeMillis();
                    if (now - lastTapUpAt < 280L) {
                        lastTapUpAt = 0L;
                        if (Math.abs(value - defaultValue) > 1e-4f) {
                            value = defaultValue;
                            tick();
                            if (listener != null) listener.onValueChanged(value);
                        }
                    } else {
                        lastTapUpAt = now;
                    }
                }
                invalidate();
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    private void applyX(float x) {
        float norm = Math.max(0f, Math.min(1f, (x - barLeft) / Math.max(1f, barRight - barLeft)));
        float next = snap(clamp(min + norm * (max - min)));
        if (bipolar && Math.abs(next) <= step * 0.51f) {
            next = 0f;
        }
        if (Math.abs(next - value) > 1e-4f) {
            value = next;
            if (Math.abs(next - lastTickVal) >= Math.max(step, (max - min) / 36f) || next == defaultValue) {
                lastTickVal = next;
                tick();
            }
            if (listener != null) listener.onValueChanged(value);
            invalidate();
        }
    }

    private float valToX(float v) {
        float norm = (clamp(v) - min) / Math.max(1e-5f, max - min);
        return barLeft + norm * (barRight - barLeft);
    }

    private float clamp(float v) {
        return Math.max(min, Math.min(max, v));
    }

    private float snap(float v) {
        if (step <= 0f) return v;
        return clamp(Math.round(v / step) * step);
    }

    private void tick() {
        long now = SystemClock.uptimeMillis();
        if (now - lastHapticAt < 28L) return;
        lastHapticAt = now;
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }
}