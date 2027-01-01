package com.fujixfer.core;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.util.Arrays;
import java.util.function.Consumer;

/** A single Wi-Fi live-view excursion on an existing XApp session. No shutter commands. */
public final class FujiLiveView {
    public static final class RestoreFailed extends IOException {
        RestoreFailed(IOException cause) { super("图传退出后无法恢复相册", cause); }
    }

    private final PtpSession session;
    private final FujiTcpLink link;
    private final int eventPort, streamPort;
    private volatile Socket events, frames;
    private volatile boolean stopped;

    FujiLiveView(PtpSession session, FujiTcpLink link, int eventPort, int streamPort) {
        this.session = session;
        this.link = link;
        this.eventPort = eventPort;
        this.streamPort = streamPort;
    }

    /** Only interrupt the side channels. The caller of run owns all PTP commands, including recovery. */
    public void stop() {
        stopped = true;
        close(frames);
        close(events);
    }

    private static void close(Socket s) {
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    private static void delay() throws IOException {
        try { Thread.sleep(150); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
    }

    private void mode(int prop, int value) throws IOException {
        for (int i = 0; ; i++) {
            try { session.setProp16(prop, value); return; }
            catch (PtpResponseException e) {
                if (e.getResponseCode() != Ptp.RC_DEVICE_BUSY || i >= 5) throw e;
                delay();
            }
        }
    }

    private Socket open(int port) throws IOException {
        for (int i = 0; !stopped; i++) {
            try { return link.liveSocket(port); }
            catch (IOException e) {
                if (i >= 4) throw e;
                delay();
            }
        }
        throw new IOException("已退出图传");
    }

    public void run(Consumer<byte[]> display) throws IOException {
        if (stopped) return;
        long capture = -1;
        boolean changed = false;
        try {
            mode(FujiWifi.DPC_CAMERA_STATE, FujiWifi.STATE_REMOTE_ACCESS);
            changed = true;
            mode(FujiWifi.DPC_CLIENT_STATE, 22);
            if (stopped) return;
            PtpSession.Response echo = session.transact(Ptp.OC_GET_DEVICE_PROP_VALUE, new long[]{0xDF2A}, null);
            if (echo.code == Ptp.RC_OK && echo.data != null && echo.data.length > 0)
                session.transact(Ptp.OC_SET_DEVICE_PROP_VALUE, new long[]{0xDF2A}, echo.data, null);
            session.call(0x902B);
            long tid = session.nextTransactionId();
            int rc = session.call(Ptp.OC_INITIATE_OPEN_CAPTURE, 0, 0);
            if (rc != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_INITIATE_OPEN_CAPTURE, rc);
            capture = tid;
            session.fujiWifi().pollEvents();
            events = open(eventPort);
            final Socket channel = events;
            channel.setSoTimeout(0);
            Thread reader = new Thread(() -> {
                try {
                    byte[] buffer = new byte[4096];
                    while (!stopped && channel.getInputStream().read(buffer) >= 0) { /* drain events */ }
                } catch (IOException ignored) { /* closing the socket ends the read */ }
            }, "fuji-live-events");
            reader.setDaemon(true);
            reader.start();
            int failures = 0;
            while (!stopped) {
                try {
                    frames = open(streamPort);
                    DataInputStream in = new DataInputStream(new BufferedInputStream(frames.getInputStream(), 131072));
                    int empty = 0;
                    while (!stopped) {
                        byte[] jpeg = readFrame(in);
                        if (jpeg == null) {
                            if (++empty > 32) throw new IOException("未收到 JPEG 画面");
                            continue;
                        }
                        empty = failures = 0;
                        if (!stopped) display.accept(jpeg);
                    }
                } catch (IOException e) {
                    if (!stopped && ++failures >= 2) throw e;
                } finally { close(frames); }
            }
        } catch (IOException e) {
            if (!stopped) throw e;
        } finally {
            close(frames);
            close(events);
            if (changed) {
                try {
                    if (capture >= 0) {
                        for (int i = 0; ; i++) {
                            int rc = session.call(Ptp.OC_TERMINATE_OPEN_CAPTURE, capture);
                            if (rc == Ptp.RC_OK) break;
                            if (rc != Ptp.RC_DEVICE_BUSY || i >= 5)
                                throw new PtpResponseException(Ptp.OC_TERMINATE_OPEN_CAPTURE, rc);
                            delay();
                        }
                    }
                    mode(FujiWifi.DPC_CAMERA_STATE, FujiWifi.STATE_REMOTE_ACCESS);
                    session.fujiWifi().pollEvents();
                    mode(FujiWifi.DPC_CLIENT_STATE, FujiWifi.MODE_REMOTE_IMG_VIEW_XAPP);
                    session.fujiWifi().restoreLiveGallery();
                } catch (IOException e) { throw new RestoreFailed(e); }
            }
        }
    }

    static byte[] readFrame(DataInputStream in) throws IOException {
        int size = Integer.reverseBytes(in.readInt());
        if (size < 4 || size > 16 * 1024 * 1024) throw new IOException("图传帧长度异常：" + size);
        byte[] data = new byte[size - 4];
        in.readFully(data);
        for (int i = 0; i + 2 < data.length; i++) {
            if (data[i] == (byte) 0xff && data[i + 1] == (byte) 0xd8 && data[i + 2] == (byte) 0xff)
                return i == 0 ? data : Arrays.copyOfRange(data, i, data.length);
        }
        return null;
    }
}
