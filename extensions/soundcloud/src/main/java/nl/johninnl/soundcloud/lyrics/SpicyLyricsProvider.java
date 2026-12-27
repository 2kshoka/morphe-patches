package nl.johninnl.soundcloud.lyrics;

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

/**
 * Integrates Spicy Lyrics API v1 (/v1/tracks/search + /v1/lyrics/{id}).
 * Insert your sl_sk_... key into BUILTIN_API_KEY for out-of-the-box usage.
 */
final class SpicyLyricsProvider {

    // Впишите сюда ваш ключ sl_sk_... чтобы работало из коробки без ввода в настройках.
    static final String BUILTIN_API_KEY = "";

    private static final String DEFAULT_BASE_URL = "https://api.spicylyrics.org";
    private static final int TIMEOUT_MS = 4000;
    private static final String USER_AGENT = "MorpheSoundCloudLyrics/2.0 (Android)";

    private SpicyLyricsProvider() {}

    static final class Result {
        final LyricsModels.LyricsData data;
        final boolean networkError;

        Result(LyricsModels.LyricsData data, boolean networkError) {
            this.data = data;
            this.networkError = networkError;
        }
    }

    static Result fetch(
            LyricsConfig.SourceEntry src,
            LyricsNormalizer.SearchCandidate cand,
            long durationMs,
            boolean allowSpeedMismatch,
            long deadlineMs) {
        String apiKey = resolveApiKey(src);
        if (apiKey.isEmpty()) {
            return new Result(null, false);
        }
        String baseUrl = normalizeBaseUrl(src != null ? src.url : "");
        if (cand == null || cand.title.isEmpty()) {
            return new Result(null, false);
        }

        // 1. Search Spotify / platform ID via /v1/tracks/search
        StringBuilder searchUrl = new StringBuilder(baseUrl)
                .append("/v1/tracks/search?title=").append(enc(cand.title));
        if (!cand.artist.isEmpty()) {
            searchUrl.append("&artist=").append(enc(cand.artist));
        }
        if (durationMs > 1000L && !allowSpeedMismatch) {
            searchUrl.append("&duration=").append(Math.round(durationMs / 100.0) / 10.0);
        }

        HttpResp searchResp = httpGet(searchUrl.toString(), apiKey);
        if (searchResp.networkError) return new Result(null, true);
        if (searchResp.body == null || searchResp.body.isEmpty()) return new Result(null, false);

        MatchInfo match = pickBestSearchMatch(searchResp.body, cand, durationMs, allowSpeedMismatch);
        if (match == null || match.id.isEmpty()) {
            return new Result(null, false);
        }
        if (android.os.SystemClock.elapsedRealtime() > deadlineMs) {
            return new Result(null, false);
        }

        // 2. Fetch lyrics by matched Spotify ID (preferred)
        HttpResp lyrResp = httpGet(baseUrl + "/v1/lyrics/" + enc(match.id), apiKey);
        if (lyrResp.networkError) return new Result(null, true);
        if (lyrResp.body == null || lyrResp.body.isEmpty()) return new Result(null, false);

        LyricsModels.LyricsData parsed = parseLyricsResponse(lyrResp.body, match, cand);
        return new Result(parsed, false);
    }

    static Result searchManual(LyricsConfig.SourceEntry src, String query, String qArtist, String qTitle, long durationMs) {
        String apiKey = resolveApiKey(src);
        if (apiKey.isEmpty() || query == null || query.trim().isEmpty()) {
            return new Result(null, false);
        }
        String baseUrl = normalizeBaseUrl(src != null ? src.url : "");
        String url = baseUrl + "/v1/tracks/search?q=" + enc(query.trim());
        HttpResp searchResp = httpGet(url, apiKey);
        if (searchResp.networkError) return new Result(null, true);
        if (searchResp.body == null || searchResp.body.isEmpty()) return new Result(null, false);

        MatchInfo match = pickFirstSearchMatch(searchResp.body, qArtist, qTitle, durationMs);
        if (match == null || match.id.isEmpty()) return new Result(null, false);

        HttpResp lyrResp = httpGet(baseUrl + "/v1/lyrics/" + enc(match.id), apiKey);
        if (lyrResp.networkError) return new Result(null, true);
        if (lyrResp.body == null || lyrResp.body.isEmpty()) return new Result(null, false);

        LyricsModels.LyricsData parsed = parseLyricsResponse(
                lyrResp.body, match, new LyricsNormalizer.SearchCandidate(qArtist, qTitle));
        return new Result(parsed, false);
    }

