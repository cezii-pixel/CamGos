// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.imaging;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Bounded-memory sparse feature tracker for luma frames.
 *
 * The tracker detects Shi-Tomasi corners, follows them with pyramidal
 * Lucas-Kanade optical flow, rejects poor forward/backward matches, then
 * estimates a robust global similarity transform from the surviving tracks.
 *
 * It deliberately does not own camera buffers or encode video. The caller
 * must feed timestamped frames and apply the returned transform in a video
 * processing pipeline. Keeping this class independent of Android makes its
 * math testable on the JVM and usable by both camera APIs.
 */
public final class SparseOpticalFlowTracker {
    private static final int PYRAMID_LEVELS = 3;
    private static final int PATCH_RADIUS = 4;
    private static final int MAX_FEATURES = 160;
    private static final int FEATURE_GRID_COLUMNS = 16;
    private static final int FEATURE_GRID_ROWS = 12;
    private static final int MAX_TRACKING_WIDTH = 640;
    private static final int MAX_TRACKING_HEIGHT = 480;
    private static final int MIN_FEATURE_SPACING = 8;
    private static final float CORNER_THRESHOLD = 42.0f;
    private static final float FORWARD_BACKWARD_LIMIT = 1.35f;
    private static final float RANSAC_INLIER_LIMIT = 2.4f;
    private static final int RANSAC_TRIALS = 96;

    private SparseOpticalFlowTracker() {
    }

    /**
     * Grayscale/luma frame. The data array is borrowed, not copied; callers
     * must not mutate or recycle it until estimate() returns.
     */
    public static final class GrayFrame {
        public final int width;
        public final int height;
        public final int rowStride;
        private final byte[] data;

        public GrayFrame(int width, int height, int rowStride, byte[] data) {
            if (width < 24 || height < 24 || rowStride < width || data == null
                    || data.length < rowStride * height) {
                throw new IllegalArgumentException("Invalid grayscale frame");
            }
            this.width = width;
            this.height = height;
            this.rowStride = rowStride;
            this.data = data;
        }

        private float sample(float x, float y) {
            if (x < 0.0f || y < 0.0f || x >= width - 1.0f || y >= height - 1.0f) {
                return Float.NaN;
            }
            int x0 = (int) x;
            int y0 = (int) y;
            float fx = x - x0;
            float fy = y - y0;
            float p00 = unsigned(data[y0 * rowStride + x0]);
            float p10 = unsigned(data[y0 * rowStride + x0 + 1]);
            float p01 = unsigned(data[(y0 + 1) * rowStride + x0]);
            float p11 = unsigned(data[(y0 + 1) * rowStride + x0 + 1]);
            float top = p00 + (p10 - p00) * fx;
            float bottom = p01 + (p11 - p01) * fx;
            return top + (bottom - top) * fy;
        }

        private float pixel(int x, int y) {
            return unsigned(data[y * rowStride + x]);
        }

        private static int unsigned(byte value) {
            return value & 0xff;
        }
    }

    /** Estimated motion from the previous frame to the current frame. */
    public static final class Motion {
        /** Translation of tracked scene points, in full-resolution pixels. */
        public final float dx;
        public final float dy;
        /** Rotation in radians, positive clockwise in image coordinates. */
        public final float rotationRadians;
        /** Uniform scale change from previous to current frame. */
        public final float scale;
        public final int trackedPoints;
        public final int inlierPoints;
        /** Inlier ratio, from 0 to 1. */
        public final float confidence;

        private Motion(float dx, float dy, float rotationRadians, float scale,
                       int trackedPoints, int inlierPoints, float confidence) {
            this.dx = dx;
            this.dy = dy;
            this.rotationRadians = rotationRadians;
            this.scale = scale;
            this.trackedPoints = trackedPoints;
            this.inlierPoints = inlierPoints;
            this.confidence = confidence;
        }

        public boolean isReliable() {
            return inlierPoints >= 6 && confidence >= 0.18f;
        }
    }

    private static final class Point {
        final float x;
        final float y;

        Point(float x, float y) {
            this.x = x;
            this.y = y;
        }
    }

