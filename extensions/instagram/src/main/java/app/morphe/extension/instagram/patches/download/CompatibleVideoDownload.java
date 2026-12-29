/*
 * Copyright (C) 2026 Meloneko
 *
 * Self-contained background download + hardware H.264 conversion + MediaMuxer save helper for
 * HD VP9/AV1 Instagram videos when "Save compatible MP4 videos" and "Convert VP9/AV1 to H.264"
 * are enabled. Falls back cleanly to MediaDownloader with the best H.264 rendition on any failure.
 */
package app.morphe.extension.instagram.patches.download;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.morphe.extension.crimera.legacydownloader.DownloadRequest;
import app.morphe.extension.crimera.legacydownloader.MediaDownloader;
import app.morphe.extension.instagram.entity.DashVideoData;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;

final class CompatibleVideoDownload {
    private static final String CACHE_DIR = "meloneko-convert";
    private static final long MAX_BYTES = 200L * 1024L * 1024L;
    private static final long KEEP_FREE_BYTES = 128L * 1024L * 1024L;
    private static final long STALE_CACHE_MS = 60L * 60L * 1000L;
    private static final int MUX_BUFFER_BYTES = 2 * 1024 * 1024;
    private static final int TIMEOUT_MS = 30_000;

    private static final Map<DownloadRequest, DashVideoData> TAGGED =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "meloneko-video-convert");
        t.setDaemon(true);
        return t;
    });

    private CompatibleVideoDownload() {
    }

    static void tag(DownloadRequest request, DashVideoData track) {
        if (request == null || track == null) return;
        TAGGED.put(request, track);
    }

    static boolean tryHandle(Context context, DownloadRequest request) {
        DashVideoData track = TAGGED.remove(request);
        if (track == null || !VideoConvert.canConvert(track)) return false;
        // WhatsApp/CapCut reject Opus-in-MP4 and MediaMuxer may refuse it on older Android.
        if ("audio/opus".equals(track.getAudioCodec())) return false;
        Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        Utils.showToastShort("Converting HD video to H.264…");
        EXECUTOR.execute(() -> run(appCtx, request, track));
        return true;
    }

    private static void run(Context appCtx, DownloadRequest request, DashVideoData track) {
        File dir = new File(appCtx.getCacheDir(), CACHE_DIR);
        if (!dir.mkdirs() && !dir.isDirectory()) {
            fallback(appCtx, request);
            return;
        }
        removeStale(dir);
        long id = System.nanoTime();
        File rawVideo = new File(dir, "in_" + id + ".mp4");
        File rawAudio = track.getAudioUrl() != null ? new File(dir, "aud_" + id + ".mp4") : null;
        File convertedVideo = new File(dir, "h264_" + id + ".mp4");
        File muxed = new File(dir, "out_" + id + ".mp4");
        try {
            if (dir.getUsableSpace() < KEEP_FREE_BYTES) {
                throw new IOException("Insufficient free cache space");
            }
            String ua = InstagramDownloadBatch.userAgent(appCtx);
            fetchToFile(request, track.getUrl(), rawVideo, ua);
            if (rawAudio != null) {
                fetchToFile(request, track.getAudioUrl(), rawAudio, ua);
            }
            if (dir.getUsableSpace() < KEEP_FREE_BYTES) {
                throw new IOException("Insufficient free cache space for conversion");
            }
            if (!VideoConvert.convert(rawVideo, convertedVideo, track.getBitrate(), track.isHdr())) {
                throw new IOException("VideoConvert returned false");
            }
            muxFiles(convertedVideo, rawAudio, muxed);
            boolean saved = saveToDownloads(appCtx, request, muxed);
            Utils.showToastShort(saved ? "Saved compatible HD video" : "Already downloaded — skipped");
        } catch (Throwable t) {
            Logger.printException(() -> "Compatible HD convert failed; falling back to H.264 download", t);
            fallback(appCtx, request);
        } finally {
            deleteQuietly(rawVideo);
            if (rawAudio != null) deleteQuietly(rawAudio);
            deleteQuietly(convertedVideo);
            deleteQuietly(muxed);
        }
    }

    private static void removeStale(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - STALE_CACHE_MS;
        for (File file : files) {
            try {
                if (file.isFile() && file.lastModified() < cutoff) //noinspection ResultOfMethodCallIgnored
                    file.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void fallback(Context appCtx, DownloadRequest request) {
        MediaDownloader.shared(appCtx).enqueueBatch(Collections.singletonList(request), r -> {
            r.localSource = url -> {
                if (url == null || url.isEmpty()) return null;
                DownloadRequest.DashIndex index = r.dashIndex(url);
                if (index != null) return InstagramVideoCache.openTrack(url, index);
                InputStream img = InstagramImageCache.open(url);
                return img != null ? img : InstagramVideoCache.open(url);
            };
            r.userAgent = InstagramDownloadBatch::userAgent;
            if (r.prepareQualitySources != null) {
                r.prepareQualitySources.run();
                r.prepareQualitySources = null;
            }
            return true;
        });
    }

    private static void fetchToFile(DownloadRequest request, String url, File out, String userAgent)
            throws IOException {
        if (url == null || !url.toLowerCase(java.util.Locale.US).startsWith("https://")) {
            throw new IOException("Unsupported media URL");
        }
        // Reuse Instagram cache if already downloaded.
        InputStream cached = null;
        try {
            DownloadRequest.DashIndex index = request.dashIndex(url);
            cached = index != null ? InstagramVideoCache.openTrack(url, index) : InstagramVideoCache.open(url);
        } catch (Throwable ignored) {
        }
        if (cached != null) {
            try (InputStream in = cached; FileOutputStream fos = new FileOutputStream(out)) {
                copyBounded(in, fos, MAX_BYTES);
                return;
            }
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);
        conn.setInstanceFollowRedirects(true);
        if (userAgent != null && !userAgent.isEmpty()) conn.setRequestProperty("User-Agent", userAgent);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            try (InputStream in = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(out)) {
                copyBounded(in, fos, MAX_BYTES);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static void copyBounded(InputStream in, OutputStream out, long maxBytes) throws IOException {
        byte[] buf = new byte[16 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) throw new IOException("Media exceeded size limit");
            out.write(buf, 0, n);
        }
    }

    private static void muxFiles(File videoFile, File audioFile, File outFile) throws IOException {
        MediaExtractor videoEx = null;
        MediaExtractor audioEx = null;
        MediaMuxer muxer = null;
        boolean started = false;
        Throwable failure = null;
        try {
            videoEx = new MediaExtractor();
            videoEx.setDataSource(videoFile.getPath());
            MediaFormat vFmt = VideoConvert.selectTrack(videoEx, "video/");
            if (vFmt == null) throw new IOException("Converted video has no video track");

            MediaFormat aFmt = null;
            if (audioFile != null && audioFile.exists() && audioFile.length() > 0) {
                audioEx = new MediaExtractor();
                audioEx.setDataSource(audioFile.getPath());
                aFmt = VideoConvert.selectTrack(audioEx, "audio/");
            }

            muxer = new MediaMuxer(outFile.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vTrack = muxer.addTrack(vFmt);
            int aTrack = aFmt != null ? muxer.addTrack(aFmt) : -1;
            muxer.start();
            started = true;

            ByteBuffer buf = ByteBuffer.allocateDirect(MUX_BUFFER_BYTES);
            copySamples(videoEx, muxer, vTrack, buf);
            if (aTrack >= 0 && audioEx != null) {
                copySamples(audioEx, muxer, aTrack, buf);
            }
        } catch (Throwable t) {
            failure = t;
            throw t;
        } finally {
            Throwable closing = failure;
            if (muxer != null) {
                if (started) closing = VideoConvert.attempt(closing, muxer::stop);
                closing = VideoConvert.attempt(closing, muxer::release);
            }
            if (videoEx != null) closing = VideoConvert.attempt(closing, videoEx::release);
            if (audioEx != null) closing = VideoConvert.attempt(closing, audioEx::release);
            if (failure == null && closing != null) {
                throw new IOException("Failed to finish muxed MP4", closing);
            }
        }
    }

    private static void copySamples(MediaExtractor extractor, MediaMuxer muxer, int track, ByteBuffer buf) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            buf.clear();
            int size = extractor.readSampleData(buf, 0);
            if (size < 0) break;
            info.offset = 0;
            info.size = size;
            info.presentationTimeUs = Math.max(0L, extractor.getSampleTime());
            info.flags = (extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
            buf.limit(size);
            muxer.writeSampleData(track, buf, info);
            extractor.advance();
        }
    }

    private static boolean saveToDownloads(Context ctx, DownloadRequest request, File muxed) throws IOException {
        String name = request.fileName != null && !request.fileName.isEmpty()
                ? request.fileName : "instagram_" + System.currentTimeMillis() + ".mp4";
        if (!name.toLowerCase(java.util.Locale.US).endsWith(".mp4")) name += ".mp4";
        String relative = Environment.DIRECTORY_DOWNLOADS + "/Instagram"
                + (request.subFolder != null && !request.subFolder.isEmpty() ? "/" + request.subFolder : "");

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver cr = ctx.getContentResolver();
            String relativeWithSlash = relative.endsWith("/") ? relative : relative + "/";
            Uri existing = findMediaStoreEntry(cr, name, relativeWithSlash);
            if (existing != null) {
                if (request.conflictPolicy == DownloadRequest.ConflictPolicy.SKIP) return false;
                if (request.conflictPolicy == DownloadRequest.ConflictPolicy.OVERWRITE) {
                    try {
                        cr.delete(existing, null, null);
                    } catch (Throwable ignored) {
                    }
                }
            }
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Downloads.RELATIVE_PATH, relative);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("MediaStore insert returned null");
            try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "w")) {
                if (pfd == null) throw new IOException("Failed to open output descriptor");
                try (FileInputStream in = new FileInputStream(muxed);
                     FileOutputStream out = new FileOutputStream(pfd.getFileDescriptor())) {
                    copyBounded(in, out, MAX_BYTES);
                }
            } catch (Throwable t) {
                cr.delete(uri, null, null);
                throw t;
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            cr.update(uri, done, null, null);
            return true;
        }
        File targetDir = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                request.subFolder != null && !request.subFolder.isEmpty()
                        ? "Instagram/" + request.subFolder : "Instagram");
        if (!targetDir.mkdirs() && !targetDir.isDirectory()) {
            throw new IOException("Failed to create download folder");
        }
        File target = new File(targetDir, name);
        if (target.exists()) {
            if (request.conflictPolicy == DownloadRequest.ConflictPolicy.SKIP) return false;
            if (request.conflictPolicy == DownloadRequest.ConflictPolicy.OVERWRITE) {
                deleteQuietly(target);
            } else {
                target = uniqueLegacyFile(targetDir, name);
            }
        }
        try (FileInputStream in = new FileInputStream(muxed); FileOutputStream out = new FileOutputStream(target)) {
            copyBounded(in, out, MAX_BYTES);
        }
        try {
            MediaScannerConnection.scanFile(ctx, new String[]{target.getAbsolutePath()},
                    new String[]{"video/mp4"}, null);
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static Uri findMediaStoreEntry(ContentResolver cr, String displayName, String relativePath) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null;
        String[] projection = {MediaStore.Downloads._ID};
        String selection = MediaStore.Downloads.DISPLAY_NAME + " = ? AND " + MediaStore.Downloads.RELATIVE_PATH + " = ?";
        try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection,
                selection, new String[]{displayName, relativePath}, null)) {
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0);
                return Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, Long.toString(id));
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static File uniqueLegacyFile(File dir, String fileName) {
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            File candidate = new File(dir, base + " (" + i + ")" + ext);
            if (!candidate.exists()) return candidate;
        }
        return new File(dir, base + "_" + System.currentTimeMillis() + ext);
    }

    private static void deleteQuietly(File file) {
        try {
            if (file.exists()) //noinspection ResultOfMethodCallIgnored
                file.delete();
        } catch (Throwable ignored) {
        }
    }
}
