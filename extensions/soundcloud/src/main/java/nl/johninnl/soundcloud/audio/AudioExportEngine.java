package nl.johninnl.soundcloud.audio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import nl.johninnl.soundcloud.PatchStrings;

/**
 * Full-track downloader & streaming Audio Lab DSP exporter.
 * - Verifies DRM absence and 100% SimpleCache completeness before saving.
 * - Never blocks UI or live playback; runs on a dedicated worker thread.
 * - Never double-applies DSP; uses fresh isolated AudioDspProcessor + WsolaEngine instances.
 * - Supports WAV (16/24/32-bit IEEE float), FLAC (16/24-bit int PCM), MP3 (128/192/256/320 kbps CBR).
 */
final class AudioExportEngine {

    enum Format { WAV, FLAC, MP3 }

    static final class Options {
        final Format format;
        final int bitDepth;       // 16, 24, 32 (WAV only for 32 float)
        final int mp3BitrateKbps; // 128, 192, 256, 320

        Options(Format format, int bitDepth, int mp3BitrateKbps) {
            this.format = format;
            this.bitDepth = bitDepth;
            this.mp3BitrateKbps = mp3BitrateKbps;
        }
    }

    static final class TrackSnapshot {
        final String url;
        final String kind; // "web", "file", "file_enc"
        final boolean isDrm;
        final String cacheKey;
        final String title;
        final long durationMs;
        final Object streamingCache;
        final Object offlineCache;
        final Object cacheDsFactory;
        final Object offlineCacheDsFactory;
        final AudioSettingsSnapshot settings;

        TrackSnapshot(
                String url, String kind, boolean isDrm, String cacheKey, String title, long durationMs,
                Object streamingCache, Object offlineCache, Object cacheDsFactory, Object offlineCacheDsFactory,
                AudioSettingsSnapshot settings
        ) {
            this.url = url;
            this.kind = kind;
            this.isDrm = isDrm;
            this.cacheKey = cacheKey;
            this.title = title;
            this.durationMs = durationMs;
            this.streamingCache = streamingCache;
            this.offlineCache = offlineCache;
            this.cacheDsFactory = cacheDsFactory;
            this.offlineCacheDsFactory = offlineCacheDsFactory;
            this.settings = settings;
        }
    }

    interface PrepareCallback {
        void onReady(TrackSnapshot snapshot, PreparedSource source);
        void onError(String message);
    }

    static final class SegmentSpec {
        final String url;
        final long offset;
        final long length; // -1 if unknown/full

        SegmentSpec(String url, long offset, long length) {
            this.url = url;
            this.offset = offset;
            this.length = length;
        }
    }

    static final class PreparedSource {
        final boolean isLocalFile;
        final boolean isHls;
        final List<SegmentSpec> segments; // includes init segment first if present
        final Object chosenDsFactory;
        final int cachedPercent;

