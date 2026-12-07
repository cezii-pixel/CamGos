// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.ui;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import net.sourceforge.opencamera.R;
import net.sourceforge.opencamera.camgos.capability.CameraCapabilityRegistry;

import java.util.List;

/**
 * A transparent, on-device capability report. It distinguishes advertised
 * capabilities from session-tested behavior and does not claim AI/GPU support
 * merely because a device exposes an accelerator API.
 */
public final class CameraCapabilityReportActivity extends Activity {
    private static final int TEXT_PRIMARY = Color.rgb(242, 243, 244);
    private static final int TEXT_SECONDARY = Color.rgb(166, 171, 178);
    private static final int DIVIDER = Color.rgb(69, 74, 82);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window window = getWindow();
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.rgb(16, 17, 19));
        window.setNavigationBarColor(Color.rgb(16, 17, 19));
        window.getDecorView().setSystemUiVisibility(0);
        setContentView(createReport());
    }

    private View createReport() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(color(R.color.camgos_canvas));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(28), dp(24), dp(32));
        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.MATCH_PARENT));

        CameraCapabilityRegistry.Report report =
                CameraCapabilityRegistry.inspect(this);

        TextView brand = text("CamGo’s", 13, TEXT_SECONDARY);
        brand.setLetterSpacing(0.04f);
        root.addView(brand);

        TextView title = text("Device capabilities", 26, TEXT_PRIMARY);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        addTop(root, title, 8);

        TextView intro = text(
                "A live read of advertised camera, encoder and runtime capabilities. "
                        + "A listed mode is not a guarantee that recording will succeed.",
                14, TEXT_SECONDARY);
        intro.setLineSpacing(dp(3), 1.0f);
        addTop(root, intro, 7);

        addDivider(root, 24);
        addSection(root, "Device");
        addValue(root, "Model", report.device.model);
        addValue(root, "Android", "API " + report.device.sdkInt);
        addValue(root, "Legacy Camera1 cameras",
                report.device.legacyCameraCount >= 0
                        ? report.device.legacyCameraCount + " found; open/configuration not tested"
                        : "Enumeration unavailable");
        addValue(root, "Primary ABI", report.device.primaryAbi);
        addValue(root, "App memory class", report.device.memoryClassMb + " MB");
        addValue(root, "Available RAM", report.device.availableRamMb + " MB");
        addValue(root, "Total RAM", report.device.totalRamMb + " MB");
        addValue(root, "Low-RAM device", yesNo(report.device.lowRamDevice));
        addValue(root, "Gyroscope", yesNo(report.device.gyroscopePresent));
        addValue(root, "Neural API advertised",
                report.device.neuralApiAdvertised
                        ? "Yes, model/delegate not validated" : "Not advertised");
        addValue(root, "Thermal status", report.device.thermalLabel);
        addValue(root, "GPU compute inference", "Not validated by CamGo’s");

        addDivider(root, 22);
        addSection(root, "Camera inventory");
        if (report.cameras.isEmpty()) {
            addValue(root, "Camera2", report.cameraError == null
                    ? "No camera descriptors" : report.cameraError);
        } else {
            addValue(root, "Camera count", String.valueOf(report.cameras.size()));
            for (int i = 0; i < report.cameras.size(); i++) {
                CameraCapabilityRegistry.CameraSnapshot camera = report.cameras.get(i);
                addDivider(root, 14);
                addSection(root, camera.facing + " camera · ID " + camera.id);
                addValue(root, "Camera2 level", camera.hardwareLevel);
                addValue(root, "Sensor orientation", camera.sensorOrientation + "°");
                addValue(root, "Flash", yesNo(camera.flashAvailable));
                addValue(root, "Autofocus", yesNo(camera.autofocusAvailable));
                addValue(root, "RAW capability", yesNo(camera.rawCaptureAvailable));
                addValue(root, "Optical stabilization", yesNo(
                        camera.opticalStabilizationAvailable));
                addValue(root, "Electronic stabilization", yesNo(
                        camera.electronicStabilizationAvailable));
                addValue(root, "Maximum digital zoom",
                        String.format(java.util.Locale.US, "%.1f×", camera.maxDigitalZoom));
                addValue(root, "Focal lengths", camera.focalLengths);
                addValue(root, "Video output sizes", joinVideoSizes(camera.videoSizes));
                addValue(root, "Standard AE FPS ranges", joinStandardFpsRanges(camera.standardFpsRanges));
                addValue(root, "High-speed profiles", joinHighSpeedProfiles(camera.highSpeedProfiles));
                addValue(root, "QHD/120 camera preflight",
                        camera.qhd120CameraPreflight
                                ? "Candidate found; session not tested" : "Not advertised");
            }
        }

        addDivider(root, 22);
        addSection(root, "Video encoders");
        addValue(root, "Advertised video encoders",
                joinVideoEncoders(report.videoEncoders));

        addDivider(root, 22);
        addSection(root, "QHD / 120 FPS");
        addValue(root, "H.264 encoder preflight",
                yesNo(report.qhd120EncoderPreflight));
        addValue(root, "Camera + encoder preflight",
                report.hasQhd120CombinedCandidate()
                        ? "Candidate found. A real constrained high-speed session is still required."
                        : "No matching camera/encoder candidate found.");
        addValue(root, "Validation",
                "Not device-verified. CamGo’s must test capture-session creation and sustained recording before enabling Native.");

        addDivider(root, 22);
        addSection(root, "CamGo feature status");
        addValue(root, "Feature-point stabilization",
                "Deferred: post-recording workflow exists. Live Camera1/Camera2 integration is not connected.");
        addValue(root, "AI telephoto",
                "Not integrated. Digital zoom must not be presented as AI enhancement.");
        addValue(root, "12K photo output",
                "Not integrated. Any future 12K file must be labeled as upscaled, not optical detail.");
        addValue(root, "GPU / NNAPI processing",
                "No model or delegate has passed a CamGo inference benchmark.");
        addValue(root, "Offline video",
                "Build-tested. Real-file codec, audio-sync and physical-device validation remain open.");

        addDivider(root, 22);
        TextView caveat = text(
                "This report reads advertised capabilities only. Camera firmware, codec behavior, "
                        + "thermal load and actual capture-session configuration can still prevent a mode from working.",
                12, TEXT_SECONDARY);
        caveat.setLineSpacing(dp(3), 1.0f);
        root.addView(caveat);

        Button refresh = new Button(this);
        refresh.setText("Refresh report");
        refresh.setTextColor(TEXT_PRIMARY);
        refresh.setBackgroundColor(Color.rgb(52, 56, 62));
        refresh.setAllCaps(false);
        LinearLayout.LayoutParams refreshParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        refreshParams.topMargin = dp(22);
        root.addView(refresh, refreshParams);
        refresh.setOnClickListener(view -> setContentView(createReport()));

        return scroll;
    }

    private void addSection(LinearLayout root, String value) {
        TextView heading = text(value, 16, TEXT_PRIMARY);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        root.addView(heading, params(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void addValue(LinearLayout root, String label, String value) {
        TextView name = text(label, 11, TEXT_SECONDARY);
        name.setLetterSpacing(0.02f);
        LinearLayout.LayoutParams nameParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        nameParams.topMargin = dp(13);
        root.addView(name, nameParams);

        TextView detail = text(value == null || value.trim().isEmpty()
                ? "Not reported" : value, 14, TEXT_PRIMARY);
        detail.setLineSpacing(dp(2), 1.0f);
        LinearLayout.LayoutParams valueParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        valueParams.topMargin = dp(3);
        root.addView(detail, valueParams);
    }

    private void addDivider(LinearLayout root, int topMarginDp) {
        View divider = new View(this);
        divider.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams dividerParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        dividerParams.topMargin = dp(topMarginDp);
        dividerParams.bottomMargin = dp(18);
        root.addView(divider, dividerParams);
    }

    private void addTop(LinearLayout root, View view, int marginDp) {
        LinearLayout.LayoutParams p = params(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(marginDp);
        root.addView(view, p);
    }

    private TextView text(String value, int sp, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }

    private String joinVideoSizes(List<CameraCapabilityRegistry.VideoSize> sizes) {
        if (sizes == null || sizes.isEmpty()) {
            return "Not reported";
        }
        StringBuilder result = new StringBuilder();
        int count = Math.min(8, sizes.size());
        for (int i = 0; i < count; i++) {
            if (i > 0) result.append(", ");
            CameraCapabilityRegistry.VideoSize size = sizes.get(i);
            result.append(size);
            if (size.getEstimatedMaximumFps() > 0) {
                result.append(" (stream estimate ≤ ")
                        .append(size.getEstimatedMaximumFps()).append(" FPS)");
            }
        }
        if (sizes.size() > count) {
            result.append(", +").append(sizes.size() - count);
        }
        return result.toString();
    }



    private String joinStandardFpsRanges(
            List<CameraCapabilityRegistry.VideoFpsRange> ranges) {
        if (ranges == null || ranges.isEmpty()) {
            return "No standard AE FPS ranges reported";
        }
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < ranges.size(); i++) {
            if (i > 0) result.append(", ");
            result.append(ranges.get(i));
        }
        return result.toString();
    }

    private String joinVideoEncoders(
            List<CameraCapabilityRegistry.EncoderSnapshot> encoders) {
        if (encoders == null || encoders.isEmpty()) {
            return "No readable video encoder descriptors";
        }
        StringBuilder result = new StringBuilder();
        int count = Math.min(10, encoders.size());
        for (int i = 0; i < count; i++) {
            if (i > 0) result.append("\\n");
            result.append(encoders.get(i));
        }
        if (encoders.size() > count) {
            result.append("\\n+").append(encoders.size() - count).append(" more encoders");
        }
        return result.toString();
    }

    private String joinHighSpeedProfiles(
            List<CameraCapabilityRegistry.HighSpeedProfile> profiles) {
        if (profiles == null || profiles.isEmpty()) {
            return "No constrained high-speed profiles reported";
        }
        StringBuilder result = new StringBuilder();
        int count = Math.min(6, profiles.size());
        for (int i = 0; i < count; i++) {
            if (i > 0) result.append("\\n");
            result.append(profiles.get(i));
        }
        if (profiles.size() > count) {
            result.append("\\n+").append(profiles.size() - count).append(" more profiles");
        }
        return result.toString();
    }

    private String yesNo(boolean value) {
        return value ? "Yes" : "No";
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int color(int resource) {
        return getResources().getColor(resource);
    }

    private LinearLayout.LayoutParams params(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }
}
