// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.capability;

import android.app.ActivityManager;
import android.content.Context;
import android.hardware.Camera;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.PowerManager;
import android.util.Range;
import android.util.Size;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads the device's advertised camera, encoder and runtime capabilities.
 *
 * This is a discovery snapshot, not proof that a camera session can be
 * configured or that a mode will sustain its frame rate under thermal load.
 * Every QHD/120 result is deliberately called a preflight candidate.
 */
public final class CameraCapabilityRegistry {
    private static final int QHD_WIDTH = 2560;
    private static final int QHD_HEIGHT = 1440;
    private static final int QHD_120_FPS = 120;
    private static final String VIDEO_AVC = "video/avc";
    private static final Map<String, Integer> ENCODER_FPS_CACHE = new ConcurrentHashMap<>();

    private CameraCapabilityRegistry() {
    }

    public static final class DeviceSnapshot {
        public final String model;
        public final String primaryAbi;
        public final int sdkInt;
        /** Camera1 camera count, or -1 when legacy enumeration is unavailable. */
        public final int legacyCameraCount;
        public final int memoryClassMb;
        public final long totalRamMb;
        public final long availableRamMb;
        public final boolean lowRamDevice;
        public final boolean gyroscopePresent;
        public final boolean neuralApiAdvertised;
        public final int thermalStatus;
        public final String thermalLabel;

        private DeviceSnapshot(String model, String primaryAbi, int sdkInt,
                                int legacyCameraCount, int memoryClassMb,
                                long totalRamMb, long availableRamMb,
                                boolean lowRamDevice, boolean gyroscopePresent,
                                boolean neuralApiAdvertised, int thermalStatus,
                                String thermalLabel) {
            this.model = model;
            this.primaryAbi = primaryAbi;
            this.sdkInt = sdkInt;
            this.legacyCameraCount = legacyCameraCount;
            this.memoryClassMb = memoryClassMb;
            this.totalRamMb = totalRamMb;
            this.availableRamMb = availableRamMb;
            this.lowRamDevice = lowRamDevice;
            this.gyroscopePresent = gyroscopePresent;
            this.neuralApiAdvertised = neuralApiAdvertised;
            this.thermalStatus = thermalStatus;
            this.thermalLabel = thermalLabel;
        }
    }

    public static final class VideoSize {
        public final int width;
        public final int height;
        /** Minimum duration of one output frame, in nanoseconds; zero means unknown. */
        public final long minimumFrameDurationNs;

        private VideoSize(int width, int height) {
            this(width, height, 0L);
        }

        private VideoSize(int width, int height, long minimumFrameDurationNs) {
            this.width = width;
            this.height = height;
            this.minimumFrameDurationNs = Math.max(0L, minimumFrameDurationNs);
        }

        public int getEstimatedMaximumFps() {
            return minimumFrameDurationNs > 0L
                    ? (int) Math.min(Integer.MAX_VALUE,
                    1_000_000_000L / minimumFrameDurationNs) : 0;
        }

        @Override
        public String toString() {
            return width + " × " + height;
        }
    }

    public static final class VideoFpsRange {
        public final int minFps;
        public final int maxFps;

        private VideoFpsRange(int minFps, int maxFps) {
            this.minFps = minFps;
            this.maxFps = maxFps;
        }

        @Override
        public String toString() {
            return minFps + "–" + maxFps + " FPS";
        }
    }

    public static final class HighSpeedProfile {
        public final int minFps;
        public final int maxFps;
        public final List<VideoSize> sizes;

        private HighSpeedProfile(int minFps, int maxFps, List<VideoSize> sizes) {
            this.minFps = minFps;
            this.maxFps = maxFps;
            this.sizes = Collections.unmodifiableList(new ArrayList<>(sizes));
        }

        @Override
        public String toString() {
            return minFps + "–" + maxFps + " FPS: " + joinSizes(sizes, 5);
        }
    }

    public static final class CameraSnapshot {
        public final String id;
        public final String facing;
        public final String hardwareLevel;
        public final int sensorOrientation;
        public final boolean flashAvailable;
        public final boolean autofocusAvailable;
        public final boolean rawCaptureAvailable;
        public final boolean opticalStabilizationAvailable;
        public final boolean electronicStabilizationAvailable;
        public final float maxDigitalZoom;
        public final String focalLengths;
        public final List<VideoSize> videoSizes;
        public final List<VideoFpsRange> standardFpsRanges;
        public final List<HighSpeedProfile> highSpeedProfiles;
        public final boolean qhd120CameraPreflight;
        public final boolean qhd120CombinedPreflight;

