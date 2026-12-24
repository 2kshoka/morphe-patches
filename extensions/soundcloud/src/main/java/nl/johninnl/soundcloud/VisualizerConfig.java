package nl.johninnl.soundcloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.util.TypedValue;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Immutable snapshot config, ExteraGram-compatible palettes & AVP1 presets for MiniPlayerVisualizer.
 */
@SuppressWarnings("unused")
public final class VisualizerConfig {

    public static final String KEY_PREFIX = "viz_";

    // Core keys
    public static final String K_ENABLED = "viz_enabled";
    public static final String K_SHAPE_MODE = "viz_shape_mode";           // engine id: 0..6
    public static final String K_RADIAL_MIRROR = "viz_radial_mirror";
    public static final String K_RADIAL_CENTER = "viz_radial_center";     // 0=play button, 1=capsule center
    public static final String K_RENDER_DIR = "viz_render_direction";     // 0..4
    public static final String K_COLOR_MODE = "viz_color_mode";           // 0..7
    public static final String K_CUSTOM_HEX = "viz_custom_hex";
    public static final String K_GRAD_ORIENT = "viz_gradient_orientation";// 0=horiz, 1=vert, 2=by level
    public static final String K_MAX_H_DP = "viz_max_height_dp";
    public static final String K_ANIM_GRAD = "viz_animated_gradient";
    public static final String K_GRAD_ANIM_TYPE = "viz_grad_anim_type";   // 0=shift, 1=ping-pong, 2=rotate
    public static final String K_GRAD_SPEED = "viz_grad_speed";           // cycle seconds

    // Beat pulse
    public static final String K_BEAT_PULSE = "viz_beat_pulse";
    public static final String K_BEAT_SOURCE = "viz_beat_source";         // 0..4
    public static final String K_BEAT_STRENGTH = "viz_beat_strength";

    // Peak hold
    public static final String K_PEAK_HOLD = "viz_peak_hold";
    public static final String K_PEAK_DROP = "viz_peak_drop_speed";
    public static final String K_PEAK_WAVE_LINE = "viz_peak_wave_line";   // SoundCloud unique

    // Bloom
    public static final String K_BLOOM = "viz_bloom_effect";
    public static final String K_BLOOM_WHITE = "viz_bloom_white";
    public static final String K_BLOOM_RADIUS = "viz_bloom_radius";
    public static final String K_BLOOM_ALPHA = "viz_bloom_alpha";

    // Audio processing (DSP)
    public static final String K_NUM_BARS = "viz_num_bars";
    public static final String K_SENSITIVITY = "viz_sensitivity";
    public static final String K_PREEMPHASIS = "viz_preemphasis";
    public static final String K_TILT_MAX = "viz_tilt_max";
    public static final String K_MIN_DB = "viz_min_db";                   // SoundCloud unique
    public static final String K_ATTACK_MS = "viz_attack_ms";             // SoundCloud unique
    public static final String K_RELEASE_MS = "viz_release_ms";           // SoundCloud unique
    public static final String K_SPATIAL_SMOOTH = "viz_spatial_smooth";   // SoundCloud unique
    public static final String K_SILENCE_GATE = "viz_silence_gate";       // SoundCloud unique
    public static final String K_IDLE_MODE = "viz_idle_mode";             // 0..3

    // User presets JSON map
    public static final String K_USER_PRESETS = "viz_user_presets";

    // ExteraGram shape IDs
    public static final int SHAPE_SQUARE = 0;
    public static final int SHAPE_ROUNDED = 1;
    public static final int SHAPE_WAVE = 2;
    public static final int SHAPE_LASERS = 3;
    public static final int SHAPE_RADIAL = 4;
    public static final int SHAPE_CIRCLES = 5;
    public static final int SHAPE_FILLED_WAVE = 6;

    // Direction IDs
    public static final int DIR_BOTTOM_IN = 0;
    public static final int DIR_TOP_IN = 1;
    public static final int DIR_CENTER_IN = 2;
    public static final int DIR_BOTTOM_OUT = 3;
    public static final int DIR_TOP_OUT = 4;

