package com.fujisuper.transfer.core;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;

/**
 * High-level Fujifilm Wi-Fi client aligned with the sequence verified on a real X-H2 (firmware 05.20):
 *  - handshake + OpenSession(1) on one socket;
 *  - y(): poll GetDevicePropValue(0xD212) and wait only when 0xDF00 == 0;
 *  - W(): read 0xDF22/0xDF25/0xDF21/0xDF24 (0xDF24 u16 is the remote version for old/new detection), set 0xDF01 = 20;
 *  - b0(): 0xDF28 echo, D226/D227 = 0, 0x9054/0x9055 (0x10000001), poll 0x9050 until not 0x2019, 0xD22B, 0x9053,
 *          then D226 = 2, D227 = 1 (original-size mode);
 *  - R(): 0xD620 then 0xD621 retrying on 0x2019/0x2002, fallback GetObjectHandles(0x1007)(-1,0,0);
 *  - download: 0x1008 under original-size mode for exact byte size, then 0x101B partial reads with 512-byte
 *    aligned offsets, actual-returned-length advancement, adaptive 1..8 MiB chunk size and 0x2019 retry;
 *  - live view: DF00=6, DF01=22, echo DF2A, 0x902B, InitiateOpenCapture(0,0), D212, then TCP 55741 & 55742;
 *  - shutter: 0x100E then 0xC004 / 0xC001 (fetch 0x9022) / 0x400D events on 55741;
 *  - exit live view: TerminateOpenCapture(tid), DF00=6, D212, DF01=20, b0(false) and refresh handles.
 */
public final class FujiClient {
    public static final int PROP_CAMERA_STATE = 0xDF00;
    public static final int PROP_CLIENT_STATE = 0xDF01;
    public static final int PROP_EVENTS = 0xD212;
    public static final int PROP_OBJECT_COUNT = 0xD222;
    public static final int PROP_COMPRESS_SMALL = 0xD226;
    public static final int PROP_CORRECT_FILE_SIZE = 0xD227;
    public static final int PROP_UNKNOWN_D22B = 0xD22B;
    public static final int PROP_IMPORT_OBJECT_COUNT = 0xD620;
    public static final int PROP_IMPORT_OBJECT_HANDLES = 0xD621;
    /** UINT8 active SD slot on dual-slot bodies (1 or 2); value 1/2 also indicates two card slots (original A0/L(53828)). */
    public static final int PROP_CARD_SLOT = 0xD244;
    /** App-side-only tag bit OR'd into card-2 handles so handles from both cards are globally distinct. Never sent to camera. */
    public static final long SLOT2_HANDLE_FLAG = 0x40000000L;
    public static final int PROP_GET_OBJECT_VERSION = 0xDF22;
    public static final int PROP_REMOTE_VERSION = 0xDF24;
    public static final int PROP_DF25 = 0xDF25;
    public static final int PROP_REMOTE_GET_OBJECT_VERSION = 0xDF24;
    public static final int PROP_IMAGE_GET_VERSION = 0xDF21;
    public static final int PROP_PHOTO_VIEW_EX_VERSION = 0xDF28;
    public static final int PROP_LIVE_ECHO = 0xDF2A;
    public static final int PROP_SHOOT_5012 = 0x5012;
    public static final int PROP_CAMERA_ERROR = 0xD21B;

    public static final int MODE_VIEW_ALL_IMGS = 2;
    public static final int MODE_OLD_REMOTE = 5;
    public static final int MODE_REMOTE_IMG_VIEW = 11;
    public static final int MODE_REMOTE_IMG_VIEW_XAPP = 20;
    public static final int MODE_IMAGE_LIVE_VIEW = 22;
    public static final int STATE_REMOTE_ACCESS = 6;
    public static final long XAPP_PROBE_HANDLE = 0x10000001L;
    public static final int MAX_PARTIAL = 8 * 1024 * 1024;

    public static final int EVENT_PREVIEW_AVAILABLE = 0xC001;
    public static final int EVENT_SHOT_STARTED = 0xC004;
    public static final int EVENT_CAPTURE_COMPLETE = 0x400D;

    public enum State {CLOSED, GALLERY, LIVE}

    public static final class Options {
        public String host = "192.168.0.1";
        public int port = 55740;
        public int eventPort = 55741;
        public int livePort = 55742;
        public String clientName = "FujiSuperTransfer";
        public int totalWaitMs = 45000;
        public int accessWaitMs = 60000;
        public int liveReconnectAttempts = 6;
        // handshake timing knobs (defaults match reference; tests may shorten them)
        public int handshakeTimeoutMs = 20000;
        public int tcpConnectAttempts = 20;
        public int busyHandshakeRetries = 29;
        public int busyHandshakeDelayMs = 500;
    }

    public interface Progress {
        void onStage(String message);
    }

    public interface DownloadListener {
        void onProgress(long done, long total);

        boolean isCancelled();
    }

    public interface LiveListener {
        void onFrame(byte[] jpeg);

        void onState(String message);

        void onReconnecting(String reason);
    }

    public interface CaptureCallback {
        void onResult(boolean ok, String message, byte[] previewJpeg);
    }

    public static final class CancelledException extends IOException {
        private static final long serialVersionUID = 1L;

        public CancelledException() {
            super("已取消");
        }
    }

    public static final class NotInGalleryException extends IOException {
        private static final long serialVersionUID = 1L;

        public NotInGalleryException() {
            super("相机当前不在相册模式");
        }
    }

    private final SocketOpener opener;
    private final Options options;
    private final ReentrantReadWriteLock modeLock = new ReentrantReadWriteLock(true);
    private final Map<Integer, Long> propValues = new ConcurrentHashMap<>();

    private volatile State state = State.CLOSED;
    private FujiTcpLink link;
    private PtpSession ptp;
    private String cameraName = "";
    private boolean oldProtocol;
    private boolean xappMode;
    private int remoteVersionDf24 = -1;
    private int cameraState = -1;
    private int numObjects = -1;
    private boolean realSizesOn;
    private int partialChunkBytes = 1024 * 1024;
    private volatile boolean downloading;
    private volatile boolean userClosed;
    private volatile Progress progress;
    private volatile List<Long> handles = new ArrayList<>();
    private volatile List<DateGroup> dateGroups = new ArrayList<>();

    // dual card slots (slotCount == 2 when 0xD244 reports 1 or 2; guarded by modeLock.writeLock for camera I/O)
    private volatile int slotCount = 1;
    private volatile int activeSlot = 1;
    private volatile int cardFilter = 0; // 0 = 全部, 1 = 卡槽 1, 2 = 卡槽 2 (single-slot cameras always use slot 1)
    private volatile Map<Integer, List<Long>> slotHandles = new HashMap<>();
    private volatile Map<Integer, List<DateGroup>> slotDateGroups = new HashMap<>();
    private final Object handleListLock = new Object();
    // Guarded by modeLock: skip duplicate GetObjectInfo warm-up inside thumbnail() when the same handle's info
    // was already read after the latest slot switch.
    private long slotSwitchSeq;
    private long lastInfoWarmSeq = -1;
    private long lastInfoWarmHandle = -1;
    // Browse mode (original d0.f0(true) / this.S): 0xD226=0, 0xD227=0 -> GetObjectInfo ~56ms instead of ~250ms
    // and far fewer 0x2019 busy stalls. warmHandle mirrors original this.k (last handle sent to GetObjectInfo).
    private boolean browseMode;
    private long warmHandle = -1;
    private long browseInfoCacheHandle = -1;
    private ObjectInfo browseInfoCache;
    private long originalInfoTid = -1;

    // live view
    private volatile boolean liveActive;
    private volatile boolean liveStopping;
    private volatile int liveTid = -1;
    private volatile Socket liveEventSocket;
    private volatile Socket liveStreamSocket;
    private volatile Thread liveEventThread;
    private volatile Thread liveStreamThread;
    private final LinkedBlockingQueue<Integer> liveEvents = new LinkedBlockingQueue<>();
    private final Object captureLock = new Object();
    private volatile LiveListener liveListener;

    public FujiClient(SocketOpener opener, Options options) {
        this.opener = opener;
        this.options = options == null ? new Options() : options;
    }

    // ------------------------------------------------------------------ connection

