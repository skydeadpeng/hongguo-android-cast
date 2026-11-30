package io.github.jackotom.hongguo.android;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Map;

/** Lightweight pure-Java MPEG-TS video stream metadata prober.
 *  Passively inspects TS packets (PAT/PMT + PES + H.264/HEVC SPS or MPEG-2 sequence header)
 *  to identify true encoded resolution, codec, and SAR/DAR without modifying a single stream byte. */
final class MpegTsVideoProbe {
    private static final int TS_PACKET_SIZE = 188;
    private static final int STREAM_TYPE_MPEG2 = 0x02;
    private static final int STREAM_TYPE_H264 = 0x1B;
    private static final int STREAM_TYPE_HEVC = 0x24;
    private static final int MAX_ES_BYTES = 24 * 1024;

    private static final int[][] H264_SAR_TABLE = {
        {0, 0}, {1, 1}, {12, 11}, {10, 11}, {16, 11}, {40, 33}, {24, 11}, {20, 11},
        {32, 11}, {80, 33}, {18, 11}, {15, 11}, {64, 33}, {160, 99}, {4, 3}, {3, 2}, {2, 1}
    };

    private MpegTsVideoProbe() {}

    static final class VideoInfo {
        final int width;
        final int height;
        final String codec;
        final int sarNum;
        final int sarDen;

        VideoInfo(int width, int height, String codec, int sarNum, int sarDen) {
            this.width = width;
            this.height = height;
            this.codec = codec == null ? "" : codec;
            this.sarNum = sarNum;
            this.sarDen = sarDen;
        }

        String displayLabel() {
            StringBuilder sb = new StringBuilder(32);
            sb.append(width).append('×').append(height);
            String dar = anamorphicDarLabel();
            if (!dar.isEmpty()) sb.append('(').append(dar).append(')');
            if (!codec.isEmpty()) sb.append(' ').append(codec);
            return sb.toString();
        }

        private String anamorphicDarLabel() {
            if (sarNum <= 0 || sarDen <= 0 || sarNum == sarDen || width <= 0 || height <= 0) return "";
            double rawRatio = (double) width / (double) height;
            double dar = ((double) width * sarNum) / ((double) height * sarDen);
            if (Math.abs(dar - rawRatio) < 0.08) return "";
            if (Math.abs(dar - (16.0 / 9.0)) < 0.08) return "16:9";
            if (Math.abs(dar - (4.0 / 3.0)) < 0.08) return "4:3";
            return "";
        }
    }

    static VideoInfo probe(byte[] data, int len) {
        if (data == null || len < TS_PACKET_SIZE * 2) return null;
        int start = findTsSync(data, len);
        if (start < 0) return null;

        int pmtPid = -1;
        int videoPid = -1;
        int videoStreamType = 0;

        // Pass 1: discover PAT -> PMT -> video PID & stream type.
        for (int off = start; off + TS_PACKET_SIZE <= len; off += TS_PACKET_SIZE) {
            if ((data[off] & 0xFF) != 0x47) continue;
            boolean pusi = (data[off + 1] & 0x40) != 0;
            int pid = ((data[off + 1] & 0x1F) << 8) | (data[off + 2] & 0xFF);
            int payloadOff = payloadOffset(data, off);
            if (payloadOff < 0) continue;
            int payloadEnd = off + TS_PACKET_SIZE;

            if (pid == 0 && pusi && pmtPid < 0) {
                pmtPid = parsePatForPmtPid(data, payloadOff, payloadEnd);
            } else if (pmtPid > 0 && pid == pmtPid && pusi && videoPid < 0) {
                int[] found = parsePmtForVideoPid(data, payloadOff, payloadEnd);
                if (found != null) {
                    videoPid = found[0];
                    videoStreamType = found[1];
                    break;
                }
            }
        }

        if (videoPid > 0) {
            byte[] es = extractElementaryStream(data, start, len, videoPid);
            if (es.length >= 8) {
                VideoInfo info = parseElementaryStream(es, videoStreamType);
                if (info != null) return info;
            }
        }

        // Fallback for mid-stream joins (e.g. udpxy) where PAT/PMT haven't repeated yet:
        // collect video PES payloads (stream_id 0xE0..0xEF) per PID and try H.264 / HEVC / MPEG-2.
        Map<Integer, ByteArrayOutputStream> pesByPid = new HashMap<>();
        Map<Integer, Boolean> activeVideoPid = new HashMap<>();
        for (int off = start; off + TS_PACKET_SIZE <= len; off += TS_PACKET_SIZE) {
            if ((data[off] & 0xFF) != 0x47) continue;
            boolean pusi = (data[off + 1] & 0x40) != 0;
            int pid = ((data[off + 1] & 0x1F) << 8) | (data[off + 2] & 0xFF);
            if (pid == 0 || pid == 0x1FFF) continue;
            int payloadOff = payloadOffset(data, off);
            if (payloadOff < 0) continue;
            int payloadEnd = off + TS_PACKET_SIZE;

            if (pusi) {
                int pesDataOff = parseVideoPesPayloadOffset(data, payloadOff, payloadEnd);
                if (pesDataOff >= 0) {
                    activeVideoPid.put(pid, Boolean.TRUE);
                    ByteArrayOutputStream buf = pesByPid.computeIfAbsent(pid, k -> new ByteArrayOutputStream(4096));
                    if (buf.size() < MAX_ES_BYTES) {
                        buf.write(data, pesDataOff, Math.min(payloadEnd - pesDataOff, MAX_ES_BYTES - buf.size()));
                    }
                } else {
                    activeVideoPid.put(pid, Boolean.FALSE);
                }
            } else if (Boolean.TRUE.equals(activeVideoPid.get(pid))) {
                ByteArrayOutputStream buf = pesByPid.get(pid);
                if (buf != null && buf.size() < MAX_ES_BYTES) {
                    buf.write(data, payloadOff, Math.min(payloadEnd - payloadOff, MAX_ES_BYTES - buf.size()));
                }
            }
        }
        for (ByteArrayOutputStream buf : pesByPid.values()) {
            byte[] es = buf.toByteArray();
            if (es.length < 8) continue;
            VideoInfo info = parseElementaryStream(es, STREAM_TYPE_H264);
            if (info != null) return info;
            info = parseElementaryStream(es, STREAM_TYPE_HEVC);
            if (info != null) return info;
            info = parseElementaryStream(es, STREAM_TYPE_MPEG2);
            if (info != null) return info;
        }
        return null;
    }

