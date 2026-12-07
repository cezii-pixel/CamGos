// SPDX-License-Identifier: GPL-3.0-or-later
package net.sourceforge.opencamera;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import net.sourceforge.opencamera.camgos.livephoto.LivePhotoSampleBuffer;
import net.sourceforge.opencamera.camgos.livephoto.LivePhotoVideoMuxer;

import android.media.MediaFormat;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Date;

/**
 * Saves a Live Photo motion companion beside the still image.
 *
 * The MP4 is first finalized in the app cache, then copied to a sibling file,
 * SAF document, or MediaStore row. MediaStore output remains pending until the
 * entire copy succeeds. A failed motion export never deletes or modifies the
 * successfully saved still image.
 */
public final class LivePhotoMediaPairWriter {
    private LivePhotoMediaPairWriter() {
    }

    public static String write(Context context,
                               StorageUtils storageUtils,
                               File stillFile,
                               Uri stillUri,
                               Date captureDate,
                               LivePhotoSampleBuffer.CaptureSession capture,
                               MediaFormat encoderFormat,
                               int orientationDegrees) throws IOException {
        if (context == null || storageUtils == null || captureDate == null
                || capture == null || encoderFormat == null
                || (stillFile == null && stillUri == null)) {
            throw new IOException("A saved still image and completed motion capture are required.");
        }

        File tempDirectory = context.getCacheDir();
        if (tempDirectory == null || (!tempDirectory.isDirectory() && !tempDirectory.mkdirs())) {
            throw new IOException("Unable to access temporary Live Photo storage.");
        }
        File tempVideo = File.createTempFile("camgos_live_pair_", ".mp4", tempDirectory);
        if (!tempVideo.delete()) {
            throw new IOException("Unable to prepare temporary Live Photo output.");
        }
        try {
            LivePhotoVideoMuxer.writeVideo(
                    tempVideo, encoderFormat, capture, orientationDegrees, null);

            if (stillFile != null) {
                return saveBesideFile(storageUtils, stillFile, tempVideo);
            }
            if (storageUtils.isUsingSAF()) {
                return saveBesideSaf(context, storageUtils, stillUri, tempVideo, captureDate);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return saveBesideMediaStore(context, stillUri, tempVideo);
            }

            // Legacy content URIs are normally external capture intents, which
            // are not eligible for CamGo Live Photo. Keep a safe same-folder
            // fallback for providers that can resolve a real file.
            File resolved = storageUtils.getFileFromDocumentUriSAF(stillUri, false);
            if (resolved != null) {
                return saveBesideFile(storageUtils, resolved, tempVideo);
            }
            throw new IOException("The saved still location cannot host a Live Photo companion.");
        } finally {
            if (tempVideo.exists() && !tempVideo.delete()) {
                tempVideo.deleteOnExit();
            }
        }
    }

    private static String saveBesideFile(StorageUtils storageUtils,
                                         File stillFile,
                                         File tempVideo) throws IOException {
        File parent = stillFile.getAbsoluteFile().getParentFile();
        if (parent == null) {
            throw new IOException("The saved still image has no parent directory.");
        }
        String stillName = stillFile.getName();
        int dot = stillName.lastIndexOf('.');
        String stem = dot > 0 ? stillName.substring(0, dot) : stillName;
        File destination = new File(parent, stem + "_MOTION.mp4");
        if (destination.exists()) {
            throw new IOException("The Live Photo companion already exists.");
        }
        File staging = File.createTempFile("camgos_motion_", ".tmp", parent);
        boolean committed = false;
        try {
            copyFile(tempVideo, staging);
            if (destination.exists() || !staging.renameTo(destination)) {
                throw new IOException("Unable to commit the Live Photo companion.");
            }
            committed = true;
            storageUtils.broadcastFile(destination, false, true, false, false, null);
            return destination.getAbsolutePath();
        } finally {
            if (!committed && staging.exists()) {
                staging.delete();
            }
        }
    }

