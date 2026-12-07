// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos;

import net.sourceforge.opencamera.camgos.capability.AdaptiveProcessingBudget;
import net.sourceforge.opencamera.camgos.capability.CaptureFpsSelector;
import net.sourceforge.opencamera.camgos.capability.FeatureExecutionPlanner;
import net.sourceforge.opencamera.camgos.imaging.MotionSmoothingFilter;
import net.sourceforge.opencamera.camgos.imaging.Nv21FrameWarper;
import net.sourceforge.opencamera.camgos.imaging.SparseOpticalFlowTracker;
import net.sourceforge.opencamera.camgos.livephoto.LivePhotoSampleBuffer;

import org.junit.Test;

import java.util.List;
import java.util.Random;

import static org.junit.Assert.*;

public class CamGosCoreTest {
    @Test
    public void qhd120RequiresBothCameraAndEncoderSupport() {
        FeatureExecutionPlanner.DeviceProfile cameraOnly =
                new FeatureExecutionPlanner.DeviceProfile(
                        true, false, false, true, true, true, 4096, 12.0f);

        FeatureExecutionPlanner.Decision decision = FeatureExecutionPlanner.decide(
                FeatureExecutionPlanner.Feature.QHD_120_VIDEO, cameraOnly);

        assertEquals(FeatureExecutionPlanner.Mode.UNSUPPORTED, decision.mode);
        assertFalse(decision.isNative());
    }

    @Test
    public void unavailableNativeQhd120IsNeverSilentlyInterpolated() {
        FeatureExecutionPlanner.DeviceProfile lowEnd =
                new FeatureExecutionPlanner.DeviceProfile(
                        false, false, false, false, false, true, 768, 0.0f);

        FeatureExecutionPlanner.Decision nativeVideo = FeatureExecutionPlanner.decide(
                FeatureExecutionPlanner.Feature.QHD_120_VIDEO, lowEnd);
        FeatureExecutionPlanner.Decision interpolation = FeatureExecutionPlanner.decide(
                FeatureExecutionPlanner.Feature.FRAME_INTERPOLATION, lowEnd);

        assertEquals(FeatureExecutionPlanner.Mode.UNSUPPORTED, nativeVideo.mode);
        assertEquals(FeatureExecutionPlanner.Mode.UNSUPPORTED, interpolation.mode);
        assertTrue(interpolation.reason.contains("not integrated"));
    }

    @Test
    public void lowMemoryStabilizationFallsBackToDeferredProcessing() {
        FeatureExecutionPlanner.DeviceProfile lowMemory =
                new FeatureExecutionPlanner.DeviceProfile(
                        false, false, false, false, false, true, 256, 0.0f);

        FeatureExecutionPlanner.Decision decision = FeatureExecutionPlanner.decide(
                FeatureExecutionPlanner.Feature.FEATURE_POINT_STABILIZATION, lowMemory);

        assertEquals(FeatureExecutionPlanner.Mode.DEFERRED, decision.mode);
    }

    @Test
    public void opticalTelephotoIsPreferredOverSyntheticZoom() {
        FeatureExecutionPlanner.DeviceProfile device =
                new FeatureExecutionPlanner.DeviceProfile(
                        false, false, true, false, false, false, 1024, 0.0f);

        FeatureExecutionPlanner.Decision decision = FeatureExecutionPlanner.decide(
                FeatureExecutionPlanner.Feature.TELEPHOTO_ZOOM, device);

        assertEquals(FeatureExecutionPlanner.Mode.NATIVE, decision.mode);
    }

    @Test
    public void sparseFlowFindsAFeatureBasedTranslation() {
        int width = 192;
        int height = 144;
        int shiftX = 3;
        int shiftY = 2;
        byte[] previousPixels = new byte[width * height];
        byte[] currentPixels = new byte[width * height];
        Random random = new Random(71931L);

        for (int i = 0; i < previousPixels.length; i++) {
            previousPixels[i] = (byte) random.nextInt(256);
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int sourceX = x - shiftX;
                int sourceY = y - shiftY;
                if (sourceX >= 0 && sourceY >= 0) {
                    currentPixels[y * width + x] =
                            previousPixels[sourceY * width + sourceX];
                }
            }
        }

