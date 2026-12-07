// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.livephoto;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Surface-input video encoder for the Live Photo motion stream.
 *
 * The returned Surface must be attached to the active Camera2 capture session.
 * The camera shutter timestamp is supplied by Camera2 onCaptureStarted so the
 * pre-/post-shutter window uses the same sensor clock as the encoded frames.
 *
 * This class does not open a camera, create a capture session, save a still,
 * or publish media. The caller owns those lifecycle and storage operations.
 */
public final class LivePhotoEncoder implements AutoCloseable {
    public interface Listener {
        /** Called on the main thread when the pre-roll window has warmed up. */
        void onBufferReady();

        /** Called on the main thread once the pre-shutter window is accepted. */
        void onCaptureStarted();

        /** Called on the main thread after a complete motion window is available. */
        void onCaptureCompleted(LivePhotoSampleBuffer.CaptureSession capture,
                                MediaFormat encoderOutputFormat);

        /** Called on the main thread when a requested motion window cannot be collected. */
        void onCaptureError(String reason);

        /** Called on the main thread when the encoder can no longer run. */
        void onEncoderError(String message, Throwable error);
    }

    private final int width;
    private final int height;
    private final int frameRate;
    private final int bitRate;
    private final LivePhotoSampleBuffer sampleBuffer;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private HandlerThread callbackThread;
    private Handler callbackHandler;
    private MediaCodec codec;
    private Surface inputSurface;
    private volatile MediaFormat encoderOutputFormat;
    private volatile boolean running;
    private volatile boolean bufferReadyNotified;
    private boolean started;

    public LivePhotoEncoder(int width,
                            int height,
                            int frameRate,
                            int bitRate,
                            long maxBufferedDurationUs,
                            long maxBufferedBytes,
                            Listener listener) {
        if (width <= 0 || height <= 0 || frameRate <= 0 || bitRate <= 0) {
            throw new IllegalArgumentException("Live Photo encoder dimensions and rates must be positive.");
        }
        if (listener == null) {
            throw new IllegalArgumentException("A Live Photo encoder listener is required.");
        }
        this.width = width;
        this.height = height;
        this.frameRate = frameRate;
        this.bitRate = bitRate;
        this.sampleBuffer = new LivePhotoSampleBuffer(
                maxBufferedDurationUs, maxBufferedBytes);
        this.listener = listener;
    }