    private static String resolveApiKey(LyricsConfig.SourceEntry src) {
        if (src != null && !src.authHeader.trim().isEmpty()) {
            String h = src.authHeader.trim();
            if (h.toLowerCase(java.util.Locale.ROOT).startsWith("bearer ")) {
                return h.substring(7).trim();
            }
            return h;
        }
        return BUILTIN_API_KEY.trim();
    }

    private static String normalizeBaseUrl(String raw) {
        String u = (raw == null || raw.trim().isEmpty()) ? DEFAULT_BASE_URL : raw.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private static final class MatchInfo {
        final String id;
        final String title;
        final String artist;
        final long durationMs;

        MatchInfo(String id, String title, String artist, long durationMs) {
            this.id = id;
            this.title = title;
            this.artist = artist;
            this.durationMs = durationMs;
        }
    }

    private static JSONArray extractSearchArray(String raw) {
        try {
            String t = raw.trim();
            if (t.startsWith("[")) return new JSONArray(t);
            JSONObject root = new JSONObject(t);
            for (String key : new String[]{"results", "Results", "tracks", "data", "items"}) {
                JSONArray arr = root.optJSONArray(key);
                if (arr != null) return arr;
            }
            JSONObject dataObj = root.optJSONObject("data");
            if (dataObj != null) {
                for (String key : new String[]{"results", "tracks", "items"}) {
                    JSONArray arr = dataObj.optJSONArray(key);
                    if (arr != null) return arr;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static MatchInfo pickBestSearchMatch(
            String raw,
            LyricsNormalizer.SearchCandidate cand,
            long reqDurationMs,
            boolean allowSpeedMismatch) {
        JSONArray arr = extractSearchArray(raw);
        if (arr == null || arr.length() == 0) return null;

        MatchInfo best = null;
        int bestRank = -1;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            String id = extractTrackId(item);
            if (id.isEmpty()) continue;

            String tier = optStr(item, "tier").toLowerCase(java.util.Locale.ROOT);
            int rank = tierRank(tier);
            if (rank <= 0 && !allowSpeedMismatch) continue;

            String name = firstNonEmpty(optStr(item, "title"), optStr(item, "name"), optStr(item, "trackName"));
            String artist = extractArtistString(item);
            double durSec = extractDurationSec(item);

            if (!tier.equals("exact")) {
                if (!LyricsNormalizer.isRelevantMatch(
                        cand.artist, cand.title, reqDurationMs, artist, name, durSec, allowSpeedMismatch)) {
                    continue;
                }
            }
            if (allowSpeedMismatch && tier.equals("version")) {
                rank = Math.max(rank, 2);
            }
            if (rank > bestRank) {
                bestRank = rank;
                best = new MatchInfo(id, name.isEmpty() ? cand.title : name,
                        artist.isEmpty() ? cand.artist : artist,
                        durSec > 0.0 ? Math.round(durSec * 1000.0) : 0L);
                if (bestRank == 3) break; // exact match
            }
        }
        return best;
    }

    private static MatchInfo pickFirstSearchMatch(String raw, String qArtist, String qTitle, long reqDurationMs) {
        JSONArray arr = extractSearchArray(raw);
        if (arr == null || arr.length() == 0) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            String id = extractTrackId(item);
            if (id.isEmpty()) continue;
            String name = firstNonEmpty(optStr(item, "title"), optStr(item, "name"), qTitle);
            String artist = firstNonEmpty(extractArtistString(item), qArtist);
            double durSec = extractDurationSec(item);
            return new MatchInfo(id, name, artist, durSec > 0.0 ? Math.round(durSec * 1000.0) : reqDurationMs);
        }
        return null;
    }

    private static int tierRank(String tier) {
        if ("exact".equals(tier)) return 3;
        if ("likely".equals(tier)) return 2;
        if ("version".equals(tier)) return 1;
        return 0;
    }

    private static String extractTrackId(JSONObject item) {
        String id = optStr(item, "id");
        JSONObject ids = item.optJSONObject("ids");
        if (ids != null) {
            String spotify = optStr(ids, "spotify");
            if (!spotify.isEmpty()) return spotify;
            if (!id.isEmpty()) return id;
            String isrc = optStr(ids, "isrc");
            if (!isrc.isEmpty()) return isrc;
            String apple = optStr(ids, "apple_music");
            if (!apple.isEmpty()) return apple;
        }
        return id;
    }

    private static String extractArtistString(JSONObject item) {
        String a = firstNonEmpty(optStr(item, "artist"), optStr(item, "artistName"));
        if (!a.isEmpty()) return a;
        JSONArray arr = item.optJSONArray("artists");
        if (arr != null && arr.length() > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                Object el = arr.opt(i);
                String name = "";
                if (el instanceof String) name = ((String) el).trim();
                else if (el instanceof JSONObject) name = optStr((JSONObject) el, "name");
                if (!name.isEmpty()) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(name);
                }
            }
            return sb.toString();
        }
        return "";
    }

    private static double extractDurationSec(JSONObject item) {
        if (item.has("duration") && !item.isNull("duration")) {
            double d = item.optDouble("duration", 0.0);
            return d > 1000.0 ? d / 1000.0 : d;
        }
        if (item.has("duration_ms") && !item.isNull("duration_ms")) {
            return item.optDouble("duration_ms", 0.0) / 1000.0;
        }
        if (item.has("durationMs") && !item.isNull("durationMs")) {
            return item.optDouble("durationMs", 0.0) / 1000.0;
        }
        return 0.0;
    }

    private static LyricsModels.LyricsData parseLyricsResponse(
            String raw, MatchInfo match, LyricsNormalizer.SearchCandidate cand) {
        try {
            JSONObject root = new JSONObject(raw);
            JSONObject body = root.optJSONObject("Body");
            if (body == null) body = root;

            String typeStr = optStr(body, "Type");
            String sourceField = firstNonEmpty(optStr(root, "source"), optStr(body, "source"), "spicy_lyrics");
            long origDurMs = match.durationMs;
            if (origDurMs <= 0L) {
                double endSec = body.optDouble("EndTime", 0.0);
                if (endSec > 10.0) origDurMs = Math.round(endSec * 1000.0);
            }

            // Attribution (brief, displayed at bottom of lyrics)
            LyricsModels.Attribution attr = parseAttribution(body, sourceField);

            JSONArray content = body.optJSONArray("Content");
            if (content == null || content.length() == 0) {
                JSONArray staticLines = body.optJSONArray("Lines");
                if (staticLines != null && staticLines.length() > 0) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < staticLines.length(); i++) {
                        JSONObject row = staticLines.optJSONObject(i);
                        String txt = row != null ? optStr(row, "Text") : staticLines.optString(i, "");
                        if (txt != null && !txt.trim().isEmpty()) {
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(txt.trim());
                        }
                    }
                    if (sb.length() > 0) {
                        return new LyricsModels.LyricsData(
                                Collections.emptyList(), sb.toString(),
                                match.title.isEmpty() ? cand.title : match.title,
                                match.artist.isEmpty() ? cand.artist : match.artist,
                                LyricsModels.Source.SPICY.label,
                                false, origDurMs, LyricsModels.SyncType.STATIC, attr,
                                false, System.currentTimeMillis());
                    }
                }
                return null;
            }

            List<LyricsModels.Line> lines = new ArrayList<>();
            StringBuilder plain = new StringBuilder();
            boolean hasAnySyllables = false;
            boolean hasAnyTiming = false;

            for (int i = 0; i < content.length(); i++) {
                JSONObject item = content.optJSONObject(i);
                if (item == null) continue;
                String itemType = optStr(item, "Type");
                if (!itemType.isEmpty() && !"Vocal".equalsIgnoreCase(itemType)) continue;

                boolean opp = item.optBoolean("OppositeAligned", false);
                JSONObject lead = item.optJSONObject("Lead");

                if (lead != null) {
                    JSONArray sylArr = lead.optJSONArray("Syllables");
                    List<LyricsModels.Syllable> syls = parseSyllables(sylArr);
                    long lStart = secToMs(lead.optDouble("StartTime", -1.0));
                    long lEnd = secToMs(lead.optDouble("EndTime", -1.0));
                    String text = !syls.isEmpty() ? joinSyllables(syls) : optStr(lead, "Text").trim();
                    String trans = optStr(lead, "TransliteratedText").trim();
                    if (lStart < 0L && !syls.isEmpty()) lStart = syls.get(0).startMs;
                    if (lEnd < 0L && !syls.isEmpty()) lEnd = syls.get(syls.size() - 1).endMs;
                    if (text.isEmpty()) continue;

                    List<LyricsModels.BackgroundVocal> bgs = parseBackgrounds(item.optJSONArray("Background"));
                    if (!syls.isEmpty()) hasAnySyllables = true;
                    if (lStart >= 0L) hasAnyTiming = true;

                    if (plain.length() > 0) plain.append('\n');
                    plain.append(text);

                    lines.add(new LyricsModels.Line(
                            Math.max(0L, lStart), lEnd, text, opp, syls, bgs, trans));
                } else {
                    String text = optStr(item, "Text").trim();
                    if (text.isEmpty()) continue;
                    long lStart = secToMs(item.optDouble("StartTime", -1.0));
                    long lEnd = secToMs(item.optDouble("EndTime", -1.0));
                    String trans = optStr(item, "TransliteratedText").trim();
                    if (plain.length() > 0) plain.append('\n');
                    plain.append(text);
                    if (lStart >= 0L) {
                        hasAnyTiming = true;
                        lines.add(new LyricsModels.Line(lStart, lEnd, text, opp, null, null, trans));
                    }
                }
            }

            if (lines.isEmpty() && plain.length() == 0) return null;

            LyricsModels.SyncType syncType;
            if ("Static".equalsIgnoreCase(typeStr) || !hasAnyTiming) {
                lines.clear();
                syncType = LyricsModels.SyncType.STATIC;
            } else if ("Syllable".equalsIgnoreCase(typeStr) && hasAnySyllables) {
                syncType = LyricsModels.SyncType.SYLLABLE;
            } else {
                syncType = hasAnySyllables ? LyricsModels.SyncType.SYLLABLE : LyricsModels.SyncType.LINE;
            }

            if (!lines.isEmpty()) {
                Collections.sort(lines, Comparator.comparingLong(a -> a.timeMs));
            }

            return new LyricsModels.LyricsData(
                    lines,
                    plain.toString(),
                    match.title.isEmpty() ? cand.title : match.title,
                    match.artist.isEmpty() ? cand.artist : match.artist,
                    LyricsModels.Source.SPICY.label,
                    false,
                    origDurMs,
                    syncType,
                    attr,
                    false,
                    System.currentTimeMillis());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<LyricsModels.Syllable> parseSyllables(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<LyricsModels.Syllable> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s == null) continue;
            String txt = optStr(s, "Text");
            if (txt.isEmpty()) continue;
            long st = Math.max(0L, secToMs(s.optDouble("StartTime", 0.0)));
            long en = Math.max(st, secToMs(s.optDouble("EndTime", st / 1000.0)));
            boolean part = s.optBoolean("IsPartOfWord", false);
            String tr = optStr(s, "TransliteratedText");
            out.add(new LyricsModels.Syllable(txt, st, en, part, tr));
        }
        return out;
    }

    private static List<LyricsModels.BackgroundVocal> parseBackgrounds(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<LyricsModels.BackgroundVocal> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject b = arr.optJSONObject(i);
            if (b == null) continue;
            List<LyricsModels.Syllable> syls = parseSyllables(b.optJSONArray("Syllables"));
            String txt = !syls.isEmpty() ? joinSyllables(syls) : optStr(b, "Text").trim();
            if (txt.isEmpty()) continue;
            long st = secToMs(b.optDouble("StartTime", -1.0));
            long en = secToMs(b.optDouble("EndTime", -1.0));
            if (st < 0L && !syls.isEmpty()) st = syls.get(0).startMs;
            if (en < 0L && !syls.isEmpty()) en = syls.get(syls.size() - 1).endMs;
            out.add(new LyricsModels.BackgroundVocal(Math.max(0L, st), Math.max(0L, en), txt, syls));
        }
        return out;
    }

    private static LyricsModels.Attribution parseAttribution(JSONObject body, String sourceField) {
        if ("apple_music".equalsIgnoreCase(sourceField)) {
            return new LyricsModels.Attribution("apple_music", "", "", "", "", parseWriters(body));
        }
        String uName = "", uUrl = "", mName = "", mUrl = "";
        JSONObject ua = body.optJSONObject("UploadAttribution");
        if (ua != null) {
            JSONObject up = ua.optJSONObject("Uploader");
            if (up != null) {
                uName = optStr(up, "username");
                uUrl = optStr(up, "url");
            }
            JSONObject mk = ua.optJSONObject("Maker");
            if (mk != null) {
                mName = optStr(mk, "username");
                mUrl = optStr(mk, "url");
            }
        }
        return new LyricsModels.Attribution(sourceField, uName, uUrl, mName, mUrl, parseWriters(body));
    }

    private static List<String> parseWriters(JSONObject body) {
        JSONArray sw = body.optJSONArray("SongWriters");
        if (sw == null || sw.length() == 0) return Collections.emptyList();
        List<String> list = new ArrayList<>(sw.length());
        for (int i = 0; i < sw.length(); i++) {
            if (!sw.isNull(i)) {
                String s = sw.optString(i, "").trim();
                if (!s.isEmpty()) list.add(s);
            }
        }
        return list;
    }

    static String joinSyllables(List<LyricsModels.Syllable> syls) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < syls.size(); i++) {
            LyricsModels.Syllable s = syls.get(i);
            sb.append(s.text);
            if (!s.isPartOfWord && i + 1 < syls.size() && !s.text.endsWith(" ")) {
                String next = syls.get(i + 1).text;
                if (!next.isEmpty() && !next.startsWith(" ")) {
                    sb.append(' ');
                }
            }
        }
        return sb.toString().trim();
    }

    private static long secToMs(double sec) {
        if (Double.isNaN(sec) || sec < 0.0) return -1L;
        return Math.round(sec * 1000.0);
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

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Throwable ignored) {
            return s;
        }
    }

    private static final class HttpResp {
        final String body;
        final boolean networkError;

        HttpResp(String body, boolean networkError) {
            this.body = body;
            this.networkError = networkError;
        }
    }

    private static HttpResp httpGet(String urlStr, String apiKey) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);

            int code = conn.getResponseCode();
            if (code == 404 || code == 204) return new HttpResp(null, false);
            if (code < 200 || code >= 300) return new HttpResp(null, code >= 500 || code == 0);

            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
            return new HttpResp(sb.toString().trim(), false);
        } catch (Throwable t) {
            return new HttpResp(null, true);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
