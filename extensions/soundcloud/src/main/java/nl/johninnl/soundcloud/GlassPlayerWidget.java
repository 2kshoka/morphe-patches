package nl.johninnl.soundcloud;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.widget.RemoteViews;

/**
 * Runtime decorator for SoundCloud's existing player AppWidget (RemoteViews).
 *
 * Preserves all native PendingIntents, playback controls, and metadata bindings while
 * rendering an adaptive dark-glassmorphism aesthetic with cached rounded artwork,
 * contrast-safe colors, and lightweight palette crossfade transitions on track change.
 */
public final class GlassPlayerWidget {

    private static final String TAG = "GlassWidget";
    private static final String PROVIDER_CLASS =
            "com.soundcloud.android.playback.widget.service.PlayerAppWidgetProvider";
    private static final Object TRANSITION_TOKEN = new Object();

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private static final LruCache<String, ArtCacheEntry> ART_CACHE = new LruCache<>(8);
    private static final LruCache<String, Bitmap> BG_CACHE = new LruCache<>(4);

    private static final class ArtCacheEntry {
        final int sourceId;
        final WidgetPaletteExtractor.PaletteColors palette;
        final Bitmap roundedArt;

        ArtCacheEntry(int sourceId, WidgetPaletteExtractor.PaletteColors palette, Bitmap roundedArt) {
            this.sourceId = sourceId;
            this.palette = palette;
            this.roundedArt = roundedArt;
        }
    }

    // Per-update transient fields passed from PlayerWidgetPresenter.b(RemoteViews) on main thread.
    private static Bitmap pendingArtwork;
    private static boolean pendingPlaying;
    private static String pendingTrackKey = "";
    private static boolean pendingIsTrack;
    private static boolean pendingIsLiked;
    private static boolean pendingEmpty;

    private static WidgetPaletteExtractor.PaletteColors lastPalette;

    // Cached resource IDs (resolved dynamically by name to survive APK updates).
    private static volatile int idBg;
    private static volatile int idEmptyBg;
    private static volatile int idBtnAura;
    private static volatile int idIcon;
    private static volatile int idLogo;
    private static volatile int idUserTxt;
    private static volatile int idSeparatorTxt;
    private static volatile int idTitleTxt;
    private static volatile int idTextPrompt;
    private static volatile int idPrev;
    private static volatile int idToggle;
    private static volatile int idNext;
    private static volatile int idLike;

    private static volatile int drPrev;
    private static volatile int drNext;
    private static volatile int drPlay;
    private static volatile int drPause;
    private static volatile int drHeart;
    private static volatile int drHeartActive;

    private GlassPlayerWidget() {
    }

    public static void prepareMedia(Bitmap artwork, Boolean isPlaying) {
        pendingArtwork = artwork;
        pendingPlaying = isPlaying != null && isPlaying;
    }

    public static void prepareTrack(String trackKey, int flags) {
        pendingTrackKey = trackKey != null ? trackKey : "";
        pendingIsTrack = (flags & 1) != 0;
        pendingIsLiked = (flags & 2) != 0;
        pendingEmpty = (flags & 4) != 0;
    }