    // Color mode IDs
    public static final int COLOR_NEON = 0;
    public static final int COLOR_LAVA = 1;
    public static final int COLOR_SUNSET = 2;
    public static final int COLOR_EMERALD = 3;
    public static final int COLOR_WHITE = 4;
    public static final int COLOR_THEME = 5;
    public static final int COLOR_CUSTOM = 6;
    public static final int COLOR_COVER = 7;

    // Gradient orientation
    public static final int GRAD_HORIZ = 0;
    public static final int GRAD_VERT = 1;
    public static final int GRAD_BY_LEVEL = 2;

    // Presets
    public static final String PRESET_CODE_PREFIX = "AVP1:";
    private static final int MAX_DECOMPRESSED_BYTES = 65536;

    // UI order <-> engine shape id mapping from ExteraGram main.py (_SHAPE_MAP)
    private static final int[] UI_TO_ENGINE_SHAPE = {0, 1, 3, 6, 2, 4, 5};
    private static final int[] ENGINE_TO_UI_SHAPE = {0, 1, 4, 2, 5, 6, 3};

    // Exact ExteraGram palettes
    public static final int[] PAL_NEON = {0xDC00E5FF, 0xDCA855F7};
    public static final int[] PAL_LAVA = {0xDCFF2A55, 0xDCFFD600};
    public static final int[] PAL_SUNSET = {0xDCFF458A, 0xDCFF7A00};
    public static final int[] PAL_EMERALD = {0xDC00E676, 0xDC00F2FE};
    public static final int[] PAL_WHITE = {0xE6FFFFFF, 0xA0FFFFFF};
    public static final String DEFAULT_CUSTOM_HEX = "#00E5FF,#9900FF,#FF007F";

    private static volatile Snapshot cached;
    private static volatile int versionCounter = 1;
    private static volatile boolean listenerRegistered;

    private static int cachedThemeAccent;
    private static boolean themeAccentResolved;

    private VisualizerConfig() {
    }

    public static final class Snapshot {
        public final int version;
        public final boolean enabled;
        public final int shapeMode;
        public final boolean radialMirror;
        public final int radialCenter;
        public final int renderDirection;
        public final int colorMode;
        public final String customHex;
        public final int[] customColors;
        public final int gradOrient;
        public final float maxHDp;
        public final boolean animatedGradient;
        public final int gradAnimType;
        public final float gradSpeed;
        public final boolean beatPulse;
        public final int beatSource;
        public final float beatStrength;
        public final boolean peakHold;
        public final float peakDrop;
        public final boolean peakWaveLine;
        public final boolean bloom;
        public final boolean bloomWhite;
        public final float bloomRadius;
        public final int bloomAlpha;
        public final int numBars;
        public final float sensitivity;
        public final float preemphasis;
        public final float tiltMax;
        public final float minDb;
        public final float attackMs;
        public final float releaseMs;
        public final boolean spatialSmooth;
        public final boolean silenceGate;
        public final int idleMode;

