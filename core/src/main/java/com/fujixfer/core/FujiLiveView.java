package com.fujixfer.core;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * A Wi-Fi live-view excursion on an existing XApp session. No shutter commands.
 *
 * The camera exposes its event (55741) and live-view (55742) sockets for the whole
 * session: XApp connects them after the first InitiateOpenCapture and keeps them
 * open when returning to the gallery, reusing them for every following live view.
 * Closing them when stopping made a second live view fail on the camera.
 */
public final class FujiLiveView {
    public static final class RestoreFailed extends IOException {
        RestoreFailed(IOException cause) { super("图传退出后无法恢复相册", cause); }
    }

    private final PtpSession session;
    private final FujiTcpLink link;
    private final int eventPort, streamPort;
    private volatile Socket events, frames;
    private volatile DataInputStream framesIn;
    private volatile boolean eventsAlive;
    private volatile boolean stopped;
    private volatile boolean closed;

    FujiLiveView(PtpSession session, FujiTcpLink link, int eventPort, int streamPort) {
        this.session = session;
        this.link = link;
        this.eventPort = eventPort;
        this.streamPort = streamPort;
    }

    /** Only asks the running loop to stop. Side sockets stay open for the next live view. */
    public void stop() {
        stopped = true;
    }

    /** Closes the side sockets for good; called when the PTP session/link goes away. */
    void close() {
        closed = true;
        stopped = true;
        closeSockets();
    }

    boolean isClosed() {
        return closed;
    }

    private void closeSockets() {
        Socket e = events, f = frames;
        events = null;
        frames = null;
        framesIn = null;
        eventsAlive = false;
        close(e);
        close(f);
    }

    private static void close(Socket s) {
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    private static void trace(String message) {
        Consumer<String> w = PtpSession.wire;
        if (w != null) w.accept("图传： " + message);
    }

    private static void delay() throws IOException {
        sleep(150);
    }

    private static void sleep(long ms) throws IOException {
        try { Thread.sleep(ms); }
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
        IOException last = null;
        for (int i = 0; i < 12 && !stopped && !closed; i++) {
            try { return link.liveSocket(port); }
            catch (IOException e) {
                last = e;
                trace("端口 " + port + " 连接失败（第 " + (i + 1) + " 次）：" + e.getMessage());
                if (i >= 11) throw e;
                delay();
            }
        }
        if (last != null) throw last;
        throw new IOException("已退出图传");
    }

    /** Opens 55741 once and keeps a reader draining camera events for the rest of the session. */
    private void ensureEvents() throws IOException {
        Socket current = events;
        if (current != null && !current.isClosed() && eventsAlive) return;
        close(current);
        events = null;
        eventsAlive = false;
        final Socket s = open(eventPort);
        events = s;
        s.setSoTimeout(0);
        eventsAlive = true;
        trace("事件端口 " + eventPort + " 已打开");
        Thread reader = new Thread(() -> {
            try {
                byte[] buffer = new byte[4096];
                InputStream in = s.getInputStream();
                while (in.read(buffer) >= 0) { /* drain events */ }
            } catch (IOException ignored) { /* closing the socket ends the read */ }
            finally { if (events == s) eventsAlive = false; }
        }, "fuji-live-events");
        reader.setDaemon(true);
        reader.start();
    }

    private DataInputStream streamInput() throws IOException {
        Socket current = frames;
        if (current != null && !current.isClosed() && framesIn != null) return framesIn;
        current = open(streamPort);
        frames = current;
        framesIn = new DataInputStream(new BufferedInputStream(current.getInputStream(), 131072));
        trace("画面端口 " + streamPort + " 已打开");
        return framesIn;
    }

    public void run(Consumer<byte[]> display) throws IOException {
        stopped = false;
        if (closed) throw new IOException("图传已关闭");
        long capture = -1;
        boolean changed = false;
        boolean keepSockets = true;
        try {
            trace("进入图传");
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
            sleep(50);
            ensureEvents();
            int failures = 0;
            int framesSeen = 0;
            while (!stopped) {
                Socket f = frames;
                try {
                    DataInputStream in = streamInput();
                    int empty = 0;
                    while (!stopped) {
                        byte[] jpeg = readFrame(in);
                        if (jpeg == null) {
                            if (++empty > 32) throw new IOException("未收到 JPEG 画面");
                            continue;
                        }
                        empty = failures = 0;
                        if (framesSeen++ == 0) trace("已收到首帧画面（" + jpeg.length + " 字节）");
                        if (!stopped) display.accept(jpeg);
                    }
                } catch (IOException e) {
                    if (stopped) {
                        trace("停止时离开画面流：" + e.getMessage());
                        if (frames == f && f != null) { close(f); frames = null; framesIn = null; }
                        break;
                    }
                    if (frames == f && f != null) { close(f); frames = null; framesIn = null; }
                    trace("画面流读取失败（第 " + (failures + 1) + " 次）：" + e);
                    if (++failures >= 2) throw e;
                }
            }
            trace("图传结束：收到 " + framesSeen + " 帧");
        } catch (IOException e) {
            if (!stopped) {
                keepSockets = false;
                throw e;
            }
        } finally {
            if (!keepSockets) closeSockets();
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
                } catch (IOException e) {
                    closeSockets();
                    throw new RestoreFailed(e);
                }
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
