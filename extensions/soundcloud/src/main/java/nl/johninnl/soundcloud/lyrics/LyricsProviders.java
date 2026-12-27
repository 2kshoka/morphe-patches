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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
    private static final long OVERALL_DEADLINE_MS = 10_000L;
    private static final String USER_AGENT = "MorpheSoundCloudLyrics/2.0 (Android)";
    private static final Pattern LRC_TS = Pattern.compile("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]");
    private static final Pattern SINGLE_TS = Pattern.compile("(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?");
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
        if (cached != null) {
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
                } else if (!networkError) {
                    LyricsModels.LyricsData nf = LyricsModels.LyricsData.notFoundMarker(track.title, track.artist);
                    LyricsCache.put(ctx, key, nf);
                    result = nf;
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

    public static void searchManualAsync(
            Context ctx,
            String cacheKey,
            String manualQuery,
            long durationMs,
            Callback cb) {
        if (manualQuery == null || manualQuery.trim().isEmpty() || cb == null) return;
        final String q = manualQuery.trim();
        EXEC.execute(() -> {
            boolean networkError = false;
            LyricsModels.LyricsData best = null;
            try {
                long deadline = android.os.SystemClock.elapsedRealtime() + OVERALL_DEADLINE_MS;
                String[] split = LyricsNormalizer.resolveEffectiveArtistAndTitle("", q);
                String qArtist = split[2].equals("1") ? split[0] : "";
                String qTitle = split[2].equals("1") ? split[1] : q;
                boolean preferBetter = LyricsConfig.get().preferBetterSync;

                boolean anyResponded = false;
                boolean anyErr = false;

                List<LyricsConfig.SourceEntry> sources = LyricsConfig.loadSources();
                for (LyricsConfig.SourceEntry src : sources) {
                    if (!src.enabled) continue;
                    if (android.os.SystemClock.elapsedRealtime() > deadline) break;

                    LyricsModels.LyricsData found = null;
                    boolean err = false;

                    switch (src.type) {
                        case LyricsConfig.TYPE_BUILTIN_SPICY: {
                            SpicyLyricsProvider.Result sr = SpicyLyricsProvider.searchManual(
                                    src, q, qArtist, qTitle, durationMs);
                            found = sr.data;
                            err = sr.networkError;
                            break;
                        }
                        case LyricsConfig.TYPE_BUILTIN_LRCLIB: {
                            HttpResult lr = httpGet("https://lrclib.net/api/search?q=" + enc(q), src.authHeader);
                            err = lr.networkError;
                            found = parseLrclibSearchManual(lr.body, qArtist, qTitle, src.name);
                            break;
                        }
                        case LyricsConfig.TYPE_LRCLIB_COMPAT: {
                            String base = trimSlash(src.url);
                            if (!base.isEmpty()) {
                                HttpResult lr = httpGet(base + "/api/search?q=" + enc(q), src.authHeader);
                                err = lr.networkError;
                                found = parseLrclibSearchManual(lr.body, qArtist, qTitle, src.name);
                            }
                            break;
                        }
                        case LyricsConfig.TYPE_BUILTIN_LYRICALLY: {
                            HttpResult itRes = httpGet(
                                    "https://itunes.apple.com/search?term=" + enc(q) + "&entity=song&limit=3", "");
                            err = itRes.networkError;
                            found = fetchLyricallyManual(itRes.body, qArtist, qTitle);
                            break;
                        }
                        case LyricsConfig.TYPE_JSON_TEMPLATE: {
                            HttpResult jr = queryTemplateSource(src, qArtist, qTitle, q, durationMs);
                            err = jr.networkError;
                            found = parseJsonTemplate(src, jr.body, qArtist, qTitle);
                            break;
                        }
                        case LyricsConfig.TYPE_RAW_LRC: {
                            HttpResult rr = queryTemplateSource(src, qArtist, qTitle, q, durationMs);
                            err = rr.networkError;
                            found = parseRawLrc(src, rr.body, qArtist, qTitle);
                            break;
                        }
                    }

                    if (err) anyErr = true;
                    else anyResponded = true;

                    if (found != null && found.hasContent()) {
                        if (syncRank(found.syncType) > syncRank(best != null ? best.syncType : null)) {
                            best = found;
                        }
                        if (!preferBetter || best.syncType == LyricsModels.SyncType.SYLLABLE) {
                            break;
                        }
                    }
                }

                networkError = !anyResponded && anyErr;
                if (best != null && best.hasContent() && cacheKey != null && !cacheKey.isEmpty()) {
                    LyricsCache.put(ctx, cacheKey, best);
                }
            } catch (Throwable t) {
                networkError = true;
            }
            final LyricsModels.LyricsData res = best;
            final boolean err = networkError;
            MAIN.post(() -> cb.onResult(res, err));
        });
    }

    private static int syncRank(LyricsModels.SyncType t) {
        if (t == null) return 0;
        switch (t) {
            case SYLLABLE: return 3;
            case LINE: return 2;
            case STATIC: return 1;
            default: return 0;
        }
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
        boolean speedModified = LyricsNormalizer.isSpeedModifiedTitle(track.title);
        List<LyricsNormalizer.SearchCandidate> candidates =
                LyricsNormalizer.buildSearchCandidates(track.artist, track.title);
        List<LyricsConfig.SourceEntry> sources = LyricsConfig.loadSources();
        boolean preferBetter = LyricsConfig.get().preferBetterSync;

        boolean anyServerResponded = false;
        boolean anyNetworkError = false;
        LyricsModels.LyricsData best = null;

        for (LyricsConfig.SourceEntry src : sources) {
            if (!src.enabled) continue;
            if (android.os.SystemClock.elapsedRealtime() > deadline) break;

            int maxTries = Math.min(candidates.size(), src.type.equals(LyricsConfig.TYPE_BUILTIN_SPICY) ? 2 : 3);
            for (int i = 0; i < maxTries; i++) {
                if (android.os.SystemClock.elapsedRealtime() > deadline) break;
                LyricsNormalizer.SearchCandidate cand = candidates.get(i);
                LyricsModels.LyricsData candidateRes = null;
                boolean err = false;

                switch (src.type) {
                    case LyricsConfig.TYPE_BUILTIN_SPICY: {
                        SpicyLyricsProvider.Result sr = SpicyLyricsProvider.fetch(
                                src, cand, track.durationMs, speedModified, deadline);
                        candidateRes = sr.data;
                        err = sr.networkError;
                        break;
                    }
                    case LyricsConfig.TYPE_BUILTIN_LRCLIB: {
                        FetchOutcome fo = queryLrclibBase(
                                "https://lrclib.net", LyricsModels.Source.LRCLIB.label, "",
                                cand, track.durationMs, speedModified, deadline);
                        candidateRes = fo.data;
                        err = fo.networkError;
                        break;
                    }
                    case LyricsConfig.TYPE_LRCLIB_COMPAT: {
                        String base = trimSlash(src.url);
                        if (!base.isEmpty()) {
                            FetchOutcome fo = queryLrclibBase(
                                    base, src.name, src.authHeader,
                                    cand, track.durationMs, speedModified, deadline);
                            candidateRes = fo.data;
                            err = fo.networkError;
                        }
                        break;
                    }
                    case LyricsConfig.TYPE_BUILTIN_LYRICALLY: {
                        HttpResult lyRes = queryLyrically(cand, track.durationMs, speedModified);
                        candidateRes = lyRes.data;
                        err = lyRes.networkError;
                        break;
                    }
                    case LyricsConfig.TYPE_JSON_TEMPLATE: {
                        String q = cand.artist.isEmpty() ? cand.title : (cand.artist + " " + cand.title);
                        HttpResult jr = queryTemplateSource(src, cand.artist, cand.title, q, track.durationMs);
                        err = jr.networkError;
                        candidateRes = parseJsonTemplate(src, jr.body, cand.artist, cand.title);
                        break;
                    }
                    case LyricsConfig.TYPE_RAW_LRC: {
                        String q = cand.artist.isEmpty() ? cand.title : (cand.artist + " " + cand.title);
                        HttpResult rr = queryTemplateSource(src, cand.artist, cand.title, q, track.durationMs);
                        err = rr.networkError;
                        candidateRes = parseRawLrc(src, rr.body, cand.artist, cand.title);
                        break;
                    }
                }

                if (err) anyNetworkError = true;
                else anyServerResponded = true;

                if (candidateRes != null && candidateRes.hasContent()) {
                    if (syncRank(candidateRes.syncType) > syncRank(best != null ? best.syncType : null)) {
                        best = candidateRes;
                    }
                    if (!preferBetter || best.syncType == LyricsModels.SyncType.SYLLABLE) {
                        return new FetchOutcome(best, false);
                    }
                    if (best.syncType == LyricsModels.SyncType.LINE) {
                        // Move to next source to see if a syllable source has it
                        break;
                    }
                }
            }
        }

        if (best != null && best.hasContent()) {
            return new FetchOutcome(best, false);
        }
        return new FetchOutcome(null, !anyServerResponded && anyNetworkError);
    }

    // ---------------------------------------------------------------- LRCLIB & Mirrors

    private static FetchOutcome queryLrclibBase(
            String baseUrl,
            String sourceLabel,
            String authHeader,
            LyricsNormalizer.SearchCandidate cand,
            long durationMs,
            boolean speedModified,
            long deadline) {
        boolean anyErr = false;
        boolean anyOk = false;
        LyricsModels.LyricsData plain = null;

        if (!speedModified && !cand.artist.isEmpty() && !cand.title.isEmpty()) {
            StringBuilder url = new StringBuilder(baseUrl)
                    .append("/api/get?track_name=").append(encSafe(cand.title))
                    .append("&artist_name=").append(encSafe(cand.artist));
            if (durationMs > 1000L) {
                url.append("&duration=").append(Math.round(durationMs / 1000.0));
            }
            HttpResult exact = httpGet(url.toString(), authHeader);
            if (exact.networkError) anyErr = true;
            else anyOk = true;
            LyricsModels.LyricsData parsed = parseLrclibObject(
                    exact.body, cand, durationMs, true, false, sourceLabel);
            if (parsed != null) {
                if (parsed.isSynced()) return new FetchOutcome(parsed, false);
                plain = parsed;
            }
        }

        if (android.os.SystemClock.elapsedRealtime() < deadline) {
            String q = cand.artist.isEmpty() ? cand.title : (cand.artist + " " + cand.title);
            HttpResult search = httpGet(baseUrl + "/api/search?q=" + encSafe(q), authHeader);
            if (search.networkError) anyErr = true;
            else anyOk = true;
            LyricsModels.LyricsData bestSearch = parseLrclibArray(
                    search.body, cand, durationMs, speedModified, sourceLabel);
            if (bestSearch != null) {
                if (bestSearch.isSynced()) return new FetchOutcome(bestSearch, false);
                if (plain == null) plain = bestSearch;
            }
        }
        return new FetchOutcome(plain, !anyOk && anyErr);
    }

    private static LyricsModels.LyricsData parseLrclibSearchManual(
            String body, String qArtist, String qTitle, String label) {
        if (body == null || body.isEmpty()) return null;
        LyricsModels.LyricsData plainBest = null;
        try {
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null || obj.optBoolean("instrumental", false)) continue;
                List<LyricsModels.Line> synced = sanitizeSyncedLines(parseLrc(optStr(obj, "syncedLyrics")));
                String plain = optStr(obj, "plainLyrics");
                if (synced.isEmpty() && plain.isEmpty()) continue;
                double durSec = obj.optDouble("duration", 0.0);
                long origDurMs = durSec > 0.0 ? Math.round(durSec * 1000.0) : 0L;
                LyricsModels.LyricsData item = new LyricsModels.LyricsData(
                        synced, plain,
                        firstNonEmpty(optStr(obj, "trackName"), qTitle),
                        firstNonEmpty(optStr(obj, "artistName"), qArtist),
                        label, origDurMs);
                if (item.isSynced()) return item;
                if (plainBest == null) plainBest = item;
            }
        } catch (Throwable ignored) {
        }
        return plainBest;
    }

    private static LyricsModels.LyricsData parseLrclibArray(
            String body, LyricsNormalizer.SearchCandidate cand,
            long durationMs, boolean allowSpeedMismatch, String sourceLabel) {
        if (body == null || body.isEmpty()) return null;
        try {
            JSONArray arr = new JSONArray(body);
            LyricsModels.LyricsData plainBest = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                LyricsModels.LyricsData data = parseLrclibJson(
                        obj, cand, durationMs, false, allowSpeedMismatch, sourceLabel);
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
            String body, LyricsNormalizer.SearchCandidate cand,
            long durationMs, boolean trustedExact, boolean allowSpeedMismatch, String sourceLabel) {
        if (body == null || body.isEmpty()) return null;
        try {
            return parseLrclibJson(new JSONObject(body), cand, durationMs, trustedExact, allowSpeedMismatch, sourceLabel);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static LyricsModels.LyricsData parseLrclibJson(
            JSONObject obj, LyricsNormalizer.SearchCandidate cand,
            long durationMs, boolean trustedExact, boolean allowSpeedMismatch, String sourceLabel) {
        if (obj.optBoolean("instrumental", false)) return null;
        String tName = optStr(obj, "trackName");
        String aName = optStr(obj, "artistName");
        double durSec = obj.optDouble("duration", 0.0);

        if (!LyricsNormalizer.isRelevantMatch(
                cand.artist, cand.title, trustedExact ? 0L : durationMs, aName, tName, durSec, allowSpeedMismatch)) {
            return null;
        }

        List<LyricsModels.Line> synced = sanitizeSyncedLines(parseLrc(optStr(obj, "syncedLyrics")));
        String plain = optStr(obj, "plainLyrics");
        if (synced.isEmpty() && plain.isEmpty()) return null;

        long origDurMs = durSec > 0.0 ? Math.round(durSec * 1000.0) : 0L;
        return new LyricsModels.LyricsData(
                synced, plain,
                tName.isEmpty() ? cand.title : tName,
                aName.isEmpty() ? cand.artist : aName,
                sourceLabel, origDurMs);
    }

    // ---------------------------------------------------------------- Custom Source Templates

    private static HttpResult queryTemplateSource(
            LyricsConfig.SourceEntry src, String artist, String title, String query, long durationMs) {
        if (src.url.trim().isEmpty()) return HttpResult.empty();
        String url = src.url.trim()
                .replace("{artist}", encSafe(artist))
                .replace("{title}", encSafe(title))
                .replace("{query}", encSafe(query))
                .replace("{duration}", String.valueOf(Math.max(0L, Math.round(durationMs / 1000.0))))
                .replace("{duration_ms}", String.valueOf(Math.max(0L, durationMs)));
        return httpGet(url, src.authHeader);
    }

    private static LyricsModels.LyricsData parseJsonTemplate(
            LyricsConfig.SourceEntry src, String body, String artist, String title) {
        if (body == null || body.trim().isEmpty()) return null;
        try {
            String trimmed = body.trim();
            JSONObject obj = trimmed.startsWith("[")
                    ? new JSONArray(trimmed).optJSONObject(0)
                    : new JSONObject(trimmed);
            if (obj == null) return null;

            String syncedRaw = "";
            String plainRaw = "";
            if (!src.syncedField.trim().isEmpty()) {
                syncedRaw = readJsonPath(obj, src.syncedField.trim());
            } else {
                for (String k : new String[]{"syncedLyrics", "lrc", "data.syncedLyrics", "data.lrc"}) {
                    syncedRaw = readJsonPath(obj, k);
                    if (!syncedRaw.isEmpty()) break;
                }
            }
            if (!src.plainField.trim().isEmpty()) {
                plainRaw = readJsonPath(obj, src.plainField.trim());
            } else {
                for (String k : new String[]{"plainLyrics", "lyrics", "data.plainLyrics", "data.lyrics"}) {
                    plainRaw = readJsonPath(obj, k);
                    if (!plainRaw.isEmpty()) break;
                }
            }
            List<LyricsModels.Line> synced = sanitizeSyncedLines(parseLrc(syncedRaw));
            if (synced.isEmpty() && plainRaw.isEmpty()) return null;
            return new LyricsModels.LyricsData(synced, plainRaw, title, artist, src.name, 0L);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static LyricsModels.LyricsData parseRawLrc(
            LyricsConfig.SourceEntry src, String body, String artist, String title) {
        if (body == null || body.trim().isEmpty()) return null;
        List<LyricsModels.Line> synced = sanitizeSyncedLines(parseLrc(body));
        if (!synced.isEmpty()) {
            return new LyricsModels.LyricsData(synced, "", title, artist, src.name, 0L);
        }
        return new LyricsModels.LyricsData(Collections.emptyList(), body.trim(), title, artist, src.name, 0L);
    }

    private static String readJsonPath(JSONObject root, String path) {
        String[] parts = path.split("\\.");
        Object cur = root;
        for (int i = 0; i < parts.length; i++) {
            String key = parts[i].trim();
            if (key.isEmpty()) return "";
            if (cur instanceof JSONObject) {
                JSONObject o = (JSONObject) cur;
                if (!o.has(key) || o.isNull(key)) return "";
                cur = o.opt(key);
            } else if (cur instanceof JSONArray) {
                try {
                    int idx = Integer.parseInt(key);
                    JSONArray a = (JSONArray) cur;
                    if (idx < 0 || idx >= a.length() || a.isNull(idx)) return "";
                    cur = a.opt(idx);
                } catch (NumberFormatException ignored) {
                    return "";
                }
            } else {
                return "";
            }
        }
        return cur instanceof String ? ((String) cur).trim() : "";
    }

    // ---------------------------------------------------------------- Lyrically (iTunes ID + Paxsenix)

    private static LyricsModels.LyricsData fetchLyricallyManual(String itunesBody, String qArtist, String qTitle) {
        if (itunesBody == null || itunesBody.isEmpty()) return null;
        try {
            JSONArray resArr = new JSONObject(itunesBody).optJSONArray("results");
            if (resArr == null || resArr.length() == 0) return null;
            JSONObject item = resArr.optJSONObject(0);
            long id = item != null ? item.optLong("trackId", 0L) : 0L;
            long origDurMs = item != null ? item.optLong("trackTimeMillis", 0L) : 0L;
            if (id <= 0L) return null;
            return fetchLyricallyById(
                    String.valueOf(id),
                    firstNonEmpty(optStr(item, "trackName"), qTitle),
                    firstNonEmpty(optStr(item, "artistName"), qArtist),
                    origDurMs);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static HttpResult queryLyrically(
            LyricsNormalizer.SearchCandidate cand, long durationMs, boolean allowSpeedMismatch) {
        try {
            String term = cand.artist.isEmpty() ? cand.title : (cand.artist + " " + cand.title);
            HttpResult itunesRes = httpGet(
                    "https://itunes.apple.com/search?term=" + encSafe(term) + "&entity=song&limit=5", "");
            if (itunesRes.networkError) return HttpResult.error();
            if (itunesRes.body == null || itunesRes.body.isEmpty()) return HttpResult.empty();

            JSONArray results = new JSONObject(itunesRes.body).optJSONArray("results");
            if (results == null || results.length() == 0) return HttpResult.empty();

            String bestId = null;
            String bestTitle = cand.title;
            String bestArtist = cand.artist;
            long bestOrigDurMs = 0L;
            for (int i = 0; i < results.length(); i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                long idNum = item.optLong("trackId", 0L);
                if (idNum <= 0L) continue;
                String name = optStr(item, "trackName");
                String artist = optStr(item, "artistName");
                long durMs = item.optLong("trackTimeMillis", 0L);
                if (LyricsNormalizer.isRelevantMatch(
                        cand.artist, cand.title, durationMs, artist, name, durMs / 1000.0, allowSpeedMismatch)) {
                    bestId = String.valueOf(idNum);
                    if (!name.isEmpty()) bestTitle = name;
                    if (!artist.isEmpty()) bestArtist = artist;
                    bestOrigDurMs = durMs;
                    break;
                }
            }
            if (bestId == null) return HttpResult.empty();

            LyricsModels.LyricsData data = fetchLyricallyById(bestId, bestTitle, bestArtist, bestOrigDurMs);
            if (data == null || !data.hasContent()) return HttpResult.empty();
            return new HttpResult(200, null, false, data);
        } catch (Throwable t) {
            return HttpResult.empty();
        }
    }

    private static LyricsModels.LyricsData fetchLyricallyById(
            String id, String bestTitle, String bestArtist, long origDurMs) {
        try {
            HttpResult lyrRes = httpGet("https://lyrics.paxsenix.org/apple-music/lyrics?id=" + encSafe(id), "");
            if (lyrRes.networkError || lyrRes.body == null || lyrRes.body.isEmpty()) return null;

            JSONObject root = new JSONObject(lyrRes.body);
            List<LyricsModels.Line> lines = new ArrayList<>();
            StringBuilder plain = new StringBuilder();

            JSONArray content = root.optJSONArray("content");
            if (content != null) {
                for (int i = 0; i < content.length(); i++) {
                    JSONObject row = content.optJSONObject(i);
                    if (row == null) continue;
                    String lineText = extractLyricallyText(row);
                    if (lineText.isEmpty()) continue;
                    if (plain.length() > 0) plain.append('\n');
                    plain.append(lineText);

                    long ts = extractLyricallyTimestampMs(row);
                    if (ts >= 0L) {
                        lines.add(new LyricsModels.Line(ts, lineText));
                    }
                }
            }

            if (lines.isEmpty()) {
                String rawLrc = firstNonEmpty(optStr(root, "lrc"), optStr(root, "syncedLyrics"));
                if (!rawLrc.isEmpty()) lines = parseLrc(rawLrc);
            }
            if (plain.length() == 0) {
                String rawPlain = firstNonEmpty(optStr(root, "plain"), optStr(root, "lyrics"));
                if (!rawPlain.isEmpty()) plain.append(rawPlain);
            }

            lines = sanitizeSyncedLines(lines);
            if (lines.isEmpty() && plain.length() == 0) return null;
            Collections.sort(lines, Comparator.comparingLong(a -> a.timeMs));

            return new LyricsModels.LyricsData(
                    lines, plain.toString().trim(), bestTitle, bestArtist,
                    LyricsModels.Source.LYRICALLY.label, origDurMs);
        } catch (Throwable t) {
            return null;
        }
    }

    private static long extractLyricallyTimestampMs(JSONObject row) {
        long ts = parseFlexibleTimestamp(row.opt("timestamp"));
        if (ts > 0L) return ts;
        long st = parseFlexibleTimestamp(row.opt("startTime"));
        if (st > 0L) return st;
        long bg = parseFlexibleTimestamp(row.opt("begin"));
        if (bg > 0L) return bg;

        Object textObj = row.opt("text");
        if (textObj instanceof JSONArray) {
            JSONArray words = (JSONArray) textObj;
            for (int i = 0; i < words.length(); i++) {
                JSONObject w = words.optJSONObject(i);
                if (w != null) {
                    long wt = parseFlexibleTimestamp(w.opt("timestamp"));
                    if (wt > 0L) return wt;
                }
            }
        }
        return ts == 0L ? 0L : -1L;
    }

    private static long parseFlexibleTimestamp(Object val) {
        if (val == null || val == JSONObject.NULL) return -1L;
        if (val instanceof Number) return ((Number) val).longValue();
        if (val instanceof String) {
            String s = ((String) val).trim();
            if (s.isEmpty()) return -1L;
            try {
                if (s.indexOf(':') < 0) return Math.round(Double.parseDouble(s));
            } catch (Throwable ignored) {
            }
            Matcher m = SINGLE_TS.matcher(s);
            if (m.find()) {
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
                    return mins * 60_000L + secs * 1000L + ms;
                } catch (Throwable ignored) {
                }
            }
        }
        return -1L;
    }

    private static List<LyricsModels.Line> sanitizeSyncedLines(List<LyricsModels.Line> lines) {
        if (lines == null || lines.size() < 3) return Collections.emptyList();
        Set<Long> nonZeroTimes = new HashSet<>();
        for (LyricsModels.Line ln : lines) {
            if (ln.timeMs > 0L) nonZeroTimes.add(ln.timeMs);
        }
        if (nonZeroTimes.size() < 2) return Collections.emptyList();
        return lines;
    }

    private static String extractLyricallyText(JSONObject row) {
        Object textObj = row.opt("text");
        if (textObj instanceof String) return ((String) textObj).trim();
        if (textObj instanceof JSONArray) {
            JSONArray words = (JSONArray) textObj;
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < words.length(); j++) {
                JSONObject w = words.optJSONObject(j);
                if (w != null) {
                    String part = optStr(w, "text");
                    if (!part.isEmpty()) sb.append(part);
                    if (!w.optBoolean("part", false) && !part.endsWith(" ")) sb.append(' ');
                }
            }
            return sb.toString().trim();
        }
        return "";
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
            for (long t : stamps) out.add(new LyricsModels.Line(t, text));
        }
        Collections.sort(out, Comparator.comparingLong(a -> a.timeMs));
        return out;
    }

    private static String trimSlash(String s) {
        if (s == null) return "";
        String t = s.trim();
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }

    private static String optStr(JSONObject o, String k) {
        return (o.has(k) && !o.isNull(k)) ? o.optString(k, "").trim() : "";
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static String encSafe(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Throwable ignored) {
            return s == null ? "" : s;
        }
    }

    private static HttpResult httpGet(String urlStr, String authHeader) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            if (authHeader != null && !authHeader.trim().isEmpty()) {
                String h = authHeader.trim();
                int colon = h.indexOf(':');
                if (colon > 0 && !h.toLowerCase(Locale.ROOT).startsWith("bearer ")) {
                    conn.setRequestProperty(h.substring(0, colon).trim(), h.substring(colon + 1).trim());
                } else {
                    conn.setRequestProperty("Authorization", h.startsWith("Bearer ") ? h : ("Bearer " + h));
                }
            }
            int code = conn.getResponseCode();
            if (code == 404 || code == 204) return HttpResult.empty();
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
