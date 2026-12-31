package nl.johninnl.soundcloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONObject;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable snapshot configuration, Monet resolver, and plain JSON presets
 * for Dynamic cover theme (cover/custom gradients, accents, fonts).
 */
@SuppressWarnings("unused")
public final class ThemeConfig {

    public static final String KEY_PREFIX = "theme_";

    // Background modes
    public static final int BG_COVER = 0;
    public static final int BG_AMOLED = 1;
    public static final int BG_CUSTOM = 2;
    public static final int BG_MONET = 3;
    public static final int BG_DEFAULT = 4;
    public static final int BG_GRADIENT = 5;

    // Accent modes
    public static final int ACCENT_DEFAULT = 0;
    public static final int ACCENT_COVER = 1;
    public static final int ACCENT_MONET = 2;
    public static final int ACCENT_CUSTOM = 3;

    // Gradient styles (for BG_COVER)
    public static final String STYLE_FULL = "full";
    public static final String STYLE_AMOLED = "amoled";
    public static final String STYLE_SUBTLE = "subtle";

    // Preference keys
    public static final String K_ENABLED = "theme_enabled";
    public static final String K_WAIT_PLAYBACK = "theme_wait_playback";
    public static final String K_TINT_LIGHT = "theme_tint_light";

    public static final String K_BG_MODE = "theme_bg_mode";
    public static final String K_GRADIENT_STYLE = "theme_gradient_style";
    public static final String K_BG_TINT_STRENGTH = "theme_bg_tint_strength";
    public static final String K_BG_BRIGHTNESS = "theme_bg_brightness";
    public static final String K_BG_MAX_SAT = "theme_bg_max_sat";
    public static final String K_CUSTOM_BG_HEX = "theme_custom_bg_hex";
    public static final String K_GRAD_TOP_HEX = "theme_grad_top_hex";
    public static final String K_GRAD_MID_HEX = "theme_grad_mid_hex";
    public static final String K_GRAD_BOT_HEX = "theme_grad_bot_hex";
    public static final String K_GRAD_ANGLE = "theme_grad_angle";
    public static final String K_SURFACE_CONTRAST = "theme_surface_contrast";
    public static final String K_TINT_DIVIDERS = "theme_tint_dividers";
    public static final String K_TRANSITION_MS = "theme_transition_ms";

    public static final String K_ACCENT_MODE = "theme_accent_mode";
    public static final String K_CUSTOM_ACCENT_HEX = "theme_custom_accent_hex";
    public static final String K_ACCENT_SATURATION = "theme_accent_saturation";
    public static final String K_ACCENT_AUTO_CONTRAST = "theme_accent_auto_contrast";
    public static final String K_ACCENT_LINKS = "theme_accent_links";
    public static final String K_ACCENT_VIEWS = "theme_accent_views";

    public static final String K_FONT_ENABLED = "theme_font_enabled";
    public static final String K_FONT_PATH = "theme_font_path";
    public static final String K_FONT_NAME = "theme_font_name";
    public static final String K_FONT_SCALE = "theme_font_scale";

    public static final String K_TINT_DIALOGS = "theme_tint_dialogs";
    public static final String K_TINT_SYSTEM_BARS = "theme_tint_system_bars";

    public static final String K_USER_PRESETS = "theme_user_presets";
    public static final String K_HIDDEN_BUILTINS = "theme_hidden_builtins";

    // Built-in presets
    public static final String PRESET_DYNAMIC_COVER = "dynamic_cover";
    public static final String PRESET_AMOLED_COVER = "amoled_cover";
    public static final String PRESET_GRADIENT_AURORA = "gradient_aurora";
    public static final String PRESET_GRADIENT_SUNSET = "gradient_sunset";
    public static final String PRESET_GRADIENT_OCEAN = "gradient_ocean";
    public static final String PRESET_AMOLED_ORANGE = "amoled_orange";
    public static final String PRESET_AMOLED_MONET = "amoled_monet";
    public static final String PRESET_MIDNIGHT_CYAN = "midnight_cyan";
    public static final String PRESET_DEEP_VIOLET = "deep_violet";
    public static final String PRESET_CRIMSON_NOIR = "crimson_noir";

