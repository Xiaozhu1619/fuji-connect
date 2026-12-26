package com.fujisuper.transfer.core;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Fujifilm Wi-Fi transport on TCP 55740 (camera is 192.168.0.1).
 *
 * Follows the verified client sequence:
 *  1. Plain TCP connect; retry only when TCP itself is refused/unreachable (camera AP still starting its service).
 *  2. On a single socket, send the 82-byte registration request (init type 1) with a 20 s read timeout.
 *     - Camera not answering: wait on this socket (never churn new TCP connections every few seconds).
 *     - Camera answers INIT_FAIL (type 5) with code 0x2019 ("still busy with the previous connection"):
 *       resend the same 82-byte packet on the SAME socket every 500 ms (up to 30 tries).
 *     - Any other refusal: fail immediately and report the code.
 *  3. INIT_COMMAND_ACK (type 2) carries the camera model name in UTF-16LE at offset 24 of the bytes after length.
 */
public final class FujiTcpLink implements PtpLink {
    public static volatile java.util.function.Consumer<String> trace;

    static void log(String m) {
        java.util.function.Consumer<String> t = trace;
        if (t != null) {
            try {
                t.accept(m);
            } catch (RuntimeException ignored) {
            }
        }
    }

    public static final int DEFAULT_PORT = 55740;
    public static final String DEFAULT_HOST = "192.168.0.1";

    static final int INIT_PACKET_SIZE = 82;
    static final long PROTOCOL_MAGIC = 0x8f53e4f2L;
    private static final int MAX_REPLY_LENGTH = 32 * 1024 * 1024;

    /** First 12 fixed bytes of XApp's client id (offsets 12..23 of the 82-byte init packet). */
    public static final byte[] XAPP_CLIENT_ID = {
        (byte) 0xad, (byte) 0xa5, 0x48, 0x5d, (byte) 0x87, (byte) 0xb2, 0x7f, 0x0b,
        (byte) 0xd3, (byte) 0xd5, (byte) 0xde, (byte) 0xd0,
    };

    public static final class Options {
        public int connectTimeoutMs = 5000;
        /** Per-reply read timeout on the init socket. Original uses 20 s. */
        public int handshakeTimeoutMs = 20000;
        /** Outer TCP-connect retries, only for ConnectException / NoRouteToHostException (AP still starting). */
        public int tcpConnectAttempts = 20;
        public int tcpConnectRetryDelayMs = 400;
        /** Retries on the same socket when INIT_FAIL carries code 0x2019 (0..29 -> at most 30 writes). */
        public int busyRetries = 29;
        public int busyRetryDelayMs = 500;
        /** Kept for source compatibility; busy-wait budget is governed by busyRetries. */
        public int totalWaitMs = 45000;
        public String clientName = "FujiSuperTransfer";
        /** Called once when the camera reports it is busy with the previous connection. */
        public Runnable onWaiting;
        /** Called when TCP 55740 is open and init is about to be sent. */
        public Runnable onTcpConnected;
        /** Called once when the camera has not sent any handshake reply bytes for several seconds. */
        public Runnable onReplySlow;
    }

    /** The camera answered INIT_FAIL with a non-retriable code, or exhausted busy retries. */
    public static final class CameraRefusedException extends IOException {
        private static final long serialVersionUID = 1L;
        public final int code;

        CameraRefusedException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final String cameraName;

    private FujiTcpLink(Socket socket, InputStream in, OutputStream out, String cameraName) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.cameraName = cameraName;
    }

    public String cameraName() {
        return cameraName;
    }

    @Override
    public void setReadTimeout(int timeoutMs) throws IOException {
        socket.setSoTimeout(timeoutMs);
    }

    public static FujiTcpLink connect(SocketOpener opener, String host, int port, Options o) throws IOException {
        return open(opener, host, port, o);
    }