    public static void decorate(Context context, AppWidgetManager manager, RemoteViews rv) {
        if (context == null || rv == null) return;
        try {
            ensureIds(context);
            AppWidgetManager mgr = manager != null ? manager : AppWidgetManager.getInstance(context);
            int[] widgetIds = getWidgetIds(context, mgr);
            float[] sizeDp = resolveWidgetSizeDp(context, mgr, widgetIds);
            float density = context.getResources().getDisplayMetrics().density;

            if (pendingEmpty) {
                cancelPendingTransitions();
                WidgetPaletteExtractor.PaletteColors emptyPalette = WidgetPaletteExtractor.defaultPalette();
                lastPalette = emptyPalette;
                Bitmap bg = getOrRenderBackground(sizeDp[0], sizeDp[1], density, emptyPalette);
                if (idEmptyBg != 0 && bg != null) {
                    rv.setImageViewBitmap(idEmptyBg, bg);
                }
                if (idLogo != 0) {
                    int artPx = Math.round(64f * Math.max(1.5f, Math.min(2.5f, density)));
                    Bitmap art = GlassWidgetRenderer.renderPlaceholderArtwork(
                            artPx, artPx * 0.22f, emptyPalette
                    );
                    rv.setImageViewBitmap(idLogo, art);
                }
                if (idTextPrompt != 0) {
                    rv.setTextColor(idTextPrompt, 0xFFF5F7FA);
                }
                return;
            }

            Bitmap rawArt = pendingArtwork;
            String trackKey = pendingTrackKey;
            boolean isTrack = pendingIsTrack;
            boolean isLiked = pendingIsLiked;
            boolean isPlaying = pendingPlaying;

            // A full push always wins over a transition that is still running.
            cancelPendingTransitions();

            WidgetPaletteExtractor.PaletteColors previousPalette = lastPalette;

            int artPx = Math.round(64f * Math.max(1.5f, Math.min(2.5f, density)));
            ArtCacheEntry entry = getOrBuildArtEntry(trackKey, rawArt, artPx, previousPalette);
            WidgetPaletteExtractor.PaletteColors targetPalette = entry.palette;

            // Animate whenever the colors actually change (new track, or its cover arriving in a
            // second update), not only when the track key changes.
            boolean paletteChanged = previousPalette != null && !previousPalette.equals(targetPalette);

            WidgetPaletteExtractor.PaletteColors initialPalette = targetPalette;
            if (paletteChanged) {
                initialPalette = WidgetPaletteExtractor.lerpPalette(previousPalette, targetPalette, 0.28f);
            }

            applyPlayerStyle(rv, sizeDp[0], sizeDp[1], density, initialPalette, entry.roundedArt,
                    isTrack, isLiked, isPlaying);

            lastPalette = targetPalette;

            if (paletteChanged && widgetIds.length > 0 && mgr != null) {
                schedulePaletteTransition(context.getApplicationContext(), mgr, widgetIds,
                        sizeDp[0], sizeDp[1], density, previousPalette, targetPalette,
                        isTrack && isLiked, isPlaying);
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to decorate widget", t);
        } finally {
            pendingArtwork = null;
        }
    }

    public static void onOptionsChanged(Context context, int appWidgetId, Bundle newOptions) {
        BG_CACHE.evictAll();
        cancelPendingTransitions();
    }

    public static void clear() {
        cancelPendingTransitions();
        ART_CACHE.evictAll();
        BG_CACHE.evictAll();
        lastPalette = null;
        pendingArtwork = null;
    }

    private static void applyPlayerStyle(
            RemoteViews rv,
            float widthDp,
            float heightDp,
            float density,
            WidgetPaletteExtractor.PaletteColors palette,
            Bitmap artworkBitmap,
            boolean isTrack,
            boolean isLiked,
            boolean isPlaying
    ) {
        Bitmap bg = getOrRenderBackground(widthDp, heightDp, density, palette);
        if (idBg != 0 && bg != null) {
            rv.setImageViewBitmap(idBg, bg);
        }
        if (idIcon != 0 && artworkBitmap != null) {
            rv.setImageViewBitmap(idIcon, artworkBitmap);
        }
        if (idUserTxt != 0) {
            rv.setTextColor(idUserTxt, 0xFFF7F9FC);
        }
        if (idSeparatorTxt != 0) {
            rv.setTextColor(idSeparatorTxt, 0x80FFFFFF);
        }
        if (idTitleTxt != 0) {
            rv.setTextColor(idTitleTxt, 0xFFD4DCE8);
        }

        if (idPrev != 0 && drPrev != 0) {
            rv.setImageViewResource(idPrev, drPrev);
            rv.setInt(idPrev, "setColorFilter", 0xFFF2F5FA);
        }
        if (idNext != 0 && drNext != 0) {
            rv.setImageViewResource(idNext, drNext);
            rv.setInt(idNext, "setColorFilter", 0xFFF2F5FA);
        }
        if (idToggle != 0) {
            int iconRes = isPlaying ? drPause : drPlay;
            if (iconRes != 0) {
                rv.setImageViewResource(idToggle, iconRes);
            }
            rv.setInt(idToggle, "setColorFilter", 0xFFFFFFFF);
        }
        if (idBtnAura != 0) {
            int auraColor = isPlaying
                    ? WidgetPaletteExtractor.withAlpha(palette.primaryAccent, 145)
                    : WidgetPaletteExtractor.withAlpha(palette.primaryAccent, 64);
            rv.setInt(idBtnAura, "setColorFilter", auraColor);
        }
        if (idLike != 0 && isTrack) {
            int heartRes = isLiked ? drHeartActive : drHeart;
            if (heartRes != 0) {
                rv.setImageViewResource(idLike, heartRes);
            }
            int heartColor = isLiked ? palette.likedTint : 0xFFE6ECF5;
            rv.setInt(idLike, "setColorFilter", heartColor);
        }
    }

    private static void schedulePaletteTransition(
            final Context appContext,
            final AppWidgetManager mgr,
            final int[] widgetIds,
            final float widthDp,
            final float heightDp,
            final float density,
            final WidgetPaletteExtractor.PaletteColors from,
            final WidgetPaletteExtractor.PaletteColors to,
            final boolean tintLikedHeart,
            final boolean isPlaying
    ) {
        cancelPendingTransitions();
        final float[] fractions = new float[]{0.54f, 0.80f, 1.0f};
        final long[] delaysMs = new long[]{85L, 175L, 275L};
        final String pkg = appContext.getPackageName();

        for (int i = 0; i < fractions.length; i++) {
            final float t = fractions[i];
            Runnable step = new Runnable() {
                @Override
                public void run() {
                    try {
                        WidgetPaletteExtractor.PaletteColors stepPalette =
                                WidgetPaletteExtractor.lerpPalette(from, to, t);
                        Bitmap stepBg = getOrRenderBackground(widthDp, heightDp, density, stepPalette);
                        if (stepBg == null || idBg == 0) return;
                        RemoteViews delta = new RemoteViews(pkg, resolveLayoutId(appContext));
                        delta.setImageViewBitmap(idBg, stepBg);
                        if (idBtnAura != 0) {
                            int auraAlpha = isPlaying ? 145 : 64;
                            delta.setInt(idBtnAura, "setColorFilter",
                                    WidgetPaletteExtractor.withAlpha(stepPalette.primaryAccent, auraAlpha));
                        }
                        if (tintLikedHeart && idLike != 0) {
                            delta.setInt(idLike, "setColorFilter", stepPalette.likedTint);
                        }
                        mgr.partiallyUpdateAppWidget(widgetIds, delta);
                    } catch (Throwable ignored) {
                    }
                }
            };
            MAIN_HANDLER.postAtTime(step, TRANSITION_TOKEN,
                    android.os.SystemClock.uptimeMillis() + delaysMs[i]);
        }
    }

    private static void cancelPendingTransitions() {
        MAIN_HANDLER.removeCallbacksAndMessages(TRANSITION_TOKEN);
    }

    private static ArtCacheEntry getOrBuildArtEntry(
            String trackKey,
            Bitmap rawArt,
            int artPx,
            WidgetPaletteExtractor.PaletteColors fallbackPalette
    ) {
        String key = (trackKey != null && !trackKey.isEmpty() ? trackKey : "_") + "@" + artPx;
        int sourceIdentity = rawArt != null ? System.identityHashCode(rawArt) : 0;

        synchronized (ART_CACHE) {
            ArtCacheEntry cached = ART_CACHE.get(key);
            if (cached != null && cached.sourceId == sourceIdentity) {
                return cached;
            }
        }

        // No cover yet: keep the current colors instead of flashing the default blue/purple.
        WidgetPaletteExtractor.PaletteColors palette;
        if (rawArt != null) {
            palette = WidgetPaletteExtractor.extract(rawArt);
        } else if (fallbackPalette != null) {
            palette = fallbackPalette;
        } else {
            palette = WidgetPaletteExtractor.defaultPalette();
        }

        float cornerRadiusPx = artPx * 0.22f;
        Bitmap rounded = rawArt != null
                ? GlassWidgetRenderer.renderRoundedArtwork(rawArt, artPx, cornerRadiusPx)
                : null;
        if (rounded == null) {
            rounded = GlassWidgetRenderer.renderPlaceholderArtwork(artPx, cornerRadiusPx, palette);
        }

        ArtCacheEntry created = new ArtCacheEntry(sourceIdentity, palette, rounded);
        synchronized (ART_CACHE) {
            ART_CACHE.put(key, created);
        }
        return created;
    }

    private static Bitmap getOrRenderBackground(
            float widthDp,
            float heightDp,
            float density,
            WidgetPaletteExtractor.PaletteColors palette
    ) {
        int[] dims = GlassWidgetRenderer.computeBoundedCanvasSize(widthDp, heightDp, density);
        String key = dims[0] + "x" + dims[1] + ":" + palette.cacheHash();
        synchronized (BG_CACHE) {
            Bitmap cached = BG_CACHE.get(key);
            if (cached != null && !cached.isRecycled()) {
                return cached;
            }
        }
        Bitmap rendered = GlassWidgetRenderer.renderGlassBackground(dims[0], dims[1], widthDp, palette);
        synchronized (BG_CACHE) {
            BG_CACHE.put(key, rendered);
        }
        return rendered;
    }

    private static int[] getWidgetIds(Context context, AppWidgetManager mgr) {
        if (mgr == null) return new int[0];
        try {
            return mgr.getAppWidgetIds(new ComponentName(context, PROVIDER_CLASS));
        } catch (Throwable ignored) {
            return new int[0];
        }
    }

    private static float[] resolveWidgetSizeDp(Context context, AppWidgetManager mgr, int[] ids) {
        float w = 328f;
        float h = 96f;
        if (mgr == null || ids == null || ids.length == 0) {
            return new float[]{w, h};
        }
        try {
            Bundle opts = mgr.getAppWidgetOptions(ids[0]);
            if (opts != null) {
                boolean landscape = context.getResources().getConfiguration().orientation
                        == Configuration.ORIENTATION_LANDSCAPE;
                int minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
                int maxW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0);
                int minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
                int maxH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
                int pickedW = landscape ? (maxW > 0 ? maxW : minW) : (minW > 0 ? minW : maxW);
                int pickedH = landscape ? (minH > 0 ? minH : maxH) : (maxH > 0 ? maxH : minH);
                if (pickedW >= 160) w = pickedW;
                if (pickedH >= 64) h = Math.min(pickedH, 160);
            }
        } catch (Throwable ignored) {
        }
        return new float[]{w, h};
    }

