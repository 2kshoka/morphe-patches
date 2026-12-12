package nl.johninnl.soundcloud;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.drawable.VectorDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Extracts and smoothly interpolates cover art colors using WidgetPaletteExtractor.
 */
@SuppressWarnings("unused")
public final class CoverPaletteTracker {

    private static final String TAG = "LiquidGlass";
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
    private static final LruCache<Integer, WidgetPaletteExtractor.PaletteColors> CACHE = new LruCache<>(16);

    private static volatile Context appContext;
    private static volatile Class<?> metaClass;
    private static volatile Field metaBundleField;
    private static volatile Field metaFwkField;

    private static volatile String currentMediaId = "";
    private static volatile int pendingSourceId;
    private static volatile int currentSourceId;
    private static volatile int lastLoggedPageId;

    private static WidgetPaletteExtractor.PaletteColors fromPalette = WidgetPaletteExtractor.defaultPalette();
    private static WidgetPaletteExtractor.PaletteColors targetPalette = WidgetPaletteExtractor.defaultPalette();
    private static WidgetPaletteExtractor.PaletteColors shownPalette = targetPalette;
    private static long changedAtMs;
    private static long lastViewScanMs;

    private CoverPaletteTracker() {
    }

    /** Hooked on android.media.session.MediaSession.setMetadata(MediaMetadata). */
    public static void onSetMediaMetadata(MediaSession session, MediaMetadata metadata) {
        if (session != null) {
            session.setMetadata(metadata);
        }
        if (metadata != null) {
            handleFrameworkMetadata(metadata);
        }
    }

    /** Hooked on android.app.Notification.Builder.setLargeIcon(Bitmap). */
    public static Notification.Builder onSetLargeIcon(Notification.Builder builder, Bitmap icon) {
        acceptNotificationBitmap(icon, "notifBmp");
        return builder.setLargeIcon(icon);
    }

