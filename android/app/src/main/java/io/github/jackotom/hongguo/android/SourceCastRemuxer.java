package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Optional compatibility mode for external 21 sources: downloads HLS segments,
 *  decrypts AES-128, strips fake headers, and remuxes MPEG-TS (H.264/HEVC + AAC)
 *  into a standard ISO MP4 via Android MediaExtractor + MediaMuxer. */
final class SourceCastRemuxer {
    static final long DLNA_MAX_BYTES = 256L * 1024 * 1024;
    static final long BROWSER_MAX_BYTES = 96L * 1024 * 1024;
    private static final long CACHE_BUDGET_BYTES = 384L * 1024 * 1024;
    private static final int MAX_SAMPLE_BYTES = 8 * 1024 * 1024;
    private static final long MAX_SAMPLES = 2_000_000L;
    private static final long CONTAINER_RESERVE = 2L * 1024 * 1024;
    private static final long SAMPLE_TABLE_RESERVE = 64L;
    private static final Semaphore SERIAL = new Semaphore(1, true);
    private static final Map<String, Integer> PINS = new HashMap<>();

    private SourceCastRemuxer() { }

    static final class CachedMp4 {
        final File file;
        final Runnable retain;
        final Runnable release;
        CachedMp4(File file, Runnable retain, Runnable release) {
            this.file = file;
            this.retain = retain;
            this.release = release;
        }
    }

    static CachedMp4 prepare(Context context, String seriesId, String episodeId,
                             SourceCastProxy.Entry entry, long maxBytes, BooleanSupplier alive) throws Exception {
        if (entry == null || !entry.hls) throw new IOException("仅 HLS 外源需要转 MP4");
        if (entry.hasInitMap) throw new IOException("该片源为分段 MP4 HLS，请切换「代理直投」模式投屏");
        File dir = cacheDir(context);
        String name = sha256(seriesId + "\n" + episodeId + "\nv1") + ".mp4";
        File target = new File(dir, name);
        pin(name);
        boolean handedOff = false;
        try {
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
            check(alive, deadline);
            if (target.isFile() && target.length() > 0 && target.length() <= maxBytes) {
                try {
                    DlnaSessionFile.validate(target);
                    target.setLastModified(System.currentTimeMillis());
                    CachedMp4 hit = new CachedMp4(target, () -> pin(name), () -> unpin(dir, name));
                    handedOff = true;
                    return hit;
                } catch (IOException invalid) {
                    if (!target.delete() && target.exists()) throw new IOException("清理失效外源缓存失败");
                }
            }
            boolean acquired = false;
            try {
                while (!acquired) {
                    check(alive, deadline);
                    acquired = SERIAL.tryAcquire(100, TimeUnit.MILLISECONDS);
                }
                check(alive, deadline);
                pruneIdle(dir, maxBytes);
                if (target.isFile() && target.length() > 0 && target.length() <= maxBytes) {
                    try {
                        DlnaSessionFile.validate(target);
                        target.setLastModified(System.currentTimeMillis());
                        CachedMp4 hit = new CachedMp4(target, () -> pin(name), () -> unpin(dir, name));
                        handedOff = true;
                        return hit;
                    } catch (IOException ignored) {
                        target.delete();
                    }
                }
                File scratch = new File(dir, "work");
                if (LegacyFiles.isSymbolicLink(scratch) || (!scratch.isDirectory() && !scratch.mkdirs())) {
                    throw new IOException("外源转码临时目录创建失败");
                }
                File tsFile = new File(scratch, "source.ts");
                File partFile = new File(dir, name + ".part");
                removeQuietly(tsFile);
                removeQuietly(partFile);
                try {
                    downloadSegmentsToTs(entry, tsFile, maxBytes, alive, deadline);
                    remuxTsToMp4(tsFile, partFile, maxBytes, alive, deadline);
                    DlnaSessionFile.validate(partFile);
                    if (partFile.length() > maxBytes) {
                        throw new IOException("本集转 MP4 后超出大小限制（" + (maxBytes / (1024 * 1024)) + " MB），请切回「代理直投」模式");
                    }
                    LegacyFiles.move(partFile, target, true);
                    target.setLastModified(System.currentTimeMillis());
                } finally {
                    removeQuietly(tsFile);
                    removeQuietly(partFile);
                }
                CachedMp4 built = new CachedMp4(target, () -> pin(name), () -> unpin(dir, name));
                handedOff = true;
                return built;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("外源转 MP4 已取消");
            } finally {
                if (acquired) SERIAL.release();
            }
        } finally {
            if (!handedOff) unpin(dir, name);
        }
    }

