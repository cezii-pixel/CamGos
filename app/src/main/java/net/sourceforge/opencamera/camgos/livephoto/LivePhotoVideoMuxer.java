// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.livephoto;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * Writes a completed encoded Live Photo sample window to an MP4 sidecar.
 *
 * The caller must provide the actual output MediaFormat reported by the
 * encoder, including codec-specific data (csd-0/csd-1). Codec-config buffers
 * must not be passed as regular samples. Audio is intentionally not added:
 * Live Photo audio remains an explicit future opt-in.
 */
public final class LivePhotoVideoMuxer {
    private LivePhotoVideoMuxer() {
    }

    public interface Cancellation {
        boolean isCancelled();
    }

    /**
     * Muxes a completed video capture to a new MP4 file.
     *
     * The destination is never overwritten. A temporary file is created in
     * the destination directory and renamed only after MediaMuxer.stop()
     * succeeds. Presentation timestamps are rebased to zero while preserving
     * their relative spacing.
     */
    public static File writeVideo(File destination,
                                  MediaFormat encoderOutputFormat,
                                  LivePhotoSampleBuffer.CaptureSession capture,
                                  int orientationDegrees,
                                  Cancellation cancellation) throws IOException {
        validateInputs(destination, encoderOutputFormat, capture, orientationDegrees);

        if (destination.exists()) {
            throw new IOException("The selected Live Photo video destination already exists.");
        }

        File parent = destination.getAbsoluteFile().getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
            throw new IOException("Unable to create the Live Photo output directory.");
        }

        File temporary = File.createTempFile("camgos_live_", ".muxing", parent);
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        boolean muxerStopped = false;
        boolean committed = false;
        try {
            muxer = new MediaMuxer(temporary.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (orientationDegrees != 0) {
                muxer.setOrientationHint(orientationDegrees);
            }

            int videoTrack = muxer.addTrack(encoderOutputFormat);
            muxer.start();
            muxerStarted = true;

            List<LivePhotoSampleBuffer.Sample> samples = capture.getSamples();
            long firstTimestampUs = samples.get(0).presentationTimeUs;
            long previousTimestampUs = -1L;

            for (LivePhotoSampleBuffer.Sample sample : samples) {
                if (cancellation != null && cancellation.isCancelled()) {
                    throw new IOException("Live Photo export was cancelled.");
                }
                long relativeTimestampUs = sample.presentationTimeUs - firstTimestampUs;
                if (relativeTimestampUs < 0L || relativeTimestampUs <= previousTimestampUs) {
                    throw new IOException("Live Photo samples have invalid presentation timestamps.");
                }
                previousTimestampUs = relativeTimestampUs;

                byte[] payload = sample.getEncodedData();
                if (payload.length == 0) {
                    throw new IOException("Live Photo contains an empty encoded sample.");
                }

                ByteBuffer data = ByteBuffer.wrap(payload);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                info.set(0, payload.length, relativeTimestampUs,
                        sample.keyFrame ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                muxer.writeSampleData(videoTrack, data, info);
            }

            muxer.stop();
            muxerStopped = true;
            muxer.release();
            muxer = null;

            if (destination.exists()) {
                throw new IOException("The selected Live Photo video destination was created concurrently.");
            }
            if (!temporary.renameTo(destination)) {
                throw new IOException("Unable to commit the Live Photo MP4 output.");
            }
            committed = true;
            return destination;
        } catch (RuntimeException e) {
            throw new IOException("Unable to mux the Live Photo video stream.", e);
        } finally {
            if (muxer != null) {
                try {
                    if (muxerStarted && !muxerStopped) {
                        muxer.stop();
                    }
                } catch (RuntimeException ignored) {
                    // Preserve the original export failure.
                }
                try {
                    muxer.release();
                } catch (RuntimeException ignored) {
                    // Preserve the original export failure.
                }
            }
            if (!committed && temporary.exists() && !temporary.delete()) {
                // Best effort cleanup. The destination remains untouched.
                temporary.deleteOnExit();
            }
        }
    }

    private static void validateInputs(File destination,
                                       MediaFormat outputFormat,
                                       LivePhotoSampleBuffer.CaptureSession capture,
                                       int orientationDegrees) throws IOException {
        if (destination == null || outputFormat == null || capture == null) {
            throw new IOException("Live Photo output, encoder format and capture are required.");
        }
        if (orientationDegrees != 0 && orientationDegrees != 90
                && orientationDegrees != 180 && orientationDegrees != 270) {
            throw new IOException("Unsupported Live Photo orientation hint.");
        }
        if (capture.isFailed() || !capture.isComplete()) {
            throw new IOException("Only a completed, successful Live Photo can be muxed.");
        }
        List<LivePhotoSampleBuffer.Sample> samples = capture.getSamples();
        if (samples.size() < 2) {
            throw new IOException("Live Photo motion requires at least two encoded samples.");
        }
        if (!samples.get(0).keyFrame) {
            throw new IOException("Live Photo motion must begin at a key frame.");
        }
        String mime = outputFormat.getString(MediaFormat.KEY_MIME);
        if (!"video/avc".equals(mime) && !"video/hevc".equals(mime)) {
            throw new IOException("Live Photo output requires an AVC or HEVC encoder format.");
        }
        if (!outputFormat.containsKey(MediaFormat.KEY_WIDTH)
                || !outputFormat.containsKey(MediaFormat.KEY_HEIGHT)
                || outputFormat.getInteger(MediaFormat.KEY_WIDTH) <= 0
                || outputFormat.getInteger(MediaFormat.KEY_HEIGHT) <= 0) {
            throw new IOException("Live Photo encoder output dimensions are invalid.");
        }
        if (destination.exists()) {
            throw new IOException("The selected Live Photo video destination already exists.");
        }
    }
}