    /**
     * Loops over TCP connect attempts (time-budgeted like tiaxter's serviceWaitMs so 55740 has ~20 s to come up)
     * and then runs the verified single-socket handshake (never churning sockets once connected and init sent).
     */
    public static FujiTcpLink open(SocketOpener opener, String host, int port, Options o) throws IOException {
        if (o == null) o = new Options();
        int refusedAttempts = 0;
        long tcpDeadline = System.currentTimeMillis() + 20_000L;
        while (true) {
            Socket s = null;
            try {
                s = opener.open();
                s.setTcpNoDelay(true);
                s.setKeepAlive(true);
                log("connecting " + host + ":" + port);
                try {
                    s.connect(new InetSocketAddress(host, port), o.connectTimeoutMs);
                } catch (ConnectException | NoRouteToHostException | java.net.SocketTimeoutException tcpFail) {
                    closeQuietly(s);
                    s = null;
                    refusedAttempts++;
                    log("tcp connect retry " + refusedAttempts + ": " + tcpFail.getMessage());
                    if ((System.currentTimeMillis() >= tcpDeadline || refusedAttempts >= 60) && refusedAttempts >= 5) {
                        throw new IOException("加入了相机 Wi-Fi，但相机传图端口 " + port
                                + " 一直没有响应（已尝试敲门约 20 秒）。请确认手机仍连着相机热点、且已退出其它富士 App。", tcpFail);
                    }
                    sleep(o.tcpConnectRetryDelayMs);
                    continue;
                }

                s.setSoTimeout(o.handshakeTimeoutMs);
                InputStream in = s.getInputStream(); // raw socket stream: direct blocking read like the reference client
                OutputStream out = s.getOutputStream();
                log("tcp connected: local=" + s.getLocalAddress().getHostAddress() + ":" + s.getLocalPort()
                        + " -> " + s.getInetAddress().getHostAddress() + ":" + port);
                if (o.onTcpConnected != null) {
                    try {
                        o.onTcpConnected.run();
                    } catch (RuntimeException ignored) {
                    }
                }
                String name = handshake(s, in, out, o);
                s.setSoTimeout(20000);
                return new FujiTcpLink(s, in, out, name);
            } catch (IOException | RuntimeException e) {
                closeQuietly(s);
                throw e;
            }
        }
    }

    private static String handshake(Socket s, InputStream in, OutputStream out, Options o) throws IOException {
        byte[] init = new byte[INIT_PACKET_SIZE];
        Ptp.putU32(init, 0, INIT_PACKET_SIZE);
        Ptp.putU32(init, 4, 1); // INIT_COMMAND_REQUEST
        Ptp.putU32(init, 8, PROTOCOL_MAGIC);
        System.arraycopy(XAPP_CLIENT_ID, 0, init, 12, 12);
        byte[] local = s.getLocalAddress() != null ? s.getLocalAddress().getAddress() : null;
        if (local != null && local.length == 4) {
            init[24] = local[3];
            init[25] = local[2];
            init[26] = local[1];
            init[27] = local[0];
        } else {
            Ptp.putU32(init, 24, 0);
        }
        byte[] name = o.clientName.getBytes(StandardCharsets.UTF_16LE);
        System.arraycopy(name, 0, init, 28, Math.min(name.length, INIT_PACKET_SIZE - 28));

        int i2 = 0;
        boolean toldBusy = false;
        while (true) {
            out.write(init);
            out.flush();
            log("init -> sent 82B on same socket (try " + (i2 + 1) + ") hex=" + hex(init, 0, 82));
            byte[] h02 = readInitBody(in, s, o);
            String hexHead = hex(h02, 0, Math.min(64, h02.length));
            log("init <- " + hexHead);
            int i3 = (int) Ptp.u32(h02, 0);
            if (i3 == Ptp.INIT_COMMAND_ACK) {
                String cam = "FUJIFILM Camera";
                if (h02.length > 24) {
                    int n = (h02.length - 24) & ~1;
                    String raw = new String(h02, 24, n, StandardCharsets.UTF_16LE);
                    int nul = raw.indexOf('\0');
                    if (nul >= 0) raw = raw.substring(0, nul);
                    raw = raw.trim();
                    if (!raw.isEmpty()) cam = raw;
                }
                return cam;
            }
            int code = h02.length >= 8 ? (int) Ptp.u32(h02, 4) : 0;
            if (i3 == Ptp.INIT_FAIL && code == Ptp.INIT_FAIL_BUSY && i2 < o.busyRetries) {
                if (!toldBusy) {
                    toldBusy = true;
                    if (o.onWaiting != null) {
                        try {
                            o.onWaiting.run();
                        } catch (RuntimeException ignored) {
                        }
                    }
                }
                i2++;
                sleep(o.busyRetryDelayMs);
                continue; // SAME socket
            }
            String msg;
            if (i3 == Ptp.INIT_FAIL) {
                msg = code == Ptp.INIT_FAIL_BUSY
                        ? "相机一直忙于上一次的连接（0x2019）。请彻底退出官方 XApp、富士快传等其它富士 App（相机同一时间只能连一个 App），稍等几秒再试。"
                        : "相机拒绝了连接（0x" + Integer.toHexString(code) + "）。请确认其它富士 App 已退出，并在相机上按提示操作。";
            } else {
                msg = "相机握手回复异常（类型 " + i3 + "，代码 0x" + Integer.toHexString(code) + "）";
            }
            throw new CameraRefusedException(code, msg);
        }
    }

