package nl.johninnl.soundcloud;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Immutable snapshot configuration and presets for LiquidGlassTabBar.
 * Zero per-frame SharedPreferences lookups during rendering.
 */
@SuppressWarnings("unused")
public final class LiquidGlassConfig {

    public static final String KEY_PREFIX = "lg_";

    // Optics (shared by tab bar, mini-player capsule & lens)
    public static final String K_TRANSPARENCY = "lg_transparency_pct";      // 0..100
    public static final String K_BLUR_DP = "lg_blur_dp";                    // 0..24
    public static final String K_SATURATION = "lg_saturation";              // 0.5..2.5
    public static final String K_REFRACTION_DP = "lg_refraction_dp";        // 0..56
    public static final String K_MINI_REFR_SCALE = "lg_mini_refr_scale";    // 0..1.5
    public static final String K_DISPERSION = "lg_dispersion";              // 0..3.0
    public static final String K_LENS_DISP_SCALE = "lg_lens_disp_scale";    // 0..2.0
    public static final String K_DEPTH_EFFECT = "lg_depth_effect";          // 0..1.5
    public static final String K_RIM_ALPHA = "lg_rim_alpha";                // 0..1.5
    public static final String K_SHEEN = "lg_sheen_enabled";

    // Tab bar & lens
    public static final String K_CAPSULE_MARGIN = "lg_capsule_margin_dp";   // 4..32
    public static final String K_ICON_SIZE = "lg_icon_size_dp";             // 18..36
    public static final String K_SHOW_PLUS_CHIP = "lg_show_plus_chip";
    public static final String K_LENS_HIGHLIGHT = "lg_lens_highlight";
    public static final String K_LENS_PRESS_SCALE = "lg_lens_press_scale";  // 1.05..1.65

    // Mini-player & gestures
    public static final String K_MINI_HIDE_FOLLOW = "lg_mini_hide_follow";
    public static final String K_MINI_VISUALIZER = "lg_mini_visualizer";
    public static final String K_MINI_SWIPE_NEXT = "lg_mini_swipe_next";
    public static final String K_MINI_LONG_PRESS = "lg_mini_long_press";
    public static final String K_MINI_PULL_GLOW = "lg_mini_pull_glow";
    public static final String K_PLAY_RING_GLOW = "lg_play_ring_glow";
    public static final String K_ACCENT_CONTROLS = "lg_accent_controls";
    public static final String K_ZALGO_FILTER = "lg_zalgo_filter";
    public static final String K_HAPTICS = "lg_haptics";

    // Built-in preset IDs
    public static final String PRESET_DEFAULT = "default";
    public static final String PRESET_CRYSTAL = "crystal";
    public static final String PRESET_FROSTED = "frosted";
    public static final String PRESET_PRISM = "prism";
    public static final String PRESET_SMOKE = "smoke";
    public static final String PRESET_MINIMAL = "minimal";

    public static final String[] BUILTIN_IDS = {
            PRESET_DEFAULT,
            PRESET_CRYSTAL,
            PRESET_FROSTED,
            PRESET_PRISM,
            PRESET_SMOKE,
            PRESET_MINIMAL,
    };

    private static volatile Snapshot cached;
    private static volatile int versionCounter = 1;
    private static volatile boolean listenerRegistered;

    private LiquidGlassConfig() {
    }

    public static final class Snapshot {
        public final int version;
        public final float transparencyPct;
        public final float blurDp;
        public final float saturation;
        public final float refractionDp;
        public final float miniRefractionScale;
        public final float dispersion;
        public final float lensDispersionScale;
        public final float depthEffect;
        public final float rimAlpha;
        public final boolean sheenEnabled;

        public final float capsuleMarginDp;
        public final float iconSizeDp;
        public final boolean showPlusChip;
        public final boolean lensHighlight;
        public final float lensPressScale;

        public final boolean miniHideFollow;
        public final boolean miniVisualizer;
        public final boolean miniSwipeNext;
        public final boolean miniLongPressMenu;
        public final boolean miniPullGlow;
        public final boolean playRingGlow;
        public final boolean accentControls;
        public final boolean zalgoFilter;
        public final boolean haptics;

