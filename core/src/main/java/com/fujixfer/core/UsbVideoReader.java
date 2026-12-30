package com.fujixfer.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;

/** Random access for one video poster. The decoder may seek between the MOV index and first frame. */
public final class UsbVideoReader {
    public interface Range {
        byte[] read(long position, int count) throws IOException;
    }

    private static final int PAGE = 256 * 1024;
    private static final int BUDGET = 16 * 1024 * 1024;
    private final Range source;
    private final LinkedHashMap<Long, byte[]> pages = new LinkedHashMap<>(8, 0.75f, true);
    private int remaining = BUDGET;
    public final long size;

    UsbVideoReader(long size, Range source) {
        this.size = size;
        this.source = source;
    }

    public static UsbVideoReader open(PtpSession s, ObjectInfo item) throws IOException {
        if (item.usbSlot == 0 || s.fujiWifi() != null || !s.supports(Ptp.OC_GET_PARTIAL_OBJECT, true))
            throw new IOException("No USB partial reads");
        long size = item.sizeOverflow() ? s.getObjectSize64(item.handle) : item.size;
        return new UsbVideoReader(size, (position, count) -> {
            ByteArrayOutputStream out = new ByteArrayOutputStream(count);
            if (position + count > 0x100000000L) {
                if (!s.supports(Ptp.OC_FUJI_GET_EXT_PARTIAL_OBJECT, false))
                    throw new IOException("No 64-bit partial reads");
                s.getExtensionPartialObject(item.handle, position, count, out);
            } else {
                s.getPartialObject(item.handle, position, count, out);
            }
            return out.toByteArray();
        });
    }

    public synchronized int readAt(long position, byte[] buffer, int offset, int count) throws IOException {
        if (count == 0) return 0;
        if (position < 0 || position >= size) return -1;
        long start = position - position % PAGE;
        byte[] page = pages.get(start);
        if (page == null) {
            int length = (int) Math.min(PAGE, size - start);
            if (remaining < length) throw new IOException("Poster read limit reached");
            remaining -= length;
            page = new byte[length];
            int filled = 0;
            for (int reads = 0; filled < length; reads++) {
                if (reads >= 32) throw new IOException("Too many short reads");
                byte[] chunk = source.read(start + filled, length - filled);
                if (chunk.length == 0 || chunk.length > length - filled) throw new IOException("Invalid partial read");
                System.arraycopy(chunk, 0, page, filled, chunk.length);
                filled += chunk.length;
            }
            if (pages.size() == 8) pages.remove(pages.keySet().iterator().next());
            pages.put(start, page);
        }
        int within = (int) (position - start);
        int n = Math.min(count, page.length - within);
        System.arraycopy(page, within, buffer, offset, n);
        return n;
    }

    public int bytesRequested() { return BUDGET - remaining; }
}