    private static final class Track {
        final float x;
        final float y;
        final float nextX;
        final float nextY;

        Track(float x, float y, float nextX, float nextY) {
            this.x = x;
            this.y = y;
            this.nextX = nextX;
            this.nextY = nextY;
        }
    }

    private static final class Corner {
        final int x;
        final int y;
        final float score;

        Corner(int x, int y, float score) {
            this.x = x;
            this.y = y;
            this.score = score;
        }
    }

    private static final class Pyramid {
        final GrayFrame[] levels;

        Pyramid(GrayFrame frame) {
            int count = 1;
            while (count < PYRAMID_LEVELS
                    && frame.width / (1 << count) >= 24
                    && frame.height / (1 << count) >= 24) {
                count++;
            }
            levels = new GrayFrame[count];
            levels[0] = frame;
            for (int i = 1; i < count; i++) {
                levels[i] = downsample(levels[i - 1]);
            }
        }

        private static GrayFrame downsample(GrayFrame source) {
            int width = source.width / 2;
            int height = source.height / 2;
            int stride = width;
            byte[] result = new byte[stride * height];
            for (int y = 0; y < height; y++) {
                int sy = y * 2;
                for (int x = 0; x < width; x++) {
                    int sx = x * 2;
                    int sum = (int) source.pixel(sx, sy)
                            + (int) source.pixel(sx + 1, sy)
                            + (int) source.pixel(sx, sy + 1)
                            + (int) source.pixel(sx + 1, sy + 1);
                    result[y * stride + x] = (byte) (sum / 4);
                }
            }
            return new GrayFrame(width, height, stride, result);
        }
    }

    /**
     * Estimates camera motion between two equally sized luma frames.
     * Returns an identity, zero-confidence estimate when too few robust tracks
     * survive. It never fabricates a confident result from missing features.
     */
    public static Motion estimate(GrayFrame previous, GrayFrame current) {
        return estimate(previous, current, MAX_TRACKING_WIDTH, MAX_TRACKING_HEIGHT);
    }

    /**
     * Estimates motion with a device-selected tracking resolution ceiling.
     * The returned translation always remains in full-resolution frame pixels.
     */
    public static Motion estimate(GrayFrame previous, GrayFrame current,
                                  int maxTrackingWidth, int maxTrackingHeight) {
        if (maxTrackingWidth < 24 || maxTrackingHeight < 24
                || maxTrackingWidth > MAX_TRACKING_WIDTH
                || maxTrackingHeight > MAX_TRACKING_HEIGHT) {
            throw new IllegalArgumentException("Tracking limits must be between 24 and 640 × 480.");
        }
        if (previous == null || current == null) {
            throw new IllegalArgumentException("Frames must not be null");
        }
        if (previous.width != current.width || previous.height != current.height) {
            throw new IllegalArgumentException("Frame dimensions must match");
        }

        // Keep the visual-tracking workload bounded on large camera streams.
        // Motion is scaled back to original-frame pixels before it leaves this class.
        GrayFrame trackingPrevious = downsampleForTracking(
                previous, maxTrackingWidth, maxTrackingHeight);
        GrayFrame trackingCurrent = downsampleForTracking(
                current, maxTrackingWidth, maxTrackingHeight);
        float scaleX = previous.width / (float) trackingPrevious.width;
        float scaleY = previous.height / (float) trackingPrevious.height;

        Pyramid previousPyramid = new Pyramid(trackingPrevious);
        Pyramid currentPyramid = new Pyramid(trackingCurrent);
        List<Point> features = detectCorners(trackingPrevious);
        List<Track> tracks = new ArrayList<>(features.size());

        for (Point feature : features) {
            Point forward = trackPoint(previousPyramid, currentPyramid, feature.x, feature.y);
            if (forward == null) {
                continue;
            }
            Point backward = trackPoint(currentPyramid, previousPyramid, forward.x, forward.y);
            if (backward == null) {
                continue;
            }
            float fbError = distance(feature.x, feature.y, backward.x, backward.y);
            if (fbError <= FORWARD_BACKWARD_LIMIT) {
                tracks.add(new Track(feature.x, feature.y, forward.x, forward.y));
            }
        }

        Motion reducedMotion;
        if (tracks.size() < 6) {
            reducedMotion = new Motion(0.0f, 0.0f, 0.0f, 1.0f,
                    tracks.size(), 0, 0.0f);
        } else {
            reducedMotion = estimateSimilarity(tracks);
        }
        return new Motion(reducedMotion.dx * scaleX, reducedMotion.dy * scaleY,
                reducedMotion.rotationRadians, reducedMotion.scale,
                reducedMotion.trackedPoints, reducedMotion.inlierPoints,
                reducedMotion.confidence);
    }