        PreparedSource(boolean isLocalFile, boolean isHls, List<SegmentSpec> segments, Object dsFactory, int pct) {
            this.isLocalFile = isLocalFile;
            this.isHls = isHls;
            this.segments = segments;
            this.chosenDsFactory = dsFactory;
            this.cachedPercent = pct;
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int CHUNK_FRAMES = 2048;

    private AudioExportEngine() {
    }

    /** Captures active playback references strictly on Main Thread (ExoPlayer looper requirement). */
    static TrackSnapshot captureCurrentTrackOnMain(Context ctx) {
        Object base = PlaybackBridge.getActiveBaseExo();
        Object item = PlaybackBridge.getActivePlaybackItem();
        if (base == null || item == null) return null;

        Object exo = PlaybackBridge.getExoPlayerFromBase(base);
        Object mediaItem = exo != null ? PlaybackBridge.getCurrentMediaItem(exo) : null;
        boolean drm = mediaItem != null && PlaybackBridge.isMediaItemDrm(mediaItem);

        String[] desc = PlaybackBridge.getStreamDescriptor(base, item);
        String url = (desc != null && desc.length > 0) ? desc[0] : null;
        String kind = (desc != null && desc.length > 1) ? desc[1] : null;
        boolean streamDrm = desc != null && desc.length > 2 && "1".equals(desc[2]);
        String cacheKey = (desc != null && desc.length > 3) ? desc[3] : null;

        Object[] caches = PlaybackBridge.getStreamCaches(base, mediaItem);
        Object sc = (caches != null && caches.length > 0) ? caches[0] : null;
        Object oc = (caches != null && caches.length > 1) ? caches[1] : null;
        Object cdf = (caches != null && caches.length > 2) ? caches[2] : null;
        Object odf = (caches != null && caches.length > 3) ? caches[3] : null;

        long dur = exo != null ? PlaybackBridge.getExoDuration(exo) : 0L;
        if (dur <= 0L) dur = PlaybackBridge.extractItemDuration(item);

        String title = AudioProfileStore.getCurrentTrackTitle();
        if (title == null || title.trim().isEmpty()) {
            title = AudioProfileStore.getCurrentTrackLabel();
        }
        if (title == null || title.trim().isEmpty()) {
            title = "SoundCloud_Track";
        }
        return new TrackSnapshot(url, kind, drm || streamDrm, cacheKey, title.trim(), dur,
                sc, oc, cdf, odf, AudioProfileStore.getActiveSettings());
    }

    /** Verifies no DRM and 100% cache availability on a background thread. */
    static void verifyTrackReadyAsync(Activity activity, TrackSnapshot snap, PrepareCallback cb) {
        if (snap == null || snap.url == null || snap.url.isEmpty() || snap.kind == null) {
            cb.onError(str(activity, "morphe_audio_export_no_track", "Play a track first."));
            return;
        }
        if (snap.isDrm || "file_enc".equals(snap.kind)) {
            cb.onError(str(activity, "morphe_audio_export_drm",
                    "This track is protected/encrypted and cannot be exported."));
            return;
        }
        new Thread(() -> {
            try {
                PreparedSource src = verifySource(activity, snap);
                MAIN.post(() -> cb.onReady(snap, src));
            } catch (IOException e) {
                String msg = e.getMessage() != null ? e.getMessage() : "Track is not ready.";
                MAIN.post(() -> cb.onError(msg));
            }
        }, "morphe-export-check").start();
    }

    private static PreparedSource verifySource(Context ctx, TrackSnapshot snap) throws IOException {
        if ("file".equals(snap.kind)) {
            File f = new File(snap.url);
            if (!f.isFile() || f.length() <= 0L) {
                throw new IOException(str(ctx, "morphe_audio_export_file_missing", "Local audio file not found."));
            }
            List<SegmentSpec> list = new ArrayList<>(1);
            list.add(new SegmentSpec(snap.url, 0L, f.length()));
            return new PreparedSource(true, false, list, null, 100);
        }

        // Check if HLS playlist URL
        String lowerUrl = snap.url.toLowerCase(Locale.ROOT);
        boolean looksHls = lowerUrl.contains(".m3u8") || lowerUrl.contains("/hls");
        Object dsFactory = pickFactoryForKey(snap, snap.cacheKey);

        if (looksHls) {
            String playlistText = readTextFromFactory(dsFactory, snap.url);
            if (playlistText == null || !playlistText.contains("#EXTM3U")) {
                throw new IOException(str(ctx, "morphe_audio_export_not_cached",
                        "Track is not fully buffered yet. Wait for it to finish loading."));
            }

            String activePlaylistUrl = snap.url;
            // Handle master playlist by picking the highest bandwidth audio variant.
            if (playlistText.contains("#EXT-X-STREAM-INF")) {
                String variant = pickBestVariantUrl(activePlaylistUrl, playlistText);
                if (variant == null) {
                    throw new IOException(str(ctx, "morphe_audio_export_drm",
                            "Unsupported HLS stream format."));
                }
                activePlaylistUrl = variant;
                String vKey = safeStripKey(variant);
                dsFactory = pickFactoryForKey(snap, vKey);
                playlistText = readTextFromFactory(dsFactory, variant);
                if (playlistText == null || !playlistText.contains("#EXTM3U")) {
                    throw new IOException(str(ctx, "morphe_audio_export_not_cached",
                            "Track is not fully buffered yet. Wait for it to finish loading."));
                }
            }

            List<SegmentSpec> segments = parseHlsSegments(ctx, activePlaylistUrl, playlistText);
            if (segments.isEmpty()) {
                throw new IOException(str(ctx, "morphe_audio_export_not_cached",
                        "Track playlist contains no cached segments yet."));
            }

            int fullyCached = 0;
            Object bestCache = null;
            for (SegmentSpec seg : segments) {
                String key = safeStripKey(seg.url);
                Object hitCache = findCacheContainingSegment(snap, seg, key);
                if (hitCache != null) {
                    fullyCached++;
                    if (bestCache == null) bestCache = hitCache;
                }
            }
            int pct = Math.round((fullyCached * 100f) / segments.size());
            if (fullyCached < segments.size()) {
                throw new IOException(fmt(ctx, "morphe_audio_export_incomplete_hls",
                        "Track is not fully buffered yet (%1$d%%, %2$d/%3$d). Play to the end or wait for buffering.",
                        pct, fullyCached, segments.size()));
            }
            Object chosenFactory = (bestCache == snap.offlineCache && snap.offlineCacheDsFactory != null)
                    ? snap.offlineCacheDsFactory : snap.cacheDsFactory;
            return new PreparedSource(false, true, segments, chosenFactory, 100);
        }

        // Progressive WebStream
        long totalLen = -1L;
        Object hitCache = null;
        if (snap.streamingCache != null) {
            totalLen = queryBestLength(snap.streamingCache, snap.cacheKey, snap.url);
            if (totalLen > 0L) {
                long cached = queryBestSpan(snap.streamingCache, snap.cacheKey, snap.url, 0L, totalLen);
                if (cached >= totalLen) {
                    hitCache = snap.streamingCache;
                } else {
                    int pct = (int) Math.min(99L, (cached * 100L) / totalLen);
                    throw new IOException(fmt(ctx, "morphe_audio_export_incomplete_prog",
                            "Track is not fully buffered yet (%1$d%%). Wait for buffering to finish.", pct));
                }
            }
        }
        if (hitCache == null && snap.offlineCache != null) {
            totalLen = queryBestLength(snap.offlineCache, snap.cacheKey, snap.url);
            if (totalLen > 0L) {
                long cached = queryBestSpan(snap.offlineCache, snap.cacheKey, snap.url, 0L, totalLen);
                if (cached >= totalLen) hitCache = snap.offlineCache;
            }
        }
        if (hitCache == null) {
            throw new IOException(str(ctx, "morphe_audio_export_not_cached",
                    "Track is not fully buffered yet. Wait for it to finish loading."));
        }
        List<SegmentSpec> single = new ArrayList<>(1);
        single.add(new SegmentSpec(snap.url, 0L, totalLen));
        Object fac = (hitCache == snap.offlineCache && snap.offlineCacheDsFactory != null)
                ? snap.offlineCacheDsFactory : snap.cacheDsFactory;
        return new PreparedSource(false, false, single, fac, 100);
    }

    private static Object pickFactoryForKey(TrackSnapshot snap, String key) {
        if (snap.offlineCache != null && key != null) {
            long len = PlaybackBridge.cacheQuerySpan(snap.offlineCache, key, 0L, 1L);
            if (len > 0L && snap.offlineCacheDsFactory != null) {
                return snap.offlineCacheDsFactory;
            }
        }
        return snap.cacheDsFactory != null ? snap.cacheDsFactory : snap.offlineCacheDsFactory;
    }

    private static Object findCacheContainingSegment(TrackSnapshot snap, SegmentSpec seg, String strippedKey) {
        if (snap.offlineCache != null && isSegmentCached(snap.offlineCache, seg, strippedKey)) {
            return snap.offlineCache;
        }
        if (snap.streamingCache != null && isSegmentCached(snap.streamingCache, seg, strippedKey)) {
            return snap.streamingCache;
        }
        return null;
    }

    private static boolean isSegmentCached(Object cache, SegmentSpec seg, String strippedKey) {
        String raw = seg.url;
        if (seg.length > 0L) {
            long c1 = strippedKey != null ? PlaybackBridge.cacheQuerySpan(cache, strippedKey, seg.offset, seg.length) : 0L;
            if (c1 >= seg.length) return true;
            long c2 = PlaybackBridge.cacheQuerySpan(cache, raw, seg.offset, seg.length);
            return c2 >= seg.length;
        }
        long len1 = strippedKey != null ? PlaybackBridge.cacheContentLength(cache, strippedKey) : -1L;
        if (len1 > 0L) {
            return PlaybackBridge.cacheQuerySpan(cache, strippedKey, 0L, len1) >= len1;
        }
        long len2 = PlaybackBridge.cacheContentLength(cache, raw);
        return len2 > 0L && PlaybackBridge.cacheQuerySpan(cache, raw, 0L, len2) >= len2;
    }

    private static long queryBestLength(Object cache, String strippedKey, String rawUrl) {
        long len = strippedKey != null ? PlaybackBridge.cacheContentLength(cache, strippedKey) : -1L;
        if (len > 0L) return len;
        return PlaybackBridge.cacheContentLength(cache, rawUrl);
    }

    private static long queryBestSpan(Object cache, String strippedKey, String rawUrl, long off, long len) {
        long c = strippedKey != null ? PlaybackBridge.cacheQuerySpan(cache, strippedKey, off, len) : 0L;
        if (c > 0L) return c;
        return PlaybackBridge.cacheQuerySpan(cache, rawUrl, off, len);
    }

    private static String safeStripKey(String url) {
        String k = PlaybackBridge.stripCacheKey(url);
        return (k != null && !k.isEmpty()) ? k : url;
    }

    private static String readTextFromFactory(Object dsFactory, String url) {
        if (dsFactory == null || url == null) return null;
        InputStream in = null;
        try {
            in = PlaybackBridge.openStreamInput(dsFactory, url, 0L, -1L);
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) bos.write(buf, 0, n);
                if (bos.size() > 2 * 1024 * 1024) break;
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    private static String pickBestVariantUrl(String masterUrl, String text) {
        String[] lines = text.split("\\r?\\n");
        long bestBw = -1L;
        String bestUrl = null;
        long pendingBw = -1L;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pendingBw = 0L;
                int idx = line.indexOf("BANDWIDTH=");
                if (idx >= 0) {
                    int s = idx + 10;
                    int e = s;
                    while (e < line.length() && Character.isDigit(line.charAt(e))) e++;
                    try {
                        pendingBw = Long.parseLong(line.substring(s, e));
                    } catch (Throwable ignored) {
                    }
                }
            } else if (!line.startsWith("#") && pendingBw >= 0L) {
                if (pendingBw > bestBw) {
                    bestBw = pendingBw;
                    bestUrl = resolveUri(masterUrl, line);
                }
                pendingBw = -1L;
            }
        }
        return bestUrl;
    }

