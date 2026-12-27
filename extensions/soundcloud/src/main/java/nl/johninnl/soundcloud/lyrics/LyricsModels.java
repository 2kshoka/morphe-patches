package nl.johninnl.soundcloud.lyrics;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class LyricsModels {

    public enum SyncType {
        SYLLABLE,
        LINE,
        STATIC
    }

    public static final class Syllable {
        public final String text;
        public final long startMs;
        public final long endMs;
        public final boolean isPartOfWord;
        public final String transliteratedText;

        public Syllable(String text, long startMs, long endMs, boolean isPartOfWord) {
            this(text, startMs, endMs, isPartOfWord, "");
        }

        public Syllable(String text, long startMs, long endMs, boolean isPartOfWord, String transliteratedText) {
            this.text = text == null ? "" : text;
            this.startMs = Math.max(0L, startMs);
            this.endMs = Math.max(this.startMs, endMs);
            this.isPartOfWord = isPartOfWord;
            this.transliteratedText = transliteratedText == null ? "" : transliteratedText;
        }
    }

    public static final class BackgroundVocal {
        public final long startMs;
        public final long endMs;
        public final String text;
        public final List<Syllable> syllables;

        public BackgroundVocal(long startMs, long endMs, String text, List<Syllable> syllables) {
            this.startMs = Math.max(0L, startMs);
            this.endMs = Math.max(this.startMs, endMs);
            this.text = text == null ? "" : text;
            this.syllables = syllables == null ? Collections.emptyList() : Collections.unmodifiableList(syllables);
        }
    }

    public static final class Line {
        public final long timeMs;
        public final long endTimeMs;
        public final String text;
        public final boolean oppositeAligned;
        public final List<Syllable> syllables;
        public final List<BackgroundVocal> backgroundVocals;
        public final String transliteratedText;

        public Line(long timeMs, String text) {
            this(timeMs, -1L, text, false, null, null, "");
        }

        public Line(
                long timeMs,
                long endTimeMs,
                String text,
                boolean oppositeAligned,
                List<Syllable> syllables,
                List<BackgroundVocal> backgroundVocals,
                String transliteratedText) {
            this.timeMs = Math.max(0L, timeMs);
            this.endTimeMs = endTimeMs >= this.timeMs ? endTimeMs : -1L;
            this.text = text == null ? "" : text;
            this.oppositeAligned = oppositeAligned;
            this.syllables = syllables == null ? Collections.emptyList() : Collections.unmodifiableList(syllables);
            this.backgroundVocals = backgroundVocals == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(backgroundVocals);
            this.transliteratedText = transliteratedText == null ? "" : transliteratedText;
        }

        public boolean hasSyllables() {
            return !syllables.isEmpty();
        }
    }

    public static final class Attribution {
        public final String providerSource;
        public final String uploaderName;
        public final String uploaderUrl;
        public final String makerName;
        public final String makerUrl;
        public final List<String> songWriters;

        public Attribution(
                String providerSource,
                String uploaderName,
                String uploaderUrl,
                String makerName,
                String makerUrl,
                List<String> songWriters) {
            this.providerSource = providerSource == null ? "" : providerSource;
            this.uploaderName = uploaderName == null ? "" : uploaderName;
            this.uploaderUrl = uploaderUrl == null ? "" : uploaderUrl;
            this.makerName = makerName == null ? "" : makerName;
            this.makerUrl = makerUrl == null ? "" : makerUrl;
            this.songWriters = songWriters == null ? Collections.emptyList() : Collections.unmodifiableList(songWriters);
        }

        public boolean isEmpty() {
            return uploaderName.isEmpty() && makerName.isEmpty() && songWriters.isEmpty();
        }
    }

    public enum Source {
        SPICY("Spicy Lyrics"),
        LRCLIB("LRCLIB"),
        LYRICALLY("Lyrically"),
        MANUAL("Custom"),
        CACHE("Cache");

        public final String label;

        Source(String label) {
            this.label = label;
        }
    }

    public static final class LyricsData {
        public final List<Line> syncedLines;
        public final String plainLyrics;
        public final String matchedTitle;
        public final String matchedArtist;
        public final String sourceLabel;
        public final boolean notFound;
        public final long originalDurationMs;
        public final SyncType syncType;
        public final Attribution attribution;
        public final boolean userModified;
        public final long cachedAtMs;

        public LyricsData(
                List<Line> syncedLines,
                String plainLyrics,
                String matchedTitle,
                String matchedArtist,
                String sourceLabel) {
            this(syncedLines, plainLyrics, matchedTitle, matchedArtist, sourceLabel, false, 0L,
                    inferSyncType(syncedLines), null, Source.MANUAL.label.equals(sourceLabel), System.currentTimeMillis());
        }

        public LyricsData(
                List<Line> syncedLines,
                String plainLyrics,
                String matchedTitle,
                String matchedArtist,
                String sourceLabel,
                long originalDurationMs) {
            this(syncedLines, plainLyrics, matchedTitle, matchedArtist, sourceLabel, false, originalDurationMs,
                    inferSyncType(syncedLines), null, Source.MANUAL.label.equals(sourceLabel), System.currentTimeMillis());
        }

        public LyricsData(
                List<Line> syncedLines,
                String plainLyrics,
                String matchedTitle,
                String matchedArtist,
                String sourceLabel,
                boolean notFound,
                long originalDurationMs) {
            this(syncedLines, plainLyrics, matchedTitle, matchedArtist, sourceLabel, notFound, originalDurationMs,
                    inferSyncType(syncedLines), null, Source.MANUAL.label.equals(sourceLabel), System.currentTimeMillis());
        }

        public LyricsData(
                List<Line> syncedLines,
                String plainLyrics,
                String matchedTitle,
                String matchedArtist,
                String sourceLabel,
                boolean notFound,
                long originalDurationMs,
                SyncType syncType,
                Attribution attribution,
                boolean userModified,
                long cachedAtMs) {
            this.syncedLines = syncedLines == null ? Collections.emptyList() : Collections.unmodifiableList(syncedLines);
            this.plainLyrics = plainLyrics == null ? "" : plainLyrics;
            this.matchedTitle = matchedTitle == null ? "" : matchedTitle;
            this.matchedArtist = matchedArtist == null ? "" : matchedArtist;
            this.sourceLabel = sourceLabel == null ? "" : sourceLabel;
            this.notFound = notFound;
            this.originalDurationMs = originalDurationMs;
            this.syncType = syncType != null ? syncType : inferSyncType(this.syncedLines);
            this.attribution = attribution;
            this.userModified = userModified;
            this.cachedAtMs = cachedAtMs > 0L ? cachedAtMs : System.currentTimeMillis();
        }

        private static SyncType inferSyncType(List<Line> lines) {
            if (lines == null || lines.isEmpty()) return SyncType.STATIC;
            for (Line ln : lines) {
                if (ln != null && ln.hasSyllables()) return SyncType.SYLLABLE;
            }
            return SyncType.LINE;
        }

        public static LyricsData notFoundMarker(String title, String artist) {
            return new LyricsData(
                    Collections.emptyList(), "", title, artist, "",
                    true, 0L, SyncType.STATIC, null, false, System.currentTimeMillis());
        }

        public boolean isSynced() {
            return !notFound && !syncedLines.isEmpty();
        }

        public boolean isSyllableSynced() {
            return !notFound && syncType == SyncType.SYLLABLE && !syncedLines.isEmpty();
        }

        public boolean hasContent() {
            return !notFound && (!syncedLines.isEmpty() || !plainLyrics.trim().isEmpty());
        }

        public LyricsData copyWithUserModified(boolean modified, long nowMs) {
            return new LyricsData(
                    syncedLines, plainLyrics, matchedTitle, matchedArtist, sourceLabel,
                    notFound, originalDurationMs, syncType, attribution, modified, nowMs);
        }

        public String toEditableText() {
            if (!syncedLines.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < syncedLines.size(); i++) {
                    if (i > 0) sb.append('\n');
                    Line ln = syncedLines.get(i);
                    long ms = Math.max(0L, ln.timeMs);
                    long mins = ms / 60_000L;
                    long secs = (ms % 60_000L) / 1000L;
                    long cs = (ms % 1000L) / 10L;
                    sb.append(String.format(Locale.US, "[%02d:%02d.%02d] %s", mins, secs, cs, ln.text));
                }
                return sb.toString();
            }
            return plainLyrics;
        }
    }

    public static final class TrackInfo {
        public final String urn;
        public final String title;
        public final String artist;
        public final long durationMs;

        public TrackInfo(String urn, String title, String artist, long durationMs) {
            this.urn = urn == null ? "" : urn;
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
            this.durationMs = durationMs;
        }

        public boolean isValid() {
            return !title.trim().isEmpty();
        }
    }

    private LyricsModels() {}
}