        SparseOpticalFlowTracker.GrayFrame previous =
                new SparseOpticalFlowTracker.GrayFrame(
                        width, height, width, previousPixels);
        SparseOpticalFlowTracker.GrayFrame current =
                new SparseOpticalFlowTracker.GrayFrame(
                        width, height, width, currentPixels);

        SparseOpticalFlowTracker.Motion motion =
                SparseOpticalFlowTracker.estimate(previous, current);

        assertNotNull(motion);
        assertTrue("Expected enough tracked points, got " + motion.trackedPoints,
                motion.trackedPoints >= 10);
        assertTrue("Expected a reliable motion estimate", motion.isReliable());
        assertEquals(shiftX, motion.dx, 1.0f);
        assertEquals(shiftY, motion.dy, 1.0f);
    }

    @Test
    public void blankFramesDoNotProduceConfidentMotion() {
        int width = 96;
        int height = 96;
        byte[] pixels = new byte[width * height];
        SparseOpticalFlowTracker.GrayFrame previous =
                new SparseOpticalFlowTracker.GrayFrame(width, height, width, pixels);
        SparseOpticalFlowTracker.GrayFrame current =
                new SparseOpticalFlowTracker.GrayFrame(width, height, width, pixels.clone());

        SparseOpticalFlowTracker.Motion motion =
                SparseOpticalFlowTracker.estimate(previous, current);

        assertFalse(motion.isReliable());
        assertEquals(0.0f, motion.confidence, 0.0f);
    }

    @Test
    public void stabilizerCanResetItsAccumulatedPath() {
        int width = 192;
        int height = 144;
        byte[] pixelsA = new byte[width * height];
        byte[] pixelsB = new byte[width * height];
        Random random = new Random(119L);
        for (int i = 0; i < pixelsA.length; i++) {
            pixelsA[i] = (byte) random.nextInt(256);
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int sourceX = x - 2;
                int sourceY = y;
                if (sourceX >= 0) {
                    pixelsB[y * width + x] = pixelsA[sourceY * width + sourceX];
                }
            }
        }

        SparseOpticalFlowTracker.Motion motion = SparseOpticalFlowTracker.estimate(
                new SparseOpticalFlowTracker.GrayFrame(width, height, width, pixelsA),
                new SparseOpticalFlowTracker.GrayFrame(width, height, width, pixelsB));
        MotionSmoothingFilter filter = new MotionSmoothingFilter(5);
        filter.update(motion, width, height);
        filter.reset();

        SparseOpticalFlowTracker.Motion still = SparseOpticalFlowTracker.estimate(
                new SparseOpticalFlowTracker.GrayFrame(width, height, width, pixelsA),
                new SparseOpticalFlowTracker.GrayFrame(width, height, width, pixelsA.clone()));
        MotionSmoothingFilter.Correction correction =
                filter.update(still, width, height);

        assertEquals(0.0f, correction.translateX, 0.0001f);
        assertEquals(0.0f, correction.translateY, 0.0001f);
        assertEquals(1.0f, correction.scale, 0.0001f);
    }

    @Test
    public void nv21IdentityWarpPreservesEveryPixel() {
        int width = 16;
        int height = 12;
        int lumaSize = width * height;
        byte[] source = new byte[lumaSize + lumaSize / 2];
        for (int i = 0; i < lumaSize; i++) {
            source[i] = (byte) (i & 0xff);
        }
        for (int i = lumaSize; i < source.length; i += 2) {
            source[i] = (byte) 127;     // V
            source[i + 1] = (byte) 133; // U
        }

        Nv21FrameWarper.WarpedFrame result = Nv21FrameWarper.warp(
                source, width, height,
                new Nv21FrameWarper.Transform(0.0f, 0.0f, 0.0f, 1.0f, 0.0f));

        assertEquals(0.0f, result.appliedCropFraction, 0.00001f);
        assertArrayEquals(source, result.nv21);
        assertEquals(width, result.width);
        assertEquals(height, result.height);
    }

    @Test
    public void nv21TranslationUsesSafeCropInsteadOfEmptyBorders() {
        int width = 32;
        int height = 24;
        int lumaSize = width * height;
        byte[] source = new byte[lumaSize + lumaSize / 2];
        for (int i = 0; i < lumaSize; i++) {
            source[i] = (byte) ((i * 13) & 0xff);
        }
        for (int i = lumaSize; i < source.length; i += 2) {
            source[i] = (byte) 128;
            source[i + 1] = (byte) 128;
        }

        Nv21FrameWarper.WarpedFrame result = Nv21FrameWarper.warp(
                source, width, height,
                new Nv21FrameWarper.Transform(2.0f, -1.0f, 0.02f, 1.0f, 0.0f));

        assertTrue("A translation/rotation should require a crop",
                result.appliedCropFraction > 0.0f);
        assertTrue("The crop must stay within the safety limit",
                result.appliedCropFraction <= 0.40f);
        assertEquals(source.length, result.nv21.length);
        assertFalse("The transformed output must not be the original frame",
                java.util.Arrays.equals(source, result.nv21));
    }

    @Test(expected = IllegalArgumentException.class)
    public void nv21WarpRejectsMotionThatCannotBeSafelyCropped() {
        int width = 16;
        int height = 12;
        int lumaSize = width * height;
        byte[] source = new byte[lumaSize + lumaSize / 2];
        Nv21FrameWarper.warp(source, width, height,
                new Nv21FrameWarper.Transform(100.0f, 0.0f, 0.0f, 1.0f, 0.0f));
    }

    @Test(expected = IllegalArgumentException.class)
    public void nv21WarpRejectsTruncatedBuffers() {
        Nv21FrameWarper.warp(new byte[20], 16, 12,
                new Nv21FrameWarper.Transform(0.0f, 0.0f, 0.0f, 1.0f, 0.0f));
    }

    @Test
    public void highResolutionTrackingReturnsMotionInOriginalFramePixels() {
        int width = 1280;
        int height = 720;
        int shiftX = 6;
        int shiftY = 4;
        byte[] previousPixels = new byte[width * height];
        byte[] currentPixels = new byte[width * height];
        Random random = new Random(733L);
        for (int i = 0; i < previousPixels.length; i++) {
            previousPixels[i] = (byte) random.nextInt(256);
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int sourceX = x - shiftX;
                int sourceY = y - shiftY;
                if (sourceX >= 0 && sourceY >= 0) {
                    currentPixels[y * width + x] =
                            previousPixels[sourceY * width + sourceX];
                }
            }
        }

        SparseOpticalFlowTracker.Motion motion =
                SparseOpticalFlowTracker.estimate(
                        new SparseOpticalFlowTracker.GrayFrame(
                                width, height, width, previousPixels),
                        new SparseOpticalFlowTracker.GrayFrame(
                                width, height, width, currentPixels));

        assertTrue("The downsampled tracker should retain enough points",
                motion.trackedPoints >= 10);
        assertTrue("High-resolution translation should be reliable",
                motion.isReliable());
        assertEquals(shiftX, motion.dx, 1.5f);
        assertEquals(shiftY, motion.dy, 1.5f);
    }

    @Test
    public void adaptiveBudgetUsesStandardTrackingOnHealthyDevices() {
        AdaptiveProcessingBudget.Policy policy = AdaptiveProcessingBudget.evaluate(
                2048, 1024L, false, AdaptiveProcessingBudget.THERMAL_NONE);

        assertTrue(policy.canStartOfflineProcessing);
        assertFalse(policy.reducedTracking);
        assertEquals(640, policy.trackingMaxWidth);
        assertEquals(480, policy.trackingMaxHeight);
        assertEquals(1, policy.maxConcurrentHeavyJobs);
    }

    @Test
    public void adaptiveBudgetReducesTrackingOnLowRamDevices() {
        AdaptiveProcessingBudget.Policy policy = AdaptiveProcessingBudget.evaluate(
                384, 180L, true, AdaptiveProcessingBudget.THERMAL_LIGHT);

        assertTrue(policy.canStartOfflineProcessing);
        assertTrue(policy.reducedTracking);
        assertEquals(320, policy.trackingMaxWidth);
        assertEquals(240, policy.trackingMaxHeight);
        assertEquals(1, policy.maxConcurrentHeavyJobs);
    }

    @Test
    public void adaptiveBudgetUsesIntermediateTrackingWhenWarmOrMemoryIsTight() {
        AdaptiveProcessingBudget.Policy policy = AdaptiveProcessingBudget.evaluate(
                1024, 400L, false, AdaptiveProcessingBudget.THERMAL_MODERATE);

        assertTrue(policy.canStartOfflineProcessing);
        assertTrue(policy.reducedTracking);
        assertEquals(480, policy.trackingMaxWidth);
        assertEquals(360, policy.trackingMaxHeight);
    }

    @Test
    public void adaptiveBudgetBlocksHeavyProcessingWhenMemoryIsUnsafe() {
        AdaptiveProcessingBudget.Policy policy = AdaptiveProcessingBudget.evaluate(
                128, 512L, true, AdaptiveProcessingBudget.THERMAL_NONE);

        assertFalse(policy.canStartOfflineProcessing);
        assertEquals(0, policy.maxConcurrentHeavyJobs);
        assertTrue(policy.reason.contains("memory"));
    }

    @Test
    public void adaptiveBudgetPausesAtSevereThermalStatus() {
        AdaptiveProcessingBudget.Policy policy = AdaptiveProcessingBudget.evaluate(
                2048, 1024L, false, AdaptiveProcessingBudget.THERMAL_SEVERE);

        assertFalse(policy.canStartOfflineProcessing);
        assertTrue(policy.reason.contains("cool"));
    }


    @Test
    public void gpuAndNeuralApiAloneDoNotClaimAiTelephotoExists() {
        FeatureExecutionPlanner.DeviceProfile computeDevice =
                new FeatureExecutionPlanner.DeviceProfile(
                        false, false, false, true, true, true, 4096, 8.0f);

        FeatureExecutionPlanner.Decision decision = FeatureExecutionPlanner.decide(
                FeatureExecutionPlanner.Feature.TELEPHOTO_ZOOM, computeDevice);

        assertEquals(FeatureExecutionPlanner.Mode.UNSUPPORTED, decision.mode);
        assertTrue(decision.reason.contains("not integrated"));
    }

    @Test
    public void highMemoryDoesNotClaimTwelveKUpscalerExists() {
        FeatureExecutionPlanner.DeviceProfile flagship =
                new FeatureExecutionPlanner.DeviceProfile(
                        true, true, false, true, true, true, 8192, 5.0f);

        FeatureExecutionPlanner.Decision decision = FeatureExecutionPlanner.decide(
                FeatureExecutionPlanner.Feature.UPSCALE_PHOTO_12K, flagship);

        assertEquals(FeatureExecutionPlanner.Mode.UNSUPPORTED, decision.mode);
    }

    @Test
    public void stabilizationIsNeverMarkedLiveBeforeCameraIntegration() {
        FeatureExecutionPlanner.DeviceProfile powerfulDevice =
                new FeatureExecutionPlanner.DeviceProfile(
                        true, true, false, true, true, true, 8192, 5.0f);

        FeatureExecutionPlanner.Decision decision = FeatureExecutionPlanner.decide(
                FeatureExecutionPlanner.Feature.FEATURE_POINT_STABILIZATION,
                powerfulDevice);

        assertEquals(FeatureExecutionPlanner.Mode.DEFERRED, decision.mode);
    }

    @Test
    public void sixtyHertzDisplayCannotUpgradeThirtyFpsCameraToSixty() {
        List<CaptureFpsSelector.FpsRange> camera =
                java.util.Arrays.asList(new CaptureFpsSelector.FpsRange(30, 30));

        CaptureFpsSelector.Selection result = CaptureFpsSelector.select(
                camera, 33_333_333L, 60, 60);

        assertNotNull(result);
        assertEquals(30, result.captureFps);
        assertEquals(30, result.previewUpdateCapFps);
        assertEquals(60, result.displayRefreshHz);
    }

    @Test
    public void cameraAndEncoderSixtyFpsCanUseSixtyHertzPreview() {
        List<CaptureFpsSelector.FpsRange> camera =
                java.util.Arrays.asList(
                        new CaptureFpsSelector.FpsRange(30, 30),
                        new CaptureFpsSelector.FpsRange(60, 60));

        CaptureFpsSelector.Selection result = CaptureFpsSelector.select(
                camera, 16_666_666L, 60, 60);

        assertNotNull(result);
        assertEquals(60, result.captureFps);
        assertEquals(60, result.previewUpdateCapFps);
        assertTrue(result.fixedCameraRate);
    }

    @Test
    public void cameraCaptureCanExceedPanelRefreshWithoutBeingCapped() {
        List<CaptureFpsSelector.FpsRange> camera =
                java.util.Arrays.asList(new CaptureFpsSelector.FpsRange(90, 90));

        CaptureFpsSelector.Selection result = CaptureFpsSelector.select(
                camera, 11_111_111L, 120, 60);

        assertNotNull(result);
        assertEquals(90, result.captureFps);
        assertEquals(60, result.previewUpdateCapFps);
    }

    @Test
    public void outputStreamDurationAndEncoderBothCapSelectedCameraRate() {
        List<CaptureFpsSelector.FpsRange> camera =
                java.util.Arrays.asList(new CaptureFpsSelector.FpsRange(30, 30),
                        new CaptureFpsSelector.FpsRange(60, 60),
                        new CaptureFpsSelector.FpsRange(120, 120));

        CaptureFpsSelector.Selection result = CaptureFpsSelector.select(
                camera, 16_666_666L, 60, 90);

        assertNotNull(result);
        assertEquals(60, result.captureFps);
        assertEquals(60, result.streamDurationCapFps);
        assertEquals(60, result.previewUpdateCapFps);
    }

    @Test
    public void selectorRequiresRuntimeValidationWhenStreamDurationIsUnknown() {
        List<CaptureFpsSelector.FpsRange> camera =
                java.util.Arrays.asList(new CaptureFpsSelector.FpsRange(30, 60));

        CaptureFpsSelector.Selection result = CaptureFpsSelector.select(
                camera, 0L, 60, 120);

        assertNotNull(result);
        assertEquals(60, result.captureFps);
        assertTrue(result.streamDurationWasUnknown);
        assertTrue(result.requiresCaptureSessionValidation);
        assertEquals(60, result.previewUpdateCapFps);
    }

    @Test
    public void selectorRejectsCameraModesBeyondEncoderLimit() {
        List<CaptureFpsSelector.FpsRange> camera =
                java.util.Arrays.asList(new CaptureFpsSelector.FpsRange(90, 120));

        CaptureFpsSelector.Selection result = CaptureFpsSelector.select(
                camera, 8_333_333L, 60, 120);

        assertNull(result);
    }

    @Test
    public void exactFpsSelectionRejectsAdvertisedAeRangeWiderThanStreamLimit() {
        List<CaptureFpsSelector.FpsRange> camera =
                java.util.Arrays.asList(new CaptureFpsSelector.FpsRange(15, 60));

        CaptureFpsSelector.Selection result =
                CaptureFpsSelector.selectExactCameraRange(
                        camera, 33_333_333L, 60, 60);

        assertNull(result);
    }

    @Test
    public void exactFpsSelectionChoosesASeparateAdvertisedRangeThatFitsStreamLimit() {
        List<CaptureFpsSelector.FpsRange> camera =
                java.util.Arrays.asList(
                        new CaptureFpsSelector.FpsRange(15, 60),
                        new CaptureFpsSelector.FpsRange(15, 30));

        CaptureFpsSelector.Selection result =
                CaptureFpsSelector.selectExactCameraRange(
                        camera, 33_333_333L, 60, 60);

        assertNotNull(result);
        assertEquals(30, result.captureFps);
        assertEquals(15, result.cameraRangeMinFps);
        assertEquals(30, result.cameraRangeMaxFps);
    }

    @Test
    public void exactFpsSelectionRejectsAeRangeWiderThanEncoderLimit() {
        List<CaptureFpsSelector.FpsRange> camera =
                java.util.Arrays.asList(new CaptureFpsSelector.FpsRange(15, 60));

        CaptureFpsSelector.Selection result =
                CaptureFpsSelector.selectExactCameraRange(
                        camera, 16_666_666L, 30, 60);

        assertNull(result);
    }

    @Test
    public void exactFpsSelectionCanUseFullAdvertisedRangeWhenStreamAllowsIt() {
        List<CaptureFpsSelector.FpsRange> camera =
                java.util.Arrays.asList(new CaptureFpsSelector.FpsRange(15, 60));

        CaptureFpsSelector.Selection result =
                CaptureFpsSelector.selectExactCameraRange(
                        camera, 16_666_666L, 60, 60);

        assertNotNull(result);
        assertEquals(60, result.captureFps);
        assertEquals(15, result.cameraRangeMinFps);
        assertEquals(60, result.cameraRangeMaxFps);
    }

    @Test
    public void livePhotoBufferRequiresAKeyFrameAtTheStartOfTheRollingWindow() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(5_000_000L, 1024L);
        assertFalse(buffer.addSample(new byte[]{1}, 0L, false));
        assertTrue(buffer.addSample(new byte[]{2}, 500_000L, true));
        assertTrue(buffer.addSample(new byte[]{3}, 1_000_000L, false));
        assertEquals(2, buffer.getBufferedSampleCount());
    }

    @Test
    public void livePhotoCaptureRequiresKeyFrameAtOrBeforePreShutterWindow() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(5_000_000L, 1024L);
        assertTrue(buffer.addSample(new byte[]{1}, 2_100_000L, true));
        assertTrue(buffer.addSample(new byte[]{2}, 2_500_000L, false));

        assertNull(buffer.beginCapture(3_000_000L, 1_000_000L, 1_000_000L));
    }

    @Test
    public void livePhotoCaptureContainsPreAndPostShutterSamples() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(5_000_000L, 1024L);
        assertTrue(buffer.addSample(new byte[]{1}, 1_500_000L, true));
        assertTrue(buffer.addSample(new byte[]{2}, 2_000_000L, false));
        assertTrue(buffer.addSample(new byte[]{3}, 2_500_000L, false));
        assertTrue(buffer.addSample(new byte[]{4}, 3_000_000L, false));

        LivePhotoSampleBuffer.CaptureSession capture =
                buffer.beginCapture(3_000_000L, 1_000_000L, 1_000_000L);
        assertNotNull(capture);
        assertFalse(capture.isComplete());

        assertTrue(buffer.addSample(new byte[]{5}, 3_500_000L, false));
        assertTrue(buffer.addSample(new byte[]{6}, 4_000_000L, false));
        // Do not let a second rolling window consume another byte budget while
        // the completed capture still owns its encoded samples.
        assertFalse(buffer.addSample(new byte[]{7}, 4_500_000L, true));

        LivePhotoSampleBuffer.CaptureSession completed = buffer.pollCompletedCapture();
        assertNotNull(completed);
        assertTrue(completed.isComplete());
        assertFalse(completed.isFailed());
        assertEquals(6, completed.getSamples().size());
        assertEquals(1_000_000L, completed.getPostShutterDurationUs());
        assertEquals(2_500_000L, completed.getDurationUs());
        assertTrue(buffer.addSample(new byte[]{8}, 5_000_000L, true));
        assertEquals(1, buffer.getBufferedSampleCount());
    }

    @Test
    public void livePhotoCaptureIncludesPostShutterSamplesAlreadyDeliveredByEncoder() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(5_000_000L, 1024L);
        assertTrue(buffer.addSample(new byte[]{1}, 1_500_000L, true));
        assertTrue(buffer.addSample(new byte[]{2}, 2_000_000L, false));
        assertTrue(buffer.addSample(new byte[]{3}, 2_500_000L, false));
        assertTrue(buffer.addSample(new byte[]{4}, 3_000_000L, false));
        assertTrue(buffer.addSample(new byte[]{5}, 3_500_000L, false));
        assertTrue(buffer.addSample(new byte[]{6}, 4_000_000L, false));
        assertTrue(buffer.addSample(new byte[]{7}, 4_500_000L, false));

        LivePhotoSampleBuffer.CaptureSession capture =
                buffer.beginCapture(3_000_000L, 1_000_000L, 1_000_000L);

        assertNotNull(capture);
        assertTrue(capture.isComplete());
        assertEquals(6, capture.getSamples().size());
        assertEquals(2_500_000L, capture.getDurationUs());
        assertEquals(1_000_000L, capture.getPostShutterDurationUs());
        assertEquals(0, buffer.getBufferedSampleCount());
        assertNotNull(buffer.pollCompletedCapture());
    }

    @Test
    public void livePhotoRollingWindowTrimsOnlyAtTheNextKeyFrame() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(2_000_000L, 1024L);
        assertTrue(buffer.addSample(new byte[]{1}, 0L, true));
        assertTrue(buffer.addSample(new byte[]{2}, 1_000_000L, false));
        assertTrue(buffer.addSample(new byte[]{3}, 2_000_000L, true));
        assertTrue(buffer.addSample(new byte[]{4}, 3_000_000L, false));

        assertEquals(2, buffer.getBufferedSampleCount());
        assertEquals(1_000_000L, buffer.getBufferedDurationUs());
        assertTrue(buffer.beginCapture(3_000_000L, 1_000_000L, 1_000_000L)
                != null);
    }

    @Test
    public void livePhotoRejectsCombinedPreAndPostDurationBeyondTheBufferBudget() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(2_000_000L, 1024L);
        assertTrue(buffer.addSample(new byte[]{1}, 0L, true));
        assertTrue(buffer.addSample(new byte[]{2}, 1_000_000L, false));
        assertTrue(buffer.addSample(new byte[]{3}, 2_000_000L, false));

        // Requested pre/post duration is two seconds, but the keyframe lead-in
        // makes the actual retained interval three seconds.
        assertNull(buffer.beginCapture(2_000_000L, 1_000_000L, 1_000_000L));
    }

    @Test
    public void livePhotoCaptureFailsClosedWhenEncodedByteBudgetIsExceeded() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(5_000_000L, 12L);
        assertTrue(buffer.addSample(new byte[]{1, 2, 3, 4}, 0L, true));
        assertTrue(buffer.addSample(new byte[]{1, 2, 3, 4}, 1_000_000L, false));
        assertTrue(buffer.addSample(new byte[]{1, 2, 3, 4}, 2_000_000L, false));

        assertNotNull(buffer.beginCapture(2_000_000L, 2_000_000L, 1_000_000L));
        assertFalse(buffer.addSample(new byte[]{1, 2, 3, 4}, 3_000_000L, false));

        LivePhotoSampleBuffer.CaptureSession failed = buffer.pollCompletedCapture();
        assertNotNull(failed);
        assertTrue(failed.isFailed());
        assertNotNull(failed.getFailureReason());
        assertTrue(buffer.getBufferedBytes() == 0L);
    }

    @Test
    public void livePhotoBufferRejectsOutOfOrderTimestampsAndCopiesPayloads() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(5_000_000L, 1024L);
        byte[] source = new byte[]{7, 8, 9};
        assertTrue(buffer.addSample(source, 0L, true));
        source[0] = 99;
        assertFalse(buffer.addSample(new byte[]{4}, 0L, false));

        LivePhotoSampleBuffer.CaptureSession capture =
                buffer.beginCapture(1_000L, 1_000L, 1_000L);
        assertNotNull(capture);
        byte[] copied = capture.getSamples().get(0).getEncodedData();
        assertEquals(7, copied[0]);
        copied[0] = 33;
        assertEquals(7, capture.getSamples().get(0).getEncodedData()[0]);
    }

    @Test
    public void livePhotoRejectsPostWindowTimestampOverflow() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(5_000_000L, 1024L);
        long shutter = Long.MAX_VALUE - 100L;
        assertTrue(buffer.addSample(new byte[]{1}, shutter - 10L, true));

        assertNull(buffer.beginCapture(shutter, 10L, 200L));
    }

    @Test
    public void livePhotoReadinessRequiresWarmKeyframeWindowAndNoPendingCapture() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(5_000_000L, 4096L);
        assertFalse(buffer.isReadyForPreRoll(1_500_000L));
        assertTrue(buffer.addSample(new byte[]{1}, 0L, true));
        assertTrue(buffer.addSample(new byte[]{2}, 1_000_000L, false));
        assertFalse(buffer.isReadyForPreRoll(1_500_000L));
        assertTrue(buffer.addSample(new byte[]{3}, 1_500_000L, false));
        assertTrue(buffer.isReadyForPreRoll(1_500_000L));

        assertNotNull(buffer.beginCapture(1_500_000L, 1_500_000L, 1_000_000L));
        assertFalse(buffer.isReadyForPreRoll(1_500_000L));
    }

    @Test
    public void livePhotoAbortClearsTheActiveAndRollingWindow() {
        LivePhotoSampleBuffer buffer = new LivePhotoSampleBuffer(5_000_000L, 1024L);
        assertTrue(buffer.addSample(new byte[]{1}, 1_000_000L, true));
        assertTrue(buffer.addSample(new byte[]{2}, 2_000_000L, false));
        assertNotNull(buffer.beginCapture(2_000_000L, 1_000_000L, 1_000_000L));

        buffer.abortCapture();

        assertEquals(0, buffer.getBufferedSampleCount());
        assertEquals(0L, buffer.getBufferedBytes());
        assertNull(buffer.pollCompletedCapture());
    }

}