        Snapshot(int version, SharedPreferences p) {
            this.version = version;
            if (p == null) {
                enabled = true;
                shapeMode = SHAPE_FILLED_WAVE;
                radialMirror = false;
                radialCenter = 0;
                renderDirection = DIR_BOTTOM_IN;
                colorMode = COLOR_COVER;
                customHex = DEFAULT_CUSTOM_HEX;
                customColors = parseCustomColors(DEFAULT_CUSTOM_HEX);
                gradOrient = GRAD_BY_LEVEL;
                maxHDp = 48.0f;
                animatedGradient = false;
                gradAnimType = 0;
                gradSpeed = 10.0f;
                beatPulse = true;
                beatSource = RealtimeAudioAnalyzer.SRC_BASS;
                beatStrength = 0.5f;
                peakHold = true;
                peakDrop = 0.015f;
                peakWaveLine = true;
                bloom = true;
                bloomWhite = false;
                bloomRadius = 8.0f;
                bloomAlpha = 120;
                numBars = RealtimeAudioAnalyzer.NUM_BARS;
                sensitivity = 1.0f;
                preemphasis = 0.85f;
                tiltMax = 10.0f;
                minDb = -30.0f;
                attackMs = 65.0f;
                releaseMs = 135.0f;
                spatialSmooth = true;
                silenceGate = true;
                idleMode = 0;
                return;
            }
            enabled = p.getBoolean(K_ENABLED, true);
            shapeMode = clampInt(p.getInt(K_SHAPE_MODE, SHAPE_FILLED_WAVE), 0, 6);
            radialMirror = p.getBoolean(K_RADIAL_MIRROR, false);
            radialCenter = clampInt(p.getInt(K_RADIAL_CENTER, 0), 0, 1);
            renderDirection = clampInt(p.getInt(K_RENDER_DIR, DIR_BOTTOM_IN), 0, 4);
            colorMode = clampInt(p.getInt(K_COLOR_MODE, COLOR_COVER), 0, 7);
            String hex = p.getString(K_CUSTOM_HEX, DEFAULT_CUSTOM_HEX);
            customHex = (hex != null && !hex.trim().isEmpty()) ? hex : DEFAULT_CUSTOM_HEX;
            customColors = parseCustomColors(customHex);
            gradOrient = clampInt(p.getInt(K_GRAD_ORIENT, GRAD_BY_LEVEL), 0, 2);
            maxHDp = clampFloat(p.getFloat(K_MAX_H_DP, 48.0f), 4.0f, 400.0f);
            animatedGradient = p.getBoolean(K_ANIM_GRAD, false);
            gradAnimType = clampInt(p.getInt(K_GRAD_ANIM_TYPE, 0), 0, 2);
            gradSpeed = clampFloat(p.getFloat(K_GRAD_SPEED, 10.0f), 0.1f, 120.0f);
            beatPulse = p.getBoolean(K_BEAT_PULSE, true);
            beatSource = clampInt(p.getInt(K_BEAT_SOURCE, RealtimeAudioAnalyzer.SRC_BASS), 0, 4);
            beatStrength = clampFloat(p.getFloat(K_BEAT_STRENGTH, 0.5f), 0.0f, 5.0f);
            peakHold = p.getBoolean(K_PEAK_HOLD, true);
            peakDrop = clampFloat(p.getFloat(K_PEAK_DROP, 0.015f), 0.0f, 0.5f);
            peakWaveLine = p.getBoolean(K_PEAK_WAVE_LINE, true);
            bloom = p.getBoolean(K_BLOOM, true);
            bloomWhite = p.getBoolean(K_BLOOM_WHITE, false);
            bloomRadius = clampFloat(p.getFloat(K_BLOOM_RADIUS, 8.0f), 0.0f, 32.0f);
            bloomAlpha = clampInt(p.getInt(K_BLOOM_ALPHA, 120), 0, 255);
            numBars = clampInt(p.getInt(K_NUM_BARS, RealtimeAudioAnalyzer.NUM_BARS), 4, RealtimeAudioAnalyzer.MAX_BARS);
            sensitivity = clampFloat(p.getFloat(K_SENSITIVITY, 1.0f), 0.05f, 5.0f);
            preemphasis = clampFloat(p.getFloat(K_PREEMPHASIS, 0.85f), 0.0f, 1.0f);
            tiltMax = clampFloat(p.getFloat(K_TILT_MAX, 10.0f), -12.0f, 36.0f);
            minDb = clampFloat(p.getFloat(K_MIN_DB, -30.0f), -70.0f, -6.0f);
            attackMs = clampFloat(p.getFloat(K_ATTACK_MS, 65.0f), 5.0f, 300.0f);
            releaseMs = clampFloat(p.getFloat(K_RELEASE_MS, 135.0f), 10.0f, 600.0f);
            spatialSmooth = p.getBoolean(K_SPATIAL_SMOOTH, true);
            silenceGate = p.getBoolean(K_SILENCE_GATE, true);
            idleMode = clampInt(p.getInt(K_IDLE_MODE, 0), 0, 3);
        }

