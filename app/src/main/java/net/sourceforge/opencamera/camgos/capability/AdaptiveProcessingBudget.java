// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.capability;

/**
 * Conservative runtime policy for optional, memory-heavy image processing.
 *
 * The policy never upgrades a feature to LIVE. It only decides whether a
 * deferred job may start and how much image detail the tracker should inspect.
 * Thermal values match Android PowerManager values without depending on the
 * Android framework, keeping the decision deterministic and JVM-testable.
 */
public final class AdaptiveProcessingBudget {
    public static final int THERMAL_UNKNOWN = -1;
    public static final int THERMAL_NONE = 0;
    public static final int THERMAL_LIGHT = 1;
    public static final int THERMAL_MODERATE = 2;
    public static final int THERMAL_SEVERE = 3;
    public static final int THERMAL_CRITICAL = 4;
    public static final int THERMAL_EMERGENCY = 5;
    public static final int THERMAL_SHUTDOWN = 6;

    private AdaptiveProcessingBudget() {
    }

    public static final class Policy {
        public final boolean canStartOfflineProcessing;
        public final boolean reducedTracking;
        public final int trackingMaxWidth;
        public final int trackingMaxHeight;
        public final int maxConcurrentHeavyJobs;
        public final String reason;

        private Policy(boolean canStartOfflineProcessing, boolean reducedTracking,
                       int trackingMaxWidth, int trackingMaxHeight,
                       int maxConcurrentHeavyJobs, String reason) {
            this.canStartOfflineProcessing = canStartOfflineProcessing;
            this.reducedTracking = reducedTracking;
            this.trackingMaxWidth = trackingMaxWidth;
            this.trackingMaxHeight = trackingMaxHeight;
            this.maxConcurrentHeavyJobs = maxConcurrentHeavyJobs;
            this.reason = reason;
        }
    }

    /**
     * Evaluates a snapshot of available resources. availableMemoryMb is the
     * current free/available RAM, not total installed RAM.
     */
    public static Policy evaluate(int memoryClassMb, long availableMemoryMb,
                                  boolean lowRamDevice, int thermalStatus) {
        if (memoryClassMb < 192 || availableMemoryMb < 64L) {
            return blocked("Available memory is below the safe minimum for video processing.");
        }
        if (thermalStatus >= THERMAL_SEVERE) {
            return blocked("Device temperature is too high. Let the device cool, then retry.");
        }

        // One enhancement job at a time. Legacy devices receive a smaller
        // tracking frame to keep feature detection and optical flow bounded.
        if (lowRamDevice || memoryClassMb < 512 || availableMemoryMb < 256L) {
            return new Policy(true, true, 320, 240, 1,
                    "Low-memory mode: tracking is reduced to 320 × 240 and only one heavy job may run.");
        }
        if (thermalStatus == THERMAL_MODERATE || availableMemoryMb < 512L) {
            return new Policy(true, true, 480, 360, 1,
                    "Conservative mode: tracking is reduced to 480 × 360 and only one heavy job may run.");
        }
        return new Policy(true, false, 640, 480, 1,
                "Standard mode: tracking is capped at 640 × 480 and heavy processing stays serial.");
    }

    private static Policy blocked(String reason) {
        return new Policy(false, true, 320, 240, 0, reason);
    }
}