    /** Hooked on android.app.Notification.Builder.setLargeIcon(Icon). */
    public static Notification.Builder onSetLargeIconIcon(Notification.Builder builder, Icon icon) {
        if (icon != null) {
            try {
                int t = icon.getType();
                if (t == Icon.TYPE_BITMAP || t == Icon.TYPE_ADAPTIVE_BITMAP) {
                    Context ctx = appContext;
                    if (ctx != null) {
                        Drawable d = icon.loadDrawable(ctx);
                        Bitmap bmp = extractBitmapFromDrawable(d);
                        acceptNotificationBitmap(bmp, "notifIcon");
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return builder.setLargeIcon(icon);
    }

    private static void acceptNotificationBitmap(Bitmap icon, String tag) {
        if (icon == null || icon.isRecycled() || icon.getWidth() < 48 || icon.getHeight() < 48) return;
        int w = icon.getWidth();
        int h = icon.getHeight();
        if (Math.max(w, h) <= Math.min(w, h) * 2) {
            final int id = System.identityHashCode(icon);
            MAIN.post(() -> submitBitmap(icon, id, tag));
        }
    }

    /** Hooked on MediaMetadataCompat handlers. */
    public static void onMediaMetadata(Object metadataObj) {
        if (metadataObj == null) return;
        if (metadataObj instanceof MediaMetadata) {
            handleFrameworkMetadata((MediaMetadata) metadataObj);
            return;
        }
        try {
            ensureMetadataFields(metadataObj.getClass());

            String id = null;
            Bitmap art = null;

            if (metaFwkField != null) {
                Object fwk = metaFwkField.get(metadataObj);
                if (fwk instanceof MediaMetadata) {
                    MediaMetadata mm = (MediaMetadata) fwk;
                    id = mm.getString(KEY_MEDIA_ID);
                    if (id == null) id = mm.getString(KEY_TITLE);
                    art = readBitmapFromFramework(mm);
                }
            }

            if ((art == null || id == null) && metaBundleField != null) {
                Object bObj = metaBundleField.get(metadataObj);
                if (bObj instanceof Bundle) {
                    Bundle b = (Bundle) bObj;
                    if (id == null) {
                        id = b.getString(KEY_MEDIA_ID);
                        if (id == null) id = b.getString(KEY_TITLE);
                    }
                    if (art == null) {
                        art = readBitmapFromBundle(b);
                    }
                }
            }

            final String trackId = id != null ? id : "";
            final Bitmap finalArt = art;
            MAIN.post(() -> {
                if (!trackId.isEmpty() && !trackId.equals(currentMediaId)) {
                    currentMediaId = trackId;
                    currentSourceId = 0;
                    pendingSourceId = 0;
                }
                if (finalArt != null) {
                    submitBitmap(finalArt, System.identityHashCode(finalArt), "compat");
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "onMediaMetadata failed", t);
        }
    }

    private static void handleFrameworkMetadata(MediaMetadata mm) {
        try {
            String id = mm.getString(KEY_MEDIA_ID);
            if (id == null) id = mm.getString(KEY_TITLE);
            final String trackId = id != null ? id : "";
            final Bitmap art = readBitmapFromFramework(mm);
            MAIN.post(() -> {
                if (!trackId.isEmpty() && !trackId.equals(currentMediaId)) {
                    currentMediaId = trackId;
                    currentSourceId = 0;
                    pendingSourceId = 0;
                }
                if (art != null) {
                    submitBitmap(art, System.identityHashCode(art), "session");
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static Bitmap readBitmapFromFramework(MediaMetadata mm) {
        Bitmap art = mm.getBitmap(KEY_ALBUM_ART);
        if (art == null) art = mm.getBitmap(KEY_ART);
        if (art == null) art = mm.getBitmap(KEY_DISPLAY_ICON);
        return art;
    }

    private static void ensureMetadataFields(Class<?> cls) {
        if (metaClass == cls) return;
        Field bundleF = null;
        Field fwkF = null;
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                Class<?> ft = f.getType();
                if (bundleF == null && ft == Bundle.class) {
                    f.setAccessible(true);
                    bundleF = f;
                } else if (fwkF == null && (ft == MediaMetadata.class || ft == Object.class)) {
                    f.setAccessible(true);
                    fwkF = f;
                }
            }
        }
        metaBundleField = bundleF;
        metaFwkField = fwkF;
        metaClass = cls;
    }

    @SuppressWarnings("deprecation")
    private static Bitmap readBitmapFromBundle(Bundle b) {
        Object o = b.get(KEY_ALBUM_ART);
        if (o instanceof Bitmap) return (Bitmap) o;
        o = b.get(KEY_ART);
        if (o instanceof Bitmap) return (Bitmap) o;
        o = b.get(KEY_DISPLAY_ICON);
        if (o instanceof Bitmap) return (Bitmap) o;
        for (String key : b.keySet()) {
            Object val = b.get(key);
            if (val instanceof Bitmap) {
                Bitmap bmp = (Bitmap) val;
                if (!bmp.isRecycled() && bmp.getWidth() >= 32 && bmp.getHeight() >= 32) {
                    return bmp;
                }
            }
        }
        return null;
    }

    public static WidgetPaletteExtractor.PaletteColors resolveForPage(View page) {
        if (page != null && appContext == null) {
            Context ctx = page.getContext();
            if (ctx != null) appContext = ctx.getApplicationContext();
        }
        long now = SystemClock.uptimeMillis();
        if (page != null && now - lastViewScanMs >= 250L) {
            lastViewScanMs = now;
            boolean found = scanCoverInTree(page, 8);
            int pageId = System.identityHashCode(page);
            if (!found && lastLoggedPageId != pageId) {
                lastLoggedPageId = pageId;
                logTreeOnce(page);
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

    private static boolean scanCoverInTree(View v, int depth) {
        if (v == null || v.getVisibility() != View.VISIBLE || depth < 0) return false;
        if (v instanceof ImageView && !(v instanceof ImageButton)) {
            ImageView iv = (ImageView) v;
            if (!isControlView(iv) && iv.getWidth() >= 32 && iv.getHeight() >= 32) {
                int w = iv.getWidth();
                int h = iv.getHeight();
                if (Math.max(w, h) <= Math.min(w, h) * 2 && tryExtractFromImageView(iv)) {
                    return true;
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (scanCoverInTree(vg.getChildAt(i), depth - 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean tryExtractFromImageView(ImageView iv) {
        Drawable d = iv.getDrawable();
        if (d == null) return false;

        Bitmap direct = extractBitmapFromDrawable(d);
        if (direct != null && !direct.isRecycled() && direct.getWidth() >= 32 && direct.getHeight() >= 32) {
            submitBitmap(direct, System.identityHashCode(direct), "viewBmp");
            return true;
        }

        if (isRasterDrawable(d)) {
            int drawableId = System.identityHashCode(d);
            if (drawableId == currentSourceId || drawableId == pendingSourceId) return true;
            WidgetPaletteExtractor.PaletteColors cached = CACHE.get(drawableId);
            if (cached != null) {
                currentSourceId = drawableId;
                applyPalette(cached, "viewCache");
                return true;
            }
            Bitmap snap = renderDrawableSample(d);
            if (snap != null) {
                submitOwnedBitmap(snap, drawableId, "viewSnap");
                return true;
            }
        }
        return false;
    }

    private static void submitBitmap(Bitmap bitmap, int sourceId, String sourceTag) {
        if (bitmap == null || bitmap.isRecycled() || bitmap.getWidth() < 32 || bitmap.getHeight() < 32) {
            return;
        }
        if (sourceId == currentSourceId || sourceId == pendingSourceId) return;

        WidgetPaletteExtractor.PaletteColors cached = CACHE.get(sourceId);
        if (cached != null) {
            currentSourceId = sourceId;
            applyPalette(cached, sourceTag + "-cache");
            return;
        }

        final Bitmap owned;
        try {
            if (bitmap.getConfig() == Bitmap.Config.HARDWARE) {
                owned = bitmap.copy(Bitmap.Config.ARGB_8888, false);
            } else {
                owned = Bitmap.createScaledBitmap(bitmap, 28, 28, true);
            }
        } catch (Throwable t) {
            return;
        }
        if (owned == null) return;
        submitOwnedBitmap(owned, sourceId, sourceTag);
    }

    private static void submitOwnedBitmap(Bitmap ownedBitmap, int sourceId, String sourceTag) {
        pendingSourceId = sourceId;
        WORKER.execute(() -> {
            WidgetPaletteExtractor.PaletteColors extracted = null;
            try {
                extracted = WidgetPaletteExtractor.extract(ownedBitmap);
            } catch (Throwable ignored) {
            } finally {
                if (!ownedBitmap.isRecycled()) {
                    ownedBitmap.recycle();
                }
            }
            final WidgetPaletteExtractor.PaletteColors result = extracted;
            MAIN.post(() -> {
                if (pendingSourceId == sourceId) pendingSourceId = 0;
                if (result != null) {
                    CACHE.put(sourceId, result);
                    currentSourceId = sourceId;
                    applyPalette(result, sourceTag);
                    LiquidGlassTabBar.wakeMiniPlayerVisualizer();
                }
            });
        });
    }

    private static void applyPalette(WidgetPaletteExtractor.PaletteColors next, String sourceTag) {
        if (next == null || next.equals(targetPalette)) return;
        fromPalette = shownPalette != null ? shownPalette : targetPalette;
        targetPalette = next;
        changedAtMs = SystemClock.uptimeMillis();
        Log.i(TAG, "cover palette (" + sourceTag + "): primary=#"
                + Integer.toHexString(next.primaryAccent)
                + " secondary=#" + Integer.toHexString(next.secondaryAccent));
    }

    private static boolean isControlView(View v) {
        String cls = v.getClass().getName();
        if (cls.endsWith("PlayPauseButton")) return true;
        int id = v.getId();
        if (id != View.NO_ID && id != 0) {
            try {
                String name = v.getResources().getResourceEntryName(id).toLowerCase(Locale.ROOT);
                // Never exclude views explicitly named as artwork / cover / thumbnail
                if (name.contains("art") || name.contains("cover") || name.contains("thumb") || name.contains("album")) {
                    return false;
                }
                if (name.contains("play_pause") || name.contains("playpause")
                        || name.contains("btn_play") || name.contains("button_play")
                        || name.contains("toggle_play") || name.contains("pause")
                        || name.contains("prev") || name.contains("next")
                        || name.contains("like") || name.contains("follow")
                        || name.contains("close") || name.contains("cast")) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static Bitmap extractBitmapFromDrawable(Drawable d) {
        if (d == null) return null;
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
        if (d instanceof DrawableWrapper) {
            return extractBitmapFromDrawable(((DrawableWrapper) d).getDrawable());
        }
        try {
            Method m = d.getClass().getMethod("getBitmap");
            Object res = m.invoke(d);
            if (res instanceof Bitmap) return (Bitmap) res;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isRasterDrawable(Drawable d) {
        if (d instanceof VectorDrawable || d instanceof ColorDrawable
                || d instanceof GradientDrawable || d instanceof StateListDrawable) {
            return false;
        }
        int iw = d.getIntrinsicWidth();
        int ih = d.getIntrinsicHeight();
        return (iw == -1 && ih == -1) || (iw >= 32 && ih >= 32);
    }

    private static Bitmap renderDrawableSample(Drawable d) {
        Rect oldBounds = d.copyBounds();
        try {
            Bitmap out = Bitmap.createBitmap(28, 28, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            d.setBounds(0, 0, 28, 28);
            d.draw(c);
            return out;
        } catch (Throwable ignored) {
            return null;
        } finally {
            d.setBounds(oldBounds);
        }
    }

    private static void logTreeOnce(View root) {
        StringBuilder sb = new StringBuilder("miniPage tree: ");
        dumpView(root, 0, sb);
        Log.i(TAG, sb.toString());
    }

    private static void dumpView(View v, int depth, StringBuilder sb) {
        if (v == null || depth > 5) return;
        sb.append('\n');
        for (int i = 0; i < depth; i++) sb.append("  ");
        sb.append(v.getClass().getSimpleName())
                .append('[').append(v.getWidth()).append('x').append(v.getHeight()).append(']');
        if (v.getId() != View.NO_ID && v.getId() != 0) {
            try {
                sb.append('#').append(v.getResources().getResourceEntryName(v.getId()));
            } catch (Throwable ignored) {
            }
        }
        if (v instanceof ImageView) {
            Drawable d = ((ImageView) v).getDrawable();
            sb.append(" drawable=").append(d != null ? d.getClass().getSimpleName() : "null");
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                dumpView(vg.getChildAt(i), depth + 1, sb);
            }
        }
    }
}