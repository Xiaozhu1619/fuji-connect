package com.fujisuper.transfer.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * PTP session over a {@link PtpLink}, using Fuji's exact Wi-Fi container framing (verified against the camera):
 * on the wire every packet is &lt;u32 length&gt; followed by &lt;length - 4 bytes&gt;; for containers that body is
 * &lt;u16 type&gt;&lt;u16 code&gt;&lt;u32 tid&gt;[payload].
 */
public final class PtpSession {
    private static final int MAX_BUFFERED_DATA = 64 * 1024 * 1024;
    private static final byte[] EMPTY = new byte[0];

    public static final class Response {
        public final int code;
        public final long[] params;
        public final byte[] data;

        Response(int code, long[] params, byte[] data) {
            this.code = code;
            this.params = params;
            this.data = data;
        }
    }

    private final PtpLink link;
    private int transactionId = 0;
    private long lastTid = -1;
    private volatile long lastFirstDataNanos = -1;

    public PtpSession(PtpLink link) {
        this.link = link;
    }

    /** Transaction id used by the last command (TerminateOpenCapture needs the one of InitiateOpenCapture). */
    public long lastTransactionId() {
        return lastTid;
    }

    /** Nanoseconds from sending a command to the first data container of the last transaction, -1 if none. */
    public long lastFirstDataNanos() {
        return lastFirstDataNanos;
    }

    public synchronized Response transact(int opcode, long[] params, byte[] dataOut, OutputStream sink)
            throws IOException {
        int tid = ++transactionId;
        lastTid = tid;
        int n = params == null ? 0 : params.length;
        byte[] cmd = new byte[Ptp.HEADER_SIZE + 4 * n];
        Ptp.putU32(cmd, 0, cmd.length);
        Ptp.putU16(cmd, 4, Ptp.TYPE_COMMAND);
        Ptp.putU16(cmd, 6, opcode);
        Ptp.putU32(cmd, 8, tid);
        for (int i = 0; i < n; i++) Ptp.putU32(cmd, Ptp.HEADER_SIZE + 4 * i, params[i]);
        link.write(cmd, 0, cmd.length);
        if (dataOut != null) {
            byte[] data = new byte[Ptp.HEADER_SIZE + dataOut.length];
            Ptp.putU32(data, 0, data.length);
            Ptp.putU16(data, 4, Ptp.TYPE_DATA);
            Ptp.putU16(data, 6, opcode);
            Ptp.putU32(data, 8, tid);
            System.arraycopy(dataOut, 0, data, Ptp.HEADER_SIZE, dataOut.length);
            link.write(data, 0, data.length);
        }
        long sent = System.nanoTime();
        lastFirstDataNanos = -1;

        ByteArrayOutputStream buffered = null;
        int bufferedCount = 0;
        byte[] lenBuf = new byte[4];
        while (true) {
            link.readFully(lenBuf, 0, 4);
            long len = Ptp.u32(lenBuf, 0);
            if (len == 8) {
                byte[] tail = new byte[4];
                link.readFully(tail, 0, 4);
                throw new IOException("相机结束了连接，可能不支持刚才的操作");
            }
            long maxLen = opcode == Ptp.OC_GET_OBJECT ? 64L * 1024 * 1024 : MAX_BUFFERED_DATA;
            if (len < Ptp.HEADER_SIZE || len > maxLen) {
                throw new IOException("相机返回了异常数据（长度 " + len + "）");
            }
            byte[] h = new byte[(int) len - 4];
            link.readFully(h, 0, h.length);
            int type = Ptp.u16(h, 0);
            int code = Ptp.u16(h, 2);
            long rtid = Ptp.u32(h, 4);
            if (type == Ptp.TYPE_EVENT) continue; // event container on the command socket: ignore
            if (rtid != tid) throw new IOException("相机回复错乱，请重新连接");

            if (type == Ptp.TYPE_DATA) {
                if (lastFirstDataNanos < 0) lastFirstDataNanos = System.nanoTime() - sent;
                int plen = h.length - 8;
                if (sink != null) {
                    sink.write(h, 8, plen);
                    sink.flush();
                } else {
                    if (buffered == null) {
                        buffered = new ByteArrayOutputStream(Math.min(Math.max(plen, 4096), 1 << 22));
                    }
                    bufferedCount += plen;
                    if (bufferedCount > MAX_BUFFERED_DATA) throw new IOException("相机数据过大");
                    buffered.write(h, 8, plen);
                }
            } else if (type == Ptp.TYPE_RESPONSE) {
                int plen = h.length - 8;
                int pn = plen / 4;
                long[] rp = new long[pn];
                for (int i = 0; i < pn; i++) rp[i] = Ptp.u32(h, 8 + 4 * i);
                byte[] data = buffered == null ? EMPTY : buffered.toByteArray();
                return new Response(code, rp, data);
            } else {
                throw new IOException("相机返回了未知数据（类型 " + type + "）");
            }
        }
    }

    private static final OutputStream DISCARD = new OutputStream() {
        @Override public void write(int b) {}
        @Override public void write(byte[] b, int off, int len) {}
    };

