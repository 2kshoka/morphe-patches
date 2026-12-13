package nl.johninnl.soundcloud.lyrics;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LyricsNormalizer {

    private static final Pattern BRACKET_NOISE = Pattern.compile(
            "(?i)\\s*[\\[(](?:[^\\])]*(?:remix|slowed|sped\\s*up|speed\\s*up|nightcore|extended|instrumental|"
                    + "radio\\s*edit|reverb|tiktok|official|lyric(?:s)?|audio|video|mv|hd|hq|full|bass(?:\\s*boosted)?|"
                    + "8d|lo-?fi|flip|bootleg|cover|live|acoustic|demo|remaster(?:ed)?|clean|explicit|feat\\.?|ft\\.?|prod\\.?)"
                    + "[^\\])]*)[\\])]");

    private static final Pattern TRAILING_TAGS = Pattern.compile(
            "(?i)\\s*(?:[-–—|/]\\s*)?(?<![\\p{L}\\p{N}])(?:slowed\\s*(?:\\+|&|and)?\\s*reverb|sped\\s*up|speed\\s*up|nightcore|"
                    + "extended\\s*(?:mix|version)?|radio\\s*edit|instrumental|official\\s*(?:audio|video|lyric\\s*video)?|"
                    + "remaster(?:ed)?(?:\\s*\\d{4})?|prod\\.?\\s+by\\s+.+|(?:feat|ft)\\.?\\s+.+)$");

    private static final Pattern FEAT_PATTERN = Pattern.compile("(?i)\\s+(?:feat|ft|featuring)\\.?\\s+[^\\-–—(|]+");
    private static final Pattern PUNCTUATION = Pattern.compile("[\\p{Punct}&&[^']]");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern DASH_SPLIT = Pattern.compile("\\s+[-–—]\\s+");

    public static final class SearchCandidate {
        public final String artist;
        public final String title;

        public SearchCandidate(String artist, String title) {
            this.artist = artist == null ? "" : artist.trim();
            this.title = title == null ? "" : title.trim();
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof SearchCandidate)) return false;
            SearchCandidate other = (SearchCandidate) o;
            return artist.equalsIgnoreCase(other.artist) && title.equalsIgnoreCase(other.title);
        }

        @Override
        public int hashCode() {
            return (artist.toLowerCase(Locale.ROOT) + "::" + title.toLowerCase(Locale.ROOT)).hashCode();
        }
    }

    public static String cleanTitle(String raw) {
        if (raw == null) return "";
        String s = raw.replace('\u00A0', ' ').replace('|', ' ');
        s = BRACKET_NOISE.matcher(s).replaceAll(" ");
        s = TRAILING_TAGS.matcher(s).replaceAll(" ");
        s = FEAT_PATTERN.matcher(s).replaceAll(" ");
        s = s.replaceAll("[\\[\\]()]+", " ");
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        while (s.endsWith("-") || s.endsWith("–") || s.endsWith("—")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s.isEmpty() ? raw.trim() : s;
    }

    public static String cleanArtist(String raw) {
        if (raw == null) return "";
        String s = raw.replace('\u00A0', ' ');
        s = FEAT_PATTERN.matcher(s).replaceAll(" ");
        s = s.replaceAll("(?i)\\s*[-–—]\\s*topic$", "");
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        return s;
    }

    public static String normalizeKeyPart(String s) {
        if (s == null) return "";
        String cleaned = cleanTitle(s).toLowerCase(Locale.ROOT);
        cleaned = PUNCTUATION.matcher(cleaned).replaceAll(" ");
        return MULTI_SPACE.matcher(cleaned).replaceAll(" ").trim();
    }

    public static String buildCacheKey(String artist, String title) {
        String a = normalizeKeyPart(cleanArtist(artist));
        String t = normalizeKeyPart(title);
        return a + "::" + t;
    }

    public static List<SearchCandidate> buildSearchCandidates(String rawArtist, String rawTitle) {
        LinkedHashSet<SearchCandidate> out = new LinkedHashSet<>();
        String cArtist = cleanArtist(rawArtist);
        String cTitle = cleanTitle(rawTitle);

        // If SoundCloud title is "Artist - Track", prioritize parsed split too.
        Matcher dash = DASH_SPLIT.matcher(cTitle);
        if (dash.find()) {
            String left = cleanArtist(cTitle.substring(0, dash.start()));
            String right = cleanTitle(cTitle.substring(dash.end()));
            if (!left.isEmpty() && !right.isEmpty()) {
                out.add(new SearchCandidate(left, right));
            }
        }
        if (!cTitle.isEmpty()) {
            out.add(new SearchCandidate(cArtist, cTitle));
        }
        // Fallback: first word / primary artist if multiple artists separated by ',' or '&' or 'x'
        if (cArtist.contains(",") || cArtist.contains("&") || cArtist.toLowerCase(Locale.ROOT).contains(" x ")) {
            String primary = cArtist.split("[,&]|\\s+[xX]\\s+")[0].trim();
            if (!primary.isEmpty() && !cTitle.isEmpty()) {
                out.add(new SearchCandidate(primary, cTitle));
            }
        }
        // Fallback: title-only search
        if (!cTitle.isEmpty()) {
            out.add(new SearchCandidate("", cTitle));
        }
        return new ArrayList<>(out);
    }

    /** Rejects clearly irrelevant matches when title-only search hits another song. */
    public static boolean isRelevantMatch(
            String reqArtist,
            String reqTitle,
            long reqDurationMs,
            String candArtist,
            String candTitle,
            double candDurationSec) {
        String nReqTitle = normalizeKeyPart(reqTitle);
        String nCandTitle = normalizeKeyPart(candTitle);
        if (nReqTitle.isEmpty() || nCandTitle.isEmpty()) return false;

        boolean titleClose = nCandTitle.equals(nReqTitle)
                || nCandTitle.contains(nReqTitle)
                || nReqTitle.contains(nCandTitle)
                || tokenOverlap(nReqTitle, nCandTitle) >= 0.6f;
        if (!titleClose) return false;

        String nReqArtist = normalizeKeyPart(cleanArtist(reqArtist));
        String nCandArtist = normalizeKeyPart(cleanArtist(candArtist));
        boolean artistOk = nReqArtist.isEmpty() || nCandArtist.isEmpty()
                || nCandArtist.contains(nReqArtist)
                || nReqArtist.contains(nCandArtist)
                || tokenOverlap(nReqArtist, nCandArtist) >= 0.5f;

        if (reqDurationMs > 0 && candDurationSec > 0) {
            long diffMs = Math.abs(reqDurationMs - Math.round(candDurationSec * 1000.0));
            if (!artistOk && diffMs > 8000L) return false;
            // Title-only candidate: nothing but the title confirms the match, so the length has to agree too.
            if (nReqArtist.isEmpty() && diffMs > 10000L) return false;
        } else if (!nReqArtist.isEmpty() && !nCandArtist.isEmpty() && !artistOk) {
            // If title came as "Artist - Title", check against full raw title too
            String full = normalizeKeyPart(reqTitle);
            if (!full.contains(nCandArtist)) return false;
        }
        return true;
    }

    private static float tokenOverlap(String a, String b) {
        String[] ta = a.split(" ");
        String[] tb = b.split(" ");
        if (ta.length == 0 || tb.length == 0) return 0f;
        int hits = 0;
        for (String wa : ta) {
            if (wa.isEmpty()) continue;
            for (String wb : tb) {
                if (wa.equals(wb)) {
                    hits++;
                    break;
                }
            }
        }
        return (float) hits / Math.max(ta.length, tb.length);
    }

    private LyricsNormalizer() {}
}
