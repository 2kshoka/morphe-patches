package nl.johninnl.soundcloud.lyrics;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import nl.johninnl.soundcloud.MorphePrefs;

/**
 * Immutable snapshot configuration and ordered source registry for Synced Lyrics.
 */
public final class LyricsConfig {

    public static final String KEY_PREFIX = "lyr_";

    // Display & theme
    public static final String K_COVER_COLORS = "lyr_cover_colors";
    public static final String K_FONT_SIZE_SP = "lyr_font_size_sp";
    public static final String K_LINE_GAP_DP = "lyr_line_gap_dp";
    public static final String K_CONTAINER_HEIGHT_PCT = "lyr_container_height_pct";
    public static final String K_CENTER_ALIGN = "lyr_center_align";
    public static final String K_BG_BLUR_RADIUS = "lyr_bg_blur_radius";
    public static final String K_BG_DIM_ALPHA = "lyr_bg_dim_alpha";

    // Animations
    public static final String K_ANIM_SYLLABLE = "lyr_anim_syllable";
    public static final String K_ANIM_DYNAMIC_SPACING = "lyr_anim_dynamic_spacing";
    public static final String K_ANIM_WORD_LIFT_GLOW = "lyr_anim_word_lift_glow";
    public static final String K_ANIM_WAITING_DOTS = "lyr_anim_waiting_dots";
    public static final String K_ANIM_BLUR_INACTIVE = "lyr_anim_blur_inactive";
    public static final String K_BLUR_STRENGTH_DP = "lyr_blur_strength_dp";
    public static final String K_ANIM_CASCADE_SCROLL = "lyr_anim_cascade_scroll";
    public static final String K_ACTIVE_LINE_ANIM = "lyr_active_line_anim";

    public static final int LINE_ANIM_OFF = 0;
    public static final int LINE_ANIM_SWEEP = 1;
    public static final int LINE_ANIM_SHIMMER = 2;
    public static final int LINE_ANIM_WAVE = 3;
    public static final int LINE_ANIM_BREATHE = 4;
    public static final String K_SHOW_DUETS_BG = "lyr_show_duets_bg";
    public static final String K_SHOW_CREDITS = "lyr_show_credits";
    public static final String K_SHOW_TIME_UNDER_WAVE = "lyr_show_time_under_wave";

    // Toolbar buttons visibility
    public static final String K_BTN_OFFSET = "lyr_btn_offset";
    public static final String K_BTN_ROMANIZE = "lyr_btn_romanize";
    public static final String K_BTN_SCROLL_SEEK = "lyr_btn_scroll_seek";
    public static final String K_BTN_EDIT = "lyr_btn_edit";

    // Transliteration
    public static final String K_RO_AUTO = "lyr_ro_auto";
    public static final String K_RO_SKIP_JA = "lyr_ro_skip_ja";
    public static final String K_RO_SKIP_KO = "lyr_ro_skip_ko";
    public static final String K_RO_SKIP_ZH = "lyr_ro_skip_zh";
    public static final String K_RO_SKIP_CYR = "lyr_ro_skip_cyr";
    public static final String K_RO_SKIP_OTHER = "lyr_ro_skip_other";

    // Sources
    public static final String K_SOURCES_JSON = "lyr_sources_v1";
    public static final String K_PREFER_BETTER_SYNC = "lyr_prefer_better_sync";

    public static final String SOURCE_SPICY = "spicy_lyrics";
    public static final String SOURCE_LRCLIB = "lrclib";
    public static final String SOURCE_LYRICALLY = "lyrically";

    public static final String TYPE_BUILTIN_SPICY = "builtin_spicy";
    public static final String TYPE_BUILTIN_LRCLIB = "builtin_lrclib";
    public static final String TYPE_BUILTIN_LYRICALLY = "builtin_lyrically";
    public static final String TYPE_LRCLIB_COMPAT = "lrclib_compat";
    public static final String TYPE_JSON_TEMPLATE = "json_template";
    public static final String TYPE_RAW_LRC = "raw_lrc";

    public static final class SourceEntry {
        public final String id;
        public final String name;
        public final String type;
        public final boolean enabled;
        public final boolean builtin;
        public final String url;
        public final String authHeader;
        public final String syncedField;
        public final String plainField;

        public SourceEntry(
                String id,
                String name,
                String type,
                boolean enabled,
                boolean builtin,
                String url,
                String authHeader,
                String syncedField,
                String plainField) {
            this.id = id != null ? id : "";
            this.name = name != null ? name : "";
            this.type = type != null ? type : TYPE_JSON_TEMPLATE;
            this.enabled = enabled;
            this.builtin = builtin;
            this.url = url != null ? url : "";
            this.authHeader = authHeader != null ? authHeader : "";
            this.syncedField = syncedField != null ? syncedField : "";
            this.plainField = plainField != null ? plainField : "";
        }

