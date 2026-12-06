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
                if (device.writableStorage && device.memoryClassMb >= 192) {
                    return new Decision(feature, Mode.DEFERRED,
                            "The implemented feature-point path stabilizes a saved video after capture; live camera integration is not connected.");
                }
                return new Decision(feature, Mode.UNSUPPORTED,
                        "The current memory or storage budget is below the offline stabilization minimum.");
            case TELEPHOTO_ZOOM:
                if (device.opticalTelephoto) {
                    return new Decision(feature, Mode.NATIVE,
                            "A physical telephoto camera is available.");
                }
                return new Decision(feature, Mode.UNSUPPORTED,
                        "The AI telephoto model, burst alignment, and fusion runtime are not integrated. GPU or NPU presence alone is not enough.");
            case UPSCALE_PHOTO_12K:
                return new Decision(feature, Mode.UNSUPPORTED,
                        "The tiled 12K super-resolution runtime is not integrated. A large output file must not be presented as recovered optical detail.");
            case FRAME_INTERPOLATION:
                return new Decision(feature, Mode.UNSUPPORTED,
                        "A frame-interpolation engine is not integrated. Native high-FPS recording and synthesized frames must remain separate features.");
            default:
                throw new IllegalStateException("Unhandled feature: " + feature);
        }
    }
}
