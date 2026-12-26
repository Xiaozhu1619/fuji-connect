package com.fujisuper.transfer.core;

import java.util.Locale;

/** One file on the camera memory card. */
public final class ObjectInfo {
    public final long handle;
    public final long storageId;
    public final int format;
    public final long size;
    public final int width;
    public final int height;
    public final String filename;
    public final String captureDate;

    public ObjectInfo(long handle, long storageId, int format, long size, int width, int height,
                      String filename, String captureDate) {
        this.handle = handle;
        this.storageId = storageId;
        this.format = format;
        this.size = size;
        this.width = width;
        this.height = height;
        this.filename = filename == null ? "" : filename;
        this.captureDate = captureDate == null ? "" : captureDate;
    }

    public ObjectInfo withHandle(long h) {
        return new ObjectInfo(h, storageId, format, size, width, height, filename, captureDate);
    }

    public ObjectInfo withSize(long s) {
        return new ObjectInfo(handle, storageId, format, s, width, height, filename, captureDate);
    }

    public boolean sameFileAs(ObjectInfo o) {
        return o != null && filename.equals(o.filename) && captureDate.equals(o.captureDate);
    }

    public boolean isJpeg() {
        String f = filename.toLowerCase(Locale.ROOT);
        return f.endsWith(".jpg") || f.endsWith(".jpeg") || format == 0x3801;
    }

    public boolean isRaf() {
        return filename.toLowerCase(Locale.ROOT).endsWith(".raf");
    }

    public boolean isMovie() {
        String f = filename.toLowerCase(Locale.ROOT);
        return f.endsWith(".mov") || f.endsWith(".mp4");
    }

    /** Size reported as 0xFFFFFFFF means "4 GiB or more": the real size needs a 64-bit property read. */
    public boolean sizeOverflow() {
        return size >= 0xFFFFFFFFL;
    }

    public String sizeLabel() {
        if (size <= 0) return "";
        if (size >= 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f GB", size / 1073741824.0);
        if (size >= 1024L * 1024) return String.format(Locale.ROOT, "%.1f MB", size / 1048576.0);
        return String.format(Locale.ROOT, "%d KB", (size + 1023) / 1024);
    }

    /** "2026-12-25T10:30:12" -> "12-25 10:30"; falls back to the raw string. */
    public String shortDate() {
        String d = captureDate;
        if (d.length() >= 16 && d.charAt(4) == '-' && d.charAt(7) == '-') {
            return d.substring(5, 7) + "-" + d.substring(8, 10) + " " + d.substring(11, 16);
        }
        return d;
    }

    /** Short media format label for badges: JPG, RAF, HIF, HEIC, MP4, MOV... (exact extension, JPEG folded to JPG). */
    public String kindLabel() {
        int dot = filename.lastIndexOf('.');
        if (dot >= 0 && dot < filename.length() - 1) {
            String ext = filename.substring(dot + 1).toUpperCase(Locale.ROOT);
            if ("JPEG".equals(ext)) return "JPG";
            for (int i = 0; i < ext.length(); i++) {
                char c = ext.charAt(i);
                if ((c < 'A' || c > 'Z') && (c < '0' || c > '9')) return "FILE";
            }
            return ext.length() <= 5 ? ext : ext.substring(0, 5);
        }
        if (isJpeg()) return "JPG";
        if (isRaf()) return "RAF";
        if (isMovie()) return "MP4";
        return "FILE";
    }
}
