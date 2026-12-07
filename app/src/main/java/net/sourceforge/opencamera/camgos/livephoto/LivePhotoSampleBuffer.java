// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.livephoto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A bounded pre/post-shutter buffer for already-encoded video samples.
 *
 * This class does not own a Camera2 session, encoder, muxer, or media-store
 * item. The camera integration must feed monotonic encoded presentation
 * timestamps and key-frame information from a real MediaCodec output path.
 */
public final class LivePhotoSampleBuffer {
    private final long maxBufferedDurationUs;
    private final long maxBytes;
    private final List<Sample> rollingSamples = new ArrayList<>();

    private long rollingBytes;
    private long lastInputTimestampUs = -1L;
    private CaptureSession activeCapture;
    private CaptureSession completedCapture;

    public LivePhotoSampleBuffer(long maxBufferedDurationUs, long maxBytes) {
        if (maxBufferedDurationUs <= 0L || maxBytes <= 0L) {
            throw new IllegalArgumentException("Buffer duration and byte budget must be positive.");
        }
        this.maxBufferedDurationUs = maxBufferedDurationUs;
        this.maxBytes = maxBytes;
    }

    /**
     * Adds one encoded access unit. Input bytes are defensively copied.
     *
     * @return true when the sample is accepted into the rolling buffer or an
     * active capture; false for invalid, out-of-order, over-budget, or
     * non-keyframe-leading rolling input.
     */
    public synchronized boolean addSample(byte[] encodedData,
                                           long presentationTimeUs,
                                           boolean keyFrame) {
        // Keep the completed capture as the only retained window until the
        // consumer takes ownership. This prevents two full byte budgets from
        // being retained at once.
        if (completedCapture != null) {
            return false;
        }
        if (encodedData == null || encodedData.length == 0 || presentationTimeUs < 0L
                || presentationTimeUs <= lastInputTimestampUs) {
            return false;
        }
        lastInputTimestampUs = presentationTimeUs;
        if (encodedData.length > maxBytes) {
            failActiveCapture("One encoded sample exceeds the Live Photo memory budget.");
            clearRollingBuffer();
            return false;
        }

        Sample sample = new Sample(encodedData, presentationTimeUs, keyFrame);
        if (activeCapture != null) {
            if (!activeCapture.append(sample, maxBytes)) {
                completedCapture = activeCapture;
                activeCapture = null;
                clearRollingBuffer();
                return false;
            }
            if (activeCapture.isComplete()) {
                completedCapture = activeCapture;
                activeCapture = null;
                clearRollingBuffer();
            }
            return true;
        }

        // A decodable rolling segment must always begin at a key frame.
        if (rollingSamples.isEmpty() && !keyFrame) {
            return false;
        }
        makeRoomForSample(sample.sizeBytes());
        if (rollingSamples.isEmpty() && !keyFrame) {
            return false;
        }
        rollingSamples.add(sample);
        rollingBytes += sample.sizeBytes();
        trimRollingBuffer();
        return true;
    }

