package nl.johninnl.soundcloud.lyrics;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class LyricsCache {

    private static final String DATA_PREFS = "morphe_sc_lyrics_data";
    private static final String SETTINGS_PREFS = "morphe_sc_lyrics_prefs";
    private static final String KEY_LYRICS_PREFIX = "lyr_";
    private static final String KEY_RO_PREFIX = "ro_";
    private static final String KEY_OFFSET_PREFIX = "offset_";
    private static final String KEY_SPEED_SYNC_PREFIX = "spdsync_";
    private static final String KEY_SPEED_RATIO_PREFIX = "spdratio_";
    private static final String KEY_SCROLL_SEEK = "scroll_seek_enabled";

    private static final long NOT_FOUND_TTL_MS = 7L * 24L * 60L * 60L * 1000L;

    public static final class CacheStats {
        public final long totalBytes;
        public final long lyricsBytes;
        public final long romanizedBytes;
        public final int trackCount;
        public final int modifiedCount;
        public final int notFoundCount;

        CacheStats(long totalBytes, long lyricsBytes, long romanizedBytes,
                   int trackCount, int modifiedCount, int notFoundCount) {
            this.totalBytes = totalBytes;
            this.lyricsBytes = lyricsBytes;
            this.romanizedBytes = romanizedBytes;
            this.trackCount = trackCount;
            this.modifiedCount = modifiedCount;
            this.notFoundCount = notFoundCount;
        }
    }

    private static final Map<String, LyricsModels.LyricsData> MEM_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, LyricsModels.LyricsData>(48, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, LyricsModels.LyricsData> eldest) {
                    return size() > 64;
                }
            });

    private static final Map<String, List<String>> ROMANIZED_MEM = Collections.synchronizedMap(
            new LinkedHashMap<String, List<String>>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<String>> eldest) {
                    return size() > 48;
                }
            });

    public static LyricsModels.LyricsData get(Context ctx, String cacheKey) {
        if (cacheKey == null || cacheKey.isEmpty()) return null;
        long now = System.currentTimeMillis();
        LyricsModels.LyricsData mem = MEM_CACHE.get(cacheKey);
        if (mem != null) {
            if (mem.notFound && (now - mem.cachedAtMs) > NOT_FOUND_TTL_MS) {
                MEM_CACHE.remove(cacheKey);
            } else {
                return mem;
            }
        }
        if (ctx == null) return null;

        String hash = sha256(cacheKey);
        String raw = dataPrefs(ctx).getString(KEY_LYRICS_PREFIX + hash, null);
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONObject obj = new JSONObject(raw);
            long ts = obj.optLong("ts", 0L);
            if (obj.optBoolean("notFound", false)) {
                if (ts <= 0L || (now - ts) > NOT_FOUND_TTL_MS) {
                    dataPrefs(ctx).edit().remove(KEY_LYRICS_PREFIX + hash).apply();
                    return null;
                }
                LyricsModels.LyricsData nf = new LyricsModels.LyricsData(
                        Collections.emptyList(), "",
                        optStr(obj, "title"), optStr(obj, "artist"), "",
                        true, 0L, LyricsModels.SyncType.STATIC, null, false, ts);
                MEM_CACHE.put(cacheKey, nf);
                return nf;
            }

            List<LyricsModels.Line> lines = decodeLines(obj.optJSONArray("synced"));
            String source = optStr(obj, "source");
            if (source.isEmpty()) source = "Cache";
            boolean modified = obj.has("modified")
                    ? obj.optBoolean("modified", false)
                    : LyricsModels.Source.MANUAL.label.equals(source);

            LyricsModels.SyncType syncType = decodeSyncType(optStr(obj, "syncType"), lines);
            LyricsModels.Attribution attr = decodeAttribution(obj.optJSONObject("attr"));

            LyricsModels.LyricsData data = new LyricsModels.LyricsData(
                    lines,
                    optStr(obj, "plain"),
                    optStr(obj, "title"),
                    optStr(obj, "artist"),
                    source,
                    false,
                    obj.optLong("origDur", 0L),
                    syncType,
                    attr,
                    modified,
                    ts > 0L ? ts : now);
            if (!data.hasContent()) return null;
            MEM_CACHE.put(cacheKey, data);
            return data;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void put(Context ctx, String cacheKey, LyricsModels.LyricsData data) {
        if (cacheKey == null || cacheKey.isEmpty() || data == null) return;
        if (!data.notFound && !data.hasContent()) return;

        MEM_CACHE.put(cacheKey, data);
        if (ctx == null) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("notFound", data.notFound);
            obj.put("ts", data.cachedAtMs > 0L ? data.cachedAtMs : System.currentTimeMillis());
            obj.put("modified", data.userModified);
            obj.put("title", data.matchedTitle);
            obj.put("artist", data.matchedArtist);
            obj.put("source", data.sourceLabel);
            obj.put("plain", data.plainLyrics);
            obj.put("origDur", data.originalDurationMs);
            obj.put("syncType", data.syncType.name());
            obj.put("synced", encodeLines(data.syncedLines));
            if (data.attribution != null && !data.attribution.isEmpty()) {
                obj.put("attr", encodeAttribution(data.attribution));
            }

            String hash = sha256(cacheKey);
            SharedPreferences.Editor ed = dataPrefs(ctx).edit().putString(KEY_LYRICS_PREFIX + hash, obj.toString());
            ROMANIZED_MEM.remove(cacheKey);
            ed.remove(KEY_RO_PREFIX + hash);
            ed.apply();
        } catch (Throwable ignored) {
        }
    }

    public static void clearLyricsEntry(Context ctx, String cacheKey) {
        if (cacheKey == null || cacheKey.isEmpty()) return;
        MEM_CACHE.remove(cacheKey);
        ROMANIZED_MEM.remove(cacheKey);
        if (ctx != null) {
            String hash = sha256(cacheKey);
            dataPrefs(ctx).edit()
                    .remove(KEY_LYRICS_PREFIX + hash)
                    .remove(KEY_RO_PREFIX + hash)
                    .apply();
        }
    }

    public static CacheStats computeStats(Context ctx) {
        if (ctx == null) return new CacheStats(0, 0, 0, 0, 0, 0);
        Map<String, ?> all = dataPrefs(ctx).getAll();
        long lyrBytes = 0L;
        long roBytes = 0L;
        int tracks = 0;
        int modified = 0;
        int notFound = 0;

        for (Map.Entry<String, ?> e : all.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (!(v instanceof String)) continue;
            String s = (String) v;
            long sz = k.getBytes(StandardCharsets.UTF_8).length + s.getBytes(StandardCharsets.UTF_8).length;
            if (k.startsWith(KEY_LYRICS_PREFIX)) {
                lyrBytes += sz;
                try {
                    JSONObject o = new JSONObject(s);
                    if (o.optBoolean("notFound", false)) {
                        notFound++;
                    } else {
                        tracks++;
                        boolean mod = o.has("modified")
                                ? o.optBoolean("modified", false)
                                : LyricsModels.Source.MANUAL.label.equals(optStr(o, "source"));
                        if (mod) modified++;
                    }
                } catch (Throwable ignored) {
                    tracks++;
                }
            } else if (k.startsWith(KEY_RO_PREFIX)) {
                roBytes += sz;
            }
        }
        return new CacheStats(lyrBytes + roBytes, lyrBytes, roBytes, tracks, modified, notFound);
    }

    /** Clears all unmodified lyrics, notFound markers, and their romanizations. Keeps edited/custom lyrics. */
    public static int clearUnmodified(Context ctx) {
        if (ctx == null) return 0;
        SharedPreferences prefs = dataPrefs(ctx);
        Map<String, ?> all = prefs.getAll();
        SharedPreferences.Editor ed = prefs.edit();
        int removed = 0;

        for (Map.Entry<String, ?> e : all.entrySet()) {
            String k = e.getKey();
            if (!k.startsWith(KEY_LYRICS_PREFIX)) continue;
            boolean keep = false;
            Object v = e.getValue();
            if (v instanceof String) {
                try {
                    JSONObject o = new JSONObject((String) v);
                    if (!o.optBoolean("notFound", false)) {
                        keep = o.has("modified")
                                ? o.optBoolean("modified", false)
                                : LyricsModels.Source.MANUAL.label.equals(optStr(o, "source"));
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!keep) {
                String hash = k.substring(KEY_LYRICS_PREFIX.length());
                ed.remove(k);
                ed.remove(KEY_RO_PREFIX + hash);
                removed++;
            }
        }
        ed.apply();
        MEM_CACHE.clear();
        ROMANIZED_MEM.clear();
        return removed;
    }

    public static void clearAll(Context ctx) {
        if (ctx != null) {
            dataPrefs(ctx).edit().clear().apply();
        }
        MEM_CACHE.clear();
        ROMANIZED_MEM.clear();
    }

    public static List<String> getRomanized(Context ctx, String cacheKey, int expectedSize) {
        if (cacheKey == null || cacheKey.isEmpty()) return null;
        List<String> mem = ROMANIZED_MEM.get(cacheKey);
        if (mem != null && (expectedSize <= 0 || mem.size() == expectedSize)) return mem;
        if (ctx == null) return null;

        String raw = dataPrefs(ctx).getString(KEY_RO_PREFIX + sha256(cacheKey), null);
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONArray arr = new JSONArray(raw);
            if (expectedSize > 0 && arr.length() != expectedSize) return null;
            List<String> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                list.add(arr.isNull(i) ? "" : arr.optString(i, ""));
            }
            if (list.isEmpty()) return null;
            ROMANIZED_MEM.put(cacheKey, list);
            return list;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void putRomanized(Context ctx, String cacheKey, List<String> lines) {
        if (cacheKey == null || cacheKey.isEmpty() || lines == null || lines.isEmpty()) return;
        List<String> copy = Collections.unmodifiableList(new ArrayList<>(lines));
        ROMANIZED_MEM.put(cacheKey, copy);
        if (ctx == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (String s : copy) arr.put(s == null ? "" : s);
            dataPrefs(ctx).edit().putString(KEY_RO_PREFIX + sha256(cacheKey), arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static int getOffsetMs(Context ctx, String cacheKey) {
        if (ctx == null || cacheKey == null || cacheKey.isEmpty()) return 0;
        return settingsPrefs(ctx).getInt(KEY_OFFSET_PREFIX + sha256(cacheKey), 0);
    }

    public static void setOffsetMs(Context ctx, String cacheKey, int offsetMs) {
        if (ctx == null || cacheKey == null || cacheKey.isEmpty()) return;
        int clamped = Math.max(-15000, Math.min(15000, offsetMs));
        settingsPrefs(ctx).edit().putInt(KEY_OFFSET_PREFIX + sha256(cacheKey), clamped).apply();
    }

    /**
     * Returns playback speed override (e.g. 0.82f for slowed, 1.25f for speed up, 1.0f for off),
     * or <= 0f for automatic detection.
     */
    public static float getPlaybackSpeedOverride(Context ctx, String cacheKey) {
        if (ctx == null || cacheKey == null || cacheKey.isEmpty()) return -1f;
        String hash = sha256(cacheKey);
        SharedPreferences p = settingsPrefs(ctx);
        if (p.contains(KEY_SPEED_RATIO_PREFIX + hash)) {
            return p.getFloat(KEY_SPEED_RATIO_PREFIX + hash, -1f);
        }
        int legacy = p.getInt(KEY_SPEED_SYNC_PREFIX + hash, -1);
        if (legacy == 0) return 1.0f;
        return -1f;
    }

    public static void setPlaybackSpeedOverride(Context ctx, String cacheKey, float playbackSpeedOrAuto) {
        if (ctx == null || cacheKey == null || cacheKey.isEmpty()) return;
        String hash = sha256(cacheKey);
        SharedPreferences.Editor ed = settingsPrefs(ctx).edit();
        if (playbackSpeedOrAuto <= 0f) {
            ed.remove(KEY_SPEED_RATIO_PREFIX + hash);
            ed.remove(KEY_SPEED_SYNC_PREFIX + hash);
        } else {
            float clamped = Math.max(0.40f, Math.min(2.20f, playbackSpeedOrAuto));
            ed.putFloat(KEY_SPEED_RATIO_PREFIX + hash, clamped);
            ed.putInt(KEY_SPEED_SYNC_PREFIX + hash, Math.abs(clamped - 1.0f) < 0.005f ? 0 : 1);
        }
        ed.apply();
    }

    public static boolean isScrollSeekEnabled(Context ctx) {
        return ctx != null && settingsPrefs(ctx).getBoolean(KEY_SCROLL_SEEK, false);
    }

    public static void setScrollSeekEnabled(Context ctx, boolean enabled) {
        if (ctx != null) settingsPrefs(ctx).edit().putBoolean(KEY_SCROLL_SEEK, enabled).apply();
    }

    private static JSONArray encodeLines(List<LyricsModels.Line> lines) {
        JSONArray arr = new JSONArray();
        if (lines == null) return arr;
        for (LyricsModels.Line ln : lines) {
            try {
                JSONObject item = new JSONObject();
                item.put("t", ln.timeMs);
                if (ln.endTimeMs >= 0L) item.put("e", ln.endTimeMs);
                item.put("s", ln.text);
                if (ln.oppositeAligned) item.put("opp", true);
                if (!ln.transliteratedText.isEmpty()) item.put("tr", ln.transliteratedText);
                if (!ln.syllables.isEmpty()) {
                    item.put("syl", encodeSyllables(ln.syllables));
                }
                if (!ln.backgroundVocals.isEmpty()) {
                    JSONArray bgArr = new JSONArray();
                    for (LyricsModels.BackgroundVocal bg : ln.backgroundVocals) {
                        JSONObject bgObj = new JSONObject();
                        bgObj.put("t", bg.startMs);
                        bgObj.put("e", bg.endMs);
                        bgObj.put("s", bg.text);
                        if (!bg.syllables.isEmpty()) bgObj.put("syl", encodeSyllables(bg.syllables));
                        bgArr.put(bgObj);
                    }
                    item.put("bg", bgArr);
                }
                arr.put(item);
            } catch (Throwable ignored) {
            }
        }
        return arr;
    }

    private static JSONArray encodeSyllables(List<LyricsModels.Syllable> syls) {
        JSONArray arr = new JSONArray();
        for (LyricsModels.Syllable s : syls) {
            try {
                JSONObject o = new JSONObject();
                o.put("x", s.text);
                o.put("t", s.startMs);
                o.put("e", s.endMs);
                if (s.isPartOfWord) o.put("p", true);
                if (!s.transliteratedText.isEmpty()) o.put("tr", s.transliteratedText);
                arr.put(o);
            } catch (Throwable ignored) {
            }
        }
        return arr;
    }

    private static List<LyricsModels.Line> decodeLines(JSONArray arr) {
        List<LyricsModels.Line> lines = new ArrayList<>();
        if (arr == null) return lines;
        for (int i = 0; i < arr.length(); i++) {
            if (arr.isNull(i)) continue;
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            long t = item.optLong("t", 0L);
            long e = item.has("e") ? item.optLong("e", -1L) : -1L;
            String s = optStr(item, "s");
            boolean opp = item.optBoolean("opp", false);
            String tr = optStr(item, "tr");
            List<LyricsModels.Syllable> syls = decodeSyllables(item.optJSONArray("syl"));
            List<LyricsModels.BackgroundVocal> bgs = null;
            JSONArray bgArr = item.optJSONArray("bg");
            if (bgArr != null && bgArr.length() > 0) {
                bgs = new ArrayList<>(bgArr.length());
                for (int j = 0; j < bgArr.length(); j++) {
                    JSONObject b = bgArr.optJSONObject(j);
                    if (b == null) continue;
                    bgs.add(new LyricsModels.BackgroundVocal(
                            b.optLong("t", 0L),
                            b.optLong("e", 0L),
                            optStr(b, "s"),
                            decodeSyllables(b.optJSONArray("syl"))));
                }
            }
            lines.add(new LyricsModels.Line(t, e, s, opp, syls, bgs, tr));
        }
        return lines;
    }

    private static List<LyricsModels.Syllable> decodeSyllables(JSONArray arr) {
        if (arr == null || arr.length() == 0) return null;
        List<LyricsModels.Syllable> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            out.add(new LyricsModels.Syllable(
                    optStr(o, "x"),
                    o.optLong("t", 0L),
                    o.optLong("e", 0L),
                    o.optBoolean("p", false),
                    optStr(o, "tr")));
        }
        return out;
    }

    private static JSONObject encodeAttribution(LyricsModels.Attribution attr) {
        JSONObject o = new JSONObject();
        try {
            o.put("src", attr.providerSource);
            o.put("un", attr.uploaderName);
            o.put("uu", attr.uploaderUrl);
            o.put("mn", attr.makerName);
            o.put("mu", attr.makerUrl);
            if (!attr.songWriters.isEmpty()) {
                JSONArray w = new JSONArray();
                for (String s : attr.songWriters) w.put(s);
                o.put("sw", w);
            }
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static LyricsModels.Attribution decodeAttribution(JSONObject o) {
        if (o == null) return null;
        List<String> writers = new ArrayList<>();
        JSONArray sw = o.optJSONArray("sw");
        if (sw != null) {
            for (int i = 0; i < sw.length(); i++) {
                if (!sw.isNull(i)) {
                    String s = sw.optString(i, "").trim();
                    if (!s.isEmpty()) writers.add(s);
                }
            }
        }
        return new LyricsModels.Attribution(
                optStr(o, "src"),
                optStr(o, "un"),
                optStr(o, "uu"),
                optStr(o, "mn"),
                optStr(o, "mu"),
                writers);
    }

    private static LyricsModels.SyncType decodeSyncType(String raw, List<LyricsModels.Line> lines) {
        if ("SYLLABLE".equals(raw)) return LyricsModels.SyncType.SYLLABLE;
        if ("LINE".equals(raw)) return LyricsModels.SyncType.LINE;
        if ("STATIC".equals(raw)) return LyricsModels.SyncType.STATIC;
        if (lines != null && !lines.isEmpty()) {
            for (LyricsModels.Line ln : lines) {
                if (ln.hasSyllables()) return LyricsModels.SyncType.SYLLABLE;
            }
            return LyricsModels.SyncType.LINE;
        }
        return LyricsModels.SyncType.STATIC;
    }

    private static String optStr(JSONObject o, String k) {
        return (o.has(k) && !o.isNull(k)) ? o.optString(k, "") : "";
    }

    private static SharedPreferences dataPrefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(DATA_PREFS, Context.MODE_PRIVATE);
    }

    private static SharedPreferences settingsPrefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE);
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private LyricsCache() {}
}