    public static final String[] BUILTIN_IDS = {
            PRESET_DYNAMIC_COVER,
            PRESET_AMOLED_COVER,
            PRESET_GRADIENT_AURORA,
            PRESET_GRADIENT_SUNSET,
            PRESET_GRADIENT_OCEAN,
            PRESET_AMOLED_ORANGE,
            PRESET_AMOLED_MONET,
            PRESET_MIDNIGHT_CYAN,
            PRESET_DEEP_VIOLET,
            PRESET_CRIMSON_NOIR,
    };

    public static final String[] BG_SWATCHES = {
            "#000000", "#0E0E11", "#121212", "#0B1020", "#130D1F", "#0A1714", "#18110E"
    };

    public static final String[] GRAD_SWATCHES = {
            "#000000", "#1F1147", "#0F172A", "#2B1055", "#0A2A3B", "#3B0A1D", "#0E2E24"
    };

    public static final String[] ACCENT_SWATCHES = {
            "#FF5500", "#F43F5E", "#3B82F6", "#00BCD4", "#10B981", "#A855F7", "#EC4899", "#F59E0B"
    };

    private static volatile Snapshot cached;
    private static volatile int versionCounter = 1;
    private static volatile boolean listenerRegistered;

    // Patch-time defaults, used until the user changes a setting.
    private static volatile String seedGradientStyle = STYLE_FULL;
    private static volatile int seedTransitionMs = 650;
    private static volatile boolean seedTintLight = true;
    private static volatile boolean seedWaitPlayback = true;

    private ThemeConfig() {
    }

    public static void applySeedDefaults(String gradientStyle, int transitionMs,
                                         boolean tintLightTheme, boolean waitForPlayback) {
        synchronized (ThemeConfig.class) {
            seedGradientStyle = STYLE_AMOLED.equals(gradientStyle) || STYLE_SUBTLE.equals(gradientStyle)
                    ? gradientStyle : STYLE_FULL;
            seedTransitionMs = clampInt(transitionMs, 150, 2000);
            seedTintLight = tintLightTheme;
            seedWaitPlayback = waitForPlayback;
            cached = null;
        }
    }

    public static final class Snapshot {
        public final int version;
        public final boolean enabled;
        public final boolean waitForPlayback;
        public final boolean tintLightTheme;

        public final int bgMode;
        public final String gradientStyle;
        public final float bgTintStrength;
        public final float bgBrightness;
        public final float bgMaxSat;
        public final String customBgHex;
        public final String gradTopHex;
        public final String gradMidHex;
        public final String gradBotHex;
        public final float gradAngle;
        public final float surfaceContrast;
        public final boolean tintDividers;
        public final int transitionMs;

        public final int accentMode;
        public final String customAccentHex;
        public final float accentSaturation;
        public final boolean accentAutoContrast;
        public final boolean accentLinks;
        public final boolean accentViews;

        public final boolean fontEnabled;
        public final String fontPath;
        public final String fontName;
        public final float fontScale;

        public final boolean tintDialogs;
        public final boolean tintSystemBars;

