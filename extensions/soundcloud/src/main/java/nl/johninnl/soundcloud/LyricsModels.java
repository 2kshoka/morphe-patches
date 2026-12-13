package nl.johninnl.soundcloud.lyrics;

import java.util.Collections;
import java.util.List;

public final class LyricsModels {

    public static final class Line {
        public final long timeMs;
        public final String text;

        public Line(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text == null ? "" : text;
        }
    }

    public enum Source {
        LRCLIB("LRCLIB"),
        LYRICALLY("Lyrically"),
        LYRICS_OVH("Lyrics.ovh"),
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

        public LyricsData(
                List<Line> syncedLines,
                String plainLyrics,
                String matchedTitle,
                String matchedArtist,
                String sourceLabel) {
            this.syncedLines = syncedLines == null ? Collections.emptyList() : Collections.unmodifiableList(syncedLines);
            this.plainLyrics = plainLyrics == null ? "" : plainLyrics;
            this.matchedTitle = matchedTitle == null ? "" : matchedTitle;
            this.matchedArtist = matchedArtist == null ? "" : matchedArtist;
            this.sourceLabel = sourceLabel == null ? "" : sourceLabel;
        }

        public boolean isSynced() {
            return !syncedLines.isEmpty();
        }

        public boolean hasContent() {
            return !syncedLines.isEmpty() || !plainLyrics.trim().isEmpty();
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
