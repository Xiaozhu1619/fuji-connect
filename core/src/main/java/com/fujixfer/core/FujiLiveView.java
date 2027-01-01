package com.fujixfer.core;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

/**
 * A Wi-Fi live-view excursion on an existing XApp session, with the remote controls XApp uses while
 * the view is open: the 0x902B property descriptors, the 0xD212 state table, SetDevicePropValue, the
 * Step* calls, the shutter (InitiateCapture), tap-to-focus (LockS1Lock with the AF grid cell) and
 * GetPostview.
 *
 * The camera exposes its event (55741) and live-view (55742) sockets for the whole
 * session: XApp connects them after the first InitiateOpenCapture and keeps them
 * open when returning to the gallery, reusing them for every following live view.
 * Closing them when stopping made a second live view fail on the camera.
 */
public final class FujiLiveView {
    /** Events on the 55741 socket (PTP event containers). */
    public static final int EVENT_POSTVIEW_READY = 0xC001;
    public static final int EVENT_CAPTURE_START = 0xC004;
    public static final int EVENT_AF_CAPTURE = 0xC005;
    /** Capture finished (XAPP_PROTOCOLLO.md). */
    public static final int EVENT_CAPTURE_COMPLETE = 0x400D;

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
    /** Remote property descriptors parsed from the 0x902B answer sent on entering live view. */
    private volatile Map<Integer, FujiRemote.Prop> descriptors = Collections.emptyMap();
    /** Last remote parameter snapshot: descriptors plus the values read from the camera. */
    private volatile Map<Integer, FujiRemote.Prop> props = Collections.emptyMap();
    private long apertureMin, apertureMax;
    /** Last seen 0xD212 state table entries. */
    private final Map<Integer, Long> state = new java.util.concurrent.ConcurrentHashMap<>();
    /** InitiateOpenCapture succeeded and the side sockets are up: remote calls are accepted. */
    private volatile boolean live;
    /** Set by the event reader for the events the controls wait on. */
    private volatile boolean captureDone, postReady, afDone;
    /** True between LockS1Lock and UnlockS1Lock: S1 is held. */
    private volatile boolean focusLocked;
    private volatile boolean movieMode;
    private volatile long movieTid = -1;
    private boolean restorePhoto;
    private volatile boolean stateLogged;

    FujiLiveView(PtpSession session, FujiTcpLink link, int eventPort, int streamPort) {
        this.session = session;
        this.link = link;
        this.eventPort = eventPort;
        this.streamPort = streamPort;
    }

    /** Arm the next run before the caller exposes this channel to the UI's stop action. */
    void prepare() {
        if (!closed) stopped = false;
    }

    /** Only asks the running loop to stop. Side sockets stay open for the next live view. */
    public void stop() {
        stopped = true;
    }

