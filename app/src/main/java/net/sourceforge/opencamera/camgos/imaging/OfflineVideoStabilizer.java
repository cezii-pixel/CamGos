// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.imaging;

import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Offline, post-recording video stabilization pipeline.
 *
 * Pipeline:
 * 1. Demux and decode the source video to YUV_420_888 frames.
 * 2. Convert each frame to NV21.
 * 3. Estimate visual motion with SparseOpticalFlowTracker.
 * 4. Smooth the camera path and request a border-safe crop.
 * 5. Warp luma/chroma with Nv21FrameWarper.
 * 6. Feed the processed frame to a flexible-YUV video encoder.
 * 7. Remux the original audio tracks with their original timestamps.
 *
 * This intentionally runs after capture. It does not intercept Camera1/Camera2
 * preview frames and must be called from a worker thread, never the UI thread.
 *
 * Some vendor decoders do not expose YUV Image output, and some encoders do not
 * accept flexible YUV input. Those devices receive a clear IOException rather
 * than a corrupt or silently un-stabilized output.
 */
public final class OfflineVideoStabilizer {
    private static final long CODEC_TIMEOUT_US = 10_000L;
    private static final long EOS_TIMEOUT_MS = 20_000L;
    private static final int AUDIO_COPY_BUFFER_BYTES = 4 * 1024 * 1024;
    private static final float DEFAULT_FRAME_RATE = 30.0f;
    private static final int DEFAULT_I_FRAME_INTERVAL_SECONDS = 2;
    private static final int MIN_BIT_RATE = 1_000_000;
    private static final int MAX_BIT_RATE = 40_000_000;
    private static final int DEFAULT_TRACKING_WIDTH = 640;
    private static final int DEFAULT_TRACKING_HEIGHT = 480;

    private OfflineVideoStabilizer() {
    }

    public interface ProgressListener {
        /** Progress is a value from 0.0 to 1.0. */
        void onProgress(float progress, long processedFrames);
    }

    public static final class Result {
        public final String outputPath;
        public final int width;
        public final int height;
        public final int audioTrackCount;
        public final long processedFrames;
        public final float averageTrackingConfidence;
        public final float averageCropFraction;

        private Result(String outputPath, int width, int height, int audioTrackCount,
                       long processedFrames, float averageTrackingConfidence,
                       float averageCropFraction) {
            this.outputPath = outputPath;
            this.width = width;
            this.height = height;
            this.audioTrackCount = audioTrackCount;
            this.processedFrames = processedFrames;
            this.averageTrackingConfidence = averageTrackingConfidence;
            this.averageCropFraction = averageCropFraction;
        }
    }

    private static final class AudioTrack {
        final int sourceIndex;
        final MediaFormat format;
        int muxerIndex = -1;

        AudioTrack(int sourceIndex, MediaFormat format) {
            this.sourceIndex = sourceIndex;
            this.format = format;
        }
    }

    private static final class ProcessingState {
        final MediaMuxer muxer;
        final List<AudioTrack> audioTracks;
        final int rotation;
        boolean muxerStarted;
        int videoMuxerTrack = -1;
        MediaFormat encoderOutputFormat;

        ProcessingState(MediaMuxer muxer, List<AudioTrack> audioTracks, int rotation) {
            this.muxer = muxer;
            this.audioTracks = audioTracks;
            this.rotation = rotation;
        }
    }

    /**
     * Stabilizes an MP4 file and atomically replaces the destination on success.
     *
     * Both paths must be local filesystem paths. The caller is responsible for
     * obtaining any required storage permission and invoking this method on a
     * background worker. If input and output point to the same file, the call
     * is rejected.
     */
    public static Result process(String inputPath, String outputPath,
                                 AtomicBoolean cancellation,
                                 ProgressListener progressListener) throws IOException {
        return process(inputPath, outputPath, cancellation, progressListener,
                DEFAULT_TRACKING_WIDTH, DEFAULT_TRACKING_HEIGHT);
    }

