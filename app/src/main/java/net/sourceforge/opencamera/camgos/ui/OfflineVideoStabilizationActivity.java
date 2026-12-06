// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera.camgos.ui;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.os.Build;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import net.sourceforge.opencamera.R;
import net.sourceforge.opencamera.camgos.capability.AdaptiveProcessingBudget;
import net.sourceforge.opencamera.camgos.imaging.OfflineVideoStabilizer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal post-recording workflow for creating a stabilized copy.
 * Uses the Storage Access Framework, so the user explicitly chooses both
 * the source and destination. The original video is never overwritten.
 */
public final class OfflineVideoStabilizationActivity extends Activity {
    private static final int REQUEST_SOURCE_VIDEO = 701;
    private static final int REQUEST_OUTPUT_VIDEO = 702;
    private static final String MIME_MP4 = "video/mp4";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean cancellation = new AtomicBoolean(false);
    private final AtomicInteger lastProgressPercent = new AtomicInteger(-1);

    private ExecutorService executor;
    private Uri sourceUri;
    private Uri outputUri;
    private String sourceName;

    private Button chooseSourceButton;
    private Button chooseOutputButton;
    private Button cancelButton;
    private ProgressBar progressBar;
    private TextView sourceValue;
    private TextView outputValue;
    private TextView statusText;
    private TextView progressText;

    private boolean processing;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        executor = Executors.newSingleThreadExecutor();

