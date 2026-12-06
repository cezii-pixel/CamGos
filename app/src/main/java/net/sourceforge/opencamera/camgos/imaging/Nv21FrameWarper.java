// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.imaging;

/**
 * CPU reference warp for NV21 video frames.
 *
 * This is an offline/post-recording building block, not a live camera filter.
 * It inverse-maps each output pixel through a similarity transform, uses
 * bilinear interpolation for luma, and nearest-neighbour sampling for VU
 * chroma pairs. It calculates the minimum safe crop up to a hard limit and
 * rejects transforms that would expose empty borders instead of stretching
 * edge pixels or introducing black wedges.
 *
 * A production video pipeline still needs MediaExtractor/MediaCodec,
 * timestamp/audio handling, queue backpressure, cancellation, and profiling.
 */
public final class Nv21FrameWarper {
    private static final float MAX_CROP_FRACTION = 0.40f;
    private static final int CROP_SEARCH_STEPS = 24;
    private static final float BOUNDS_EPSILON = 0.0001f;

    private Nv21FrameWarper() {
    }

    /** Forward transform from source-frame coordinates to stabilized output. */
    public static final class Transform {
        public final float translateX;
        public final float translateY;
        public final float rotationRadians;
        public final float scale;
        public final float requestedCropFraction;

        public Transform(float translateX, float translateY, float rotationRadians,
                         float scale, float requestedCropFraction) {
            if (!isFinite(translateX) || !isFinite(translateY)
                    || !isFinite(rotationRadians) || !isFinite(scale)
                    || !isFinite(requestedCropFraction) || scale <= 0.0f
                    || requestedCropFraction < 0.0f
                    || requestedCropFraction > MAX_CROP_FRACTION) {
                throw new IllegalArgumentException("Invalid frame transform");
            }
            this.translateX = translateX;
            this.translateY = translateY;
            this.rotationRadians = rotationRadians;
            this.scale = scale;
            this.requestedCropFraction = requestedCropFraction;
        }

        public static Transform fromCorrection(
                MotionSmoothingFilter.Correction correction) {
            if (correction == null) {
                throw new IllegalArgumentException("correction must not be null");
            }
            return new Transform(correction.translateX, correction.translateY,
                    correction.rotationRadians, correction.scale,
                    correction.requiredCropFraction);
        }
    }

    /** Warped frame and the crop actually used to keep all output samples valid. */
    public static final class WarpedFrame {
        public final byte[] nv21;
        public final int width;
        public final int height;
        public final float appliedCropFraction;

        private WarpedFrame(byte[] nv21, int width, int height, float cropFraction) {
            this.nv21 = nv21;
            this.width = width;
            this.height = height;
            this.appliedCropFraction = cropFraction;
        }
    }

    /**
     * Warps one tightly-packed NV21 frame. The source array is not modified.
     *
     * @throws IllegalArgumentException when dimensions/data/transform are
     * invalid or when no crop up to 40% per edge can keep the entire frame
     * within valid source pixels.
     */
    public static WarpedFrame warp(byte[] source, int width, int height,
                                   Transform transform) {
        if (source == null || transform == null || width < 4 || height < 4
                || (width & 1) != 0 || (height & 1) != 0) {
            throw new IllegalArgumentException("Expected an even-sized NV21 frame and transform");
        }

        long pixelCount = (long) width * (long) height;
        long frameBytes = pixelCount + pixelCount / 2L;
        if (pixelCount > Integer.MAX_VALUE || frameBytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Frame dimensions exceed the supported buffer size");
        }
        final int lumaSize = (int) pixelCount;
        final int expectedLength = (int) frameBytes;
        if (source.length < expectedLength) {
            throw new IllegalArgumentException("NV21 buffer is shorter than the expected frame");
        }

        int chromaWidth = width / 2;
        int chromaHeight = height / 2;
        float crop = findSafeCrop(transform, width, height, chromaWidth, chromaHeight);
        byte[] output = new byte[expectedLength];

        warpLuma(source, output, width, height, transform, crop);
        warpChroma(source, output, width, lumaSize,
                chromaWidth, chromaHeight, transform, crop);

        return new WarpedFrame(output, width, height, crop);
    }

    private static float findSafeCrop(Transform transform, int width, int height,
                                      int chromaWidth, int chromaHeight) {
        if (isSafe(transform, width, height, chromaWidth, chromaHeight,
                transform.requestedCropFraction)) {
            return transform.requestedCropFraction;
        }

        if (!isSafe(transform, width, height, chromaWidth, chromaHeight,
                MAX_CROP_FRACTION)) {
            throw new IllegalArgumentException(
                    "Motion is too large for a border-safe warp at the maximum crop");
        }

        float low = transform.requestedCropFraction;
        float high = MAX_CROP_FRACTION;
        for (int i = 0; i < CROP_SEARCH_STEPS; i++) {
            float middle = (low + high) * 0.5f;
            if (isSafe(transform, width, height, chromaWidth, chromaHeight, middle)) {
                high = middle;
            } else {
                low = middle;
            }
        }
        return high;
    }

    private static boolean isSafe(Transform transform, int width, int height,
                                  int chromaWidth, int chromaHeight,
                                  float cropFraction) {
        return cornersInside(transform, width, height,
                transform.translateX, transform.translateY, cropFraction)
                && cornersInside(transform, chromaWidth, chromaHeight,
                transform.translateX * 0.5f, transform.translateY * 0.5f,
                cropFraction);
    }