    // ------------------------------------------------------------------ session & busy-aware variants

    /** Exact session open sequence after INIT_COMMAND_ACK: sleep 60 ms, OpenSession(1); on 0x201E CloseSession and retry with tid reset to 1. */
    public void openSessionOriginal() throws IOException {
        sleep(60);
        Response r = transact(Ptp.OC_OPEN_SESSION, new long[]{1}, null, null);
        if (r.code == Ptp.RC_SESSION_ALREADY_OPEN) {
            transact(Ptp.OC_CLOSE_SESSION, null, null, null);
            transactionId = 0;
            r = transact(Ptp.OC_OPEN_SESSION, new long[]{1}, null, null);
        }
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_OPEN_SESSION, r.code);
    }

    public void openSession() throws IOException {
        openSessionOriginal();
    }

    /** Matches the original Z(): sets read timeout, retries the whole transaction while rc == 0x2019 (20 tries, 500 ms apart), restores 20 s timeout. */
    public Response transactBusy(int opcode, int timeoutMs, long... params) throws IOException {
        link.setReadTimeout(timeoutMs);
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        try {
            Response r = transact(opcode, params, null, null);
            int tries = 0;
            while (r.code == Ptp.RC_DEVICE_BUSY && tries < 20 && System.nanoTime() < deadline) {
                sleep(500);
                r = transact(opcode, params, null, null);
                tries++;
            }
            return r;
        } finally {
            try {
                link.setReadTimeout(20000);
            } catch (IOException ignored) {
            }
        }
    }

    /** z(0x1015): GetDevicePropValue returning data or null when response code is not OK (does not throw on non-OK rc). */
    public byte[] getPropOrNull(int code) throws IOException {
        Response r = transact(Ptp.OC_GET_DEVICE_PROP_VALUE, new long[]{code}, null, null);
        return r.code == Ptp.RC_OK ? r.data : null;
    }

    /** GetDevicePropValue with explicit retry on 0x2019 (used for 0xDF28). */
    public byte[] getPropRetryBusy(int code, int maxRetries, long delayMs) throws IOException {
        for (int i = 0; ; i++) {
            Response r = transact(Ptp.OC_GET_DEVICE_PROP_VALUE, new long[]{code}, null, null);
            if (r.code != Ptp.RC_DEVICE_BUSY || i >= maxRetries) {
                return r.code == Ptp.RC_OK ? r.data : null;
            }
            sleep(delayMs);
        }
    }

    /** n0()/o0(): SetDevicePropValue retrying on 0x2019; returns true on OK, false on other failure codes. */
    public boolean setPropBytesRetry(int code, byte[] value, int maxRetries, long delayMs) throws IOException {
        for (int i = 0; ; i++) {
            Response r = transact(Ptp.OC_SET_DEVICE_PROP_VALUE, new long[]{code}, value, null);
            if (r.code == Ptp.RC_OK || r.code == Ptp.OC_SET_DEVICE_PROP_VALUE) return true;
            if (r.code != Ptp.RC_DEVICE_BUSY || i >= maxRetries) return false;
            sleep(delayMs);
        }
    }

    public boolean setProp16Retry(int code, int value) throws IOException {
        byte[] b = new byte[2];
        Ptp.putU16(b, 0, value);
        return setPropBytesRetry(code, b, 5, 100);
    }

    public void closeSession() {
        try {
            transact(Ptp.OC_CLOSE_SESSION, null, null, null);
        } catch (IOException | RuntimeException ignored) {
        }
    }

    // ------------------------------------------------------------------ properties

    public byte[] getPropValue(int code) throws IOException {
        Response r = transact(Ptp.OC_GET_DEVICE_PROP_VALUE, new long[]{code}, null, null);
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_GET_DEVICE_PROP_VALUE, r.code);
        return r.data;
    }

    /** Unsigned value of a 1/2/4-byte property, or -1 when the camera refuses or sends something else. */
    public long getPropInt(int code) throws IOException {
        byte[] d;
        try {
            d = getPropValue(code);
        } catch (PtpResponseException e) {
            return -1;
        }
        return parsePropInt(d);
    }

    static long parsePropInt(byte[] d) {
        if (d == null) return -1;
        switch (d.length) {
            case 1: return d[0] & 0xFFL;
            case 2: return Ptp.u16(d, 0);
            case 4: return Ptp.u32(d, 0);
            default: return -1;
        }
    }

    /** Sends SetDevicePropValue; returns the raw response code (does not throw on a non-OK code). */
    public int setProp16(int code, int value) throws IOException {
        byte[] v = new byte[2];
        Ptp.putU16(v, 0, value);
        return transact(Ptp.OC_SET_DEVICE_PROP_VALUE, new long[]{code}, v, null).code;
    }

    public int setProp32(int code, long value) throws IOException {
        byte[] v = new byte[4];
        Ptp.putU32(v, 0, value);
        return transact(Ptp.OC_SET_DEVICE_PROP_VALUE, new long[]{code}, v, null).code;
    }

    public int setPropBytes(int code, byte[] value) throws IOException {
        return transact(Ptp.OC_SET_DEVICE_PROP_VALUE, new long[]{code}, value, null).code;
    }

    /** Any operation, response code returned instead of thrown; data phase discarded. */
    public int call(int opcode, long... params) throws IOException {
        return transact(opcode, params, null, DISCARD).code;
    }

    // ------------------------------------------------------------------ objects

    public ObjectInfo getObjectInfo(long handle) throws IOException {
        Response r = transact(Ptp.OC_GET_OBJECT_INFO, new long[]{handle}, null, null);
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_GET_OBJECT_INFO, r.code);
        return parseObjectInfo(handle, r.data);
    }

    public ObjectInfo getObjectInfoBusy(long handle, int timeoutMs) throws IOException {
        Response r = transactBusy(Ptp.OC_GET_OBJECT_INFO, timeoutMs, handle);
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_GET_OBJECT_INFO, r.code);
        return parseObjectInfo(handle, r.data);
    }

    static ObjectInfo parseObjectInfo(long handle, byte[] d) throws IOException {
        if (d == null || d.length < 53) throw new IOException("ObjectInfo 太短：" + (d == null ? 0 : d.length));
        long storage = Ptp.u32(d, 0);
        int format = Ptp.u16(d, 4);
        long size = Ptp.u32(d, 8);
        int w = (int) Ptp.u32(d, 26);
        int h = (int) Ptp.u32(d, 30);
        int[] pos = {52};
        String name = readString(d, pos);
        String date = readString(d, pos);
        return new ObjectInfo(handle, storage, format, size, w, h, name, date);
    }

    /** PTP string reader identical to the original d0(): u8 code-unit count, skip NULs, advance up to 2*n bytes. */
    static String readString(byte[] d, int[] pos) {
        if (pos[0] >= d.length) return "";
        int n = d[pos[0]++] & 0xFF;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n && pos[0] + 2 <= d.length; i++) {
            char c = (char) Ptp.u16(d, pos[0]);
            pos[0] += 2;
            if (c != 0) sb.append(c);
        }
        return sb.toString().trim();
    }

    public long getObjectSize64(long handle) throws IOException {
        Response r = transact(Ptp.OC_GET_OBJECT_PROP_VALUE, new long[]{handle, Ptp.OPC_OBJECT_SIZE}, null, null);
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_GET_OBJECT_PROP_VALUE, r.code);
        byte[] d = r.data;
        if (d.length < 8) throw new IOException("ObjectSize 属性过短");
        return Ptp.u32(d, 0) | (Ptp.u32(d, 4) << 32);
    }

    public byte[] getThumb(long handle) throws IOException {
        Response r = transactBusy(Ptp.OC_GET_THUMB, 20000, handle);
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_GET_THUMB, r.code);
        return r.data;
    }

    public void getObject(long handle, OutputStream sink) throws IOException {
        Response r = transact(Ptp.OC_GET_OBJECT, new long[]{handle}, null, sink);
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_GET_OBJECT, r.code);
    }

    public void getPartialObject(long handle, long offset, long length, OutputStream sink) throws IOException {
        Response r = transact(Ptp.OC_GET_PARTIAL_OBJECT, new long[]{handle, offset, length}, null, sink);
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_GET_PARTIAL_OBJECT, r.code);
    }

    /** Buffered 0x101B request with 0x2019 busy retry (the original Z(0x101B, ...) path). */
    public byte[] getPartialObjectData(long handle, long offset, long length, int timeoutMs) throws IOException {
        Response r = transactBusy(Ptp.OC_GET_PARTIAL_OBJECT, timeoutMs, handle, offset, length);
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_GET_PARTIAL_OBJECT, r.code);
        return r.data == null ? new byte[0] : r.data;
    }

    public void getExtensionPartialObject(long handle, long offset, long length, OutputStream sink)
            throws IOException {
        Response r = transact(Ptp.OC_FUJI_GET_EXT_PARTIAL_OBJECT,
                new long[]{handle, offset & 0xFFFFFFFFL, length, offset >>> 32}, null, sink);
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_FUJI_GET_EXT_PARTIAL_OBJECT, r.code);
    }

    public byte[] getPostview() throws IOException {
        Response r = transact(Ptp.OC_FUJI_GET_POSTVIEW, null, null, null);
        if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_FUJI_GET_POSTVIEW, r.code);
        return r.data;
    }

    public static List<Long> parseU32Array(byte[] d) {
        List<Long> out = new ArrayList<>();
        if (d == null || d.length < 4) return out;
        long n = Ptp.u32(d, 0);
        if (n < 0 || n > 200000 || 4 + n * 4 > d.length) return out;
        for (int i = 0; i < n; i++) out.add(Ptp.u32(d, 4 + 4 * i));
        return out;
    }

    private static void sleep(long ms) throws IOException {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("已取消");
        }
    }

    static byte[] utf16(String s) {
        return s.getBytes(StandardCharsets.UTF_16LE);
    }
}
