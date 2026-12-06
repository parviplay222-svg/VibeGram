/*
 * This is the source code of VibeGram for Android.
 */

package com.vibegram.messenger.yearreview;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.telegram.messenger.FileLog;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Puts a PNG into the phone's gallery (Pictures/&lt;album&gt;). Runs off the UI thread. */
final class GallerySaver {

    private GallerySaver() {
    }

    static boolean savePng(Context context, File source, String album) {
        if (context == null || source == null || !source.exists() || source.length() == 0) {
            return false;
        }
        String name = source.getName();
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, stamped(name));
            values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + album);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = null;
            try {
                uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) {
                    return false;
                }
                try (InputStream in = new FileInputStream(source); OutputStream out = resolver.openOutputStream(uri)) {
                    if (out == null) {
                        throw new IllegalStateException("no output stream");
                    }
                    copy(in, out);
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(uri, done, null, null);
                return true;
            } catch (Throwable t) {
                FileLog.e(t);
                if (uri != null) {
                    try {
                        resolver.delete(uri, null, null);
                    } catch (Throwable ignore) {
                    }
                }
                return false;
            }
        }
        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), album);
            if (!dir.exists() && !dir.mkdirs()) {
                return false;
            }
            File target = new File(dir, stamped(name));
            try (InputStream in = new FileInputStream(source); OutputStream out = new FileOutputStream(target)) {
                copy(in, out);
            }
            MediaScannerConnection.scanFile(context, new String[]{target.getAbsolutePath()}, new String[]{"image/png"}, null);
            return true;
        } catch (Throwable t) {
            FileLog.e(t);
            return false;
        }
    }

    /** "VibeGram_2026_3.png" → "VibeGram_2026_3_1733480000.png", so saving the same card twice never clashes. */
    static String stamped(String name) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : ".png";
        return base + "_" + (System.currentTimeMillis() / 1000) + ext;
    }

    private static void copy(InputStream in, OutputStream out) throws java.io.IOException {
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
        }
        out.flush();
    }
}
