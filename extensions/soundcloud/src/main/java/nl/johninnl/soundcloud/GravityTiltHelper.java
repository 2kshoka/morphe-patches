package nl.johninnl.soundcloud;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

/**
 * Shared gravity/tilt sensor helper with spring-damper water physics and automatic idle unregister.
 * Uses TYPE_GRAVITY when available (falls back to low-passed TYPE_ACCELEROMETER).
 */
final class GravityTiltHelper {

    private static final float GRAVITY_NORM = 9.81f;
    private static final long IDLE_UNREGISTER_MS = 1500L;
    private static final long WATCHDOG_INTERVAL_MS = 1000L;
    private static final long ROTATION_CACHE_MS = 250L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static SensorManager sensorManager;
    private static Sensor activeSensor;
    private static boolean usingAccelerometer;
    private static boolean registered;
    private static long lastSampleMs;
    private static long lastRotationMs;
    private static int cachedRotation = Surface.ROTATION_0;

    // Raw target tilt in screen coords: x (-1=left .. +1=right), y (-1=bottom .. +1=top)
    private static volatile float targetX = 0f;
    private static volatile float targetY = -1f;
    private static float lpX = 0f;
    private static float lpY = 9.81f;

    // Spring-damper fluid state
    private static float posX = 0f;
    private static float velX = 0f;
    private static float posY = -1f;
    private static float velY = 0f;

    private static final SensorEventListener LISTENER = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event == null || event.values == null || event.values.length < 2) return;
            float rx = event.values[0];
            float ry = event.values[1];
            if (usingAccelerometer) {
                lpX += (rx - lpX) * 0.25f;
                lpY += (ry - lpY) * 0.25f;
                rx = lpX;
                ry = lpY;
            }
            float sx;
            float sy;
            switch (cachedRotation) {
                case Surface.ROTATION_90:
                    sx = -ry;
                    sy = rx;
                    break;
                case Surface.ROTATION_180:
                    sx = -rx;
                    sy = -ry;
                    break;
                case Surface.ROTATION_270:
                    sx = ry;
                    sy = -rx;
                    break;
                default:
                    sx = rx;
                    sy = ry;
                    break;
            }
            // Gain > 1 lets normal handheld angles (~45-65 deg) settle flush on bottom/top edge
            targetX = clamp(-sx / GRAVITY_NORM * 1.35f, -1f, 1f);
            targetY = clamp(-sy / GRAVITY_NORM * 1.45f, -1f, 1f);
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    private static final Runnable WATCHDOG = new Runnable() {
        @Override
        public void run() {
            if (!registered) return;
            if (SystemClock.uptimeMillis() - lastSampleMs > IDLE_UNREGISTER_MS) {
                unregister();
                return;
            }
            MAIN.postDelayed(this, WATCHDOG_INTERVAL_MS);
        }
    };

    private GravityTiltHelper() {
    }

    /**
     * Updates fluid tilt spring and fills outXY:
     *   outXY[0] = gX in [-1..+1] (horizontal water slosh: -1 left, +1 right)
     *   outXY[1] = gY in [0..1]   (vertical anchor: 0 bottom, 0.5 center, 1 top)
     */
    static void sample(Context ctx, boolean invert, float dtSec, float[] outXY) {
        long now = SystemClock.uptimeMillis();
        lastSampleMs = now;
        if (ctx != null && (now - lastRotationMs >= ROTATION_CACHE_MS)) {
            lastRotationMs = now;
            cachedRotation = readRotation(ctx);
        }
        ensureRegistered(ctx);

        float tx = invert ? -targetX : targetX;
        float ty = invert ? -targetY : targetY;
        float dt = Math.min(0.05f, Math.max(0.001f, dtSec));

        // Livelier spring on X for natural liquid slosh; calmer spring on Y for smooth vertical flip
        float kX = 20f;
        float cX = 2f * 0.62f * (float) Math.sqrt(kX);
        velX += (-kX * (posX - tx) - cX * velX) * dt;
        posX = clamp(posX + velX * dt, -1.15f, 1.15f);

        float kY = 28f;
        float cY = 2f * 0.78f * (float) Math.sqrt(kY);
        velY += (-kY * (posY - ty) - cY * velY) * dt;
        posY = clamp(posY + velY * dt, -1.0f, 1.0f);

        outXY[0] = clamp(posX, -1f, 1f);
        outXY[1] = clamp(posY * 0.5f + 0.5f, 0f, 1f);
    }

    static void unregister() {
        if (!registered) return;
        registered = false;
        MAIN.removeCallbacks(WATCHDOG);
        try {
            if (sensorManager != null) sensorManager.unregisterListener(LISTENER);
        } catch (Throwable ignored) {
        }
    }

    private static void ensureRegistered(Context ctx) {
        if (registered || ctx == null) return;
        try {
            Context app = ctx.getApplicationContext();
            if (app == null) app = ctx;
            if (sensorManager == null) {
                sensorManager = (SensorManager) app.getSystemService(Context.SENSOR_SERVICE);
            }
            if (sensorManager == null) return;
            if (activeSensor == null) {
                activeSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY);
                usingAccelerometer = false;
                if (activeSensor == null) {
                    activeSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                    usingAccelerometer = true;
                }
            }
            if (activeSensor == null) return;
            registered = sensorManager.registerListener(LISTENER, activeSensor, SensorManager.SENSOR_DELAY_GAME);
            if (registered) {
                MAIN.removeCallbacks(WATCHDOG);
                MAIN.postDelayed(WATCHDOG, WATCHDOG_INTERVAL_MS);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int readRotation(Context ctx) {
        try {
            Display d = ctx.getDisplay();
            if (d != null) return d.getRotation();
        } catch (Throwable ignored) {
        }
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                @SuppressWarnings("deprecation")
                Display d = wm.getDefaultDisplay();
                if (d != null) return d.getRotation();
            }
        } catch (Throwable ignored) {
        }
        return Surface.ROTATION_0;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}