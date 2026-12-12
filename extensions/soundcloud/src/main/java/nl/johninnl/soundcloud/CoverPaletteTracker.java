package nl.johninnl.soundcloud;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Extracts and smoothly interpolates cover art colors using WidgetPaletteExtractor.
 * Reads MediaMetadataCompat via reflection (no support-v4 compile dependency)
 * and falls back to the mini-player capsule's cover ImageView.
 */
@SuppressWarnings("unused")
public final class CoverPaletteTracker {

    private static final String KEY_MEDIA_ID = "android.media.metadata.MEDIA_ID";
    private static final String KEY_TITLE = "android.media.metadata.TITLE";
    private static final String KEY_ALBUM_ART = "android.media.metadata.ALBUM_ART";
    private static final String KEY_ART = "android.media.metadata.ART";
    private static final String KEY_DISPLAY_ICON = "android.media.metadata.DISPLAY_ICON";

    private static final long FADE_MS = 500L;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VisualizerCoverPalette");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<Integer, WidgetPaletteExtractor.PaletteColors> CACHE = new LruCache<>(8);

    private static volatile Class<?> metaClass;
    private static volatile Method metaGetString;
    private static volatile Method metaGetBitmap;

    private static volatile String currentMediaId = "";
    private static volatile int pendingBitmapId;
    private static volatile int currentBitmapId;

    private static WidgetPaletteExtractor.PaletteColors fromPalette = WidgetPaletteExtractor.defaultPalette();
    private static WidgetPaletteExtractor.PaletteColors targetPalette = WidgetPaletteExtractor.defaultPalette();
    private static WidgetPaletteExtractor.PaletteColors shownPalette = targetPalette;
    private static long changedAtMs;
    private static long lastViewScanMs;

    private CoverPaletteTracker() {
    }

    /** Hooked from MediaService (any method taking MediaMetadataCompat). */
    public static void onMediaMetadata(Object metadataObj) {
        if (metadataObj == null) return;
        try {
            Class<?> cls = metadataObj.getClass();
            if (metaClass != cls) {
                metaGetString = cls.getMethod("getString", String.class);
                metaGetBitmap = cls.getMethod("getBitmap", String.class);
                metaClass = cls;
            }
            Method getStr = metaGetString;
            Method getBmp = metaGetBitmap;
            if (getStr == null || getBmp == null) return;

            String id = (String) getStr.invoke(metadataObj, KEY_MEDIA_ID);
            if (id == null) id = (String) getStr.invoke(metadataObj, KEY_TITLE);
            final String trackId = id != null ? id : "";

            Bitmap art = (Bitmap) getBmp.invoke(metadataObj, KEY_ALBUM_ART);
            if (art == null) art = (Bitmap) getBmp.invoke(metadataObj, KEY_ART);
            if (art == null) art = (Bitmap) getBmp.invoke(metadataObj, KEY_DISPLAY_ICON);

            final Bitmap finalArt = art;
            MAIN.post(() -> {
                if (!trackId.equals(currentMediaId)) {
                    currentMediaId = trackId;
                    currentBitmapId = 0;
                    pendingBitmapId = 0;
                }
                if (finalArt != null) {
                    submitBitmap(finalArt);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    public static WidgetPaletteExtractor.PaletteColors resolveForPage(View page) {
        long now = SystemClock.uptimeMillis();
        if (page != null && now - lastViewScanMs >= 250L) {
            lastViewScanMs = now;
            Bitmap found = findCoverBitmap(page, 4);
            if (found != null) {
                submitBitmap(found);
            }
        }

        long elapsed = now - changedAtMs;
        if (changedAtMs > 0L && elapsed < FADE_MS) {
            float t = Math.max(0f, Math.min(1f, (float) elapsed / FADE_MS));
            shownPalette = WidgetPaletteExtractor.lerpPalette(fromPalette, targetPalette, t);
        } else {
            shownPalette = targetPalette;
        }
        return shownPalette;
    }

    public static boolean isFading() {
        return changedAtMs > 0L && (SystemClock.uptimeMillis() - changedAtMs) < FADE_MS;
    }

    private static void submitBitmap(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled() || bitmap.getWidth() < 32 || bitmap.getHeight() < 32) {
            return;
        }
        final int bmpId = System.identityHashCode(bitmap);
        if (bmpId == currentBitmapId || bmpId == pendingBitmapId) return;

        WidgetPaletteExtractor.PaletteColors cached = CACHE.get(bmpId);
        if (cached != null) {
            currentBitmapId = bmpId;
            applyPalette(cached);
            return;
        }

        pendingBitmapId = bmpId;
        final Bitmap safeCopy;
        try {
            Bitmap.Config cfg = bitmap.getConfig();
            safeCopy = (cfg == Bitmap.Config.HARDWARE || !bitmap.isMutable())
                    ? bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    : bitmap;
        } catch (Throwable t) {
            pendingBitmapId = 0;
            return;
        }
        if (safeCopy == null) {
            pendingBitmapId = 0;
            return;
        }
        final boolean shouldRecycle = safeCopy != bitmap;

        WORKER.execute(() -> {
            WidgetPaletteExtractor.PaletteColors extracted = null;
            try {
                extracted = WidgetPaletteExtractor.extract(safeCopy);
            } catch (Throwable ignored) {
            } finally {
                if (shouldRecycle && !safeCopy.isRecycled()) {
                    safeCopy.recycle();
                }
            }
            final WidgetPaletteExtractor.PaletteColors result = extracted;
            MAIN.post(() -> {
                if (pendingBitmapId == bmpId) pendingBitmapId = 0;
                if (result != null) {
                    CACHE.put(bmpId, result);
                    currentBitmapId = bmpId;
                    applyPalette(result);
                    LiquidGlassTabBar.wakeMiniPlayerVisualizer();
                }
            });
        });
    }

    private static void applyPalette(WidgetPaletteExtractor.PaletteColors next) {
        if (next == null || next.equals(targetPalette)) return;
        fromPalette = shownPalette != null ? shownPalette : targetPalette;
        targetPalette = next;
        changedAtMs = SystemClock.uptimeMillis();
    }

    private static Bitmap findCoverBitmap(View v, int depth) {
        if (v == null || v.getVisibility() != View.VISIBLE || depth < 0) return null;
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            if (iv.getWidth() >= 32 && iv.getHeight() >= 32) {
                Bitmap bmp = extractBitmapFromDrawable(iv.getDrawable());
                if (bmp != null && bmp.getWidth() >= 32 && bmp.getHeight() >= 32) {
                    return bmp;
                }
            }
        } else if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                Bitmap found = findCoverBitmap(vg.getChildAt(i), depth - 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Bitmap extractBitmapFromDrawable(Drawable d) {
        if (d instanceof BitmapDrawable) {
            return ((BitmapDrawable) d).getBitmap();
        }
        if (d instanceof LayerDrawable) {
            LayerDrawable ld = (LayerDrawable) d;
            for (int i = ld.getNumberOfLayers() - 1; i >= 0; i--) {
                Bitmap b = extractBitmapFromDrawable(ld.getDrawable(i));
                if (b != null) return b;
            }
        }
        return null;
    }
}