        Snapshot(int version, SharedPreferences p) {
            this.version = version;
            if (p == null) {
                transparencyPct = 54f;
                blurDp = 6.0f;
                saturation = 1.45f;
                refractionDp = 28f;
                miniRefractionScale = 0.72f;
                dispersion = 1.15f;
                lensDispersionScale = 1.0f;
                depthEffect = 0f;
                rimAlpha = 1.0f;
                sheenEnabled = true;

                capsuleMarginDp = 14f;
                iconSizeDp = 27f;
                showPlusChip = true;
                lensHighlight = true;
                lensPressScale = 78f / 56f;

                miniHideFollow = true;
                miniVisualizer = true;
                miniSwipeNext = true;
                miniLongPressMenu = true;
                miniPullGlow = true;
                playRingGlow = true;
                accentControls = false;
                zalgoFilter = true;
                haptics = true;
                return;
            }
            transparencyPct = clamp(p.getFloat(K_TRANSPARENCY, 54f), 0f, 100f);
            blurDp = clamp(p.getFloat(K_BLUR_DP, 6.0f), 0f, 24f);
            saturation = clamp(p.getFloat(K_SATURATION, 1.45f), 0.5f, 2.5f);
            refractionDp = clamp(p.getFloat(K_REFRACTION_DP, 28f), 0f, 56f);
            miniRefractionScale = clamp(p.getFloat(K_MINI_REFR_SCALE, 0.72f), 0f, 1.5f);
            dispersion = clamp(p.getFloat(K_DISPERSION, 1.15f), 0f, 3.0f);
            lensDispersionScale = clamp(p.getFloat(K_LENS_DISP_SCALE, 1.0f), 0f, 2.0f);
            depthEffect = clamp(p.getFloat(K_DEPTH_EFFECT, 0f), 0f, 1.5f);
            rimAlpha = clamp(p.getFloat(K_RIM_ALPHA, 1.0f), 0f, 1.5f);
            sheenEnabled = p.getBoolean(K_SHEEN, true);

            capsuleMarginDp = clamp(p.getFloat(K_CAPSULE_MARGIN, 14f), 4f, 32f);
            iconSizeDp = clamp(p.getFloat(K_ICON_SIZE, 27f), 18f, 36f);
            showPlusChip = p.getBoolean(K_SHOW_PLUS_CHIP, true);
            lensHighlight = p.getBoolean(K_LENS_HIGHLIGHT, true);
            lensPressScale = clamp(p.getFloat(K_LENS_PRESS_SCALE, 78f / 56f), 1.05f, 1.65f);

            miniHideFollow = p.getBoolean(K_MINI_HIDE_FOLLOW, true);
            miniVisualizer = p.getBoolean(K_MINI_VISUALIZER, true);
            miniSwipeNext = p.getBoolean(K_MINI_SWIPE_NEXT, true);
            miniLongPressMenu = p.getBoolean(K_MINI_LONG_PRESS, true);
            miniPullGlow = p.getBoolean(K_MINI_PULL_GLOW, true);
            playRingGlow = p.getBoolean(K_PLAY_RING_GLOW, true);
            accentControls = p.getBoolean(K_ACCENT_CONTROLS, false);
            zalgoFilter = p.getBoolean(K_ZALGO_FILTER, true);
            haptics = p.getBoolean(K_HAPTICS, true);
        }
    }

    public static Snapshot get() {
        ensureListener();
        Snapshot s = cached;
        if (s != null) return s;
        synchronized (LiquidGlassConfig.class) {
            if (cached == null) {
                cached = new Snapshot(versionCounter++, MorphePrefs.raw());
            }
            return cached;
        }
    }

    public static void reload() {
        synchronized (LiquidGlassConfig.class) {
            cached = new Snapshot(versionCounter++, MorphePrefs.raw());
        }
    }

    private static void ensureListener() {
        if (listenerRegistered) return;
        synchronized (LiquidGlassConfig.class) {
            if (listenerRegistered) return;
            listenerRegistered = true;
            MorphePrefs.addListener(key -> {
                if (key != null && key.startsWith(KEY_PREFIX)) {
                    reload();
                }
            });
        }
    }

    public static String presetDisplayName(Context ctx, String id) {
        if (PRESET_CRYSTAL.equals(id)) return PatchStrings.get(ctx, "morphe_lg_preset_crystal", "Crystal Clear");
        if (PRESET_FROSTED.equals(id)) return PatchStrings.get(ctx, "morphe_lg_preset_frosted", "Frosted Satin");
        if (PRESET_PRISM.equals(id)) return PatchStrings.get(ctx, "morphe_lg_preset_prism", "Liquid Prism");
        if (PRESET_SMOKE.equals(id)) return PatchStrings.get(ctx, "morphe_lg_preset_smoke", "Dark Smoke");
        if (PRESET_MINIMAL.equals(id)) return PatchStrings.get(ctx, "morphe_lg_preset_minimal", "Minimal");
        return PatchStrings.get(ctx, "morphe_lg_preset_default", "Classic Glass");
    }

