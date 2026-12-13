package nl.johninnl.soundcloud.lyrics;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class LyricsCache {

    private static final String DIR_NAME = "morphe_sc_lyrics_cache";
    private static final String PREFS_NAME = "morphe_sc_lyrics_prefs";
    private static final String KEY_OFFSET_PREFIX = "offset_";
    private static final String KEY_SCROLL_SEEK = "scroll_seek_enabled";

    private static final Map<String, LyricsModels.LyricsData> MEM_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, LyricsModels.LyricsData>(48, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, LyricsModels.LyricsData> eldest) {
                    return size() > 64;
                }
            });

    public static LyricsModels.LyricsData get(Context ctx, String cacheKey) {
        if (cacheKey == null || cacheKey.isEmpty()) return null;
        LyricsModels.LyricsData mem = MEM_CACHE.get(cacheKey);
        if (mem != null) return mem;
        if (ctx == null) return null;

        File file = cacheFile(ctx, cacheKey);
        if (!file.isFile()) return null;
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0) baos.write(buf, 0, n);
            JSONObject obj = new JSONObject(baos.toString("UTF-8"));
            List<LyricsModels.Line> lines = new ArrayList<>();
            JSONArray arr = obj.optJSONArray("synced");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item != null) {
                        lines.add(new LyricsModels.Line(item.optLong("t", 0L), item.optString("s", "")));
                    }
                }
            }
            LyricsModels.LyricsData data = new LyricsModels.LyricsData(
                    lines,
                    obj.optString("plain", ""),
                    obj.optString("title", ""),
                    obj.optString("artist", ""),
                    obj.optString("source", "Cache"));
            if (!data.hasContent()) return null;
            MEM_CACHE.put(cacheKey, data);
            return data;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void put(Context ctx, String cacheKey, LyricsModels.LyricsData data) {
        if (cacheKey == null || cacheKey.isEmpty() || data == null || !data.hasContent()) return;
        MEM_CACHE.put(cacheKey, data);
        if (ctx == null) return;
        try {
            File file = cacheFile(ctx, cacheKey);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            JSONObject obj = new JSONObject();
            obj.put("title", data.matchedTitle);
            obj.put("artist", data.matchedArtist);
            obj.put("source", data.sourceLabel);
            obj.put("plain", data.plainLyrics);
            JSONArray arr = new JSONArray();
            for (LyricsModels.Line ln : data.syncedLines) {
                JSONObject item = new JSONObject();
                item.put("t", ln.timeMs);
                item.put("s", ln.text);
                arr.put(item);
            }
            obj.put("synced", arr);

            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(obj.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    public static int getOffsetMs(Context ctx, String cacheKey) {
        if (ctx == null || cacheKey == null || cacheKey.isEmpty()) return 0;
        return prefs(ctx).getInt(KEY_OFFSET_PREFIX + sha256(cacheKey), 0);
    }

    public static void setOffsetMs(Context ctx, String cacheKey, int offsetMs) {
        if (ctx == null || cacheKey == null || cacheKey.isEmpty()) return;
        int clamped = Math.max(-10000, Math.min(10000, offsetMs));
        prefs(ctx).edit().putInt(KEY_OFFSET_PREFIX + sha256(cacheKey), clamped).apply();
    }

    public static boolean isScrollSeekEnabled(Context ctx) {
        return ctx != null && prefs(ctx).getBoolean(KEY_SCROLL_SEEK, false);
    }

    public static void setScrollSeekEnabled(Context ctx, boolean enabled) {
        if (ctx != null) prefs(ctx).edit().putBoolean(KEY_SCROLL_SEEK, enabled).apply();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static File cacheFile(Context ctx, String cacheKey) {
        return new File(new File(ctx.getApplicationContext().getFilesDir(), DIR_NAME), sha256(cacheKey) + ".json");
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