        Snapshot(int version, SharedPreferences p) {
            this.version = version;
            if (p == null) {
                enabled = true;
                waitForPlayback = seedWaitPlayback;
                tintLightTheme = seedTintLight;
                bgMode = BG_COVER;
                gradientStyle = seedGradientStyle;
                bgTintStrength = 1.0f;
                bgBrightness = 0f;
                bgMaxSat = 0.48f;
                customBgHex = "#000000";
                gradTopHex = "#1F1147";
                gradMidHex = "#0F172A";
                gradBotHex = "#05070D";
                gradAngle = 90f;
                surfaceContrast = 0.07f;
                tintDividers = true;
                transitionMs = seedTransitionMs;
                accentMode = ACCENT_DEFAULT;
                customAccentHex = "#FF5500";
                accentSaturation = 1.0f;
                accentAutoContrast = true;
                accentLinks = true;
                accentViews = true;
                fontEnabled = true;
                fontPath = "";
                fontName = "";
                fontScale = 1.0f;
                tintDialogs = true;
                tintSystemBars = true;
                return;
            }
            enabled = p.getBoolean(K_ENABLED, true);
            waitForPlayback = p.getBoolean(K_WAIT_PLAYBACK, seedWaitPlayback);
            tintLightTheme = p.getBoolean(K_TINT_LIGHT, seedTintLight);

            bgMode = clampInt(p.getInt(K_BG_MODE, BG_COVER), BG_COVER, BG_GRADIENT);
            String gs = p.getString(K_GRADIENT_STYLE, seedGradientStyle);
            if (!STYLE_FULL.equals(gs) && !STYLE_AMOLED.equals(gs) && !STYLE_SUBTLE.equals(gs)) gs = seedGradientStyle;
            gradientStyle = gs;
            bgTintStrength = clamp(p.getFloat(K_BG_TINT_STRENGTH, 1.0f), 0f, 1.5f);
            bgBrightness = clamp(p.getFloat(K_BG_BRIGHTNESS, 0f), -0.5f, 0.5f);
            bgMaxSat = clamp(p.getFloat(K_BG_MAX_SAT, 0.48f), 0.1f, 0.8f);
            customBgHex = normalizeHex(p.getString(K_CUSTOM_BG_HEX, "#000000"), "#000000");
            gradTopHex = normalizeHex(p.getString(K_GRAD_TOP_HEX, "#1F1147"), "#1F1147");
            gradMidHex = normalizeHex(p.getString(K_GRAD_MID_HEX, "#0F172A"), "#0F172A");
            gradBotHex = normalizeHex(p.getString(K_GRAD_BOT_HEX, "#05070D"), "#05070D");
            gradAngle = clamp(p.getFloat(K_GRAD_ANGLE, 90f), 0f, 360f);
            surfaceContrast = clamp(p.getFloat(K_SURFACE_CONTRAST, 0.07f), 0f, 0.20f);
            tintDividers = p.getBoolean(K_TINT_DIVIDERS, true);
            transitionMs = clampInt(p.getInt(K_TRANSITION_MS, seedTransitionMs), 150, 2000);

            accentMode = clampInt(p.getInt(K_ACCENT_MODE, ACCENT_DEFAULT), ACCENT_DEFAULT, ACCENT_CUSTOM);
            customAccentHex = normalizeHex(p.getString(K_CUSTOM_ACCENT_HEX, "#FF5500"), "#FF5500");
            accentSaturation = clamp(p.getFloat(K_ACCENT_SATURATION, 1.0f), 0.3f, 1.3f);
            accentAutoContrast = p.getBoolean(K_ACCENT_AUTO_CONTRAST, true);
            accentLinks = p.getBoolean(K_ACCENT_LINKS, true);
            accentViews = p.getBoolean(K_ACCENT_VIEWS, true);

            fontEnabled = p.getBoolean(K_FONT_ENABLED, true);
            String fp = p.getString(K_FONT_PATH, "");
            String fn = p.getString(K_FONT_NAME, "");
            fontPath = fp != null ? fp : "";
            fontName = fn != null ? fn : "";
            fontScale = clamp(p.getFloat(K_FONT_SCALE, 1.0f), 0.75f, 1.35f);

            tintDialogs = p.getBoolean(K_TINT_DIALOGS, true);
            tintSystemBars = p.getBoolean(K_TINT_SYSTEM_BARS, true);
        }
    }

    public static Snapshot get() {
        ensureListener();
        Snapshot s = cached;
        if (s != null) return s;
        synchronized (ThemeConfig.class) {
            if (cached == null) cached = new Snapshot(versionCounter++, MorphePrefs.raw());
            return cached;
        }
    }

