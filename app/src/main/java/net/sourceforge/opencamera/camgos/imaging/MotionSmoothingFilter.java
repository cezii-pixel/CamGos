// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.imaging;

import java.util.Arrays;

/**
 * Smooths the accumulated camera path and returns the correction transform
 * required to keep the output frame close to the smoothed path.
 *
 * The returned transform is intentionally separate from pixel warping. A
 * caller must apply it to decoded frames and enforce the returned crop budget.
 */
public final class MotionSmoothingFilter {
    private final int windowSize;
    private final float[] pathX;
    private final float[] pathY;
    private final float[] pathRotation;
    private final float[] pathLogScale;
    private int count;
    private int nextIndex;

    private float cameraX;
    private float cameraY;
    private float cameraRotation;
    private float cameraLogScale;

    public MotionSmoothingFilter() {
        this(9);
    }

    public MotionSmoothingFilter(int windowSize) {
        if (windowSize < 1 || windowSize >  sixtyFour()) {
            throw new IllegalArgumentException("windowSize must be between 1 and 64");
        }
        this.windowSize = windowSize;
        this.pathX = new float[windowSize];
        this.pathY = new float[windowSize];
        this.pathRotation = new float[windowSize];
        this.pathLogScale = new float[windowSize];
    }

    private static int sixtyFour() {
        return 64;
    }

    /** Current camera-motion compensation to apply to the current frame. */
    public static final class Correction {
        public final float translateX;
        public final float translateY;
        public final float rotationRadians;
        public final float scale;
        /** Minimum approximate fractional border that must be cropped. */
        public final float requiredCropFraction;

        private Correction(float translateX, float translateY, float rotationRadians,
                           float scale, float requiredCropFraction) {
            this.translateX = translateX;
            this.translateY = translateY;
            this.rotationRadians = rotationRadians;
            this.scale = scale;
            this.requiredCropFraction = requiredCropFraction;
        }
    }

    /**
     * Adds a new pairwise motion estimate and returns a correction. Low-
     * confidence estimates are ignored rather than allowed to destabilize the
     * accumulated camera path.
     */
    public Correction update(SparseOpticalFlowTracker.Motion motion,
                             int frameWidth, int frameHeight) {
        if (motion == null || frameWidth <= 0 || frameHeight <= 0) {
            throw new IllegalArgumentException("motion and positive frame size are required");
        }

        if (motion.isReliable()) {
            cameraX += motion.dx;
            cameraY += motion.dy;
            cameraRotation += motion.rotationRadians;
            cameraLogScale += (float) Math.log(Math.max(0.0001f, motion.scale));
        }

        pathX[nextIndex] = cameraX;
        pathY[nextIndex] = cameraY;
        pathRotation[nextIndex] = cameraRotation;
        pathLogScale[nextIndex] = cameraLogScale;
        nextIndex = (nextIndex + 1) % windowSize;
        if (count < windowSize) {
            count++;
        }

        float averageX = average(pathX, count);
        float averageY = average(pathY, count);
        float averageRotation = average(pathRotation, count);
        float averageLogScale = average(pathLogScale, count);

        float correctionX = averageX - cameraX;
        float correctionY = averageY - cameraY;
        float correctionRotation = averageRotation - cameraRotation;
        float correctionScale = (float) Math.exp(averageLogScale - cameraLogScale);

        float normalizedTranslation = Math.max(
                Math.abs(correctionX) / frameWidth,
                Math.abs(correctionY) / frameHeight);
        float rotationCrop = Math.abs((float) Math.sin(correctionRotation)) * 0.5f;
        float scaleCrop = Math.max(0.0f, (1.0f / Math.max(0.01f, correctionScale) - 1.0f) * 0.5f);
        float crop = clamp(normalizedTranslation + rotationCrop + scaleCrop + 0.015f,
                0.0f, 0.40f);

        return new Correction(correctionX, correctionY, correctionRotation,
                correctionScale, crop);
    }

    public void reset() {
        Arrays.fill(pathX, 0.0f);
        Arrays.fill(pathY, 0.0f);
        Arrays.fill(pathRotation, 0.0f);
        Arrays.fill(pathLogScale, 0.0f);
        count = 0;
        nextIndex = 0;
        cameraX = 0.0f;
        cameraY = 0.0f;
        cameraRotation = 0.0f;
        cameraLogScale = 0.0f;
    }

    private float average(float[] values, int size) {
        if (size <= 0) {
            return 0.0f;
        }
        float total = 0.0f;
        for (int i = 0; i < size; i++) {
            total += values[i];
        }
        return total / size;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