    /** Blocking read of one init reply frame with per-read timeout loop (never relies on available()). */
    private static byte[] readInitBody(InputStream in, Socket s, Options o) throws IOException {
        long start = System.currentTimeMillis();
        long deadline = start + o.handshakeTimeoutMs;
        boolean toldSlow = false;
        byte[] lenB = new byte[4];
        int got = 0;
        s.setSoTimeout(1000);
        while (got < 4) {
            try {
                int n = in.read(lenB, got, 4 - got);
                if (n < 0) throw new IOException("相机在握手阶段断开了连接");
                got += n;
            } catch (java.net.SocketTimeoutException e) {
                long now = System.currentTimeMillis();
                if (now >= deadline) {
                    throw new java.net.SocketTimeoutException("Read timed out waiting for init reply");
                }
                if (!toldSlow && now - start >= 3500 && o.onReplySlow != null) {
                    toldSlow = true;
                    try {
                        o.onReplySlow.run();
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }
        long len = Ptp.u32(lenB, 0);
        if (len == 8) {
            byte[] tail = new byte[4];
            readFully(in, tail, 4);
            throw new IOException("相机结束了连接（长度 8）");
        }
        if (len < 12 || len > MAX_REPLY_LENGTH) {
            throw new IOException("相机握手回复长度异常（" + len + "）");
        }
        s.setSoTimeout(10000);
        byte[] body = new byte[(int) len - 4];
        readFully(in, body, body.length);
        return body;
    }

    /** Reads one wire packet the way the original h0() does: length prefix only, body returned without it. */
    static byte[] readBody(InputStream in) throws IOException {
        byte[] lenB = new byte[4];
        readFully(in, lenB, 4);
        long len = Ptp.u32(lenB, 0);
        if (len == 8) {
            byte[] tail = new byte[4];
            readFully(in, tail, 4);
            throw new IOException("相机结束了连接，可能不支持刚才的操作");
        }
        if (len < 12 || len > MAX_REPLY_LENGTH) {
            throw new IOException("相机返回了异常数据（长度 " + len + "）");
        }
        byte[] body = new byte[(int) len - 4];
        readFully(in, body, body.length);
        return body;
    }

    static void sleep(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("已取消");
        }
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        out.write(b, off, len);
        out.flush();
    }

    @Override
    public void readFully(byte[] b, int off, int len) throws IOException {
        int p = off;
        int end = off + len;
        while (p < end) {
            int r = in.read(b, p, end - p);
            if (r < 0) throw new IOException("相机断开了连接");
            p += r;
        }
    }

    @Override
    public void close() {
        closeQuietly(socket);
    }

    static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String hex(byte[] b, int off, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = off; i < off + len && i < b.length; i++) sb.append(String.format(Locale.ROOT, "%02x", b[i] & 0xFF));
        return sb.toString();
    }

    static void readFully(InputStream in, byte[] b, int len) throws IOException {
        int p = 0;
        while (p < len) {
            int r = in.read(b, p, len - p);
            if (r < 0) throw new IOException("相机断开了连接");
            p += r;
        }
    }
}