    public static void reload() {
        synchronized (ThemeConfig.class) {
            cached = new Snapshot(versionCounter++, MorphePrefs.raw());
        }
    }

    private static void ensureListener() {
        if (listenerRegistered) return;
        synchronized (ThemeConfig.class) {
            if (listenerRegistered) return;
            listenerRegistered = true;
            MorphePrefs.addListener(key -> {
                if (key != null && key.startsWith(KEY_PREFIX)) reload();
            });
        }
    }

    private static final class MonetHelper {
        static int accent(Context ctx, int fb) {
            try { return ctx.getColor(android.R.color.system_accent1_500) | 0xFF000000; }
            catch (Throwable ignored) { return fb; }
        }
        static int link(Context ctx, boolean dark, int fb) {
            try { return ctx.getColor(dark ? android.R.color.system_accent1_400 : android.R.color.system_accent1_600) | 0xFF000000; }
            catch (Throwable ignored) { return fb; }
        }
        static int neutralSurface(Context ctx, boolean dark, int fb) {
            try { return ctx.getColor(dark ? android.R.color.system_neutral1_900 : android.R.color.system_neutral1_50) | 0xFF000000; }
            catch (Throwable ignored) { return fb; }
        }
    }

    public static int resolveMonetAccent(Context ctx, int fb) {
        return (ctx != null && Build.VERSION.SDK_INT >= 31) ? MonetHelper.accent(ctx, fb) : fb;
    }

    public static int resolveMonetLink(Context ctx, boolean dark, int fb) {
        return (ctx != null && Build.VERSION.SDK_INT >= 31) ? MonetHelper.link(ctx, dark, fb) : fb;
    }

    public static int resolveMonetBg(Context ctx, boolean dark, int fb) {
        return (ctx != null && Build.VERSION.SDK_INT >= 31) ? MonetHelper.neutralSurface(ctx, dark, fb) : fb;
    }

    public static int resolveLiveAccent(Context ctx, int stockFallback) {
        Snapshot cfg = get();
        if (!cfg.enabled || cfg.accentMode == ACCENT_DEFAULT) return stockFallback;
        boolean dark = ctx == null || MorpheSettingsMenu.isDarkTheme(ctx);
        if (cfg.accentMode == ACCENT_CUSTOM) return parseHex(cfg.customAccentHex, stockFallback);
        if (cfg.accentMode == ACCENT_MONET) return resolveMonetAccent(ctx, parseHex(cfg.customAccentHex, stockFallback));
        WidgetPaletteExtractor.PaletteColors p = CoverPaletteTracker.getTargetPalette();
        if (p == null || (cfg.waitForPlayback && !CoverPaletteTracker.hasExtractedPalette())) return stockFallback;
        return shapeCoverAccent(p.primaryAccent, dark, cfg.accentSaturation, cfg.accentAutoContrast);
    }

    public static int shapeCoverAccent(int rawArgb, boolean dark, float satScale, boolean autoContrast) {
        float[] hsl = new float[3];
        rgbToHsl((rawArgb >>> 16) & 0xFF, (rawArgb >>> 8) & 0xFF, rawArgb & 0xFF, hsl);
        hsl[1] = clamp(hsl[1] * satScale, hsl[1] < 0.08f ? 0f : 0.25f, 0.96f);
        if (autoContrast) {
            if (dark) {
                if (hsl[2] < 0.56f) hsl[2] = 0.56f;
                if (hsl[2] > 0.78f) hsl[2] = 0.78f;
            } else {
                if (hsl[2] > 0.44f) hsl[2] = 0.44f;
                if (hsl[2] < 0.26f) hsl[2] = 0.26f;
            }
        }
        return hslToRgb(hsl);
    }

