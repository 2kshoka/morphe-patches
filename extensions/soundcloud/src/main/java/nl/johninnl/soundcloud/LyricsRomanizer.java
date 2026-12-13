package nl.johninnl.soundcloud.lyrics;

import android.icu.text.Transliterator;
import android.os.Build;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class LyricsRomanizer {

    private static final Map<String, String> LINE_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 512;
                }
            });

    public static final class ScriptInfo {
        public final boolean hasNonLatin;
        public final boolean defaultRomanize;

        public ScriptInfo(boolean hasNonLatin, boolean defaultRomanize) {
            this.hasNonLatin = hasNonLatin;
            this.defaultRomanize = defaultRomanize;
        }
    }

    public static boolean isSupported() {
        return Build.VERSION.SDK_INT >= 29;
    }

    public static ScriptInfo inspect(LyricsModels.LyricsData data) {
        if (!isSupported() || data == null) return new ScriptInfo(false, false);
        int cyrillicCount = 0;
        int otherNonLatinCount = 0;

        if (data.isSynced()) {
            for (LyricsModels.Line ln : data.syncedLines) {
                int[] counts = countScripts(ln.text);
                cyrillicCount += counts[0];
                otherNonLatinCount += counts[1];
            }
        } else {
            int[] counts = countScripts(data.plainLyrics);
            cyrillicCount += counts[0];
            otherNonLatinCount += counts[1];
        }

        int totalNonLatin = cyrillicCount + otherNonLatinCount;
        if (totalNonLatin < 4) return new ScriptInfo(false, false);

        // Default ON for all non-Latin scripts EXCEPT Russian/Cyrillic-dominant lyrics.
        boolean cyrillicDominant = cyrillicCount >= otherNonLatinCount;
        return new ScriptInfo(true, !cyrillicDominant);
    }

    public static String romanizeLine(String text) {
        if (text == null || text.isEmpty() || !isSupported()) return text;
        String cached = LINE_CACHE.get(text);
        if (cached != null) return cached;

        String result = text;
        try {
            if (containsJapaneseKana(text)) {
                result = Api29Transliterator.transliterateJapanese(text);
            } else {
                result = Api29Transliterator.transliterateAny(text);
            }
            if (result == null || result.trim().isEmpty()) {
                result = text;
            } else {
                result = result.replaceAll("\\s+", " ").trim();
            }
        } catch (Throwable ignored) {
            result = text;
        }
        LINE_CACHE.put(text, result);
        return result;
    }

    public static String romanizePlainBlock(String plain) {
        if (plain == null || plain.isEmpty() || !isSupported()) return plain;
        String[] rows = plain.split("\\r?\\n");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) sb.append('\n');
            sb.append(romanizeLine(rows[i]));
        }
        return sb.toString();
    }

    private static int[] countScripts(String text) {
        int cyr = 0;
        int other = 0;
        if (text == null) return new int[]{0, 0};
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!Character.isLetter(cp)) continue;
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.CYRILLIC) {
                cyr++;
            } else if (script != Character.UnicodeScript.LATIN
                    && script != Character.UnicodeScript.COMMON
                    && script != Character.UnicodeScript.INHERITED) {
                other++;
            }
        }
        return new int[]{cyr, other};
    }

    private static boolean containsJapaneseKana(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA) {
                return true;
            }
        }
        return false;
    }

    /** Isolated inner class so API < 29 verifiers never eagerly resolve android.icu.text.Transliterator. */
    private static final class Api29Transliterator {
        private static volatile Transliterator anyLatin;
        private static volatile Transliterator jpLatin;

        static String transliterateAny(String input) {
            Transliterator t = anyLatin;
            if (t == null) {
                t = Transliterator.getInstance("Any-Latin; Latin-ASCII");
                anyLatin = t;
            }
            return t.transliterate(input);
        }

        static String transliterateJapanese(String input) {
            Transliterator t = jpLatin;
            if (t == null) {
                t = Transliterator.getInstance("Hiragana-Latin; Katakana-Latin; Any-Latin; Latin-ASCII");
                jpLatin = t;
            }
            return t.transliterate(input);
        }
    }

    private LyricsRomanizer() {}
}