        public boolean isOverflow() {
            return shapeMode == SHAPE_RADIAL || renderDirection >= DIR_BOTTOM_OUT;
        }
    }

    public static Snapshot get() {
        ensureListener();
        Snapshot s = cached;
        if (s != null) return s;
        synchronized (VisualizerConfig.class) {
            if (cached == null) {
                cached = new Snapshot(versionCounter++, MorphePrefs.raw());
            }
            return cached;
        }
    }

    public static void reload() {
        synchronized (VisualizerConfig.class) {
            themeAccentResolved = false;
            cached = new Snapshot(versionCounter++, MorphePrefs.raw());
        }
    }

    private static void ensureListener() {
        if (listenerRegistered) return;
        synchronized (VisualizerConfig.class) {
            if (listenerRegistered) return;
            listenerRegistered = true;
            MorphePrefs.addListener(key -> {
                if (key != null && key.startsWith(KEY_PREFIX)) {
                    reload();
                }
            });
        }
    }

    public static int resolveThemeAccent(Context ctx) {
        if (themeAccentResolved && cachedThemeAccent != 0) return cachedThemeAccent;
        int color = 0xFFFF5500;
        if (ctx != null) {
            try {
                TypedValue tv = new TypedValue();
                if (ctx.getTheme().resolveAttribute(android.R.attr.colorAccent, tv, true)
                        && tv.type >= TypedValue.TYPE_FIRST_COLOR_INT
                        && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                    color = tv.data;
                }
            } catch (Throwable ignored) {
            }
        }
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        if (r == 0 && g == 0 && b == 0) {
            color = 0xFFFF5500;
        }
        cachedThemeAccent = color;
        themeAccentResolved = true;
        return color;
    }