    private static List<SegmentSpec> parseHlsSegments(Context ctx, String playlistUrl, String text) throws IOException {
        List<SegmentSpec> out = new ArrayList<>();
        String[] lines = text.split("\\r?\\n");
        long nextRangeOffset = 0L;
        long pendingRangeLen = -1L;
        long pendingRangeOff = -1L;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-KEY:")) {
                String method = extractAttr(line, "METHOD");
                if (method != null && !"NONE".equalsIgnoreCase(method)) {
                    throw new IOException(str(ctx, "morphe_audio_export_drm",
                            "This track is protected/encrypted and cannot be exported."));
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                String uri = extractAttr(line, "URI");
                if (uri != null && !uri.isEmpty()) {
                    long off = 0L;
                    long len = -1L;
                    String br = extractAttr(line, "BYTERANGE");
                    if (br != null) {
                        long[] parsed = parseByteRange(br, 0L);
                        len = parsed[0];
                        off = parsed[1];
                    }
                    out.add(new SegmentSpec(resolveUri(playlistUrl, uri), off, len));
                }
            } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                long[] parsed = parseByteRange(line.substring("#EXT-X-BYTERANGE:".length()).trim(), nextRangeOffset);
                pendingRangeLen = parsed[0];
                pendingRangeOff = parsed[1];
                nextRangeOffset = pendingRangeOff + pendingRangeLen;
            } else if (!line.startsWith("#")) {
                String resolved = resolveUri(playlistUrl, line);
                out.add(new SegmentSpec(resolved, pendingRangeOff >= 0L ? pendingRangeOff : 0L, pendingRangeLen));
                pendingRangeLen = -1L;
                pendingRangeOff = -1L;
            }
        }
        return out;
    }

    private static String extractAttr(String line, String attr) {
        String key = attr + "=";
        int idx = line.indexOf(key);
        if (idx < 0) return null;
        int s = idx + key.length();
        if (s >= line.length()) return null;
        if (line.charAt(s) == '"') {
            int e = line.indexOf('"', s + 1);
            return e > s ? line.substring(s + 1, e) : null;
        }
        int e = line.indexOf(',', s);
        return (e > s ? line.substring(s, e) : line.substring(s)).trim();
    }

    private static long[] parseByteRange(String s, long defaultOffset) {
        int at = s.indexOf('@');
        if (at >= 0) {
            long len = Long.parseLong(s.substring(0, at).trim());
            long off = Long.parseLong(s.substring(at + 1).trim());
            return new long[]{len, off};
        }
        return new long[]{Long.parseLong(s.trim()), defaultOffset};
    }

    private static String resolveUri(String baseUrl, String ref) {
        try {
            return new URI(baseUrl).resolve(ref).toString();
        } catch (Throwable ignored) {
            return ref;
        }
    }

    // ------------------------------------------------------------ Public Export Runners

    static void runOriginalExport(Activity activity, TrackSnapshot snap, PreparedSource src, Uri treeUri) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final ProgressUi ui = showProgressDialog(activity,
                str(activity, "morphe_audio_exporting_original", "Saving original audio…"),
                cancelled);

        new Thread(() -> {
            File tmpRaw = null;
            File tmpMux = null;
            try {
                File cacheDir = activity.getCacheDir();
                tmpRaw = File.createTempFile("morphe_raw_", ".bin", cacheDir);
                fetchSegmentsToFile(src, tmpRaw, cancelled, p -> ui.update(Math.round(p * 0.70f)));
                checkCancelled(cancelled);

                String ext = detectExtension(tmpRaw, snap.url);
                String mime = mimeForExtension(ext);
                File finalSource = tmpRaw;

                // Remux fMP4 / MPEG-TS HLS segments into a clean seekable container without re-encoding.
                if (src.isHls && (".m4s".equals(ext) || ".ts".equals(ext) || ".m4a".equals(ext))) {
                    tmpMux = File.createTempFile("morphe_remux_", ".m4a", cacheDir);
                    if (remuxAudioTrack(tmpRaw, tmpMux, cancelled)) {
                        finalSource = tmpMux;
                        ext = ".m4a";
                        mime = "audio/mp4";
                    } else if (".m4s".equals(ext)) {
                        ext = ".m4a";
                        mime = "audio/mp4";
                    }
                }
                checkCancelled(cancelled);

                String fileName = sanitizeFileName(snap.title) + ext;
                Uri outUri = SafFolderPickerFragment.createDocumentInTree(activity, treeUri, mime, fileName);
                if (outUri == null) {
                    throw new IOException(str(activity, "morphe_audio_export_dir_err",
                            "Could not create file in selected folder."));
                }
                copyFileToUri(activity, finalSource, outUri, cancelled, p -> ui.update(70 + Math.round(p * 0.30f)));
                ui.done(fmt(activity, "morphe_audio_export_saved_fmt", "Saved: %1$s", fileName));
            } catch (CancelledException ce) {
                ui.done(str(activity, "morphe_audio_export_cancelled", "Export cancelled"));
            } catch (Throwable t) {
                ui.done(fmt(activity, "morphe_audio_export_err_fmt", "Export failed: %1$s",
                        t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
            } finally {
                deleteQuietly(tmpRaw);
                deleteQuietly(tmpMux);
            }
        }, "morphe-export-original").start();
    }

    static void runProcessedExport(Activity activity, TrackSnapshot snap, PreparedSource src, Uri treeUri, Options opt) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final ProgressUi ui = showProgressDialog(activity,
                str(activity, "morphe_audio_exporting_processed", "Exporting processed audio…"),
                cancelled);

        new Thread(() -> {
            File tmpRaw = null;
            File tmpOut = null;
            File tmpWavForMp3 = null;
            try {
                File cacheDir = activity.getCacheDir();
                tmpRaw = File.createTempFile("morphe_src_", ".bin", cacheDir);
                fetchSegmentsToFile(src, tmpRaw, cancelled, p -> ui.update(Math.round(p * 0.15f)));
                checkCancelled(cancelled);

                String ext;
                String mime;
                if (opt.format == Format.WAV) {
                    ext = ".wav";
                    mime = "audio/wav";
                } else if (opt.format == Format.FLAC) {
                    ext = ".flac";
                    mime = "audio/flac";
                } else {
                    ext = ".mp3";
                    mime = "audio/mpeg";
                }

                tmpOut = File.createTempFile("morphe_out_", ext, cacheDir);
                if (opt.format == Format.MP3) {
                    tmpWavForMp3 = File.createTempFile("morphe_mp3in_", ".wav", cacheDir);
                    renderProcessedPipeline(tmpRaw, tmpWavForMp3, Format.WAV, 16, snap.settings,
                            true, cancelled, p -> ui.update(15 + Math.round(p * 0.60f)));
                    checkCancelled(cancelled);
                    ui.update(78);
                    int ch = Math.max(1, Math.min(2, readWavChannels(tmpWavForMp3)));
                    Mp3StreamEncoder.encodeWavToMp3(tmpWavForMp3, tmpOut, opt.mp3BitrateKbps, ch);
                } else {
                    renderProcessedPipeline(tmpRaw, tmpOut, opt.format, opt.bitDepth, snap.settings,
                            false, cancelled, p -> ui.update(15 + Math.round(p * 0.72f)));
                }
                checkCancelled(cancelled);

                String fileName = sanitizeFileName(snap.title) + ext;
                Uri outUri = SafFolderPickerFragment.createDocumentInTree(activity, treeUri, mime, fileName);
                if (outUri == null) {
                    throw new IOException(str(activity, "morphe_audio_export_dir_err",
                            "Could not create file in selected folder."));
                }
                copyFileToUri(activity, tmpOut, outUri, cancelled, p -> ui.update(88 + Math.round(p * 0.12f)));
                ui.done(fmt(activity, "morphe_audio_export_saved_fmt", "Saved: %1$s", fileName));
            } catch (CancelledException ce) {
                ui.done(str(activity, "morphe_audio_export_cancelled", "Export cancelled"));
            } catch (Throwable t) {
                ui.done(fmt(activity, "morphe_audio_export_err_fmt", "Export failed: %1$s",
                        t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
            } finally {
                deleteQuietly(tmpRaw);
                deleteQuietly(tmpWavForMp3);
                deleteQuietly(tmpOut);
            }
        }, "morphe-export-processed").start();
    }

    // ------------------------------------------------------------ Core Decode -> A-B Loop -> DSP -> WSOLA -> Encode

    private interface FloatSink {
        void accept(double[] interleaved, int frames) throws IOException;
        void finish() throws IOException;
    }

    private interface ProgressCallback {
        void onProgress(float fraction);
    }

    private static void renderProcessedPipeline(
            File srcMediaFile,
            File dstFile,
            Format outFormat,
            int bitDepth,
            AudioSettingsSnapshot settings,
            boolean mp3RateGuard,
            AtomicBoolean cancelled,
            ProgressCallback progress
    ) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        File tmpLoopPcm = null;
        try {
            extractor.setDataSource(srcMediaFile.getAbsolutePath());
            int audioTrack = -1;
            MediaFormat inFormat = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat mf = extractor.getTrackFormat(i);
                String mime = mf.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i;
                    inFormat = mf;
                    break;
                }
            }
            if (audioTrack < 0 || inFormat == null) {
                throw new IOException("No audio track found in source media.");
            }
            extractor.selectTrack(audioTrack);

            int sampleRate = inFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int channels = inFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            long durationUs = inFormat.containsKey(MediaFormat.KEY_DURATION)
                    ? inFormat.getLong(MediaFormat.KEY_DURATION) : 0L;

            String mime = inFormat.getString(MediaFormat.KEY_MIME);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(inFormat, null, null, 0);
            codec.start();

            // Isolated live-identical DSP chain + WSOLA speed/pitch engine + optional MP3 <=48kHz downsampler.
            final AudioDspProcessor dsp = AudioDspProcessor.createOfflineInstance(sampleRate, channels);
            final boolean useWsola = Math.abs(settings.speed - 1.0f) >= 0.001f || Math.abs(settings.pitch - 1.0f) >= 0.001f;
            final WsolaEngine wsola = useWsola ? new WsolaEngine() : null;
            if (wsola != null) {
                wsola.configure(sampleRate, channels, 4);
                wsola.setSpeed(settings.speed);
                wsola.setPitch(settings.pitch);
            }

            // MPEG-1 Layer III only supports 32/44.1/48 kHz; guard rare >48 kHz sources cleanly.
            int outSampleRate = sampleRate;
            CubicResampler mp3Downsampler = null;
            if (mp3RateGuard && sampleRate > 48000) {
                outSampleRate = (sampleRate % 44100 == 0) ? 44100 : 48000;
                mp3Downsampler = new CubicResampler();
                mp3Downsampler.configure(sampleRate, outSampleRate, channels);
            }

            final FloatSink sink;
            if (outFormat == Format.FLAC) {
                final FlacStreamEncoder flac = new FlacStreamEncoder(dstFile, outSampleRate, channels, bitDepth);
                sink = new FloatSink() {
                    @Override public void accept(double[] interleaved, int frames) throws IOException {
                        flac.writeFrames(interleaved, frames);
                    }
                    @Override public void finish() throws IOException {
                        flac.finish();
                        flac.close();
                    }
                };
            } else {
                final WavWriter wav = new WavWriter(dstFile, outSampleRate, channels, bitDepth);
                sink = new FloatSink() {
                    @Override public void accept(double[] interleaved, int frames) throws IOException {
                        wav.writeFrames(interleaved, frames);
                    }
                    @Override public void finish() throws IOException {
                        wav.finishAndClose();
                    }
                };
            }

            final double[][] wsolaScratch = {new double[CHUNK_FRAMES * channels * 4]};
            final double[][] rsScratch = {new double[CHUNK_FRAMES * channels * 4]};
            final CubicResampler rsRef = mp3Downsampler;
            final int chFinal = channels;

            final FloatSink pipelineSink = new FloatSink() {
                @Override
                public void accept(double[] interleaved, int frames) throws IOException {
                    if (frames <= 0) return;
                    int kept = dsp.processOffline(interleaved, frames, chFinal, settings);
                    if (kept <= 0) return;
                    double[] curBuf = interleaved;
                    int curFrames = kept;
                    if (wsola != null) {
                        int need = wsola.estimateMaxOfflineOutFrames(curFrames) * chFinal;
                        if (wsolaScratch[0].length < need) wsolaScratch[0] = new double[need];
                        curFrames = wsola.processOfflineDouble(curBuf, curFrames, wsolaScratch[0]);
                        curBuf = wsolaScratch[0];
                        if (curFrames <= 0) return;
                    }
                    if (rsRef != null) {
                        int need = rsRef.estimateMaxOutFrames(curFrames) * chFinal;
                        if (rsScratch[0].length < need) rsScratch[0] = new double[need];
                        curFrames = rsRef.process(curBuf, curFrames, rsScratch[0]);
                        curBuf = rsScratch[0];
                    }
                    if (curFrames > 0) sink.accept(curBuf, curFrames);
                }

                @Override
                public void finish() throws IOException {
                    if (wsola != null) {
                        double[] drain = wsolaScratch[0];
                        int n;
                        while ((n = wsola.drainOfflineDouble(drain)) > 0) {
                            double[] curBuf = drain;
                            int curFrames = n;
                            if (rsRef != null) {
                                int need = rsRef.estimateMaxOutFrames(curFrames) * chFinal;
                                if (rsScratch[0].length < need) rsScratch[0] = new double[need];
                                curFrames = rsRef.process(curBuf, curFrames, rsScratch[0]);
                                curBuf = rsScratch[0];
                            }
                            if (curFrames > 0) sink.accept(curBuf, curFrames);
                        }
                    }
                    sink.finish();
                }
            };

            // Configure A-B Loop slicing (if active).
            boolean abActive = settings.isAbLoopActive();
            long frameA = abActive ? Math.round((settings.abPointAMs / 1000.0) * sampleRate) : -1L;
            long frameB = abActive ? Math.round((settings.abPointBMs / 1000.0) * sampleRate) : -1L;
            boolean abOnly = abActive && settings.abLoopOnly;
            // Infinite loop cannot produce a finite file -> export 1 clean pass of [A..B].
            int passes = abActive
                    ? (settings.abPasses == AudioSettingsSnapshot.AB_PASSES_INFINITE ? 1 : settings.abPasses)
                    : 1;
            long loopLenFrames = abActive ? Math.max(0L, frameB - frameA) : 0L;
            int cfFrames = 0;
            if (abActive && passes > 1 && settings.abCrossfadeSec > 0f && loopLenFrames > 0L) {
                long req = Math.round(settings.abCrossfadeSec * sampleRate);
                cfFrames = (int) Math.min(req, (long) (loopLenFrames * 0.45));
            }
            if (abActive && passes >= 1 && loopLenFrames > 0L) {
                tmpLoopPcm = File.createTempFile("morphe_ab_", ".f32", srcMediaFile.getParentFile());
            }

            final File loopFile = tmpLoopPcm;
            RandomAccessFile loopRaf = loopFile != null ? new RandomAccessFile(loopFile, "rw") : null;
            long loopFramesCaptured = 0L;
            boolean loopEmitted = false;
            long totalDecodedFrames = 0L;

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inEos = false;
            boolean outEos = false;
            int pcmEncoding = inFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    ? inFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) : 2;
            double[] decodeBuf = new double[CHUNK_FRAMES * channels];

            try {
                while (!outEos) {
                    checkCancelled(cancelled);

                    if (!inEos) {
                        int inIdx = codec.dequeueInputBuffer(10_000L);
                        if (inIdx >= 0) {
                            ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                            int sampleSize = extractor.readSampleData(inBuf, 0);
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inEos = true;
                            } else {
                                long pts = extractor.getSampleTime();
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0);
                                extractor.advance();
                            }
                        }
                    }

                    int outIdx = codec.dequeueOutputBuffer(info, 10_000L);
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat of = codec.getOutputFormat();
                        if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                        }
                    } else if (outIdx >= 0) {
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outEos = true;
                        }
                        if (info.size > 0) {
                            ByteBuffer ob = codec.getOutputBuffer(outIdx);
                            ob.order(ByteOrder.nativeOrder());
                            ob.position(info.offset);
                            ob.limit(info.offset + info.size);

                            boolean isFloat = (pcmEncoding == 4);
                            int sampleBytes = isFloat ? 4 : 2;
                            int frameBytes = sampleBytes * channels;
                            int frames = ob.remaining() / frameBytes;
                            if (frames > 0) {
                                int samples = frames * channels;
                                if (decodeBuf.length < samples) decodeBuf = new double[samples];
                                if (isFloat) {
                                    for (int i = 0; i < samples; i++) decodeBuf[i] = ob.getFloat();
                                } else {
                                    for (int i = 0; i < samples; i++) decodeBuf[i] = ob.getShort() / 32768.0;
                                }

                                if (!abActive) {
                                    pipelineSink.accept(decodeBuf, frames);
                                } else {
                                    long chunkStart = totalDecodedFrames;
                                    long chunkEnd = chunkStart + frames;

                                    // Region before A (only in whole-track mode)
                                    if (!abOnly && chunkStart < frameA) {
                                        int take = (int) Math.min(frames, frameA - chunkStart);
                                        pipelineSink.accept(decodeBuf, take);
                                    }

                                    // Region [A, B)
                                    if (passes >= 1 && loopRaf != null && chunkEnd > frameA && chunkStart < frameB) {
                                        int startIdx = (int) Math.max(0L, frameA - chunkStart);
                                        int endIdx = (int) Math.min(frames, frameB - chunkStart);
                                        int take = endIdx - startIdx;
                                        if (take > 0) {
                                            writeFloatFrames(loopRaf, decodeBuf, startIdx, take, channels);
                                            loopFramesCaptured += take;
                                        }
                                    }

                                    // Once we pass B (or finish capturing), emit all repeated passes seamlessly with equal-power crossfade.
                                    if (passes >= 1 && !loopEmitted && chunkEnd >= frameB && loopFramesCaptured > 0L) {
                                        loopEmitted = true;
                                        emitLoopedSection(loopRaf, loopFramesCaptured, channels, passes, cfFrames, cancelled, pipelineSink);
                                    }

                                    // Region after B (only in whole-track mode)
                                    if (!abOnly && chunkEnd > frameB) {
                                        int startIdx = (int) Math.max(0L, frameB - chunkStart);
                                        int take = frames - startIdx;
                                        if (take > 0) {
                                            double[] tail = startIdx == 0 ? decodeBuf
                                                    : Arrays.copyOfRange(decodeBuf, startIdx * channels, frames * channels);
                                            pipelineSink.accept(tail, take);
                                        }
                                    }
                                }
                                totalDecodedFrames += frames;
                                if (durationUs > 0L && info.presentationTimeUs > 0L) {
                                    progress.onProgress(Math.min(1f, (float) info.presentationTimeUs / durationUs));
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false);
                    }
                }

                // Track ended inside [A, B) before frameB: still emit captured loop slice!
                if (abActive && passes >= 1 && !loopEmitted && loopFramesCaptured > 0L && loopRaf != null) {
                    emitLoopedSection(loopRaf, loopFramesCaptured, channels, passes, cfFrames, cancelled, pipelineSink);
                }

                pipelineSink.finish();
            } finally {
                closeQuietly(loopRaf);
            }
        } finally {
            try { if (codec != null) { codec.stop(); codec.release(); } } catch (Throwable ignored) {}
            try { extractor.release(); } catch (Throwable ignored) {}
            deleteQuietly(tmpLoopPcm);
        }
    }

    private static void emitLoopedSection(
            RandomAccessFile loopRaf,
            long totalFrames,
            int channels,
            int passes,
            int cfFrames,
            AtomicBoolean cancelled,
            FloatSink sink
    ) throws IOException {
        if (passes <= 0 || totalFrames <= 0L) return;
        int effCf = passes > 1 ? Math.min(cfFrames, (int) (totalFrames / 2L)) : 0;
        int frameBytes = channels * 4;
        byte[] byteBuf = new byte[CHUNK_FRAMES * frameBytes];
        double[] work = new double[CHUNK_FRAMES * channels];

        double[] headCf = effCf > 0 ? new double[effCf * channels] : null;
        double[] tailCf = effCf > 0 ? new double[effCf * channels] : null;
        if (effCf > 0) {
            readFloatSlice(loopRaf, 0L, effCf, channels, headCf, byteBuf);
            readFloatSlice(loopRaf, totalFrames - effCf, effCf, channels, tailCf, byteBuf);
        }

        double[] blend = effCf > 0 ? new double[effCf * channels] : null;

        for (int p = 0; p < passes; p++) {
            checkCancelled(cancelled);
            long startFrame = (p == 0 || effCf == 0) ? 0L : effCf;
            long endFrame = (p == passes - 1 || effCf == 0) ? totalFrames : (totalFrames - effCf);

            loopRaf.seek(startFrame * frameBytes);
            long rem = endFrame - startFrame;
            while (rem > 0L) {
                checkCancelled(cancelled);
                int chunk = (int) Math.min(CHUNK_FRAMES, rem);
                int bytes = chunk * frameBytes;
                loopRaf.readFully(byteBuf, 0, bytes);
                ByteBuffer bb = ByteBuffer.wrap(byteBuf, 0, bytes).order(ByteOrder.LITTLE_ENDIAN);
                int nSamples = chunk * channels;
                for (int i = 0; i < nSamples; i++) work[i] = bb.getFloat();
                sink.accept(work, chunk);
                rem -= chunk;
            }

            if (p < passes - 1 && effCf > 0) {
                // Equal-power crossfade: cos(t * pi/2) tail + sin(t * pi/2) head
                for (int f = 0; f < effCf; f++) {
                    double t = (double) f / effCf;
                    double gOut = Math.cos(t * Math.PI * 0.5);
                    double gIn = Math.sin(t * Math.PI * 0.5);
                    int base = f * channels;
                    for (int c = 0; c < channels; c++) {
                        blend[base + c] = tailCf[base + c] * gOut + headCf[base + c] * gIn;
                    }
                }
                sink.accept(blend, effCf);
            }
        }
    }

    private static void writeFloatFrames(RandomAccessFile raf, double[] src, int startFrame, int frames, int ch) throws IOException {
        int samples = frames * ch;
        byte[] bytes = new byte[samples * 4];
        ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int base = startFrame * ch;
        for (int i = 0; i < samples; i++) bb.putFloat((float) src[base + i]);
        raf.write(bytes);
    }

    private static void readFloatSlice(RandomAccessFile raf, long startFrame, int frames, int ch, double[] out, byte[] scratch) throws IOException {
        int frameBytes = ch * 4;
        raf.seek(startFrame * frameBytes);
        long rem = frames;
        int dstOff = 0;
        while (rem > 0L) {
            int chunk = (int) Math.min(scratch.length / frameBytes, rem);
            int bytes = chunk * frameBytes;
            raf.readFully(scratch, 0, bytes);
            ByteBuffer bb = ByteBuffer.wrap(scratch, 0, bytes).order(ByteOrder.LITTLE_ENDIAN);
            int samples = chunk * ch;
            for (int i = 0; i < samples; i++) out[dstOff++] = bb.getFloat();
            rem -= chunk;
        }
    }

    // ------------------------------------------------------------ File / Remux / WAV helpers

    private static void fetchSegmentsToFile(PreparedSource src, File out, AtomicBoolean cancelled, ProgressCallback progress) throws IOException {
        byte[] buf = new byte[16384];
        try (BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(out))) {
            int total = src.segments.size();
            for (int i = 0; i < total; i++) {
                checkCancelled(cancelled);
                SegmentSpec seg = src.segments.get(i);
                InputStream in = src.isLocalFile
                        ? new BufferedInputStream(new FileInputStream(seg.url))
                        : PlaybackBridge.openStreamInput(src.chosenDsFactory, seg.url, seg.offset, seg.length);
                if (in == null) {
                    throw new IOException("Failed to open cached audio stream.");
                }
                try {
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        checkCancelled(cancelled);
                        if (n > 0) bos.write(buf, 0, n);
                    }
                } finally {
                    closeQuietly(in);
                }
                progress.onProgress((i + 1f) / Math.max(1, total));
            }
        }
    }

    private static boolean remuxAudioTrack(File srcFile, File dstM4a, AtomicBoolean cancelled) {
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mux = null;
        try {
            ex.setDataSource(srcFile.getAbsolutePath());
            int audioIdx = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && ("audio/mp4a-latm".equals(mime) || "audio/alac".equals(mime))) {
                    audioIdx = i;
                    fmt = f;
                    break;
                }
            }
            if (audioIdx < 0 || fmt == null) return false;
            ex.selectTrack(audioIdx);
            mux = new MediaMuxer(dstM4a.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int muxTrack = mux.addTrack(fmt);
            mux.start();

            ByteBuffer buf = ByteBuffer.allocate(256 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                checkCancelled(cancelled);
                int sz = ex.readSampleData(buf, 0);
                if (sz < 0) break;
                info.offset = 0;
                info.size = sz;
                info.presentationTimeUs = Math.max(0L, ex.getSampleTime());
                info.flags = ex.getSampleFlags();
                mux.writeSampleData(muxTrack, buf, info);
                ex.advance();
            }
            mux.stop();
            return dstM4a.length() > 0L;
        } catch (Throwable ignored) {
            return false;
        } finally {
            try { if (mux != null) mux.release(); } catch (Throwable ignored) {}
            try { ex.release(); } catch (Throwable ignored) {}
        }
    }

    private static void copyFileToUri(Context ctx, File src, Uri dstUri, AtomicBoolean cancelled, ProgressCallback progress) throws IOException {
        long total = Math.max(1L, src.length());
        long copied = 0L;
        byte[] buf = new byte[16384];
        try (InputStream in = new BufferedInputStream(new FileInputStream(src));
             OutputStream out = ctx.getContentResolver().openOutputStream(dstUri, "w")) {
            if (out == null) throw new IOException("Cannot open output stream.");
            int n;
            while ((n = in.read(buf)) >= 0) {
                checkCancelled(cancelled);
                if (n > 0) {
                    out.write(buf, 0, n);
                    copied += n;
                    progress.onProgress(Math.min(1f, (float) copied / total));
                }
            }
            out.flush();
        }
    }

    private static String detectExtension(File f, String url) {
        byte[] head = new byte[12];
        int n = 0;
        try (FileInputStream fis = new FileInputStream(f)) {
            n = fis.read(head);
        } catch (Throwable ignored) {
        }
        if (n >= 3 && head[0] == 'I' && head[1] == 'D' && head[2] == '3') return ".mp3";
        if (n >= 2 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xE0) == 0xE0) return ".mp3";
        if (n >= 8 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') return ".m4a";
        if (n >= 4 && head[0] == 'O' && head[1] == 'g' && head[2] == 'g' && head[3] == 'S') return ".ogg";
        if (n >= 4 && head[0] == 'f' && head[1] == 'L' && head[2] == 'a' && head[3] == 'C') return ".flac";
        if (n >= 1 && head[0] == 0x47) return ".ts";
        if (url != null) {
            String l = url.toLowerCase(Locale.ROOT);
            if (l.contains(".mp3")) return ".mp3";
            if (l.contains(".m4a") || l.contains(".mp4")) return ".m4a";
            if (l.contains(".opus") || l.contains(".ogg")) return ".ogg";
            if (l.contains(".flac")) return ".flac";
        }
        return ".mp3";
    }

    private static String mimeForExtension(String ext) {
        if (".m4a".equals(ext) || ".m4s".equals(ext)) return "audio/mp4";
        if (".ogg".equals(ext)) return "audio/ogg";
        if (".flac".equals(ext)) return "audio/flac";
        if (".wav".equals(ext)) return "audio/wav";
        if (".ts".equals(ext)) return "video/mp2t";
        return "audio/mpeg";
    }

    private static int readWavChannels(File wav) {
        try (RandomAccessFile raf = new RandomAccessFile(wav, "r")) {
            raf.seek(22L);
            int lo = raf.read();
            int hi = raf.read();
            return Math.max(1, (hi << 8) | lo);
        } catch (Throwable ignored) {
            return 2;
        }
    }

    private static String sanitizeFileName(String raw) {
        if (raw == null) return "SoundCloud_Track";
        String cleaned = raw.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1F]", "_").trim();
        while (cleaned.endsWith(".") || cleaned.endsWith(" ")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        if (cleaned.length() > 160) cleaned = cleaned.substring(0, 160).trim();
        return cleaned.isEmpty() ? "SoundCloud_Track" : cleaned;
    }

    private static final class WavWriter {
        private final RandomAccessFile raf;
        private final int sampleRate;
        private final int channels;
        private final int bitDepth; // 16, 24, or 32 (IEEE float)
        private final byte[] outBuf = new byte[16384];
        private long dataBytes;

        WavWriter(File file, int sampleRate, int channels, int bitDepth) throws IOException {
            this.raf = new RandomAccessFile(file, "rw");
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.bitDepth = bitDepth;
            raf.write(new byte[44]); // placeholder header
        }

        void writeFrames(double[] interleaved, int frames) throws IOException {
            int samples = frames * channels;
            int bytesPerSample = bitDepth / 8;
            int pos = 0;

            for (int i = 0; i < samples; i++) {
                double v = interleaved[i];
                if (v > 1.0) v = 1.0;
                else if (v < -1.0) v = -1.0;

                if (bitDepth == 32) {
                    int bits = Float.floatToRawIntBits((float) v);
                    outBuf[pos++] = (byte) (bits & 0xFF);
                    outBuf[pos++] = (byte) ((bits >>> 8) & 0xFF);
                    outBuf[pos++] = (byte) ((bits >>> 16) & 0xFF);
                    outBuf[pos++] = (byte) ((bits >>> 24) & 0xFF);
                } else if (bitDepth == 24) {
                    int s = (int) Math.round(v * 8388607.0);
                    if (s > 8388607) s = 8388607;
                    if (s < -8388608) s = -8388608;
                    outBuf[pos++] = (byte) (s & 0xFF);
                    outBuf[pos++] = (byte) ((s >>> 8) & 0xFF);
                    outBuf[pos++] = (byte) ((s >>> 16) & 0xFF);
                } else {
                    int s = (int) Math.round(v * 32767.0);
                    if (s > 32767) s = 32767;
                    if (s < -32768) s = -32768;
                    outBuf[pos++] = (byte) (s & 0xFF);
                    outBuf[pos++] = (byte) ((s >>> 8) & 0xFF);
                }

                if (pos + bytesPerSample > outBuf.length) {
                    raf.write(outBuf, 0, pos);
                    dataBytes += pos;
                    pos = 0;
                }
            }
            if (pos > 0) {
                raf.write(outBuf, 0, pos);
                dataBytes += pos;
            }
        }

        void finishAndClose() throws IOException {
            int audioFormat = (bitDepth == 32) ? 3 : 1;
            int blockAlign = channels * (bitDepth / 8);
            long byteRate = (long) sampleRate * blockAlign;
            long riffSize = 36L + dataBytes;

            ByteBuffer hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            hdr.put(new byte[]{'R', 'I', 'F', 'F'});
            hdr.putInt((int) riffSize);
            hdr.put(new byte[]{'W', 'A', 'V', 'E'});
            hdr.put(new byte[]{'f', 'm', 't', ' '});
            hdr.putInt(16);
            hdr.putShort((short) audioFormat);
            hdr.putShort((short) channels);
            hdr.putInt(sampleRate);
            hdr.putInt((int) byteRate);
            hdr.putShort((short) blockAlign);
            hdr.putShort((short) bitDepth);
            hdr.put(new byte[]{'d', 'a', 't', 'a'});
            hdr.putInt((int) dataBytes);

            raf.seek(0L);
            raf.write(hdr.array());
            raf.close();
        }
    }

    // ------------------------------------------------------------ Progress UI & Utils

    private static final class ProgressUi {
        final Activity activity;
        final AlertDialog dialog;
        final ProgressBar bar;
        final TextView pctText;

        ProgressUi(Activity activity, AlertDialog dialog, ProgressBar bar, TextView pctText) {
            this.activity = activity;
            this.dialog = dialog;
            this.bar = bar;
            this.pctText = pctText;
        }

        void update(int pct) {
            int clamped = Math.max(0, Math.min(100, pct));
            MAIN.post(() -> {
                bar.setProgress(clamped);
                pctText.setText(clamped + "%");
            });
        }

        void done(String toastMsg) {
            MAIN.post(() -> {
                try {
                    if (dialog.isShowing()) dialog.dismiss();
                } catch (Throwable ignored) {
                }
                Toast.makeText(activity.getApplicationContext(), toastMsg, Toast.LENGTH_LONG).show();
            });
        }
    }

    private static ProgressUi showProgressDialog(Activity activity, String title, AtomicBoolean cancelled) {
        float d = activity.getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding((int) (20 * d), (int) (14 * d), (int) (20 * d), (int) (8 * d));

        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView pct = new TextView(activity);
        pct.setText("0%");
        pct.setGravity(Gravity.END);
        pct.setTextColor(0xFFFFFFFF);
        pct.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = (int) (6 * d);
        root.addView(pct, plp);

        AlertDialog dlg = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setView(root)
                .setCancelable(false)
                .setNegativeButton(str(activity, "morphe_audio_btn_cancel", "Cancel"), (di, w) -> cancelled.set(true))
                .create();
        dlg.setOnShowListener(di -> {
            if (dlg.getButton(AlertDialog.BUTTON_NEGATIVE) != null) {
                dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(0xFFFFFFFF);
            }
        });
        dlg.show();
        return new ProgressUi(activity, dlg, bar, pct);
    }

    private static final class CancelledException extends IOException {}

    private static void checkCancelled(AtomicBoolean cancelled) throws CancelledException {
        if (cancelled.get()) throw new CancelledException();
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) try { c.close(); } catch (Throwable ignored) {}
    }

    private static void deleteQuietly(File f) {
        if (f != null && f.exists()) {
            try { f.delete(); } catch (Throwable ignored) {}
        }
    }

    private static String str(Context ctx, String key, String en) {
        return PatchStrings.get(ctx, key, en);
    }

    private static String fmt(Context ctx, String key, String en, Object... args) {
        return PatchStrings.fmt(ctx, key, en, args);
    }
}
