// SPDX-License-Identifier: Apache-2.0
package app.iemu.idroid.devicechecker.util;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Files in the shared storage, through MediaStore, which needs no storage
 * permission for the app's own files. On iDroid the shared storage is a folder
 * of the iOS app, so these files show up in the iOS Files app.
 */
public final class MediaFiles {
    /** Download/DeviceChecker/: the reports and the files the checks leave for the person. */
    public static final String DOWNLOAD_DIR = Environment.DIRECTORY_DOWNLOADS + "/DeviceChecker/";
    /** Pictures/DeviceChecker/: where the photo export check puts its picture. */
    public static final String PICTURES_DIR = Environment.DIRECTORY_PICTURES + "/DeviceChecker/";

    private MediaFiles() {
    }

    public static Uri downloads() {
        return MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }

    public static Uri images() {
        return MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }

    /**
     * Writes a new file. It stays pending, hidden from other apps and the
     * host's scans, until its content is complete.
     */
    public static Uri insert(Context context, Uri collection, String relativePath, String name, String mime,
                             byte[] data) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = resolver.insert(collection, values);
        if (uri == null) throw new IOException("MediaStore did not create " + relativePath + name);
        try {
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IOException("MediaStore gave no stream for " + name);
                out.write(data);
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
            return uri;
        } catch (IOException | RuntimeException e) {
            delete(context, uri);
            throw e;
        }
    }

    /** Whether MediaStore still lists the file: its index, not the file itself. */
    public static boolean listed(Context context, Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri, new String[] {MediaStore.MediaColumns._ID},
                null, null, null)) {
            return cursor != null && cursor.moveToFirst();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Whether the file behind the entry can still be opened. */
    public static boolean readable(Context context, Uri uri) {
        try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(uri, "r")) {
            return fd != null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** The name MediaStore gave the file, which differs from the one asked for when that was taken. */
    public static String displayName(Context context, Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) return cursor.getString(0);
        } catch (RuntimeException ignored) {
            // Falls through to null.
        }
        return null;
    }

    public static Hashes.Digest digest(Context context, Uri uri) throws IOException {
        InputStream in = context.getContentResolver().openInputStream(uri);
        if (in == null) throw new FileNotFoundException(uri.toString());
        return Hashes.sha256(in);
    }

    public static void delete(Context context, Uri uri) {
        if (uri == null) return;
        try {
            context.getContentResolver().delete(uri, null, null);
        } catch (RuntimeException ignored) {
            // Already gone, or no longer ours.
        }
    }
}