    private static int findTsSync(byte[] data, int len) {
        int limit = Math.min(len - TS_PACKET_SIZE * 2, 2048);
        for (int i = 0; i <= limit; i++) {
            if ((data[i] & 0xFF) == 0x47 && (data[i + TS_PACKET_SIZE] & 0xFF) == 0x47) {
                if (i + TS_PACKET_SIZE * 2 >= len || (data[i + TS_PACKET_SIZE * 2] & 0xFF) == 0x47) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int payloadOffset(byte[] data, int pktOff) {
        int afc = (data[pktOff + 3] >>> 4) & 0x03;
        if ((afc & 1) == 0) return -1;
        int pos = pktOff + 4;
        if ((afc & 2) != 0) {
            int afLen = data[pos] & 0xFF;
            pos += 1 + afLen;
        }
        return pos < pktOff + TS_PACKET_SIZE ? pos : -1;
    }

    private static int parsePatForPmtPid(byte[] data, int off, int end) {
        if (off >= end) return -1;
        int pointer = data[off] & 0xFF;
        int sec = off + 1 + pointer;
        if (sec + 12 > end || (data[sec] & 0xFF) != 0x00) return -1;
        int secLen = ((data[sec + 1] & 0x0F) << 8) | (data[sec + 2] & 0xFF);
        int tableEnd = Math.min(end, sec + 3 + secLen - 4);
        int pos = sec + 8;
        while (pos + 4 <= tableEnd) {
            int progNum = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            int pid = ((data[pos + 2] & 0x1F) << 8) | (data[pos + 3] & 0xFF);
            if (progNum != 0 && pid > 0 && pid < 0x1FFF) return pid;
            pos += 4;
        }
        return -1;
    }

    private static int[] parsePmtForVideoPid(byte[] data, int off, int end) {
        if (off >= end) return null;
        int pointer = data[off] & 0xFF;
        int sec = off + 1 + pointer;
        if (sec + 12 > end || (data[sec] & 0xFF) != 0x02) return null;
        int secLen = ((data[sec + 1] & 0x0F) << 8) | (data[sec + 2] & 0xFF);
        int tableEnd = Math.min(end, sec + 3 + secLen - 4);
        int progInfoLen = ((data[sec + 10] & 0x0F) << 8) | (data[sec + 11] & 0xFF);
        int pos = sec + 12 + progInfoLen;
        while (pos + 5 <= tableEnd) {
            int streamType = data[pos] & 0xFF;
            int esPid = ((data[pos + 1] & 0x1F) << 8) | (data[pos + 2] & 0xFF);
            int esInfoLen = ((data[pos + 3] & 0x0F) << 8) | (data[pos + 4] & 0xFF);
            if (streamType == STREAM_TYPE_H264 || streamType == STREAM_TYPE_HEVC || streamType == STREAM_TYPE_MPEG2) {
                return new int[]{esPid, streamType};
            }
            pos += 5 + esInfoLen;
        }
        return null;
    }

    private static byte[] extractElementaryStream(byte[] data, int start, int len, int videoPid) {
        ByteArrayOutputStream es = new ByteArrayOutputStream(8192);
        boolean inPes = false;
        for (int off = start; off + TS_PACKET_SIZE <= len && es.size() < MAX_ES_BYTES; off += TS_PACKET_SIZE) {
            if ((data[off] & 0xFF) != 0x47) continue;
            int pid = ((data[off + 1] & 0x1F) << 8) | (data[off + 2] & 0xFF);
            if (pid != videoPid) continue;
            boolean pusi = (data[off + 1] & 0x40) != 0;
            int payloadOff = payloadOffset(data, off);
            if (payloadOff < 0) continue;
            int payloadEnd = off + TS_PACKET_SIZE;
            if (pusi) {
                int pesDataOff = parseAnyPesPayloadOffset(data, payloadOff, payloadEnd);
                if (pesDataOff >= 0) {
                    inPes = true;
                    es.write(data, pesDataOff, Math.min(payloadEnd - pesDataOff, MAX_ES_BYTES - es.size()));
                }
            } else if (inPes) {
                es.write(data, payloadOff, Math.min(payloadEnd - payloadOff, MAX_ES_BYTES - es.size()));
            }
        }
        return es.toByteArray();
    }

    private static int parseVideoPesPayloadOffset(byte[] data, int off, int end) {
        if (off + 9 > end) return -1;
        if (data[off] != 0 || data[off + 1] != 0 || data[off + 2] != 1) return -1;
        int streamId = data[off + 3] & 0xFF;
        if (streamId < 0xE0 || streamId > 0xEF) return -1;
        int headerLen = data[off + 8] & 0xFF;
        int dataOff = off + 9 + headerLen;
        return dataOff <= end ? dataOff : -1;
    }

    private static int parseAnyPesPayloadOffset(byte[] data, int off, int end) {
        if (off + 9 > end) return -1;
        if (data[off] != 0 || data[off + 1] != 0 || data[off + 2] != 1) return -1;
        int headerLen = data[off + 8] & 0xFF;
        int dataOff = off + 9 + headerLen;
        return dataOff <= end ? dataOff : -1;
    }

    static VideoInfo parseElementaryStream(byte[] es, int streamType) {
        if (es == null || es.length < 8) return null;
        if (streamType == STREAM_TYPE_MPEG2) {
            return parseMpeg2SequenceHeader(es);
        }
        int i = 0;
        while (i + 4 < es.length) {
            int sc = findStartCode(es, i);
            if (sc < 0) break;
            int nalStart = sc + ((sc + 2 < es.length && es[sc + 2] == 1) ? 3 : 4);
            if (nalStart >= es.length) break;
            int nextSc = findStartCode(es, nalStart);
            int nalEnd = nextSc < 0 ? es.length : nextSc;
            if (streamType == STREAM_TYPE_H264) {
                int nalType = es[nalStart] & 0x1F;
                if (nalType == 7 && nalEnd - nalStart >= 5) {
                    VideoInfo info = parseH264Sps(es, nalStart + 1, nalEnd);
                    if (info != null) return info;
                }
            } else if (streamType == STREAM_TYPE_HEVC) {
                int nalType = (es[nalStart] >>> 1) & 0x3F;
                if (nalType == 33 && nalEnd - nalStart >= 16) {
                    VideoInfo info = parseHevcSps(es, nalStart + 2, nalEnd);
                    if (info != null) return info;
                }
            }
            i = nalEnd;
        }
        return null;
    }

    private static int findStartCode(byte[] buf, int from) {
        for (int i = from; i + 3 < buf.length; i++) {
            if (buf[i] == 0 && buf[i + 1] == 0) {
                if (buf[i + 2] == 1) return i;
                if (buf[i + 2] == 0 && buf[i + 3] == 1) return i;
            }
        }
        return -1;
    }

    private static byte[] stripEmulationPrevention(byte[] src, int start, int end) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(16, end - start));
        int zeros = 0;
        for (int i = start; i < end; i++) {
            int b = src[i] & 0xFF;
            if (zeros == 2 && b == 3) {
                zeros = 0;
                continue;
            }
            out.write(b);
            zeros = (b == 0) ? Math.min(2, zeros + 1) : 0;
        }
        return out.toByteArray();
    }

    private static VideoInfo parseH264Sps(byte[] es, int rbspStart, int rbspEnd) {
        try {
            byte[] rbsp = stripEmulationPrevention(es, rbspStart, rbspEnd);
            BitReader br = new BitReader(rbsp);
            int profileIdc = br.u(8);
            br.skip(16); // constraint flags + level_idc
            br.ue(); // sps_id

            int chromaFormatIdc = 1;
            int separateColourPlane = 0;
            if (isH264HighProfile(profileIdc)) {
                chromaFormatIdc = br.ue();
                if (chromaFormatIdc == 3) separateColourPlane = br.u(1);
                br.ue(); // bit_depth_luma_minus8
                br.ue(); // bit_depth_chroma_minus8
                br.skip(1); // qpprime_y_zero_transform_bypass_flag
                if (br.u(1) == 1) { // seq_scaling_matrix_present_flag
                    int count = chromaFormatIdc != 3 ? 8 : 12;
                    for (int i = 0; i < count; i++) {
                        if (br.u(1) == 1) skipH264ScalingList(br, i < 6 ? 16 : 64);
                    }
                }
            }

            br.ue(); // log2_max_frame_num_minus4
            int pocType = br.ue();
            if (pocType == 0) {
                br.ue();
            } else if (pocType == 1) {
                br.skip(1);
                br.se();
                br.se();
                int numRefFramesInPoc = br.ue();
                if (numRefFramesInPoc < 0 || numRefFramesInPoc > 256) return null;
                for (int i = 0; i < numRefFramesInPoc; i++) br.se();
            }

            br.ue(); // max_num_ref_frames
            br.skip(1); // gaps_in_frame_num_value_allowed_flag
            int picWidthInMbsMinus1 = br.ue();
            int picHeightInMapUnitsMinus1 = br.ue();
            int frameMbsOnly = br.u(1);
            if (frameMbsOnly == 0) br.skip(1); // mb_adaptive_frame_field_flag
            br.skip(1); // direct_8x8_inference_flag

            int cropLeft = 0, cropRight = 0, cropTop = 0, cropBottom = 0;
            if (br.u(1) == 1) {
                cropLeft = br.ue();
                cropRight = br.ue();
                cropTop = br.ue();
                cropBottom = br.ue();
            }

            int subWidthC = (chromaFormatIdc == 1 || chromaFormatIdc == 2) ? 2 : 1;
            int subHeightC = (chromaFormatIdc == 1) ? 2 : 1;
            int cropUnitX = (chromaFormatIdc == 0 || separateColourPlane == 1) ? 1 : subWidthC;
            int cropUnitY = ((chromaFormatIdc == 0 || separateColourPlane == 1) ? 1 : subHeightC) * (2 - frameMbsOnly);

            int width = (picWidthInMbsMinus1 + 1) * 16 - (cropLeft + cropRight) * cropUnitX;
            int height = (2 - frameMbsOnly) * (picHeightInMapUnitsMinus1 + 1) * 16 - (cropTop + cropBottom) * cropUnitY;
            if (!isSaneDimensions(width, height)) return null;

            int sarNum = 1, sarDen = 1;
            if (br.hasBits(2) && br.u(1) == 1) { // vui_parameters_present_flag
                if (br.hasBits(9) && br.u(1) == 1) { // aspect_ratio_info_present_flag
                    int arIdc = br.u(8);
                    if (arIdc >= 1 && arIdc < H264_SAR_TABLE.length) {
                        sarNum = H264_SAR_TABLE[arIdc][0];
                        sarDen = H264_SAR_TABLE[arIdc][1];
                    } else if (arIdc == 255 && br.hasBits(32)) {
                        int sw = br.u(16);
                        int sh = br.u(16);
                        if (sw > 0 && sh > 0) { sarNum = sw; sarDen = sh; }
                    }
                }
            }
            return new VideoInfo(width, height, "H.264", sarNum, sarDen);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static VideoInfo parseHevcSps(byte[] es, int rbspStart, int rbspEnd) {
        try {
            byte[] rbsp = stripEmulationPrevention(es, rbspStart, rbspEnd);
            BitReader br = new BitReader(rbsp);
            br.skip(4); // sps_video_parameter_set_id
            int maxSubLayersMinus1 = br.u(3);
            br.skip(1); // sps_temporal_id_nesting_flag

            // profile_tier_level(1, maxSubLayersMinus1):
            // 8b profile/tier/idc + 32b compat + 48b constraints + 8b level_idc = 96 bits.
            br.skip(96);
            boolean[] subProf = new boolean[maxSubLayersMinus1];
            boolean[] subLvl = new boolean[maxSubLayersMinus1];
            for (int i = 0; i < maxSubLayersMinus1; i++) {
                subProf[i] = br.u(1) != 0;
                subLvl[i] = br.u(1) != 0;
            }
            if (maxSubLayersMinus1 > 0) {
                for (int i = maxSubLayersMinus1; i < 8; i++) br.skip(2);
            }
            for (int i = 0; i < maxSubLayersMinus1; i++) {
                if (subProf[i]) br.skip(88);
                if (subLvl[i]) br.skip(8);
            }

            br.ue(); // sps_seq_parameter_set_id
            int chromaFormatIdc = br.ue();
            if (chromaFormatIdc == 3) br.skip(1);
            int width = br.ue();
            int height = br.ue();
            if (br.u(1) == 1) { // conformance_window_flag
                int left = br.ue();
                int right = br.ue();
                int top = br.ue();
                int bottom = br.ue();
                int subWidthC = (chromaFormatIdc == 1 || chromaFormatIdc == 2) ? 2 : 1;
                int subHeightC = (chromaFormatIdc == 1) ? 2 : 1;
                width -= subWidthC * (left + right);
                height -= subHeightC * (top + bottom);
            }
            if (!isSaneDimensions(width, height)) return null;
            return new VideoInfo(width, height, "HEVC", 1, 1);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static VideoInfo parseMpeg2SequenceHeader(byte[] es) {
        for (int i = 0; i + 7 < es.length; i++) {
            if (es[i] == 0 && es[i + 1] == 0 && es[i + 2] == 1 && (es[i + 3] & 0xFF) == 0xB3) {
                int b4 = es[i + 4] & 0xFF;
                int b5 = es[i + 5] & 0xFF;
                int b6 = es[i + 6] & 0xFF;
                int b7 = es[i + 7] & 0xFF;
                int width = (b4 << 4) | (b5 >>> 4);
                int height = ((b5 & 0x0F) << 8) | b6;
                if (!isSaneDimensions(width, height)) continue;
                int arCode = (b7 >>> 4) & 0x0F;
                int sarNum = 1, sarDen = 1;
                if (arCode == 2) { sarNum = 4 * height; sarDen = 3 * width; }
                else if (arCode == 3) { sarNum = 16 * height; sarDen = 9 * width; }
                return new VideoInfo(width, height, "MPEG-2", sarNum, sarDen);
            }
        }
        return null;
    }

    private static boolean isH264HighProfile(int p) {
        return p == 100 || p == 110 || p == 122 || p == 244 || p == 44
            || p == 83 || p == 86 || p == 118 || p == 128 || p == 138
            || p == 139 || p == 134 || p == 135;
    }

    private static void skipH264ScalingList(BitReader br, int size) {
        int lastScale = 8, nextScale = 8;
        for (int i = 0; i < size; i++) {
            if (nextScale != 0) {
                int delta = br.se();
                nextScale = (lastScale + delta + 256) % 256;
            }
            lastScale = (nextScale == 0) ? lastScale : nextScale;
        }
    }

    private static boolean isSaneDimensions(int width, int height) {
        return width >= 160 && width <= 7680 && height >= 120 && height <= 4320;
    }

    private static final class BitReader {
        private final byte[] data;
        private final int totalBits;
        private int bitPos;

        BitReader(byte[] data) {
            this.data = data;
            this.totalBits = data.length * 8;
        }

        boolean hasBits(int count) {
            return bitPos + count <= totalBits;
        }

        void skip(int count) {
            if (count < 0 || bitPos + count > totalBits) throw new IndexOutOfBoundsException();
            bitPos += count;
        }

        int u(int count) {
            if (count < 0 || count > 31 || bitPos + count > totalBits) throw new IndexOutOfBoundsException();
            int val = 0;
            for (int i = 0; i < count; i++) {
                int b = (data[bitPos >>> 3] >>> (7 - (bitPos & 7))) & 1;
                val = (val << 1) | b;
                bitPos++;
            }
            return val;
        }

        int ue() {
            int zeros = 0;
            while (bitPos < totalBits && u(1) == 0) {
                zeros++;
                if (zeros > 30) throw new IllegalStateException("Exp-Golomb overflow");
            }
            if (zeros == 0) return 0;
            return ((1 << zeros) - 1) + u(zeros);
        }

        int se() {
            int codeNum = ue();
            int sign = (codeNum & 1) != 0 ? 1 : -1;
            return sign * ((codeNum + 1) >>> 1);
        }
    }
}
