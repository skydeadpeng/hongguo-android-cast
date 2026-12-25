package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.util.Pair;
import android.util.Range;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.mp4.Mp4Extractor;
import java.util.ArrayList;
import java.util.List;

/** Custom Media3 RenderersFactory tailored for low-end & legacy Android TVs (API 21–35):
 *  - Relaxes Hongguo's overstated HEVC Main@L6.2 (level=186) level tag within 1080p@30fps when the
 *    device's hardware HEVC decoder supports the profile, coded size, and frame rate;
 *  - Keeps hardware decoders strictly ahead of OMX.google/c2.android software decoders unless the
 *    current episode explicitly requested a per-episode software retry;
 *  - Prevents unsafe codec reuse across hardware/software mode flips or unsupported formats;
 *  - Drops late non-reference frames prior to codec input (50ms threshold + MP4 GOP dependency flags);
 *  - Enlarges PCM AudioTrack buffers on Android 5.x (API <= 22) to absorb brief decode stalls. */
@UnstableApi
final class Media3PlaybackRenderers extends DefaultRenderersFactory {
    interface ModeProvider {
        boolean isSoftwareOnly();
    }

    interface DecoderObserver {
        void onDecoderInitialized(String name, boolean hardwareAccelerated, boolean softwareOnly);
        void onDecoderReleased(String name);
    }

    private final ModeProvider modeProvider;
    private final DecoderObserver observer;