    private static void copyFile(File source, File destination) throws IOException {
        try (InputStream input = new FileInputStream(source);
             OutputStream output = new java.io.FileOutputStream(destination)) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            output.flush();
        }
    }

    private static String saveBesideSaf(Context context,
                                        StorageUtils storageUtils,
                                        Uri stillUri,
                                        File tempVideo,
                                        Date captureDate) throws IOException {
        String stillName = queryDisplayName(context.getContentResolver(), stillUri);
        if (stillName == null || stillName.trim().isEmpty()) {
            throw new IOException("Unable to identify the saved still document.");
        }
        String stem = stripExtension(stillName);
        Uri motionUri = storageUtils.createOutputFileSAF(stem + "_MOTION.mp4", "video/mp4");
        boolean committed = false;
        try {
            copyFileToUri(context.getContentResolver(), tempVideo, motionUri);
            storageUtils.broadcastUri(motionUri, false, true, false, false, false);
            committed = true;
            return motionUri.toString();
        } finally {
            if (!committed) {
                try {
                    context.getContentResolver().delete(motionUri, null, null);
                } catch (RuntimeException ignored) {
                    // Keep the primary SAF write failure.
                }
            }
        }
    }

    private static String saveBesideMediaStore(Context context,
                                               Uri stillUri,
                                               File tempVideo) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        String[] stillFields = queryStillLocation(resolver, stillUri);
        if (stillFields[0] == null || stillFields[0].trim().isEmpty()) {
            throw new IOException("Unable to identify the saved MediaStore image.");
        }
        if (stillFields[1] == null || stillFields[1].trim().isEmpty()) {
            throw new IOException("Unable to determine the saved image folder for its motion companion.");
        }
        String displayName = stripExtension(stillFields[0]) + "_MOTION.mp4";
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        if (stillFields[1] != null) {
            values.put("relative_path", stillFields[1]);
        }
        values.put("is_pending", 1);

        Uri collection = MediaStore.Video.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri motionUri;
        try {
            motionUri = resolver.insert(collection, values);
        } catch (RuntimeException e) {
            throw new IOException("Unable to create the Live Photo motion item.", e);
        }
        if (motionUri == null) {
            throw new IOException("Unable to create the Live Photo motion item.");
        }

        boolean published = false;
        try {
            copyFileToUri(resolver, tempVideo, motionUri);
            ContentValues ready = new ContentValues();
            ready.put("is_pending", 0);
            int updated = resolver.update(motionUri, ready, null, null);
            if (updated <= 0) {
                throw new IOException("Unable to publish the Live Photo motion item.");
            }
            published = true;
            return motionUri.toString();
        } finally {
            if (!published) {
                try {
                    resolver.delete(motionUri, null, null);
                } catch (RuntimeException ignored) {
                    // Preserve the primary media write failure.
                }
            }
        }
    }

    private static String[] queryStillLocation(ContentResolver resolver, Uri uri) {
        String displayName = null;
        String relativePath = null;
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri,
                    new String[]{MediaStore.MediaColumns.DISPLAY_NAME, "relative_path"},
                    null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int nameColumn = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
                int pathColumn = cursor.getColumnIndex("relative_path");
                if (nameColumn >= 0) {
                    displayName = cursor.getString(nameColumn);
                }
                if (pathColumn >= 0) {
                    relativePath = cursor.getString(pathColumn);
                }
            }
        } catch (RuntimeException ignored) {
            // Some document providers do not expose MediaStore columns.
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return new String[]{displayName, relativePath};
    }

    private static String queryDisplayName(ContentResolver resolver, Uri uri) {
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                return column >= 0 ? cursor.getString(column) : null;
            }
        } catch (RuntimeException ignored) {
            // Fall through to no-name result.
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return null;
    }

    private static String stripExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot > 0 ? filename.substring(0, dot) : filename;
    }

    private static void copyFileToUri(ContentResolver resolver,
                                      File source,
                                      Uri destination) throws IOException {
        try (InputStream input = new FileInputStream(source);
             OutputStream output = resolver.openOutputStream(destination, "w")) {
            if (output == null) {
                throw new IOException("Unable to open the Live Photo output stream.");
            }
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            output.flush();
        } catch (RuntimeException e) {
            throw new IOException("Unable to copy the Live Photo motion clip.", e);
        }
    }
}