    /**
     * Processes a source video with a device-selected optical-flow working size.
     * The encoded output dimensions remain unchanged; only motion estimation is
     * downsampled more aggressively on low-memory devices.
     */
    public static Result process(String inputPath, String outputPath,
                                 AtomicBoolean cancellation,
                                 ProgressListener progressListener,
                                 int trackingMaxWidth, int trackingMaxHeight) throws IOException {
        if (trackingMaxWidth < 24 || trackingMaxHeight < 24
                || trackingMaxWidth > DEFAULT_TRACKING_WIDTH
                || trackingMaxHeight > DEFAULT_TRACKING_HEIGHT) {
            throw new IllegalArgumentException("Tracking limits must be between 24 and 640 × 480.");
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            throw new IOException("Offline video stabilization requires Android 6.0 or newer.");
        }
        if (inputPath == null || outputPath == null || inputPath.trim().isEmpty()
                || outputPath.trim().isEmpty()) {
            throw new IllegalArgumentException("Input and output paths are required.");
        }

        File inputFile = new File(inputPath);
        File outputFile = new File(outputPath);
        if (!inputFile.isFile() || !inputFile.canRead()) {
            throw new IOException("The source video is missing or unreadable.");
        }
        try {
            if (inputFile.getCanonicalFile().equals(outputFile.getCanonicalFile())) {
                throw new IOException("Input and output must be different files.");
            }
        } catch (IOException e) {
            throw new IOException("Unable to validate source and destination paths.", e);
        }

        File parent = outputFile.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Unable to create the output directory.");
        }

        if (outputFile.exists()) {
            throw new IOException("The destination already exists. Choose a new output file.");
        }

        // Allocate a unique temporary file on the same volume as the destination.
        // This avoids collisions between concurrent exports and lets renameTo()
        // remain a same-filesystem finalization step.
        File temporaryFile = File.createTempFile("camgos-part-", ".mp4", parent);
        if (!temporaryFile.delete()) {
            throw new IOException("Unable to prepare a temporary output file.");
        }

        MediaExtractor videoExtractor = null;
        MediaExtractor audioExtractor = null;
        MediaCodec decoder = null;
        MediaCodec encoder = null;
        MediaMuxer muxer = null;
        boolean decoderStarted = false;
        boolean encoderStarted = false;
        boolean success = false;

        try {
            checkCancelled(cancellation);
            videoExtractor = new MediaExtractor();
            videoExtractor.setDataSource(inputFile.getAbsolutePath());

            int videoTrack = findFirstTrack(videoExtractor, "video/");
            if (videoTrack < 0) {
                throw new IOException("The selected file has no video track.");
            }
            MediaFormat sourceFormat = videoExtractor.getTrackFormat(videoTrack);
            String sourceMime = sourceFormat.getString(MediaFormat.KEY_MIME);
            if (sourceMime == null) {
                throw new IOException("The source video codec is not identified.");
            }

            int width = sourceFormat.getInteger(MediaFormat.KEY_WIDTH);
            int height = sourceFormat.getInteger(MediaFormat.KEY_HEIGHT);
            if (width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0) {
                throw new IOException("The source video dimensions are not valid for YUV 4:2:0.");
            }
            verifyFrameMemoryBudget(width, height);

            int rotation = sourceFormat.containsKey(MediaFormat.KEY_ROTATION)
                    ? sourceFormat.getInteger(MediaFormat.KEY_ROTATION) : 0;
            long durationUs = sourceFormat.containsKey(MediaFormat.KEY_DURATION)
                    ? sourceFormat.getLong(MediaFormat.KEY_DURATION) : 0L;

            audioExtractor = new MediaExtractor();
            audioExtractor.setDataSource(inputFile.getAbsolutePath());
            List<AudioTrack> audioTracks = findAudioTracks(audioExtractor);

            int requestedFrameRate = getRequestedFrameRate(sourceFormat);
            String outputMime = chooseEncoderMime(
                    sourceMime, width, height, requestedFrameRate);
            MediaFormat encoderFormat = createEncoderFormat(
                    outputMime, sourceFormat, width, height);
            int encoderColorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible;
            encoderFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, encoderColorFormat);