    /**
     * Starts a single capture using the latest key frame at or before the
     * requested pre-shutter window. Returns null until enough decodable
     * pre-shutter samples exist.
     */
    public synchronized CaptureSession beginCapture(long shutterTimestampUs,
                                                     long preShutterDurationUs,
                                                     long postShutterDurationUs) {
        if (activeCapture != null || completedCapture != null
                || shutterTimestampUs < 0L
                || preShutterDurationUs <= 0L
                || postShutterDurationUs <= 0L
                || postShutterDurationUs > maxBufferedDurationUs
                || shutterTimestampUs < preShutterDurationUs
                || rollingSamples.isEmpty()) {
            return null;
        }
        final long preWindowStartUs = shutterTimestampUs - preShutterDurationUs;
        if (shutterTimestampUs > Long.MAX_VALUE - postShutterDurationUs) {
            return null;
        }
        final long postWindowEndUs = shutterTimestampUs + postShutterDurationUs;

        int startIndex = -1;
        for (int i = 0; i < rollingSamples.size(); i++) {
            Sample sample = rollingSamples.get(i);
            if (sample.presentationTimeUs > preWindowStartUs) {
                break;
            }
            if (sample.keyFrame) {
                startIndex = i;
            }
        }
        if (startIndex < 0) {
            return null;
        }

        // The encoder callback can lag behind Camera2's still-capture callback.
        // Include already-arrived post-shutter samples up to the first sample
        // at/after the requested end timestamp instead of rejecting the window.
        List<Sample> captureSamples = new ArrayList<>();
        long captureBytes = 0L;
        boolean hasPreShutterSample = false;
        boolean hasPostShutterEnd = false;
        for (int i = startIndex; i < rollingSamples.size(); i++) {
            Sample sample = rollingSamples.get(i);
            captureSamples.add(sample);
            captureBytes += sample.sizeBytes();
            if (sample.presentationTimeUs <= shutterTimestampUs) {
                hasPreShutterSample = true;
            }
            else if (sample.presentationTimeUs >= postWindowEndUs) {
                hasPostShutterEnd = true;
                break;
            }
        }
        if (captureSamples.isEmpty() || !hasPreShutterSample || captureBytes > maxBytes) {
            return null;
        }

        // Include the key-frame lead-in in the actual retained duration. The
        // first key frame may predate the requested pre-roll boundary.
        long captureStartUs = captureSamples.get(0).presentationTimeUs;
        if (postWindowEndUs < captureStartUs
                || postWindowEndUs - captureStartUs > maxBufferedDurationUs) {
            return null;
        }

        CaptureSession capture = new CaptureSession(
                shutterTimestampUs, postWindowEndUs, captureSamples, captureBytes);
        // The active capture owns the sample objects now. Clear only the
        // rolling list (payloads are immutable and shared by reference).
        clearRollingBuffer();
        if (hasPostShutterEnd) {
            completedCapture = capture;
        }
        else {
            activeCapture = capture;
        }
        return capture;
    }

    /** Cancels an active capture and resets the rolling window. */
    public synchronized void abortCapture() {
        if (activeCapture != null) {
            activeCapture.abort();
            activeCapture = null;
        }
        clearRollingBuffer();
    }

    /** Returns and clears the completed or failed capture, if one exists. */
    public synchronized CaptureSession pollCompletedCapture() {
        CaptureSession result = completedCapture;
        completedCapture = null;
        return result;
    }

    public synchronized int getBufferedSampleCount() {
        return rollingSamples.size();
    }

    public synchronized boolean isCaptureInProgress() {
        return activeCapture != null;
    }

    public synchronized boolean isReadyForPreRoll(long requiredDurationUs) {
        return requiredDurationUs > 0L
                && activeCapture == null
                && completedCapture == null
                && rollingSamples.size() >= 2
                && rollingSamples.get(0).keyFrame
                && getBufferedDurationUs() >= requiredDurationUs;
    }

    public synchronized long getBufferedBytes() {
        return rollingBytes;
    }

    public synchronized long getBufferedDurationUs() {
        if (rollingSamples.size() < 2) {
            return 0L;
        }
        return rollingSamples.get(rollingSamples.size() - 1).presentationTimeUs
                - rollingSamples.get(0).presentationTimeUs;
    }

    private void makeRoomForSample(int incomingBytes) {
        while (!rollingSamples.isEmpty() && rollingBytes > maxBytes - incomingBytes) {
            if (!discardThroughNextKeyFrame()) {
                return;
            }
        }
    }

    private void trimRollingBuffer() {
        while (!rollingSamples.isEmpty()
                && getBufferedDurationUs() > maxBufferedDurationUs) {
            if (!discardThroughNextKeyFrame()) {
                return;
            }
        }
    }