        private CameraSnapshot(String id, String facing, String hardwareLevel,
                               int sensorOrientation, boolean flashAvailable,
                               boolean autofocusAvailable, boolean rawCaptureAvailable,
                               boolean opticalStabilizationAvailable,
                               boolean electronicStabilizationAvailable,
                               float maxDigitalZoom, String focalLengths,
                               List<VideoSize> videoSizes,
                               List<VideoFpsRange> standardFpsRanges,
                               List<HighSpeedProfile> highSpeedProfiles,
                               boolean qhd120CameraPreflight,
                               boolean qhd120CombinedPreflight) {
            this.id = id;
            this.facing = facing;
            this.hardwareLevel = hardwareLevel;
            this.sensorOrientation = sensorOrientation;
            this.flashAvailable = flashAvailable;
            this.autofocusAvailable = autofocusAvailable;
            this.rawCaptureAvailable = rawCaptureAvailable;
            this.opticalStabilizationAvailable = opticalStabilizationAvailable;
            this.electronicStabilizationAvailable = electronicStabilizationAvailable;
            this.maxDigitalZoom = maxDigitalZoom;
            this.focalLengths = focalLengths;
            this.videoSizes = Collections.unmodifiableList(new ArrayList<>(videoSizes));
            this.standardFpsRanges = Collections.unmodifiableList(
                    new ArrayList<>(standardFpsRanges));
            this.highSpeedProfiles = Collections.unmodifiableList(
                    new ArrayList<>(highSpeedProfiles));
            this.qhd120CameraPreflight = qhd120CameraPreflight;
            this.qhd120CombinedPreflight = qhd120CombinedPreflight;
        }
    }

    public static final class EncoderSnapshot {
        public final String codecName;
        public final String mimeType;
        public final String supportedWidths;
        public final String supportedHeights;
        public final String supportedFrameRates;
        public final int profileLevelCount;
        public final boolean supportsFlexibleYuv420;

        private EncoderSnapshot(String codecName, String mimeType,
                                String supportedWidths, String supportedHeights,
                                String supportedFrameRates, int profileLevelCount,
                                boolean supportsFlexibleYuv420) {
            this.codecName = codecName;
            this.mimeType = mimeType;
            this.supportedWidths = supportedWidths;
            this.supportedHeights = supportedHeights;
            this.supportedFrameRates = supportedFrameRates;
            this.profileLevelCount = profileLevelCount;
            this.supportsFlexibleYuv420 = supportsFlexibleYuv420;
        }

        @Override
        public String toString() {
            return mimeType + " · " + codecName
                    + " · " + supportedWidths + " × " + supportedHeights
                    + " · " + supportedFrameRates + " FPS"
                    + " · " + profileLevelCount + " profiles"
                    + " · flexible YUV " + (supportsFlexibleYuv420 ? "yes" : "no");
        }
    }

    public static final class Report {
        public final DeviceSnapshot device;
        public final List<CameraSnapshot> cameras;
        public final List<EncoderSnapshot> videoEncoders;
        public final boolean qhd120EncoderPreflight;
        public final String cameraError;

        private Report(DeviceSnapshot device, List<CameraSnapshot> cameras,
                       List<EncoderSnapshot> videoEncoders,
                       boolean qhd120EncoderPreflight, String cameraError) {
            this.device = device;
            this.cameras = Collections.unmodifiableList(new ArrayList<>(cameras));
            this.videoEncoders = Collections.unmodifiableList(new ArrayList<>(videoEncoders));
            this.qhd120EncoderPreflight = qhd120EncoderPreflight;
            this.cameraError = cameraError;
        }

        public boolean hasQhd120CameraCandidate() {
            for (CameraSnapshot camera : cameras) {
                if (camera.qhd120CameraPreflight) {
                    return true;
                }
            }
            return false;
        }

        public boolean hasQhd120CombinedCandidate() {
            for (CameraSnapshot camera : cameras) {
                if (camera.qhd120CombinedPreflight) {
                    return true;
                }
            }
            return false;
        }
    }

    public static Report inspect(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("Context must not be null.");
        }
        Context appContext = context.getApplicationContext();
        if (appContext != null) {
            context = appContext;
        }

