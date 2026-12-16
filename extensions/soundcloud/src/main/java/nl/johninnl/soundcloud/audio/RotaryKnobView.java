package nl.johninnl.soundcloud.audio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.Locale;

/**
 * Tactile 270-degree rotary knob for Compressor parameters (Threshold, Ratio, Makeup Gain)
 * with double-tap reset and rate-limited haptic detents.
 */
final class RotaryKnobView extends View {

    interface Listener {
        void onValueChanged(float value);
    }

    private static final int ACCENT = 0xFFFF5500;
    private final float density;
    private final int touchSlop;
    private final boolean dark;

    private final String label;
    private final String unit;
    private final float min;
    private final float max;
    private final float step;
    private final float defaultValue;
    private float value;
    private Listener listener;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pointerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lblPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    private float cx, cy, knobRadius;
    private boolean dragging;
    private boolean moved;
    private float downX, downY;
    private float startValue;
    private long lastTapUpAt;
    private long lastHapticAt;

    RotaryKnobView(
            Context context,
            boolean dark,
            String label,
            String unit,
            float min,
            float max,
            float step,
            float defaultValue
    ) {
        super(context);
        this.dark = dark;
        this.density = context.getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        this.label = label;
        this.unit = unit;
        this.min = min;
        this.max = max;
        this.step = step;
        this.defaultValue = defaultValue;
        this.value = defaultValue;

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setColor(dark ? 0x30FFFFFF : 0x22000000);

        activePaint.setStyle(Paint.Style.STROKE);
        activePaint.setStrokeCap(Paint.Cap.ROUND);
        activePaint.setColor(ACCENT);

        bodyPaint.setStyle(Paint.Style.FILL);
        bodyPaint.setColor(dark ? 0xFF2B2B2E : 0xFFEAEAEF);

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setColor(dark ? 0x28FFFFFF : 0x20000000);

        pointerPaint.setStyle(Paint.Style.STROKE);
        pointerPaint.setStrokeCap(Paint.Cap.ROUND);
        pointerPaint.setColor(ACCENT);

        valPaint.setTextAlign(Paint.Align.CENTER);
        valPaint.setTypeface(Typeface.DEFAULT_BOLD);
        valPaint.setColor(dark ? 0xFFFFFFFF : 0xFF1A1A1A);
        valPaint.setTextSize(11.5f * density);

        lblPaint.setTextAlign(Paint.Align.CENTER);
        lblPaint.setColor(dark ? 0xAAFFFFFF : 0x99000000);
        lblPaint.setTextSize(10.5f * density);

        setHapticFeedbackEnabled(true);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setValue(float val) {
        float snapped = snap(clamp(val));
        if (Math.abs(snapped - value) > 1e-5f) {
            value = snapped;
            invalidate();
        }
    }

    float getValue() {
        return value;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desiredW = (int) (88 * density);
        int desiredH = (int) (96 * density);
        setMeasuredDimension(
                resolveSize(desiredW, widthMeasureSpec),
                resolveSize(desiredH, heightMeasureSpec)
        );
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        cx = w * 0.5f;
        float topArea = h - 32f * density;
        cy = Math.max(24f * density, topArea * 0.5f + 2f * density);
        knobRadius = Math.max(14f * density, Math.min(w * 0.34f, topArea * 0.42f));
        float arcR = knobRadius + 4.5f * density;
        arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR);

        trackPaint.setStrokeWidth(3.2f * density);
        activePaint.setStrokeWidth(3.2f * density);
        ringPaint.setStrokeWidth(1.0f * density);
        pointerPaint.setStrokeWidth(2.4f * density);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float alphaMul = isEnabled() ? 1.0f : 0.40f;
        trackPaint.setAlpha((int) ((dark ? 0x30 : 0x22) * alphaMul));
        activePaint.setAlpha((int) (255 * alphaMul));
        bodyPaint.setAlpha((int) (255 * alphaMul));
        pointerPaint.setAlpha((int) (255 * alphaMul));
        valPaint.setAlpha((int) (255 * alphaMul));
        lblPaint.setAlpha((int) ((dark ? 0xAA : 0x99) * alphaMul));

        canvas.drawArc(arcRect, 135f, 270f, false, trackPaint);

        float frac = (value - min) / Math.max(1e-5f, max - min);
        float sweep = 270f * frac;
        if (sweep > 0.5f) {
            canvas.drawArc(arcRect, 135f, sweep, false, activePaint);
        }

        float r = dragging ? knobRadius * 1.05f : knobRadius;
        canvas.drawCircle(cx, cy, r, bodyPaint);
        canvas.drawCircle(cx, cy, r, ringPaint);

        double rad = Math.toRadians(135.0 + sweep);
        float px1 = cx + (r * 0.32f) * (float) Math.cos(rad);
        float py1 = cy + (r * 0.32f) * (float) Math.sin(rad);
        float px2 = cx + (r * 0.80f) * (float) Math.cos(rad);
        float py2 = cy + (r * 0.80f) * (float) Math.sin(rad);
        canvas.drawLine(px1, py1, px2, py2, pointerPaint);

        String valStr = formatValue(value);
        float baseY = cy + knobRadius + 16f * density;
        canvas.drawText(valStr, cx, baseY, valPaint);
        canvas.drawText(label, cx, baseY + 13f * density, lblPaint);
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
                downY = event.getY();
                startValue = value;
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                if (!dragging) return false;
                float dy = downY - event.getY();
                float dx = event.getX() - downX;
                if (!moved && Math.hypot(dx, dy) > touchSlop) {
                    moved = true;
                }
                if (moved) {
                    float travelPx = 115f * density;
                    float deltaNorm = (dy + dx * 0.35f) / travelPx;
                    float next = snap(clamp(startValue + deltaNorm * (max - min)));
                    if (Math.abs(next - value) > 1e-4f) {
                        value = next;
                        tick();
                        if (listener != null) listener.onValueChanged(value);
                        invalidate();
                    }
                }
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

    private String formatValue(float v) {
        if (":1".equals(unit)) {
            return String.format(Locale.ROOT, "%.1f:1", v);
        }
        if (Math.abs(v) < 0.05f) return "0.0 " + unit;
        return String.format(Locale.ROOT, (v > 0 && min < 0) ? "+%.1f %s" : "%.1f %s", v, unit);
    }
}