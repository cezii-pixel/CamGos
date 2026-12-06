// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.capability;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;

import net.sourceforge.opencamera.cameracontroller.CameraController;

import java.util.List;

/**
 * Validates a requested video mode against both camera stream capabilities
 * and at least one hardware/software encoder. This does not replace a real
 * capture-session validation; the final recorder must still handle failures.
 */
public final class CameraCapabilityProbe {
    private CameraCapabilityProbe() {
    }

    public static boolean supportsNativeQhd120(CameraController.CameraFeatures features) {
        return supportsNativeVideoMode(features, "video/avc", 2560, 1440, 120);
    }

    public static boolean supportsNativeVideoMode(
            CameraController.CameraFeatures features,
            String mimeType,
            int width,
            int height,
            int framesPerSecond) {
        if (features == null || mimeType == null || width <= 0 || height <= 0
                || framesPerSecond <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            return false;
        }

        boolean cameraSupportsMode = supportsCameraStream(
                features.video_sizes, width, height, framesPerSecond)
                || supportsCameraStream(
                features.video_sizes_high_speed, width, height, framesPerSecond);

        if (!cameraSupportsMode) {
            return false;
        }
        return hasCompatibleEncoder(mimeType, width, height, framesPerSecond);
    }

    private static boolean supportsCameraStream(
            List<CameraController.Size> sizes,
            int requestedWidth,
            int requestedHeight,
            int framesPerSecond) {
        if (sizes == null) {
            return false;
        }
        for (CameraController.Size size : sizes) {
            boolean sameOrientation = size.width >= requestedWidth
                    && size.height >= requestedHeight;
            boolean rotatedOrientation = size.width >= requestedHeight
                    && size.height >= requestedWidth;
            if ((sameOrientation || rotatedOrientation)
                    && size.supportsFrameRate(framesPerSecond)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCompatibleEncoder(
            String mimeType,
            int width,
            int height,
            int framesPerSecond) {
        try {
            MediaCodecList codecList = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo codecInfo : codecList.getCodecInfos()) {
                if (!codecInfo.isEncoder()) {
                    continue;
                }
                for (String supportedType : codecInfo.getSupportedTypes()) {
                    if (!mimeType.equalsIgnoreCase(supportedType)) {
                        continue;
                    }
                    MediaCodecInfo.VideoCapabilities videoCapabilities =
                            codecInfo.getCapabilitiesForType(supportedType).getVideoCapabilities();
                    if (videoCapabilities == null) {
                        continue;
                    }
                    if (videoCapabilities.areSizeAndRateSupported(
                            width, height, (double) framesPerSecond)
                            || videoCapabilities.areSizeAndRateSupported(
                            height, width, (double) framesPerSecond)) {
                        return true;
                    }
                }
            }
        } catch (IllegalArgumentException | NullPointerException ignored) {
            // A malformed vendor codec descriptor must not crash capability discovery.
        } catch (RuntimeException ignored) {
            // Vendor codec implementations have historically thrown runtime exceptions.
        }
        return false;
    }
}