    public static void applyPreset(String id) {
        SharedPreferences p = MorphePrefs.raw();
        if (p == null) return;
        SharedPreferences.Editor ed = p.edit();
        if (PRESET_CRYSTAL.equals(id)) {
            ed.putFloat(K_TRANSPARENCY, 74f);
            ed.putFloat(K_BLUR_DP, 2.5f);
            ed.putFloat(K_SATURATION, 1.25f);
            ed.putFloat(K_REFRACTION_DP, 36f);
            ed.putFloat(K_MINI_REFR_SCALE, 0.85f);
            ed.putFloat(K_DISPERSION, 1.65f);
            ed.putFloat(K_LENS_DISP_SCALE, 1.2f);
            ed.putFloat(K_DEPTH_EFFECT, 0.35f);
            ed.putFloat(K_RIM_ALPHA, 1.25f);
            ed.putBoolean(K_SHEEN, true);
            ed.putBoolean(K_SHOW_PLUS_CHIP, true);
        } else if (PRESET_FROSTED.equals(id)) {
            ed.putFloat(K_TRANSPARENCY, 34f);
            ed.putFloat(K_BLUR_DP, 14f);
            ed.putFloat(K_SATURATION, 1.60f);
            ed.putFloat(K_REFRACTION_DP, 18f);
            ed.putFloat(K_MINI_REFR_SCALE, 0.65f);
            ed.putFloat(K_DISPERSION, 0.55f);
            ed.putFloat(K_LENS_DISP_SCALE, 0.8f);
            ed.putFloat(K_DEPTH_EFFECT, 0f);
            ed.putFloat(K_RIM_ALPHA, 0.85f);
            ed.putBoolean(K_SHEEN, true);
            ed.putBoolean(K_SHOW_PLUS_CHIP, true);
        } else if (PRESET_PRISM.equals(id)) {
            ed.putFloat(K_TRANSPARENCY, 58f);
            ed.putFloat(K_BLUR_DP, 5f);
            ed.putFloat(K_SATURATION, 1.80f);
            ed.putFloat(K_REFRACTION_DP, 40f);
            ed.putFloat(K_MINI_REFR_SCALE, 0.90f);
            ed.putFloat(K_DISPERSION, 2.40f);
            ed.putFloat(K_LENS_DISP_SCALE, 1.45f);
            ed.putFloat(K_DEPTH_EFFECT, 0.60f);
            ed.putFloat(K_RIM_ALPHA, 1.30f);
            ed.putBoolean(K_SHEEN, true);
            ed.putBoolean(K_SHOW_PLUS_CHIP, true);
        } else if (PRESET_SMOKE.equals(id)) {
            ed.putFloat(K_TRANSPARENCY, 22f);
            ed.putFloat(K_BLUR_DP, 10f);
            ed.putFloat(K_SATURATION, 1.20f);
            ed.putFloat(K_REFRACTION_DP, 16f);
            ed.putFloat(K_MINI_REFR_SCALE, 0.60f);
            ed.putFloat(K_DISPERSION, 0.40f);
            ed.putFloat(K_LENS_DISP_SCALE, 0.65f);
            ed.putFloat(K_DEPTH_EFFECT, 0f);
            ed.putFloat(K_RIM_ALPHA, 0.65f);
            ed.putBoolean(K_SHEEN, true);
            ed.putBoolean(K_SHOW_PLUS_CHIP, true);
        } else if (PRESET_MINIMAL.equals(id)) {
            ed.putFloat(K_TRANSPARENCY, 64f);
            ed.putFloat(K_BLUR_DP, 4f);
            ed.putFloat(K_SATURATION, 1.15f);
            ed.putFloat(K_REFRACTION_DP, 0f);
            ed.putFloat(K_MINI_REFR_SCALE, 0f);
            ed.putFloat(K_DISPERSION, 0f);
            ed.putFloat(K_LENS_DISP_SCALE, 0f);
            ed.putFloat(K_DEPTH_EFFECT, 0f);
            ed.putFloat(K_RIM_ALPHA, 0.55f);
            ed.putBoolean(K_SHEEN, false);
            ed.putBoolean(K_SHOW_PLUS_CHIP, false);
        } else {
            // Classic original constants
            ed.putFloat(K_TRANSPARENCY, 54f);
            ed.putFloat(K_BLUR_DP, 6.0f);
            ed.putFloat(K_SATURATION, 1.45f);
            ed.putFloat(K_REFRACTION_DP, 28f);
            ed.putFloat(K_MINI_REFR_SCALE, 0.72f);
            ed.putFloat(K_DISPERSION, 1.15f);
            ed.putFloat(K_LENS_DISP_SCALE, 1.0f);
            ed.putFloat(K_DEPTH_EFFECT, 0f);
            ed.putFloat(K_RIM_ALPHA, 1.0f);
            ed.putBoolean(K_SHEEN, true);
            ed.putFloat(K_CAPSULE_MARGIN, 14f);
            ed.putFloat(K_ICON_SIZE, 27f);
            ed.putBoolean(K_SHOW_PLUS_CHIP, true);
            ed.putBoolean(K_LENS_HIGHLIGHT, true);
            ed.putFloat(K_LENS_PRESS_SCALE, 78f / 56f);
            ed.putBoolean(K_MINI_HIDE_FOLLOW, true);
            ed.putBoolean(K_MINI_VISUALIZER, true);
            ed.putBoolean(K_MINI_SWIPE_NEXT, true);
            ed.putBoolean(K_MINI_LONG_PRESS, true);
            ed.putBoolean(K_MINI_PULL_GLOW, true);
            ed.putBoolean(K_PLAY_RING_GLOW, true);
            ed.putBoolean(K_ACCENT_CONTROLS, false);
            ed.putBoolean(K_ZALGO_FILTER, true);
            ed.putBoolean(K_HAPTICS, true);
        }
        ed.apply();
        reload();
        MorphePrefs.notifyChanged(K_TRANSPARENCY);
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}