            muxer = new MediaMuxer(temporaryFile.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            ProcessingState state = new ProcessingState(muxer, audioTracks, rotation);

            decoder = MediaCodec.createDecoderByType(sourceMime);
            // Flexible output is required so the decoded Image planes can be read safely.
            sourceFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            decoder.configure(sourceFormat, null, null, 0);
            decoder.start();
            decoderStarted = true;

            encoder = createFlexibleEncoder(outputMime, encoderFormat);
            encoder.start();
            encoderStarted = true;

            videoExtractor.selectTrack(videoTrack);
            FrameCounters counters = decodeStabilizeAndEncode(
                    videoExtractor, decoder, encoder, state, width, height,
                    durationUs, cancellation, progressListener,
                    trackingMaxWidth, trackingMaxHeight);

            if (!state.muxerStarted) {
                throw new IOException("The video encoder did not produce an output format.");
            }

            copyAudioTracks(audioExtractor, state, cancellation);
            if (progressListener != null) {
                progressListener.onProgress(0.99f, counters.frames);
            }

            if (encoderStarted) {
                encoder.stop();
                encoderStarted = false;
            }
            if (decoderStarted) {
                decoder.stop();
                decoderStarted = false;
            }
            muxer.stop();
            state.muxerStarted = false;
            if (outputFile.exists()) {
                throw new IOException("The destination was created while processing was running.");
            }
            if (!temporaryFile.renameTo(outputFile)) {
                throw new IOException("Unable to finalize the stabilized video.");
            }
            success = true;

            if (progressListener != null) {
                progressListener.onProgress(1.0f, counters.frames);
            }
            return new Result(outputFile.getAbsolutePath(), width, height,
                    audioTracks.size(), counters.frames,
                    counters.confidenceTotal / Math.max(1, counters.trackedFrames),
                    counters.cropTotal / Math.max(1, counters.frames));
        } catch (CancellationException e) {
            throw e;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Video stabilization failed: " + safeMessage(e), e);
        } finally {
            if (encoder != null) {
                if (encoderStarted) {
                    try { encoder.stop(); } catch (RuntimeException ignored) { }
                }
                try { encoder.release(); } catch (RuntimeException ignored) { }
            }
            if (decoder != null) {
                if (decoderStarted) {
                    try { decoder.stop(); } catch (RuntimeException ignored) { }
                }
                try { decoder.release(); } catch (RuntimeException ignored) { }
            }
            if (muxer != null) {
                try { muxer.release(); } catch (RuntimeException ignored) { }
            }
            if (videoExtractor != null) {
                try { videoExtractor.release(); } catch (RuntimeException ignored) { }
            }
            if (audioExtractor != null) {
                try { audioExtractor.release(); } catch (RuntimeException ignored) { }
            }
            if (!success && temporaryFile.exists()) {
                // Never leave a partial file that looks like a finished output.
                //noinspection ResultOfMethodCallIgnored
                temporaryFile.delete();
            }
        }
    }

    private static final class FrameCounters {
        long frames;
        long trackedFrames;
        float confidenceTotal;
        float cropTotal;
    }

    private static FrameCounters decodeStabilizeAndEncode(
            MediaExtractor extractor, MediaCodec decoder, MediaCodec encoder,
            ProcessingState state, int width, int height, long durationUs,
            AtomicBoolean cancellation, ProgressListener progressListener,
            int trackingMaxWidth, int trackingMaxHeight)
            throws IOException {
        FrameCounters counters = new FrameCounters();
        MediaCodec.BufferInfo decoderInfo = new MediaCodec.BufferInfo();
        MediaCodec.BufferInfo encoderInfo = new MediaCodec.BufferInfo();

        boolean inputEnded = false;
        boolean outputEnded = false;
        long lastEncoderPtsUs = -1L;
        SparseOpticalFlowTracker.GrayFrame previousGray = null;
        MotionSmoothingFilter smoother = new MotionSmoothingFilter(9);

        while (!outputEnded) {
            checkCancelled(cancellation);

            if (!inputEnded) {
                int inputIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US);
                if (inputIndex >= 0) {
                    ByteBuffer inputBuffer = decoder.getInputBuffer(inputIndex);
                    if (inputBuffer == null) {
                        throw new IOException("The video decoder returned no input buffer.");
                    }
                    inputBuffer.clear();
                    int sampleSize = extractor.readSampleData(inputBuffer, 0);
                    if (sampleSize < 0) {
                        decoder.queueInputBuffer(inputIndex, 0, 0, 0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputEnded = true;
                    } else {
                        long sampleTimeUs = Math.max(0L, extractor.getSampleTime());
                        decoder.queueInputBuffer(inputIndex, 0, sampleSize, sampleTimeUs, 0);
                        extractor.advance();
                    }
                }
            }

            int outputIndex = decoder.dequeueOutputBuffer(decoderInfo, CODEC_TIMEOUT_US);
            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                // The first frame output will use the decoder's negotiated format.
                continue;
            }
            if (outputIndex == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED
                    || outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                drainEncoder(encoder, encoderInfo, state, cancellation, false);
                continue;
            }
            if (outputIndex < 0) {
                continue;
            }

            try {
                if (decoderInfo.size > 0) {
                    Image decodedImage = decoder.getOutputImage(outputIndex);
                    if (decodedImage == null) {
                        throw new IOException(
                                "This decoder cannot expose YUV frames for offline stabilization.");
                    }

                    byte[] sourceNv21;
                    try {
                        sourceNv21 = imageToNv21(decodedImage, width, height);
                    } finally {
                        decodedImage.close();
                    }

                    SparseOpticalFlowTracker.GrayFrame currentGray =
                            new SparseOpticalFlowTracker.GrayFrame(
                                    width, height, width, sourceNv21);
                    byte[] outputNv21 = sourceNv21;

                    if (previousGray != null) {
                        SparseOpticalFlowTracker.Motion motion =
                                SparseOpticalFlowTracker.estimate(
                                        previousGray, currentGray,
                                        trackingMaxWidth, trackingMaxHeight);
                        if (motion.trackedPoints > 0) {
                            counters.trackedFrames++;
                            counters.confidenceTotal += motion.confidence;
                        }
                        MotionSmoothingFilter.Correction correction =
                                smoother.update(motion, width, height);
                        try {
                            Nv21FrameWarper.WarpedFrame warped = Nv21FrameWarper.warp(
                                    sourceNv21, width, height,
                                    Nv21FrameWarper.Transform.fromCorrection(correction));
                            outputNv21 = warped.nv21;
                            counters.cropTotal += warped.appliedCropFraction;
                        } catch (IllegalArgumentException unsafeTransform) {
                            // Do not synthesize borders. Reset the path and keep
                            // this source frame intact when a safe crop is impossible.
                            smoother.reset();
                        }
                    }
                    // Retain the current source frame for the next optical-flow step.
                    // The tracker downsamples internally and never owns/recycles this buffer.
                    previousGray = currentGray;

                    long presentationTimeUs = Math.max(0L, decoderInfo.presentationTimeUs);
                    if (presentationTimeUs <= lastEncoderPtsUs) {
                        presentationTimeUs = lastEncoderPtsUs + 1L;
                    }
                    queueFrameToEncoder(encoder, encoderInfo, state,
                            outputNv21, width, height, presentationTimeUs, cancellation);
                    lastEncoderPtsUs = presentationTimeUs;
                    counters.frames++;

                    if (progressListener != null && durationUs > 0L) {
                        float progress = Math.min(0.95f,
                                presentationTimeUs / (float) durationUs * 0.95f);
                        progressListener.onProgress(progress, counters.frames);
                    }
                }
                outputEnded = (decoderInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            } finally {
                decoder.releaseOutputBuffer(outputIndex, false);
            }
        }

        queueEncoderEndOfStream(encoder, encoderInfo, state, cancellation);
        drainEncoder(encoder, encoderInfo, state, cancellation, true);
        return counters;
    }

    private static void queueFrameToEncoder(
            MediaCodec encoder, MediaCodec.BufferInfo encoderInfo,
            ProcessingState state, byte[] nv21, int width, int height,
            long presentationTimeUs, AtomicBoolean cancellation) throws IOException {
        int inputIndex = -1;
        while (inputIndex < 0) {
            checkCancelled(cancellation);
            inputIndex = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US);
            if (inputIndex < 0) {
                drainEncoder(encoder, encoderInfo, state, cancellation, false);
            }
        }

        Image inputImage = encoder.getInputImage(inputIndex);
        if (inputImage == null) {
            throw new IOException("The selected encoder does not expose flexible YUV input images.");
        }
        try {
            nv21ToImage(nv21, width, height, inputImage);
        } finally {
            inputImage.close();
        }
        encoder.queueInputBuffer(inputIndex, 0, 0, presentationTimeUs, 0);
        drainEncoder(encoder, encoderInfo, state, cancellation, false);
    }

    private static void queueEncoderEndOfStream(
            MediaCodec encoder, MediaCodec.BufferInfo encoderInfo,
            ProcessingState state, AtomicBoolean cancellation) throws IOException {
        int inputIndex = -1;
        while (inputIndex < 0) {
            checkCancelled(cancellation);
            inputIndex = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US);
            if (inputIndex < 0) {
                drainEncoder(encoder, encoderInfo, state, cancellation, false);
            }
        }
        encoder.queueInputBuffer(inputIndex, 0, 0, 0L,
                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
    }

    private static void drainEncoder(
            MediaCodec encoder, MediaCodec.BufferInfo info,
            ProcessingState state, AtomicBoolean cancellation,
            boolean endOfStream) throws IOException {
        long startedAt = System.currentTimeMillis();
        while (true) {
            checkCancelled(cancellation);
            int outputIndex = encoder.dequeueOutputBuffer(
                    info, endOfStream ? CODEC_TIMEOUT_US : 0L);
            if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) {
                    return;
                }
                if (System.currentTimeMillis() - startedAt > EOS_TIMEOUT_MS) {
                    throw new IOException("The video encoder timed out while finalizing.");
                }
                continue;
            }
            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (state.muxerStarted) {
                    throw new IOException("The encoder changed its output format after muxing began.");
                }
                state.encoderOutputFormat = encoder.getOutputFormat();
                startMuxer(state);
                continue;
            }
            if (outputIndex == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                continue;
            }
            if (outputIndex < 0) {
                continue;
            }

            try {
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    info.size = 0;
                }
                if (info.size > 0) {
                    if (!state.muxerStarted) {
                        throw new IOException("The MP4 muxer was not ready for encoded video.");
                    }
                    ByteBuffer encoded = encoder.getOutputBuffer(outputIndex);
                    if (encoded == null) {
                        throw new IOException("The encoder returned an empty output buffer.");
                    }
                    encoded.position(info.offset);
                    encoded.limit(info.offset + info.size);
                    state.muxer.writeSampleData(state.videoMuxerTrack, encoded, info);
                }
            } finally {
                encoder.releaseOutputBuffer(outputIndex, false);
            }

            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                return;
            }
        }
    }

    private static void startMuxer(ProcessingState state) throws IOException {
        state.videoMuxerTrack = state.muxer.addTrack(state.encoderOutputFormat);
        for (AudioTrack track : state.audioTracks) {
            track.muxerIndex = state.muxer.addTrack(track.format);
        }
        if (state.rotation == 0 || state.rotation == 90
                || state.rotation == 180 || state.rotation == 270) {
            state.muxer.setOrientationHint(state.rotation);
        }
        state.muxer.start();
        state.muxerStarted = true;
    }

    private static void copyAudioTracks(MediaExtractor extractor,
                                        ProcessingState state,
                                        AtomicBoolean cancellation) throws IOException {
        if (state.audioTracks.isEmpty()) {
            return;
        }
        if (!state.muxerStarted) {
            throw new IOException("Cannot remux audio before the video muxer has started.");
        }

        for (AudioTrack track : state.audioTracks) {
            extractor.selectTrack(track.sourceIndex);
        }

        ByteBuffer audioBuffer = ByteBuffer.allocateDirect(AUDIO_COPY_BUFFER_BYTES);
        MediaCodec.BufferInfo audioInfo = new MediaCodec.BufferInfo();
        while (true) {
            checkCancelled(cancellation);
            int sourceTrack = extractor.getSampleTrackIndex();
            if (sourceTrack < 0) {
                break;
            }
            int size;
            try {
                audioBuffer.clear();
                size = extractor.readSampleData(audioBuffer, 0);
            } catch (RuntimeException e) {
                throw new IOException("Unable to read an audio sample from the source video.", e);
            }
            if (size < 0) {
                break;
            }
            AudioTrack track = findAudioTrack(state.audioTracks, sourceTrack);
            if (track != null && track.muxerIndex >= 0) {
                audioInfo.set(0, size, Math.max(0L, extractor.getSampleTime()),
                        extractor.getSampleFlags());
                audioBuffer.position(0);
                audioBuffer.limit(size);
                state.muxer.writeSampleData(track.muxerIndex, audioBuffer, audioInfo);
            }
            extractor.advance();
        }
    }

    private static AudioTrack findAudioTrack(List<AudioTrack> tracks, int sourceIndex) {
        for (AudioTrack track : tracks) {
            if (track.sourceIndex == sourceIndex) {
                return track;
            }
        }
        return null;
    }

    private static int findFirstTrack(MediaExtractor extractor, String mimePrefix) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) {
                return i;
            }
        }
        return -1;
    }

    private static List<AudioTrack> findAudioTracks(MediaExtractor extractor) {
        List<AudioTrack> tracks = new ArrayList<>();
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                tracks.add(new AudioTrack(i, extractor.getTrackFormat(i)));
            }
        }
        return tracks;
    }

    private static int getRequestedFrameRate(MediaFormat sourceFormat) {
        int frameRate = sourceFormat.containsKey(MediaFormat.KEY_FRAME_RATE)
                ? sourceFormat.getInteger(MediaFormat.KEY_FRAME_RATE)
                : Math.round(DEFAULT_FRAME_RATE);
        return frameRate > 0 ? frameRate : Math.round(DEFAULT_FRAME_RATE);
    }

    private static String chooseEncoderMime(String sourceMime, int width, int height,
                                            int frameRate) throws IOException {
        if (findFlexibleEncoder(sourceMime, width, height, frameRate) != null) {
            return sourceMime;
        }
        if (!"video/avc".equals(sourceMime)
                && findFlexibleEncoder("video/avc", width, height, frameRate) != null) {
            return "video/avc";
        }
        throw new IOException("No compatible flexible-YUV encoder supports this video's "
                + width + " × " + height + " size at " + frameRate + " FPS.");
    }

    private static MediaCodec createFlexibleEncoder(String mime, MediaFormat format)
            throws IOException {
        MediaCodecInfo info = findFlexibleEncoder(
                mime,
                format.getInteger(MediaFormat.KEY_WIDTH),
                format.getInteger(MediaFormat.KEY_HEIGHT),
                format.getInteger(MediaFormat.KEY_FRAME_RATE));
        if (info == null) {
            throw new IOException("No compatible flexible-YUV encoder supports the requested size and frame rate.");
        }
        MediaCodec encoder = MediaCodec.createByCodecName(info.getName());
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            return encoder;
        } catch (RuntimeException e) {
            encoder.release();
            throw new IOException("The selected video encoder rejected the output format.", e);
        }
    }

    private static MediaCodecInfo findFlexibleEncoder(
            String mime, int width, int height, int frameRate) {
        MediaCodecList codecList = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
        for (MediaCodecInfo info : codecList.getCodecInfos()) {
            if (!info.isEncoder()) {
                continue;
            }
            for (String supportedMime : info.getSupportedTypes()) {
                if (!mime.equalsIgnoreCase(supportedMime)) {
                    continue;
                }
                try {
                    MediaCodecInfo.CodecCapabilities capabilities =
                            info.getCapabilitiesForType(supportedMime);
                    boolean flexibleYuv = false;
                    for (int color : capabilities.colorFormats) {
                        if (color == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) {
                            flexibleYuv = true;
                            break;
                        }
                    }
                    if (!flexibleYuv) {
                        continue;
                    }
                    MediaCodecInfo.VideoCapabilities video =
                            capabilities.getVideoCapabilities();
                    if (video != null
                            && video.areSizeAndRateSupported(width, height, (double) frameRate)) {
                        return info;
                    }
                } catch (RuntimeException ignored) {
                    // Skip malformed vendor codec descriptors.
                }
            }
        }
        return null;
    }

    private static MediaFormat createEncoderFormat(String mime, MediaFormat source,
                                                   int width, int height) {
        MediaFormat output = MediaFormat.createVideoFormat(mime, width, height);
        long defaultBitRate = Math.max((long) MIN_BIT_RATE,
                Math.min((long) MAX_BIT_RATE, (long) width * (long) height * 4L));
        long requestedBitRate = source.containsKey(MediaFormat.KEY_BIT_RATE)
                ? source.getInteger(MediaFormat.KEY_BIT_RATE) : defaultBitRate;
        int bitRate = (int) Math.max((long) MIN_BIT_RATE,
                Math.min((long) MAX_BIT_RATE, requestedBitRate));
        int frameRate = getRequestedFrameRate(source);
        output.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
        output.setInteger(MediaFormat.KEY_FRAME_RATE, frameRate);
        output.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,
                DEFAULT_I_FRAME_INTERVAL_SECONDS);
        output.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        return output;
    }

    private static byte[] imageToNv21(Image image, int expectedWidth, int expectedHeight)
            throws IOException {
        Rect crop = image.getCropRect();
        int width = crop.width();
        int height = crop.height();
        if (width != expectedWidth || height != expectedHeight
                || (crop.left & 1) != 0 || (crop.top & 1) != 0
                || (width & 1) != 0 || (height & 1) != 0) {
            throw new IOException("The decoder returned cropped dimensions that do not match the video track.");
        }
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) {
            throw new IOException("The decoder did not return three YUV planes.");
        }

        long pixelCount = (long) width * (long) height;
        long frameBytes = pixelCount + pixelCount / 2L;
        if (pixelCount > Integer.MAX_VALUE || frameBytes > Integer.MAX_VALUE) {
            throw new IOException("The decoded frame dimensions exceed the supported buffer size.");
        }
        final int ySize = (int) pixelCount;
        final int frameSize = (int) frameBytes;
        byte[] nv21 = new byte[frameSize];
        copyPlaneToLuma(planes[0], crop, width, height, nv21);
        copyChromaToNv21(planes[1], planes[2], crop, width, height, ySize, nv21);
        return nv21;
    }

    private static void copyPlaneToLuma(Image.Plane plane, Rect crop,
                                        int width, int height, byte[] output)
            throws IOException {
        ByteBuffer buffer = plane.getBuffer().duplicate();
        int base = buffer.position();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        for (int y = 0; y < height; y++) {
            int sourceRow = base + (crop.top + y) * rowStride + crop.left * pixelStride;
            int targetRow = y * width;
            for (int x = 0; x < width; x++) {
                output[targetRow + x] = getPlaneByte(buffer,
                        sourceRow + x * pixelStride);
            }
        }
    }

    private static void copyChromaToNv21(Image.Plane uPlane, Image.Plane vPlane,
                                         Rect crop, int width, int height,
                                         int ySize, byte[] output) throws IOException {
        ByteBuffer u = uPlane.getBuffer().duplicate();
        ByteBuffer v = vPlane.getBuffer().duplicate();
        int uBase = u.position();
        int vBase = v.position();
        int chromaWidth = width / 2;
        int chromaHeight = height / 2;
        int cropLeft = crop.left / 2;
        int cropTop = crop.top / 2;
        for (int y = 0; y < chromaHeight; y++) {
            int uRow = uBase + (cropTop + y) * uPlane.getRowStride()
                    + cropLeft * uPlane.getPixelStride();
            int vRow = vBase + (cropTop + y) * vPlane.getRowStride()
                    + cropLeft * vPlane.getPixelStride();
            int targetRow = ySize + y * width;
            for (int x = 0; x < chromaWidth; x++) {
                // NV21 stores V then U for each 2x2 luma block.
                output[targetRow + x * 2] = getPlaneByte(
                        v, vRow + x * vPlane.getPixelStride());
                output[targetRow + x * 2 + 1] = getPlaneByte(
                        u, uRow + x * uPlane.getPixelStride());
            }
        }
    }

    private static byte getPlaneByte(ByteBuffer buffer, int index) throws IOException {
        if (index < 0 || index >= buffer.limit()) {
            throw new IOException("The decoder returned an invalid YUV plane stride.");
        }
        return buffer.get(index);
    }

    private static void nv21ToImage(byte[] nv21, int width, int height, Image image)
            throws IOException {
        Rect crop = image.getCropRect();
        if (crop.left != 0 || crop.top != 0
                || crop.width() != width || crop.height() != height) {
            throw new IOException("The encoder input image has an unexpected crop rectangle.");
        }
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) {
            throw new IOException("The encoder did not expose flexible YUV input planes.");
        }
        int ySize = width * height;
        copyLumaToPlane(nv21, width, height, planes[0]);
        copyNv21ChromaToPlanes(nv21, width, height, ySize, planes[1], planes[2]);
    }

    private static void copyLumaToPlane(byte[] nv21, int width, int height,
                                        Image.Plane plane) throws IOException {
        ByteBuffer target = plane.getBuffer().duplicate();
        int base = target.position();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        for (int y = 0; y < height; y++) {
            int sourceRow = y * width;
            int targetRow = base + y * rowStride;
            for (int x = 0; x < width; x++) {
                putPlaneByte(target, targetRow + x * pixelStride, nv21[sourceRow + x]);
            }
        }
    }

    private static void copyNv21ChromaToPlanes(byte[] nv21, int width, int height,
                                               int ySize, Image.Plane uPlane,
                                               Image.Plane vPlane) throws IOException {
        ByteBuffer u = uPlane.getBuffer().duplicate();
        ByteBuffer v = vPlane.getBuffer().duplicate();
        int uBase = u.position();
        int vBase = v.position();
        int chromaWidth = width / 2;
        int chromaHeight = height / 2;
        for (int y = 0; y < chromaHeight; y++) {
            int uRow = uBase + y * uPlane.getRowStride();
            int vRow = vBase + y * vPlane.getRowStride();
            int sourceRow = ySize + y * width;
            for (int x = 0; x < chromaWidth; x++) {
                byte vValue = nv21[sourceRow + x * 2];
                byte uValue = nv21[sourceRow + x * 2 + 1];
                putPlaneByte(v, vRow + x * vPlane.getPixelStride(), vValue);
                putPlaneByte(u, uRow + x * uPlane.getPixelStride(), uValue);
            }
        }
    }

    private static void putPlaneByte(ByteBuffer buffer, int index, byte value)
            throws IOException {
        if (index < 0 || index >= buffer.limit()) {
            throw new IOException("The encoder returned an invalid YUV input plane stride.");
        }
        buffer.put(index, value);
    }

    private static void verifyFrameMemoryBudget(int width, int height) throws IOException {
        long pixels = (long) width * (long) height;
        long nv21Bytes = pixels + pixels / 2L;
        long workingBytes = nv21Bytes * 3L;
        long maxHeap = Runtime.getRuntime().maxMemory();
        long safeBudget = maxHeap / 4L;
        if (workingBytes > safeBudget) {
            throw new IOException("This video is too large for the current memory budget. "
                    + "Try a lower resolution or process it on a device with more memory.");
        }
    }

    private static void checkCancelled(AtomicBoolean cancellation) {
        if (cancellation != null && cancellation.get()) {
            throw new CancellationException("Video stabilization was cancelled.");
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Video stabilization was interrupted.");
        }
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.trim().isEmpty()
                ? exception.getClass().getSimpleName() : message;
    }
}