    public static String normalizeHex(String raw, String fallback) {
        if (raw == null) return fallback;
        String s = raw.trim();
        if (s.startsWith("#")) s = s.substring(1);
        if (s.length() == 8) s = s.substring(2);
        if (s.length() != 6) return fallback;
        for (int i = 0; i < 6; i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) return fallback;
        }
        return "#" + s.toUpperCase(Locale.ROOT);
    }

    public static int parseHex(String hex, int fallback) {
        try {
            String n = normalizeHex(hex, null);
            return n == null ? fallback : (0xFF000000 | Integer.parseInt(n.substring(1), 16));
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    public static String presetDisplayName(Context ctx, String id) {
        if (PRESET_AMOLED_COVER.equals(id)) return PatchStrings.get(ctx, "morphe_theme_preset_amoled_cover", "AMOLED Cover");
        if (PRESET_GRADIENT_AURORA.equals(id)) return PatchStrings.get(ctx, "morphe_theme_preset_aurora", "Aurora Gradient");
        if (PRESET_GRADIENT_SUNSET.equals(id)) return PatchStrings.get(ctx, "morphe_theme_preset_sunset", "Sunset Dusk");
        if (PRESET_GRADIENT_OCEAN.equals(id)) return PatchStrings.get(ctx, "morphe_theme_preset_ocean", "Oceanic");
        if (PRESET_AMOLED_ORANGE.equals(id)) return PatchStrings.get(ctx, "morphe_theme_preset_amoled_orange", "AMOLED Orange");
        if (PRESET_AMOLED_MONET.equals(id)) return PatchStrings.get(ctx, "morphe_theme_preset_amoled_monet", "AMOLED Monet");
        if (PRESET_MIDNIGHT_CYAN.equals(id)) return PatchStrings.get(ctx, "morphe_theme_preset_midnight_cyan", "Midnight Cyan");
        if (PRESET_DEEP_VIOLET.equals(id)) return PatchStrings.get(ctx, "morphe_theme_preset_deep_violet", "Deep Violet");
        if (PRESET_CRIMSON_NOIR.equals(id)) return PatchStrings.get(ctx, "morphe_theme_preset_crimson_noir", "Crimson Noir");
        return PatchStrings.get(ctx, "morphe_theme_preset_dynamic_cover", "Dynamic Cover");
    }

    public static JSONObject buildPresetJson(String id) {
        JSONObject o = new JSONObject();
        try {
            o.put("wait_playback", seedWaitPlayback);
            o.put("tint_light", seedTintLight);
            o.put("tint_dividers", true);
            o.put("tint_dialogs", true);
            o.put("tint_system_bars", true);
            o.put("accent_links", true);
            o.put("accent_views", true);
            o.put("accent_auto_contrast", true);
            o.put("accent_saturation", 1.0);
            o.put("bg_tint_strength", 1.0);
            o.put("bg_brightness", 0.0);
            o.put("bg_max_sat", 0.48);
            o.put("surface_contrast", 0.07);
            o.put("grad_angle", 90.0);
            o.put("transition_ms", seedTransitionMs);

            if (PRESET_AMOLED_COVER.equals(id)) {
                o.put("bg_mode", BG_COVER);
                o.put("gradient_style", STYLE_AMOLED);
                o.put("accent_mode", ACCENT_COVER);
            } else if (PRESET_GRADIENT_AURORA.equals(id)) {
                o.put("bg_mode", BG_GRADIENT);
                o.put("grad_top_hex", "#132A3E");
                o.put("grad_mid_hex", "#1A1236");
                o.put("grad_bot_hex", "#07090F");
                o.put("grad_angle", 125.0);
                o.put("accent_mode", ACCENT_CUSTOM);
                o.put("custom_accent_hex", "#00BCD4");
            } else if (PRESET_GRADIENT_SUNSET.equals(id)) {
                o.put("bg_mode", BG_GRADIENT);
                o.put("grad_top_hex", "#3A1328");
                o.put("grad_mid_hex", "#1E0F29");
                o.put("grad_bot_hex", "#09060D");
                o.put("grad_angle", 105.0);
                o.put("accent_mode", ACCENT_CUSTOM);
                o.put("custom_accent_hex", "#FF5500");
            } else if (PRESET_GRADIENT_OCEAN.equals(id)) {
                o.put("bg_mode", BG_GRADIENT);
                o.put("grad_top_hex", "#0A2B3D");
                o.put("grad_mid_hex", "#08192A");
                o.put("grad_bot_hex", "#03070D");
                o.put("grad_angle", 90.0);
                o.put("accent_mode", ACCENT_CUSTOM);
                o.put("custom_accent_hex", "#3B82F6");
            } else if (PRESET_AMOLED_ORANGE.equals(id)) {
                o.put("bg_mode", BG_AMOLED);
                o.put("surface_contrast", 0.04);
                o.put("accent_mode", ACCENT_DEFAULT);
                o.put("custom_accent_hex", "#FF5500");
            } else if (PRESET_AMOLED_MONET.equals(id)) {
                o.put("bg_mode", BG_AMOLED);
                o.put("surface_contrast", 0.05);
                o.put("accent_mode", ACCENT_MONET);
            } else if (PRESET_MIDNIGHT_CYAN.equals(id)) {
                o.put("bg_mode", BG_CUSTOM);
                o.put("custom_bg_hex", "#0B1020");
                o.put("accent_mode", ACCENT_CUSTOM);
                o.put("custom_accent_hex", "#00BCD4");
            } else if (PRESET_DEEP_VIOLET.equals(id)) {
                o.put("bg_mode", BG_CUSTOM);
                o.put("custom_bg_hex", "#130D1F");
                o.put("accent_mode", ACCENT_CUSTOM);
                o.put("custom_accent_hex", "#A855F7");
            } else if (PRESET_CRIMSON_NOIR.equals(id)) {
                o.put("bg_mode", BG_CUSTOM);
                o.put("custom_bg_hex", "#120A0D");
                o.put("accent_mode", ACCENT_CUSTOM);
                o.put("custom_accent_hex", "#F43F5E");
            } else {
                o.put("bg_mode", BG_COVER);
                o.put("gradient_style", seedGradientStyle);
                o.put("accent_mode", ACCENT_COVER);
            }
        } catch (Throwable ignored) {
        }
        return o;
    }

    public static JSONObject snapshotToPresetJson(Snapshot s) {
        JSONObject o = new JSONObject();
        try {
            o.put("wait_playback", s.waitForPlayback);
            o.put("tint_light", s.tintLightTheme);
            o.put("bg_mode", s.bgMode);
            o.put("gradient_style", s.gradientStyle);
            o.put("bg_tint_strength", s.bgTintStrength);
            o.put("bg_brightness", s.bgBrightness);
            o.put("bg_max_sat", s.bgMaxSat);
            o.put("custom_bg_hex", s.customBgHex);
            o.put("grad_top_hex", s.gradTopHex);
            o.put("grad_mid_hex", s.gradMidHex);
            o.put("grad_bot_hex", s.gradBotHex);
            o.put("grad_angle", s.gradAngle);
            o.put("surface_contrast", s.surfaceContrast);
            o.put("tint_dividers", s.tintDividers);
            o.put("transition_ms", s.transitionMs);
            o.put("accent_mode", s.accentMode);
            o.put("custom_accent_hex", s.customAccentHex);
            o.put("accent_saturation", s.accentSaturation);
            o.put("accent_auto_contrast", s.accentAutoContrast);
            o.put("accent_links", s.accentLinks);
            o.put("accent_views", s.accentViews);
            o.put("tint_dialogs", s.tintDialogs);
            o.put("tint_system_bars", s.tintSystemBars);
        } catch (Throwable ignored) {
        }
        return o;
    }

    public static void applyPresetJson(JSONObject incoming) {
        SharedPreferences p = MorphePrefs.raw();
        if (p == null) return;
        JSONObject base = buildPresetJson(PRESET_DYNAMIC_COVER);
        if (incoming != null) {
            Iterator<String> it = incoming.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (!incoming.isNull(k)) {
                    try { base.put(k, incoming.get(k)); } catch (Throwable ignored) {}
                }
            }
        }
        SharedPreferences.Editor ed = p.edit();
        ed.putBoolean(K_WAIT_PLAYBACK, base.optBoolean("wait_playback", true));
        ed.putBoolean(K_TINT_LIGHT, base.optBoolean("tint_light", true));
        ed.putInt(K_BG_MODE, optInt(base, "bg_mode", BG_COVER, BG_COVER, BG_GRADIENT));
        String gs = base.optString("gradient_style", STYLE_FULL);
        if (!STYLE_FULL.equals(gs) && !STYLE_AMOLED.equals(gs) && !STYLE_SUBTLE.equals(gs)) gs = STYLE_FULL;
        ed.putString(K_GRADIENT_STYLE, gs);
        ed.putFloat(K_BG_TINT_STRENGTH, VisualizerConfig.optFloat(base, "bg_tint_strength", 1.0f, 0f, 1.5f));
        ed.putFloat(K_BG_BRIGHTNESS, VisualizerConfig.optFloat(base, "bg_brightness", 0f, -0.5f, 0.5f));
        ed.putFloat(K_BG_MAX_SAT, VisualizerConfig.optFloat(base, "bg_max_sat", 0.48f, 0.1f, 0.8f));
        ed.putString(K_CUSTOM_BG_HEX, normalizeHex(base.optString("custom_bg_hex", "#000000"), "#000000"));
        ed.putString(K_GRAD_TOP_HEX, normalizeHex(base.optString("grad_top_hex", "#1F1147"), "#1F1147"));
        ed.putString(K_GRAD_MID_HEX, normalizeHex(base.optString("grad_mid_hex", "#0F172A"), "#0F172A"));
        ed.putString(K_GRAD_BOT_HEX, normalizeHex(base.optString("grad_bot_hex", "#05070D"), "#05070D"));
        ed.putFloat(K_GRAD_ANGLE, VisualizerConfig.optFloat(base, "grad_angle", 90f, 0f, 360f));
        ed.putFloat(K_SURFACE_CONTRAST, VisualizerConfig.optFloat(base, "surface_contrast", 0.07f, 0f, 0.20f));
        ed.putBoolean(K_TINT_DIVIDERS, base.optBoolean("tint_dividers", true));
        ed.putInt(K_TRANSITION_MS, optInt(base, "transition_ms", 650, 150, 2000));
        ed.putInt(K_ACCENT_MODE, optInt(base, "accent_mode", ACCENT_DEFAULT, ACCENT_DEFAULT, ACCENT_CUSTOM));
        ed.putString(K_CUSTOM_ACCENT_HEX, normalizeHex(base.optString("custom_accent_hex", "#FF5500"), "#FF5500"));
        ed.putFloat(K_ACCENT_SATURATION, VisualizerConfig.optFloat(base, "accent_saturation", 1.0f, 0.3f, 1.3f));
        ed.putBoolean(K_ACCENT_AUTO_CONTRAST, base.optBoolean("accent_auto_contrast", true));
        ed.putBoolean(K_ACCENT_LINKS, base.optBoolean("accent_links", true));
        ed.putBoolean(K_ACCENT_VIEWS, base.optBoolean("accent_views", true));
        ed.putBoolean(K_TINT_DIALOGS, base.optBoolean("tint_dialogs", true));
        ed.putBoolean(K_TINT_SYSTEM_BARS, base.optBoolean("tint_system_bars", true));
        ed.apply();
        reload();
        MorphePrefs.notifyChanged(K_BG_MODE);
    }

    public static boolean isBuiltinHidden(String id) {
        String raw = MorphePrefs.getString(K_HIDDEN_BUILTINS, "");
        if (raw.isEmpty() || id == null) return false;
        for (String part : raw.split(",")) if (id.equals(part.trim())) return true;
        return false;
    }

    public static void hideBuiltinPreset(String id) {
        if (id == null || id.isEmpty() || isBuiltinHidden(id)) return;
        String raw = MorphePrefs.getString(K_HIDDEN_BUILTINS, "");
        MorphePrefs.putString(K_HIDDEN_BUILTINS, raw.isEmpty() ? id : (raw + "," + id));
    }

    public static void restoreAllBuiltins() {
        MorphePrefs.putString(K_HIDDEN_BUILTINS, "");
    }

    public static Map<String, JSONObject> loadUserPresets() {
        Map<String, JSONObject> map = new LinkedHashMap<>();
        try {
            JSONObject root = new JSONObject(MorphePrefs.getString(K_USER_PRESETS, "{}"));
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (!root.isNull(k)) {
                    JSONObject obj = root.optJSONObject(k);
                    if (obj != null) map.put(k, obj);
                }
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    public static void saveUserPresets(Map<String, JSONObject> map) {
        JSONObject root = new JSONObject();
        try {
            for (Map.Entry<String, JSONObject> e : map.entrySet()) root.put(e.getKey(), e.getValue());
        } catch (Throwable ignored) {
        }
        MorphePrefs.putString(K_USER_PRESETS, root.toString());
    }

    public static String exportPresetJson(String name, JSONObject settings) throws Exception {
        return VisualizerConfig.exportPresetJson(name, settings);
    }

    public static VisualizerConfig.DecodedPreset parsePresetJson(String raw) throws Exception {
        return VisualizerConfig.parsePresetJson(raw);
    }

    private static int optInt(JSONObject o, String key, int def, int min, int max) {
        return (o == null || o.isNull(key)) ? def : clampInt(o.optInt(key, def), min, max);
    }

    static float clamp(float v, float min, float max) { return Math.max(min, Math.min(max, v)); }
    static int clampInt(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }

    static void rgbToHsl(int r, int g, int b, float[] out) {
        float rf = r / 255f, gf = g / 255f, bf = b / 255f;
        float max = Math.max(rf, Math.max(gf, bf)), min = Math.min(rf, Math.min(gf, bf));
        float d = max - min, l = (max + min) * 0.5f, s, h;
        if (d == 0f) { h = 0f; s = 0f; }
        else {
            s = l > 0.5f ? d / (2f - max - min) : d / (max + min);
            if (max == rf) h = ((gf - bf) / d + (gf < bf ? 6f : 0f)) * 60f;
            else if (max == gf) h = ((bf - rf) / d + 2f) * 60f;
            else h = ((rf - gf) / d + 4f) * 60f;
        }
        out[0] = h; out[1] = s; out[2] = l;
    }

    static int hslToRgb(float[] hsl) {
        float h = ((hsl[0] % 360f) + 360f) % 360f;
        float s = clamp(hsl[1], 0f, 1f), l = clamp(hsl[2], 0f, 1f);
        float c = (1f - Math.abs(2f * l - 1f)) * s;
        float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
        float m = l - c * 0.5f, rf, gf, bf;
        if (h < 60f) { rf = c; gf = x; bf = 0f; }
        else if (h < 120f) { rf = x; gf = c; bf = 0f; }
        else if (h < 180f) { rf = 0f; gf = c; bf = x; }
        else if (h < 240f) { rf = 0f; gf = x; bf = c; }
        else if (h < 300f) { rf = x; gf = 0f; bf = c; }
        else { rf = c; gf = 0f; bf = x; }
        return 0xFF000000
                | (clampInt(Math.round((rf + m) * 255f), 0, 255) << 16)
                | (clampInt(Math.round((gf + m) * 255f), 0, 255) << 8)
                | clampInt(Math.round((bf + m) * 255f), 0, 255);
    }
}