    /** Closes the side sockets for good; called when the PTP session/link goes away. */
    void close() {
        closed = true;
        stopped = true;
        live = false;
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

    private static String hex(byte[] b) {
        if (b == null) return "null";
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) {
            s.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
        }
        return s.toString();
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
                int rc = e.getResponseCode();
                if (rc == Ptp.RC_GENERAL_ERROR && i < 2) {
                    session.fujiWifi().pollEvents();
                } else if (rc != Ptp.RC_DEVICE_BUSY || i >= 5) throw e;
                delay();
            }
        }
    }

    private void enterRemote() throws IOException {
        long before = link.commandBytes();
        try {
            mode(FujiWifi.DPC_CAMERA_STATE, FujiWifi.STATE_REMOTE_ACCESS);
        } catch (java.net.SocketTimeoutException timeout) {
            // X-T5 occasionally omits the first DF00 reply after an EXIF read. A fresh
            // D212 must reply with its own transaction ID before a single retry is safe.
            if (closed || link.commandBytes() != before) throw timeout;
            trace("DF00 未应答，检查事件通道");
            if (!session.fujiWifi().pollEvents()) throw timeout;
            if (!stopped) mode(FujiWifi.DPC_CAMERA_STATE, FujiWifi.STATE_REMOTE_ACCESS);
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
        if (closed) { close(s); throw new IOException("图传已关闭"); }
        s.setSoTimeout(0);
        eventsAlive = true;
        trace("事件端口 " + eventPort + " 已打开");
        Thread reader = new Thread(() -> {
            try {
                // PTP event containers: u32 length, u16 type (4 = event), u16 code, u32 transaction, params.
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1024));
                while (true) {
                    int len = Integer.reverseBytes(in.readInt());
                    if (len < Ptp.HEADER_SIZE || len > 0xFF00) throw new IOException("事件帧长度异常：" + len);
                    byte[] rest = new byte[Ptp.HEADER_SIZE - 4];
                    in.readFully(rest);
                    int code = Ptp.u16(rest, 2);
                    int left = len - Ptp.HEADER_SIZE;
                    while (left > 0) {
                        long skipped = in.skip(left);
                        if (skipped > 0) { left -= (int) skipped; continue; }
                        if (in.read() < 0) throw new IOException("事件流结束");
                        left--;
                    }
                    if (code == EVENT_CAPTURE_COMPLETE) captureDone = true;
                    else if (code == EVENT_POSTVIEW_READY) postReady = true;
                    else if (code == EVENT_AF_CAPTURE) afDone = true;
                    trace("事件 0x" + Integer.toHexString(code).toUpperCase());
                }
            } catch (IOException malformed) {
                // Not PTP event containers: keep draining so the camera never blocks on a full socket.
                try {
                    byte[] buffer = new byte[4096];
                    InputStream in = s.getInputStream();
                    while (in.read(buffer) >= 0) { /* drain events */ }
                } catch (IOException ignored) { /* closing the socket ends the read */ }
            } finally { if (events == s) eventsAlive = false; }
        }, "fuji-live-events");
        reader.setDaemon(true);
        reader.start();
    }

    private DataInputStream streamInput() throws IOException {
        Socket current = frames;
        if (current != null && !current.isClosed() && framesIn != null) return framesIn;
        current = open(streamPort);
        frames = current;
        if (closed) { close(current); throw new IOException("图传已关闭"); }
        framesIn = new DataInputStream(new BufferedInputStream(current.getInputStream(), 131072));
        trace("画面端口 " + streamPort + " 已打开");
        return framesIn;
    }

    public void run(Consumer<byte[]> display) throws IOException {
        if (closed) throw new IOException("图传已关闭");
        if (stopped) return;
        long capture = -1;
        boolean changed = false;
        live = false;
        captureDone = postReady = afDone = false;
        descriptors = Collections.emptyMap();
        props = Collections.emptyMap();
        apertureMin = 0;
        apertureMax = Long.MAX_VALUE;
        state.clear();
        stateLogged = false;
        focusLocked = false;
        movieMode = restorePhoto = false;
        movieTid = -1;
        try {
            trace("进入图传");
            session.fujiWifi().prepareLiveView();
            if (stopped) return;
            enterRemote();
            if (stopped) return;
            mode(FujiWifi.DPC_CLIENT_STATE, 22);
            changed = true;
            if (stopped) return;
            PtpSession.Response echo = session.transact(Ptp.OC_GET_DEVICE_PROP_VALUE, new long[]{0xDF2A}, null);
            if (echo.code == Ptp.RC_OK && echo.data != null && echo.data.length > 0)
                session.transact(Ptp.OC_SET_DEVICE_PROP_VALUE, new long[]{0xDF2A}, echo.data, null);
            // libfuji: fuji_get_property_descriptors right before opening the remote capture.
            // The answer lists every property with its allowed values; keep it for the controls.
            PtpSession.Response list = session.transact(Ptp.OC_FUJI_GET_DEVICE_INFO, null, null);
            if (list.code == Ptp.RC_OK && list.data != null && list.data.length > 0) {
                trace("902B 描述符 " + hex(list.data));
                descriptors = FujiRemote.parseDescriptors(list.data);
                // On X-H2 the D212 entry can be 8 in still mode. Read the descriptor itself.
                FujiRemote.Prop mode = descriptors.get(FujiRemote.PROP_CAPTURE_MODE);
                movieMode = mode != null && mode.current == 1;
                trace("902B 解析出 " + descriptors.size() + " 项");
            }
            long tid = session.nextTransactionId();
            int rc;
            link.expectSlowReply(30_000, () -> trace("等待相机启动图传"));
            try {
                rc = session.call(Ptp.OC_INITIATE_OPEN_CAPTURE, 0, 0);
            } finally {
                link.endSlowReply();
            }
            if (rc != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_INITIATE_OPEN_CAPTURE, rc);
            capture = tid;
            session.fujiWifi().pollEvents();
            sleep(50);
            ensureEvents();
            live = true;
            int failures = 0;
            int framesSeen = 0;
            while (!stopped) {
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
                    // streamInput() may just have opened this socket. Discard the failed
                    // stream itself so that the retry always makes a new connection.
                    close(frames);
                    frames = null;
                    framesIn = null;
                    if (stopped) break;
                    trace("画面流读取失败（第 " + (failures + 1) + " 次）：" + e);
                    if (++failures >= 2) throw e;
                }
            }
            trace("图传结束：收到 " + framesSeen + " 帧");
        } catch (IOException e) {
            if (!changed && !(e instanceof PtpResponseException) && !closed) throw new RestoreFailed(e);
            // A rejected DF01=22 leaves the gallery active. Do not send a spurious
            // DF01=20 or close the persistent event socket in that case.
            if (!stopped) throw e;
        } finally {
            live = false;
            if (focusLocked) {
                try { unlockFocus(); } catch (IOException ignored) { /* leaving live view anyway */ }
            }
            if (changed && !closed) {
                try {
                    if (capture >= 0) {
                        finishMovie();
                        session.fujiWifi().pollEvents();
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

    // ------------------------------------------------------------------ remote controls

    /** True while live view is open and the side sockets are up: remote commands are accepted. */
    public boolean isLive() {
        return live && !stopped && !closed;
    }

    private void requireLive() throws IOException {
        if (!isLive()) throw new IOException("图传尚未就绪");
    }

    public boolean isMovieMode() { return movieMode; }
    public boolean isRecording() { return movieTid >= 0 && !captureDone; }

    /** D246 changes the whole set of available properties. Do not reuse the photo ISO in video. */
    private int wireCode(int code) {
        return movieMode && code == FujiRemote.PROP_ISO ? FujiRemote.PROP_MOVIE_ISO : code;
    }

    private void writeCaptureMode(boolean movie) throws IOException {
        for (int i = 0; ; i++) {
            int rc = session.transact(Ptp.OC_SET_DEVICE_PROP_VALUE, new long[]{FujiRemote.PROP_CAPTURE_MODE},
                    new byte[]{(byte) (movie ? 1 : 0)}, null).code;
            if (rc == Ptp.RC_OK || rc == Ptp.OC_SET_DEVICE_PROP_VALUE) return;
            if (rc != Ptp.RC_DEVICE_BUSY || i >= 3)
                throw new PtpResponseException(Ptp.OC_SET_DEVICE_PROP_VALUE, rc);
            delay();
        }
    }

    public synchronized void setMovieMode(boolean movie) throws IOException {
        requireLive();
        if (isRecording()) throw new IOException("请先停止录像");
        if (movie == movieMode) return;
        FujiRemote.Prop rec = descriptors.get(FujiRemote.PROP_REC_MODE);
        if (!descriptors.containsKey(FujiRemote.PROP_CAPTURE_MODE) || (movie && rec != null && rec.current != 1))
            throw new IOException("机身不支持切换录像模式");
        unlockFocus();
        boolean previous = movieMode;
        writeCaptureMode(movie);
        restorePhoto = true;
        try {
            // Some bodies acknowledge 1016 before they publish the new mode in 902B.
            for (int i = 0; i < 20; i++) {
                sleep(100);
                requireLive();
                readState();
                PtpSession.Response r = session.transact(Ptp.OC_FUJI_GET_DEVICE_INFO, null, null);
                if (r.code != Ptp.RC_OK || r.data == null) continue;
                Map<Integer, FujiRemote.Prop> next = FujiRemote.parseDescriptors(r.data);
                FujiRemote.Prop mode = next.get(FujiRemote.PROP_CAPTURE_MODE);
                if (mode == null || mode.current != (movie ? 1 : 0)) continue;
                descriptors = next;
                movieMode = movie;
                restorePhoto = movie;
                state.clear();
                props = Collections.emptyMap();
                break;
            }
            if (movieMode != movie) throw new IOException("相机未确认拍摄模式");
        } catch (IOException e) {
            if (isLive()) {
                writeCaptureMode(previous);
                restorePhoto = previous;
            }
            throw e;
        }
        loadProps();
    }

    public synchronized void startMovie() throws IOException {
        requireLive();
        if (!movieMode || isRecording()) throw new IOException("无法开始录像");
        unlockFocus();
        captureDone = false;
        link.expectSlowReply(20_000, () -> trace("等待开始录像"));
        try {
            synchronized (session) {
                requireLive();
                long tid = session.nextTransactionId();
                int rc = session.call(Ptp.OC_FUJI_START_MOVIE, 0, 0);
                if (rc != Ptp.RC_OK && rc != Ptp.OC_FUJI_START_MOVIE)
                    throw new PtpResponseException(Ptp.OC_FUJI_START_MOVIE, rc);
                movieTid = tid;
                trace("开始录像 tid=" + tid);
            }
        } finally {
            link.endSlowReply();
        }
    }

    /** TerminateMovieCapture takes the 9020 transaction ID, never the open capture ID. */
    public synchronized void stopMovie() throws IOException {
        if (!isRecording()) return;
        unlockFocus();
        link.expectSlowReply(20_000, () -> trace("等待停止录像"));
        try {
            int rc = session.call(Ptp.OC_FUJI_STOP_MOVIE, movieTid);
            if (rc != Ptp.RC_OK && rc != Ptp.OC_FUJI_STOP_MOVIE)
                throw new PtpResponseException(Ptp.OC_FUJI_STOP_MOVIE, rc);
            movieTid = -1;
            for (int i = 0; i < 200 && !captureDone && eventsAlive && !closed; i++) sleep(50);
            trace("停止录像，写入完成事件=" + captureDone);
        } finally {
            link.endSlowReply();
        }
    }

    // Serialize exit with a mode change or start command that was already on the wire.
    private synchronized void finishMovie() throws IOException {
        stopMovie();
        if (restorePhoto) writeCaptureMode(false);
    }

    /**
     * Reads the 0xD212 state table (u16 count, then {u16 code, u32 value}) into {@link #state} and
     * returns the entries of this answer. XApp polls it for every property value while in remote mode.
     */
    public Map<Integer, Long> readState() throws IOException {
        requireLive();
        byte[] d;
        try { d = session.getPropValue(FujiRemote.STATE_TABLE); }
        catch (PtpResponseException e) { return Collections.emptyMap(); }
        Map<Integer, Long> table = FujiRemote.parseState(d);
        state.putAll(table);
        return table;
    }

    /**
     * Reads the remote parameters ({@link FujiRemote#PARAMS}): allowed values from the 0x902B
     * descriptor list captured on entering live view; current values from the 0xD212 state table
     * (the descriptor carries one too), falling back to GetDevicePropValue. A property the body does
     * not expose is skipped; one unreadable value stays -1.
     */
    public Map<Integer, FujiRemote.Prop> loadProps() throws IOException {
        requireLive();
        Map<Integer, FujiRemote.Prop> desc = descriptors;
        Map<Integer, Long> table = Collections.emptyMap();
        try {
            byte[] d = session.getPropValue(FujiRemote.STATE_TABLE);
            if (!stateLogged) { stateLogged = true; trace("D212 状态 " + hex(d)); }
            table = FujiRemote.parseState(d);
            state.putAll(table);
        } catch (PtpResponseException e) {
            trace("D212 拒绝 0x" + Integer.toHexString(e.getResponseCode()));
        }
        StringBuilder summary = new StringBuilder("参数");
        Map<Integer, FujiRemote.Prop> out = new LinkedHashMap<>();
        for (int code : FujiRemote.PARAMS) {
            int wire = wireCode(code);
            FujiRemote.Prop base = desc.get(wire);
            int type = base != null && base.type != 0 ? base.type : FujiRemote.defaultType(code);
            Long sv = table.get(wire);
            long cur = sv != null ? FujiRemote.normalize(type, sv) : -1;
            if (cur < 0 && base != null && base.current >= 0) cur = FujiRemote.normalize(type, base.current);
            if (cur < 0) cur = readProp(code, -1);
            if (base == null) {
                if (cur < 0) { summary.append(String.format(Locale.US, " %04X:无", code)); continue; }
                base = new FujiRemote.Prop(code, type, 0, -1, cur, new long[0]);
            } else {
                base = base.withCurrent(cur);
            }
            if (code == FujiRemote.PROP_APERTURE) base = base.withValues(lensStops(base));
            out.put(code, base);
            summary.append(String.format(Locale.US, " %04X:t%d rw%d cur=%d v=%d", code, base.type, base.flags,
                    base.current, base.values.length));
        }
        trace(summary.toString());
        for (Map.Entry<Integer, FujiRemote.Prop> e : out.entrySet()) {
            FujiRemote.Prop p = e.getValue();
            if (p.values.length > 0 && p.values.length <= 128)
                trace(String.format(Locale.US, "0x%04X 可选项 %s", p.code, Arrays.toString(p.values)));
        }
        props = out;
        return out;
    }

    private FujiRemote.Prop descriptor(int code) throws IOException {
        requireLive();
        PtpSession.Response r = session.transact(Ptp.OC_GET_DEVICE_PROP_DESC, new long[]{code}, null);
        return r.code == Ptp.RC_OK ? FujiRemote.singleDescriptor(code, r.data) : null;
    }

    private long[] lensStops(FujiRemote.Prop aperture) throws IOException {
        FujiRemote.Prop lens = descriptors.get(FujiRemote.LENS_F_NUMBERS);
        long[] stops = FujiRemote.apertureList(lens == null ? null : lens.values, aperture.current);
        if (stops.length == 0) {
            requireLive();
            try {
                byte[] data = session.getPropValue(FujiRemote.LENS_F_NUMBERS);
                stops = FujiRemote.apertureList(FujiRemote.lensNumbers(data), aperture.current);
            } catch (PtpResponseException unsupported) { /* older body */ }
        }
        if (stops.length == 0) {
            FujiRemote.Prop liveDesc = descriptor(FujiRemote.PROP_APERTURE);
            stops = FujiRemote.apertureList(liveDesc == null ? null : liveDesc.values, aperture.current);
        }
        if (stops.length == 0) {
            FujiRemote.Prop advertised = descriptors.get(FujiRemote.PROP_APERTURE);
            if (advertised != null) stops = FujiRemote.apertureList(advertised.values, aperture.current);
        }
        return stops;
    }

    /** Zoom lenses can change maximum aperture between visits to the dial. */
    public void refreshLens() throws IOException {
        requireLive();
        FujiRemote.Prop aperture = props.get(FujiRemote.PROP_APERTURE);
        if (aperture == null) return;
        long current = readCurrent(aperture.code, aperture.type);
        if (current < 50 || current >= 10000) return;
        long[] stops = lensStops(aperture.withCurrent(current));
        if (!Arrays.equals(stops, aperture.values) || current < apertureMin || current > apertureMax) {
            apertureMin = 0;
            apertureMax = Long.MAX_VALUE;
        }
        Map<Integer, FujiRemote.Prop> next = new LinkedHashMap<>(props);
        next.put(aperture.code, aperture.withCurrent(current).withValues(stops));
        props = next;
    }

    /** Same scale for the UI and the Step* worker, including limits discovered on older bodies. */
    public long[] dialValues(int code) {
        FujiRemote.Prop p = props.get(code);
        if (p == null) return new long[0];
        long[] values = FujiRemote.dialValues(code, p.values);
        if (code != FujiRemote.PROP_APERTURE) return values;
        if (p.current < 50 || p.current >= 10000) return new long[0];
        return java.util.stream.LongStream.concat(Arrays.stream(values), java.util.stream.LongStream.of(p.current))
                .filter(v -> v >= apertureMin && v <= apertureMax).distinct().sorted().toArray();
    }

    public Map<Integer, FujiRemote.Prop> properties() { return Collections.unmodifiableMap(props); }

    /**
     * Fresh values of the remote parameters from the 0xD212 state table (GetDevicePropValue for any
     * property missing there), updating {@link #props}. Used after step and after dial drags.
     */
    public Map<Integer, Long> refreshValues() throws IOException {
        requireLive();
        Map<Integer, Long> table;
        try { table = FujiRemote.parseState(session.getPropValue(FujiRemote.STATE_TABLE)); }
        catch (PtpResponseException e) { table = Collections.emptyMap(); }
        state.putAll(table);
        Map<Integer, Long> out = new LinkedHashMap<>();
        Map<Integer, FujiRemote.Prop> next = new LinkedHashMap<>(props);
        for (int code : FujiRemote.PARAMS) {
            FujiRemote.Prop p = next.get(code);
            if (p == null) continue;
            int type = p.type != 0 ? p.type : FujiRemote.defaultType(code);
            Long sv = table.get(wireCode(code));
            long cur = sv != null ? FujiRemote.normalize(type, sv) : -1;
            if (cur < 0) cur = readProp(code, -1);
            if (cur >= 0) {
                if (code == FujiRemote.PROP_APERTURE && cur >= 50 && cur < 10000) {
                    // A zoom or lens change can open up a previously blocked stop.
                    if (cur < apertureMin || cur > apertureMax) {
                        apertureMin = 0;
                        apertureMax = Long.MAX_VALUE;
                    }
                }
                next.put(code, p.withCurrent(cur));
                out.put(code, cur);
            }
        }
        props = next;
        return out;
    }

    /** Current value of one remote property (GetDevicePropValue), or -1 when the body has none. */
    public long readValue(int code) throws IOException {
        requireLive();
        return readProp(code, -1);
    }

    private long readProp(int code, long fallback) throws IOException {
        byte[] d;
        try { d = session.getPropValue(wireCode(code)); }
        catch (PtpResponseException e) { return fallback; }
        long v = PtpSession.parsePropInt(d);
        return v >= 0 ? v : fallback;
    }

    /**
     * SetDevicePropValue for a remote property. Releases S1 first like XApp does before any other
     * command. The data width follows the descriptor type (1, 2 or 4 bytes; the per-property default
     * without a descriptor). Refreshes the value from the 0xD212 state table afterwards, since the
     * body may round it to its own steps, and returns the value now in use.
     */
    public long setProp(int code, long value) throws IOException {
        requireLive();
        unlockFocus();
        // XApp (a5 / r4 / i3): shutter, aperture and exposure bias are never written with 1016.
        // They are moved with the Step* command one notch at a time until the value matches.
        if (FujiRemote.stepOpcode(code) != 0) return stepTo(code, value);
        int wire = wireCode(code);
        FujiRemote.Prop p = props.get(code);
        int type = p != null && p.type != 0 ? p.type : FujiRemote.defaultType(code);
        int width = FujiRemote.widthOf(type);
        if (width == 0) width = 4;
        long norm = FujiRemote.normalize(type, value);
        byte[] data = new byte[width];
        for (int i = 0; i < width; i++) data[i] = (byte) (norm >>> (8 * i));
        for (int i = 0; ; i++) {
            try {
                PtpSession.Response r = session.transact(Ptp.OC_SET_DEVICE_PROP_VALUE, new long[]{wire}, data, null);
                if (r.code == Ptp.RC_OK) break;
                if (r.code != Ptp.RC_DEVICE_BUSY || i >= 3) throw new PtpResponseException(Ptp.OC_SET_DEVICE_PROP_VALUE, r.code);
                delay();
            } catch (PtpResponseException e) {
                if (e.getResponseCode() != Ptp.RC_DEVICE_BUSY || i >= 3) throw e;
                delay();
            }
        }
        trace(String.format(Locale.US, "1016 %04X=%d（%d 字节）", wire, norm, width));
        long now = -1;
        for (int i = 0; i < 4; i++) {
            try {
                Map<Integer, Long> table = FujiRemote.parseState(session.getPropValue(FujiRemote.STATE_TABLE));
                state.putAll(table);
                Long v = table.get(wire);
                if (v != null) {
                    now = FujiRemote.normalize(type, v);
                    if (now == norm) break;
                }
            } catch (PtpResponseException e) { break; }
            sleep(80);
        }
        if (now < 0) now = readProp(code, -1);
        if (now < 0) throw new IOException("无法确认相机设置");
        Map<Integer, FujiRemote.Prop> next = new LinkedHashMap<>(props);
        next.put(code, p != null ? p.withCurrent(now)
                : new FujiRemote.Prop(code, type, 1, -1, now, new long[0]));
        props = next;
        return now;
    }

    /**
     * Moves a stepped parameter (shutter, aperture, exposure bias) to {@code target} the way XApp's
     * step worker does: read the current value, find its notch in the current dial table
     * ({@link FujiRemote#dialValues}), then send Step* (0x902C/0x902D/0x902E, 1 = up, 0 = down) one
     * notch at a time, polling 0xD212 after each call, until the camera reports the target notch.
     * Stops when the body stops moving (lens or shutter limit) and returns the value in use.
     */
    public long stepTo(int code, long target) throws IOException {
        return stepTo(code, target, () -> false);
    }

    public long stepTo(int code, long target, BooleanSupplier superseded) throws IOException {
        requireLive();
        int opcode = FujiRemote.stepOpcode(code);
        long[] values = dialValues(code);
        if (opcode == 0 || values == null || values.length == 0) throw new IOException("该参数不能步进");
        FujiRemote.Prop p = props.get(code);
        int type = p != null && p.type != 0 ? p.type : FujiRemote.defaultType(code);
        int targetIndex = FujiRemote.dialIndexOf(code, target, values);
        long cur = readCurrent(code, type);
        if (cur < 0) throw new IOException("读不到当前参数值");
        trace(String.format(Locale.US, "步进 %04X 目标 %d（第 %d 档）当前 %d", code, target, targetIndex, cur));
        long start = System.currentTimeMillis();
        for (int n = 0; n < values.length && System.currentTimeMillis() - start < 10_000; n++) {
            if (superseded.getAsBoolean()) break;
            requireLive();
            int index = FujiRemote.dialIndexOf(code, cur, values);
            if (index == targetIndex) break;
            boolean up = targetIndex > index;
            step(opcode, up);
            long before = cur;
            boolean confirmed = false;
            for (int i = 0; i < 5; i++) {
                if (i > 0) sleep(80);
                long v = readCurrent(code, type);
                if (v == before) confirmed = true;
                if (v >= 0 && v != before) { cur = v; break; }
            }
            trace(String.format(Locale.US, "步进 %04X %s %d -> %d", code, up ? "up" : "down", before, cur));
            if (cur == before) {
                if (!confirmed) throw new IOException("未能确认步进结果");
                if (code == FujiRemote.PROP_APERTURE && !superseded.getAsBoolean()) {
                    if (up) apertureMax = cur;
                    else apertureMin = cur;
                }
                break;
            }
            // A sparse/rounded table must never make the camera oscillate across a target.
            int reached = FujiRemote.dialIndexOf(code, cur, values);
            if (up ? reached >= targetIndex : reached <= targetIndex) break;
        }
        Map<Integer, FujiRemote.Prop> next = new LinkedHashMap<>(props);
        next.put(code, p != null ? p.withCurrent(cur)
                : new FujiRemote.Prop(code, type, 1, -1, cur, values));
        props = next;
        return cur;
    }

    /** Current value of a property from a fresh 0xD212 read, falling back to GetDevicePropValue. */
    private long readCurrent(int code, int type) throws IOException {
        try {
            Long v = readState().get(code);
            if (v != null) return FujiRemote.normalize(type, v);
        } catch (PtpResponseException ignored) { /* fall back to 1015 */ }
        return readProp(code, -1);
    }

    /**
     * One step on the camera dial (StepShutterSpeed 0x902C, StepFnumber 0x902D, StepExposureBias
     * 0x902E; see {@link FujiRemote#stepOpcode}): param 1 = up, 0 = down. The camera picks the next
     * value: read it back with {@link #refreshValues}.
     */
    public void step(int opcode, boolean up) throws IOException {
        requireLive();
        unlockFocus();
        for (int i = 0; ; i++) {
            int rc = session.call(opcode, up ? 1 : 0);
            if (rc == Ptp.RC_OK) return;
            if (rc != Ptp.RC_DEVICE_BUSY || i >= 3) throw new PtpResponseException(opcode, rc);
            delay();
        }
    }

    /** Shutter release: InitiateCapture {0, 0}, as libfuji's fuji_capture. Returns the PTP response code. */
    public int capture() throws IOException {
        requireLive();
        if (movieMode) throw new IOException("录像模式不能拍照");
        link.expectSlowReply(20_000, () -> trace("等待快门应答"));
        try {
            for (int i = 0; ; i++) {
                int rc = session.call(Ptp.OC_INITIATE_CAPTURE, 0, 0);
                if (rc != Ptp.RC_DEVICE_BUSY || i >= 4) return rc;
                delay();
            }
        } finally {
            link.endSlowReply();
        }
    }

    /** Arms {@link #awaitCaptureReady}: forgets events seen so far. */
    public void resetCaptureSignal() {
        captureDone = postReady = false;
    }

    /**
     * Waits until the camera announces the postview (0xC001) or the end of the shot (0x400D).
     * Returns true when the postview is ready; false on timeout or when live view ends.
     */
    public boolean awaitCaptureReady(long timeoutMs) throws IOException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (true) {
            if (postReady) return true;
            if (captureDone) return false;
            if (!isLive()) return false;
            long left = end - System.currentTimeMillis();
            if (left <= 0) return false;
            sleep(Math.min(40, left));
        }
    }

    /** GetPostview: the JPEG of the shot just taken, or null when the body has none ready. */
    public byte[] postview() throws IOException {
        requireLive();
        PtpSession.Response r = session.transact(Ptp.OC_FUJI_GET_POSTVIEW, null, null);
        if (r.code != Ptp.RC_OK || r.data == null || r.data.length == 0) return null;
        return jpegFrom(r.data, 0, r.data.length);
    }

    /**
     * Tap-to-focus on the AF grid: x 1..13 (left to right), y 1..9 (top to bottom), as the remote
     * app maps a tap on the live picture. Releases a previous lock, then LockS1Lock with
     * (0xD17C & 0xFFFF0000 | x << 8 | y), 0x03020000 when the body did not report 0xD17C.
     * Waits up to {@code waitMs} for the camera's AFCAPTURE event (0xC005) or D209 becoming non-zero.
     * The lock stays held until the next {@link #unlockFocus()} (new tap, parameter change, exit).
     */
    public boolean focusAt(int x, int y, long waitMs) throws IOException {
        requireLive();
        unlockFocus();
        long area = -1;
        try {
            Long v = readState().get(FujiRemote.STATE_S1_AREA);
            if (v != null) area = v;
        } catch (PtpResponseException ignored) { /* fall through to the cached value */ }
        if (area < 0) {
            Long v = state.get(FujiRemote.STATE_S1_AREA);
            if (v != null) area = v;
        }
        long high = area >= 0 ? area & 0xFFFF0000L : FujiRemote.LOCK_S1_BASE;
        long param = high | ((long) (x & 0xFF) << 8) | (y & 0xFF);
        afDone = false;
        int rc = session.call(Ptp.OC_FUJI_LOCK_S1, param);
        trace(String.format(Locale.US, "对焦 (%d,%d) 参数 0x%08X -> 0x%X", x, y, param, rc));
        if (rc != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_FUJI_LOCK_S1, rc);
        focusLocked = true;
        return awaitAfResult(waitMs);
    }

    private boolean awaitAfResult(long waitMs) throws IOException {
        long end = System.currentTimeMillis() + waitMs;
        int tick = 0;
        while (true) {
            if (afDone) return true;
            if (!isLive()) return false;
            long left = end - System.currentTimeMillis();
            if (left <= 0) return afDone;
            sleep(Math.min(40, left));
            if ((++tick % 3) == 0) {
                try {
                    Long s = readState().get(FujiRemote.STATE_S1_STATUS);
                    if (s != null && s != 0) return true;
                } catch (PtpResponseException ignored) { /* keep waiting for the event */ }
            }
        }
    }

    /** Releases the S1/AF lock (UnlockS1Lock 0x9027) if held; waits briefly for D209 to fall to 0. */
    public void unlockFocus() throws IOException {
        if (!focusLocked) return;
        focusLocked = false;
        int rc = session.call(Ptp.OC_FUJI_UNLOCK_S1);
        if (rc != Ptp.RC_OK) {
            trace("UnlockS1Lock -> 0x" + Integer.toHexString(rc));
            return;
        }
        for (int i = 0; i < 5; i++) {
            try {
                Long s = readState().get(FujiRemote.STATE_S1_STATUS);
                if (s == null || s == 0) return;
            } catch (IOException e) { return; }
            sleep(60);
        }
    }

    /** True when S1 is held by the last {@link #focusAt}. */
    public boolean isFocusLocked() {
        return focusLocked;
    }

    /** Cancels a running shot (long exposure, self-timer): CancelInitiateCapture 0x9030. */
    public int cancelCapture() throws IOException {
        requireLive();
        return session.call(Ptp.OC_FUJI_CANCEL_CAPTURE);
    }

    static byte[] readFrame(DataInputStream in) throws IOException {
        int size = Integer.reverseBytes(in.readInt());
        if (size < 4 || size > 16 * 1024 * 1024) throw new IOException("图传帧长度异常：" + size);
        byte[] data = new byte[size - 4];
        in.readFully(data);
        return jpegFrom(data, 0, data.length);
    }

    /** The first JPEG (SOI FF D8 FF) inside the buffer, or null. */
    static byte[] jpegFrom(byte[] data, int from, int to) {
        for (int i = from; i + 2 < to; i++) {
            if (data[i] == (byte) 0xff && data[i + 1] == (byte) 0xd8 && data[i + 2] == (byte) 0xff)
                return i == 0 && to == data.length ? data : Arrays.copyOfRange(data, i, to);
        }
        return null;
    }
}