    private static GrayFrame downsampleForTracking(GrayFrame frame,
                                                     int maxWidth, int maxHeight) {
        GrayFrame reduced = frame;
        while (reduced.width > maxWidth || reduced.height > maxHeight) {
            reduced = Pyramid.downsample(reduced);
        }
        return reduced;
    }

    private static List<Point> detectCorners(GrayFrame frame) {
        // Keep only the best corner in each grid cell. This bounds allocation
        // regardless of image resolution and gives spatially distributed tracks.
        Corner[] bestByCell = new Corner[FEATURE_GRID_COLUMNS * FEATURE_GRID_ROWS];
        for (int y = 3; y < frame.height - 3; y += 2) {
            int row = Math.min(FEATURE_GRID_ROWS - 1,
                    y * FEATURE_GRID_ROWS / frame.height);
            for (int x = 3; x < frame.width - 3; x += 2) {
                float score = shiTomasiScore(frame, x, y);
                if (score < CORNER_THRESHOLD) {
                    continue;
                }
                int column = Math.min(FEATURE_GRID_COLUMNS - 1,
                        x * FEATURE_GRID_COLUMNS / frame.width);
                int index = row * FEATURE_GRID_COLUMNS + column;
                Corner existing = bestByCell[index];
                if (existing == null || score > existing.score) {
                    bestByCell[index] = new Corner(x, y, score);
                }
            }
        }

        List<Corner> candidates = new ArrayList<>(bestByCell.length);
        for (Corner corner : bestByCell) {
            if (corner != null) {
                candidates.add(corner);
            }
        }
        Collections.sort(candidates, new Comparator<Corner>() {
            @Override
            public int compare(Corner a, Corner b) {
                return Float.compare(b.score, a.score);
            }
        });

        List<Point> selected = new ArrayList<>(Math.min(MAX_FEATURES, candidates.size()));
        int spacingSquared = MIN_FEATURE_SPACING * MIN_FEATURE_SPACING;
        for (Corner candidate : candidates) {
            boolean tooClose = false;
            for (Point point : selected) {
                int dx = candidate.x - (int) point.x;
                int dy = candidate.y - (int) point.y;
                if (dx * dx + dy * dy < spacingSquared) {
                    tooClose = true;
                    break;
                }
            }
            if (!tooClose) {
                selected.add(new Point(candidate.x, candidate.y));
                if (selected.size() >= MAX_FEATURES) {
                    break;
                }
            }
        }
        return selected;
    }