        public SourceEntry withEnabled(boolean next) {
            return new SourceEntry(id, name, type, next, builtin, url, authHeader, syncedField, plainField);
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", name);
                o.put("type", type);
                o.put("enabled", enabled);
                o.put("builtin", builtin);
                o.put("url", url);
                o.put("authHeader", authHeader);
                o.put("syncedField", syncedField);
                o.put("plainField", plainField);
            } catch (Throwable ignored) {
            }
            return o;
        }

        static SourceEntry fromJson(JSONObject o) {
            if (o == null) return null;
            String id = optNonNull(o, "id");
            String name = optNonNull(o, "name");
            String type = optNonNull(o, "type");
            if (id.isEmpty() || type.isEmpty()) return null;
            return new SourceEntry(
                    id,
                    name.isEmpty() ? id : name,
                    type,
                    o.optBoolean("enabled", true),
                    o.optBoolean("builtin", false),
                    optNonNull(o, "url"),
                    optNonNull(o, "authHeader"),
                    optNonNull(o, "syncedField"),
                    optNonNull(o, "plainField"));
        }

        private static String optNonNull(JSONObject o, String k) {
            return (o.has(k) && !o.isNull(k)) ? o.optString(k, "") : "";
        }
    }

    public static final class Snapshot {
        public final boolean useCoverColors;
        public final float fontSizeSp;
        public final float lineGapDp;
        public final float containerHeightPct;
        public final boolean centerAlign;
        public final float bgBlurRadiusDp;
        public final float bgDimAlpha;

        public final boolean animSyllable;
        public final boolean animDynamicSpacing;
        public final boolean animWordLiftGlow;
        public final boolean animWaitingDots;
        public final boolean animBlurInactive;
        public final float blurStrengthDp;
        public final boolean animCascadeScroll;
        public final boolean showDuetsBg;
        public final boolean showCredits;
        public final boolean showTimeUnderWave;

        public final boolean btnOffset;
        public final boolean btnRomanize;
        public final boolean btnScrollSeek;
        public final boolean btnEdit;

        public final boolean roAuto;
        public final boolean roSkipJa;
        public final boolean roSkipKo;
        public final boolean roSkipZh;
        public final boolean roSkipCyr;
        public final boolean roSkipOther;

        public final boolean preferBetterSync;
        public final int activeLineAnim;

        Snapshot(SharedPreferences p) {
            if (p == null) {
                useCoverColors = false;
                fontSizeSp = 21f;
                lineGapDp = 16f;
                containerHeightPct = 100f;
                centerAlign = false;
                bgBlurRadiusDp = 44f;
                bgDimAlpha = 0.60f;

                animSyllable = true;
                animDynamicSpacing = true;
                animWordLiftGlow = true;
                animWaitingDots = true;
                animBlurInactive = true;
                blurStrengthDp = 2.4f;
                animCascadeScroll = true;
                showDuetsBg = true;
                showCredits = true;
                showTimeUnderWave = false;

                btnOffset = true;
                btnRomanize = true;
                btnScrollSeek = true;
                btnEdit = true;

                roAuto = true;
                roSkipJa = false;
                roSkipKo = false;
                roSkipZh = false;
                roSkipCyr = false;
                roSkipOther = false;

                preferBetterSync = true;
                activeLineAnim = LINE_ANIM_OFF;
                return;
            }
            useCoverColors = p.getBoolean(K_COVER_COLORS, false);
            fontSizeSp = clamp(p.getFloat(K_FONT_SIZE_SP, 21f), 15f, 30f);
            lineGapDp = clamp(p.getFloat(K_LINE_GAP_DP, 16f), 6f, 34f);
            containerHeightPct = clamp(p.getFloat(K_CONTAINER_HEIGHT_PCT, 100f), 45f, 100f);
            centerAlign = p.getBoolean(K_CENTER_ALIGN, false);
            bgBlurRadiusDp = clamp(p.getFloat(K_BG_BLUR_RADIUS, 44f), 0f, 70f);
            bgDimAlpha = clamp(p.getFloat(K_BG_DIM_ALPHA, 0.60f), 0.15f, 0.90f);

            animSyllable = p.getBoolean(K_ANIM_SYLLABLE, true);
            animDynamicSpacing = p.getBoolean(K_ANIM_DYNAMIC_SPACING, true);
            animWordLiftGlow = p.getBoolean(K_ANIM_WORD_LIFT_GLOW, true);
            animWaitingDots = p.getBoolean(K_ANIM_WAITING_DOTS, true);
            animBlurInactive = p.getBoolean(K_ANIM_BLUR_INACTIVE, true);
            blurStrengthDp = clamp(p.getFloat(K_BLUR_STRENGTH_DP, 2.4f), 0f, 6.0f);
            animCascadeScroll = p.getBoolean(K_ANIM_CASCADE_SCROLL, true);
            showDuetsBg = p.getBoolean(K_SHOW_DUETS_BG, true);
            showCredits = p.getBoolean(K_SHOW_CREDITS, true);
            showTimeUnderWave = p.getBoolean(K_SHOW_TIME_UNDER_WAVE, false);

            btnOffset = p.getBoolean(K_BTN_OFFSET, true);
            btnRomanize = p.getBoolean(K_BTN_ROMANIZE, true);
            btnScrollSeek = p.getBoolean(K_BTN_SCROLL_SEEK, true);
            btnEdit = p.getBoolean(K_BTN_EDIT, true);

            roAuto = p.getBoolean(K_RO_AUTO, true);
            roSkipJa = p.getBoolean(K_RO_SKIP_JA, false);
            roSkipKo = p.getBoolean(K_RO_SKIP_KO, false);
            roSkipZh = p.getBoolean(K_RO_SKIP_ZH, false);
            roSkipCyr = p.getBoolean(K_RO_SKIP_CYR, false);
            roSkipOther = p.getBoolean(K_RO_SKIP_OTHER, false);

            preferBetterSync = p.getBoolean(K_PREFER_BETTER_SYNC, true);
            activeLineAnim = parseLineAnim(p.getString(K_ACTIVE_LINE_ANIM, ""));
        }

        public boolean shouldAutoRomanize(LyricsRomanizer.ScriptType script) {
            if (!roAuto) return false;
            switch (script) {
                case JAPANESE:
                    return !roSkipJa;
                case KOREAN:
                    return !roSkipKo;
                case CHINESE:
                    return !roSkipZh;
                case CYRILLIC:
                    return !roSkipCyr;
                case OTHER_NON_LATIN:
                    return !roSkipOther;
                default:
                    return false;
            }
        }
    }

    private static volatile Snapshot cached;
    private static volatile boolean listenerRegistered;

    private LyricsConfig() {}

    public static Snapshot get() {
        ensureListener();
        Snapshot s = cached;
        if (s != null) return s;
        synchronized (LyricsConfig.class) {
            if (cached == null) {
                cached = new Snapshot(MorphePrefs.raw());
            }
            return cached;
        }
    }

    public static void reload() {
        synchronized (LyricsConfig.class) {
            cached = new Snapshot(MorphePrefs.raw());
        }
    }

    private static void ensureListener() {
        if (listenerRegistered) return;
        synchronized (LyricsConfig.class) {
            if (listenerRegistered) return;
            listenerRegistered = true;
            MorphePrefs.addListener(key -> {
                if (key != null && key.startsWith(KEY_PREFIX)) {
                    reload();
                }
            });
        }
    }

    public static List<SourceEntry> defaultSources() {
        List<SourceEntry> list = new ArrayList<>(3);
        list.add(new SourceEntry(
                SOURCE_SPICY, "Spicy Lyrics", TYPE_BUILTIN_SPICY, true, true,
                "https://api.spicylyrics.org", "", "", ""));
        list.add(new SourceEntry(
                SOURCE_LRCLIB, "LRCLIB", TYPE_BUILTIN_LRCLIB, true, true,
                "https://lrclib.net", "", "", ""));
        list.add(new SourceEntry(
                SOURCE_LYRICALLY, "Lyrically", TYPE_BUILTIN_LYRICALLY, true, true,
                "https://lyrics.paxsenix.org", "", "", ""));
        return list;
    }

    public static List<SourceEntry> loadSources() {
        String raw = MorphePrefs.getString(K_SOURCES_JSON, "");
        if (raw == null || raw.trim().isEmpty()) {
            return defaultSources();
        }
        try {
            JSONArray arr = new JSONArray(raw);
            List<SourceEntry> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                if (arr.isNull(i)) continue;
                SourceEntry e = SourceEntry.fromJson(arr.optJSONObject(i));
                if (e != null) list.add(e);
            }
            return list.isEmpty() ? defaultSources() : list;
        } catch (Throwable ignored) {
            return defaultSources();
        }
    }

    public static void saveSources(List<SourceEntry> list) {
        JSONArray arr = new JSONArray();
        if (list != null) {
            for (SourceEntry e : list) {
                if (e != null) arr.put(e.toJson());
            }
        }
        MorphePrefs.putString(K_SOURCES_JSON, arr.toString());
    }

    public static void resetSources() {
        saveSources(defaultSources());
    }

    /** Resets every lyr_* preference including custom sources. Never touches lyrics cache. */
    public static void resetToDefaults() {
        SharedPreferences p = MorphePrefs.raw();
        if (p == null) return;
        SharedPreferences.Editor ed = p.edit();
        for (String key : new ArrayList<>(p.getAll().keySet())) {
            if (key != null && key.startsWith(KEY_PREFIX)) {
                ed.remove(key);
            }
        }
        ed.apply();
        reload();
        // An empty value means "default sources"; the put also notifies open listeners.
        MorphePrefs.putString(K_SOURCES_JSON, "");
    }

    private static int parseLineAnim(String raw) {
        try {
            int v = Integer.parseInt(raw);
            return Math.max(LINE_ANIM_OFF, Math.min(LINE_ANIM_BREATHE, v));
        } catch (NumberFormatException ignored) {
            return LINE_ANIM_OFF;
        }
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