    private static boolean cornersInside(Transform transform, int width, int height,
                                         float translateX, float translateY,
                                         float cropFraction) {
        float[][] corners = {
                {0.0f, 0.0f},
                {width - 1.0f, 0.0f},
                {0.0f, height - 1.0f},
                {width - 1.0f, height - 1.0f}
        };
        for (float[] corner : corners) {
            float[] mapped = inverseMap(transform, corner[0], corner[1],
                    width, height, translateX, translateY, cropFraction);
            if (mapped[0] < -BOUNDS_EPSILON
                    || mapped[1] < -BOUNDS_EPSILON
                    || mapped[0] > width - 1.0f + BOUNDS_EPSILON
                    || mapped[1] > height - 1.0f + BOUNDS_EPSILON) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns source coordinates for one output coordinate. The inverse map
     * mirrors a forward scale/rotation/translation around the frame centre.
     */
    private static float[] inverseMap(Transform transform,
                                      float outputX, float outputY,
                                      int width, int height,
                                      float translateX, float translateY,
                                      float cropFraction) {
        float centerX = (width - 1.0f) * 0.5f;
        float centerY = (height - 1.0f) * 0.5f;
        float zoom = 1.0f / (1.0f - 2.0f * cropFraction);
        float dx = (outputX - centerX) / zoom - translateX;
        float dy = (outputY - centerY) / zoom - translateY;
        float cos = (float) Math.cos(transform.rotationRadians);
        float sin = (float) Math.sin(transform.rotationRadians);
        float sourceX = centerX + (cos * dx + sin * dy) / transform.scale;
        float sourceY = centerY + (-sin * dx + cos * dy) / transform.scale;
        return new float[]{sourceX, sourceY};
    }

    private static void warpLuma(byte[] source, byte[] output,
                                 int width, int height,
                                 Transform transform, float crop) {
        float centerX = (width - 1.0f) * 0.5f;
        float centerY = (height - 1.0f) * 0.5f;
        float zoom = 1.0f / (1.0f - 2.0f * crop);
        float cos = (float) Math.cos(transform.rotationRadians);
        float sin = (float) Math.sin(transform.rotationRadians);
        float inverseScale = 1.0f / transform.scale;
        for (int y = 0; y < height; y++) {
            int row = y * width;
            float dy = (y - centerY) / zoom - transform.translateY;
            for (int x = 0; x < width; x++) {
                float dx = (x - centerX) / zoom - transform.translateX;
                float sourceX = centerX + (cos * dx + sin * dy) * inverseScale;
                float sourceY = centerY + (-sin * dx + cos * dy) * inverseScale;
                output[row + x] = sampleBilinear(
                        source, width, height, sourceX, sourceY);
            }
        }
    }

    private static byte sampleBilinear(byte[] pixels, int width, int height,
                                       float x, float y) {
        float safeX = clamp(x, 0.0f, width - 1.0f);
        float safeY = clamp(y, 0.0f, height - 1.0f);
        int x0 = (int) Math.floor(safeX);
        int y0 = (int) Math.floor(safeY);
        int x1 = Math.min(width - 1, x0 + 1);
        int y1 = Math.min(height - 1, y0 + 1);
        float fx = safeX - x0;
        float fy = safeY - y0;

        float top = unsigned(pixels[y0 * width + x0]) * (1.0f - fx)
                + unsigned(pixels[y0 * width + x1]) * fx;
        float bottom = unsigned(pixels[y1 * width + x0]) * (1.0f - fx)
                + unsigned(pixels[y1 * width + x1]) * fx;
        int value = Math.round(top * (1.0f - fy) + bottom * fy);
        return (byte) Math.max(0, Math.min(255, value));
    }

    private static void warpChroma(byte[] source, byte[] output,
                                   int width, int lumaSize,
                                   int chromaWidth, int chromaHeight,
                                   Transform transform, float crop) {
        float centerX = (chromaWidth - 1.0f) * 0.5f;
        float centerY = (chromaHeight - 1.0f) * 0.5f;
        float zoom = 1.0f / (1.0f - 2.0f * crop);
        float cos = (float) Math.cos(transform.rotationRadians);
        float sin = (float) Math.sin(transform.rotationRadians);
        float inverseScale = 1.0f / transform.scale;
        float translateX = transform.translateX * 0.5f;
        float translateY = transform.translateY * 0.5f;
        for (int y = 0; y < chromaHeight; y++) {
            float dy = (y - centerY) / zoom - translateY;
            for (int x = 0; x < chromaWidth; x++) {
                float dx = (x - centerX) / zoom - translateX;
                float sourceXf = centerX + (cos * dx + sin * dy) * inverseScale;
                float sourceYf = centerY + (-sin * dx + cos * dy) * inverseScale;
                int sourceX = Math.max(0, Math.min(chromaWidth - 1,
                        Math.round(sourceXf)));
                int sourceY = Math.max(0, Math.min(chromaHeight - 1,
                        Math.round(sourceYf)));
                int sourceOffset = lumaSize + sourceY * width + sourceX * 2;
                int outputOffset = lumaSize + y * width + x * 2;
                // NV21 chroma order is V followed by U. Keep the pair together.
                output[outputOffset] = source[sourceOffset];
                output[outputOffset + 1] = source[sourceOffset + 1];
            }
        }
    }

    private static int unsigned(byte value) {
        return value & 0xff;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean isFinite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }
}