    private static int resolveLayoutId(Context context) {
        return context.getResources().getIdentifier("widget_player", "layout", context.getPackageName());
    }

    private static void ensureIds(Context context) {
        if (idBg != 0 && drPrev != 0) return;
        Resources res = context.getResources();
        String pkg = context.getPackageName();

        idBg = res.getIdentifier("morphe_widget_bg", "id", pkg);
        idEmptyBg = res.getIdentifier("morphe_widget_empty_bg", "id", pkg);
        idBtnAura = res.getIdentifier("morphe_widget_btn_aura", "id", pkg);
        idIcon = res.getIdentifier("icon", "id", pkg);
        idLogo = res.getIdentifier("logo", "id", pkg);
        idUserTxt = res.getIdentifier("user_txt", "id", pkg);
        idSeparatorTxt = res.getIdentifier("separator_txt", "id", pkg);
        idTitleTxt = res.getIdentifier("title_txt", "id", pkg);
        idTextPrompt = res.getIdentifier("text_prompt", "id", pkg);
        idPrev = res.getIdentifier("prev", "id", pkg);
        idToggle = res.getIdentifier("toggle_playback", "id", pkg);
        idNext = res.getIdentifier("next", "id", pkg);
        idLike = res.getIdentifier("btn_like", "id", pkg);

        drPrev = res.getIdentifier("morphe_ic_prev", "drawable", pkg);
        drNext = res.getIdentifier("morphe_ic_next", "drawable", pkg);
        drPlay = res.getIdentifier("morphe_ic_play", "drawable", pkg);
        drPause = res.getIdentifier("morphe_ic_pause", "drawable", pkg);
        drHeart = res.getIdentifier("morphe_ic_heart", "drawable", pkg);
        drHeartActive = res.getIdentifier("morphe_ic_heart_active", "drawable", pkg);
    }
}