    public void connect(Progress p) throws IOException {
        modeLock.writeLock().lock();
        try {
            userClosed = false;
            cardFilter = 0;
            this.progress = p;
            closeTransport();
            openTransport();
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    public void ensureGallery(Progress p) throws IOException {
        if (state == State.GALLERY) return;
        modeLock.writeLock().lock();
        try {
            if (state == State.GALLERY) return;
            if (state == State.LIVE) throw new IOException("相机当前在实时画面模式");
            userClosed = false;
            this.progress = p;
            closeTransport();
            openTransport();
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    public State state() {
        return state;
    }

    public boolean isConnected() {
        return state != State.CLOSED;
    }

    public boolean isDownloading() {
        return downloading;
    }

    public String cameraName() {
        return cameraName;
    }

    public boolean isOldProtocol() {
        return oldProtocol;
    }

    public List<Long> handles() {
        return Collections.unmodifiableList(new ArrayList<>(handles));
    }

    public List<DateGroup> dateGroups() {
        return Collections.unmodifiableList(new ArrayList<>(dateGroups));
    }

    public int handleCount() {
        return handles.size();
    }

    private void stage(String message) {
        Progress p = progress;
        if (p != null) {
            try {
                p.onStage(message);
            } catch (RuntimeException ignored) {
            }
        }
        FujiTcpLink.log("stage: " + message);
    }

    private void openTransport() throws IOException {
        state = State.CLOSED;
        realSizesOn = false;
        slotCount = 1;
        activeSlot = 1;
        slotHandles = new HashMap<>();
        slotDateGroups = new HashMap<>();
        slotSwitchSeq++;
        lastInfoWarmSeq = -1;
        lastInfoWarmHandle = -1;
        browseMode = false;
        warmHandle = -1;
        browseInfoCacheHandle = -1;
        browseInfoCache = null;
        propValues.clear();
        stage("正在与相机握手…");
        FujiTcpLink.Options lo = new FujiTcpLink.Options();
        lo.clientName = options.clientName;
        lo.totalWaitMs = options.totalWaitMs;
        lo.handshakeTimeoutMs = options.handshakeTimeoutMs;
        lo.tcpConnectAttempts = options.tcpConnectAttempts;
        lo.busyRetries = options.busyHandshakeRetries;
        lo.busyRetryDelayMs = options.busyHandshakeDelayMs;
        lo.onWaiting = () -> stage("相机还在忙上一次的连接（可能被其它 App 占用），正在等它…");
        lo.onTcpConnected = () -> stage("已连上相机传图端口，正在等相机回应…");
        lo.onReplySlow = () -> stage("相机尚未回应握手：若相机屏幕有连接确认请按 MENU/OK，同时请确认其它 App 已退出");
        FujiTcpLink l = FujiTcpLink.open(opener, options.host, options.port, lo);
        link = l;
        ptp = new PtpSession(l);
        cameraName = l.cameraName();
        FujiTcpLink.log("handshake ok, camera=" + cameraName);
        try {
            stage("正在确认连接…");
            ptp.openSessionOriginal();
            FujiTcpLink.log("openSession ok");
            configureGallery();
            state = State.GALLERY;
            FujiTcpLink.log("gallery ready, handles=" + handles.size() + " old=" + oldProtocol + " xapp=" + xappMode);
        } catch (IOException | RuntimeException e) {
            closeTransport();
            throw e;
        }
    }

    /** Immediate socket teardown (like the reference close(): no blocking CloseSession on a dead pipe). */
    private void closeTransport() {
        liveActive = false;
        closeLiveSockets();
        state = State.CLOSED;
        realSizesOn = false;
        liveTid = -1;
        FujiTcpLink l = link;
        link = null;
        ptp = null;
        if (l != null) l.close();
    }

    public void abortAndClose() {
        userClosed = true;
        liveStopping = true;
        liveActive = false;
        closeLiveSockets();
        FujiTcpLink l = link;
        if (l != null) l.close();
        downloading = false;
        modeLock.writeLock().lock();
        try {
            closeTransport();
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    public void close() {
        if (state == State.LIVE) {
            try {
                stopLiveView();
            } catch (RuntimeException ignored) {
            }
        }
        modeLock.writeLock().lock();
        try {
            userClosed = true;
            downloading = false;
            closeTransport();
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    private void reconnectLocked() throws IOException {
        closeTransport();
        openTransport();
    }

    // ------------------------------------------------------------------ gallery configuration (y / W / b0)

    private Integer readCameraStateFromD212() throws IOException {
        byte[] d = ptp.getPropOrNull(PROP_EVENTS);
        Integer found = null;
        if (d != null && d.length >= 2) {
            int n = Ptp.u16(d, 0);
            for (int i = 0; i < n && 2 + 6 * i + 6 <= d.length; i++) {
                int code = Ptp.u16(d, 2 + 6 * i);
                long val = Ptp.u32(d, 4 + 6 * i);
                propValues.put(code, val);
                if (code == PROP_CAMERA_STATE) {
                    found = (int) val;
                    cameraState = (int) val;
                } else if (code == PROP_OBJECT_COUNT) {
                    numObjects = (int) val;
                }
            }
        }
        return found;
    }

    private void pollEvents() throws IOException {
        readCameraStateFromD212();
    }

    private void configureGallery() throws IOException {
        long start = System.currentTimeMillis();
        long deadline = start + Math.max(15000, options.accessWaitMs);
        boolean told = false;
        Integer st = readCameraStateFromD212();
        while (st != null && st == 0) {
            if (!told) {
                told = true;
                stage("请在相机上按 MENU/OK 键，允许这台手机连接");
            }
            if (System.currentTimeMillis() > deadline) throw new IOException("等待相机确认超时，请重试");
            sleep(300);
            st = readCameraStateFromD212();
        }

        stage("正在打开相册…");
        ptp.getPropOrNull(0xDF22);
        byte[] bDf25 = ptp.getPropOrNull(0xDF25);
        ptp.getPropOrNull(0xDF21);
        byte[] bDf24 = ptp.getPropOrNull(0xDF24);
        int hVer = -1;
        if (bDf24 != null && bDf24.length >= 2) {
            int v = Ptp.u16(bDf24, 0);
            if (v != 0xFFFF) hVer = v;
        }
        remoteVersionDf24 = hVer;
        oldProtocol = "X-T1".equalsIgnoreCase(cameraName) || (hVer >= 0 && hVer <= 6);

        if (oldProtocol) {
            setupOldGallery(bDf24, bDf25);
        } else {
            boolean ok20 = ptp.setProp16Retry(PROP_CLIENT_STATE, MODE_REMOTE_IMG_VIEW_XAPP);
            xappMode = ok20;
            if (!ok20) ptp.setProp16Retry(PROP_CLIENT_STATE, MODE_VIEW_ALL_IMGS);
        }
        b0GallerySetup(false);
        detectCardSlotsLocked();
        refreshHandlesInternal();
    }

    private void setupOldGallery(byte[] bDf24, byte[] bDf25) throws IOException {
        long st = cameraState;
        if (st == 6) {
            ptp.setProp16Retry(PROP_CLIENT_STATE, MODE_OLD_REMOTE);
            pollEvents();
            if (bDf24 != null && bDf24.length >= 2) ptp.setPropBytesRetry(PROP_REMOTE_VERSION, bDf24, 5, 100);
            quietCall(Ptp.OC_FUJI_GET_DEVICE_PROP_DESC_ALL);
            openAndCloseOldCapture();
            if (bDf25 != null && bDf25.length >= 4 && Ptp.u32(bDf25, 0) != 0xFFFFFFFFL) {
                pollEvents();
                ptp.setProp16Retry(PROP_CAMERA_STATE, 6);
                pollEvents();
                ptp.setProp16Retry(PROP_CLIENT_STATE, MODE_REMOTE_IMG_VIEW);
                pollEvents();
                ptp.setPropBytesRetry(0xDF25, bDf25, 5, 100);
                pollEvents();
            }
        } else {
            ptp.setProp16Retry(PROP_CLIENT_STATE, st == 1 ? 1 : 2);
        }
    }

    private void openAndCloseOldCapture() throws IOException {
        PtpSession.Response r = ptp.transact(Ptp.OC_INITIATE_OPEN_CAPTURE, new long[]{0, 0}, null, null);
        if (r.code != Ptp.RC_OK) return;
        long tid = ptp.lastTransactionId();
        Socket a = null;
        Socket b = null;
        try {
            a = openAuxSocket(options.eventPort, 1);
            b = openAuxSocket(options.livePort, 1);
        } catch (IOException ignored) {
        } finally {
            closeQuietly(a);
            closeQuietly(b);
        }
        pollEvents();
        ptp.transact(Ptp.OC_TERMINATE_OPEN_CAPTURE, new long[]{tid}, null, null);
    }

    private void b0GallerySetup(boolean fromCache) throws IOException {
        b0GallerySetup(fromCache, false);
    }

    private void b0GallerySetup(boolean fromCache, boolean endInBrowseMode) throws IOException {
        if (oldProtocol) {
            realSizesOn = ptp.setProp16Retry(PROP_COMPRESS_SMALL, 2) && ptp.setProp16Retry(PROP_CORRECT_FILE_SIZE, 1);
            return;
        }
        byte[] bArr;
        if (fromCache) {
            bArr = new byte[4];
        } else {
            bArr = ptp.getPropRetryBusy(PROP_PHOTO_VIEW_EX_VERSION, 30, 300);
        }
        if (!fromCache && bArr != null && bArr.length == 4) {
            long v = Ptp.u32(bArr, 0);
            if (v >= 0 && v <= 3) {
                ptp.setPropBytesRetry(PROP_PHOTO_VIEW_EX_VERSION, bArr, 5, 100);
            }
        }
        ptp.setProp16Retry(PROP_COMPRESS_SMALL, 0);
        ptp.setProp16Retry(PROP_CORRECT_FILE_SIZE, 0);
        realSizesOn = false;

        boolean hasExt = bArr != null && bArr.length >= 4;
        dateGroups = new ArrayList<>();
        if (hasExt) {
            PtpSession.Response r54 = ptp.transact(Ptp.OC_FUJI_GET_EXT_OBJECT_INFO, new long[]{XAPP_PROBE_HANDLE}, null, null);
            boolean pFlag = r54.code == Ptp.RC_BUSY_2013;
            ptp.transact(Ptp.OC_FUJI_GET_EXT_THUMB, new long[]{XAPP_PROBE_HANDLE}, null, null);

            boolean busy = true;
            long endNano = System.nanoTime() + (pFlag ? 10_000_000_000L : 60_000_000_000L);
            boolean told = false;
            while (true) {
                int rc = ptp.call(Ptp.OC_FUJI_GET_IMPORT_FOLDERS);
                busy = rc == Ptp.RC_DEVICE_BUSY;
                if (!busy || System.nanoTime() >= endNano) break;
                if (!told && !pFlag) {
                    told = true;
                    stage("相机正在整理照片，照片多时要等一会儿…");
                }
                sleep(500);
            }
            if (busy && pFlag) {
                throw new IOException("相机读不到存储卡。请确认卡已插好（双卡槽先插卡槽 1）、拔掉数据线后重试");
            }
            ptp.getPropOrNull(PROP_UNKNOWN_D22B);
            PtpSession.Response r53 = ptp.transact(Ptp.OC_FUJI_GET_IMPORT_DATES, new long[]{0, 30000}, null, null);
            if (r53.code == Ptp.RC_OK || r53.code == Ptp.OC_FUJI_GET_IMPORT_DATES) {
                List<DateGroup> g = parseDateGroups(r53.data);
                if (g != null) dateGroups = g;
            }
        }
        if (endInBrowseMode) {
            // Keep XApp gallery mode (0xD226=0, 0xD227=0) so thumbnails stay fast after the card switch.
            ptp.setProp16Retry(PROP_COMPRESS_SMALL, 0);
            ptp.setProp16Retry(PROP_CORRECT_FILE_SIZE, 0);
            realSizesOn = false;
            browseMode = true;
            warmHandle = -1;
            return;
        }
        boolean ok1 = ptp.setProp16Retry(PROP_COMPRESS_SMALL, 2);
        boolean ok2 = ptp.setProp16Retry(PROP_CORRECT_FILE_SIZE, 1);
        realSizesOn = ok1 && ok2;
        browseMode = !realSizesOn;
    }

    static List<DateGroup> parseDateGroups(byte[] d) {
        if (d == null || d.length < 4) return null;
        long groups = Ptp.u32(d, 0);
        if (groups < 0 || groups > 100000) return null;
        List<String> labels = new ArrayList<>();
        List<DateGroup> out = new ArrayList<>();
        int pos = 4;
        try {
            long remainingGroups = groups;
            while (remainingGroups > 0) {
                if (pos + 4 > d.length) break;
                int blockStart = pos;
                long blen = Ptp.u32(d, pos);
                int blockEnd = blockStart + (int) blen;
                if (blen < 9 || blockEnd > d.length) break;
                String date = readPtpString(d, pos + 4, blockEnd);
                pos = advancePtpString(d, pos + 4, blockEnd);
                // After advancing the PTP date string, pos must land exactly at the 4-byte count right before blockEnd.
                int countPos = blockEnd - 4;
                if (pos != countPos || pos < 0 || countPos + 4 != blockEnd) break;
                long count = Ptp.u32(d, countPos);
                if (date.isEmpty() || count < 0 || count > 100000) break;
                pos = blockEnd;
                labels.add(date);
                for (int k = 0; k < (int) count; k++) out.add(new DateGroup(date, (int) count));
                remainingGroups--;
            }
            if (labels.size() > 1 && labels.get(0).compareTo(labels.get(labels.size() - 1)) < 0) {
                Collections.reverse(out);
            }
            return out.isEmpty() && groups > 0 ? null : out;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String readPtpString(byte[] d, int start, int end) {
        if (start >= end || start >= d.length) return "";
        int n = d[start] & 0xFF;
        StringBuilder sb = new StringBuilder();
        int p = start + 1;
        for (int i = 0; i < n && p + 2 <= d.length && p + 2 <= end; i++, p += 2) {
            char c = (char) Ptp.u16(d, p);
            if (c != 0) sb.append(c);
        }
        return sb.toString();
    }

    private static int advancePtpString(byte[] d, int start, int end) {
        if (start >= end) return start;
        int n = d[start] & 0xFF;
        long next = (long) start + 1 + 2L * n;
        return (int) Math.min(next, end);
    }

    // ------------------------------------------------------------------ handles & dual card slots

    /** Number of card slots: 1 (default / single-slot body) or 2 when property 0xD244 reports 1 or 2. */
    public int slotCount() {
        return slotCount;
    }

    /** Selected gallery filter: 0 = 全部, 1 = 卡槽 1, 2 = 卡槽 2 (only meaningful when slotCount() == 2). */
    public int cardFilter() {
        return cardFilter;
    }

    /** Slot currently active on the camera (0xD244), 1..slotCount. */
    public int activeCardSlot() {
        return activeSlot;
    }

    /** Card slot that an app handle belongs to (2 for 0x40000000-tagged handles on dual-slot bodies, else 1). */
    public int slotOfHandle(long handle) {
        return slotCount == 2 && (handle & SLOT2_HANDLE_FLAG) != 0L ? 2 : 1;
    }

    /** Strips the app-only slot tag bit so the handle can be sent over PTP. */
    public static long rawHandle(long handle) {
        return handle & ~SLOT2_HANDLE_FLAG;
    }

    /** Instantly switches the gallery filter (0 = 全部, 1 = 卡槽 1, 2 = 卡槽 2) using cached per-card lists. */
    public void setCardFilter(int filter) {
        synchronized (handleListLock) {
            int f = (filter == 1 || filter == 2) ? filter : 0;
            if (slotCount != 2) f = 0;
            cardFilter = f;
            handles = new ArrayList<>(listForFilterSnapshot(f));
        }
    }

    private List<Long> listForFilterSnapshot(int filter) {
        if (slotCount != 2) {
            List<Long> one = slotHandles.get(1);
            return one != null ? new ArrayList<>(one) : new ArrayList<>(handles);
        }
        if (filter == 1 || filter == 2) {
            List<Long> l = slotHandles.get(filter);
            return l != null ? new ArrayList<>(l) : new ArrayList<>();
        }
        return mergeByDayKey(slotHandles.get(1), slotDateGroups.get(1),
                slotHandles.get(2), slotDateGroups.get(2));
    }

    /** Merges two newest-first handle lists interleaved by their 0x9053 day labels (falls back to card1 + card2). */
    static List<Long> mergeByDayKey(List<Long> l1, List<DateGroup> g1, List<Long> l2, List<DateGroup> g2) {
        List<Long> a = l1 != null ? l1 : Collections.emptyList();
        List<Long> b = l2 != null ? l2 : Collections.emptyList();
        List<String> d1 = dayKeysFor(g1, a.size());
        List<String> d2 = dayKeysFor(g2, b.size());
        if (d1 == null || d2 == null) {
            List<Long> out = new ArrayList<>(a.size() + b.size());
            out.addAll(a);
            out.addAll(b);
            return out;
        }
        List<Long> out = new ArrayList<>(a.size() + b.size());
        int i = 0, j = 0;
        while (i < a.size() || j < b.size()) {
            if (i >= a.size()) { out.add(b.get(j++)); continue; }
            if (j >= b.size()) { out.add(a.get(i++)); continue; }
            String k1 = d1.get(i), k2 = d2.get(j);
            if (k1.isEmpty() && !k2.isEmpty()) { out.add(b.get(j++)); continue; }
            if (!k1.isEmpty() && k2.isEmpty()) { out.add(a.get(i++)); continue; }
            if (k1.compareTo(k2) >= 0) out.add(a.get(i++));
            else out.add(b.get(j++));
        }
        return out;
    }

    private static List<String> dayKeysFor(List<DateGroup> groups, int count) {
        if (groups == null || groups.size() != count || count == 0) return null;
        List<String> keys = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String d = groups.get(i).date.replace("-", "");
            keys.add(d.length() > 8 ? d.substring(0, 8) : d);
        }
        return keys;
    }

    /** Requires modeLock.writeLock. Detects dual-slot support via 0xD244 (1 or 2 = two slots). */
    private void detectCardSlotsLocked() throws IOException {
        slotCount = 1;
        activeSlot = 1;
        if (!oldProtocol) {
            byte[] d = ptp.getPropOrNull(PROP_CARD_SLOT);
            if (d != null && d.length >= 1) {
                int v = d[0] & 0xFF;
                if (v == 1 || v == 2) {
                    slotCount = 2;
                    activeSlot = v;
                    FujiTcpLink.log("two card slots detected via 0xD244, active=" + v);
                }
            }
        }
        if (slotCount != 2) cardFilter = 0;
    }

    /**
     * Requires modeLock.writeLock. Mirrors original d0.A0(int): SetProp(0xD244) MUST be followed by full b0(true)
     * (0x9054/0x9055 probes on 0x10000001 + 0x9050 poll until camera finishes indexing BUSY + 0x9053 date table).
     * Skipping b0(true) made 0xD621 return the previous card's stale/partial handle list (verified on X-H2 logs).
     */
    private void switchSlotLocked(int slot) throws IOException {
        if (slotCount != 2 || slot == activeSlot || (slot != 1 && slot != 2)) return;
        long t0 = System.currentTimeMillis();
        boolean ok = ptp.setPropBytesRetry(PROP_CARD_SLOT, new byte[]{(byte) slot}, 5, 100);
        if (!ok) throw new IOException("相机没有切换到卡槽 " + slot);
        activeSlot = slot;
        realSizesOn = false;
        browseMode = false;
        warmHandle = -1;
        browseInfoCacheHandle = -1;
        browseInfoCache = null;
        slotSwitchSeq++;
        b0GallerySetup(true, true);
        Map<Integer, List<DateGroup>> sd = new HashMap<>(slotDateGroups);
        sd.put(slot, new ArrayList<>(dateGroups));
        slotDateGroups = sd;
        FujiTcpLink.log("card slot switch -> " + slot + " (" + (System.currentTimeMillis() - t0)
                + "ms, dateGroups=" + dateGroups.size() + ")");
    }

    /** Requires modeLock.writeLock. Mirrors original f0(true): switch to XApp gallery mode 0xD226=0, 0xD227=0. */
    private void switchToBrowseModeLocked() throws IOException {
        if (oldProtocol || browseMode) return;
        boolean s1 = ptp.setProp16Retry(PROP_COMPRESS_SMALL, 0);
        boolean s2 = ptp.setProp16Retry(PROP_CORRECT_FILE_SIZE, 0);
        if (s1 || s2) {
            browseMode = true;
            realSizesOn = false;
            warmHandle = -1; // mode changed: camera expects a fresh GetObjectInfo before GetThumb
        }
    }

    /** Requires modeLock.writeLock. Ensures camera is on the slot encoded by taggedHandle; returns raw PTP handle. */
    private long ensureSlotForHandleLocked(long taggedHandle) throws IOException {
        if (slotCount == 2) {
            int s = slotOfHandle(taggedHandle);
            if (s != activeSlot) switchSlotLocked(s);
        }
        return rawHandle(taggedHandle);
    }

    /** Requires modeLock.writeLock. Reads D620/D621 (fallback 0x1007) for the camera's current active slot. */
    private List<Long> readHandlesForCurrentSlotLocked() throws IOException {
        List<Long> best = new ArrayList<>();
        long expected = -1;
        long d222 = -1;
        String via = oldProtocol ? "1007" : "D621";
        for (int attempt = 0; attempt < 6; attempt++) {
            byte[] bArr = null;
            expected = -1;
            if (!oldProtocol) {
                byte[] d20 = ptp.getPropOrNull(PROP_IMPORT_OBJECT_COUNT);
                if (d20 != null && d20.length >= 4) expected = Ptp.u32(d20, 0);
                for (int i = 0; ; i++) {
                    ptp.getPropOrNull(PROP_IMPORT_OBJECT_COUNT);
                    PtpSession.Response r = ptp.transact(Ptp.OC_GET_DEVICE_PROP_VALUE,
                            new long[]{PROP_IMPORT_OBJECT_HANDLES}, null, null);
                    if ((r.code != Ptp.RC_DEVICE_BUSY && r.code != Ptp.RC_GENERAL_ERROR) || i >= 20) {
                        if (r.code == Ptp.RC_OK) bArr = r.data;
                        break;
                    }
                    sleep(500);
                }
            }
            if (bArr == null || bArr.length < 4) {
                via = "1007";
                PtpSession.Response r = ptp.transact(Ptp.OC_GET_OBJECT_HANDLES, new long[]{0xFFFFFFFFL, 0, 0}, null, null);
                if (r.code != Ptp.RC_OK) throw new PtpResponseException(Ptp.OC_GET_OBJECT_HANDLES, r.code);
                bArr = r.data;
            }
            List<Long> raw = PtpSession.parseU32Array(bArr);
            boolean tag2 = slotCount == 2 && activeSlot == 2;
            Set<Long> seen = new HashSet<>();
            List<Long> sorted = new ArrayList<>(raw.size());
            for (long h : raw) {
                long tagged = tag2 ? (h | SLOT2_HANDLE_FLAG) : rawHandle(h);
                if (seen.add(tagged)) sorted.add(tagged);
            }
            sorted.sort(Comparator.reverseOrder());
            if (sorted.size() >= best.size()) best = sorted;
            if (expected < 0 || best.size() >= expected) break;
            // D620 says more objects exist than D621 returned -> camera handle table still indexing.
            if (attempt < 5) {
                sleep(400);
                if (attempt == 1) {
                    long end = System.nanoTime() + 3_000_000_000L;
                    while (System.nanoTime() < end) {
                        int rc = ptp.call(Ptp.OC_FUJI_GET_IMPORT_FOLDERS);
                        if (rc != Ptp.RC_DEVICE_BUSY) break;
                        sleep(300);
                    }
                }
            }
        }
        byte[] d22 = oldProtocol ? null : ptp.getPropOrNull(0xD222);
        if (d22 != null && d22.length >= 4) d222 = Ptp.u32(d22, 0);
        FujiTcpLink.log("list slot=" + (slotCount == 2 ? activeSlot : 1) + " via=" + via
                + " d620=" + expected + " got=" + best.size() + " d222=" + d222);
        return best;
    }

    /** Requires modeLock.writeLock. Populates per-slot handle caches and sets `handles` for current cardFilter. */
    private void refreshHandlesInternal() throws IOException {
        Map<Integer, List<Long>> sh = new HashMap<>();
        Map<Integer, List<DateGroup>> sd = new HashMap<>();
        if (slotCount != 2) {
            List<Long> one = readHandlesForCurrentSlotLocked();
            sh.put(1, one);
            sd.put(1, new ArrayList<>(dateGroups));
            slotHandles = sh;
            slotDateGroups = sd;
            synchronized (handleListLock) {
                handles = new ArrayList<>(one);
            }
            return;
        }
        // Dual-slot: read the active card first (no switch), then switch once to the other card.
        int first = activeSlot == 2 ? 2 : 1;
        List<Long> firstList;
        boolean firstOk = true;
        try {
            firstList = readHandlesForCurrentSlotLocked();
        } catch (IOException e) {
            firstOk = false;
            firstList = new ArrayList<>();
            FujiTcpLink.log("slot " + first + " list read failed: " + e.getMessage());
        }
        sh.put(first, firstList);
        sd.put(first, new ArrayList<>(dateGroups));

        int second = 3 - first;
        List<Long> secondList = new ArrayList<>();
        List<DateGroup> secondDates = new ArrayList<>();
        boolean secondOk = false;
        try {
            switchSlotLocked(second); // runs full b0(true), updates dateGroups + slotDateGroups[second]
            secondList = readHandlesForCurrentSlotLocked();
            secondDates = new ArrayList<>(slotDateGroups.get(second) != null
                    ? slotDateGroups.get(second) : dateGroups);
            secondOk = true;
        } catch (IOException e) {
            FujiTcpLink.log("slot " + second + " list read failed: " + e.getMessage());
        }
        sh.put(second, secondList);
        sd.put(second, secondDates);
        slotHandles = sh;
        slotDateGroups = sd;
        if (!firstOk && !secondOk) {
            throw new IOException("相机两张存储卡都读不到照片列表，请确认卡已插好、拔掉数据线后重试");
        }
        // Leave the camera back on the user's selected/home slot so entry thumbnails and single-card tabs start there.
        int target = cardFilter == 2 ? 2 : first;
        if (activeSlot != target) {
            try {
                switchSlotLocked(target);
            } catch (IOException e) {
                FujiTcpLink.log("restore slot " + target + " failed: " + e.getMessage());
            }
        }
        synchronized (handleListLock) {
            handles = new ArrayList<>(listForFilterSnapshot(cardFilter));
        }
    }

    /**
     * Original K() semantics: re-read the handle list from the camera for the given filter instead of trusting
     * a possibly stale first-connect cache forever. Updates slotHandles/slotDateGroups atomically under writeLock.
     * Does not change the user's selected cardFilter unless cardFilter already equals `filter`.
     */
    public List<Long> refreshHandlesForFilter(int filter) throws IOException {
        modeLock.writeLock().lock();
        try {
            if (state != State.GALLERY) throw new NotInGalleryException();
            if (slotCount != 2) {
                List<Long> one = readHandlesForCurrentSlotLocked();
                Map<Integer, List<Long>> sh = new HashMap<>();
                sh.put(1, one);
                slotHandles = sh;
                Map<Integer, List<DateGroup>> sd = new HashMap<>();
                sd.put(1, new ArrayList<>(dateGroups));
                slotDateGroups = sd;
                synchronized (handleListLock) {
                    handles = new ArrayList<>(one);
                    return new ArrayList<>(handles);
                }
            }
            int f = (filter == 1 || filter == 2) ? filter : 0;
            if (f == 1 || f == 2) {
                if (activeSlot != f) {
                    switchSlotLocked(f);
                }
                List<Long> list = readHandlesForCurrentSlotLocked();
                Map<Integer, List<Long>> sh = new HashMap<>(slotHandles);
                sh.put(f, list);
                slotHandles = sh;
                if (slotDateGroups.get(f) == null || dateGroups.size() > 0) {
                    Map<Integer, List<DateGroup>> sd = new HashMap<>(slotDateGroups);
                    sd.put(f, new ArrayList<>(dateGroups));
                    slotDateGroups = sd;
                }
                synchronized (handleListLock) {
                    if (cardFilter == f) handles = new ArrayList<>(list);
                    return listForFilterSnapshot(f);
                }
            }
            // f == 0: refresh both cards like original K() does, then leave camera on first.
            int first = activeSlot == 2 ? 2 : 1;
            List<Long> l1 = new ArrayList<>(slotHandles.get(1) != null ? slotHandles.get(1) : Collections.<Long>emptyList());
            List<Long> l2 = new ArrayList<>(slotHandles.get(2) != null ? slotHandles.get(2) : Collections.<Long>emptyList());
            List<DateGroup> d1 = new ArrayList<>(slotDateGroups.get(1) != null ? slotDateGroups.get(1) : Collections.<DateGroup>emptyList());
            List<DateGroup> d2 = new ArrayList<>(slotDateGroups.get(2) != null ? slotDateGroups.get(2) : Collections.<DateGroup>emptyList());
            if (first == 1) l1 = readHandlesForCurrentSlotLocked(); else l2 = readHandlesForCurrentSlotLocked();
            if (first == 1) d1 = new ArrayList<>(dateGroups); else d2 = new ArrayList<>(dateGroups);
            int other = 3 - first;
            try {
                switchSlotLocked(other);
                List<Long> lo = readHandlesForCurrentSlotLocked();
                List<DateGroup> dox = new ArrayList<>(dateGroups);
                if (other == 1) { l1 = lo; d1 = dox; } else { l2 = lo; d2 = dox; }
            } catch (IOException e) {
                FujiTcpLink.log("refresh other slot " + other + " failed: " + e.getMessage());
            }
            Map<Integer, List<Long>> sh = new HashMap<>(slotHandles);
            sh.put(1, l1); sh.put(2, l2);
            slotHandles = sh;
            Map<Integer, List<DateGroup>> sd = new HashMap<>(slotDateGroups);
            sd.put(1, d1); sd.put(2, d2);
            slotDateGroups = sd;
            if (activeSlot != first) {
                try { switchSlotLocked(first); } catch (IOException ignored) {}
            }
            synchronized (handleListLock) {
                if (cardFilter == 0) handles = new ArrayList<>(listForFilterSnapshot(0));
                return listForFilterSnapshot(0);
            }
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    /** Requires modeLock.writeLock. Fetches 0x9053 day groups for the currently active slot only (for list caching). */
    private List<DateGroup> readDateGroupsForCurrentSlotLocked() throws IOException {
        List<DateGroup> out = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            PtpSession.Response r53 = ptp.transact(Ptp.OC_FUJI_GET_IMPORT_DATES, new long[]{0, 30000}, null, null);
            if (r53.code == Ptp.RC_DEVICE_BUSY) {
                sleep(500);
                continue;
            }
            if (r53.code == Ptp.RC_OK || r53.code == Ptp.OC_FUJI_GET_IMPORT_DATES) {
                List<DateGroup> g = parseDateGroups(r53.data);
                if (g != null) out = g;
            }
            break;
        }
        dateGroups = out;
        return out;
    }

    public void refreshHandles() throws IOException {
        modeLock.writeLock().lock();
        try {
            if (state != State.GALLERY) throw new NotInGalleryException();
            refreshHandlesInternal();
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    // ------------------------------------------------------------------ gallery reads

    public ObjectInfo objectInfo(long handle) throws IOException {
        return objectInfo(handle, () -> false);
    }

    private void lockForTransfer(BooleanSupplier cancelled) throws CancelledException {
        try {
            while (!cancelled.getAsBoolean() && !userClosed) {
                if (modeLock.writeLock().tryLock(100, TimeUnit.MILLISECONDS)) return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        throw new CancelledException();
    }

    /** A cancelled viewer must give the next import a turn, even if the camera keeps returning BUSY. */
    private ObjectInfo originalInfoLocked(long handle, long raw, BooleanSupplier cancelled) throws IOException {
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        try {
            for (int attempt = 0; ; attempt++) {
                if (cancelled.getAsBoolean() || userClosed) throw new CancelledException();
                long left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
                if (left <= 0) throw new PtpResponseException(Ptp.OC_GET_OBJECT_INFO, Ptp.RC_DEVICE_BUSY);
                link.setReadTimeout((int) left);
                try {
                    ObjectInfo info = ptp.getObjectInfo(raw).withHandle(handle);
                    if (cancelled.getAsBoolean() || userClosed) throw new CancelledException();
                    return info;
                } catch (PtpResponseException e) {
                    if (e.responseCode != Ptp.RC_DEVICE_BUSY || attempt >= 10) throw e;
                    sleep(Math.min(500, 120L * (attempt + 1)));
                }
            }
        } finally {
            try { link.setReadTimeout(20000); } catch (IOException ignored) {}
        }
    }

    public ObjectInfo objectInfo(long handle, BooleanSupplier cancelled) throws IOException {
        lockForTransfer(cancelled);
        try {
            if (cancelled.getAsBoolean()) throw new CancelledException();
            if (state != State.GALLERY) throw new NotInGalleryException();
            long raw = ensureSlotForHandleLocked(handle);
            if (!realSizesOn) ensureOriginalSizeModeLocked();
            ObjectInfo info = originalInfoLocked(handle, raw, cancelled);
            originalInfoTid = ptp.lastTransactionId();
            lastInfoWarmSeq = slotSwitchSeq;
            lastInfoWarmHandle = handle;
            warmHandle = handle;
            browseInfoCacheHandle = handle;
            browseInfoCache = info;
            return info;
        } catch (SocketTimeoutException e) {
            // A late data container cannot safely be consumed as the next transaction.
            closeTransport();
            throw new IOException("相机读取文件信息超时，请重新连接", e);
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    public byte[] thumbnail(long handle) throws IOException {
        modeLock.writeLock().lock();
        try {
            if (state != State.GALLERY) throw new NotInGalleryException();
            long raw = ensureSlotForHandleLocked(handle);
            if (!realSizesOn) ensureOriginalSizeModeLocked();
            if (slotCount != 2 || lastInfoWarmSeq != slotSwitchSeq || lastInfoWarmHandle != handle) {
                try {
                    ptp.getObjectInfoBusy(raw, 20000);
                    lastInfoWarmSeq = slotSwitchSeq;
                    lastInfoWarmHandle = handle;
                } catch (PtpResponseException ignored) {
                }
            }
            try {
                byte[] d = ptp.getThumb(raw);
                if (d != null && d.length > 0) return d;
            } catch (PtpResponseException e) {
                if (e.responseCode != Ptp.RC_NO_THUMBNAIL_PRESENT && e.responseCode != Ptp.RC_OPERATION_NOT_SUPPORTED) {
                    throw e;
                }
            }
            try {
                byte[] d = ptp.transact(Ptp.OC_FUJI_GET_EXT_THUMB, new long[]{raw}, null, null).data;
                return d != null && d.length > 0 ? d : null;
            } catch (PtpResponseException e) {
                return null;
            }
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    private void ensureOriginalSizeModeLocked() throws IOException {
        if (realSizesOn && !browseMode) return;
        boolean ok1 = ptp.setProp16Retry(PROP_COMPRESS_SMALL, 2);
        boolean ok2 = ptp.setProp16Retry(PROP_CORRECT_FILE_SIZE, 1);
        if (!ok1 && !ok2) throw new IOException("相机没有切回原图模式，请重新连接");
        realSizesOn = true;
        browseMode = false;
        warmHandle = -1; // original d0.f0(false): reset warm handle on mode switch
    }

    public static final class BrowseThumb {
        public final ObjectInfo info;
        public final byte[] thumb;
        BrowseThumb(ObjectInfo info, byte[] thumb) { this.info = info; this.thumb = thumb; }
    }

    /**
     * Original S(i) equivalent: one atomic write-locked call that switches to gallery browse mode (0xD226=0),
     * ensures the card slot, sends ONE plain GetObjectInfo only when this handle wasn't just warmed, and then
     * fetches GetThumb with a short timeout and NO 500ms busy-sleep loop. Typical cost ~120–180ms per photo.
     */
    public BrowseThumb browseThumb(long handle) throws IOException {
        modeLock.writeLock().lock();
        try {
            if (state != State.GALLERY) throw new NotInGalleryException();
            long t0 = System.nanoTime();
            switchToBrowseModeLocked();
            if (!browseMode) ensureOriginalSizeModeLocked();
            long raw = ensureSlotForHandleLocked(handle);
            ObjectInfo info = browseInfoCacheHandle == handle ? browseInfoCache : null;
            long tInfo = System.nanoTime();
            if (warmHandle != handle) {
                info = readObjectInfoShortLocked(handle, raw);
                warmHandle = handle;
                browseInfoCacheHandle = handle;
                browseInfoCache = info;
            }
            long tThumb0 = System.nanoTime();
            byte[] thumb = readThumbFastLocked(raw);
            long now = System.nanoTime();
            FujiTcpLink.log("browseThumb h=" + raw + " slot=" + (slotCount == 2 ? activeSlot : 1)
                    + " info=" + ((tThumb0 - tInfo) / 1000000) + "ms thumb=" + ((now - tThumb0) / 1000000) + "ms");
            return new BrowseThumb(info, thumb);
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    /** Single-shot GetObjectInfo (0x1008) with short retries on BUSY instead of 500ms x20 sleep loop. */
    private ObjectInfo readObjectInfoShortLocked(long taggedHandle, long raw) throws IOException {
        link.setReadTimeout(5000);
        try {
            PtpSession.Response r = null;
            for (int i = 0; i < 3; i++) {
                r = ptp.transact(Ptp.OC_GET_OBJECT_INFO, new long[]{raw}, null, null);
                if (r.code == Ptp.RC_OK) break;
                if (r.code != Ptp.RC_DEVICE_BUSY) break;
                sleep(120);
            }
            if (r == null || r.code != Ptp.RC_OK || r.data == null || r.data.length < 53) {
                throw new PtpResponseException(Ptp.OC_GET_OBJECT_INFO, r != null ? r.code : -1);
            }
            return PtpSession.parseObjectInfo(raw, r.data).withHandle(taggedHandle);
        } finally {
            try { link.setReadTimeout(20000); } catch (IOException ignored) {}
        }
    }

    /** Single-shot 0x100A GetThumb (original a(i)), fallback to Wi-Fi 0x9055 GetExtensionThumb. */
    private byte[] readThumbFastLocked(long raw) throws IOException {
        link.setReadTimeout(6000);
        try {
            PtpSession.Response r = null;
            for (int i = 0; i < 3; i++) {
                r = ptp.transact(Ptp.OC_GET_THUMB, new long[]{raw}, null, null);
                if (r.code == Ptp.RC_OK) {
                    if (r.data != null && r.data.length > 0) return r.data;
                    break;
                }
                if (r.code != Ptp.RC_DEVICE_BUSY) break;
                sleep(120);
            }
            try {
                PtpSession.Response r55 = ptp.transact(Ptp.OC_FUJI_GET_EXT_THUMB, new long[]{raw}, null, null);
                if (r55.code == Ptp.RC_OK && r55.data != null && r55.data.length > 0) return r55.data;
            } catch (PtpResponseException ignored) {
            }
            if (r != null && r.code == Ptp.RC_DEVICE_BUSY) {
                throw new PtpResponseException(Ptp.OC_GET_THUMB, r.code);
            }
            return null;
        } finally {
            try { link.setReadTimeout(20000); } catch (IOException ignored) {}
        }
    }

    private void quietCall(int opcode, long... params) {
        try {
            ptp.call(opcode, params);
        } catch (IOException ignored) {
        }
    }

    // ------------------------------------------------------------------ download (E + Z)

    /** A missing or unsupported file cannot be fixed by repeatedly reopening the camera session. */
    private static final class FileUnavailableException extends IOException {
        FileUnavailableException(String message) { super(message); }
    }

    public ObjectInfo download(ObjectInfo requested, File partFile, DownloadListener l) throws IOException {
        downloading = true;
        RandomAccessFile raf = null;
        try {
            File parent = partFile.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("无法创建缓存目录");
            }
            ObjectInfo cur = requested;
            int failures = 0;
            while (true) {
                if (l != null && l.isCancelled()) throw new CancelledException();
                long before = partFile.length();
                try {
                    raf = new RandomAccessFile(partFile, "rw");
                    ObjectInfo done = downloadAttempt(cur, raf, l);
                    closeRaf(raf);
                    raf = null;
                    return done;
                } catch (CancelledException | FileUnavailableException | PtpResponseException e) {
                    throw e;
                } catch (IOException e) {
                    if ((l != null && l.isCancelled()) || userClosed) throw new CancelledException();
                    long after = partFile.length();
                    boolean progressed = after > before;
                    failures = progressed ? 1 : failures + 1;
                    if (failures > 6) {
                        throw new IOException("传输中断，重试多次仍未成功：" + friendly(e), e);
                    }
                    closeRaf(raf);
                    raf = null;
                    realSizesOn = false;
                    sleepCancellable(backoff(failures), l);
                    if (userClosed) throw new CancelledException();
                    modeLock.writeLock().lock();
                    try {
                        if (userClosed) throw new CancelledException();
                        closeTransport();
                        stage("连接中断，正在重新连接…");
                        openTransport();
                    } catch (IOException re) {
                        failures++;
                        if (failures > 8) throw new IOException("与相机的连接断开，无法恢复：" + friendly(re), re);
                    } finally {
                        modeLock.writeLock().unlock();
                    }
                } finally {
                    closeRaf(raf);
                    raf = null;
                }
            }
        } finally {
            downloading = false;
        }
    }

    private ObjectInfo downloadAttempt(ObjectInfo requested, RandomAccessFile raf, DownloadListener l) throws IOException {
        BooleanSupplier cancelled = () -> l != null && l.isCancelled();
        lockForTransfer(cancelled);
        try {
            if (cancelled.getAsBoolean()) throw new CancelledException();
            if (state != State.GALLERY) throw new NotInGalleryException();
            long raw = ensureSlotForHandleLocked(requested.handle);
            ensureOriginalSizeModeLocked();
            // Reuse only the exact original-mode result from the immediately preceding PTP transaction.
            // A thumbnail cache hit, another command, a card switch or a reconnect must never qualify.
            boolean fresh = requested == browseInfoCache && lastInfoWarmSeq == slotSwitchSeq
                    && warmHandle == requested.handle && originalInfoTid == ptp.lastTransactionId();
            ObjectInfo cur = fresh ? requested : originalInfoLocked(requested.handle, raw, cancelled);
            originalInfoTid = -1;
            if (cur.format == Ptp.FORMAT_ASSOCIATION) throw new FileUnavailableException("该条目是文件夹");
            if (!cur.sameFileAs(requested)) {
                if (requested.captureDate.isEmpty() || requested.filename.isEmpty()) {
                    throw new FileUnavailableException("照片信息不完整，请重新打开照片");
                }
                cur = relocateLocked(requested, cancelled);
            }
            long totalSize = cur.size;
            if (totalSize <= 0 || cur.sizeOverflow()) {
                throw new FileUnavailableException(cur.sizeOverflow()
                        ? "文件超过 4 GB，Wi-Fi 暂时无法传输，请改用数据线连接"
                        : "相机没有给出文件大小（" + cur.filename + "）");
            }
            long pos = raf.length();
            if (pos > totalSize) {
                raf.setLength(0);
                pos = 0;
            }
            if (l != null) l.onProgress(pos, totalSize);

            boolean shortGap = false;
            long lastReportMs = 0;
            int timeoutMs = cur.isMovie() ? 60000 : 20000;
            while (pos < totalSize) {
                if (l != null && l.isCancelled()) throw new CancelledException();
                if (userClosed) throw new CancelledException();

                long reqOff = shortGap ? pos : (pos & ~0x1FFL);
                long chunk = Math.min(partialChunkBytes, MAX_PARTIAL);
                long reqLen = chunk - (reqOff & 0x1FFL);
                reqLen = Math.min(reqLen, totalSize - reqOff);
                if (reqLen <= 0) break;

                long t0 = System.nanoTime();
                byte[] data;
                try {
                    long curRaw = ensureSlotForHandleLocked(cur.handle);
                    data = ptp.getPartialObjectData(curRaw, reqOff, reqLen, timeoutMs);
                } catch (PtpResponseException e) {
                    if (e.responseCode == Ptp.RC_OPERATION_NOT_SUPPORTED && pos == 0) {
                        return downloadWholeFallback(cur, raf, l, totalSize);
                    }
                    throw e;
                }
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                long avail = data.length;
                int skip = (int) (pos - reqOff);
                if (avail <= skip) {
                    throw new IOException("相机没有返回有效数据（偏移 " + pos + "，收到 " + avail + "）");
                }
                long writable = Math.min(avail, reqLen) - skip;
                writable = Math.min(writable, totalSize - pos);
                if (writable <= 0) throw new IOException("数据块长度异常（偏移 " + pos + "）");

                raf.seek(pos);
                raf.write(data, skip, (int) writable);
                pos += writable;

                shortGap = avail < reqLen && (reqLen - avail) < 512;

                if (ms > 2000) {
                    partialChunkBytes = Math.max(1 << 20, partialChunkBytes / 2);
                } else if (ms < 800 && writable >= partialChunkBytes - 512) {
                    partialChunkBytes = Math.min(MAX_PARTIAL, Math.max(1 << 20, partialChunkBytes * 2));
                }

                long now = System.currentTimeMillis();
                if (l != null && (pos >= totalSize || now - lastReportMs >= 120)) {
                    lastReportMs = now;
                    l.onProgress(pos, totalSize);
                }
            }
            if (pos != totalSize) {
                throw new IOException("文件接收不完整（" + pos + "/" + totalSize + "）");
            }
            raf.getFD().sync();
            return cur;
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    private ObjectInfo downloadWholeFallback(ObjectInfo cur, RandomAccessFile raf, DownloadListener l, long totalSize)
            throws IOException {
        raf.setLength(0);
        raf.seek(0);
        OutputStream sink = new OutputStream() {
            long written = 0;
            @Override public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }
            @Override public void write(byte[] b, int off, int len) throws IOException {
                raf.write(b, off, len);
                written += len;
                if (l != null) l.onProgress(written, totalSize);
            }
        };
        long raw = ensureSlotForHandleLocked(cur.handle);
        ptp.getObject(raw, sink);
        return cur;
    }

    private ObjectInfo relocateLocked(ObjectInfo wanted, BooleanSupplier cancelled) throws IOException {
        Set<Long> all = new LinkedHashSet<>(handles);
        if (slotCount == 2) {
            for (List<Long> l : slotHandles.values()) all.addAll(l);
        }
        int wantSlot = slotOfHandle(wanted.handle);
        for (long h : all) {
            if (cancelled.getAsBoolean() || userClosed) throw new CancelledException();
            if (h == wanted.handle) continue;
            if (slotCount == 2 && slotOfHandle(h) != wantSlot) continue;
            try {
                long raw = ensureSlotForHandleLocked(h);
                ObjectInfo now = originalInfoLocked(h, raw, cancelled);
                if (now.sameFileAs(wanted)) return now;
            } catch (PtpResponseException e) {
                if (e.responseCode != Ptp.RC_INVALID_OBJECT_HANDLE) throw e;
            }
        }
        throw new FileUnavailableException(wanted.filename + " 已经不在相机存储卡上了");
    }

    // ------------------------------------------------------------------ live view (t0 / g0 / w / p0 / Q)

    public void startLiveView(LiveListener l) throws IOException {
        modeLock.writeLock().lock();
        try {
            if (state == State.LIVE) {
                liveListener = l;
                return;
            }
            if (state != State.GALLERY) throw new IOException("相机还没有连接");
            if (downloading) throw new IOException("正在传输照片，请等传输结束后再打开实时图传");
            if (oldProtocol) throw new IOException("这台相机暂不支持此实时图传模式");
            liveListener = l;
            liveStopping = false;
            liveActive = false;
            liveEvents.clear();
            propValues.clear();
            realSizesOn = false;
            l.onState("正在启动实时画面…");
            try {
                ptp.setProp16Retry(PROP_CAMERA_STATE, STATE_REMOTE_ACCESS);
                if (!ptp.setProp16Retry(PROP_CLIENT_STATE, MODE_IMAGE_LIVE_VIEW)) {
                    throw new IOException("相机没有允许进入遥控模式");
                }
                byte[] df2a = ptp.getPropOrNull(PROP_LIVE_ECHO);
                if (df2a != null && df2a.length > 0) {
                    ptp.setPropBytesRetry(PROP_LIVE_ECHO, df2a, 5, 100);
                }
                ptp.transact(Ptp.OC_FUJI_GET_DEVICE_PROP_DESC_ALL, null, null, null);
                PtpSession.Response r = ptp.transact(Ptp.OC_INITIATE_OPEN_CAPTURE, new long[]{0, 0}, null, null);
                if (r.code != Ptp.RC_OK) {
                    throw new IOException("相机没有打开实时画面（" + Ptp.rcName(r.code) + "）");
                }
                liveTid = (int) ptp.lastTransactionId();
                pollEvents();

                state = State.LIVE;
                liveActive = true;
                openLiveEventSocketLocked();
                Socket s = openAuxSocket(options.livePort, 6);
                try {
                    s.setSoTimeout(8000);
                } catch (IOException ignored) {
                }
                liveStreamSocket = s;
                liveStreamThread = new Thread(() -> liveStreamLoop(s), "fuji-live-stream");
                liveStreamThread.setDaemon(true);
                liveStreamThread.start();
            } catch (IOException e) {
                liveActive = false;
                closeLiveSockets();
                int tid = liveTid;
                liveTid = -1;
                if (tid >= 0 && ptp != null) {
                    try {
                        ptp.transact(Ptp.OC_TERMINATE_OPEN_CAPTURE, new long[]{tid}, null, null);
                    } catch (IOException ignored) {
                    }
                }
                if (!restoreAfterLiveBestEffort()) {
                    closeTransport();
                }
                throw e;
            }
        } finally {
            modeLock.writeLock().unlock();
        }
    }

    private void openLiveEventSocketLocked() throws IOException {
        if (liveEventSocket != null && !liveEventSocket.isClosed()) return;
        Socket s = openAuxSocket(options.eventPort, 6);
        liveEventSocket = s;
        liveEventThread = new Thread(() -> liveEventLoop(s), "fuji-live-events");
        liveEventThread.setDaemon(true);
        liveEventThread.start();
    }

    private void liveEventLoop(Socket sock) {
        try {
            InputStream in = new BufferedInputStream(sock.getInputStream(), 8192);
            byte[] hdr = new byte[4];
            while (liveActive && !sock.isClosed()) {
                readFully(in, hdr, 4);
                long len = Ptp.u32(hdr, 0);
                if (len < 8 || len > 1024 * 1024) throw new IOException("事件长度异常 " + len);
                byte[] body = new byte[(int) len - 4];
                readFully(in, body, body.length);
                int code = body.length >= 4 ? Ptp.u16(body, 2) : 0;
                if (code != 0) liveEvents.offer(code);
            }
        } catch (IOException e) {
            if (liveActive && !liveStopping) {
                liveEvents.offer(-1);
                LiveListener l = liveListener;
                if (l != null) l.onState("事件通道已断开，拍照功能可能不可用");
            }
        }
    }

    private void liveStreamLoop(Socket first) {
        Socket sock = first;
        int failures = 0;
        while (liveActive && !liveStopping) {
            try {
                if (sock == null) {
                    sock = openAuxSocket(options.livePort, 3);
                    try {
                        sock.setSoTimeout(8000);
                    } catch (IOException ignored) {
                    }
                    liveStreamSocket = sock;
                }
                InputStream in = new BufferedInputStream(sock.getInputStream(), 128 * 1024);
                byte[] hdr = new byte[4];
                while (liveActive && !liveStopping) {
                    readPartTolerant(in, hdr);
                    long len = Ptp.u32(hdr, 0);
                    if (len < 4 || len > 16L * 1024 * 1024) throw new IOException("画面数据异常（长度 " + len + "）");
                    byte[] payload = new byte[(int) len - 4];
                    readPartTolerant(in, payload);
                    int start = findJpegStart(payload);
                    if (start >= 0) {
                        failures = 0;
                        byte[] jpeg = start == 0 ? payload : Arrays.copyOfRange(payload, start, payload.length);
                        LiveListener l = liveListener;
                        if (l != null && liveActive) l.onFrame(jpeg);
                    }
                }
            } catch (IOException e) {
                if (!liveActive || liveStopping) break;
                closeQuietly(sock);
                liveStreamSocket = null;
                sock = null;
                failures++;
                LiveListener l = liveListener;
                if (l != null) l.onReconnecting(e.getMessage() == null ? "画面中断" : e.getMessage());
                if (failures >= 2) {
                    if (reinitLiveCapture()) failures = 0;
                    else sleepQuiet(800);
                } else {
                    sleepQuiet(250);
                }
            }
        }
        closeQuietly(sock);
    }

    /** Exact g0.y(): tolerates occasional 8 s socket timeouts while live view is active. */
    private void readPartTolerant(InputStream in, byte[] buf) throws IOException {
        int i = 0;
        int idleTimeouts = 0;
        while (i < buf.length) {
            try {
                int n = in.read(buf, i, buf.length - i);
                if (n < 0) throw new IOException("相机图传流已断开");
                i += n;
                idleTimeouts = 0;
            } catch (SocketTimeoutException e) {
                idleTimeouts = liveActive && !liveStopping ? idleTimeouts + 1 : 2;
                if (idleTimeouts > 1) throw e;
            }
        }
    }

    private boolean reinitLiveCapture() {
        if (!liveActive || liveStopping || ptp == null) return false;
        try {
            int oldTid = liveTid;
            if (oldTid >= 0) {
                try {
                    ptp.transact(Ptp.OC_TERMINATE_OPEN_CAPTURE, new long[]{oldTid}, null, null);
                } catch (IOException ignored) {
                }
            }
            PtpSession.Response r = ptp.transact(Ptp.OC_INITIATE_OPEN_CAPTURE, new long[]{0, 0}, null, null);
            if (r.code == Ptp.RC_OK) {
                liveTid = (int) ptp.lastTransactionId();
                try {
                    openLiveEventSocketLocked();
                } catch (IOException ignored) {
                }
                LiveListener l = liveListener;
                if (l != null) l.onState("实时画面已重新连接");
                return true;
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    private static int findJpegStart(byte[] payload) {
        int max = Math.min(payload.length - 3, 255);
        for (int i = 0; i <= max; i++) {
            if ((payload[i] & 0xFF) == 0xFF && (payload[i + 1] & 0xFF) == 0xD8
                    && (payload[i + 2] & 0xFF) == 0xFF) {
                return i;
            }
        }
        return -1;
    }

    public void capture(CaptureCallback cb) {
        if (state != State.LIVE) {
            cb.onResult(false, "实时画面还没有开启", null);
            return;
        }
        Thread t = new Thread(() -> {
            synchronized (captureLock) {
                if (state != State.LIVE || liveStopping || ptp == null) {
                    cb.onResult(false, "实时画面已关闭", null);
                    return;
                }
                try {
                    liveEvents.clear();
                    modeLock.readLock().lock();
                    try {
                        openLiveEventSocketLocked();
                    } finally {
                        modeLock.readLock().unlock();
                    }
                } catch (IOException e) {
                    cb.onResult(false, "拍照前无法打开相机事件通道", null);
                    return;
                }
                try {
                    PtpSession.Response r = ptp.transact(Ptp.OC_INITIATE_CAPTURE, new long[]{0, 0}, null, null);
                    if (r.code != Ptp.RC_OK) {
                        cb.onResult(false, "相机没有拍（" + Ptp.rcName(r.code) + "）", null);
                        return;
                    }
                    long now = System.currentTimeMillis();
                    long maxDeadline = now + 10000;
                    Long v5012 = propValues.get(PROP_SHOOT_5012);
                    long firstDeadline = (v5012 == null || v5012 == 0) ? now + 4000 : maxDeadline;
                    boolean fired = false;
                    boolean gotC001 = false;
                    byte[] postview = null;
                    while (System.currentTimeMillis() < (fired ? maxDeadline : firstDeadline)) {
                        long left = (fired ? maxDeadline : firstDeadline) - System.currentTimeMillis();
                        Integer code = liveEvents.poll(Math.max(1, Math.min(left, 1000)), TimeUnit.MILLISECONDS);
                        if (code == null) {
                            if (fired) break;
                            try {
                                pollEvents();
                            } catch (IOException ignored) {
                            }
                            Long err = propValues.get(PROP_CAMERA_ERROR);
                            if (err != null && err != 0) {
                                cb.onResult(false, "相机卡住了，没有拍。请半按快门或重新进入图传", null);
                            } else {
                                cb.onResult(false, "这张没拍成，可能没对上焦，请再按一次", null);
                            }
                            return;
                        }
                        if (code == -1) {
                            cb.onResult(false, "事件通道断开，未确认拍摄完成", postview);
                            return;
                        }
                        if (code == Ptp.EVT_SHOT_ACCEPTED) fired = true;
                        if (code == Ptp.EVT_POSTVIEW_READY) {
                            gotC001 = true;
                            try {
                                postview = ptp.getPostview();
                            } catch (IOException ignored) {
                            }
                        }
                        if (code == Ptp.EVT_CAPTURE_COMPLETE) {
                            if (gotC001 && postview == null) {
                                gotC001 = false;
                                continue;
                            }
                            break;
                        }
                    }
                    cb.onResult(true, "已拍摄", postview);
                } catch (IOException e) {
                    cb.onResult(false, "拍照失败：" + friendly(e), null);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    cb.onResult(false, "已取消", null);
                }
            }
        }, "fuji-capture");
        t.setDaemon(true);
        t.start();
    }

    public void stopLiveView() {
        liveStopping = true;
        Thread et = liveEventThread;
        Thread st = liveStreamThread;
        liveEventThread = null;
        liveStreamThread = null;
        closeLiveSockets();
        joinQuietly(st, 700);
        joinQuietly(et, 700);
        liveActive = false;

        modeLock.writeLock().lock();
        try {
            if (state == State.GALLERY) {
                return;
            }
            if (state == State.LIVE) {
                boolean restored = false;
                try {
                    if (link != null) link.setReadTimeout(12000);
                    int tid = liveTid;
                    liveTid = -1;
                    if (ptp != null) {
                        if (tid >= 0) {
                            try {
                                ptp.transact(Ptp.OC_TERMINATE_OPEN_CAPTURE, new long[]{tid}, null, null);
                            } catch (IOException ignored) {
                            }
                        }
                        try {
                            ptp.setProp16Retry(PROP_CAMERA_STATE, STATE_REMOTE_ACCESS);
                        } catch (IOException ignored) {
                        }
                        try {
                            pollEvents();
                        } catch (IOException ignored) {
                        }
                        boolean back20 = ptp.setProp16Retry(PROP_CLIENT_STATE, MODE_REMOTE_IMG_VIEW_XAPP);
                        if (back20) {
                            b0GallerySetup(false);
                            refreshHandlesInternal();
                            restored = true;
                        }
                    }
                } catch (IOException ignored) {
                    restored = false;
                } finally {
                    try {
                        if (link != null) link.setReadTimeout(20000);
                    } catch (IOException ignored) {
                    }
                }
                if (restored) {
                    state = State.GALLERY;
                    realSizesOn = true;
                    xappMode = true;
                } else if (userClosed) {
                    closeTransport();
                } else {
                    try {
                        reconnectLocked();
                    } catch (IOException e) {
                        closeTransport();
                    }
                }
            }
        } finally {
            liveStopping = false;
            liveListener = null;
            modeLock.writeLock().unlock();
        }
    }

    private boolean restoreAfterLiveBestEffort() {
        try {
            if (ptp == null) return false;
            ptp.setProp16Retry(PROP_CAMERA_STATE, STATE_REMOTE_ACCESS);
            if (!ptp.setProp16Retry(PROP_CLIENT_STATE, MODE_REMOTE_IMG_VIEW_XAPP)) return false;
            b0GallerySetup(false);
            refreshHandlesInternal();
            state = State.GALLERY;
            realSizesOn = true;
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private void closeLiveSockets() {
        closeQuietly(liveStreamSocket);
        closeQuietly(liveEventSocket);
        liveStreamSocket = null;
        liveEventSocket = null;
    }

    // ------------------------------------------------------------------ socket & misc helpers

    private Socket openAuxSocket(int port, int attempts) throws IOException {
        IOException last = null;
        int n = Math.max(1, attempts);
        for (int i = 0; i < n; i++) {
            Socket s = null;
            try {
                s = opener.open();
                s.setTcpNoDelay(true);
                s.connect(new InetSocketAddress(options.host, port), 3000);
                s.setSoTimeout(12000);
                return s;
            } catch (IOException e) {
                last = e;
                closeQuietly(s);
                if (i + 1 < n) sleep(300);
            }
        }
        throw last != null ? last : new IOException("无法连接端口 " + port);
    }

    private static void joinQuietly(Thread t, long ms) {
        if (t == null) return;
        try {
            t.join(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeRaf(RandomAccessFile raf) {
        if (raf != null) {
            try {
                raf.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void sleepCancellable(long ms, DownloadListener l) throws IOException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (l != null && l.isCancelled()) throw new CancelledException();
            sleepQuiet(Math.min(100, Math.max(1, end - System.currentTimeMillis())));
        }
        if (l != null && l.isCancelled()) throw new CancelledException();
    }

    private static long backoff(int failures) {
        return Math.min(4000L, 300L * (1L << Math.min(failures, 4)));
    }

    private static void sleep(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("已取消");
        }
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void readFully(InputStream in, byte[] b, int len) throws IOException {
        int p = 0;
        while (p < len) {
            int r = in.read(b, p, len - p);
            if (r < 0) throw new IOException("相机断开了连接");
            p += r;
        }
    }

    private static String friendly(IOException e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }
}