        Window window = getWindow();
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.rgb(16, 17, 19));
        window.setNavigationBarColor(Color.rgb(16, 17, 19));
        window.getDecorView().setSystemUiVisibility(0);

        setContentView(createContent());
        refreshControls();
    }

    private View createContent() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(color(R.color.camgos_canvas));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(28), dp(24), dp(28));
        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.MATCH_PARENT));

        TextView brand = text("CamGo’s", 13, color(R.color.camgos_text_secondary));
        brand.setLetterSpacing(0.04f);
        root.addView(brand);

        TextView title = text("Stabilize a video", 27, color(R.color.camgos_text_primary));
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams titleParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = dp(9);
        root.addView(title, titleParams);

        TextView subtitle = text(
                "Create a smoother copy after recording. Your original stays untouched.",
                14, color(R.color.camgos_text_secondary));
        subtitle.setLineSpacing(dp(3), 1.0f);
        LinearLayout.LayoutParams subtitleParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subtitleParams.topMargin = dp(7);
        root.addView(subtitle, subtitleParams);

        addDivider(root, dp(25));

        root.addView(sectionLabel("Source video"));
        sourceValue = text("No video selected", 14, color(R.color.camgos_text_secondary));
        LinearLayout.LayoutParams sourceValueParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sourceValueParams.topMargin = dp(7);
        root.addView(sourceValue, sourceValueParams);

        chooseSourceButton = makeButton("Choose video", false);
        LinearLayout.LayoutParams sourceButtonParams = params(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(46));
        sourceButtonParams.topMargin = dp(14);
        root.addView(chooseSourceButton, sourceButtonParams);
        chooseSourceButton.setOnClickListener(view -> chooseSourceVideo());

        addDivider(root, dp(25));

        root.addView(sectionLabel("Stabilized copy"));
        outputValue = text("Saved as a separate MP4 file", 14,
                color(R.color.camgos_text_secondary));
        LinearLayout.LayoutParams outputValueParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        outputValueParams.topMargin = dp(7);
        root.addView(outputValue, outputValueParams);

        chooseOutputButton = makeButton("Choose save location", true);
        LinearLayout.LayoutParams outputButtonParams = params(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(46));
        outputButtonParams.topMargin = dp(14);
        root.addView(chooseOutputButton, outputButtonParams);
        chooseOutputButton.setOnClickListener(view -> chooseOutputVideo());

        addDivider(root, dp(25));

        progressBar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        progressBar.setContentDescription("Stabilization progress");
        progressBar.setMax(100);
        progressBar.setProgress(0);
        LinearLayout.LayoutParams progressBarParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(3));
        root.addView(progressBar, progressBarParams);

        progressText = text("Ready", 12, color(R.color.camgos_text_secondary));
        LinearLayout.LayoutParams progressTextParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        progressTextParams.topMargin = dp(10);
        root.addView(progressText, progressTextParams);

        statusText = text(
                "Tracking and stabilization run after recording. Processing time depends on video length and device speed.",
                13, color(R.color.camgos_text_secondary));
        statusText.setLineSpacing(dp(3), 1.0f);
        LinearLayout.LayoutParams statusParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        statusParams.topMargin = dp(8);
        root.addView(statusText, statusParams);

        cancelButton = makeButton("Cancel processing", false);
        LinearLayout.LayoutParams cancelParams = params(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(44));
        cancelParams.topMargin = dp(16);
        root.addView(cancelButton, cancelParams);
        cancelButton.setOnClickListener(view -> cancelProcessing());

        TextView safetyNote = text(
                "The output is a new file. If the source codec or device does not expose compatible YUV frames, CamGo’s will stop and keep the original.",
                12, color(R.color.camgos_text_secondary));
        safetyNote.setLineSpacing(dp(3), 1.0f);
        LinearLayout.LayoutParams noteParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        noteParams.topMargin = dp(28);
        root.addView(safetyNote, noteParams);

        return scroll;
    }

    private void chooseSourceVideo() {
        if (processing) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_SOURCE_VIDEO);
    }

    private void chooseOutputVideo() {
        if (processing || sourceUri == null) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(MIME_MP4);
        String title = "CamGos-stabilized.mp4";
        if (sourceName != null && !sourceName.trim().isEmpty()) {
            int dot = sourceName.lastIndexOf('.');
            String base = dot > 0 ? sourceName.substring(0, dot) : sourceName;
            title = base + "-stabilized.mp4";
        }
        intent.putExtra(Intent.EXTRA_TITLE, title);
        intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_OUTPUT_VIDEO);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri selected = data.getData();
        int flags = data.getFlags();
        try {
            if (requestCode == REQUEST_SOURCE_VIDEO
                    && (flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                getContentResolver().takePersistableUriPermission(
                        selected, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else if (requestCode == REQUEST_OUTPUT_VIDEO
                    && (flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0) {
                getContentResolver().takePersistableUriPermission(
                        selected, Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
        } catch (SecurityException ignored) {
            // The temporary activity grant remains valid for this activity session.
        }

        if (requestCode == REQUEST_SOURCE_VIDEO) {
            sourceUri = selected;
            sourceName = getDisplayName(selected);
            sourceValue.setText(sourceName == null ? selected.toString() : sourceName);
            outputUri = null;
            outputValue.setText("Choose a new location for the stabilized copy");
            statusText.setText("Original video selected. Choose where to save the new file.");
            progressBar.setProgress(0);
            progressText.setText("Ready");
            refreshControls();
        } else if (requestCode == REQUEST_OUTPUT_VIDEO) {
            if (refersToSameDocument(sourceUri, selected)) {
                statusText.setText("Choose a different destination. The source cannot be overwritten.");
                return;
            }
            outputUri = selected;
            outputValue.setText(getDisplayName(selected));
            startProcessing();
        }
    }

    private void startProcessing() {
        if (processing || sourceUri == null || outputUri == null) {
            return;
        }
        if (refersToSameDocument(sourceUri, outputUri)) {
            statusText.setText("Choose a different destination. The source cannot be overwritten.");
            outputUri = null;
            refreshControls();
            return;
        }

        final AdaptiveProcessingBudget.Policy budget = inspectProcessingBudget();
        if (!budget.canStartOfflineProcessing) {
            deleteDestination(outputUri, false);
            outputUri = null;
            statusText.setText(budget.reason);
            progressText.setText("Paused");
            refreshControls();
            return;
        }

        cancellation.set(false);
        lastProgressPercent.set(-1);
        processing = true;
        progressBar.setProgress(0);
        progressText.setText("0%");
        statusText.setText(budget.reason + " Copying source video into the processing workspace…");
        refreshControls();

        final Uri input = sourceUri;
        final Uri output = outputUri;
        executor.execute(() -> {
            File inputFile = null;
            File processedFile = null;
            boolean destinationWritten = false;
            try {
                inputFile = File.createTempFile("camgos-source-", ".mp4", getCacheDir());
                processedFile = File.createTempFile("camgos-stabilized-", ".mp4", getCacheDir());
                if (!processedFile.delete()) {
                    throw new IOException("Unable to prepare the processing workspace.");
                }
                copyUriToFile(input, inputFile, 0.0f, 0.08f);
                verifyProcessingStorage(inputFile);

                checkCancelled();
                OfflineVideoStabilizer.Result result = OfflineVideoStabilizer.process(
                        inputFile.getAbsolutePath(),
                        processedFile.getAbsolutePath(),
                        cancellation,
                        (progress, frames) -> {
                            int percent = Math.min(95, 8 + Math.round(progress * 87.0f));
                            updateProgress(percent, frames);
                        },
                        budget.trackingMaxWidth, budget.trackingMaxHeight);

                checkCancelled();
                postStatus("Writing stabilized copy…");
                copyFileToUri(processedFile, output);
                destinationWritten = true;

                final String completedMessage = String.format(
                        Locale.US, "Saved %d frames at %d × %d. Original video was not changed.",
                        result.processedFrames, result.width, result.height);
                mainHandler.post(() -> {
                    processing = false;
                    progressBar.setProgress(100);
                    progressText.setText("Complete");
                    statusText.setText(completedMessage);
                    outputValue.setText(getDisplayName(output));
                    outputUri = null;
                    refreshControls();
                });
            } catch (CancellationException e) {
                deleteDestination(output, destinationWritten);
                mainHandler.post(() -> {
                    processing = false;
                    progressText.setText("Cancelled");
                    statusText.setText("Processing was cancelled. The source video is unchanged.");
                    refreshControls();
                });
            } catch (Exception e) {
                deleteDestination(output, destinationWritten);
                final String message = readableError(e);
                mainHandler.post(() -> {
                    processing = false;
                    progressText.setText("Not completed");
                    statusText.setText(message);
                    refreshControls();
                });
            } finally {
                if (inputFile != null) {
                    //noinspection ResultOfMethodCallIgnored
                    inputFile.delete();
                }
                if (processedFile != null) {
                    //noinspection ResultOfMethodCallIgnored
                    processedFile.delete();
                }
            }
        });
    }

    private void copyUriToFile(Uri uri, File target, float start, float end)
            throws IOException {
        try (InputStream input = getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(target)) {
            if (input == null) {
                throw new IOException("The selected video could not be opened.");
            }
            byte[] buffer = new byte[64 * 1024];
            long copied = 0L;
            int read;
            while ((read = input.read(buffer)) != -1) {
                checkCancelled();
                output.write(buffer, 0, read);
                copied += read;
                if (target.length() > 0 && copied > 0) {
                    // Source copy progress is approximate because providers may not expose a size.
                    if (copied % (512 * 1024) < buffer.length) {
                        postProgress(Math.round(start * 100.0f));
                    }
                }
            }
            output.flush();
        } catch (CancellationException e) {
            throw e;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Unable to copy the selected source video.", e);
        }
        postProgress(Math.round(end * 100.0f));
    }

    private void copyFileToUri(File source, Uri destination) throws IOException {
        try (InputStream input = new java.io.FileInputStream(source);
             OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
            if (output == null) {
                throw new IOException("The destination provider did not open an output stream.");
            }
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                checkCancelled();
                output.write(buffer, 0, read);
            }
            output.flush();
        } catch (CancellationException e) {
            throw e;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Unable to save the stabilized video.", e);
        }
    }

    private void deleteDestination(Uri destination, boolean written) {
        // Delete an incomplete document when the provider supports deletion.
        if (!written || cancellation.get()) {
            try {
                getContentResolver().delete(destination, null, null);
            } catch (RuntimeException ignored) {
                // Some document providers do not allow deletion of a created item.
            }
        }
    }

    /**
     * Samples current memory and thermal state before starting an expensive job.
     * Thermal APIs are optional on API 23–28; unavailable values do not masquerade
     * as a verified cool device.
     */
    private AdaptiveProcessingBudget.Policy inspectProcessingBudget() {
        ActivityManager activityManager = (ActivityManager)
                getSystemService(ACTIVITY_SERVICE);
        if (activityManager == null) {
            return AdaptiveProcessingBudget.evaluate(0, 0L, true,
                    AdaptiveProcessingBudget.THERMAL_UNKNOWN);
        }
        ActivityManager.MemoryInfo memoryInfo = new ActivityManager.MemoryInfo();
        activityManager.getMemoryInfo(memoryInfo);
        long availableMemoryMb = memoryInfo.availMem / (1024L * 1024L);
        int thermalStatus = AdaptiveProcessingBudget.THERMAL_UNKNOWN;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            PowerManager powerManager = (PowerManager)
                    getSystemService(POWER_SERVICE);
            if (powerManager != null) {
                try {
                    thermalStatus = powerManager.getCurrentThermalStatus();
                } catch (RuntimeException ignored) {
                    thermalStatus = AdaptiveProcessingBudget.THERMAL_UNKNOWN;
                }
            }
        }
        return AdaptiveProcessingBudget.evaluate(
                activityManager.getMemoryClass(),
                availableMemoryMb,
                activityManager.isLowRamDevice(),
                thermalStatus);
    }

    /**
     * SAF providers may return different Uri strings for the same document.
     * Compare provider document IDs when both URIs are document URIs so the
     * output path cannot alias the selected source.
     */
    private boolean refersToSameDocument(Uri first, Uri second) {
        if (first == null || second == null) {
            return false;
        }
        if (first.equals(second)) {
            return true;
        }
        if (first.getAuthority() == null
                || !first.getAuthority().equals(second.getAuthority())) {
            return false;
        }
        try {
            if (DocumentsContract.isDocumentUri(this, first)
                    && DocumentsContract.isDocumentUri(this, second)) {
                return DocumentsContract.getDocumentId(first).equals(
                        DocumentsContract.getDocumentId(second));
            }
        } catch (IllegalArgumentException ignored) {
            // Not every content provider exposes standard document IDs.
        }
        return false;
    }

    /**
     * Processing keeps the source copy and one encoded temporary MP4 at once.
     * Fail early when cache storage is clearly insufficient instead of
     * allowing a partial export to consume the remaining internal storage.
     */
    private void verifyProcessingStorage(File sourceCopy) throws IOException {
        long sourceBytes = sourceCopy.length();
        long safetyMargin = 64L * 1024L * 1024L;
        if (sourceBytes > (Long.MAX_VALUE - safetyMargin) / 2L) {
            throw new IOException("The selected video is too large for this device's cache space.");
        }
        long requiredBytes = sourceBytes * 2L + safetyMargin;
        long availableBytes = new StatFs(getCacheDir().getAbsolutePath()).getAvailableBytes();
        if (availableBytes < requiredBytes) {
            throw new IOException("Not enough free storage for a safe stabilized copy. "
                    + "Free space and try again.");
        }
    }

    private String getDisplayName(Uri uri) {
        if (uri == null) {
            return "No file selected";
        }
        try (Cursor cursor = getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    return cursor.getString(index);
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to the readable URI segment below.
        }
        String segment = uri.getLastPathSegment();
        return segment == null ? "Selected file" : segment;
    }

    private void cancelProcessing() {
        if (!processing) {
            finish();
            return;
        }
        cancellation.set(true);
        cancelButton.setEnabled(false);
        statusText.setText("Cancelling…");
    }

    private void checkCancelled() {
        if (cancellation.get() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Processing cancelled.");
        }
    }

    private void updateProgress(int percent, long frames) {
        final int clamped = Math.max(0, Math.min(99, percent));
        if (lastProgressPercent.getAndSet(clamped) == clamped) {
            return;
        }
        mainHandler.post(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            progressBar.setProgress(clamped);
            progressText.setText(clamped + "%");
        });
    }

    private void postProgress(int percent) {
        mainHandler.post(() -> {
            if (!isFinishing() && !isDestroyed()) {
                progressBar.setProgress(Math.max(0, Math.min(99, percent)));
            }
        });
    }

    private void postStatus(String status) {
        mainHandler.post(() -> {
            if (!isFinishing() && !isDestroyed()) {
                statusText.setText(status);
            }
        });
    }

    private String readableError(Exception error) {
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return "The video could not be stabilized on this device.";
        }
        return message;
    }

    private void refreshControls() {
        boolean busy = processing;
        chooseSourceButton.setEnabled(!busy);
        chooseOutputButton.setEnabled(!busy && sourceUri != null);
        cancelButton.setEnabled(busy);
        cancelButton.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private TextView sectionLabel(String value) {
        TextView label = text(value, 11, color(R.color.camgos_text_secondary));
        label.setLetterSpacing(0.08f);
        return label;
    }

    private TextView text(String value, int sizeSp, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        return view;
    }

    private Button makeButton(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setMinHeight(dp(44));
        button.setPadding(dp(17), 0, dp(17), 0);
        button.setTextColor(primary
                ? color(R.color.camgos_canvas)
                : color(R.color.camgos_text_primary));

        GradientDrawable background = new GradientDrawable();
        background.setColor(primary
                ? color(R.color.camgos_accent)
                : color(R.color.camgos_surface_raised));
        background.setCornerRadius(dp(3));
        if (!primary) {
            background.setStroke(dp(1), color(R.color.camgos_line));
        }
        button.setBackground(background);
        return button;
    }

    private void addDivider(LinearLayout root, int topMargin) {
        View divider = new View(this);
        divider.setBackgroundColor(color(R.color.camgos_line));
        LinearLayout.LayoutParams dividerParams = params(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        dividerParams.topMargin = topMargin;
        dividerParams.bottomMargin = dp(22);
        root.addView(divider, dividerParams);
    }

    private LinearLayout.LayoutParams params(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int color(int id) {
        return getResources().getColor(id);
    }

    @Override
    protected void onDestroy() {
        if (processing) {
            cancellation.set(true);
        }
        if (executor != null) {
            executor.shutdownNow();
        }
        super.onDestroy();
    }
}