    public static int[] parseCustomColors(String raw) {
        if (raw == null || raw.trim().isEmpty()) return PAL_NEON.clone();
        String[] parts = raw.split(",");
        List<Integer> list = new ArrayList<>(parts.length);
        for (String part : parts) {
            Integer parsed = parseHexColor(part, 210);
            if (parsed != null) list.add(parsed);
        }
        if (list.isEmpty()) return PAL_NEON.clone();
        if (list.size() == 1) {
            int c = list.get(0);
            return new int[]{c, c};
        }
        int[] out = new int[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.get(i);
        return out;
    }

    public static Integer parseHexColor(String hexStr, int defaultAlpha) {
        if (hexStr == null) return null;
        String s = hexStr.trim();
        if (s.startsWith("#")) s = s.substring(1);
        try {
            if (s.length() == 6) {
                int rgb = (int) Long.parseLong(s, 16);
                return ((defaultAlpha & 0xFF) << 24) | (rgb & 0x00FFFFFF);
            } else if (s.length() == 8) {
                return (int) Long.parseLong(s, 16);
            }
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    public static int samplePalette(int[] pal, float t) {
        if (pal == null || pal.length == 0) return PAL_NEON[0];
        if (pal.length == 1) return pal[0];
        float clamped = Math.max(0f, Math.min(1f, t));
        float scaled = clamped * (pal.length - 1);
        int idx = Math.min(pal.length - 2, (int) scaled);
        return lerpColor(pal[idx], pal[idx + 1], scaled - idx);
    }

    public static int lerpColor(int a, int b, float t) {
        int aa = Color.alpha(a);
        int ar = Color.red(a);
        int ag = Color.green(a);
        int ab = Color.blue(a);
        int ba = Color.alpha(b);
        int br = Color.red(b);
        int bg = Color.green(b);
        int bb = Color.blue(b);
        return Color.argb(
                (int) (aa + (ba - aa) * t),
                (int) (ar + (br - ar) * t),
                (int) (ag + (bg - ag) * t),
                (int) (ab + (bb - ab) * t));
    }

    public static int uiShapeToEngine(int uiIndex) {
        if (uiIndex < 0 || uiIndex >= UI_TO_ENGINE_SHAPE.length) return SHAPE_SQUARE;
        return UI_TO_ENGINE_SHAPE[uiIndex];
    }

    public static int engineShapeToUi(int engineShape) {
        if (engineShape < 0 || engineShape >= ENGINE_TO_UI_SHAPE.length) return 0;
        return ENGINE_TO_UI_SHAPE[engineShape];
    }

    // ── Built-in & User Presets (AVP1: compatible with ExteraGram) ──────────

    public static final String PRESET_SC_GLASS = "sc_glass";
    public static final String PRESET_EXTERA_STD = "extera_standard";
    public static final String PRESET_NEON_LASERS = "neon_lasers";
    public static final String PRESET_RADIAL_COVER = "radial_cover";

    public static final String[] BUILTIN_IDS = {
            PRESET_SC_GLASS, PRESET_EXTERA_STD, PRESET_NEON_LASERS, PRESET_RADIAL_COVER
    };

    public static String builtinDisplayName(Context ctx, String id) {
        if (PRESET_SC_GLASS.equals(id)) {
            return PatchStrings.get(ctx, "morphe_viz_preset_sc_glass", "SoundCloud Glass (Default)");
        }
        if (PRESET_EXTERA_STD.equals(id)) {
            return PatchStrings.get(ctx, "morphe_viz_preset_extera_std", "Standard (ExteraGram)");
        }
        if (PRESET_NEON_LASERS.equals(id)) {
            return PatchStrings.get(ctx, "morphe_viz_preset_neon_lasers", "Neon Lasers");
        }
        if (PRESET_RADIAL_COVER.equals(id)) {
            return PatchStrings.get(ctx, "morphe_viz_preset_radial_cover", "Radial Cover");
        }
        return id;
    }

    public static JSONObject buildPresetJson(String id) {
        JSONObject o = new JSONObject();
        try {
            if (PRESET_EXTERA_STD.equals(id)) {
                o.put("shape_mode", 1); // Rounded bars
                o.put("render_direction", DIR_BOTTOM_IN);
                o.put("color_mode", COLOR_COVER);
                o.put("gradient_orientation", GRAD_BY_LEVEL);
                o.put("max_height_dp", "32");
                o.put("peak_hold", true);
                o.put("peak_drop_speed", "0.015");
                o.put("peak_wave_line", false);
                o.put("bloom_effect", true);
                o.put("bloom_color", 1); // White
                o.put("bloom_radius", "8.0");
                o.put("bloom_alpha", "120");
                o.put("beat_pulse", true);
                o.put("beat_source", 0);
                o.put("beat_strength", "1.0");
                o.put("num_bars", "40");
                o.put("sensitivity", "1.1");
                o.put("preemphasis", "0.85");
                o.put("tilt_max", "10.0");
            } else if (PRESET_NEON_LASERS.equals(id)) {
                o.put("shape_mode", 2); // Lasers (UI index 2 -> engine 3)
                o.put("render_direction", DIR_BOTTOM_IN);
                o.put("color_mode", COLOR_NEON);
                o.put("gradient_orientation", GRAD_HORIZ);
                o.put("animated_gradient", true);
                o.put("gradient_animation_type", 0);
                o.put("gradient_speed", "6");
                o.put("max_height_dp", "42");
                o.put("peak_hold", true);
                o.put("peak_drop_speed", "0.02");
                o.put("bloom_effect", true);
                o.put("bloom_color", 0);
                o.put("bloom_radius", "10.0");
                o.put("bloom_alpha", "160");
                o.put("beat_pulse", true);
                o.put("beat_source", 1); // Kick
                o.put("beat_strength", "0.8");
                o.put("num_bars", "48");
                o.put("sensitivity", "1.15");
            } else if (PRESET_RADIAL_COVER.equals(id)) {
                o.put("shape_mode", 5); // Radial (UI index 5 -> engine 4)
                o.put("radial_mirror", true);
                o.put("radial_center", 0);
                o.put("color_mode", COLOR_COVER);
                o.put("gradient_orientation", GRAD_BY_LEVEL);
                o.put("max_height_dp", "28");
                o.put("peak_hold", true);
                o.put("bloom_effect", true);
                o.put("bloom_color", 1);
                o.put("bloom_radius", "8.0");
                o.put("bloom_alpha", "130");
                o.put("beat_pulse", true);
                o.put("beat_source", 0);
                o.put("beat_strength", "0.9");
                o.put("num_bars", "36");
            } else {
                // SoundCloud Glass default
                o.put("shape_mode", 3); // Filled wave (UI index 3 -> engine 6)
                o.put("radial_mirror", false);
                o.put("radial_center", 0);
                o.put("render_direction", DIR_BOTTOM_IN);
                o.put("color_mode", COLOR_COVER);
                o.put("gradient_orientation", GRAD_BY_LEVEL);
                o.put("custom_hex", DEFAULT_CUSTOM_HEX);
                o.put("max_height_dp", "48");
                o.put("animated_gradient", false);
                o.put("gradient_animation_type", 0);
                o.put("gradient_speed", "10");
                o.put("peak_hold", true);
                o.put("peak_drop_speed", "0.015");
                o.put("peak_wave_line", true);
                o.put("bloom_effect", true);
                o.put("bloom_color", 0);
                o.put("bloom_radius", "8.0");
                o.put("bloom_alpha", "120");
                o.put("num_bars", "40");
                o.put("sensitivity", "1.0");
                o.put("preemphasis", "0.85");
                o.put("tilt_max", "10.0");
                o.put("min_db", "-30.0");
                o.put("attack_ms", "65");
                o.put("release_ms", "135");
                o.put("spatial_smoothing", true);
                o.put("silence_gate", true);
                o.put("beat_pulse", true);
                o.put("beat_source", 0);
                o.put("beat_strength", "0.5");
                o.put("idle_animation", 0);
            }
        } catch (Throwable ignored) {
        }
        return o;
    }

    public static JSONObject snapshotToPresetJson(Snapshot s) {
        JSONObject o = new JSONObject();
        try {
            o.put("shape_mode", engineShapeToUi(s.shapeMode));
            o.put("radial_mirror", s.radialMirror);
            o.put("radial_center", s.radialCenter);
            o.put("render_direction", s.renderDirection);
            o.put("color_mode", s.colorMode);
            o.put("gradient_orientation", s.gradOrient);
            o.put("custom_hex", s.customHex);
            o.put("max_height_dp", String.valueOf(s.maxHDp));
            o.put("animated_gradient", s.animatedGradient);
            o.put("gradient_animation_type", s.gradAnimType);
            o.put("gradient_speed", String.valueOf(s.gradSpeed));
            o.put("peak_hold", s.peakHold);
            o.put("peak_drop_speed", String.valueOf(s.peakDrop));
            o.put("peak_wave_line", s.peakWaveLine);
            o.put("bloom_effect", s.bloom);
            o.put("bloom_color", s.bloomWhite ? 1 : 0);
            o.put("bloom_radius", String.valueOf(s.bloomRadius));
            o.put("bloom_alpha", String.valueOf(s.bloomAlpha));
            o.put("num_bars", String.valueOf(s.numBars));
            o.put("sensitivity", String.valueOf(s.sensitivity));
            o.put("preemphasis", String.valueOf(s.preemphasis));
            o.put("tilt_max", String.valueOf(s.tiltMax));
            o.put("min_db", String.valueOf(s.minDb));
            o.put("attack_ms", String.valueOf(s.attackMs));
            o.put("release_ms", String.valueOf(s.releaseMs));
            o.put("spatial_smoothing", s.spatialSmooth);
            o.put("silence_gate", s.silenceGate);
            o.put("beat_pulse", s.beatPulse);
            o.put("beat_source", s.beatSource);
            o.put("beat_strength", String.valueOf(s.beatStrength));
            o.put("idle_animation", s.idleMode);
        } catch (Throwable ignored) {
        }
        return o;
    }

    public static void applyPresetJson(JSONObject incoming) {
        SharedPreferences p = MorphePrefs.raw();
        if (p == null) return;
        JSONObject base = buildPresetJson(PRESET_SC_GLASS);
        if (incoming != null) {
            Iterator<String> it = incoming.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (!incoming.isNull(k)) {
                    try {
                        base.put(k, incoming.get(k));
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        SharedPreferences.Editor ed = p.edit();
        ed.putInt(K_SHAPE_MODE, uiShapeToEngine(optInt(base, "shape_mode", 3, 0, 6)));
        ed.putBoolean(K_RADIAL_MIRROR, base.optBoolean("radial_mirror", false));
        ed.putInt(K_RADIAL_CENTER, optInt(base, "radial_center", 0, 0, 1));
        ed.putInt(K_RENDER_DIR, optInt(base, "render_direction", 0, 0, 4));
        ed.putInt(K_COLOR_MODE, optInt(base, "color_mode", COLOR_COVER, 0, 7));
        ed.putInt(K_GRAD_ORIENT, optInt(base, "gradient_orientation", GRAD_BY_LEVEL, 0, 2));
        String hex = base.isNull("custom_hex") ? DEFAULT_CUSTOM_HEX : base.optString("custom_hex", DEFAULT_CUSTOM_HEX);
        ed.putString(K_CUSTOM_HEX, hex.trim().isEmpty() ? DEFAULT_CUSTOM_HEX : hex.trim());
        ed.putFloat(K_MAX_H_DP, optFloat(base, "max_height_dp", 48f, 4f, 400f));
        ed.putBoolean(K_ANIM_GRAD, base.optBoolean("animated_gradient", false));
        ed.putInt(K_GRAD_ANIM_TYPE, optInt(base, "gradient_animation_type", 0, 0, 2));
        ed.putFloat(K_GRAD_SPEED, optFloat(base, "gradient_speed", 10f, 0.1f, 120f));
        ed.putBoolean(K_PEAK_HOLD, base.optBoolean("peak_hold", true));
        ed.putFloat(K_PEAK_DROP, optFloat(base, "peak_drop_speed", 0.015f, 0f, 0.5f));
        ed.putBoolean(K_PEAK_WAVE_LINE, base.optBoolean("peak_wave_line", true));
        ed.putBoolean(K_BLOOM, base.optBoolean("bloom_effect", true));
        ed.putBoolean(K_BLOOM_WHITE, optInt(base, "bloom_color", 0, 0, 1) == 1);
        ed.putFloat(K_BLOOM_RADIUS, optFloat(base, "bloom_radius", 8f, 0f, 32f));
        ed.putInt(K_BLOOM_ALPHA, optInt(base, "bloom_alpha", 120, 0, 255));
        ed.putInt(K_NUM_BARS, optInt(base, "num_bars", 40, 4, RealtimeAudioAnalyzer.MAX_BARS));
        ed.putFloat(K_SENSITIVITY, optFloat(base, "sensitivity", 1.0f, 0.05f, 5f));
        ed.putFloat(K_PREEMPHASIS, optFloat(base, "preemphasis", 0.85f, 0f, 1f));
        ed.putFloat(K_TILT_MAX, optFloat(base, "tilt_max", 10f, -12f, 36f));
        ed.putFloat(K_MIN_DB, optFloat(base, "min_db", -30f, -70f, -6f));
        ed.putFloat(K_ATTACK_MS, optFloat(base, "attack_ms", 65f, 5f, 300f));
        ed.putFloat(K_RELEASE_MS, optFloat(base, "release_ms", 135f, 10f, 600f));
        ed.putBoolean(K_SPATIAL_SMOOTH, base.optBoolean("spatial_smoothing", true));
        ed.putBoolean(K_SILENCE_GATE, base.optBoolean("silence_gate", true));
        ed.putBoolean(K_BEAT_PULSE, base.optBoolean("beat_pulse", true));
        ed.putInt(K_BEAT_SOURCE, optInt(base, "beat_source", 0, 0, 4));
        ed.putFloat(K_BEAT_STRENGTH, optFloat(base, "beat_strength", 0.5f, 0f, 5f));
        ed.putInt(K_IDLE_MODE, optInt(base, "idle_animation", 0, 0, 3));
        ed.apply();
        reload();
        MorphePrefs.notifyChanged(K_SHAPE_MODE);
    }

    public static Map<String, JSONObject> loadUserPresets() {
        Map<String, JSONObject> map = new LinkedHashMap<>();
        String raw = MorphePrefs.getString(K_USER_PRESETS, "{}");
        try {
            JSONObject root = new JSONObject(raw);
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
            for (Map.Entry<String, JSONObject> e : map.entrySet()) {
                root.put(e.getKey(), e.getValue());
            }
        } catch (Throwable ignored) {
        }
        MorphePrefs.putString(K_USER_PRESETS, root.toString());
    }

    public static String encodePresetCode(String name, JSONObject settings) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("name", name != null ? name : "Preset");
        payload.put("settings", settings != null ? settings : new JSONObject());
        byte[] raw = payload.toString().getBytes(StandardCharsets.UTF_8);

        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        deflater.setInput(raw);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length);
        byte[] buf = new byte[512];
        try {
            while (!deflater.finished()) {
                int n = deflater.deflate(buf);
                if (n <= 0) break;
                out.write(buf, 0, n);
            }
        } finally {
            deflater.end();
        }
        return PRESET_CODE_PREFIX + Base64.getUrlEncoder().encodeToString(out.toByteArray());
    }

    public static final class DecodedPreset {
        public final String name;
        public final JSONObject settings;

        DecodedPreset(String name, JSONObject settings) {
            this.name = name;
            this.settings = settings;
        }
    }

    public static DecodedPreset decodePresetCode(String code) throws Exception {
        if (code == null) throw new IllegalArgumentException("Empty code");
        String trimmed = code.trim();
        if (!trimmed.startsWith(PRESET_CODE_PREFIX)) {
            throw new IllegalArgumentException("Invalid prefix (expected AVP1:)");
        }
        String b64 = trimmed.substring(PRESET_CODE_PREFIX.length()).replaceAll("\\s+", "");
        byte[] compressed = Base64.getUrlDecoder().decode(b64);

        Inflater inflater = new Inflater();
        inflater.setInput(compressed);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        try {
            int total = 0;
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break;
                } else {
                    total += n;
                    if (total > MAX_DECOMPRESSED_BYTES) {
                        throw new IllegalArgumentException("Preset payload too large");
                    }
                    out.write(buf, 0, n);
                }
            }
        } finally {
            inflater.end();
        }
        JSONObject payload = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        String name = payload.isNull("name") ? "Import" : payload.optString("name", "Import").trim();
        if (name.isEmpty()) name = "Import";
        JSONObject settings = payload.optJSONObject("settings");
        if (settings == null) settings = new JSONObject();
        return new DecodedPreset(name, settings);
    }

    private static int optInt(JSONObject o, String k, int def, int min, int max) {
        if (o.isNull(k)) return def;
        try {
            Object v = o.get(k);
            int parsed = v instanceof Number
                    ? ((Number) v).intValue()
                    : (int) Math.round(Double.parseDouble(String.valueOf(v).trim().replace(',', '.')));
            return clampInt(parsed, min, max);
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static float optFloat(JSONObject o, String k, float def, float min, float max) {
        if (o.isNull(k)) return def;
        try {
            Object v = o.get(k);
            float parsed = v instanceof Number
                    ? ((Number) v).floatValue()
                    : Float.parseFloat(String.valueOf(v).trim().replace(',', '.'));
            if (Float.isNaN(parsed) || Float.isInfinite(parsed)) return def;
            return clampFloat(parsed, min, max);
        } catch (Throwable ignored) {
            return def;
        }
    }

    static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    static float clampFloat(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}