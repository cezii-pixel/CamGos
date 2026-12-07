// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.capability;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Selects the highest frame rate advertised by the camera and supported by
 * the configured stream and encoder at one chosen output resolution.
 *
 * The display refresh rate is intentionally a separate output. A 60 Hz panel
 * cannot turn a 30 FPS camera stream into 60 FPS capture.
 *
 * This class performs preflight selection only. A real capture session must
 * still be configured and measured for dropped frames and thermal stability.
 */
public final class CaptureFpsSelector {
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private CaptureFpsSelector() {
    }

    public static final class FpsRange {
        public final int minFps;
        public final int maxFps;

        public FpsRange(int minFps, int maxFps) {
            if (minFps <= 0 || maxFps < minFps) {
                throw new IllegalArgumentException("Invalid camera FPS range.");
            }
            this.minFps = minFps;
            this.maxFps = maxFps;
        }

        public boolean isFixed() {
            return minFps == maxFps;
        }
    }

    public static final class Selection {
        /** Highest selected capture/output rate. It is not derived from panel Hz. */
        public final int captureFps;
        /** The exact advertised AE range that the camera session must use. */
        public final int cameraRangeMinFps;
        public final int cameraRangeMaxFps;
        /** Maximum update rate for a preview shown on the current display. */
        public final int previewUpdateCapFps;
        public final int displayRefreshHz;
        public final int streamDurationCapFps;
        public final boolean fixedCameraRate;
        public final boolean streamDurationWasUnknown;
        public final boolean requiresCaptureSessionValidation;

        private Selection(int captureFps, FpsRange cameraRange,
                           int displayRefreshHz, int streamDurationCapFps,
                           boolean streamDurationWasUnknown) {
            this.captureFps = captureFps;
            this.cameraRangeMinFps = cameraRange.minFps;
            this.cameraRangeMaxFps = cameraRange.maxFps;
            this.displayRefreshHz = Math.max(0, displayRefreshHz);
            this.previewUpdateCapFps = displayRefreshHz > 0
                    ? Math.min(captureFps, displayRefreshHz) : captureFps;
            this.streamDurationCapFps = streamDurationCapFps;
            this.fixedCameraRate = cameraRange.isFixed();
            this.streamDurationWasUnknown = streamDurationWasUnknown;
            this.requiresCaptureSessionValidation = true;
        }
    }

    /**
     * @param cameraRanges ranges reported for the selected camera output mode
     * @param maxConfiguredStreamMinDurationNs the slowest minimum frame duration
     *        among all streams in the session; zero means the value is unknown
     * @param encoderMaxSupportedFps the maximum FPS verified by an exact
     *        size-and-rate encoder query for the selected output dimensions
     * @param displayRefreshHz current panel refresh rate, used for preview only
     * @return highest preflight FPS selection, or null if no compatible FPS exists
     */
    public static Selection select(List<FpsRange> cameraRanges,
                                   long maxConfiguredStreamMinDurationNs,
                                   int encoderMaxSupportedFps,
                                   int displayRefreshHz) {
        if (cameraRanges == null || cameraRanges.isEmpty()
                || encoderMaxSupportedFps <= 0) {
            return null;
        }

        boolean durationUnknown = maxConfiguredStreamMinDurationNs <= 0L;
        int streamCap = durationUnknown
                ? Integer.MAX_VALUE
                : (int) Math.min(Integer.MAX_VALUE,
                        NANOS_PER_SECOND / maxConfiguredStreamMinDurationNs);
        int cap = Math.min(streamCap, encoderMaxSupportedFps);
        if (cap <= 0) {
            return null;
        }

        FpsRange bestRange = null;
        int bestFps = 0;
        for (FpsRange range : cameraRanges) {
            if (range == null || range.minFps > cap) {
                continue;
            }
            int candidate = Math.min(range.maxFps, cap);
            if (candidate > bestFps
                    || (candidate == bestFps && range.isFixed()
                    && bestRange != null && !bestRange.isFixed())) {
                bestFps = candidate;
                bestRange = range;
            }
        }

        if (bestRange == null || bestFps <= 0) {
            return null;
        }
        return new Selection(bestFps, bestRange, displayRefreshHz,
                durationUnknown ? 0 : streamCap, durationUnknown);
    }

    /**
     * Active capture variant. It returns only an entire AE range already
     * advertised by the camera whose maximum also fits the configured stream
     * duration and exact encoder rate. It never claims a clipped rate while
     * requesting a wider camera range.
     *
     * Unknown stream duration is rejected for active automatic selection:
     * without that bound the selected rate cannot be proven safe.
     */
    public static Selection selectExactCameraRange(List<FpsRange> cameraRanges,
                                                    long maxConfiguredStreamMinDurationNs,
                                                    int encoderMaxSupportedFps,
                                                    int displayRefreshHz) {
        if (cameraRanges == null || cameraRanges.isEmpty()
                || maxConfiguredStreamMinDurationNs <= 0L
                || encoderMaxSupportedFps <= 0) {
            return null;
        }

        int streamCap = (int) Math.min(Integer.MAX_VALUE,
                NANOS_PER_SECOND / maxConfiguredStreamMinDurationNs);
        int cap = Math.min(streamCap, encoderMaxSupportedFps);
        if (cap <= 0) {
            return null;
        }

        List<FpsRange> safeAdvertisedRanges = new ArrayList<>();
        for (FpsRange range : cameraRanges) {
            if (range != null && range.maxFps <= cap) {
                safeAdvertisedRanges.add(range);
            }
        }
        if (safeAdvertisedRanges.isEmpty()) {
            return null;
        }

        // Every returned range now fits the stream and encoder limits in full.
        return select(safeAdvertisedRanges, maxConfiguredStreamMinDurationNs,
                encoderMaxSupportedFps, displayRefreshHz);
    }

    /** Defensive immutable copy for callers that build capability snapshots. */
    public static List<FpsRange> immutableCopy(List<FpsRange> ranges) {
        if (ranges == null || ranges.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<>(ranges));
    }
}
