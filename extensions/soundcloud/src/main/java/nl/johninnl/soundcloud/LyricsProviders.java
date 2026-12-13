package nl.johninnl.soundcloud.lyrics;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LyricsProviders {

    public interface Callback {
        void onResult(LyricsModels.LyricsData data, boolean fromNetworkError);
    }

    private static final int TIMEOUT_MS = 3500;
    private static final long OVERALL_DEADLINE_MS = 8500L;
    private static final String USER_AGENT = "MorpheSoundCloudLyrics/1.0 (Android)";
    private static final Pattern LRC_TS = Pattern.compile("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]");
    private static final Pattern INLINE_WORD_TAG = Pattern.compile("<\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?>");

    private static final ExecutorService EXEC = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "morphe-lyrics-net");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, List<Callback>> IN_FLIGHT = new ConcurrentHashMap<>();

    public static void fetchAsync(Context ctx, LyricsModels.TrackInfo track, Callback cb) {
        if (track == null || !track.isValid() || cb == null) return;
        final String key = LyricsNormalizer.buildCacheKey(track.artist, track.title);

        LyricsModels.LyricsData cached = LyricsCache.get(ctx, key);
        if (cached != null && cached.hasContent()) {
            MAIN.post(() -> cb.onResult(cached, false));
            return;
        }

        synchronized (IN_FLIGHT) {
            List<Callback> waiters = IN_FLIGHT.get(key);
            if (waiters != null) {
                waiters.add(cb);
                return;
            }
            List<Callback> list = new ArrayList<>();
            list.add(cb);
            IN_FLIGHT.put(key, list);
        }

        EXEC.execute(() -> {
            boolean networkError = false;
            LyricsModels.LyricsData result = null;
            try {
                FetchOutcome outcome = fetchFromSources(track);
                result = outcome.data;
                networkError = outcome.networkError;
                if (result != null && result.hasContent()) {
                    LyricsCache.put(ctx, key, result);
                }
            } catch (Throwable t) {
                networkError = true;
            }

            List<Callback> notifyList;
            synchronized (IN_FLIGHT) {
                notifyList = IN_FLIGHT.remove(key);
            }
            if (notifyList != null) {
                final LyricsModels.LyricsData finalRes = result;
                final boolean finalErr = networkError;
                MAIN.post(() -> {
                    for (Callback c : notifyList) {
                        c.onResult(finalRes, finalErr);
                    }
                });
            }
        });
    }

    private static final class FetchOutcome {
        final LyricsModels.LyricsData data;
        final boolean networkError;

        FetchOutcome(LyricsModels.LyricsData data, boolean networkError) {
            this.data = data;
            this.networkError = networkError;
        }
    }

    private static FetchOutcome fetchFromSources(LyricsModels.TrackInfo track) {
        long deadline = android.os.SystemClock.elapsedRealtime() + OVERALL_DEADLINE_MS;
        List<LyricsNormalizer.SearchCandidate> candidates =
                LyricsNormalizer.buildSearchCandidates(track.artist, track.title);

        boolean anyServerResponded = false;
        boolean anyNetworkError = false;
        LyricsModels.LyricsData plainFallback = null;

        // Primary: LRCLIB
        int lrclibTries = Math.min(candidates.size(), 3);
        for (int i = 0; i < lrclibTries; i++) {
            if (android.os.SystemClock.elapsedRealtime() > deadline) break;
            LyricsNormalizer.SearchCandidate cand = candidates.get(i);

            HttpResult exact = queryLrclibGet(cand, track.durationMs);
            if (exact.networkError) anyNetworkError = true;
            else anyServerResponded = true;

            LyricsModels.LyricsData parsed = parseLrclibObject(exact.body, track.artist, cand, track.durationMs, true);
            if (parsed != null) {
                if (parsed.isSynced()) return new FetchOutcome(parsed, false);
                if (plainFallback == null) plainFallback = parsed;
            }

            if (android.os.SystemClock.elapsedRealtime() > deadline) break;
            HttpResult search = queryLrclibSearch(cand);
            if (search.networkError) anyNetworkError = true;
            else anyServerResponded = true;

            LyricsModels.LyricsData bestSearch = parseLrclibArray(search.body, track.artist, cand, track.durationMs);
            if (bestSearch != null) {
                if (bestSearch.isSynced()) return new FetchOutcome(bestSearch, false);
                if (plainFallback == null) plainFallback = bestSearch;
            }
        }

        // Secondary: Lyrically (Paxsenix Apple Music API)
        int lyrTries = Math.min(candidates.size(), 2);
        for (int i = 0; i < lyrTries; i++) {
            if (android.os.SystemClock.elapsedRealtime() > deadline) break;
            LyricsNormalizer.SearchCandidate cand = candidates.get(i);
            HttpResult lyRes = queryLyrically(track.artist, cand, track.durationMs);
            if (lyRes.networkError) anyNetworkError = true;
            else anyServerResponded = true;

            if (lyRes.data != null && lyRes.data.hasContent()) {
                if (lyRes.data.isSynced()) return new FetchOutcome(lyRes.data, false);
                if (plainFallback == null) plainFallback = lyRes.data;
            }
        }

        if (plainFallback != null) {
            return new FetchOutcome(plainFallback, false);
        }

        // Tertiary plain-lyrics fallback: Lyrics.ovh
        for (LyricsNormalizer.SearchCandidate cand : candidates) {
            if (cand.artist.isEmpty()) continue;
            if (android.os.SystemClock.elapsedRealtime() > deadline) break;
            HttpResult ovh = queryLyricsOvh(cand);
            if (ovh.networkError) anyNetworkError = true;
            else anyServerResponded = true;

            if (ovh.data != null && ovh.data.hasContent()) {
                return new FetchOutcome(ovh.data, false);
            }
            break; // try primary artist+title only to stay well under deadline
        }

        // Report network error ONLY if NO source responded at all (e.g. offline / DNS fail / timeout on all).
        boolean onlyNetworkFailure = !anyServerResponded && anyNetworkError;
        return new FetchOutcome(null, onlyNetworkFailure);
    }

    // ---------------------------------------------------------------- LRCLIB

    private static HttpResult queryLrclibGet(LyricsNormalizer.SearchCandidate cand, long durationMs) {
        if (cand.artist.isEmpty() || cand.title.isEmpty()) return HttpResult.empty();
        try {
            StringBuilder url = new StringBuilder("https://lrclib.net/api/get?track_name=")
                    .append(enc(cand.title))
                    .append("&artist_name=").append(enc(cand.artist));
            if (durationMs > 1000L) {
                url.append("&duration=").append(Math.round(durationMs / 1000.0));
            }
            return httpGet(url.toString());
        } catch (Throwable t) {
            return HttpResult.error();
        }
    }

    private static HttpResult queryLrclibSearch(LyricsNormalizer.SearchCandidate cand) {
        if (cand.title.isEmpty()) return HttpResult.empty();
        try {
            String q = cand.artist.isEmpty() ? cand.title : (cand.artist + " " + cand.title);
            return httpGet("https://lrclib.net/api/search?q=" + enc(q));
        } catch (Throwable t) {
            return HttpResult.error();
        }
    }

    private static LyricsModels.LyricsData parseLrclibArray(
            String body, String origArtist, LyricsNormalizer.SearchCandidate cand, long durationMs) {
        if (body == null || body.isEmpty()) return null;
        try {
            JSONArray arr = new JSONArray(body);
            LyricsModels.LyricsData plainBest = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                LyricsModels.LyricsData data = parseLrclibJson(obj, origArtist, cand, durationMs, false);
                if (data == null) continue;
                if (data.isSynced()) return data;
                if (plainBest == null) plainBest = data;
            }
            return plainBest;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static LyricsModels.LyricsData parseLrclibObject(
            String body, String origArtist, LyricsNormalizer.SearchCandidate cand, long durationMs, boolean trustedExact) {
        if (body == null || body.isEmpty()) return null;
        try {
            return parseLrclibJson(new JSONObject(body), origArtist, cand, durationMs, trustedExact);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static LyricsModels.LyricsData parseLrclibJson(
            JSONObject obj, String origArtist, LyricsNormalizer.SearchCandidate cand, long durationMs, boolean trustedExact) {
        if (obj.optBoolean("instrumental", false)) return null;
        String tName = obj.optString("trackName", "");
        String aName = obj.optString("artistName", "");
        double durSec = obj.optDouble("duration", 0.0);

        String checkArtist = cand.artist.isEmpty() ? "" : origArtist;
        if (!trustedExact && !LyricsNormalizer.isRelevantMatch(checkArtist, cand.title, durationMs, aName, tName, durSec)) {
            return null;
        }

        List<LyricsModels.Line> synced = parseLrc(obj.optString("syncedLyrics", ""));
        String plain = obj.optString("plainLyrics", "").trim();
        // Reject malformed 1-2 line credit-only LRC if plain lyrics exist or let plain serve as fallback
        if (synced.size() < 3) synced = Collections.emptyList();
        if (synced.isEmpty() && plain.isEmpty()) return null;

        return new LyricsModels.LyricsData(
                synced,
                plain,
                tName.isEmpty() ? cand.title : tName,
                aName.isEmpty() ? cand.artist : aName,
                LyricsModels.Source.LRCLIB.label);
    }

    // ---------------------------------------------------------------- Lyrically (Paxsenix Apple Music)

    private static HttpResult queryLyrically(String origArtist, LyricsNormalizer.SearchCandidate cand, long durationMs) {
        try {
            String q = cand.artist.isEmpty() ? cand.title : (cand.artist + " " + cand.title);
            HttpResult searchRes = httpGet("https://lyrics.paxsenix.org/apple-music/search?q=" + enc(q));
            if (searchRes.networkError) return HttpResult.error();
            if (searchRes.body == null || searchRes.body.isEmpty()) return HttpResult.empty();

            JSONArray arr = new JSONArray(searchRes.body);
            String bestId = null;
            String bestTitle = cand.title;
            String bestArtist = cand.artist;
            String checkArtist = cand.artist.isEmpty() ? "" : origArtist;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id", "");
                String name = item.optString("songName", item.optString("trackName", item.optString("name", "")));
                String artist = item.optString("artistName", "");
                double durMs = item.optDouble("duration", 0.0);
                double durSec = durMs > 1000.0 ? durMs / 1000.0 : durMs;
                if (!id.isEmpty() && LyricsNormalizer.isRelevantMatch(checkArtist, cand.title, durationMs, artist, name, durSec)) {
                    bestId = id;
                    if (!name.isEmpty()) bestTitle = name;
                    if (!artist.isEmpty()) bestArtist = artist;
                    break;
                }
            }
            if (bestId == null) return HttpResult.empty();

            HttpResult lyrRes = httpGet("https://lyrics.paxsenix.org/apple-music/lyrics?id=" + enc(bestId));
            if (lyrRes.networkError) return HttpResult.error();
            if (lyrRes.body == null || lyrRes.body.isEmpty()) return HttpResult.empty();

            JSONObject root = new JSONObject(lyrRes.body);
            List<LyricsModels.Line> lines = new ArrayList<>();
            StringBuilder plain = new StringBuilder();

            JSONArray content = root.optJSONArray("content");
            if (content != null) {
                for (int i = 0; i < content.length(); i++) {
                    JSONObject row = content.optJSONObject(i);
                    if (row == null) continue;
                    long ts = row.optLong("timestamp", -1L);
                    String lineText = extractLyricallyText(row);
                    if (lineText.isEmpty()) continue;
                    if (plain.length() > 0) plain.append('\n');
                    plain.append(lineText);
                    if (ts >= 0L) {
                        lines.add(new LyricsModels.Line(ts, lineText));
                    }
                }
            }

            if (lines.isEmpty()) {
                String rawLrc = root.optString("lrc", root.optString("syncedLyrics", ""));
                if (!rawLrc.isEmpty()) lines = parseLrc(rawLrc);
            }
            if (plain.length() == 0) {
                String rawPlain = root.optString("plain", root.optString("lyrics", "")).trim();
                if (!rawPlain.isEmpty()) plain.append(rawPlain);
            }

            if (lines.size() < 3) lines = Collections.emptyList();
            if (lines.isEmpty() && plain.length() == 0) return HttpResult.empty();
            Collections.sort(lines, Comparator.comparingLong(a -> a.timeMs));

            LyricsModels.LyricsData data = new LyricsModels.LyricsData(
                    lines,
                    plain.toString().trim(),
                    bestTitle,
                    bestArtist,
                    LyricsModels.Source.LYRICALLY.label);
            return new HttpResult(200, null, false, data);
        } catch (Throwable t) {
            return HttpResult.empty();
        }
    }

    private static String extractLyricallyText(JSONObject row) {
        Object textObj = row.opt("text");
        if (textObj instanceof String) {
            return ((String) textObj).trim();
        }
        if (textObj instanceof JSONArray) {
            JSONArray words = (JSONArray) textObj;
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < words.length(); j++) {
                JSONObject w = words.optJSONObject(j);
                if (w != null) {
                    String part = w.optString("text", "");
                    if (!part.isEmpty()) sb.append(part);
                    if (!w.optBoolean("part", false) && !part.endsWith(" ")) sb.append(' ');
                }
            }
            return sb.toString().trim();
        }
        return "";
    }

    // ---------------------------------------------------------------- Lyrics.ovh (Plain fallback)

    private static HttpResult queryLyricsOvh(LyricsNormalizer.SearchCandidate cand) {
        try {
            String url = "https://api.lyrics.ovh/v1/"
                    + enc(cand.artist).replace("+", "%20") + "/"
                    + enc(cand.title).replace("+", "%20");
            HttpResult res = httpGet(url);
            if (res.networkError) return HttpResult.error();
            if (res.body == null || res.body.isEmpty()) return HttpResult.empty();
            JSONObject obj = new JSONObject(res.body);
            String lyrics = obj.optString("lyrics", "").trim();
            if (lyrics.isEmpty()) return HttpResult.empty();
            LyricsModels.LyricsData data = new LyricsModels.LyricsData(
                    Collections.emptyList(),
                    lyrics,
                    cand.title,
                    cand.artist,
                    LyricsModels.Source.LYRICS_OVH.label);
            return new HttpResult(200, null, false, data);
        } catch (Throwable t) {
            return HttpResult.empty();
        }
    }

    // ---------------------------------------------------------------- LRC Parser & HTTP

    public static List<LyricsModels.Line> parseLrc(String lrc) {
        List<LyricsModels.Line> out = new ArrayList<>();
        if (lrc == null || lrc.trim().isEmpty()) return out;
        String cleanedLrc = lrc.replace("\uFEFF", "");
        String[] rows = cleanedLrc.split("\\r?\\n");
        for (String row : rows) {
            String trimmed = row.trim();
            if (!trimmed.startsWith("[")) continue;
            Matcher m = LRC_TS.matcher(trimmed);
            List<Long> stamps = new ArrayList<>();
            int pos = 0;
            while (pos < trimmed.length()) {
                // Allow optional whitespace between chained tags like "[00:12.00] [00:45.00] Text"
                while (pos < trimmed.length() && Character.isWhitespace(trimmed.charAt(pos))) pos++;
                if (pos >= trimmed.length() || trimmed.charAt(pos) != '[') break;
                m.region(pos, trimmed.length());
                if (!m.lookingAt()) break;
                try {
                    long mins = Long.parseLong(m.group(1));
                    long secs = Long.parseLong(m.group(2));
                    String frac = m.group(3);
                    long ms = 0L;
                    if (frac != null) {
                        if (frac.length() == 1) ms = Long.parseLong(frac) * 100L;
                        else if (frac.length() == 2) ms = Long.parseLong(frac) * 10L;
                        else ms = Long.parseLong(frac.substring(0, 3));
                    }
                    stamps.add(mins * 60_000L + secs * 1000L + ms);
                    pos = m.end();
                } catch (Throwable ignored) {
                    break;
                }
            }
            if (stamps.isEmpty()) continue;
            String text = INLINE_WORD_TAG.matcher(trimmed.substring(pos)).replaceAll("").trim();
            if (text.isEmpty()) continue;
            for (long t : stamps) {
                out.add(new LyricsModels.Line(t, text));
            }
        }
        Collections.sort(out, Comparator.comparingLong(a -> a.timeMs));
        return out;
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static HttpResult httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code == 404) return HttpResult.empty();
            if (code < 200 || code >= 300) return HttpResult.error();

            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
            return new HttpResult(code, sb.toString().trim(), false, null);
        } catch (Throwable t) {
            return HttpResult.error();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static final class HttpResult {
        final int code;
        final String body;
        final boolean networkError;
        final LyricsModels.LyricsData data;

        HttpResult(int code, String body, boolean networkError, LyricsModels.LyricsData data) {
            this.code = code;
            this.body = body;
            this.networkError = networkError;
            this.data = data;
        }

        static HttpResult empty() {
            return new HttpResult(404, null, false, null);
        }

        static HttpResult error() {
            return new HttpResult(0, null, true, null);
        }
    }

    private LyricsProviders() {}
}