    /**
     * Starts the surface encoder and returns the camera output Surface.
     * The caller must attach this Surface to the active Camera2 session before
     * reporting Live Photo as armed.
     */
    public synchronized Surface start() throws IOException {
        if (running || codec != null) {
            throw new IllegalStateException("Live Photo encoder is already started.");
        }
        callbackThread = new HandlerThread("CamGos-LivePhotoEncoder");
        callbackThread.start();
        callbackHandler = new Handler(callbackThread.getLooper());

        try {
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            MediaFormat format = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, frameRate);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            inputSurface = codec.createInputSurface();
            codec.setCallback(codecCallback, callbackHandler);
            codec.start();
            started = true;
            running = true;
            return inputSurface;
        } catch (IOException | RuntimeException e) {
            releaseAfterStartFailure();
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException("Unable to start the Live Photo H.264 encoder.", e);
        }
    }

    /**
     * Marks the still-photo shutter using Camera2's onCaptureStarted timestamp.
     * The timestamp must share the camera Surface input clock and be in ns.
     */
    public synchronized boolean onCameraShutterStarted(long sensorTimestampNs,
                                                        long preShutterDurationUs,
                                                        long postShutterDurationUs) {
        if (!running || sensorTimestampNs <= 0L) {
            return false;
        }
        LivePhotoSampleBuffer.CaptureSession capture = sampleBuffer.beginCapture(
                sensorTimestampNs / 1000L,
                preShutterDurationUs,
                postShutterDurationUs);
        if (capture == null) {
            mainHandler.post(() -> listener.onCaptureError(
                    "The Live Photo pre-shutter buffer is not ready."));
            return false;
        }
        bufferReadyNotified = false;
        mainHandler.post(listener::onCaptureStarted);

        if (capture.isComplete()) {
            LivePhotoSampleBuffer.CaptureSession completed =
                    sampleBuffer.pollCompletedCapture();
            if (completed != null) {
                notifyCaptureResult(completed);
            }
        }
        return true;
    }

    public Surface getInputSurface() {
        return inputSurface;
    }

    public MediaFormat getEncoderOutputFormat() {
        return encoderOutputFormat;
    }

    public boolean isRunning() {
        return running;
    }

    public boolean isCaptureInProgress() {
        return sampleBuffer.isCaptureInProgress();
    }

    public boolean isReadyForCapture() {
        return running && !sampleBuffer.isCaptureInProgress()
                && sampleBuffer.isReadyForPreRoll(1_500_000L);
    }

    private final MediaCodec.Callback codecCallback = new MediaCodec.Callback() {
        @Override
        public void onInputBufferAvailable(MediaCodec mediaCodec, int index) {
            // Surface-input encoders do not consume ByteBuffer input buffers.
        }

        @Override
        public void onOutputBufferAvailable(MediaCodec mediaCodec,
                                            int index,
                                            MediaCodec.BufferInfo info) {
            try {
                if (!running || info == null || info.size <= 0
                        || (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        || (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    return;
                }

                ByteBuffer output = mediaCodec.getOutputBuffer(index);
                if (output == null || info.offset < 0
                        || info.size > output.capacity() - info.offset) {
                    return;
                }

                ByteBuffer view = output.duplicate();
                view.position(info.offset);
                view.limit(info.offset + info.size);
                byte[] encoded = new byte[info.size];
                view.get(encoded);

                boolean keyFrame =
                        (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                sampleBuffer.addSample(encoded, info.presentationTimeUs, keyFrame);

                LivePhotoSampleBuffer.CaptureSession completed =
                        sampleBuffer.pollCompletedCapture();
                if (completed != null) {
                    bufferReadyNotified = false;
                    notifyCaptureResult(completed);
                }
                boolean ready = sampleBuffer.isReadyForPreRoll(1_500_000L);
                if (ready && !bufferReadyNotified) {
                    bufferReadyNotified = true;
                    mainHandler.post(listener::onBufferReady);
                } else if (!ready) {
                    bufferReadyNotified = false;
                }
            } catch (RuntimeException e) {
                reportEncoderFailure("Live Photo encoder output processing failed.", e);
            } finally {
                try {
                    mediaCodec.releaseOutputBuffer(index, false);
                } catch (RuntimeException ignored) {
                    // The codec may have been closed while an output callback was in flight.
                }
            }
        }

        @Override
        public void onError(MediaCodec mediaCodec, MediaCodec.CodecException error) {
            running = false;
            sampleBuffer.abortCapture();
            reportEncoderFailure("The Live Photo hardware encoder reported an error.", error);
        }

        @Override
        public void onOutputFormatChanged(MediaCodec mediaCodec, MediaFormat format) {
            encoderOutputFormat = format;
        }
    };

    private void notifyCaptureResult(LivePhotoSampleBuffer.CaptureSession capture) {
        if (capture.isFailed()) {
            final String reason = capture.getFailureReason() != null
                    ? capture.getFailureReason()
                    : "The Live Photo motion segment could not be completed.";
            mainHandler.post(() -> listener.onCaptureError(reason));
            return;
        }
        MediaFormat outputFormat = encoderOutputFormat;
        if (!capture.isComplete() || outputFormat == null) {
            mainHandler.post(() -> listener.onCaptureError(
                    "The Live Photo encoder did not provide a completed output format."));
            return;
        }
        mainHandler.post(() -> listener.onCaptureCompleted(capture, outputFormat));
    }

    private void reportEncoderFailure(String message, Throwable error) {
        mainHandler.post(() -> listener.onEncoderError(message, error));
    }

    private void releaseAfterStartFailure() {
        running = false;
        if (codec != null) {
            try {
                if (started) {
                    codec.stop();
                }
            } catch (RuntimeException ignored) {
                // Best effort release after partial configure/start.
            }
            try {
                codec.release();
            } catch (RuntimeException ignored) {
                // Best effort release after partial configure/start.
            }
            codec = null;
        }
        if (inputSurface != null) {
            inputSurface.release();
            inputSurface = null;
        }
        if (callbackThread != null) {
            callbackThread.quitSafely();
            callbackThread = null;
            callbackHandler = null;
        }
        started = false;
    }

    @Override
    public synchronized void close() {
        running = false;
        sampleBuffer.abortCapture();
        releaseAfterStartFailure();
    }
}