    /** Discards a complete GOP prefix and leaves the next key frame at index 0. */
    private boolean discardThroughNextKeyFrame() {
        int nextKeyFrame = -1;
        for (int i = 1; i < rollingSamples.size(); i++) {
            if (rollingSamples.get(i).keyFrame) {
                nextKeyFrame = i;
                break;
            }
        }
        if (nextKeyFrame < 0) {
            clearRollingBuffer();
            return false;
        }
        for (int i = 0; i < nextKeyFrame; i++) {
            rollingBytes -= rollingSamples.get(i).sizeBytes();
        }
        rollingSamples.subList(0, nextKeyFrame).clear();
        return true;
    }

    private void failActiveCapture(String reason) {
        if (activeCapture != null) {
            activeCapture.fail(reason);
            completedCapture = activeCapture;
            activeCapture = null;
        }
    }

    private void clearRollingBuffer() {
        rollingSamples.clear();
        rollingBytes = 0L;
    }

    /** Immutable encoded access unit. Payload access always returns a copy. */
    public static final class Sample {
        private final byte[] encodedData;
        public final long presentationTimeUs;
        public final boolean keyFrame;

        private Sample(byte[] encodedData, long presentationTimeUs, boolean keyFrame) {
            this.encodedData = encodedData.clone();
            this.presentationTimeUs = presentationTimeUs;
            this.keyFrame = keyFrame;
        }

        public byte[] getEncodedData() {
            return encodedData.clone();
        }

        public int sizeBytes() {
            return encodedData.length;
        }
    }

    /** A stable pre-/post-shutter sample set ready for muxing after completion. */
    public static final class CaptureSession {
        private final long shutterTimestampUs;
        private final long expectedEndTimestampUs;
        private final List<Sample> samples;
        private long byteCount;
        private boolean complete;
        private boolean failed;
        private String failureReason;

        private CaptureSession(long shutterTimestampUs,
                               long expectedEndTimestampUs,
                               List<Sample> initialSamples,
                               long initialBytes) {
            this.shutterTimestampUs = shutterTimestampUs;
            this.expectedEndTimestampUs = expectedEndTimestampUs;
            this.samples = new ArrayList<>(initialSamples);
            this.byteCount = initialBytes;
            if (!this.samples.isEmpty()
                    && this.samples.get(this.samples.size() - 1).presentationTimeUs
                    >= expectedEndTimestampUs) {
                complete = true;
            }
        }

        private boolean append(Sample sample, long byteBudget) {
            if (complete || failed) {
                return false;
            }
            Sample previous = samples.get(samples.size() - 1);
            if (sample.presentationTimeUs <= previous.presentationTimeUs
                    || sample.presentationTimeUs <= shutterTimestampUs) {
                fail("Encoded sample timestamps are not strictly increasing after shutter.");
                return false;
            }
            if (sample.sizeBytes() > byteBudget - byteCount) {
                fail("Live Photo capture exceeded its encoded sample memory budget.");
                return false;
            }
            samples.add(sample);
            byteCount += sample.sizeBytes();
            if (sample.presentationTimeUs >= expectedEndTimestampUs) {
                complete = true;
            }
            return true;
        }

        private void abort() {
            fail("Live Photo capture was cancelled.");
        }

        private void fail(String reason) {
            failed = true;
            complete = false;
            failureReason = reason;
        }

        public long getShutterTimestampUs() {
            return shutterTimestampUs;
        }

        public long getDurationUs() {
            if (samples.size() < 2) {
                return 0L;
            }
            return samples.get(samples.size() - 1).presentationTimeUs
                    - samples.get(0).presentationTimeUs;
        }

        public long getPostShutterDurationUs() {
            if (samples.isEmpty()) {
                return 0L;
            }
            return Math.max(0L,
                    samples.get(samples.size() - 1).presentationTimeUs
                            - shutterTimestampUs);
        }

        public long getByteCount() {
            return byteCount;
        }

        public boolean isComplete() {
            return complete;
        }

        public boolean isFailed() {
            return failed;
        }

        public String getFailureReason() {
            return failureReason;
        }

        public List<Sample> getSamples() {
            return Collections.unmodifiableList(new ArrayList<>(samples));
        }
    }
}