    private static float shiTomasiScore(GrayFrame frame, int centerX, int centerY) {
        float xx = 0.0f;
        float yy = 0.0f;
        float xy = 0.0f;
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int x = centerX + dx;
                int y = centerY + dy;
                float gx = (frame.pixel(x + 1, y) - frame.pixel(x - 1, y)) * 0.5f;
                float gy = (frame.pixel(x, y + 1) - frame.pixel(x, y - 1)) * 0.5f;
                xx += gx * gx;
                yy += gy * gy;
                xy += gx * gy;
            }
        }
        float trace = xx + yy;
        float discriminant = (float) Math.sqrt(
                Math.max(0.0f, (xx - yy) * (xx - yy) + 4.0f * xy * xy));
        return (trace - discriminant) * 0.5f;
    }

    private static Point trackPoint(
            Pyramid from, Pyramid to, float originalX, float originalY) {
        if (from.levels.length != to.levels.length) {
            return null;
        }
        float estimateX = originalX;
        float estimateY = originalY;

        for (int level = from.levels.length - 1; level >= 0; level--) {
            GrayFrame source = from.levels[level];
            GrayFrame target = to.levels[level];
            float divisor = (float) (1 << level);
            float sourceX = originalX / divisor;
            float sourceY = originalY / divisor;
            if (level == from.levels.length - 1) {
                estimateX = sourceX;
                estimateY = sourceY;
            } else {
                estimateX *= 2.0f;
                estimateY *= 2.0f;
            }

            for (int iteration = 0; iteration < 14; iteration++) {
                if (!inside(source, sourceX, sourceY, PATCH_RADIUS + 1)
                        || !inside(target, estimateX, estimateY, PATCH_RADIUS + 1)) {
                    return null;
                }

                float a11 = 0.0f;
                float a12 = 0.0f;
                float a22 = 0.0f;
                float b1 = 0.0f;
                float b2 = 0.0f;

                for (int dy = -PATCH_RADIUS; dy <= PATCH_RADIUS; dy++) {
                    for (int dx = -PATCH_RADIUS; dx <= PATCH_RADIUS; dx++) {
                        float reference = source.sample(sourceX + dx, sourceY + dy);
                        float sample = target.sample(estimateX + dx, estimateY + dy);
                        float gradX = (target.sample(estimateX + dx + 1.0f, estimateY + dy)
                                - target.sample(estimateX + dx - 1.0f, estimateY + dy)) * 0.5f;
                        float gradY = (target.sample(estimateX + dx, estimateY + dy + 1.0f)
                                - target.sample(estimateX + dx, estimateY + dy - 1.0f)) * 0.5f;
                        if (!isFinite(reference) || !isFinite(sample)
                                || !isFinite(gradX) || !isFinite(gradY)) {
                            return null;
                        }
                        float error = reference - sample;
                        a11 += gradX * gradX;
                        a12 += gradX * gradY;
                        a22 += gradY * gradY;
                        b1 += gradX * error;
                        b2 += gradY * error;
                    }
                }

                float determinant = a11 * a22 - a12 * a12;
                if (determinant < 1.0e-4f) {
                    return null;
                }
                float deltaX = (a22 * b1 - a12 * b2) / determinant;
                float deltaY = (a11 * b2 - a12 * b1) / determinant;
                if (!isFinite(deltaX) || !isFinite(deltaY)
                        || deltaX * deltaX + deltaY * deltaY > 16.0f) {
                    return null;
                }
                estimateX += deltaX;
                estimateY += deltaY;
                if (deltaX * deltaX + deltaY * deltaY < 0.0025f) {
                    break;
                }
            }
        }

        if (!inside(from.levels[0], originalX, originalY, PATCH_RADIUS + 1)
                || !inside(to.levels[0], estimateX, estimateY, PATCH_RADIUS + 1)) {
            return null;
        }
        return new Point(estimateX, estimateY);
    }

    private static boolean inside(GrayFrame frame, float x, float y, int margin) {
        return x >= margin && y >= margin
                && x < frame.width - margin - 1
                && y < frame.height - margin - 1;
    }

    private static Motion estimateSimilarity(List<Track> tracks) {
        int count = tracks.size();
        int bestInlierCount = 0;
        float bestA = 1.0f;
        float bestB = 0.0f;
        float bestTx = 0.0f;
        float bestTy = 0.0f;
        boolean hasModel = false;

        int trials = Math.min(RANSAC_TRIALS, count * 3);
        for (int trial = 0; trial < trials; trial++) {
            int first = (trial * 37 + 3) % count;
            int second = (trial * 67 + 11) % count;
            if (first == second) {
                second = (second + 1) % count;
            }
            Track a = tracks.get(first);
            Track b = tracks.get(second);
            float sourceDx = b.x - a.x;
            float sourceDy = b.y - a.y;
            float sourceLengthSquared = sourceDx * sourceDx + sourceDy * sourceDy;
            if (sourceLengthSquared < 25.0f) {
                continue;
            }
            float targetDx = b.nextX - a.nextX;
            float targetDy = b.nextY - a.nextY;
            float modelA = (sourceDx * targetDx + sourceDy * targetDy)
                    / sourceLengthSquared;
            float modelB = (sourceDx * targetDy - sourceDy * targetDx)
                    / sourceLengthSquared;
            float scale = (float) Math.sqrt(modelA * modelA + modelB * modelB);
            if (scale < 0.90f || scale > 1.10f) {
                continue;
            }

            float tx = a.nextX - (modelA * a.x - modelB * a.y);
            float ty = a.nextY - (modelB * a.x + modelA * a.y);
            int inliers = countInliers(tracks, modelA, modelB, tx, ty);
            if (inliers > bestInlierCount) {
                bestInlierCount = inliers;
                bestA = modelA;
                bestB = modelB;
                bestTx = tx;
                bestTy = ty;
                hasModel = true;
            }
        }

        if (!hasModel || bestInlierCount < 6) {
            return new Motion(0.0f, 0.0f, 0.0f, 1.0f,
                    count, bestInlierCount, 0.0f);
        }

        List<Track> inlierTracks = new ArrayList<>(bestInlierCount);
        for (Track track : tracks) {
            float predictedX = bestA * track.x - bestB * track.y + bestTx;
            float predictedY = bestB * track.x + bestA * track.y + bestTy;
            if (distance(predictedX, predictedY, track.nextX, track.nextY)
                    <= RANSAC_INLIER_LIMIT) {
                inlierTracks.add(track);
            }
        }

        float sourceMeanX = 0.0f;
        float sourceMeanY = 0.0f;
        float targetMeanX = 0.0f;
        float targetMeanY = 0.0f;
        for (Track track : inlierTracks) {
            sourceMeanX += track.x;
            sourceMeanY += track.y;
            targetMeanX += track.nextX;
            targetMeanY += track.nextY;
        }
        float inverseCount = 1.0f / inlierTracks.size();
        sourceMeanX *= inverseCount;
        sourceMeanY *= inverseCount;
        targetMeanX *= inverseCount;
        targetMeanY *= inverseCount;

        float denominator = 0.0f;
        float numeratorA = 0.0f;
        float numeratorB = 0.0f;
        for (Track track : inlierTracks) {
            float sx = track.x - sourceMeanX;
            float sy = track.y - sourceMeanY;
            float tx = track.nextX - targetMeanX;
            float ty = track.nextY - targetMeanY;
            denominator += sx * sx + sy * sy;
            numeratorA += sx * tx + sy * ty;
            numeratorB += sx * ty - sy * tx;
        }
        if (denominator < 1.0e-4f) {
            return new Motion(0.0f, 0.0f, 0.0f, 1.0f,
                    count, inlierTracks.size(), 0.0f);
        }

        float a = numeratorA / denominator;
        float b = numeratorB / denominator;
        float scale = (float) Math.sqrt(a * a + b * b);
        if (!isFinite(scale) || scale < 0.90f || scale > 1.10f) {
            return new Motion(0.0f, 0.0f, 0.0f, 1.0f,
                    count, inlierTracks.size(), 0.0f);
        }
        float tx = targetMeanX - (a * sourceMeanX - b * sourceMeanY);
        float ty = targetMeanY - (b * sourceMeanX + a * sourceMeanY);
        float rotation = (float) Math.atan2(b, a);
        float confidence = inlierTracks.size() / (float) count;
        return new Motion(tx, ty, rotation, scale,
                count, inlierTracks.size(), confidence);
    }

    private static int countInliers(
            List<Track> tracks, float a, float b, float tx, float ty) {
        int count = 0;
        for (Track track : tracks) {
            float predictedX = a * track.x - b * track.y + tx;
            float predictedY = b * track.x + a * track.y + ty;
            if (distance(predictedX, predictedY, track.nextX, track.nextY)
                    <= RANSAC_INLIER_LIMIT) {
                count++;
            }
        }
        return count;
    }

    private static float distance(float x1, float y1, float x2, float y2) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private static boolean isFinite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }
}