    Media3PlaybackRenderers(Context context, ModeProvider modeProvider, DecoderObserver observer) {
        super(context);
        this.modeProvider = modeProvider != null ? modeProvider : () -> false;
        this.observer = observer;
        setEnableDecoderFallback(true);
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_OFF);
    }

    /** Builds a MediaSourceFactory whose Mp4Extractor tags intra-GOP disposable samples (including
     *  HEVC) so MediaCodecVideoRenderer can drop late B-frames before submitting them to the codec. */
    static DefaultMediaSourceFactory createMediaSourceFactory(Context context, DataSource.Factory dataFactory) {
        DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
            .setMp4ExtractorFlags(
                Mp4Extractor.FLAG_READ_WITHIN_GOP_SAMPLE_DEPENDENCIES
                    | Mp4Extractor.FLAG_READ_WITHIN_GOP_SAMPLE_DEPENDENCIES_H265
            );
        return new DefaultMediaSourceFactory(context, extractors).setDataSourceFactory(dataFactory);
    }

    @Override
    protected void buildVideoRenderers(
            Context context,
            int extensionRendererMode,
            MediaCodecSelector mediaCodecSelector,
            boolean enableDecoderFallback,
            Handler eventHandler,
            VideoRendererEventListener eventListener,
            long allowedVideoJoiningTimeMs,
            ArrayList<Renderer> out) {
        MediaCodecSelector filteredSelector = (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
            List<MediaCodecInfo> all = mediaCodecSelector.getDecoderInfos(
                mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
            if (!modeProvider.isSoftwareOnly()) return all;
            List<MediaCodecInfo> sw = new ArrayList<>();
            for (MediaCodecInfo info : all) {
                if (info != null && info.softwareOnly) sw.add(info);
            }
            return sw;
        };
        MediaCodecVideoRenderer.Builder builder = new MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(getCodecAdapterFactory())
            .setMediaCodecSelector(filteredSelector)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
            .experimentalSetLateThresholdToDropDecoderInputUs(Media3DecoderPolicy.LATE_INPUT_DROP_THRESHOLD_US);
        out.add(new PlaybackVideoRenderer(builder, modeProvider, observer));
    }

    @Override
    protected AudioSink buildAudioSink(
            Context context,
            boolean enableFloatOutput,
            boolean enableAudioTrackPlaybackParams) {
        if (Build.VERSION.SDK_INT > 22) {
            return super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams);
        }
        return new DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioTrackBufferSizeProvider(
                new DefaultAudioTrackBufferSizeProvider.Builder()
                    .setMinPcmBufferDurationUs((int) Media3DecoderPolicy.LEGACY_AUDIO_MIN_PCM_BUFFER_US)
                    .build()
            )
            .build();
    }

    static boolean isVideoDecoderFailure(Throwable error) {
        if (!(error instanceof PlaybackException)) return false;
        PlaybackException pe = (PlaybackException) error;
        int code = pe.errorCode;
        if (code < PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                || code > PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED) {
            return false;
        }
        if (error instanceof ExoPlaybackException) {
            ExoPlaybackException exo = (ExoPlaybackException) error;
            return exo.type == ExoPlaybackException.TYPE_RENDERER
                && exo.rendererFormat != null
                && MimeTypes.isVideo(exo.rendererFormat.sampleMimeType);
        }
        return true;
    }

    static boolean hasSoftwareVideoDecoder(Format format) {
        if (format == null || format.sampleMimeType == null) return false;
        try {
            List<MediaCodecInfo> infos = MediaCodecSelector.DEFAULT.getDecoderInfos(format.sampleMimeType, false, false);
            for (MediaCodecInfo info : infos) {
                if (supportsSoftwareProfile(info, format)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static boolean supportsSoftwareProfile(MediaCodecInfo codec, Format format) {
        if (codec == null || !codec.softwareOnly) return false;
        android.media.MediaCodecInfo.CodecProfileLevel[] levels = codec.getProfileLevels();
        return levels.length == 0 || codec.isFormatFunctionallySupported(format);
    }

    private static boolean supportsSoftwareFormat(MediaCodecInfo codec, Format format) {
        if (!supportsSoftwareProfile(codec, format)) return false;
        if (format.width <= 0 || format.height <= 0 || codec.capabilities == null
                || codec.capabilities.getVideoCapabilities() == null) {
            return true;
        }
        return codec.isVideoSizeAndRateSupportedV21(format.width, format.height, format.frameRate);
    }

    private static boolean safeIsFormatSupported(MediaCodecInfo codec, Format format) {
        if (codec == null) return false;
        try {
            return codec.isFormatSupported(format);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean supportsCompatibleHevc(MediaCodecInfo codec, Format format) {
        if (codec == null || !codec.hardwareAccelerated || codec.softwareOnly || format == null) return false;
        if (!MimeTypes.VIDEO_H265.equals(format.sampleMimeType)) return false;
        Pair<Integer, Integer> profileLevel = MediaCodecUtil.getCodecProfileAndLevel(format);
        boolean isMain = profileLevel != null
            && profileLevel.first == android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain;
        boolean isLevel62 = profileLevel != null
            && profileLevel.second == android.media.MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel62;
        if (!Media3DecoderPolicy.shouldRelaxHevcLevel(
                format.sampleMimeType, isMain, isLevel62, format.width, format.height, format.frameRate)) {
            return false;
        }
        if (!codec.isFormatFunctionallySupported(format)) return false;
        if (codec.capabilities != null && codec.capabilities.getVideoCapabilities() != null) {
            android.media.MediaCodecInfo.VideoCapabilities vc = codec.capabilities.getVideoCapabilities();
            Range<Integer> widths = vc.getSupportedWidths();
            Range<Integer> heights = vc.getSupportedHeights();
            if (widths != null && heights != null) {
                int maxLong = Math.max(widths.getUpper(), heights.getUpper());
                int maxShort = Math.min(widths.getUpper(), heights.getUpper());
                int alignedLong = HardwareCodecGuard.alignUp8(Math.max(format.width, format.height));
                int shortEdge = Math.min(format.width, format.height);
                if (alignedLong > maxLong || shortEdge > maxShort) return false;
            }
        }
        double checkRate = Media3DecoderPolicy.effectiveHevcCheckFrameRate(format.frameRate);
        return codec.isVideoSizeAndRateSupportedV21(format.width, format.height, checkRate);
    }

    private static final class PlaybackVideoRenderer extends MediaCodecVideoRenderer {
        private final ModeProvider modeProvider;
        private final DecoderObserver observer;
        private Boolean initializedSoftwareOnly;

        PlaybackVideoRenderer(Builder builder, ModeProvider modeProvider, DecoderObserver observer) {
            super(builder);
            this.modeProvider = modeProvider;
            this.observer = observer;
        }

        @Override
        protected List<MediaCodecInfo> getDecoderInfos(
                MediaCodecSelector mediaCodecSelector,
                Format format,
                boolean requiresSecureDecoder) throws MediaCodecUtil.DecoderQueryException {
            List<MediaCodecInfo> raw = super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder);
            boolean swOnly = modeProvider.isSoftwareOnly();
            List<MediaCodecInfo> eligible = new ArrayList<>(raw.size());
            for (MediaCodecInfo info : raw) {
                if (info == null) continue;
                if (info.softwareOnly) {
                    if (supportsSoftwareFormat(info, format)) eligible.add(info);
                } else if (!swOnly) {
                    eligible.add(info);
                }
            }
            List<MediaCodecInfo> ordered = Media3DecoderPolicy.orderVideoDecoders(
                eligible,
                info -> info.softwareOnly,
                info -> info.hardwareAccelerated,
                info -> safeIsFormatSupported(info, format),
                info -> !swOnly && supportsCompatibleHevc(info, format)
            );
            return ordered.isEmpty() ? raw : ordered;
        }

        @Override
        protected DecoderReuseEvaluation canReuseCodec(
                MediaCodecInfo codecInfo,
                Format oldFormat,
                Format newFormat) {
            boolean swOnly = modeProvider.isSoftwareOnly();
            boolean canUse = supportsSoftwareFormat(codecInfo, newFormat)
                || (!swOnly && (safeIsFormatSupported(codecInfo, newFormat) || supportsCompatibleHevc(codecInfo, newFormat)));
            if (!canUse || (initializedSoftwareOnly != null && initializedSoftwareOnly != swOnly)) {
                return new DecoderReuseEvaluation(
                    codecInfo.name,
                    oldFormat,
                    newFormat,
                    DecoderReuseEvaluation.REUSE_RESULT_NO,
                    DecoderReuseEvaluation.DISCARD_REASON_APP_OVERRIDE
                );
            }
            return super.canReuseCodec(codecInfo, oldFormat, newFormat);
        }

        @Override
        protected void onCodecInitialized(
                String name,
                MediaCodecAdapter.Configuration configuration,
                long initializedTimestampMs,
                long initializationDurationMs) {
            super.onCodecInitialized(name, configuration, initializedTimestampMs, initializationDurationMs);
            initializedSoftwareOnly = modeProvider.isSoftwareOnly();
            if (observer != null && configuration != null && configuration.codecInfo != null) {
                observer.onDecoderInitialized(
                    name,
                    configuration.codecInfo.hardwareAccelerated,
                    configuration.codecInfo.softwareOnly
                );
            }
        }

        @Override
        protected void onCodecReleased(String name) {
            initializedSoftwareOnly = null;
            if (observer != null) observer.onDecoderReleased(name);
            super.onCodecReleased(name);
        }
    }
}
