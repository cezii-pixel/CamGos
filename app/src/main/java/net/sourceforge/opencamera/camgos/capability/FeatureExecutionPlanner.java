// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.capability;

/**
 * Chooses an honest execution path for optional CamGo's imaging features.
 *
 * A request is never silently downgraded from native capture to interpolation
 * or from optical zoom to generated detail. Callers must display the returned
 * mode and reason to the user.
 */
public final class FeatureExecutionPlanner {
    private FeatureExecutionPlanner() {
    }

    public enum Feature {
        QHD_120_VIDEO,
        FEATURE_POINT_STABILIZATION,
        TELEPHOTO_ZOOM,
        UPSCALE_PHOTO_12K,
        FRAME_INTERPOLATION
    }

    public enum Mode {
        NATIVE,
        LIVE,
        DEFERRED,
        EMULATED,
        UNSUPPORTED
    }

    public static final class DeviceProfile {
        public final boolean nativeQhd120Camera;
        public final boolean nativeQhd120Encoder;
        public final boolean opticalTelephoto;
        public final boolean gpuCompute;
        public final boolean neuralAccelerator;
        public final boolean writableStorage;
        public final int memoryClassMb;
        public final float availableFrameBudgetMs;

        public DeviceProfile(
                boolean nativeQhd120Camera,
                boolean nativeQhd120Encoder,
                boolean opticalTelephoto,
                boolean gpuCompute,
                boolean neuralAccelerator,
                boolean writableStorage,
                int memoryClassMb,
                float availableFrameBudgetMs) {
            this.nativeQhd120Camera = nativeQhd120Camera;
            this.nativeQhd120Encoder = nativeQhd120Encoder;
            this.opticalTelephoto = opticalTelephoto;
            this.gpuCompute = gpuCompute;
            this.neuralAccelerator = neuralAccelerator;
            this.writableStorage = writableStorage;
            this.memoryClassMb = Math.max(0, memoryClassMb);
            this.availableFrameBudgetMs = Math.max(0.0f, availableFrameBudgetMs);
        }
    }

    public static final class Decision {
        public final Feature feature;
        public final Mode mode;
        public final String reason;

        private Decision(Feature feature, Mode mode, String reason) {
            this.feature = feature;
            this.mode = mode;
            this.reason = reason;
        }

        public boolean isAvailable() {
            return mode != Mode.UNSUPPORTED;
        }

        public boolean isNative() {
            return mode == Mode.NATIVE;
        }

        @Override
        public String toString() {
            return feature + ": " + mode + " (" + reason + ")";
        }
    }

    public static Decision decide(Feature feature, DeviceProfile device) {
        if (feature == null || device == null) {
            throw new IllegalArgumentException("feature and device must not be null");
        }

        switch (feature) {
            case QHD_120_VIDEO:
                if (device.nativeQhd120Camera && device.nativeQhd120Encoder) {
                    return new Decision(feature, Mode.NATIVE,
                            "Camera stream and video encoder both support QHD at 120 FPS.");
                }
                if (!device.nativeQhd120Camera && !device.nativeQhd120Encoder) {
                    return new Decision(feature, Mode.UNSUPPORTED,
                            "The camera stream and encoder do not support native QHD/120 FPS.");
                }
                if (!device.nativeQhd120Camera) {
                    return new Decision(feature, Mode.UNSUPPORTED,
                            "The camera cannot supply a QHD/120 FPS stream.");
                }
                return new Decision(feature, Mode.UNSUPPORTED,
                        "The video encoder cannot encode QHD/120 FPS.");
            case FEATURE_POINT_STABILIZATION:
                if (device.gpuCompute
                        && device.memoryClassMb >= 1024
                        && device.availableFrameBudgetMs >= 20.0f) {
                    return new Decision(feature, Mode.LIVE,
                            "The device has a usable GPU and memory budget for live tracking.");
                }
                if (device.writableStorage && device.memoryClassMb >= 192) {
                    return new Decision(feature, Mode.DEFERRED,
                            "Capture first, then track and stabilize the saved video.");
                }
                return new Decision(feature, Mode.UNSUPPORTED,
                        "The current memory and processing budget is too limited.");
            case TELEPHOTO_ZOOM:
                if (device.opticalTelephoto) {
                    return new Decision(feature, Mode.NATIVE,
                            "A physical telephoto camera is available.");
                }
                if ((device.neuralAccelerator || device.gpuCompute)
                        && device.memoryClassMb >= 1536
                        && device.availableFrameBudgetMs >= 25.0f) {
                    return new Decision(feature, Mode.LIVE,
                            "AI-assisted digital zoom can run within the current compute budget.");
                }
                if (device.writableStorage && device.memoryClassMb >= 512) {
                    return new Decision(feature, Mode.DEFERRED,
                            "Capture a short frame sequence and enhance it after capture.");
                }
                return new Decision(feature, Mode.UNSUPPORTED,
                        "No telephoto camera or safe processing path is available.");
            case UPSCALE_PHOTO_12K:
                if ((device.neuralAccelerator || device.gpuCompute)
                        && device.memoryClassMb >= 2048
                        && device.availableFrameBudgetMs >= 25.0f) {
                    return new Decision(feature, Mode.LIVE,
                            "A tiled upscaling pipeline can run within the current device budget.");
                }
                if (device.writableStorage && device.memoryClassMb >= 512) {
                    return new Decision(feature, Mode.DEFERRED,
                            "Upscale the saved image in bounded tiles after capture.");
                }
                return new Decision(feature, Mode.UNSUPPORTED,
                        "There is not enough memory or storage for tiled upscaling.");
            case FRAME_INTERPOLATION:
                if (device.writableStorage && device.memoryClassMb >= 512) {
                    return new Decision(feature, Mode.EMULATED,
                            "Frames can be synthesized after capture; this is not native high-FPS recording.");
                }
                return new Decision(feature, Mode.UNSUPPORTED,
                        "There is not enough memory or storage for frame interpolation.");
            default:
                throw new IllegalStateException("Unhandled feature: " + feature);
        }
    }
}