        DeviceSnapshot device = inspectDevice(context);
        boolean encoderSupportsQhd120 = hasEncoderSupport(
                VIDEO_AVC, QHD_WIDTH, QHD_HEIGHT, QHD_120_FPS);
        List<CameraSnapshot> cameras = new ArrayList<>();
        List<EncoderSnapshot> videoEncoders = readVideoEncoders();
        String cameraError = null;

        try {
            CameraManager manager = (CameraManager) context.getSystemService(
                    Context.CAMERA_SERVICE);
            if (manager == null) {
                cameraError = "Android camera service is unavailable.";
            } else {
                for (String cameraId : manager.getCameraIdList()) {
                    try {
                        CameraCharacteristics characteristics =
                                manager.getCameraCharacteristics(cameraId);
                        cameras.add(inspectCamera(cameraId, characteristics,
                                encoderSupportsQhd120));
                    } catch (RuntimeException e) {
                        // One vendor camera descriptor must not hide other cameras.
                    }
                }
                if (cameras.isEmpty()) {
                    cameraError = "No readable Camera2 camera descriptors were returned.";
                }
            }
        } catch (CameraAccessException | RuntimeException e) {
            cameraError = "Camera capability access failed: " + safeMessage(e);
        }

        return new Report(device, cameras, videoEncoders,
                encoderSupportsQhd120, cameraError);
    }

    private static DeviceSnapshot inspectDevice(Context context) {
        ActivityManager activityManager = (ActivityManager)
                context.getSystemService(Context.ACTIVITY_SERVICE);
        int memoryClassMb = activityManager != null
                ? activityManager.getMemoryClass() : 0;
        int legacyCameraCount = -1;
        try {
            legacyCameraCount = Camera.getNumberOfCameras();
        } catch (RuntimeException ignored) {
            // Camera1 enumeration may be blocked by permission or vendor firmware.
        }
        boolean lowRam = activityManager != null && activityManager.isLowRamDevice();
        ActivityManager.MemoryInfo memoryInfo = new ActivityManager.MemoryInfo();
        if (activityManager != null) {
            activityManager.getMemoryInfo(memoryInfo);
        }

        long totalRamMb = memoryInfo.totalMem > 0L
                ? memoryInfo.totalMem / (1024L * 1024L) : 0L;
        long availableRamMb = memoryInfo.availMem > 0L
                ? memoryInfo.availMem / (1024L * 1024L) : 0L;

        SensorManager sensorManager = (SensorManager)
                context.getSystemService(Context.SENSOR_SERVICE);
        boolean gyroscope = sensorManager != null
                && sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null;

        boolean neuralApiAdvertised = Build.VERSION.SDK_INT >= 27
                && context.getPackageManager().hasSystemFeature(
                        "android.software.neural_networks");

        int thermalStatus = AdaptiveProcessingBudget.THERMAL_UNKNOWN;
        if (Build.VERSION.SDK_INT >= 29) {
            PowerManager powerManager = (PowerManager)
                    context.getSystemService(Context.POWER_SERVICE);
            if (powerManager != null) {
                try {
                    thermalStatus = powerManager.getCurrentThermalStatus();
                } catch (RuntimeException ignored) {
                    thermalStatus = AdaptiveProcessingBudget.THERMAL_UNKNOWN;
                }
            }
        }

        String[] abis = Build.SUPPORTED_ABIS;
        String abi = abis != null && abis.length > 0 ? abis[0] : "unknown";
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "unknown" : Build.MODEL.trim();
        String deviceName = (manufacturer + " " + model).trim();
        if (deviceName.isEmpty()) {
            deviceName = "unknown";
        }

        return new DeviceSnapshot(deviceName, abi, Build.VERSION.SDK_INT,
                legacyCameraCount, memoryClassMb, totalRamMb, availableRamMb,
                lowRam, gyroscope,
                neuralApiAdvertised, thermalStatus, thermalLabel(thermalStatus));
    }

    private static CameraSnapshot inspectCamera(String cameraId,
                                                CameraCharacteristics characteristics,
                                                boolean encoderSupportsQhd120) {
        Integer lensFacingValue = characteristics.get(CameraCharacteristics.LENS_FACING);
        String facing = lensFacingName(lensFacingValue);
        Integer hardwareValue = characteristics.get(
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
        String hardwareLevel = hardwareLevelName(hardwareValue);
        Integer orientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
        Boolean flash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
        Float minimumFocus = characteristics.get(
                CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        Float maxZoom = characteristics.get(
                CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
        float[] focalLengthsValue = characteristics.get(
                CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        int[] capabilities = characteristics.get(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        int[] oisModes = characteristics.get(
                CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
        int[] eisModes = characteristics.get(
                CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);

        boolean raw = contains(capabilities,
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW);
        boolean hasOis = contains(oisModes,
                CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON);
        boolean hasEis = contains(eisModes,
                CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_ON);

        StreamConfigurationMap map = characteristics.get(
                CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        List<VideoSize> videoSizes = readVideoSizes(map);
        List<VideoFpsRange> standardFpsRanges = readStandardFpsRanges(characteristics);
        List<HighSpeedProfile> highSpeedProfiles = readHighSpeedProfiles(map,
                contains(capabilities,
                        CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO));
        boolean cameraSupportsQhd120 = hasQhd120Profile(highSpeedProfiles);
        boolean hasEncoderAndCameraCandidate = cameraSupportsQhd120
                && encoderSupportsQhd120;

        return new CameraSnapshot(
                cameraId,
                facing,
                hardwareLevel,
                orientation == null ? -1 : orientation,
                Boolean.TRUE.equals(flash),
                minimumFocus != null && minimumFocus > 0.0f,
                raw,
                hasOis,
                hasEis,
                maxZoom == null ? 1.0f : maxZoom,
                formatFocalLengths(focalLengthsValue),
                videoSizes,
                standardFpsRanges,
                highSpeedProfiles,
                cameraSupportsQhd120,
                hasEncoderAndCameraCandidate);
    }

    private static List<VideoFpsRange> readStandardFpsRanges(
            CameraCharacteristics characteristics) {
        List<VideoFpsRange> result = new ArrayList<>();
        try {
            Range<Integer>[] ranges = characteristics.get(
                    CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            if (ranges != null) {
                for (Range<Integer> range : ranges) {
                    if (range != null && range.getLower() > 0
                            && range.getUpper() >= range.getLower()) {
                        result.add(new VideoFpsRange(
                                range.getLower(), range.getUpper()));
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Keep the standard FPS inventory empty when firmware metadata is malformed.
        }
        Collections.sort(result, new Comparator<VideoFpsRange>() {
            @Override
            public int compare(VideoFpsRange first, VideoFpsRange second) {
                int maxOrder = Integer.compare(first.maxFps, second.maxFps);
                return maxOrder != 0 ? maxOrder
                        : Integer.compare(first.minFps, second.minFps);
            }
        });
        return result;
    }

    private static List<VideoSize> readVideoSizes(StreamConfigurationMap map) {
        List<VideoSize> result = new ArrayList<>();
        if (map == null) {
            return result;
        }
        try {
            Size[] sizes = map.getOutputSizes(MediaRecorder.class);
            if (sizes != null) {
                for (Size size : sizes) {
                    if (size != null) {
                        long minDurationNs = 0L;
                        try {
                            minDurationNs = map.getOutputMinFrameDuration(
                                    MediaRecorder.class, size);
                        } catch (RuntimeException ignored) {
                            // Some vendor maps omit duration metadata for advertised sizes.
                        }
                        result.add(new VideoSize(
                                size.getWidth(), size.getHeight(), minDurationNs));
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Continue with an empty advertised-size list for this camera.
        }
        Collections.sort(result, new Comparator<VideoSize>() {
            @Override
            public int compare(VideoSize first, VideoSize second) {
                long areaA = (long) first.width * first.height;
                long areaB = (long) second.width * second.height;
                return Long.compare(areaB, areaA);
            }
        });
        return result;
    }

    private static List<HighSpeedProfile> readHighSpeedProfiles(
            StreamConfigurationMap map, boolean constrainedHighSpeedAvailable) {
        List<HighSpeedProfile> result = new ArrayList<>();
        if (map == null || !constrainedHighSpeedAvailable) {
            return result;
        }
        try {
            Range<Integer>[] ranges = map.getHighSpeedVideoFpsRanges();
            if (ranges == null) {
                return result;
            }
            for (Range<Integer> range : ranges) {
                if (range == null) {
                    continue;
                }
                List<VideoSize> sizesForRange = new ArrayList<>();
                Size[] sizes = map.getHighSpeedVideoSizesFor(range);
                if (sizes != null) {
                    for (Size size : sizes) {
                        if (size != null) {
                            sizesForRange.add(new VideoSize(
                                    size.getWidth(), size.getHeight()));
                        }
                    }
                }
                if (!sizesForRange.isEmpty()) {
                    result.add(new HighSpeedProfile(
                            range.getLower(), range.getUpper(), sizesForRange));
                }
            }
        } catch (RuntimeException ignored) {
            // A malformed vendor high-speed descriptor is not a fatal camera error.
        }
        return result;
    }

    private static boolean hasQhd120Profile(List<HighSpeedProfile> profiles) {
        for (HighSpeedProfile profile : profiles) {
            if (profile.minFps <= QHD_120_FPS && profile.maxFps >= QHD_120_FPS) {
                for (VideoSize size : profile.sizes) {
                    if ((size.width == QHD_WIDTH && size.height == QHD_HEIGHT)
                            || (size.width == QHD_HEIGHT && size.height == QHD_WIDTH)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasEncoderSupport(String mimeType, int width, int height, int fps) {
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
                    MediaCodecInfo.VideoCapabilities capabilities =
                            codecInfo.getCapabilitiesForType(supportedType).getVideoCapabilities();
                    if (capabilities != null
                            && (capabilities.areSizeAndRateSupported(width, height, (double) fps)
                            || capabilities.areSizeAndRateSupported(
                            height, width, (double) fps))) {
                        return true;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Vendor codec metadata can be incomplete or inconsistent.
        }
        return false;
    }

    /**
     * Returns the highest integer frame rate reported for an exact encoder
     * size query. This is a capability preflight, not proof of sustained output.
     */
    public static int getMaxSupportedEncoderFrameRate(String mimeType,
                                                       int width,
                                                       int height,
                                                       int ceilingFps) {
        if (mimeType == null || mimeType.trim().isEmpty()
                || width <= 0 || height <= 0 || ceilingFps <= 0) {
            return 0;
        }
        String key = mimeType.toLowerCase(Locale.US) + ":"
                + width + "x" + height + ":" + ceilingFps;
        Integer cached = ENCODER_FPS_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        int best = 0;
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
                    try {
                        MediaCodecInfo.VideoCapabilities videoCapabilities =
                                codecInfo.getCapabilitiesForType(supportedType).getVideoCapabilities();
                        if (videoCapabilities == null) {
                            continue;
                        }
                        best = Math.max(best, maxRateForExactSize(
                                videoCapabilities, width, height, ceilingFps));
                        best = Math.max(best, maxRateForExactSize(
                                videoCapabilities, height, width, ceilingFps));
                    } catch (RuntimeException ignored) {
                        // Skip a malformed codec descriptor, not the entire inventory.
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Leave zero when the platform cannot enumerate encoders safely.
        }
        ENCODER_FPS_CACHE.put(key, best);
        return best;
    }

    private static int maxRateForExactSize(MediaCodecInfo.VideoCapabilities capabilities,
                                           int width, int height, int ceilingFps) {
        try {
            Range<Double> supportedRates = capabilities.getSupportedFrameRatesFor(width, height);
            if (supportedRates == null) {
                return 0;
            }
            int candidate = Math.min(ceilingFps, (int) Math.floor(supportedRates.getUpper()));
            int minimum = Math.max(1, (int) Math.ceil(supportedRates.getLower()));
            for (int fps = candidate; fps >= minimum; fps--) {
                if (capabilities.areSizeAndRateSupported(width, height, (double) fps)) {
                    return fps;
                }
            }
        } catch (RuntimeException ignored) {
            // This codec may support the opposite width/height orientation instead.
        }
        return 0;
    }

    /**
     * Enumerates video encoder declarations. Published ranges are not proof
     * that a real-time stream can sustain a requested resolution and frame rate.
     */
    private static List<EncoderSnapshot> readVideoEncoders() {
        List<EncoderSnapshot> result = new ArrayList<>();
        try {
            MediaCodecList codecList = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo codecInfo : codecList.getCodecInfos()) {
                if (!codecInfo.isEncoder()) {
                    continue;
                }
                for (String mimeType : codecInfo.getSupportedTypes()) {
                    if (mimeType == null
                            || !mimeType.toLowerCase(Locale.US).startsWith("video/")) {
                        continue;
                    }
                    try {
                        MediaCodecInfo.CodecCapabilities codecCapabilities =
                                codecInfo.getCapabilitiesForType(mimeType);
                        MediaCodecInfo.VideoCapabilities videoCapabilities =
                                codecCapabilities.getVideoCapabilities();
                        if (videoCapabilities == null) {
                            continue;
                        }
                        Range<Integer> widths = videoCapabilities.getSupportedWidths();
                        Range<Integer> heights = videoCapabilities.getSupportedHeights();
                        Range<Integer> frameRates = videoCapabilities.getSupportedFrameRates();
                        MediaCodecInfo.CodecProfileLevel[] profiles =
                                codecCapabilities.profileLevels;
                        result.add(new EncoderSnapshot(
                                codecInfo.getName(),
                                mimeType,
                                formatIntegerRange(widths),
                                formatIntegerRange(heights),
                                formatIntegerRange(frameRates),
                                profiles == null ? 0 : profiles.length,
                                contains(codecCapabilities.colorFormats,
                                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)));
                    } catch (RuntimeException ignored) {
                        // A broken descriptor for one MIME type must not hide other encoders.
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // A vendor MediaCodecList failure leaves the inventory empty.
        }
        Collections.sort(result, new Comparator<EncoderSnapshot>() {
            @Override
            public int compare(EncoderSnapshot first, EncoderSnapshot second) {
                int mimeOrder = first.mimeType.compareTo(second.mimeType);
                return mimeOrder != 0 ? mimeOrder : first.codecName.compareTo(second.codecName);
            }
        });
        return result;
    }

    private static String formatIntegerRange(Range<Integer> range) {
        return range == null ? "Not reported"
                : range.getLower() + "–" + range.getUpper();
    }

    private static boolean contains(int[] values, int expected) {
        if (values == null) {
            return false;
        }
        for (int value : values) {
            if (value == expected) {
                return true;
            }
        }
        return false;
    }

    private static String lensFacingName(Integer facing) {
        if (facing == null) return "Unknown";
        if (facing == CameraCharacteristics.LENS_FACING_FRONT) return "Front";
        if (facing == CameraCharacteristics.LENS_FACING_BACK) return "Rear";
        if (facing == CameraCharacteristics.LENS_FACING_EXTERNAL) return "External";
        return "Unknown";
    }

    private static String hardwareLevelName(Integer level) {
        if (level == null) return "Unknown";
        switch (level) {
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY:
                return "Legacy";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED:
                return "Limited";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL:
                return "Full";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3:
                return "Level 3";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL:
                return "External";
            default:
                return "Unknown (" + level + ")";
        }
    }

    private static String formatFocalLengths(float[] focalLengths) {
        if (focalLengths == null || focalLengths.length == 0) {
            return "Not reported";
        }
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < focalLengths.length; i++) {
            if (i > 0) result.append(", ");
            result.append(String.format(Locale.US, "%.1f mm", focalLengths[i]));
        }
        return result.toString();
    }

    private static String thermalLabel(int status) {
        switch (status) {
            case AdaptiveProcessingBudget.THERMAL_NONE: return "Normal";
            case AdaptiveProcessingBudget.THERMAL_LIGHT: return "Light";
            case AdaptiveProcessingBudget.THERMAL_MODERATE: return "Moderate";
            case AdaptiveProcessingBudget.THERMAL_SEVERE: return "Severe";
            case AdaptiveProcessingBudget.THERMAL_CRITICAL: return "Critical";
            case AdaptiveProcessingBudget.THERMAL_EMERGENCY: return "Emergency";
            case AdaptiveProcessingBudget.THERMAL_SHUTDOWN: return "Shutdown";
            default: return "Unavailable";
        }
    }

    private static String joinSizes(List<VideoSize> sizes, int limit) {
        if (sizes == null || sizes.isEmpty()) {
            return "None reported";
        }
        StringBuilder result = new StringBuilder();
        int count = Math.min(limit, sizes.size());
        for (int i = 0; i < count; i++) {
            if (i > 0) result.append(", ");
            result.append(sizes.get(i));
        }
        if (sizes.size() > count) {
            result.append(", +").append(sizes.size() - count).append(" more");
        }
        return result.toString();
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.trim().isEmpty()
                ? exception.getClass().getSimpleName() : message;
    }
}