    static void pruneIdle(Context context) {
        try { pruneIdle(cacheDir(context), 0L); } catch (IOException ignored) { }
    }

    private static File cacheDir(Context context) throws IOException {
        File dir = new File(context.getApplicationContext().getCacheDir(), "ext-cast-mp4");
        if (LegacyFiles.isSymbolicLink(dir)) throw new IOException("外源缓存目录无效");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("外源缓存目录创建失败");
        return dir;
    }

    private static synchronized void pin(String name) {
        PINS.put(name, PINS.getOrDefault(name, 0) + 1);
    }

    private static void unpin(File dir, String name) {
        synchronized (SourceCastRemuxer.class) {
            int count = PINS.getOrDefault(name, 0);
            if (count <= 1) PINS.remove(name);
            else PINS.put(name, count - 1);
        }
        try { pruneIdle(dir, 0L); } catch (IOException ignored) { }
    }

    private static synchronized void pruneIdle(File dir, long reserveBytes) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        List<File> cached = new ArrayList<>();
        long total = 0;
        for (File f : files) {
            if (!f.isFile() || !f.getName().endsWith(".mp4")) continue;
            cached.add(f);
            total += f.length();
        }
        cached.sort(Comparator.comparingLong(File::lastModified));
        long budget = Math.max(0L, CACHE_BUDGET_BYTES - reserveBytes);
        int idleKept = 0;
        for (int i = cached.size() - 1; i >= 0; i--) {
            File f = cached.get(i);
            if (PINS.containsKey(f.getName())) continue;
            idleKept++;
            if (idleKept > 2 || total > budget) {
                total -= f.length();
                f.delete();
            }
        }
    }

    private static void downloadSegmentsToTs(SourceCastProxy.Entry entry, File outputTs, long maxBytes,
                                             BooleanSupplier alive, long deadlineNanos) throws IOException {
        List<SourceCastProxy.SegmentSpec> segments = entry.segmentList();
        if (segments.isEmpty()) throw new IOException("外源清单没有可转码分片");
        long written = 0;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(outputTs), 65536)) {
            for (SourceCastProxy.SegmentSpec seg : segments) {
                check(alive, deadlineNanos);
                if (seg.initMap) throw new IOException("该片源为分段 MP4 HLS，请切换「代理直投」模式投屏");
                long remaining = maxBytes - written;
                if (remaining <= 0) {
                    throw new IOException("本集体积超过转 MP4 限制（" + (maxBytes / (1024 * 1024)) + " MB），请切回「代理直投」模式");
                }
                int segCap = (int) Math.min(SourceCastProxy.MAX_ENCRYPTED_SEGMENT_BYTES, remaining);
                byte[] raw;
                try (SourceCastProxy.UpstreamReply reply = entry.upstream.open(entry.session, seg.uri, "GET", seg.byteRangeHeader, deadlineNanos, alive)) {
                    if (reply.code != 200 && reply.code != 206) throw new IOException("外源分片下载失败（HTTP " + reply.code + "）");
                    raw = SourceCastProxy.readBounded(reply.stream, segCap, alive, deadlineNanos);
                }
                byte[] plain = seg.keyUri != null
                    ? SourceCastProxy.decryptAes128(raw, entry.fetchKey(seg.keyUri, deadlineNanos, alive), seg.iv)
                    : raw;
                try {
                    int offset = SourceCastProxy.findTsOffset(plain, plain.length);
                    int len = plain.length - offset;
                    if (len <= 0 || len < 188 || plain[offset] != 0x47) {
                        throw new IOException("外源分片不是标准 MPEG-TS，请切换「代理直投」模式");
                    }
                    // Trim trailing incomplete TS packet bytes if any CDN appends padding.
                    len -= (len % 188);
                    if (len > remaining) {
                        throw new IOException("本集体积超过转 MP4 限制（" + (maxBytes / (1024 * 1024)) + " MB），请切回「代理直投」模式");
                    }
                    out.write(plain, offset, len);
                    written += len;
                } finally {
                    if (seg.keyUri != null) Arrays.fill(plain, (byte) 0);
                }
            }
            out.flush();
        }
        if (written < 188) throw new IOException("外源视频分片为空");
    }

    private static final class TrackState {
        final int inputIndex;
        final MediaFormat format;
        final boolean video;
        int outputIndex;
        long firstAdjusted = -1;
        long lastAdjusted = -1;
        long lastRaw = -1;
        long samples;

        TrackState(int inputIndex, MediaFormat format, boolean video) {
            this.inputIndex = inputIndex;
            this.format = format;
            this.video = video;
        }
    }

    static void remuxTsToMp4(File sourceTs, File destinationMp4, long maxBytes,
                             BooleanSupplier alive, long deadlineNanos) throws IOException {
        if (sourceTs == null || destinationMp4 == null) throw new IOException("转码文件参数无效");
        boolean success = false;
        MediaExtractor extractor = null;
        MediaMuxer muxer = null;
        try {
            check(alive, deadlineNanos);
            if (!sourceTs.isFile() || sourceTs.length() <= 0 || sourceTs.length() > maxBytes) {
                throw new IOException("外源临时 TS 文件无效或超限");
            }
            ByteBuffer buffer = ByteBuffer.allocateDirect(MAX_SAMPLE_BYTES);
            extractor = openExtractor(sourceTs);
            List<TrackState> tracks = selectTracks(extractor);
            muxer = new MediaMuxer(destinationMp4.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            for (TrackState track : tracks) {
                track.outputIndex = muxer.addTrack(track.format);
            }
            muxer.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long origin = -1;
            long discontinuityOffset = 0;
            long maxRawSeen = -1;
            long totalPayload = 0;
            long totalSamples = 0;
            while (true) {
                check(alive, deadlineNanos);
                int trackIdx = extractor.getSampleTrackIndex();
                if (trackIdx < 0) break;
                TrackState track = null;
                for (TrackState candidate : tracks) {
                    if (candidate.inputIndex == trackIdx) { track = candidate; break; }
                }
                if (track == null) {
                    if (!extractor.advance()) break;
                    continue;
                }
                int flags = extractor.getSampleFlags();
                if ((flags & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) throw new IOException("不支持加密媒体样本");
                buffer.clear();
                int size = extractor.readSampleData(buffer, 0);
                if (size <= 0) {
                    if (!extractor.advance()) break;
                    continue;
                }
                if (size > MAX_SAMPLE_BYTES) throw new IOException("媒体样本大小超限");
                long rawTime = extractor.getSampleTime();
                if (rawTime < 0) rawTime = Math.max(0L, track.lastRaw);
                if (origin < 0) origin = rawTime;
                // Handle #EXT-X-DISCONTINUITY timestamp resets smoothly without losing A/V sync.
                if (maxRawSeen >= 0 && rawTime + 2_000_000L < maxRawSeen && track.lastRaw >= 0 && rawTime + 1_000_000L < track.lastRaw) {
                    discontinuityOffset += (maxRawSeen - rawTime) + 40_000L;
                    maxRawSeen = rawTime;
                }
                if (rawTime > maxRawSeen) maxRawSeen = rawTime;
                long adjusted = (rawTime - origin) + discontinuityOffset;
                if (adjusted < 0) adjusted = 0;
                // Keep audio timestamps non-decreasing; AVC/HEVC B-frames may reorder PTS slightly.
                if (!track.video && track.lastAdjusted >= 0 && adjusted < track.lastAdjusted) {
                    adjusted = track.lastAdjusted;
                }
                track.lastRaw = rawTime;
                if (track.firstAdjusted < 0) track.firstAdjusted = adjusted;
                track.lastAdjusted = Math.max(track.lastAdjusted, adjusted);
                track.samples++;
                if (++totalSamples > MAX_SAMPLES) throw new IOException("媒体样本数量超限");
                totalPayload += size;
                long overhead = CONTAINER_RESERVE + totalSamples * SAMPLE_TABLE_RESERVE;
                if (overhead > maxBytes || totalPayload > maxBytes - overhead) {
                    throw new IOException("转 MP4 输出超过大小限制，请切回「代理直投」模式");
                }
                buffer.position(0);
                buffer.limit(size);
                int muxFlags = (flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                info.set(0, size, adjusted, muxFlags);
                muxer.writeSampleData(track.outputIndex, buffer, info);
                if (!extractor.advance()) break;
            }
            boolean hasVideoSamples = false;
            for (TrackState t : tracks) {
                if (t.video && t.samples >= 2) hasVideoSamples = true;
            }
            if (!hasVideoSamples) throw new IOException("转 MP4 未提取到有效视频帧，请切回「代理直投」模式");
            muxer.stop();
            muxer.release();
            muxer = null;
            extractor.release();
            extractor = null;
            if (destinationMp4.length() < 32 || destinationMp4.length() > maxBytes) {
                throw new IOException("转 MP4 输出文件大小异常");
            }
            success = true;
        } finally {
            try { if (muxer != null) muxer.release(); } catch (RuntimeException ignored) { }
            try { if (extractor != null) extractor.release(); } catch (RuntimeException ignored) { }
            if (!success) removeQuietly(destinationMp4);
        }
    }

    private static MediaExtractor openExtractor(File source) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        boolean ready = false;
        try (FileInputStream in = new FileInputStream(source)) {
            extractor.setDataSource(in.getFD(), 0, source.length());
            if (extractor.getPsshInfo() != null && !extractor.getPsshInfo().isEmpty()) {
                throw new IOException("不支持 DRM 加密媒体");
            }
            ready = true;
            return extractor;
        } finally {
            if (!ready) extractor.release();
        }
    }

    private static List<TrackState> selectTracks(MediaExtractor extractor) throws IOException {
        int count = extractor.getTrackCount();
        if (count < 1 || count > 16) throw new IOException("媒体轨道数量无效");
        List<TrackState> result = new ArrayList<>();
        boolean videoSeen = false, audioSeen = false;
        for (int i = 0; i < count; i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            boolean video = "video/avc".equals(mime) || "video/hevc".equals(mime);
            boolean audio = "audio/mp4a-latm".equals(mime);
            if (!video && !audio) continue;
            if ((video && videoSeen) || (audio && audioSeen)) continue;
            if (!format.containsKey("csd-0") || format.getByteBuffer("csd-0") == null || !format.getByteBuffer("csd-0").hasRemaining()) {
                continue;
            }
            result.add(new TrackState(i, format, video));
            extractor.selectTrack(i);
            videoSeen |= video;
            audioSeen |= audio;
        }
        if (!videoSeen) throw new IOException("未检测到可转封装的 H.264/HEVC 视频轨道，请切回「代理直投」模式");
        return result;
    }

    private static void check(BooleanSupplier alive, long deadlineNanos) throws IOException {
        if (Thread.currentThread().isInterrupted() || (alive != null && !alive.getAsBoolean())) {
            throw new InterruptedIOException("外源转 MP4 已取消");
        }
        if (System.nanoTime() - deadlineNanos >= 0) {
            throw new java.net.SocketTimeoutException("外源转 MP4 超时，建议改用「代理直投」模式");
        }
    }

    private static void removeQuietly(File file) {
        if (file != null && file.exists()) file.delete();
    }

    private static String sha256(String text) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(64);
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b & 255));
            return out.toString();
        } catch (Exception error) {
            throw new IOException("外源缓存摘要失败", error);
        }
    }
}
