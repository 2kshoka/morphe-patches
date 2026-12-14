package nl.johninnl.soundcloud.lyrics;

import android.content.Context;
import android.icu.text.Transliterator;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class LyricsRomanizer {

    public enum ScriptType {
        LATIN,
        CYRILLIC,
        JAPANESE,
        KOREAN,
        CHINESE,
        OTHER_NON_LATIN
    }

    public static final class ScriptInfo {
        public final boolean hasNonLatin;
        public final boolean defaultRomanize;
        public final ScriptType scriptType;

        public ScriptInfo(boolean hasNonLatin, boolean defaultRomanize, ScriptType scriptType) {
            this.hasNonLatin = hasNonLatin;
            this.defaultRomanize = defaultRomanize;
            this.scriptType = scriptType;
        }
    }

    public interface BatchCallback {
        void onRomanized(List<String> lines);
    }

    private static final ExecutorService COORD_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "morphe-lyrics-ro");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService LINE_POOL = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "morphe-lyrics-ro-worker");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final Map<String, String> LINE_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 512;
                }
            });

    private static final Map<String, String> KANA_2 = new HashMap<>();
    private static final Map<Character, String> KANA_1 = new HashMap<>();

    static {
        initKanaTables();
    }

    public static boolean isSupported() {
        return Build.VERSION.SDK_INT >= 29;
    }

    public static ScriptInfo inspect(LyricsModels.LyricsData data) {
        if (data == null || !data.hasContent()) return new ScriptInfo(false, false, ScriptType.LATIN);

        int cyr = 0, kana = 0, hangul = 0, han = 0, other = 0;
        if (data.isSynced()) {
            for (LyricsModels.Line ln : data.syncedLines) {
                int[] c = countScripts(ln.text);
                cyr += c[0];
                kana += c[1];
                hangul += c[2];
                han += c[3];
                other += c[4];
            }
        } else {
            int[] c = countScripts(data.plainLyrics);
            cyr += c[0];
            kana += c[1];
            hangul += c[2];
            han += c[3];
            other += c[4];
        }

        int total = cyr + kana + hangul + han + other;
        if (total < 4) return new ScriptInfo(false, false, ScriptType.LATIN);

        ScriptType type;
        if (kana > 0) {
            type = ScriptType.JAPANESE;
        } else if (hangul >= han && hangul >= cyr && hangul >= other && hangul > 0) {
            type = ScriptType.KOREAN;
        } else if (cyr >= han && cyr >= other && cyr > 0) {
            type = ScriptType.CYRILLIC;
        } else if (han >= other && han > 0) {
            type = ScriptType.CHINESE;
        } else {
            type = ScriptType.OTHER_NON_LATIN;
        }

        if (type != ScriptType.JAPANESE && !isSupported()) {
            return new ScriptInfo(false, false, ScriptType.LATIN);
        }

        boolean defaultOn = type != ScriptType.CYRILLIC;
        return new ScriptInfo(true, defaultOn, type);
    }

    public static void romanizeTrackAsync(
            Context ctx,
            String cacheKey,
            List<String> rawLines,
            ScriptType scriptType,
            BatchCallback cb) {
        if (rawLines == null || rawLines.isEmpty() || cb == null) return;

        List<String> cached = LyricsCache.getRomanized(ctx, cacheKey, rawLines.size());
        if (cached != null) {
            MAIN.post(() -> cb.onRomanized(cached));
            return;
        }

        if (scriptType != ScriptType.JAPANESE && scriptType != ScriptType.CHINESE) {
            List<String> local = new ArrayList<>(rawLines.size());
            for (String s : rawLines) local.add(romanizeLineLocal(s, scriptType));
            MAIN.post(() -> cb.onRomanized(local));
            return;
        }

        COORD_EXEC.execute(() -> {
            String sl = scriptType == ScriptType.JAPANESE ? "ja" : "zh-CN";
            List<String> result = new ArrayList<>(rawLines.size());
            boolean anyFromApi = false;

            final int batchSize = 8;
            for (int start = 0; start < rawLines.size(); start += batchSize) {
                int end = Math.min(rawLines.size(), start + batchSize);
                List<String> chunk = rawLines.subList(start, end);

                List<String> apiOut = fetchGoogleBatchGet(chunk, sl);
                if (apiOut == null || apiOut.size() != chunk.size()) {
                    // Fallback: parallel per-line GET so Kanji + spaces never fail due to batch newline merging
                    apiOut = fetchGooglePerLineParallel(chunk, sl);
                }

                for (int k = 0; k < chunk.size(); k++) {
                    String apiLine = (apiOut != null && k < apiOut.size()) ? apiOut.get(k) : null;
                    if (apiLine != null && !apiLine.trim().isEmpty()) {
                        anyFromApi = true;
                        result.add(sanitizeTranslitOutput(apiLine));
                    } else {
                        result.add(romanizeLineLocal(chunk.get(k), scriptType));
                    }
                }
            }

            if (anyFromApi && result.size() == rawLines.size()) {
                LyricsCache.putRomanized(ctx, cacheKey, result);
            }
            MAIN.post(() -> cb.onRomanized(result));
        });
    }

    public static String romanizeLineLocal(String text, ScriptType scriptType) {
        if (text == null || text.isEmpty()) return "";
        String key = scriptType.ordinal() + ":" + text;
        String cached = LINE_CACHE.get(key);
        if (cached != null) return cached;

        String cleaned = cleanDisplayArtifacts(text);
        String result = cleaned;
        try {
            if (scriptType == ScriptType.JAPANESE) {
                result = transliterateJapaneseKana(cleaned);
            } else if (isSupported()) {
                result = Api29Transliterator.transliterate(cleaned);
            }
            if (result == null || result.trim().isEmpty()) {
                result = cleaned;
            } else {
                result = sanitizeTranslitOutput(result);
            }
        } catch (Throwable ignored) {
            result = cleaned;
        }

        LINE_CACHE.put(key, result);
        return result;
    }

    private static List<String> fetchGoogleBatchGet(List<String> lines, String sl) {
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) joined.append('\n');
            String clean = cleanDisplayArtifacts(lines.get(i)).replace('\n', ' ');
            joined.append(clean.isEmpty() ? "-" : clean);
        }
        String rawRm = queryGoogleSingleGet(joined.toString(), sl);
        if (rawRm == null) return null;

        String[] split = rawRm.split("\\r?\\n", -1);
        if (split.length != lines.size()) return null;

        List<String> out = new ArrayList<>(split.length);
        for (int i = 0; i < split.length; i++) {
            String orig = cleanDisplayArtifacts(lines.get(i));
            out.add(orig.isEmpty() ? "" : split[i].trim());
        }
        return out;
    }

    private static List<String> fetchGooglePerLineParallel(List<String> lines, String sl) {
        List<Future<String>> futures = new ArrayList<>(lines.size());
        for (String line : lines) {
            final String clean = cleanDisplayArtifacts(line);
            futures.add(LINE_POOL.submit((Callable<String>) () -> {
                if (clean.isEmpty()) return "";
                // Skip network call if line has no Kanji/Han/non-ASCII letters that need dictionary lookup
                if (sl.equals("ja") && !containsHanChar(clean)) {
                    return transliterateJapaneseKana(clean);
                }
                return queryGoogleSingleGet(clean, sl);
            }));
        }
        List<String> out = new ArrayList<>(lines.size());
        for (Future<String> f : futures) {
            try {
                out.add(f.get());
            } catch (Throwable t) {
                out.add(null);
            }
        }
        return out;
    }

    private static String queryGoogleSingleGet(String text, String sl) {
        HttpURLConnection conn = null;
        try {
            String urlStr = "https://translate.googleapis.com/translate_a/single?client=gtx&sl="
                    + sl + "&tl=en&dt=t&dt=rm&ie=UTF-8&oe=UTF-8&q="
                    + URLEncoder.encode(text, "UTF-8");
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            if (conn.getResponseCode() != 200) return null;

            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String row;
                while ((row = br.readLine()) != null) sb.append(row);
            }

            JSONArray root = new JSONArray(sb.toString());
            JSONArray segments = root.optJSONArray(0);
            if (segments == null) return null;

            StringBuilder fullRm = new StringBuilder();
            for (int i = 0; i < segments.length(); i++) {
                JSONArray seg = segments.optJSONArray(i);
                if (seg == null) continue;
                String rm = (seg.length() > 3 && !seg.isNull(3)) ? seg.optString(3, "") : "";
                if (rm.isEmpty() && seg.length() > 2 && !seg.isNull(2)) {
                    rm = seg.optString(2, "");
                }
                if (!rm.isEmpty() && !"null".equalsIgnoreCase(rm)) {
                    fullRm.append(rm);
                }
            }
            String res = fullRm.toString().trim();
            return res.isEmpty() ? null : res;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean containsHanChar(String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) return true;
        }
        return false;
    }

    private static String cleanDisplayArtifacts(String s) {
        return s.replace('\u3000', ' ')
                .replaceAll("[\\u2460-\\u2473\\u3251-\\u32BF]", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String sanitizeTranslitOutput(String s) {
        String decomposed = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return decomposed.replace('\u02B9', '\'')
                .replace('\u02BA', '"')
                .replace('\u02BB', '\'')
                .replace('\u02BC', '\'')
                .replace('\u2032', '\'')
                .replace("~", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String transliterateJapaneseKana(String input) {
        StringBuilder sb = new StringBuilder(input.length() * 2);
        int len = input.length();
        boolean geminateNext = false;
        String lastVowel = "";

        for (int i = 0; i < len; ) {
            char ch = input.charAt(i);
            char norm = toHiragana(ch);

            if (norm == '\u3063') {
                geminateNext = true;
                i++;
                continue;
            }
            if (ch == '\u30FC') {
                if (!lastVowel.isEmpty()) sb.append(lastVowel);
                i++;
                continue;
            }

            String romaji = null;
            int step = 1;
            if (i + 1 < len) {
                char nextNorm = toHiragana(input.charAt(i + 1));
                String pair = "" + norm + nextNorm;
                romaji = KANA_2.get(pair);
                if (romaji != null) step = 2;
            }
            if (romaji == null) romaji = KANA_1.get(norm);

            if (romaji != null) {
                if (sb.length() > 0 && isHanChar(sb.charAt(sb.length() - 1))) sb.append(' ');
                if (geminateNext && !romaji.isEmpty()) {
                    char first = romaji.charAt(0);
                    if (isConsonant(first)) {
                        sb.append(first == 'c' && romaji.startsWith("ch") ? 't' : first);
                    }
                    geminateNext = false;
                }
                sb.append(romaji);
                lastVowel = extractTrailingVowel(romaji);
                i += step;
            } else {
                geminateNext = false;
                lastVowel = "";
                if (isHanChar(ch) && sb.length() > 0) {
                    char prev = sb.charAt(sb.length() - 1);
                    if (Character.isLetterOrDigit(prev) && !isHanChar(prev)) sb.append(' ');
                }
                sb.append(ch);
                i++;
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    private static char toHiragana(char ch) {
        return (ch >= '\u30A1' && ch <= '\u30F6') ? (char) (ch - 0x60) : ch;
    }

    private static boolean isHanChar(char ch) {
        return Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN;
    }

    private static boolean isConsonant(char c) {
        return "bcdfghjklmnpqrstvwxyz".indexOf(c) >= 0;
    }

    private static String extractTrailingVowel(String romaji) {
        if (romaji.isEmpty()) return "";
        char c = romaji.charAt(romaji.length() - 1);
        return "aeiou".indexOf(c) >= 0 ? String.valueOf(c) : "";
    }

    private static int[] countScripts(String text) {
        int cyr = 0, kana = 0, hangul = 0, han = 0, other = 0;
        if (text == null) return new int[]{0, 0, 0, 0, 0};
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!Character.isLetter(cp)) continue;
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.CYRILLIC) cyr++;
            else if (script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA) kana++;
            else if (script == Character.UnicodeScript.HANGUL) hangul++;
            else if (script == Character.UnicodeScript.HAN) han++;
            else if (script != Character.UnicodeScript.LATIN
                    && script != Character.UnicodeScript.COMMON
                    && script != Character.UnicodeScript.INHERITED) other++;
        }
        return new int[]{cyr, kana, hangul, han, other};
    }

    private static void initKanaTables() {
        String[][] single = {
                {"あ","a"},{"い","i"},{"う","u"},{"え","e"},{"お","o"},
                {"ぁ","a"},{"ぃ","i"},{"ぅ","u"},{"ぇ","e"},{"ぉ","o"},
                {"か","ka"},{"き","ki"},{"く","ku"},{"け","ke"},{"こ","ko"},
                {"さ","sa"},{"し","shi"},{"す","su"},{"せ","se"},{"そ","so"},
                {"た","ta"},{"ち","chi"},{"つ","tsu"},{"て","te"},{"と","to"},
                {"な","na"},{"に","ni"},{"ぬ","nu"},{"ね","ne"},{"の","no"},
                {"は","ha"},{"ひ","hi"},{"ふ","fu"},{"へ","he"},{"ほ","ho"},
                {"ま","ma"},{"み","mi"},{"む","mu"},{"め","me"},{"も","mo"},
                {"や","ya"},{"ゆ","yu"},{"よ","yo"},{"ゃ","ya"},{"ゅ","yu"},{"ょ","yo"},
                {"ら","ra"},{"り","ri"},{"る","ru"},{"れ","re"},{"ろ","ro"},
                {"わ","wa"},{"ゐ","wi"},{"ゑ","we"},{"を","wo"},{"ん","n"},
                {"が","ga"},{"ぎ","gi"},{"ぐ","gu"},{"げ","ge"},{"ご","go"},
                {"ざ","za"},{"じ","ji"},{"ず","zu"},{"ぜ","ze"},{"ぞ","zo"},
                {"だ","da"},{"ぢ","ji"},{"づ","zu"},{"で","de"},{"ど","do"},
                {"ば","ba"},{"び","bi"},{"ぶ","bu"},{"べ","be"},{"ぼ","bo"},
                {"ぱ","pa"},{"ぴ","pi"},{"ぷ","pu"},{"ぺ","pe"},{"ぽ","po"},
                {"ゔ","vu"}
        };
        for (String[] p : single) KANA_1.put(p[0].charAt(0), p[1]);

        String[][] combo = {
                {"きゃ","kya"},{"きゅ","kyu"},{"きょ","kyo"},
                {"しゃ","sha"},{"しゅ","shu"},{"しょ","sho"},{"しぇ","she"},
                {"ちゃ","cha"},{"ちゅ","chu"},{"ちょ","cho"},{"ちぇ","che"},
                {"にゃ","nya"},{"にゅ","nyu"},{"にょ","nyo"},
                {"ひゃ","hya"},{"ひゅ","hyu"},{"ひょ","hyo"},
                {"みゃ","mya"},{"みゅ","myu"},{"みょ","myo"},
                {"りゃ","rya"},{"りゅ","ryu"},{"りょ","ryo"},
                {"ぎゃ","gya"},{"ぎゅ","gyu"},{"ぎょ","gyo"},
                {"じゃ","ja"},{"じゅ","ju"},{"じょ","jo"},{"じぇ","je"},
                {"びゃ","bya"},{"びゅ","byu"},{"びょ","byo"},
                {"ぴゃ","pya"},{"ぴゅ","pyu"},{"ぴょ","pyo"},
                {"ふぁ","fa"},{"ふぃ","fi"},{"ふぇ","fe"},{"ふぉ","fo"},
                {"てぃ","ti"},{"でぃ","di"},{"とぅ","tu"},{"どぅ","du"},
                {"うぃ","wi"},{"うぇ","we"},{"うぉ","wo"},
                {"ゔぁ","va"},{"ゔぃ","vi"},{"ゔぇ","ve"},{"ゔぉ","vo"}
        };
        for (String[] p : combo) KANA_2.put(p[0], p[1]);
    }

    private static final class Api29Transliterator {
        private static volatile Transliterator anyLatin;

        static String transliterate(String input) {
            Transliterator t = anyLatin;
            if (t == null) {
                t = Transliterator.getInstance("Any-Latin; Latin-ASCII");
                anyLatin = t;
            }
            return t.transliterate(input);
        }
    }

    private LyricsRomanizer() {}
}