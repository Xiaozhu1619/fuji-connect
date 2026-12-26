package com.fujisuper.transfer.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import com.fujisuper.transfer.core.ObjectInfo;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/** Publishes a finished .part file into the phone's public media collections. */
public final class MediaSaver {
    private MediaSaver() {}

    public static final String ALBUM = "富士超级传输";

    public static Uri save(Context ctx, ObjectInfo info, File part) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        String name = info.filename;
        String lower = name.toLowerCase(Locale.ROOT);

        Uri collection;
        String relative;
        String mime;
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            relative = Environment.DIRECTORY_PICTURES + "/" + ALBUM;
            mime = "image/jpeg";
        } else if (lower.endsWith(".heic") || lower.endsWith(".heif") || lower.endsWith(".hif")) {
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            relative = Environment.DIRECTORY_PICTURES + "/" + ALBUM;
            mime = "image/heif";
        } else if (lower.endsWith(".mov") || lower.endsWith(".mp4")) {
            collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            relative = Environment.DIRECTORY_DOWNLOADS + "/" + ALBUM;
            mime = lower.endsWith(".mp4") ? "video/mp4" : "video/quicktime";
        } else if (lower.endsWith(".raf")) {
            collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            relative = Environment.DIRECTORY_DOWNLOADS + "/" + ALBUM;
            mime = "image/x-fujifilm-raf";
        } else {
            collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            relative = Environment.DIRECTORY_DOWNLOADS + "/" + ALBUM;
            String ext = MimeTypeMap.getFileExtensionFromUrl(name);
            String guessed = ext == null ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.ROOT));
            mime = guessed != null ? guessed : "application/octet-stream";
        }

        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, relative);
        cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri;
        try {
            uri = cr.insert(collection, cv);
        } catch (RuntimeException e) {
            throw new IOException("无法创建媒体文件：" + e.getMessage(), e);
        }
        if (uri == null) throw new IOException("无法在系统相册中创建文件");
        try {
            try (InputStream in = new FileInputStream(part); OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) throw new IOException("无法写入系统相册");
                byte[] buf = new byte[128 * 1024];
                int r;
                while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                out.flush();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (cr.update(uri, done, null, null) != 1) throw new IOException("系统相册未能发布文件");
            return uri;
        } catch (IOException | RuntimeException e) {
            try {
                cr.delete(uri, null, null);
            } catch (RuntimeException ignored) {
            }
            throw e instanceof IOException ? (IOException) e : new IOException("保存到系统相册失败：" + e.getMessage(), e);
        }
    }
}
